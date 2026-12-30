package betterstreaming.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.net.Uri
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import betterstreaming.core.Segment
import betterstreaming.core.SponsorSkip
import betterstreaming.core.VideoInfo
import betterstreaming.core.YouTubeLink
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Stand des Videos am Handy. [top] und [bottom]: wo das Bild auf der Seite sitzt, in dp. */
internal data class TubeState(val url: String = "", val time: Double = 0.0, val paused: Boolean = false, val top: Float = 48f, val bottom: Float = 48f) {
    /** Zum Weiterschauen an einem anderen Gerät. */
    fun link(): YouTubeLink? = YouTubeLink.parse(url)?.takeIf { it.videoId != null }?.copy(startSeconds = time.toInt())

    companion object {
        fun parse(message: String): TubeState? = runCatching {
            JSONObject(message.removePrefix("player:")).run { TubeState(getString("url"), getDouble("time"), getBoolean("paused"), getDouble("top").toFloat(), getDouble("bottom").toFloat()) }
        }.getOrNull()?.takeIf { it.bottom > it.top }
    }
}

/** Meldet, wo und wie das Video läuft. Links, die kein Video sind, öffnet die App in der Seite dahinter. */
internal const val PLAYER_PAGE = """
(() => {
  if (window.top !== window) return;
  const isVideo = u => /^\/(watch|shorts\/|live\/)/.test(u.pathname);
  setInterval(() => {
    const v = document.querySelector('#movie_player video, video');
    if (!v || !isVideo(location) || document.querySelector('#movie_player.ad-showing')) return;
    const box = [document.getElementById('player-container-id'), document.getElementById('movie_player'), v].map(n => n && n.getBoundingClientRect()).find(r => r && r.height > 50) || { top: 48, bottom: 48 + innerWidth * 9 / 16 };
    streaming.postMessage('player:' + JSON.stringify({ url: location.href, time: v.currentTime || 0, paused: v.paused, top: box.top, bottom: box.bottom }));
  }, 250);
  document.addEventListener('click', e => {
    const a = e.target.closest && e.target.closest('a[href]');
    if (!a) return;
    const u = new URL(a.href, location.href);
    if (!/(^|\.)youtube\.com$/.test(u.hostname) || isVideo(u)) return;
    e.preventDefault(); e.stopImmediatePropagation();
    streaming.postMessage('browse:' + u.href);
  }, true);
})();
"""

/** Lässt das Video nach unten ziehen; alles andere geht an die Seite. */
private class DragFrame(context: Context) : FrameLayout(context) {
    var video = 0f..0f
    var onDrag: (Float) -> Unit = {}
    var onDrop: (dy: Float, speed: Float) -> Unit = { _, _ -> }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop * 1.5f
    private var x = 0f
    private var y = 0f
    private var ready = false
    private var speed: VelocityTracker? = null

    override fun requestDisallowInterceptTouchEvent(no: Boolean) { if (!ready) super.requestDisallowInterceptTouchEvent(no) }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x = e.rawX; y = e.rawY; ready = e.y in video }
            MotionEvent.ACTION_POINTER_DOWN -> ready = false
            MotionEvent.ACTION_MOVE -> {
                val down = e.rawY - y; val aside = abs(e.rawX - x)
                if (aside > slop || down < -slop) ready = false // Spulen oder Hochwischen
                if (ready && down > slop && down > aside * 1.5f) { y = e.rawY; speed = VelocityTracker.obtain(); return true }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility") // Ziehen ist nur eine Abkürzung, „Zurück“ verkleinert ebenso.
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val tracker = speed ?: return super.onTouchEvent(e)
        // Das Bild wandert mit, deshalb zählt die Lage auf dem Bildschirm.
        MotionEvent.obtain(e).apply { setLocation(e.rawX, e.rawY); tracker.addMovement(this); recycle() }
        val dy = e.rawY - y
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> onDrag(dy)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { tracker.computeCurrentVelocity(1_000); onDrop(dy, tracker.yVelocity); tracker.recycle(); speed = null; ready = false }
        }
        return true
    }
}

/**
 * YouTube-Video auf dem Handy, auf YouTubes eigener Seite und damit mit deinem Konto. Liegt über der übrigen App:
 * [turn] zählt die Starts, damit auch dasselbe Video noch einmal beginnt. Zeigt sich groß als ganze Videoseite, [small] als frei beweglichem Fenster, das beim Stöbern weiterläuft.
 * [floor]: Oberkante eines offenen Menüs, das Fenster rückt darüber. [onHeight]: Höhe des Fensters in Pixeln.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun PhoneTube(link: YouTubeLink, turn: Int, small: Boolean, onSmall: (Boolean) -> Unit, ui: RemoteUi, onState: (TubeState) -> Unit, onSkipped: () -> Unit, onPick: () -> Unit, onBrowse: (String) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier, floor: Float? = null, onHeight: (Float) -> Unit = {}) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val tell by rememberUpdatedState(onState)
    val pick by rememberUpdatedState(onPick)
    val browse by rememberUpdatedState(onBrowse)
    val resize by rememberUpdatedState(onSmall)
    var state by remember { mutableStateOf(TubeState()) }
    var canGoBack by remember { mutableStateOf(false) }
    val full = remember { PageFullscreen(context as? Activity) }
    val frame = remember { DragFrame(context) }
    val casting by rememberUpdatedState(castState(ui))
    val web = remember {
        fullPage(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false // Entsteht nur, wenn du das Handy als Gerät gewählt hast.
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            val origins = setOf("https://m.youtube.com", "https://www.youtube.com")
            if (pageScripts) {
                WebViewCompat.addWebMessageListener(this, "streaming", origins) { view, message, _, mainFrame, _ ->
                    val data = message.data
                    when {
                        !mainFrame || data == null -> Unit
                        data == "cast?" -> view.evaluateJavascript(casting, null)
                        data == "pick" -> pick()
                        data.startsWith("browse:") -> browse(data.removePrefix("browse:"))
                        data.startsWith("player:") -> TubeState.parse(data)?.let { state = it; tell(it) }
                    }
                }
                WebViewCompat.addDocumentStartJavaScript(this, CAST_IN_PAGE, origins)
                WebViewCompat.addDocumentStartJavaScript(this, PLAYER_PAGE, origins)
            }
            webChromeClient = full
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme != "https"
                override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                    canGoBack = view.canGoBack()
                    // Suche und Startseite gehören in die Seite dahinter, das Video soll weiterlaufen.
                    if (Uri.parse(url).host in setOf("m.youtube.com", "www.youtube.com") && YouTubeLink.parse(url)?.videoId == null) {
                        browse(url)
                        state.link()?.let { view.loadUrl(watchUrl(it)) }
                    }
                }
            }
        }.also(frame::addView)
    }
    DisposableEffect(Unit) { onDispose { full.close(); web.destroy() } }
    LaunchedEffect(link, turn) { web.loadUrl(watchUrl(link)) }
    LaunchedEffect(casting) { web.evaluateJavascript(casting, null) }

    // Sponsoren überspringen wie am Fernseher, mit derselben Einstellung.
    val video = remember(state.url) { YouTubeLink.parse(state.url)?.videoId }
    val skip = remember { SponsorSkip() }
    val blocks by produceState(emptyList<Segment>(), video, ui.skipSponsors) {
        value = emptyList()
        if (video != null && ui.skipSponsors) value = withContext(Dispatchers.IO) { runCatching { VideoInfo().sponsored(video) }.getOrDefault(emptyList()) }
    }
    LaunchedEffect(state, blocks) {
        if (video == null || state.paused || blocks.isEmpty()) return@LaunchedEffect
        val to = skip.target(video, state.time, blocks) ?: return@LaunchedEffect
        web.evaluateJavascript("(v => { if (v) v.currentTime = $to })(document.querySelector('#movie_player video, video'))", null)
        onSkipped()
    }

    val shrink = remember { Animatable(if (small) 1f else 0f) }
    LaunchedEffect(small) { shrink.animateTo(if (small) 1f else 0f, tween(220)) }
    BackHandler(!small) { if (canGoBack) web.goBack() else onSmall(true) }
    BackHandler(full.open) { full.close() }
    var place by remember { mutableStateOf(FloatWindow.load(context)) }
    val tellHeight by rememberUpdatedState(onHeight)
    BoxWithConstraints(modifier) {
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        val top = state.top.coerceAtLeast(0f) * density.density
        val height = ((state.bottom - state.top) * density.density).takeIf { it > 1f } ?: (w * 9 / 16)
        val area = Size(w, h)
        val ratio = height / w
        // Rückt sanft über ein Menü und danach zurück, folgt dem Finger aber sofort.
        // Lage und Größe werden erst beim Zeichnen gelesen: Beim Ziehen wird nur verschoben, nichts neu aufgebaut oder angeordnet.
        val floorNow by rememberUpdatedState(floor)
        val lift = remember { Animatable(0f) }
        LaunchedEffect(floor == null, small) { lift.animateTo(if (floor == null) 0f else 1f, tween(220)) }
        val held = remember { floatArrayOf(0f) }
        fun window(): Rect {
            val rest = place.place(area, ratio)
            if (floor != null) held[0] = place.place(area, ratio, floor).top - rest.top
            return rest.translate(0f, held[0] * lift.value)
        }
        LaunchedEffect(area, ratio) { snapshotFlow { place.place(area, ratio).height }.collect { tellHeight(it) } }
        frame.video = if (small) 0f..-1f else top..(top + height)
        frame.onDrag = { dy -> scope.launch { shrink.snapTo((dy / (h * 0.6f)).coerceIn(0f, 1f)) } }
        frame.onDrop = { dy, speed ->
            if (dy > h * 0.15f || speed > 1_200 && dy > 0) resize(true) else scope.launch { shrink.animateTo(0f, tween(180)) }
        }
        with(density) {
            // Die Seite behält ihre Größe und wird nur beschnitten, verkleinert und verschoben.
            val cut = remember(top, height, w, h) { FloatShape(top, height) { shrink.value } }
            AndroidView({ frame }, Modifier.size(w.toDp(), h.toDp()).graphicsLayer {
                val p = shrink.value; val box = window(); val scale = lerp(1f, box.width / w, p)
                transformOrigin = TransformOrigin(0f, 0f); scaleX = scale; scaleY = scale
                translationX = lerp(0f, box.left, p); translationY = lerp(0f, box.top, p) - lerp(0f, top, p) * scale
                shape = cut; clip = p > 0f
            })
            Box(
                Modifier.layout { m, _ ->
                    val box = window(); val it = m.measure(Constraints.fixed(box.width.roundToInt(), box.height.roundToInt()))
                    layout(it.width, it.height) { val now = window(); it.placeWithLayer(IntOffset(now.left.roundToInt(), now.top.roundToInt())) }
                },
            ) {
                val room by rememberUpdatedState(area to ratio)
                if (small) Box(Modifier.matchParentSize().clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.15f)).pointerInput(Unit) {
                    detectTransformGestures { center, pan, zoom, _ -> place = place.moved(room.first, room.second, pan, zoom, center, floorNow) }
                }.pointerInput(Unit) {
                    // Solange der Finger liegt: volle Bildrate des Displays. Gemerkt wird die Lage erst beim Loslassen.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false); smooth(context as? Activity, true)
                        try { do { val e = awaitPointerEvent(PointerEventPass.Final) } while (e.changes.any { it.pressed }) } finally { smooth(context as? Activity, false); place.save(context) }
                    }
                }.clickable(onClickLabel = "Video groß zeigen") { onSmall(false) }) {
                    IconButton(onClose, Modifier.align(Alignment.TopEnd)) { Icon(Icons.Default.Close, "Video schließen", tint = Color.White) }
                    IconButton({ web.evaluateJavascript("(v => v && (v.paused ? v.play() : v.pause()))(document.querySelector('#movie_player video, video'))", null) }, Modifier.align(Alignment.Center)) {
                        Icon(if (state.paused) Icons.Default.PlayArrow else Icons.Default.Pause, if (state.paused) "Weiter" else "Pause", Modifier.size(36.dp), tint = Color.White)
                    }
                }
            }
        }
    }
}

/** Ohne diese Fähigkeiten der WebView gibt es weder Meldungen aus der Seite noch das Symbol darin. */
internal val pageScripts get() = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

internal fun watchUrl(link: YouTubeLink) = "https://m.youtube.com/watch?v=${link.videoId}" + (link.listId?.let { "&list=" + Uri.encode(it) } ?: "") + if (link.startSeconds > 0) "&t=${link.startSeconds}s" else ""

/** Sagt dem Symbol aus [CAST_IN_PAGE], was es zeigen soll. */
internal fun castState(ui: RemoteUi): String =
    "window.bsCast=" + JSONObject().put("on", ui.ready).put("busy", ui.busy).put("label", if (ui.ready) "Gerät wechseln, gewählt: ${ui.names}" else "Gerät wählen")

/**
 * Setzt das Cast-Symbol als echten Knopf in YouTubes Kopfzeile. So wandert es mit ihr mit, ohne zu flimmern, auch auf der Videoseite.
 * „App öffnen“ und die Sprachsuche weichen, beide führen hier ins Leere.
 */
internal const val CAST_IN_PAGE = """
(() => {
  if (window.top !== window) return;
  const NS = 'http://www.w3.org/2000/svg';
  const FREE = 'M21 3H3c-1.1 0-2 .9-2 2v3h2V5h18v14h-7v2h7c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2zM1 18v3h3c0-1.66-1.34-3-3-3zm0-4v2c2.76 0 5 2.24 5 5h2c0-3.87-3.13-7-7-7zm0-4v2c4.97 0 9 4.03 9 9h2c0-6.08-4.93-11-11-11z';
  const CHOSEN = 'M1 18v3h3c0-1.66-1.34-3-3-3zm0-4v2c2.76 0 5 2.24 5 5h2c0-3.87-3.13-7-7-7zm18-7H5v1.63c3.96 1.28 7.09 4.41 8.37 8.37H19V7zM1 10v2c4.97 0 9 4.03 9 9h2c0-6.08-4.93-11-11-11zm20-7H3c-1.1 0-2 .9-2 2v3h2V5h18v14h-7v2h7c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2z';
  let button = null, path = null, pulse = null;
  const make = () => {
    button = document.createElement('button');
    button.id = 'bs-cast';
    button.style.cssText = 'width:48px;height:48px;flex:none;border:0;padding:12px;background:none;box-sizing:border-box;order:0';
    const svg = document.createElementNS(NS, 'svg');
    svg.setAttribute('viewBox', '0 0 24 24'); svg.setAttribute('width', '24'); svg.setAttribute('height', '24');
    svg.style.cssText = 'display:block;fill:currentColor;pointer-events:none';
    path = document.createElementNS(NS, 'path');
    svg.appendChild(path); button.appendChild(svg);
    button.addEventListener('click', e => { e.preventDefault(); e.stopPropagation(); streaming.postMessage('pick'); });
  };
  const look = () => {
    const bar = document.querySelector('#header-bar .mobile-topbar-header-content.non-search-mode');
    if (!bar) { if (button) button.remove(); return; }
    const search = bar.querySelector('.topbar-button-search-button');
    const voice = bar.querySelector('.mobile-topbar-header-voice-search-button');
    if (voice && voice.style.display !== 'none') voice.style.display = 'none';
    const own = [...bar.children].filter(c => c !== button);
    if (search && search.parentElement === bar) for (const c of own) { if (c === search) break; if (c.textContent.trim() && c.style.display !== 'none') c.style.display = 'none'; }
    const next = search && search.parentElement === bar ? search : own[own.length - 1] || null;
    if (!button) make();
    if (button.parentElement !== bar || button.nextElementSibling !== next) bar.insertBefore(button, next);
    const s = window.bsCast || {};
    const ink = next ? getComputedStyle(next).color : 'white';
    const light = Number((ink.match(/\d+/g) || [255])[0]) > 127;
    const color = s.on && light ? '#ffd166' : ink;
    if (button.dataset.ink !== color) { button.dataset.ink = color; button.style.color = color; }
    const shape = s.on ? CHOSEN : FREE;
    if (path.getAttribute('d') !== shape) path.setAttribute('d', shape);
    const label = s.label || 'Gerät wählen';
    if (button.getAttribute('aria-label') !== label) button.setAttribute('aria-label', label);
    if (s.busy && !pulse) pulse = button.animate([{ opacity: 1 }, { opacity: .3 }, { opacity: 1 }], { duration: 1200, iterations: Infinity });
    if (!s.busy && pulse) { pulse.cancel(); pulse = null; }
  };
  setInterval(look, 200);
  // Baut YouTube die Kopfzeile um, sitzt das Symbol noch im selben Bild wieder drin.
  let watched = null;
  setInterval(() => {
    const bar = document.getElementById('header-bar');
    if (bar && bar !== watched) { watched = bar; new MutationObserver(look).observe(bar, { childList: true, subtree: true, attributes: true, attributeFilter: ['class'] }); look(); }
  }, 100);
  streaming.postMessage('cast?');
})();
"""
