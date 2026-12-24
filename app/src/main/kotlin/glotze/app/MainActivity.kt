package glotze.app

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.KeyEvent
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import glotze.core.YouTubeLink

class MainActivity : ComponentActivity() {
    private val remote get() = (application as GlotzeApp).remote

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { GlotzeTheme { Main(remote) } }
    }

    override fun onStart() {
        super.onStart()
        remote.search() // hält auch die IP des gewählten Fernsehers aktuell
        remote.resumeQuietly()
    }

    /** Lautstärketasten regeln den Fernseher, solange er eine Lautstärke meldet. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val step = volumeStep(keyCode) ?: return super.onKeyDown(keyCode, event)
        remote.changeVolume(step)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent) =
        volumeStep(keyCode) != null || super.onKeyUp(keyCode, event)

    private fun volumeStep(keyCode: Int): Int? = when {
        remote.ui.value.player.volume == null -> null
        keyCode == KeyEvent.KEYCODE_VOLUME_UP -> 5
        keyCode == KeyEvent.KEYCODE_VOLUME_DOWN -> -5
        else -> null
    }
}

@Composable
private fun Main(remote: TvRemote) {
    val ui by remote.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var picking by remember { mutableStateOf(false) }
    var waiting by remember { mutableStateOf<YouTubeLink?>(null) }
    LaunchedEffect(ui.message) { ui.message?.let { remote.messageShown(); snackbar.showSnackbar(it) } }
    LaunchedEffect(waiting, ui.selected) {
        val link = waiting ?: return@LaunchedEffect
        val now = remote.ui.value
        if (now.selected == null) picking = true
        else if (!now.askFirst(link)) { remote.play(link); waiting = null }
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = { Player(ui, remote) { picking = true } },
    ) { space ->
        YouTubePage(Modifier.padding(space).consumeWindowInsets(space).fillMaxSize()) { waiting = it }
    }
    if (picking) TvPicker(ui, remote) { picking = false; if (remote.ui.value.selected == null) waiting = null }
    val link = waiting
    if (!picking && link != null && ui.selected != null && ui.askFirst(link)) {
        PlayChoice(ui.selected!!.name, onPick = { remote.play(link, it); waiting = null }, onClose = { waiting = null })
    }
}

private const val HOME = "https://m.youtube.com/"

/** Fängt Klicks auf Videos ab, bevor YouTube seinen eigenen Player öffnet, und hält jedes Video auf dem Handy an. */
private const val CATCH_VIDEOS = """
(() => {
  if (window.top !== window) return;
  const isVideo = u => /^\/(watch|shorts\/|live\/)/.test(u.pathname);
  document.addEventListener('click', e => {
    const a = e.target.closest && e.target.closest('a[href]');
    if (!a) return;
    const u = new URL(a.href, location.href);
    if (!/(^|\.)youtube\.com$/.test(u.hostname) || !isVideo(u)) return;
    e.preventDefault(); e.stopImmediatePropagation();
    glotze.postMessage(u.href);
  }, true);
  document.addEventListener('play', e => { if (e.target.pause) { e.target.muted = true; e.target.pause(); } }, true);
})();
"""

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun YouTubePage(modifier: Modifier, onVideo: (YouTubeLink) -> Unit) {
    val send by rememberUpdatedState(onVideo)
    var canGoBack by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val web = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            val origins = setOf("https://m.youtube.com", "https://www.youtube.com")
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            ) {
                WebViewCompat.addWebMessageListener(this, "glotze", origins) { _, message, _, mainFrame, _ ->
                    if (mainFrame) message.data?.let(YouTubeLink::parse)?.let { send(it) }
                }
                WebViewCompat.addDocumentStartJavaScript(this, CATCH_VIDEOS, origins)
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.url.scheme != "https") return true // u. a. Sprünge in die YouTube-App
                    if (!request.isForMainFrame) return false
                    val link = YouTubeLink.parse(request.url.toString())?.takeIf { it.videoId != null } ?: return false
                    send(link)
                    return true
                }

                override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                    canGoBack = view.canGoBack()
                    // Falls YouTube selbst zu einem Video springt (z. B. Suchvorschlag): zurück und an den Fernseher.
                    val link = YouTubeLink.parse(url)?.takeIf { it.videoId != null } ?: return
                    if (view.canGoBack()) view.goBack() else view.loadUrl(HOME)
                    send(link)
                }
            }
            loadUrl(HOME)
        }
    }
    DisposableEffect(Unit) { onDispose { web.destroy() } }
    BackHandler(canGoBack) { web.goBack() }
    AndroidView({ web }, modifier)
}
