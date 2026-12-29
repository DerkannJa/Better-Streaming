package betterstreaming.app

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import betterstreaming.core.PhoneSync
import betterstreaming.core.PlayerState.Status
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

/** Führt einen Befehl aus und meldet „Stelle,pausiert“; leer, solange nichts abspielbar ist, „fehler“ bei gesperrtem Einbetten. */
internal const val PHONE_SCRIPT = """
((command, seek) => {
  if (document.querySelector('.ytp-error')) return 'fehler';
  const v = document.querySelector('video');
  if (!v || v.readyState < 3) return '';
  if (seek !== null) v.currentTime = seek;
  if (command === 'play') v.play().catch(() => {});
  if (command === 'pause') v.pause();
  return v.currentTime + ',' + (v.paused ? 1 : 0);
})"""

/** Dasselbe Video auf dem Handy. Folgt dem Fernseher bei Pause, Sprung und Videowechsel. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PhonePlayer(tv: LinkState, onProblem: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val current by rememberUpdatedState(tv)
    val web = remember {
        fullPage(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            keepScreenOn = true
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            // Links im Player würden vom Video wegführen.
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.isForMainFrame
            }
        }
    }
    DisposableEffect(Unit) { onDispose { web.destroy() } }

    suspend fun ask(command: String?, seek: Double?): String = suspendCancellableCoroutine { next ->
        val name = command?.let { "'$it'" } ?: "null"
        web.evaluateJavascript("$PHONE_SCRIPT($name, ${seek ?: "null"})") { next.resume(it.orEmpty().trim('"')) }
    }

    val video = tv.player.videoId
    LaunchedEffect(video) {
        if (video == null) { web.loadUrl("about:blank"); return@LaunchedEffect }
        val sync = PhoneSync()
        web.loadUrl(
            "https://www.youtube.com/embed/$video?autoplay=1&playsinline=1&controls=0&fs=0&rel=0&start=${current.positionNow().toInt()}",
            // YouTube verlangt für eingebettete Videos in Apps die App-Kennung als Referer.
            mapOf("Referer" to "https://${context.packageName}"),
        )
        var applied: Status? = null
        var reportedAt = 0L
        var rest = 0
        while (true) {
            delay(1_000)
            val now = current
            if (now.positionAt != reportedAt) { reportedAt = now.positionAt; sync.tvJumped(); rest = 0 }
            val wanted = now.player.status
            val command = when {
                wanted == applied -> null
                wanted == Status.PLAYING -> "play"
                wanted == Status.PAUSED -> "pause"
                else -> null
            }
            val answer = ask(command, if (command == "pause") now.positionNow() else null)
            if (answer == "fehler") {
                onProblem("Dieses Video erlaubt YouTube nicht zum Mitschauen am Handy")
                return@LaunchedEffect
            }
            val at = answer.substringBefore(',').toDoubleOrNull() ?: continue
            if (command != null) applied = wanted
            // Wer am Handy selbst pausiert, bleibt pausiert, bis der Fernseher wieder startet.
            if (wanted != Status.PLAYING || (command == null && answer.endsWith(",1"))) continue
            if (rest > 0) { rest--; continue }
            sync.target(now.positionNow(), at)?.let { ask(null, it); rest = 3 }
        }
    }
    AndroidView({ web }, modifier)
}
