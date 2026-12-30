package betterstreaming.app

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import betterstreaming.core.MediaState
import betterstreaming.core.WebVideo
import betterstreaming.core.YouTubeLink
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KProperty
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/** Sammelt die Videos einer Seite: das zuletzt gestartete zuerst, einzelne Qualitäten eines Streams zählen nicht extra. */
internal class Finds(private val parts: (WebVideo) -> List<String>) {
    private val list = MutableStateFlow(emptyList<WebVideo>())
    val videos = list.asStateFlow()
    private val hidden = ConcurrentHashMap.newKeySet<String>()
    private val known = ConcurrentHashMap.newKeySet<String>()

    fun clear() { list.value = emptyList(); hidden.clear(); known.clear() }

    /** Blockiert bei Streams kurz, weil die Übersicht gelesen wird. */
    fun add(video: WebVideo, playing: Boolean = false) {
        if (!WebVideo.matches(video.url)) return
        if (known.add(video.url)) {
            if (video.hls) runCatching { parts(video) }.getOrNull()?.let { found -> hidden += found; list.update { old -> old.filter { it.url !in hidden } } }
            if (video.url in hidden) return
            list.update { old -> if (old.any { it.url == video.url }) old else listOf(video) + old }
        } else if (playing) list.update { old -> old.firstOrNull { it.url == video.url }?.let { listOf(it) + (old - it) } ?: old }
    }
}

/** Erkennt Seiten, die „Zurück“ durch eine Weiterleitung sofort wieder aufheben. */
internal class BackGuard {
    private var from: String? = null
    private var at = 0L

    /** True, wenn man kurz nach dem letzten „Zurück“ wieder auf derselben Seite steht. */
    fun stuck(url: String?, now: Long): Boolean = (url != null && url == from && now - at < 4_000).also { from = if (it) null else url; at = now }
}

/** Adresse der Seite; wird auch außerhalb des Hauptthreads gelesen. */
private class PageName {
    @Volatile private var url = ""
    operator fun getValue(owner: Any?, property: KProperty<*>) = url
    operator fun setValue(owner: Any?, property: KProperty<*>, now: String) { url = now }
}

/** Meldet Videos aus der Seite und ihren Rahmen. Was ohne Tipp losläuft, wird angehalten. */
internal const val FIND_VIDEOS = """
(() => {
  const tell = (v, playing, tap) => webcast.postMessage(JSON.stringify({ url: v.currentSrc || v.src || '', playing, tap: !!tap, title: document.title }));
  // Nur ein sichtbar angetippter Link darf auf eine andere Seite führen, keine unsichtbare Fläche über dem Video.
  document.addEventListener('click', e => {
    const a = e.isTrusted && e.composedPath().find(n => n.tagName === 'A' && n.href);
    if (!a) return;
    const r = a.getBoundingClientRect();
    if (r.width * r.height > innerWidth * innerHeight / 2 || !(a.innerText || '').trim() && !a.querySelector('img, svg, picture, i')) return;
    webcast.postMessage(JSON.stringify({ link: a.href }));
  }, true);
  const ok = new WeakSet();
  document.addEventListener('loadedmetadata', e => { if (e.target.pause) tell(e.target, false); }, true);
  document.addEventListener('play', e => {
    const v = e.target;
    if (!v.pause) return;
    const tap = navigator.userActivation && navigator.userActivation.isActive;
    tell(v, true, tap);
    if (tap) ok.add(v);
    if (!ok.has(v)) v.pause();
  }, true);
  webcast.onmessage = () => document.querySelectorAll('video, audio').forEach(v => v.pause());
  webcast.postMessage('{}');
})();
"""

private val SITES = listOf("TikTok" to "https://www.tiktok.com/", "X" to "https://x.com/", "Instagram" to "https://www.instagram.com/", "ARD" to "https://www.ardmediathek.de/", "ZDF" to "https://www.zdf.de/", "Arte" to "https://www.arte.tv/de/")

/** Adresse oder Suchbegriff. */
internal fun address(text: String): String {
    val t = text.trim()
    return when {
        t.startsWith("https://", true) || t.startsWith("http://", true) -> t
        ' ' !in t && Regex("""[^\s/]+\.[A-Za-z]{2,}([/:?#].*)?""").matches(t) -> "https://$t"
        else -> "https://duckduckgo.com/?q=" + Uri.encode(t)
    }
}

/** Geteilter Link; [id] unterscheidet zweimal dasselbe. */
/** [play]: das Video der Seite geht gleich an den Fernseher; sonst wird nur gelesen, und „Zurück“ führt dorthin, wo man herkam. */
data class SharedPage(val url: String, val id: Long, val play: Boolean = true)

/** Beliebige Webseiten, deren Videos an den Fernseher gehen. [shared] öffnet sich sofort und spielt dort von selbst. Jede Änderung von [home] führt zur Startseite. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebPage(visible: Boolean, shared: SharedPage?, home: Int, remote: TvRemote, cast: WebCast, modifier: Modifier, onPick: () -> Unit, onReturn: () -> Unit = {}, onYouTube: (YouTubeLink) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val ui by remote.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val youtube by rememberUpdatedState(onYouTube)
    val finds = remember { Finds { cast.inspect(it).parts } }
    val videos by finds.videos.collectAsStateWithLifecycle()
    val frames = remember { mutableListOf<JavaScriptReplyProxy>() }
    var text by remember { mutableStateOf("") }
    var opened by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var waiting by remember { mutableStateOf<SharedPage?>(null) }
    var reading by remember { mutableStateOf(false) }
    val guard = remember { BackGuard() }
    val fresh = remember { booleanArrayOf(false) } // Die nächste Seite beginnt einen neuen Verlauf.
    val main = remember { arrayOfNulls<WebView>(1) }
    val blocked = remember { PageName() }
    val change = remember { arrayOf<(WebVideo) -> Unit>({}) }
    val ads = remember { (context.applicationContext as StreamingApp).ads }
    var blocking by remember { mutableStateOf(true) }
    val leaving = remember { Leaving(ads::isAd) }
    fun now() = SystemClock.elapsedRealtime()
    // Der angetippte Link wird fast gleichzeitig gemeldet, deshalb zählt erst der Stand kurz danach.
    fun follow(from: String, url: String, window: Boolean) {
        scope.launch {
            delay(200)
            if (leaving.allowed(from, url, byItself = false, now())) main[0]?.loadUrl(url)
            else if (!window) remote.report("Weiterleitung zu ${Uri.parse(url).host} blockiert")
        }
    }
    val signIn = remember {
        SignInWindow(context, { now -> text = now ?: main[0]?.url.orEmpty() }, { blocking && ads.isAd(it) }) { url ->
            val from = main[0]?.url.orEmpty()
            YouTubeLink.parse(url)?.takeIf { it.videoId != null }?.let { youtube(it) } ?: if (blocking) follow(from, url, window = true) else main[0]?.loadUrl(url)
        }
    }
    val window by signIn.window.collectAsStateWithLifecycle()
    val web = remember {
        fullPage(context).apply {
            main[0] = this
            settings.setSupportMultipleWindows(true)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            var page by blocked
            var title = ""
            // Läuft am Handy schon ein Webvideo, geht ein neu angetipptes in denselben Player.
            fun onTap() {
                val playing = cast.ui.value.takeIf { it.local != null }?.video ?: return
                scope.launch {
                    delay(1_200)
                    if (cast.ui.value.video != playing) return@launch
                    finds.videos.value.firstOrNull()?.takeIf { it.url != playing.url }?.let { change[0](it) } ?: cast.stop()
                }
            }
            fun found(url: String, playing: Boolean) { val now = WebVideo(url, page, title.ifBlank { Uri.parse(page).host ?: "Webvideo" }); scope.launch(Dispatchers.IO) { finds.add(now, playing) } }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addWebMessageListener(this, "webcast", setOf("*")) { _, message, _, _, reply ->
                    if (reply !in frames) frames += reply
                    val data = runCatching { JSONObject(message.data.orEmpty()) }.getOrNull() ?: return@addWebMessageListener
                    data.optString("link").takeIf { it.isNotEmpty() }?.let { leaving.tapped(it, now()) }
                    val url = data.optString("url")
                    if (WebVideo.matches(url)) found(url, data.optBoolean("playing"))
                    if (data.optBoolean("tap")) onTap()
                }
                WebViewCompat.addDocumentStartJavaScript(this, FIND_VIDEOS, setOf("*"))
            }
            webChromeClient = object : WebChromeClient() {
                override fun onReceivedTitle(view: WebView, now: String?) { title = now.orEmpty() }
                override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message) = signIn.open(isUserGesture, resultMsg)
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.url.scheme !in setOf("https", "http")) return true // Sprünge in andere Apps
                    if (!request.isForMainFrame) return false
                    YouTubeLink.parse(request.url.toString())?.takeIf { it.videoId != null }?.let { youtube(it); return true }
                    val url = request.url.toString()
                    if (!blocking || leaving.allowed(page, url, byItself = request.isRedirect || !request.hasGesture(), now())) return false
                    follow(page, url, window = false)
                    return true
                }

                // Läuft auf einem anderen Thread; hier fallen auch Streams auf, die die Seite nur als „blob“ zeigt.
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val url = request.url.toString()
                    if (!request.isForMainFrame && ads.isAd(url) && ads.active(page)) return AdBlock.nothing()
                    if (WebVideo.matches(url)) view.post { found(url, false) }
                    return null
                }

                override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) { page = url; blocking = ads.active(url); text = if (url == "about:blank") "" else url; loading = true; frames.clear(); finds.clear() }
                override fun onPageFinished(view: WebView, url: String) { loading = false }
                override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                    if (url == "about:blank") return
                    if (fresh[0]) { fresh[0] = false; view.clearHistory() }
                    page = url; text = url; canGoBack = view.canGoBack()
                }
            }
        }
    }
    fun leave() { signIn.close(); opened = false; reading = false; canGoBack = false; waiting = null; choosing = false; text = ""; focus.clearFocus(); finds.clear(); web.stopLoading(); web.loadUrl("about:blank") }
    fun open(url: String) { if (!opened) fresh[0] = true; signIn.close(); opened = true; focus.clearFocus(); leaving.opened(now()); web.loadUrl(url) }
    fun send(video: WebVideo) {
        waiting = null; choosing = false
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) frames.forEach { runCatching { it.postMessage("pause") } }
        cast.play(video) // fragt selbst nach dem Gerät, falls keins feststeht
    }
    change[0] = ::send
    DisposableEffect(Unit) { onDispose { signIn.close(); web.destroy() } }
    LaunchedEffect(visible) { if (visible) ads.prepare() }
    LaunchedEffect(visible) { if (visible) web.onResume() else web.onPause() }
    LaunchedEffect(shared) { if (shared != null) { opened = false; waiting = shared.takeIf { it.play }; open(shared.url); reading = !shared.play } }
    LaunchedEffect(home) { if (home > 0) leave() }
    val ready = ui.ready && !ui.detecting
    LaunchedEffect(waiting, ui.ready, ui.detecting) { if (waiting != null && !ui.ready && !ui.detecting) onPick() }
    LaunchedEffect(waiting, videos.isNotEmpty(), ready) {
        if (waiting == null || !ready) return@LaunchedEffect
        if (videos.isEmpty()) { delay(20_000); waiting = null; remote.report("Noch kein Video gefunden. Tippe es auf der Seite einmal an."); return@LaunchedEffect }
        delay(1_200) // Übersicht und einzelne Qualitäten kommen kurz nacheinander.
        finds.videos.value.lastOrNull()?.let(::send) // Das erste der Seite ist das geteilte, spätere sind Vorschläge.
    }
    BackHandler(visible && opened) { if (canGoBack && !guard.stuck(web.url, SystemClock.elapsedRealtime())) web.goBack() else { val back = reading; leave(); if (back) onReturn() } }
    BackHandler(visible && window != null) { window?.let { if (it.canGoBack()) it.goBack() else signIn.close() } }
    if (!visible) return
    Column(modifier) {
        Row(Modifier.padding(start = if (opened) 4.dp else 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (opened) IconButton(::leave) { Icon(Icons.Default.Home, "Seite schließen") }
            OutlinedTextField(
                if (text == "about:blank") "" else text, { text = it }, Modifier.weight(1f), singleLine = true, label = { Text("Adresse oder Suche") },
                trailingIcon = { if (text.isNotEmpty()) IconButton({ text = "" }) { Icon(Icons.Default.Clear, "Eingabe löschen") } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go), keyboardActions = KeyboardActions { if (text.isNotBlank()) { reading = false; open(address(text)) } },
            )
            if (opened) IconToggleButton(blocking, {
                blocking = it
                ads.setActive(web.url.orEmpty(), it)
                remote.report(if (it) "Werbeblocker an" else "Werbeblocker für diese Seite aus")
                leaving.opened(now()); web.reload()
            }) { Icon(if (blocking) Icons.Default.Shield else Icons.Default.RemoveModerator, if (blocking) "Werbeblocker an" else "Werbeblocker aus") }
            CastButton(ui, onClick = onPick)
        }
        if (loading && opened) LinearProgressIndicator(Modifier.fillMaxWidth())
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (opened) AndroidView({ (web.parent as? ViewGroup)?.removeView(web); web }, Modifier.fillMaxSize().clipToBounds()) else Start(::open)
            window?.let { shown -> key(shown) { AndroidView({ (shown.parent as? ViewGroup)?.removeView(shown); shown }, Modifier.fillMaxSize().clipToBounds()) } }
        }
        if (opened && videos.isNotEmpty()) Button({ if (videos.size == 1) send(videos.first()) else choosing = true }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(56.dp)) {
            val label = if (ui.phone) "Am Handy abspielen" else "Am Fernseher abspielen"
            Icon(if (ui.phone) Icons.Default.PlayArrow else Icons.Default.Cast, null)
            Text(if (videos.size == 1) label else "$label (${videos.size} Videos)", Modifier.padding(start = 8.dp))
        }
    }
    if (choosing) VideoChoice(videos, ::send) { choosing = false }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Start(onOpen: (String) -> Unit) = Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
    Text("Videos von Webseiten", style = MaterialTheme.typography.titleMedium)
    Text("Seite öffnen, Video antippen, dann unten „Am Fernseher abspielen“. Schneller geht es aus der anderen App über „Teilen“ und „Am Fernseher abspielen“. Kopiergeschützte Videos wie bei Netflix gehen so nicht.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { SITES.forEach { (name, url) -> FilledTonalButton({ onOpen(url) }) { Text(name) } } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoChoice(videos: List<WebVideo>, onPick: (WebVideo) -> Unit, onClose: () -> Unit) = ModalBottomSheet(onDismissRequest = onClose) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
        Text("Welches Video?", style = MaterialTheme.typography.titleLarge)
        Text("Das zuletzt gestartete steht oben.", style = MaterialTheme.typography.bodySmall)
        videos.forEachIndexed { i, v ->
            Column(Modifier.fillMaxWidth().clickable { onPick(v) }.heightIn(min = 56.dp).padding(vertical = 8.dp), Arrangement.Center) {
                Text("${i + 1}. ${v.title}", maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(Uri.parse(v.url).run { "$host, $lastPathSegment" }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** Leiste für ein laufendes Webvideo, auf allen Seiten sichtbar. */
@Composable
internal fun WebPlayer(ui: WebUi, cast: WebCast) {
    val video = ui.video ?: return
    val position by produceState(ui.positionNow(), ui) { while (true) { value = ui.positionNow(); delay(500) } }
    val length = ui.state.duration
    val paused = ui.state.status == MediaState.Status.PAUSED
    var open by rememberSaveable { mutableStateOf(false) }
    val seekable = ui.exact && length > 0
    BackHandler(open && seekable) { open = false }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth()) {
            if (ui.state.status == MediaState.Status.LOADING) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            else if (length > 0 && !open) LinearProgressIndicator({ (position / length).toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth().height(2.dp), gapSize = 0.dp, drawStopIndicator = {})
            Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(if (seekable) Modifier.weight(1f).clickable(onClickLabel = if (open) "Zeitstrahl einklappen" else "Zeitstrahl aufklappen") { open = !open } else Modifier.weight(1f)) {
                    Text(video.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    Text(if (length > 0) "${clock(position)} / ${clock(length)}, ${ui.names}" else ui.names, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (ui.exact) IconButton({ cast.jump(-10.0) }) { Icon(Icons.Default.Replay10, "10 Sekunden zurück") }
                IconButton(cast::toggle) { Icon(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, if (paused) "Weiter" else "Pause", Modifier.size(32.dp)) }
                if (ui.exact) IconButton({ cast.jump(10.0) }) { Icon(Icons.Default.Forward10, "10 Sekunden vor") }
                IconButton({ cast.stop() }) { Icon(Icons.Default.Close, "Webvideo beenden") }
            }
            if (open && seekable) Timeline(position, length, Modifier.padding(bottom = 8.dp), cast::seekTo)
        }
    }
}
