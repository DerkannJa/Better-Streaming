package betterstreaming.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import betterstreaming.core.MyAnimeList
import betterstreaming.core.YouTubeLink
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {
    private val remote get() = (application as StreamingApp).remote
    private var page by mutableStateOf(Page.YOUTUBE)
    private var pick by mutableStateOf(false)
    private var keys by mutableStateOf(false)
    private var shared by mutableStateOf<SharedPage?>(null)
    private var start by mutableStateOf<YouTubeLink?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        page = savedInstanceState?.getString("page")?.let(Page::valueOf) ?: Page.YOUTUBE
        if (savedInstanceState == null) openList(intent)
        setContent { StreamingTheme { Main(remote, page, pick, { pick = it }, keys, { keys = it }, shared, { shared = SharedPage(it, System.nanoTime(), play = false); page = Page.WEB }, start, { start = null }) { page = it } } }
        if (!BuildConfig.DEBUG && savedInstanceState == null) {
            Updates.news(this)?.let(remote::report)
            installIfAsked(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openList(intent)
        installIfAsked(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("page", page.name)
    }

    /** Kommt von Meldungen, Widget und Schnellkachel. */
    private fun openList(intent: Intent) {
        if (intent.action == Watchlist.OPEN) { Folds.open(this, intent.getStringArrayExtra(Folds.EXTRA)?.toList() ?: listOf("merken")); page = Page.TITLES }
        if (intent.action == PICK) pick = true
        if (intent.action == REMOTE) keys = true
        if (intent.action == PLAY) start = YouTubeLink.parse(intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty())
        if (intent.action == WEB) intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.startsWith("https://") || it.startsWith("http://") }?.let { shared = SharedPage(it, System.nanoTime()); page = Page.WEB }
        // Rückkehr von der Anmeldung im Browser.
        if (intent.dataString?.startsWith(MyAnimeList.REDIRECT) == true) { (application as StreamingApp).anime.finish(intent.dataString!!); Folds.open(this, listOf("anime")); page = Page.TITLES }
    }

    /** Kommt von der Meldung „Update ist bereit“. */
    private fun installIfAsked(intent: Intent) {
        if (!BuildConfig.DEBUG && intent.action == Updates.INSTALL) Updates.start(this, Updates.Trigger.MANUAL)
    }

    override fun onStart() {
        super.onStart()
        remote.detect() // hält auch die IP des gewählten Fernsehers aktuell
        Updates.visible = true
        (application as StreamingApp).fire.wake()
        if (!BuildConfig.DEBUG) Updates.start(this, Updates.Trigger.OPEN)
    }

    override fun onStop() {
        super.onStop()
        Updates.visible = false
        remote.left()
        if (!BuildConfig.DEBUG) Updates.afterLeaving(this)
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

    companion object { const val PICK = "betterstreaming.PICK"; const val WEB = "betterstreaming.WEB"; const val PLAY = "betterstreaming.PLAY"; const val REMOTE = "betterstreaming.REMOTE" }
}

private enum class Page(val label: String, val icon: ImageVector) {
    YOUTUBE("YouTube", Icons.Default.SmartDisplay), TITLES("Filme & Serien", Icons.Default.Movie), WEB("Web", Icons.Default.Language)
}

@Composable
private fun Main(remote: TvRemote, page: Page, picking: Boolean, onPicking: (Boolean) -> Unit, keys: Boolean, onKeys: (Boolean) -> Unit, shared: SharedPage?, onRead: (String) -> Unit, start: YouTubeLink?, onStarted: () -> Unit, onPage: (Page) -> Unit) {
    val ui by remote.ui.collectAsStateWithLifecycle()
    val app = LocalContext.current.applicationContext as StreamingApp
    var webHome by remember { mutableIntStateOf(0) }
    // „Zurück“ führt durch die zuletzt besuchten Seiten, zuletzt zu YouTube. Steht vorn, damit die Seiten selbst Vorrang haben.
    val trail = remember { mutableStateListOf<Page>() }
    var last by remember { mutableStateOf(page) }
    LaunchedEffect(page) { if (page != last) { trail.removeAll { it == last || it == page }; trail += last; last = page } }
    fun back() { last = trail.removeLastOrNull() ?: Page.YOUTUBE; onPage(last) }
    BackHandler(trail.isNotEmpty() || page != Page.YOUTUBE) { back() }
    val titles = remember { TitlesMemory() }
    val kept = rememberSaveableStateHolder()
    val webUi by app.webCast.ui.collectAsStateWithLifecycle()
    val fireUi by app.fire.ui.collectAsStateWithLifecycle()
    val launcher by app.projectivy.ui.collectAsStateWithLifecycle()
    LaunchedEffect(ui.fireTvs.map { it.host }) { ui.fireTvs.firstOrNull()?.let(app.projectivy::check) }
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var search by remember { mutableStateOf<String?>(null) }
    var waiting by remember { mutableStateOf<YouTubeLink?>(null) }
    // Am Handy läuft das Video auf YouTubes eigener Seite, also mit deinem Konto.
    var here by remember { mutableStateOf<YouTubeLink?>(null) }
    LaunchedEffect(start) { if (start != null) { waiting = start; onStarted() } }
    LaunchedEffect(ui.asking) { if (ui.asking) onPicking(true) }
    LaunchedEffect(ui.phone) { if (!ui.phone && app.webCast.ui.value.local != null) app.webCast.stop() }
    LaunchedEffect(Unit) {
        remote.ui.map { it.notice }.distinctUntilChanged().filterNotNull().collect { note ->
            remote.noticeShown()
            val phone = note.phone
            if (phone != null && note.direct) {
                Toast.makeText(context.applicationContext, note.text, Toast.LENGTH_LONG).show()
                PhoneApps.open(context, phone)
                return@collect
            }
            // Am Handy spielt nur auf ausdrücklichen Tipp etwas ab.
            val answer = snackbar.showSnackbar(note.text, phone?.let { "App am Handy" }, duration = if (phone != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (answer == SnackbarResult.ActionPerformed && phone != null) PhoneApps.open(context, phone)
        }
    }
    LaunchedEffect(waiting, picking) {
        val link = waiting ?: return@LaunchedEffect
        if (picking) return@LaunchedEffect
        if (remote.ui.value.detecting) remote.report("Suche Geräte …")
        val now = remote.ui.first { !it.detecting }
        if (!now.ready) onPicking(true)
        else if (now.phone) { here = link; waiting = null; onPage(Page.YOUTUBE) }
        else if (!now.askFirst(link)) { remote.play(link); waiting = null }
    }
    val phonePlays = ui.withPhone && ui.player.videoId != null
    val local = webUi.local
    val fullscreen = (phonePlays || local != null) && LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (!fullscreen) Column {
                UpdateBar()
                launcher?.let { LauncherBar(it, app.projectivy::start) }
                Player(ui, remote)
                if (local == null) WebPlayer(webUi, app.webCast)
                if (webUi.video == null) fireUi?.let { FirePlayer(it, app.fire::press, app.fire::toggle, app.fire::hold) { onKeys(true) } }
                ShortNavigationBar {
                    Page.entries.forEach { p ->
                        ShortNavigationBarItem(page == p, { if (p == Page.WEB && page == p) webHome++ else onPage(p) }, { Icon(p.icon, null) }, { Text(p.label) }, iconPosition = NavigationItemIconPosition.Start)
                    }
                }
            }
        },
    ) { space ->
        Column(Modifier.padding(space).consumeWindowInsets(space).fillMaxSize()) {
            // Quer gehalten füllt das Video das Handy.
            if (phonePlays) PhonePlayer(ui.shown, remote::report, if (fullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9))
            webUi.video?.let { v -> if (local != null) PhoneVideo(v, local, remote::report, { app.webCast.stop() }, if (fullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9)) }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                // Bleibt beim Seitenwechsel bestehen, damit YouTube nicht neu lädt.
                var cast by remember { mutableStateOf(CastSpot()) }
                YouTubePage(page == Page.YOUTUBE && !fullscreen, search, ui.phone, here, { here = null }, Modifier.fillMaxSize(), { cast = it }, remote::accountSeen) { waiting = it }
                // Sitzt in YouTubes Kopfzeile neben deren Knöpfen.
                if (page == Page.YOUTUBE && !fullscreen && cast.end >= 0) {
                    CastButton(ui, Modifier.align(Alignment.TopEnd).padding(end = cast.end.dp), cast.dark) { onPicking(true) }
                }
                // Entsteht erst beim ersten Besuch und bleibt dann stehen.
                var webUsed by remember { mutableStateOf(false) }
                if (page == Page.WEB) webUsed = true
                if (webUsed) WebPage(page == Page.WEB && !fullscreen, shared, webHome, remote, app.webCast, Modifier.fillMaxSize(), { onPicking(true) }, ::back) { waiting = it }
                if (page == Page.TITLES && !fullscreen) kept.SaveableStateProvider("titel") { TitlesPage(remote, app.watchlist, Modifier.fillMaxSize(), app.anime, app.resume, app.series, { search = "${it.name} ${it.year ?: ""} Trailer deutsch"; onPage(Page.YOUTUBE) }, titles, onRead) {
                    Row {
                        if (ui.fireTvs.isNotEmpty()) RemoteButton(ui, remote) { open -> IconButton(open) { Icon(Icons.Default.SettingsRemote, "Fernbedienung") } }
                        CastButton(ui) { onPicking(true) }
                    }
                } }
            }
        }
    }
    if (!BuildConfig.DEBUG) { AllowUpdates(); AskUpdate() }
    if (keys && ui.fireTvs.isNotEmpty()) RemoteSheet(ui, remote) { onKeys(false) }
    if (picking) TvPicker(ui, remote) { onPicking(false); remote.asked(); if (!remote.ui.value.ready) waiting = null }
    val link = waiting
    if (!picking && link != null && ui.askFirst(link)) {
        PlayChoice(ui.names, onPick = { remote.play(link, it); waiting = null }, onClose = { waiting = null })
    }
}

/** Zwei Freigaben, je einmal: Updates installieren und darüber Bescheid geben. */
@Composable
private fun AllowUpdates() {
    val context = LocalContext.current
    var ask by rememberSaveable { mutableStateOf(!context.packageManager.canRequestPackageInstalls()) }
    var askNotify by rememberSaveable { mutableStateOf(!Updates.mayNotify(context)) }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text("Automatische Updates") },
        text = { Text("Erlaube der App einmal, Updates zu installieren. Danach aktualisiert sie sich selbst.") },
        confirmButton = { TextButton({ ask = false; Updates.askForPermission(context) }) { Text("Erlauben") } },
        dismissButton = { TextButton({ ask = false }) { Text("Später") } },
    ) else if (askNotify) LaunchedEffect(Unit) {
        askNotify = false
        if (Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

private const val HOME = "https://m.youtube.com/"

/**
 * Meldet, wo in YouTubes Kopfzeile Platz für das Cast-Symbol ist: „cast:Abstand von rechts:dunkel“, -1 für keinen.
 * Außerdem, ob Runterziehen gerade ein eigenes Menü der Seite scrollt.
 */
internal const val WATCH_PAGE = """
(() => {
  if (window.top !== window) return;
  let last = null;
  // Die Kopfzeile lässt Berührungen durch: Nach dem Scrollen liegt dort Seiteninhalt. Belegt ist der Platz nur durch etwas Festes, z. B. ein Menü.
  const covers = at => { for (let n = at; n && n.nodeType === 1; n = n.parentElement) if (getComputedStyle(n).position === 'fixed') return true; return false; };
  const place = () => {
    const bar = document.getElementById('header-bar');
    if (!bar) return '48:true';
    // Sprachsuche geht hier mangels Mikrofonfreigabe nicht; ihr Platz wird frei.
    const voice = bar.querySelector('.non-search-mode .mobile-topbar-header-voice-search-button');
    if (voice) voice.style.visibility = 'hidden';
    const button = bar.querySelector('.topbar-button-search-button') || bar.querySelector('button:last-of-type');
    const ink = button ? getComputedStyle(button).color.match(/\d+/g).map(Number) : [255];
    const dark = ink[0] > 127;
    let end = -1;
    if (bar.getBoundingClientRect().top > -1) for (const e of [48, 96]) {
      const at = document.elementFromPoint(innerWidth - e - 24, 24);
      if (at && !(bar.contains(at) ? at.closest('a[href], button, input, form') : covers(at))) { end = e; break; }
    }
    return end + ':' + dark;
  };
  const look = () => {
    const now = place();
    if (now !== last) { last = now; streaming.postMessage('cast:' + now); }
  };
  setInterval(look, 300);
  // Welches der angemeldeten Konten gilt; ein Chromecast hat kein eigenes.
  addEventListener('DOMContentLoaded', () => {
    const of = k => String((window.ytcfg && ytcfg.get && ytcfg.get(k)) || '');
    if (of('LOGGED_IN') === 'true') streaming.postMessage('account:' + [of('SESSION_INDEX'), of('DELEGATED_SESSION_ID'), of('ID_TOKEN')].join('|'));
  });
  addEventListener('scroll', look, { passive: true });
  document.addEventListener('touchstart', e => {
    let inner = false;
    for (let n = e.target; n && n.nodeType === 1 && n !== document.body && n !== document.documentElement; n = n.parentElement) {
      if (n.scrollHeight > n.clientHeight + 1 && /auto|scroll/.test(getComputedStyle(n).overflowY)) { inner = true; break; }
    }
    streaming.postMessage('pull:' + !inner);
  }, { capture: true, passive: true });
})();
"""

/**
 * Fängt Klicks auf Videos ab, bevor YouTube seinen eigenen Player öffnet, und hält jedes Video auf dem Handy an.
 * [phone]: Das Handy ist das Ziel, dann spielt die Seite selbst, aber nur ein geöffnetes Video. Lässt sich auf einer offenen Seite umschalten.
 */
internal fun catchVideos(phone: Boolean) = """
(() => {
  if (window.top !== window) return;
  const known = window.bsPhone !== undefined;
  window.bsPhone = $phone;
  if (known) return;
  const isVideo = u => /^\/(watch|shorts\/|live\/)/.test(u.pathname);
  document.addEventListener('click', e => {
    if (window.bsPhone) return;
    const a = e.target.closest && e.target.closest('a[href]');
    if (!a) return;
    const u = new URL(a.href, location.href);
    if (!/(^|\.)youtube\.com$/.test(u.hostname) || !isVideo(u)) return;
    e.preventDefault(); e.stopImmediatePropagation();
    streaming.postMessage(u.href);
  }, true);
  document.addEventListener('play', e => { if (e.target.pause && !(window.bsPhone && isVideo(location))) { e.target.muted = true; e.target.pause(); } }, true);
})();
"""

/** Platz des Cast-Symbols in YouTubes Kopfzeile: Abstand vom rechten Rand in dp, negativ = ausgeblendet. */
internal data class CastSpot(val end: Int = 48, val dark: Boolean = true) {
    companion object {
        fun parse(message: String): CastSpot? {
            val (end, dark) = message.removePrefix("cast:").split(':').takeIf { it.size == 2 } ?: return null
            return CastSpot(end.toIntOrNull() ?: return null, dark == "true")
        }
    }
}

/** Runterziehen am Seitenanfang lädt neu. */
private class Pull(context: Context) : SwipeRefreshLayout(context) {
    var allowed = true

    init {
        setColorSchemeColors(0xFFFFD166.toInt())
        setProgressBackgroundColorSchemeColor(0xFF262C34.toInt())
    }

    override fun canChildScrollUp() = !allowed || super.canChildScrollUp()
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun YouTubePage(visible: Boolean, search: String?, phone: Boolean, here: YouTubeLink?, onHere: () -> Unit, modifier: Modifier, onCastSpot: (CastSpot) -> Unit, onAccount: (String) -> Unit, onVideo: (YouTubeLink) -> Unit) {
    val moveCast by rememberUpdatedState(onCastSpot)
    val send by rememberUpdatedState(onVideo)
    val seeAccount by rememberUpdatedState(onAccount)
    var canGoBack by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val pull = remember { Pull(context) }
    val full = remember { PageFullscreen(context as? Activity) }
    val hereNow by rememberUpdatedState(phone)
    var catcher by remember { mutableStateOf<ScriptHandler?>(null) }
    val origins = remember { setOf("https://m.youtube.com", "https://www.youtube.com") }
    val web = remember {
        fullPage(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            ) {
                WebViewCompat.addWebMessageListener(this, "streaming", origins) { _, message, _, mainFrame, _ ->
                    val data = message.data
                    when {
                        !mainFrame || data == null -> Unit
                        data.startsWith("cast:") -> CastSpot.parse(data)?.let(moveCast)
                        data.startsWith("account:") -> seeAccount(data)
                        data.startsWith("pull:") -> pull.allowed = data == "pull:true"
                        else -> YouTubeLink.parse(data)?.let { send(it) }
                    }
                }
                catcher = WebViewCompat.addDocumentStartJavaScript(this, catchVideos(phone), origins)
                WebViewCompat.addDocumentStartJavaScript(this, WATCH_PAGE, origins)
            }
            webChromeClient = full
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.url.scheme != "https") return true // u. a. Sprünge in die YouTube-App
                    if (!request.isForMainFrame || hereNow) return false
                    val link = YouTubeLink.parse(request.url.toString())?.takeIf { it.videoId != null } ?: return false
                    send(link)
                    return true
                }

                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    pull.allowed = true
                    moveCast(CastSpot()) // bis die neue Seite selbst etwas meldet
                }

                override fun onPageCommitVisible(view: WebView, url: String) { pull.isRefreshing = false }
                override fun onPageFinished(view: WebView, url: String) { pull.isRefreshing = false }

                override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                    canGoBack = view.canGoBack()
                    if (hereNow) return
                    // Falls YouTube selbst zu einem Video springt (z. B. Suchvorschlag): zurück und an den Fernseher.
                    val link = YouTubeLink.parse(url)?.takeIf { it.videoId != null } ?: return
                    if (view.canGoBack()) view.goBack() else view.loadUrl(HOME)
                    send(link)
                }
            }
            loadUrl(HOME)
        }.also { web ->
            pull.addView(web)
            pull.setOnRefreshListener {
                web.reload()
                if (!BuildConfig.DEBUG) Updates.start(context, Updates.Trigger.OPEN)
            }
        }
    }
    DisposableEffect(Unit) { onDispose { full.close(); web.destroy() } }
    var was by remember { mutableStateOf(phone) }
    LaunchedEffect(phone) {
        web.settings.mediaPlaybackRequiresUserGesture = !phone
        if (phone == was) return@LaunchedEffect
        was = phone
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) { catcher?.remove(); catcher = WebViewCompat.addDocumentStartJavaScript(web, catchVideos(phone), origins) }
        web.evaluateJavascript(catchVideos(phone), null)
        // Zurück am Fernseher soll das Video hier nicht weiterlaufen.
        if (!phone) { full.close(); if (YouTubeLink.parse(web.url.orEmpty())?.videoId != null) web.loadUrl(HOME) }
    }
    LaunchedEffect(here) {
        if (here == null) return@LaunchedEffect
        web.loadUrl(HOME + "watch?v=${here.videoId}" + (here.listId?.let { "&list=" + Uri.encode(it) } ?: "") + if (here.startSeconds > 0) "&t=${here.startSeconds}s" else "")
        onHere()
    }
    LaunchedEffect(visible) { if (!visible) web.evaluateJavascript("document.querySelectorAll('video').forEach(v => v.pause())", null) }
    LaunchedEffect(search) { if (search != null) web.loadUrl(HOME + "results?search_query=" + Uri.encode(search)) }
    BackHandler(visible && canGoBack) { web.goBack() }
    BackHandler(full.open) { full.close() }
    AndroidView({ pull }, modifier, update = { it.visibility = if (visible) View.VISIBLE else View.GONE })
}
