package betterstreaming.app

import android.annotation.SuppressLint
import android.app.*
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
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

/** Laufendes Webvideo. [exact]: Das Gerät meldet Stelle und Pause zurück (nur Chromecast). [local]: Das Video spielt am Handy, unter dieser Adresse. */
data class WebUi(val video: WebVideo? = null, val names: String = "", val state: MediaState = MediaState(), val at: Long = 0, val exact: Boolean = false, val local: String? = null) {
    fun positionNow() = state.position + if (state.status == Status.PLAYING) (SystemClock.elapsedRealtime() - at) / 1000.0 else 0.0
}

/** Schickt Videos von Webseiten an die gewählten Geräte. Das Handy holt sie und reicht sie im WLAN weiter. */
class WebCast(private val app: Context, private val remote: TvRemote) {
    private val live = MutableStateFlow(WebUi())
    val ui: StateFlow<WebUi> = live.asStateFlow()
    private val following = MutableStateFlow(false)
    /** Das Video stammt von einer Seite zum Durchwischen und ging an den Fernseher: Was man dort als Nächstes ansieht, kommt nach. Gilt auch nach dem Ende des Videos, bis man es selbst beendet. */
    val follows: StateFlow<Boolean> = following.asStateFlow()
    fun unfollow() { following.value = false }

    /** Das nächste Video nach dem Wischen. Läuft am Fernseher inzwischen etwas anderes, bleibt es dabei. */
    fun next(video: WebVideo) {
        val now = remote.ui.value
        if (now.phone || live.value.video == null && (now.playing || (app.applicationContext as? StreamingApp)?.fire?.ui?.value != null)) return unfollow()
        play(video)
    }

    private val agent by lazy { WebSettings.getDefaultUserAgent(app) }
    private val relay by lazy { Relay(::headers) }
    /** Steuerung je Gerät. */
    private class Target(val seeks: Boolean = false, val fire: Boolean = false, val command: (String, Double) -> Unit)
    private val targets = ConcurrentHashMap<String, Target>()
    @Volatile private var run = 0
    /** Bis dahin gilt, was gerade getippt wurde, und nicht der noch alte Stand vom Fernseher. */
    @Volatile private var quiet = 0L

    /** Jede Adresse bekommt nur die Cookies, die auch der Browser dorthin schicken würde. */
    private fun headers(url: String, page: String) = buildMap {
        put("User-Agent", agent)
        origin(page)?.let { put("Referer", "$it/"); put("Origin", it) }
        CookieManager.getInstance().getCookie(url)?.let { put("Cookie", it) }
    }

    fun inspect(video: WebVideo) = relay.inspect(video)
    fun size(video: WebVideo) = relay.size(video)

    /** Das Handy kann das Video nicht abspielen. Der Player geht zu, auf der Seite läuft es weiter. */
    fun failed(why: String) { stop(); remote.report("Dieses Video geht nur auf der Seite selbst, tippe es dort an ($why)") }

    @Synchronized
    fun play(video: WebVideo) {
        if (remote.ui.value.detecting || !remote.ui.value.ready) return remote.whenReady { play(video) }
        if (remote.ui.value.phone) {
            stop()
            val mine = ++run
            // Auch hier über die Weitergabe: Sie schickt Herkunft und Cookies mit, die viele Seiten verlangen.
            thread(isDaemon = true) { val url = relay.address(video, "127.0.0.1"); synchronized(this) { if (mine == run) live.value = WebUi(video, "Handy", local = url) } }
            return
        }
        val tvs = remote.ui.value.selected
        // Der Fire TV beendet das alte Video selbst, bevor er das neue startet. Ein eigenes „stop“ käme zu spät und träfe das neue.
        stop(tvs.map { it.key }.toSet())
        following.value = isFeed(video.page)
        val mine = ++run
        live.value = WebUi(video, tvs.joinToString(" + ") { it.title }, exact = tvs.any { it.kind == Tv.Kind.CAST })
        runCatching { app.startForegroundService(Intent(app, WebCastService::class.java)) }.onFailure { Log.w(TAG, "Dienst", it) }
        tvs.forEach { tv ->
            thread(isDaemon = true) {
                val problem = try { start(tv, video, mine); null } catch (e: Exception) { Log.w(TAG, "Webvideo auf ${tv.title}", e); e }
                if (mine != run) return@thread
                if (problem != null) remote.report(if (problem is IllegalStateException) problem.message.orEmpty() else "${tv.title} spielt das Video nicht (${problem.message ?: problem.javaClass.simpleName})")
                // Bei LG läuft es ohne Rückmeldung weiter, bis du es beendest.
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
                started(tv, mine, Target(seeks = true, fire = true) { name, value ->
                    when (name) {
                        "stop" -> remote.fireTv(tv) { TvApps(it).close(player) }
                        "seek" -> if (!remote.onLine(tv) { seek(player, value) }) {
                            check(player == "org.videolan.vlc") { "Dieser Player kann nicht springen" }
                            remote.fireTv(tv) { TvApps(it).video(url, video.type, value) }
                        }
                        else -> remote.onLine(tv) { if (setPlaying(listOf(player), name == "play") == null) keys().press(FireKeys.Key.PLAY_PAUSE) }
                    }
                })
                follow(tv, player, mine)
            }
            tv.type == "LG-Fernseher" -> {
                remote.lg(tv) { video(url, video.type, video.title) }
                started(tv, mine, Target { name, _ -> remote.lg(tv) { media(name) } })
            }
            else -> error("${tv.title}: Webvideos gehen auf Chromecast, Fire TV und LG")
        }
    }

    /** Liest Stelle und Länge vom Player, bis er zugeht. */
    private fun follow(tv: Tv, player: String, mine: Int) {
        var seen = false; var gone = 0
        while (mine == run) {
            Thread.sleep(1_500)
            val all = try { remote.onLine(tv) { media() } } catch (e: Exception) { Log.i(TAG, "Stand ${tv.title}: $e"); continue } ?: return
            val now = all.firstOrNull { it.app == player && it.active }
            if (mine != run) return
            if (now != null) {
                seen = true; gone = 0
                if (tv.key != remote.ui.value.selected.firstOrNull { it.kind == Tv.Kind.CAST || it.type == "Fire TV" }?.key || SystemClock.elapsedRealtime() < quiet) continue
                live.update { it.copy(state = MediaState(if (now.paused) Status.PAUSED else Status.PLAYING, now.position, now.duration), at = SystemClock.elapsedRealtime(), exact = now.duration > 0) }
            } else if (seen && SystemClock.elapsedRealtime() >= quiet && ++gone >= 4) {
                return synchronized(this) { if (mine == run) { targets.remove(tv.key); if (targets.isEmpty()) finish() } }
            }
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
        show { it.copy(status = if (paused) Status.PLAYING else Status.PAUSED) }
    }
    fun jump(by: Double) = seekTo(live.value.positionNow() + by)
    fun seekTo(seconds: Double) {
        val to = seconds.coerceIn(0.0, live.value.state.duration.takeIf { it > 0 } ?: Double.MAX_VALUE)
        send("seek", to)
        show { it.copy(position = to) }
    }

    private fun show(change: (MediaState) -> MediaState) {
        quiet = SystemClock.elapsedRealtime() + 2_500
        live.update { it.copy(state = change(it.state.copy(position = it.positionNow())), at = SystemClock.elapsedRealtime()) }
    }

    /** [reused]: Dort startet gleich das nächste Video. */
    @Synchronized
    fun stop(reused: Set<String>? = null) {
        if (reused == null) unfollow()
        if (live.value.video == null) return
        targets.filterKeys { it in reused.orEmpty() }.filterValues { it.fire }.keys.forEach(targets::remove)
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
    private lateinit var session: MediaSession
    private var shown: Triple<String?, String, Long>? = null
    private var locks: Pair<PowerManager.WakeLock, WifiManager.WifiLock>? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("WakelockTimeout")
    override fun onCreate() {
        super.onCreate()
        running = true
        session = MediaSession(this, "Better Streaming Web").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = cast.toggle()
                override fun onPause() = cast.toggle()
                override fun onStop() = cast.stop()
                override fun onSeekTo(pos: Long) = cast.seekTo(pos / 1000.0)
                override fun onRewind() = cast.jump(-10.0)
                override fun onFastForward() = cast.jump(10.0)
                override fun onCustomAction(action: String, extras: android.os.Bundle?) = act(action)
            })
            isActive = true
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, CHANNEL, NotificationManager.IMPORTANCE_LOW))
        @Suppress("DEPRECATION")
        locks = Pair(
            getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BetterStreaming:Webvideo").apply { acquire(6 * 3_600_000L) },
            applicationContext.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "BetterStreaming:Webvideo").apply { acquire() },
        )
        scope.launch {
            cast.ui.collect { ui -> if (ui.video == null) stopSelf() else show(ui) }
        }
        scope.launch {
            cast.ui.map { it.video to it.state.status }.distinctUntilChanged().collect { (video, _) ->
                if (video != null) getSystemService(NotificationManager::class.java).notify(NOTE, note(cast.ui.value))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTE, note(cast.ui.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        intent?.action?.let(::act)
        if (cast.ui.value.video == null) stopSelf()
        return START_NOT_STICKY
    }

    private fun act(action: String) = when (action) { "toggle" -> cast.toggle(); "stop" -> cast.stop(); "back" -> cast.jump(-10.0); "ahead" -> cast.jump(10.0); else -> Unit }

    private fun show(ui: WebUi) {
        val paused = ui.state.status == Status.PAUSED
        val seek = if (ui.exact) PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_FAST_FORWARD else 0L
        session.setPlaybackState(
            PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or seek)
                .setState(if (paused) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING, if (ui.exact) (ui.positionNow() * 1000).toLong() else PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (paused) 0f else 1f)
                .apply { if (ui.exact) { addCustomAction("back", "10 Sekunden zurück", R.drawable.ic_back10); addCustomAction("ahead", "10 Sekunden vor", R.drawable.ic_ahead10) } }.build(),
        )
        val length = (ui.state.duration * 1000).toLong(); val about = Triple(ui.video?.title, ui.names, length)
        if (about != shown) session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, ui.video?.title).putString(MediaMetadata.METADATA_KEY_ARTIST, ui.names).putLong(MediaMetadata.METADATA_KEY_DURATION, length).build())
        shown = about
    }

    private fun note(ui: WebUi): Notification {
        val paused = ui.state.status == Status.PAUSED
        fun button(icon: Int, label: String, action: String) = Notification.Action.Builder(
            Icon.createWithResource(this, icon), label, PendingIntent.getService(this, action.hashCode(), Intent(this, WebCastService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_tv).setContentTitle(ui.video?.title ?: "Webvideo").setContentText(ui.names)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).setVisibility(Notification.VISIBILITY_PUBLIC).setOnlyAlertOnce(true).setOngoing(true)
            .addAction(button(if (paused) R.drawable.ic_play else R.drawable.ic_pause, if (paused) "Weiter" else "Pause", "toggle")).addAction(button(R.drawable.ic_tv, "Beenden", "stop"))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1)).build()
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        session.release()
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
