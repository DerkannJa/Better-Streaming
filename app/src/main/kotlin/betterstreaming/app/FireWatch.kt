package betterstreaming.app

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import betterstreaming.core.FireKeys.Key
import betterstreaming.core.FirePlaying
import betterstreaming.core.FirePlaying.State
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

/** Was in Netflix, Crunchyroll usw. am Fire TV [tv] läuft. [at]: Zeitpunkt der Abfrage. */
data class FireUi(val tv: Tv, val now: FirePlaying, val at: Long) {
    val title get() = now.title ?: now.service.label
    val line get() = if (now.title == null) tv.title else "${now.service.label}, ${tv.title}"
    fun positionNow() = now.position?.let { it + if (now.state == State.PLAYING) (SystemClock.elapsedRealtime() - at) / 1000.0 else 0.0 }
}

/** Fragt den Fire TV, solange die App offen ist oder die Steuerung auf dem Sperrbildschirm steht. Weckt dort nichts und löst keine Nachfrage aus. */
class FireWatch(private val app: Context, private val remote: TvRemote, private val ask: (Tv) -> FirePlaying? = remote::firePlaying) {
    private val live = MutableStateFlow<FireUi?>(null)
    val ui: StateFlow<FireUi?> = live.asStateFlow()
    private val bell = Channel<Unit>(Channel.CONFLATED)
    private var missed = 0
    private val following = AtomicBoolean()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch {
            while (true) {
                if (!Updates.visible && !FireService.running) { bell.receive(); continue }
                look()
                withTimeoutOrNull(if (live.value == null) 10.seconds else if (Updates.visible) 4.seconds else 12.seconds) { bell.receive() }
            }
        }
    }

    /** Sofort nachsehen, etwa beim Öffnen der App. */
    fun wake() { bell.trySend(Unit) }

    /** Zeigt beim Spulen laufend die Stelle, über eine eigene Leitung, damit die Tasten frei bleiben. */
    internal fun follow(tv: Tv) {
        if (live.value?.tv?.key != tv.key || !following.compareAndSet(false, true)) return
        scope.launch {
            try {
                remote.fireTv(tv) { shell ->
                    while (remote.holding) {
                        FirePlaying.read(shell(FirePlaying.ASK))?.let { now -> live.value = FireUi(tv, now.copy(media = live.value?.now?.media), SystemClock.elapsedRealtime()) }
                        Thread.sleep(300)
                    }
                }
            } catch (e: Exception) { Log.i("BetterStreaming", "Stelle beim Spulen: $e") } finally { following.set(false) }
        }
    }

    fun wakeSoon() { scope.launch { delay(900); wake() } }

    internal fun look() {
        if (remote.holding) return
        val tv = remote.ui.value.fireTvs.firstOrNull()?.takeIf(remote::trusts)
        // YouTube hat seine eigene Leiste.
        if (tv == null || remote.ui.value.playing) { live.value = null; return }
        val now = try { ask(tv).also { missed = 0 } } catch (e: Exception) {
            Log.i("BetterStreaming", "Stand am Fire TV: $e")
            if (++missed < 2) return
            null
        }
        live.value = now?.let { FireUi(tv, wished(it), SystemClock.elapsedRealtime()) }
        if (now != null && now.state != State.IDLE && now.state != State.PAUSED && !FireService.running && Updates.visible)
            runCatching { app.startForegroundService(Intent(app, FireService::class.java)) }.onFailure { Log.i("BetterStreaming", "Sperrbildschirm: $it") }
    }

    fun press(key: Key) {
        val ui = live.value ?: return
        remote.fireKey(ui.tv) { press(key) }
        wakeSoon()
    }

    fun hold(key: Key, on: Boolean) { live.value?.let { remote.fireHold(it.tv, key, on) } }

    fun seekTo(seconds: Double) {
        val ui = live.value ?: return; val media = ui.now.media ?: return
        scope.launch {
            val done = runCatching { remote.onLine(ui.tv) { seek(media.app, seconds) } }.getOrDefault(false)
            if (done) live.update { it?.copy(now = it.now.copy(position = seconds), at = SystemClock.elapsedRealtime()) } else remote.report("${ui.now.service.label} lässt sich so nicht spulen")
            wakeSoon()
        }
    }

    /** Was zuletzt getippt wurde und bis wann es gegen einen noch alten Stand gilt. */
    @Volatile private var wish: Pair<Boolean, Long>? = null

    private fun wished(now: FirePlaying): FirePlaying {
        val (play, until) = wish ?: return now
        val state = if (play) State.PLAYING else State.PAUSED
        if (now.state == state || SystemClock.elapsedRealtime() > until || now.state != State.PLAYING && now.state != State.PAUSED) { wish = null; return now }
        return now.copy(state = state)
    }

    fun toggle() {
        val before = live.value ?: return
        val play = before.now.state == State.PAUSED
        if (!play && before.now.state != State.PLAYING) press(Key.PLAY_PAUSE)
        else {
            val mine = play to SystemClock.elapsedRealtime() + 6_000
            wish = mine
            scope.launch {
                for (round in 0 until 5) {
                    if (wish !== mine && round > 0) break
                    val answer = runCatching { remote.onLine(before.tv) { setPlaying(before.now.service.packages, play) } }.getOrNull()
                    // Diese App lässt sich nur mit der Taste umschalten, und die darf nur einmal kommen.
                    if (answer == null) { if (round == 0) remote.fireKey(before.tv) { press(Key.PLAY_PAUSE) }; break }
                    if (answer) break
                    delay(800)
                }
                wakeSoon()
            }
        }
        // Sofort zeigen; die nächste Abfrage stellt es richtig.
        live.update { ui ->
            val next = when (ui?.now?.state) { State.PLAYING -> State.PAUSED; State.PAUSED -> State.PLAYING; else -> return@update ui }
            ui.copy(now = ui.now.copy(state = next, position = ui.positionNow()), at = SystemClock.elapsedRealtime())
        }
    }
}

/** Steuerung für Netflix, Crunchyroll usw. auf dem Sperrbildschirm. */
class FireService : Service() {
    private val fire get() = (application as StreamingApp).fire
    private val scope = MainScope()
    private lateinit var session: MediaSession

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        session = MediaSession(this, "Better Streaming Fire TV").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = fire.toggle()
                override fun onPause() = fire.toggle()
                override fun onSeekTo(pos: Long) = fire.seekTo(pos / 1000.0)
                override fun onRewind() = fire.press(Key.REWIND)
                override fun onFastForward() = fire.press(Key.FORWARD)
                override fun onCustomAction(action: String, extras: android.os.Bundle?) = act(action)
            })
            setSessionActivity(openRemote())
            isActive = true
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, CHANNEL, NotificationManager.IMPORTANCE_LOW))
        scope.launch {
            fire.ui.map { it?.run { copy(at = 0, now = now.copy(position = null, media = now.media?.copy(state = 0, position = 0.0))) } }.distinctUntilChanged().collectLatest {
                val ui = fire.ui.value
                if (ui == null || ui.now.state == State.IDLE) { delay(40.seconds); return@collectLatest stopSelf() }
                show(ui)
                if (ui.now.state != State.PLAYING) { delay(30.minutes); stopSelf() }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTE, note(fire.ui.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        intent?.action?.let(::act)
        return START_NOT_STICKY
    }

    private fun act(action: String) = when (action) {
        "toggle" -> fire.toggle()
        "back" -> fire.press(Key.REWIND)
        "ahead" -> fire.press(Key.FORWARD)
        "ok" -> fire.press(Key.OK)
        else -> Unit
    }

    private fun show(ui: FireUi) {
        val paused = ui.now.state == State.PAUSED
        session.setPlaybackState(
            PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_FAST_FORWARD or if (ui.now.media?.seeks == true) PlaybackState.ACTION_SEEK_TO else 0L)
                .setState(if (paused) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING, ui.positionNow()?.let { (it * 1000).toLong() } ?: PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (paused) 0f else 1f)
                .addCustomAction("back", "Zurückspulen", R.drawable.ic_rewind).addCustomAction("ahead", "Vorspulen", R.drawable.ic_forward).addCustomAction("ok", "OK", R.drawable.ic_ok).build(),
        )
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, ui.title).putString(MediaMetadata.METADATA_KEY_ARTIST, ui.line).putLong(MediaMetadata.METADATA_KEY_DURATION, ((ui.now.media?.duration ?: 0.0) * 1000).toLong()).build())
        getSystemService(NotificationManager::class.java).notify(NOTE, note(ui))
    }

    private fun note(ui: FireUi?): Notification {
        val paused = ui?.now?.state == State.PAUSED
        fun button(icon: Int, label: String, action: String) = Notification.Action.Builder(
            Icon.createWithResource(this, icon), label, PendingIntent.getService(this, action.hashCode(), Intent(this, FireService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_tv).setContentTitle(ui?.title ?: "Fire TV").setContentText(ui?.line)
            .setContentIntent(openRemote()).setVisibility(Notification.VISIBILITY_PUBLIC).setOnlyAlertOnce(true).setOngoing(!paused)
            .addAction(button(R.drawable.ic_rewind, "Zurückspulen", "back"))
            .addAction(button(if (paused) R.drawable.ic_play else R.drawable.ic_pause, if (paused) "Weiter" else "Pause", "toggle"))
            .addAction(button(R.drawable.ic_forward, "Vorspulen", "ahead")).addAction(button(R.drawable.ic_ok, "OK", "ok"))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2)).build()
    }

    /** Ein Tipp auf die Anzeige öffnet gleich die ganze Fernbedienung. */
    private fun openRemote() = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java).setAction(MainActivity.REMOTE), PendingIntent.FLAG_IMMUTABLE)

    override fun onDestroy() {
        running = false
        scope.cancel()
        session.release()
        super.onDestroy()
        if (!BuildConfig.DEBUG && !Updates.visible) Updates.afterLeaving(this)
    }

    companion object {
        private const val CHANNEL = "Steuerung Fire TV"
        private const val NOTE = 79
        @Volatile var running = false
            private set
    }
}

/** Leiste über der Navigation, solange am Fire TV eine der Apps offen ist. */
@Composable
internal fun FirePlayer(ui: FireUi, onKey: (Key) -> Unit, onToggle: () -> Unit, onHold: (Key, Boolean) -> Unit = { _, _ -> }, onRemote: () -> Unit) = Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
    val position by produceState(ui.positionNow(), ui) { while (true) { value = ui.positionNow(); delay(500) } }
    Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(ui.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text(listOfNotNull(position?.let(::clock), ui.line).joinToString(", "), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (ui.now.state != State.IDLE) {
            val back = holdable({ onHold(Key.REWIND, it) }) { onKey(Key.REWIND) }
            IconButton(back.click, interactionSource = back.source) { Icon(Icons.Default.FastRewind, "Zurückspulen") }
            IconButton(onToggle) {
                val (icon, label) = when (ui.now.state) { State.PAUSED -> Icons.Default.PlayArrow to "Weiter"; State.PLAYING -> Icons.Default.Pause to "Pause"; else -> Icons.Default.PlayCircleOutline to "Wiedergabe oder Pause" }
                Icon(icon, label, Modifier.size(32.dp))
            }
            val ahead = holdable({ onHold(Key.FORWARD, it) }) { onKey(Key.FORWARD) }
            IconButton(ahead.click, interactionSource = ahead.source) { Icon(Icons.Default.FastForward, "Vorspulen") }
        }
        IconButton(onRemote) { Icon(Icons.Default.SettingsRemote, "Fernbedienung öffnen") }
    }
}

internal class Holdable(val source: MutableInteractionSource, val click: () -> Unit)

/** Kurz antippen löst [onTap] aus, gedrückt halten [onHold] mit true und beim Loslassen mit false. */
@Composable
internal fun holdable(onHold: (Boolean) -> Unit, onTap: () -> Unit): Holdable {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val hold by rememberUpdatedState(onHold); val tap by rememberUpdatedState(onTap)
    val holding = remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(pressed) {
        if (!pressed) return@LaunchedEffect
        delay(400)
        holding.value = true
        try { haptic.performHapticFeedback(HapticFeedbackType.LongPress); hold(true); awaitCancellation() } finally { hold(false); holding.value = false }
    }
    return remember { Holdable(source) { if (!holding.value) tap() } }
}

/** Titel und laufende Stelle für die Fernbedienung. */
@Composable
internal fun FirePosition(ui: FireUi, onSeek: (Double) -> Unit = {}) {
    val position by produceState(ui.positionNow(), ui) { while (true) { value = ui.positionNow(); delay(500) } }
    Text(ui.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
    val length = ui.now.media?.takeIf { it.seeks }?.duration ?: 0.0
    position?.let { Text(clock(it) + if (length > 0) " / ${clock(length)}" else "", style = MaterialTheme.typography.headlineMedium) }
    if (length > 0) Timeline(position ?: 0.0, length, onSeek = onSeek)
}
