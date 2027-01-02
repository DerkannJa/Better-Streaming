package betterstreaming.app

import androidx.compose.ui.unit.Density
import android.Manifest
import android.annotation.SuppressLint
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
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.WebViewCompat
import betterstreaming.core.MyAnimeList
import betterstreaming.core.YouTubeLink
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val remote get() = (application as StreamingApp).remote
    private var page by mutableStateOf(Page.YOUTUBE)
    private var pick by mutableStateOf(false)
    private var keys by mutableStateOf(false)
    private var shared by mutableStateOf<SharedPage?>(null)
    private var visit by mutableStateOf<SharedPage?>(null)
    private var start by mutableStateOf<YouTubeLink?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        page = savedInstanceState?.getString("page")?.let(Page::valueOf) ?: Page.YOUTUBE
        if (savedInstanceState == null) openList(intent)
        setContent { StreamingTheme { Main(remote, page, pick, { pick = it }, keys, { keys = it }, shared, { shared = SharedPage(it, System.nanoTime(), play = false); page = Page.WEB }, start, { start = null }, visit, { visit = it }) { page = it } } }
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
        // YouTube-Link aus einer anderen App.
        if (intent.action == Intent.ACTION_VIEW && YouTubeLinks.ours(intent.dataString)) {
            val url = intent.dataString!!
            page = Page.YOUTUBE
            YouTubeLink.parse(url)?.takeIf { it.videoId != null }?.let { start = it } ?: run { visit = SharedPage(YouTubeLinks.mobile(url), System.nanoTime()) }
        }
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
private fun Main(remote: TvRemote, page: Page, picking: Boolean, onPicking: (Boolean) -> Unit, keys: Boolean, onKeys: (Boolean) -> Unit, shared: SharedPage?, onRead: (String) -> Unit, start: YouTubeLink?, onStarted: () -> Unit, visit: SharedPage?, onVisit: (SharedPage) -> Unit, onPage: (Page) -> Unit) {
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
    var settings by rememberSaveable { mutableStateOf(false) }
    // Führt etwas auf eine andere Seite, etwa eine Meldung, liegt sonst noch das Einstellungsblatt darüber.
    val arrived = remember { booleanArrayOf(false) }
    LaunchedEffect(page, shared, visit, Folds.changes) { if (arrived[0]) settings = false; arrived[0] = true }
    val kept = rememberSaveableStateHolder()
    val webUi by app.webCast.ui.collectAsStateWithLifecycle()
    val fireUi by app.fire.ui.collectAsStateWithLifecycle()
    val launcher by app.projectivy.ui.collectAsStateWithLifecycle()
    LaunchedEffect(ui.fireTvs.map { it.host }) { ui.fireTvs.firstOrNull()?.let(app.projectivy::check) }
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var waiting by remember { mutableStateOf<YouTubeLink?>(null) }
    // Am Handy läuft das Video auf YouTubes eigener Seite, also mit deinem Konto.
    var here by remember { mutableStateOf<YouTubeLink?>(null) }
    LaunchedEffect(start) { if (start != null) { waiting = start; onStarted() } }
    LaunchedEffect(ui.asking) { if (ui.asking) onPicking(true) }
    var turn by remember { mutableIntStateOf(0) }
    var small by remember { mutableStateOf(false) }
    val tube = remember { arrayOf(TubeState()) }
    LaunchedEffect(ui.phone, ui.selected) {
        if (ui.phone) return@LaunchedEffect
        if (app.webCast.ui.value.local != null) app.webCast.stop()
        // Vom Handy an den Fernseher: weiter an derselben Stelle.
        if (here != null) { if (ui.ready) waiting = tube[0].link() ?: here; here = null }
    }
    LaunchedEffect(here) { remote.phoneBusy = here != null; if (here != null && app.webCast.ui.value.local != null) app.webCast.stop() }
    LaunchedEffect(webUi.local) { if (webUi.local != null) here = null }
    LaunchedEffect(page) { if (page != Page.YOUTUBE) small = true }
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
    // Ein Standardgerät, das erst jetzt eingeschaltet wird, soll auch bei offener App auffallen.
    LifecycleStartEffect(Unit) { val job = scope.launch { while (true) { delay(20_000); remote.lookAgain() } }; onStopOrDispose { job.cancel() } }
    LaunchedEffect(waiting, picking) {
        val link = waiting ?: return@LaunchedEffect
        if (picking) return@LaunchedEffect
        if (remote.ui.value.detecting) remote.report("Suche Geräte …")
        val now = remote.ui.first { !it.detecting }
        if (!now.ready) onPicking(true)
        else if (now.phone) { here = link; turn++; tube[0] = TubeState(); small = false; waiting = null; onPage(Page.YOUTUBE) }
        else if (!now.askFirst(link)) { remote.play(link); waiting = null }
    }
    val phonePlays = ui.withPhone && ui.player.videoId != null
    val local = webUi.local
    val fullscreen = (phonePlays || local != null) && LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Ab Tablet-Größe steht die Navigation als Seitenleiste links (Geräteregeln: 760 x 560).
    val wide = LocalConfiguration.current.screenWidthDp >= 760 && LocalConfiguration.current.screenHeightDp >= 560
    // Wenig Platz oder große Schrift: Symbol über dem Text.
    val stacked = LocalConfiguration.current.screenWidthDp < 360 || LocalDensity.current.fontScale > 1.15f
    fun tap(p: Page) { val covered = settings; settings = false; if (p == Page.YOUTUBE && page == p) small = true; if (p == Page.WEB && page == p && !covered) webHome++ else onPage(p) }
    // Das kleine Video liegt über den Menüs, das große darunter.
    val sheets = remember { Sheets() }
    var area by remember { mutableStateOf(PaddingValues()) }
    var tubeHeight by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val floor = sheets.top?.let { it - with(density) { (area.calculateTopPadding() + 8.dp).toPx() } }
    CompositionLocalProvider(LocalSheets provides sheets) { SideNav(wide && !fullscreen, page, { tap(it) }, Modifier.pageGround(page == Page.TITLES && !settings)) { Box(Modifier.fillMaxSize()) {
    Scaffold(
        // Der Grund wird darunter gemalt, damit er die Farbe des Covers annehmen kann.
        containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (!fullscreen) Column {
                UpdateBar()
                launcher?.let { LauncherBar(it, app.projectivy::start) }
                Player(ui, remote)
                if (local == null) WebPlayer(webUi, app.webCast)
                if (webUi.video == null) fireUi?.let { FirePlayer(it, app.fire::press, app.fire::toggle, app.fire::hold) { onKeys(true) } }
                if (!wide) ShortNavigationBar(containerColor = Color.Transparent) {
                    Page.entries.forEach { p ->
                        ShortNavigationBarItem(page == p, { tap(p) }, { Icon(p.icon, null) }, { NavLabel(p.label) }, iconPosition = if (stacked) NavigationItemIconPosition.Top else NavigationItemIconPosition.Start)
                    }
                }
            }
        },
    ) { space ->
        SideEffect { area = space }
        Column(Modifier.padding(space).consumeWindowInsets(space).fillMaxSize()) {
            // Quer gehalten füllt das Video das Handy.
            if (phonePlays) PhonePlayer(ui.shown, remote::report, if (fullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9))
            webUi.video?.let { v -> if (local != null) PhoneVideo(v, local, app.webCast::failed, { app.webCast.stop() }, if (fullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9)) }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                // Bleibt beim Seitenwechsel bestehen, damit YouTube nicht neu lädt.
                var bare by remember { mutableStateOf(!pageScripts) }
                YouTubePage(page == Page.YOUTUBE && !fullscreen, visit, ui, Modifier.fillMaxSize(), { bare = it }, { onPicking(true) }, remote::accountSeen) { waiting = it }
                // Sonst sitzt das Symbol in YouTubes Kopfzeile, siehe CAST_IN_PAGE.
                if (page == Page.YOUTUBE && !fullscreen && bare) CastButton(ui, Modifier.align(Alignment.TopEnd).padding(end = 48.dp)) { onPicking(true) }
                // Entsteht erst beim ersten Besuch und bleibt dann stehen.
                var webUsed by remember { mutableStateOf(false) }
                if (page == Page.WEB) webUsed = true
                if (webUsed) WebPage(page == Page.WEB && !fullscreen, shared, webHome, remote, app.webCast, Modifier.fillMaxSize(), { onPicking(true) }, ::back) { waiting = it }
                if (page == Page.TITLES && !fullscreen) kept.SaveableStateProvider("titel") { TitlesPage(remote, app.watchlist, Modifier.align(Alignment.TopCenter).widthIn(max = 1240.dp).fillMaxSize(), app.anime, app.resume, app.series, { onVisit(SharedPage(HOME + "results?search_query=" + Uri.encode("${it.name} ${it.year ?: ""} Trailer deutsch"), System.nanoTime())); onPage(Page.YOUTUBE) }, titles, app.lists, onRead) {
                    Row {
                        if (ui.fireTvs.isNotEmpty()) RemoteButton(ui, remote) { open -> IconButton(open) { Icon(Icons.Default.SettingsRemote, "Fernbedienung") } }
                        CastButton(ui) { onPicking(true) }
                        IconButton({ settings = true }) { Icon(Icons.Default.Settings, "Einstellungen") }
                    }
                } }
                if (settings && !fullscreen) SettingsPage(app, Modifier.align(Alignment.TopCenter).widthIn(max = 1240.dp).fillMaxSize(), { onPicking(true) }) { settings = false }
            }
        }
    }
    here?.let { video ->
        PhoneTube(video, turn, small, { small = it; if (!it) onPage(Page.YOUTUBE) }, ui, { tube[0] = it }, { remote.report("Sponsor übersprungen") }, { onPicking(true) }, { onVisit(SharedPage(it, System.nanoTime())); small = true }, { here = null }, Modifier.padding(area).fillMaxSize().zIndex(if (small) 2f else 0f), floor, { tubeHeight = it })
    }
    SheetHost(sheets, if (here != null && small) with(density) { tubeHeight.toDp() } + 16.dp else 0.dp, Modifier.zIndex(1f))
    if (!BuildConfig.DEBUG) { AllowUpdates(); AskUpdate() }
    if (keys && ui.fireTvs.isNotEmpty()) RemoteSheet(ui, remote) { onKeys(false) }
    if (picking) TvPicker(ui, remote, { onPicking(false); remote.asked(); if (!remote.ui.value.ready) waiting = null; settings = true }) { onPicking(false); remote.asked(); if (!remote.ui.value.ready) waiting = null }
    val link = waiting
    if (!picking && link != null && ui.askFirst(link)) {
        PlayChoice(ui.names, onPick = { remote.play(link, it); waiting = null }, onClose = { waiting = null })
    }
    } } }
}

/** Seitenleiste ab Tablet-Größe; auf dem Handy bleibt die Leiste unten. [content] behält seinen Platz, sonst lüden Seiten und Videos beim Wechsel neu. */
@Composable
private fun SideNav(on: Boolean, page: Page, onPick: (Page) -> Unit, modifier: Modifier, content: @Composable () -> Unit) = Row(modifier.fillMaxSize()) {
    if (on) PermanentDrawerSheet(Modifier.width(232.dp), drawerContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)) {
        Spacer(Modifier.height(12.dp))
        Page.entries.forEach { p -> NavigationDrawerItem({ Text(p.label) }, page == p, { onPick(p) }, Modifier.padding(NavigationDrawerItemDefaults.ItemPadding), { Icon(p.icon, null) }) }
    }
    Box(Modifier.weight(1f)) { content() }
}

/** Beschriftung der Leiste unten. Wächst wie bei Android selbst nur begrenzt mit, sonst passen drei Ziele nicht nebeneinander. */
@Composable
private fun NavLabel(text: String) {
    val now = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(now.density, now.fontScale.coerceAtMost(1.3f))) { Text(text, textAlign = TextAlign.Center, maxLines = 2) }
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

/** Meldet das angemeldete Konto und ob Runterziehen gerade ein eigenes Menü der Seite scrollt. */
internal const val WATCH_PAGE = """
(() => {
  if (window.top !== window) return;
  // Welches der angemeldeten Konten gilt; ein Chromecast hat kein eigenes.
  addEventListener('DOMContentLoaded', () => {
    const of = k => String((window.ytcfg && ytcfg.get && ytcfg.get(k)) || '');
    if (of('LOGGED_IN') === 'true') streaming.postMessage('account:' + [of('SESSION_INDEX'), of('DELEGATED_SESSION_ID'), of('ID_TOKEN')].join('|'));
  });
  document.addEventListener('touchstart', e => {
    let inner = false;
    for (let n = e.target; n && n.nodeType === 1 && n !== document.body && n !== document.documentElement; n = n.parentElement) {
      if (n.scrollHeight > n.clientHeight + 1 && /auto|scroll/.test(getComputedStyle(n).overflowY)) { inner = true; break; }
    }
    streaming.postMessage('pull:' + !inner);
  }, { capture: true, passive: true });
})();
"""

/** Fängt Klicks auf Videos ab, bevor YouTube seinen eigenen Player öffnet, und hält jedes Video dieser Seite an. */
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

/** Runterziehen am Seitenanfang lädt neu. */
private class Pull(context: Context) : SwipeRefreshLayout(context) {
    var allowed = true

    init {
        setColorSchemeColors(0xFFFFD166.toInt())
        setProgressBackgroundColorSchemeColor(0xFF2B2634.toInt())
    }

    override fun canChildScrollUp() = !allowed || super.canChildScrollUp()
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun YouTubePage(visible: Boolean, visit: SharedPage?, ui: RemoteUi, modifier: Modifier, onBare: (Boolean) -> Unit, onPick: () -> Unit, onAccount: (String) -> Unit, onVideo: (YouTubeLink) -> Unit) {
    val bare by rememberUpdatedState(onBare)
    val pick by rememberUpdatedState(onPick)
    val casting by rememberUpdatedState(castState(ui))
    val send by rememberUpdatedState(onVideo)
    val seeAccount by rememberUpdatedState(onAccount)
    var canGoBack by remember { mutableStateOf(false) }
    var offline by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val pull = remember { Pull(context) }
    val web = remember {
        fullPage(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            val origins = setOf("https://m.youtube.com", "https://www.youtube.com")
            if (pageScripts) {
                WebViewCompat.addWebMessageListener(this, "streaming", origins) { view, message, _, mainFrame, _ ->
                    val data = message.data
                    when {
                        !mainFrame || data == null -> Unit
                        data == "cast?" -> view.evaluateJavascript(casting, null)
                        data == "pick" -> pick()
                        data.startsWith("account:") -> seeAccount(data)
                        data.startsWith("pull:") -> pull.allowed = data == "pull:true"
                        else -> YouTubeLink.parse(data)?.let { send(it) }
                    }
                }
                WebViewCompat.addDocumentStartJavaScript(this, CATCH_VIDEOS, origins)
                WebViewCompat.addDocumentStartJavaScript(this, CAST_IN_PAGE, origins)
                WebViewCompat.addDocumentStartJavaScript(this, WATCH_PAGE, origins)
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.url.scheme != "https") return true // u. a. Sprünge in die YouTube-App
                    if (!request.isForMainFrame) return false
                    val link = YouTubeLink.parse(request.url.toString())?.takeIf { it.videoId != null } ?: return false
                    send(link)
                    return true
                }

                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    pull.allowed = true
                    offline = false
                    bare(!pageScripts)
                }

                // Ohne geladene Seite gibt es keine Kopfzeile.
                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) { if (request.isForMainFrame) { bare(true); offline = true } }

                override fun onPageCommitVisible(view: WebView, url: String) { pull.isRefreshing = false }
                override fun onPageFinished(view: WebView, url: String) { pull.isRefreshing = false }

                override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                    canGoBack = view.canGoBack()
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
    DisposableEffect(Unit) { onDispose { web.destroy() } }
    LaunchedEffect(casting) { web.evaluateJavascript(casting, null) }
    LaunchedEffect(visit) { if (visit != null) web.loadUrl(visit.url) }
    BackHandler(visible && canGoBack) { web.goBack() }
    Box(modifier) {
        AndroidView({ pull }, Modifier.fillMaxSize(), update = { it.visibility = if (visible) View.VISIBLE else View.GONE })
        if (visible && offline) Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(24.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                Text("YouTube ist gerade nicht erreichbar.", textAlign = TextAlign.Center)
                Button({ offline = false; web.loadUrl(HOME) }, Modifier.height(48.dp)) { Text("Noch einmal laden") }
            }
        }
    }
}
