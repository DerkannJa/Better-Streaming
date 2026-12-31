package betterstreaming.app

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import betterstreaming.core.PlayerState.Status
import java.net.URL
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Steuerung auf dem Sperrbildschirm und in den Benachrichtigungen, solange am Fernseher etwas läuft. */
class PlayerService : Service() {
    private val remote get() = (application as StreamingApp).remote
    private val scope = MainScope()
    private lateinit var session: MediaSession
    private var volume: VolumeProvider? = null
    private var picture: Pair<String, Bitmap>? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        session = MediaSession(this, "Better Streaming").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = remote.resume()
                override fun onPause() = remote.pause()
                override fun onSkipToNext() = remote.next()
                override fun onSkipToPrevious() = remote.previous()
                override fun onSeekTo(pos: Long) = remote.seekTo(pos / 1000.0)
                override fun onRewind() = remote.jump(-10.0)
                override fun onFastForward() = remote.jump(10.0)
                override fun onCustomAction(action: String, extras: android.os.Bundle?) = act(action)
            })
            setSessionActivity(openApp())
            isActive = true
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, CHANNEL, NotificationManager.IMPORTANCE_LOW))
        // Sonst müsste der erste Tipp auf dem Sperrbildschirm die Leitung zum Fire TV erst aufbauen.
        scope.launch { while (true) { remote.keepReady(); delay(25.seconds) } }
        scope.launch {
            remote.ui.map { Triple(it.shown.copy(busy = false), it.names, it.title) }.distinctUntilChanged().collectLatest {
                val ui = remote.ui.value
                if (!ui.playing) {
                    // Kurze Aussetzer überbrücken, dann aufräumen.
                    delay(8.seconds); remote.resumeQuietly(); delay(8.seconds)
                    return@collectLatest stopSelf()
                }
                show(ui)
                val video = ui.player.videoId!!
                if (picture?.first != video) {
                    val image = withContext(Dispatchers.IO) { runCatching { URL("https://i.ytimg.com/vi/$video/hqdefault.jpg").openStream().use(BitmapFactory::decodeStream) }.getOrNull() }
                    if (image != null) { picture = video to image; show(remote.ui.value) }
                }
                if (ui.player.status == Status.PAUSED) { delay(30.minutes); stopSelf() }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTE, note(remote.ui.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        intent?.action?.let(::act)
        return START_NOT_STICKY
    }

    private fun act(action: String) = when (action) {
        "toggle" -> remote.toggle()
        "back" -> remote.jump(-10.0)
        "ahead" -> remote.jump(10.0)
        "next" -> remote.next()
        else -> Unit
    }

    private fun show(ui: RemoteUi) {
        val p = ui.player
        val moving = p.status == Status.PLAYING
        session.setPlaybackState(
            PlaybackState.Builder().setActions(
                PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO or
                    PlaybackState.ACTION_REWIND or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS,
            ).setState(
                when (p.status) { Status.PAUSED -> PlaybackState.STATE_PAUSED; Status.BUFFERING -> PlaybackState.STATE_BUFFERING; else -> PlaybackState.STATE_PLAYING },
                (ui.shown.positionNow() * 1000).toLong(), if (moving) p.speed.toFloat() else 0f,
            ).addCustomAction("back", "10 Sekunden zurück", R.drawable.ic_back10).addCustomAction("ahead", "10 Sekunden vor", R.drawable.ic_ahead10).build(),
        )
        session.setMetadata(
            MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, ui.title ?: "YouTube").putString(MediaMetadata.METADATA_KEY_ARTIST, ui.names)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, (p.duration * 1000).toLong())
                .apply { picture?.takeIf { it.first == p.videoId }?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it.second) } }.build(),
        )
        p.volume?.let(::showVolume)
        getSystemService(NotificationManager::class.java).notify(NOTE, note(ui))
    }

    /** Damit regeln die Lautstärketasten auch bei gesperrtem Handy den Fernseher. */
    private fun showVolume(now: Int) {
        volume?.let { if (it.currentVolume != now) it.currentVolume = now; return }
        volume = object : VolumeProvider(VOLUME_CONTROL_ABSOLUTE, 100, now) {
            override fun onAdjustVolume(direction: Int) { if (direction != 0) remote.changeVolume(direction * 5) }
            override fun onSetVolumeTo(target: Int) = remote.changeVolume(target - (remote.ui.value.player.volume ?: target))
        }.also(session::setPlaybackToRemote)
    }

    private fun note(ui: RemoteUi): Notification {
        val paused = ui.player.status == Status.PAUSED
        fun button(icon: Int, label: String, action: String) = Notification.Action.Builder(
            Icon.createWithResource(this, icon), label,
            PendingIntent.getService(this, action.hashCode(), Intent(this, PlayerService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_tv).setContentTitle(ui.title ?: "YouTube").setContentText(ui.names)
            .setContentIntent(openApp()).setVisibility(Notification.VISIBILITY_PUBLIC).setOnlyAlertOnce(true).setOngoing(!paused)
            .addAction(button(R.drawable.ic_back10, "10 Sekunden zurück", "back"))
            .addAction(button(if (paused) R.drawable.ic_play else R.drawable.ic_pause, if (paused) "Weiter" else "Pause", "toggle"))
            .addAction(button(R.drawable.ic_ahead10, "10 Sekunden vor", "ahead"))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2)).build()
    }

    private fun openApp() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    override fun onDestroy() {
        running = false
        scope.cancel()
        session.release()
        super.onDestroy()
        // Ein wartendes Update wurde aufgeschoben, solange die Steuerung gebraucht wurde.
        if (!BuildConfig.DEBUG && !Updates.visible) Updates.afterLeaving(this)
    }

    companion object {
        private const val CHANNEL = "Steuerung"
        private const val NOTE = 77
        @Volatile var running = false
            private set
    }
}
