package betterstreaming.app

import android.annotation.SuppressLint
import android.app.*
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebSettings
import betterstreaming.core.*
import betterstreaming.core.MediaState.Status
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Laufendes Webvideo. [exact]: Das Gerät meldet Stelle und Pause zurück (nur Chromecast). */
data class WebUi(val video: WebVideo? = null, val names: String = "", val state: MediaState = MediaState(), val at: Long = 0, val exact: Boolean = false) {
    fun positionNow() = state.position + if (state.status == Status.PLAYING) (SystemClock.elapsedRealtime() - at) / 1000.0 else 0.0
}

/** Schickt Videos von Webseiten an die gewählten Geräte. Das Handy holt sie und reicht sie im WLAN weiter. */
class WebCast(private val app: Context, private val remote: TvRemote) {
    private val live = MutableStateFlow(WebUi())
    val ui: StateFlow<WebUi> = live.asStateFlow()
    private val agent by lazy { WebSettings.getDefaultUserAgent(app) }
    private val relay by lazy { Relay(::headers) }
    /** Steuerung je Gerät. */
    private class Target(val seeks: Boolean = false, val command: (String, Double) -> Unit)
    private val targets = ConcurrentHashMap<String, Target>()
    @Volatile private var run = 0

    /** Jede Adresse bekommt nur die Cookies, die auch der Browser dorthin schicken würde. */
    private fun headers(url: String, page: String) = buildMap {
        put("User-Agent", agent)
        origin(page)?.let { put("Referer", "$it/"); put("Origin", it) }
        CookieManager.getInstance().getCookie(url)?.let { put("Cookie", it) }
    }

    fun inspect(video: WebVideo) = relay.inspect(video)

    @Synchronized
    fun play(video: WebVideo) {
        val tvs = remote.ui.value.selected
        if (tvs.isEmpty()) return remote.report("Kein Fernseher ausgewählt")
        stop()
        val mine = ++run
        live.value = WebUi(video, tvs.joinToString(" + ") { it.title }, exact = tvs.any { it.kind == Tv.Kind.CAST })
        runCatching { app.startForegroundService(Intent(app, WebCastService::class.java)) }.onFailure { Log.w(TAG, "Dienst", it) }
        tvs.forEach { tv ->
            thread(isDaemon = true) {
                val problem = try { start(tv, video, mine); null } catch (e: Exception) { Log.w(TAG, "Webvideo auf ${tv.title}", e); e }
                if (mine != run) return@thread
                if (problem != null) remote.report(if (problem is IllegalStateException) problem.message.orEmpty() else "${tv.title} spielt das Video nicht (${problem.message ?: problem.javaClass.simpleName})")
                // Bei Fire TV und LG läuft es ohne Rückmeldung weiter, bis du es beendest.
                if (problem != null || tv.kind == Tv.Kind.CAST) synchronized(this) { if (mine == run) { targets.remove(tv.key); if (targets.isEmpty()) finish() } }
            }
        }
    }

    private fun start(tv: Tv, video: WebVideo, mine: Int) {
        if (tv.kind == Tv.Kind.CODE) error("${tv.title}: Über den TV-Code geht nur YouTube")
        val url = relay.address(video, tv.host)
        when {
            tv.kind == Tv.Kind.CAST -> {
                val fmp4 = video.hls && runCatching { relay.inspect(video).fmp4 }.getOrDefault(false)
                CastMedia(tv.address.substringBeforeLast(':'), tv.address.substringAfterLast(':').toInt()) { s ->
                    if (mine == run) live.update { it.copy(state = s, at = SystemClock.elapsedRealtime()) }
                    if (s.status == Status.FAILED) throw IllegalStateException("${tv.title} kann dieses Video nicht abspielen")
                }.use { cast ->
                    targets[tv.key] = Target(seeks = true) { name, value -> when (name) { "play" -> cast.play(); "pause" -> cast.pause(); "seek" -> cast.seekTo(value); "stop" -> { runCatching(cast::stop); cast.close() } } }
                    if (mine == run) cast.run(url, video.type, video.title, fmp4)
                }
            }
            tv.type == "Fire TV" -> {
                val player = remote.fireTv(tv) { TvApps(it).video(url, video.type) } ?: error("${tv.title}: Dort fehlt ein Videoplayer. Bitte einmal VLC aus dem Amazon-Appstore installieren.")
                started(tv, mine, Target { name, _ -> remote.fireTv(tv) { shell -> if (name == "stop") TvApps(shell).close(player) else FireKeys(shell = shell).press(FireKeys.Key.PLAY_PAUSE) } })
            }
            tv.type == "LG-Fernseher" -> {
                remote.lg(tv) { video(url, video.type, video.title) }
                started(tv, mine, Target { name, _ -> remote.lg(tv) { media(name) } })
            }
            else -> error("${tv.title}: Webvideos gehen auf Chromecast, Fire TV und LG")
        }
    }

    private fun started(tv: Tv, mine: Int, target: Target) {
        if (mine != run) return
        targets[tv.key] = target
        live.update { if (it.exact) it else it.copy(state = MediaState(Status.PLAYING), at = SystemClock.elapsedRealtime()) }
    }

    private fun send(name: String, value: Double = 0.0) = targets.values.filter { it.seeks || name != "seek" }.forEach { t ->
        thread(isDaemon = true) { runCatching { t.command(name, value) }.onFailure { Log.w(TAG, name, it); if (name != "stop") remote.report("Der Fernseher reagiert nicht") } }
    }

    fun toggle() {
        val paused = live.value.state.status == Status.PAUSED
        send(if (paused) "play" else "pause")
        if (!live.value.exact) live.update { it.copy(state = it.state.copy(status = if (paused) Status.PLAYING else Status.PAUSED)) }
    }
    fun jump(by: Double) = send("seek", live.value.positionNow() + by)
    fun seekTo(seconds: Double) = send("seek", seconds)

    @Synchronized
    fun stop() {
        if (live.value.video == null) return
        send("stop")
        run++
        targets.clear()
        finish()
    }

    private fun finish() { relay.forget(); live.value = WebUi() }

    companion object {
        private const val TAG = "BetterStreaming"
        internal fun origin(page: String) = runCatching { URI(page).run { if (scheme in setOf("http", "https") && host != null) "$scheme://$rawAuthority" else null } }.getOrNull()
    }
}

/** Hält das Handy wach, solange der Fernseher das Video bei ihm abholt. */
class WebCastService : Service() {
    private val cast get() = (application as StreamingApp).webCast
    private val scope = MainScope()
    private var locks: Pair<PowerManager.WakeLock, WifiManager.WifiLock>? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("WakelockTimeout")
    override fun onCreate() {
        super.onCreate()
        running = true
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, CHANNEL, NotificationManager.IMPORTANCE_LOW))
        @Suppress("DEPRECATION")
        locks = Pair(
            getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BetterStreaming:Webvideo").apply { acquire(6 * 3_600_000L) },
            applicationContext.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "BetterStreaming:Webvideo").apply { acquire() },
        )
        scope.launch {
            cast.ui.map { it.video to it.state.status }.distinctUntilChanged().collect { (video, _) ->
                if (video == null) stopSelf() else getSystemService(NotificationManager::class.java).notify(NOTE, note(cast.ui.value))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTE, note(cast.ui.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        when (intent?.action) { "toggle" -> cast.toggle(); "stop" -> cast.stop() }
        if (cast.ui.value.video == null) stopSelf()
        return START_NOT_STICKY
    }

    private fun note(ui: WebUi): Notification {
        val paused = ui.state.status == Status.PAUSED
        fun button(icon: Int, label: String, action: String) = Notification.Action.Builder(
            Icon.createWithResource(this, icon), label, PendingIntent.getService(this, action.hashCode(), Intent(this, WebCastService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_tv).setContentTitle(ui.video?.title ?: "Webvideo").setContentText(ui.names)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).setVisibility(Notification.VISIBILITY_PUBLIC).setOnlyAlertOnce(true).setOngoing(true)
            .addAction(button(if (paused) R.drawable.ic_play else R.drawable.ic_pause, if (paused) "Weiter" else "Pause", "toggle")).addAction(button(R.drawable.ic_tv, "Beenden", "stop")).build()
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        locks?.let { (cpu, wifi) -> if (cpu.isHeld) cpu.release(); if (wifi.isHeld) wifi.release() }
        super.onDestroy()
        if (!BuildConfig.DEBUG && !Updates.visible) Updates.afterLeaving(this)
    }

    companion object {
        private const val CHANNEL = "Webvideos"
        private const val NOTE = 78
        @Volatile var running = false
            private set
    }
}
