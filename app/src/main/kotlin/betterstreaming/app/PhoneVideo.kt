package betterstreaming.app

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import betterstreaming.core.WebVideo

internal fun phoneItem(video: WebVideo, address: String) = MediaItem.Builder().setUri(address).apply { if (video.hls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()

/** Webvideo auf dem Handy selbst, mit Zeitstrahl und Sprüngen des Players. Geht die App zu, pausiert es. */
@Composable
fun PhoneVideo(video: WebVideo, address: String, onProblem: (String) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val problem by rememberUpdatedState(onProblem)
    val player = remember(address) {
        ExoPlayer.Builder(context).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            setHandleAudioBecomingNoisy(true)
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) = problem(error.errorCodeName.removePrefix("ERROR_CODE_"))
            })
            setMediaItem(phoneItem(video, address))
            prepare()
            play()
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }
    Box(modifier) {
        AndroidView({ PlayerView(it).apply { keepScreenOn = true } }, Modifier.matchParentSize(), update = { it.player = player })
        IconButton(onClose, Modifier.align(Alignment.TopEnd)) { Icon(Icons.Default.Close, "Video schließen", tint = Color.White) }
    }
}

/** Vollbild, wenn eine Webseite es für ihr Video verlangt. */
internal class PageFullscreen(private val activity: Activity?) : WebChromeClient() {
    private var shown: View? = null
    private var leave: CustomViewCallback? = null
    var open by mutableStateOf(false)
        private set

    private fun bars() = activity?.window?.let { WindowCompat.getInsetsController(it, it.decorView) }

    override fun onShowCustomView(view: View, callback: CustomViewCallback) {
        val root = activity?.window?.decorView as? FrameLayout
        if (root == null || shown != null) return callback.onCustomViewHidden()
        shown = view; leave = callback; open = true
        view.setBackgroundColor(android.graphics.Color.BLACK)
        view.keepScreenOn = true
        root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        bars()?.apply { systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; hide(WindowInsetsCompat.Type.systemBars()) }
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    override fun onHideCustomView() = close()

    fun close() {
        val view = shown ?: return
        shown = null; open = false
        (activity?.window?.decorView as? FrameLayout)?.removeView(view)
        bars()?.show(WindowInsetsCompat.Type.systemBars())
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        leave?.onCustomViewHidden(); leave = null
    }
}
