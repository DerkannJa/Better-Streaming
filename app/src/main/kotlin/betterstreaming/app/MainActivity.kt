package betterstreaming.app

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import betterstreaming.core.YouTubeLink
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {
    private val remote get() = (application as StreamingApp).remote

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { StreamingTheme { Main(remote) } }
    }

    override fun onStart() {
        super.onStart()
        remote.search() // hält auch die IP des gewählten Fernsehers aktuell
        remote.resumeQuietly()
        Updates.visible = true
        if (!BuildConfig.DEBUG) Updates.finishPending(this)
    }

    override fun onStop() {
        super.onStop()
        Updates.visible = false
        // Beim Verlassen nachsehen: Dann stört der Neustart der App niemanden.
        if (!BuildConfig.DEBUG) Updates.checkNow(this)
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
        remote.ui.value.withPhone -> null // dann stellen die Tasten wie gewohnt das Handy ein
        remote.ui.value.links.values.all { it.player.volume == null } -> null
        keyCode == KeyEvent.KEYCODE_VOLUME_UP -> 5
        keyCode == KeyEvent.KEYCODE_VOLUME_DOWN -> -5
        else -> null
    }
}

private enum class Page(val label: String, val icon: ImageVector) {
    YOUTUBE("YouTube", Icons.Default.SmartDisplay), TITLES("Filme & Serien", Icons.Default.Movie)
}

@Composable
private fun Main(remote: TvRemote) {
    val ui by remote.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val browser = LocalUriHandler.current
    var page by rememberSaveable { mutableStateOf(Page.YOUTUBE) }
    var picking by remember { mutableStateOf(false) }
    var multi by remember { mutableStateOf(false) }
    var waiting by remember { mutableStateOf<YouTubeLink?>(null) }
    LaunchedEffect(Unit) {
        remote.ui.map { it.notice }.distinctUntilChanged().filterNotNull().collect { note ->
            remote.noticeShown()
            // Am Handy öffnet sich etwas nur auf ausdrücklichen Tipp.
            val answer = snackbar.showSnackbar(note.text, note.phoneUrl?.let { "Am Handy" }, duration = if (note.phoneUrl != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (answer == SnackbarResult.ActionPerformed) note.phoneUrl?.let { runCatching { browser.openUri(it) } }
        }
    }
    LaunchedEffect(waiting, picking) {
        val link = waiting ?: return@LaunchedEffect
        if (picking) return@LaunchedEffect
        val now = remote.ui.value
        if (now.selected.isEmpty()) { multi = false; picking = true }
        else if (!now.askFirst(link)) { remote.play(link); waiting = null }
    }
    val phonePlays = ui.withPhone && ui.player.videoId != null
    val fullscreen = phonePlays && LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (!fullscreen) Column {
                Player(ui, remote) { multi = it; picking = true }
                NavigationBar {
                    Page.entries.forEach { p ->
                        NavigationBarItem(page == p, { page = p }, { Icon(p.icon, null) }, label = { Text(p.label) })
                    }
                }
            }
        },
    ) { space ->
        Column(Modifier.padding(space).consumeWindowInsets(space).fillMaxSize()) {
            // Quer gehalten füllt das Video das Handy.
            if (phonePlays) PhonePlayer(ui.shown, remote::report, if (fullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9))
            Box(Modifier.fillMaxWidth().weight(1f)) {
                // Bleibt beim Seitenwechsel bestehen, damit YouTube nicht neu lädt.
                YouTubePage(page == Page.YOUTUBE && !fullscreen, Modifier.fillMaxSize()) { waiting = it }
                if (page == Page.TITLES && !fullscreen) TitlesPage(remote, Modifier.fillMaxSize())
            }
        }
    }
    if (!BuildConfig.DEBUG) AllowUpdates()
    if (picking) TvPicker(ui, remote, multi) { picking = false; if (remote.ui.value.selected.isEmpty()) waiting = null }
    val link = waiting
    if (!picking && link != null && ui.askFirst(link)) {
        PlayChoice(ui.names, onPick = { remote.play(link, it); waiting = null }, onClose = { waiting = null })
    }
}

/** Android verlangt diese Freigabe einmal; danach laufen Updates ohne Zutun. */
@Composable
private fun AllowUpdates() {
    val context = LocalContext.current
    var ask by rememberSaveable { mutableStateOf(!context.packageManager.canRequestPackageInstalls()) }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text("Automatische Updates") },
        text = { Text("Erlaube der App einmal, Updates zu installieren. Danach aktualisiert sie sich selbst.") },
        confirmButton = {
            TextButton({
                ask = false
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
            }) { Text("Erlauben") }
        },
        dismissButton = { TextButton({ ask = false }) { Text("Später") } },
    )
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
    streaming.postMessage(u.href);
  }, true);
  document.addEventListener('play', e => { if (e.target.pause) { e.target.muted = true; e.target.pause(); } }, true);
})();
"""

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun YouTubePage(visible: Boolean, modifier: Modifier, onVideo: (YouTubeLink) -> Unit) {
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
                WebViewCompat.addWebMessageListener(this, "streaming", origins) { _, message, _, mainFrame, _ ->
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
    BackHandler(visible && canGoBack) { web.goBack() }
    AndroidView({ web }, modifier, update = { it.visibility = if (visible) View.VISIBLE else View.GONE })
}
