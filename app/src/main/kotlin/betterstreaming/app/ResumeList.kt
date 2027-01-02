package betterstreaming.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.webkit.WebViewCompat
import betterstreaming.core.LoungeException
import betterstreaming.core.Resume
import betterstreaming.core.Service
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Color
import coil3.compose.AsyncImage
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/** [linked]: angemeldete Dienste. [signIn]: Anmeldung abgelaufen. */
data class ResumeUi(val items: Map<Service, List<Resume>> = emptyMap(), val linked: Set<Service> = emptySet(), val signIn: Set<Service> = emptySet(), val problem: Map<Service, String> = emptyMap(), val busy: Boolean = false)

/** „Weiterschauen“ aus den Verläufen der Dienste. Gelesen wird in unsichtbaren Seiten mit eigener Anmeldung; gespeichert werden nur die Listen. */
class ResumeList(
    private val app: Context,
    private val crunchy: () -> CrunchyHistory = { CrunchyPage.read(app, emptySet(), CrunchyPage.LATEST) },
    /** Bekommt den Netflix-Verlauf, um fertige Filme als gesehen zu merken. */
    private val watched: (JSONArray) -> Unit = {},
    private val netflix: () -> NetflixHistory = { NetflixPage.read(app) },
) {
    private val prefs = app.getSharedPreferences("resume", Context.MODE_PRIVATE)
    private val account = app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE)
    private val live = MutableStateFlow(ResumeUi(Service.entries.associateWith { runCatching { parse(it, JSONObject(prefs.getString(it.name, "{}")!!)) }.getOrDefault(emptyList()) }, linked()))
    val ui: StateFlow<ResumeUi> = live.asStateFlow()
    @Volatile private var last = 0L

    private fun linked() = setOfNotNull(Service.CRUNCHYROLL.takeIf { account.contains("profile") }, Service.NETFLIX.takeIf { prefs.getBoolean("netflix", false) })

    private fun parse(service: Service, data: JSONObject): List<Resume> {
        val rows = data.optJSONArray("rows") ?: return emptyList()
        return if (service == Service.NETFLIX) Resume.netflix(rows, data.optJSONObject("art") ?: JSONObject()) else Resume.crunchyroll(rows)
    }

    /** Beim Öffnen der Seite; [now] auch, wenn der letzte Stand noch frisch ist. */
    @Synchronized
    fun refresh(now: Boolean = false) {
        val linked = linked()
        live.update { it.copy(linked = linked) }
        if (live.value.busy || linked.isEmpty() || !now && System.currentTimeMillis() - last < 5 * 60_000) return
        live.update { it.copy(busy = true) }
        thread(isDaemon = true) {
            linked.map { service -> thread(isDaemon = true) { load(service) } }.forEach { it.join() }
            last = System.currentTimeMillis()
            live.update { it.copy(busy = false) }
        }
    }

    private fun load(service: Service) {
        try {
            keep(service, if (service == Service.NETFLIX) netflix().data() else crunchy().let {
                if (it.profile != account.getString("profile", "")) throw LoungeException("Bei Crunchyroll ist ein anderes Profil aktiv")
                JSONObject().put("rows", it.next ?: throw LoungeException("Crunchyroll liefert die Liste gerade nicht"))
            })
        } catch (e: Exception) {
            // Die letzte Liste bleibt stehen.
            Log.w("BetterStreaming", "Weiterschauen ${service.label}", e)
            live.update { ui ->
                if (e is CrunchyLoginException || e is NetflixLoginException) ui.copy(signIn = ui.signIn + service)
                else ui.copy(problem = ui.problem + (service to (if (e is LoungeException || e is IllegalStateException) e.message.orEmpty() else "${service.label} antwortet gerade nicht")))
            }
        }
    }

    private fun keep(service: Service, data: JSONObject) {
        prefs.edit().putString(service.name, data.toString()).apply()
        if (service == Service.NETFLIX) data.optJSONArray("rows")?.let(watched)
        live.update { it.copy(items = it.items + (service to parse(service, data)), signIn = it.signIn - service, problem = it.problem - service) }
    }

    fun connect(history: NetflixHistory) {
        prefs.edit().putBoolean("netflix", true).apply()
        keep(Service.NETFLIX, history.data())
        live.update { it.copy(linked = linked()) }
    }

    fun disconnectNetflix() {
        prefs.edit().clear().apply()
        NetflixPage.signOut()
        live.update { it.copy(items = it.items - Service.NETFLIX, linked = linked(), signIn = it.signIn - Service.NETFLIX, problem = it.problem - Service.NETFLIX) }
        last = 0
    }
}

/** Verlauf des aktiven Netflix-Profils. [art]: Bildadressen je Titel. */
class NetflixHistory(val rows: JSONArray, val art: JSONObject, val latest: String? = null) {
    internal fun data(): JSONObject = JSONObject().put("rows", rows).put("art", art)
}

internal class NetflixLoginException : Exception("Bitte neu bei Netflix anmelden")

/** Liest den Verlauf auf netflix.com. Keine offizielle Schnittstelle; Kennwort und Anmeldung bleiben in der Seite. */
internal object NetflixPage {
    const val URL = "https://www.netflix.com/viewingactivity"
    const val PROFILES = "https://www.netflix.com/ProfilesGate"
    private val ORIGIN = setOf("https://www.netflix.com")
    val available get() = CrunchyPage.available

    /** [onHistory] kommt nach jedem Laden der Seite, null heißt: nicht angemeldet. */
    @SuppressLint("SetJavaScriptEnabled")
    fun create(context: Context, onHistory: (Result<NetflixHistory?>) -> Unit) = fullPage(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = true
        // Wie „Desktopwebsite“ im Browser; die Handyseite drängt sonst in die App.
        val chrome = Regex("Chrome/[0-9.]+").find(WebSettings.getDefaultUserAgent(context))?.value ?: "Chrome/140.0.0.0"
        settings.userAgentString = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) $chrome Safari/537.36"
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        WebViewCompat.addWebMessageListener(this, "netflixVerlauf", ORIGIN) { _, message, _, main, _ -> if (main) onHistory(runCatching { parse(message.data.orEmpty()) }) }
        WebViewCompat.addDocumentStartJavaScript(this, SCRIPT, ORIGIN)
    }

    internal fun parse(text: String): NetflixHistory? {
        val data = JSONObject(text)
        if (data.has("error")) throw LoungeException("Netflix: ${data.getString("error").take(80)}")
        return data.optJSONArray("rows")?.let { NetflixHistory(it, data.optJSONObject("art") ?: JSONObject(), data.optString("latest").ifEmpty { null }) }
    }

    /** Lädt die Seite unsichtbar. Blockiert, nicht auf dem Hauptthread aufrufen. */
    fun read(context: Context): NetflixHistory {
        check(available) { "Bitte „Android System WebView“ aktualisieren" }
        val answer = CompletableFuture<NetflixHistory>()
        val main = Handler(Looper.getMainLooper())
        var web: WebView? = null
        main.post {
            try {
                web = create(context) { r -> r.onSuccess { if (it != null) answer.complete(it) else answer.completeExceptionally(NetflixLoginException()) }.onFailure(answer::completeExceptionally) }.apply {
                    measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
                    layout(0, 0, 1280, 1920)
                    webViewClient = NetflixClient()
                    loadUrl(URL)
                }
            } catch (e: Exception) { answer.completeExceptionally(e) }
        }
        try { return answer.get(60, TimeUnit.SECONDS) } catch (e: ExecutionException) { throw e.cause ?: e } finally { main.post { web?.destroy() } }
    }

    fun signOut() = CookieManager.getInstance().run {
        for (name in listOf("NetflixId", "SecureNetflixId")) for (domain in listOf("", "; domain=.netflix.com")) setCookie("https://www.netflix.com", "$name=; Max-Age=0; path=/; Secure$domain")
        flush()
    }

    /** Wartet, bis die Seite ihre eigenen Angaben geladen hat, und fragt dann den Verlauf des aktiven Profils ab. Lehnt Netflix das ab, zählt, was die Seite anzeigt. */
    private const val SCRIPT = """
(() => {
  if (window.top !== window) return;
  const wait = ms => new Promise(f => setTimeout(f, ms)), tell = m => netflixVerlauf.postMessage(JSON.stringify(m));
  if (/\/login|\/logout/i.test(location.pathname)) { tell({}); return; }
  const models = () => { try { return window.netflix.reactContext.models; } catch (e) { return null; } };
  const json = async path => { try { const r = await fetch(path, { credentials: 'same-origin' }); return r.ok ? await r.json() : r.status; } catch (e) { return 0; } };
  // Folgen heißen auf der Seite „Serie: Staffel: "Folge"“.
  const shown = async () => {
    for (let n = 0; n < 60; n++) {
      const links = [...document.querySelectorAll('a[href*="/title/"]')].map(a => [(a.getAttribute('href').match(/\/title\/(\d+)/) || [])[1], a.textContent.trim()]).filter(x => x[0] && x[1]);
      if (links.length) return links.map(([id, title]) => {
        const m = title.match(/^(.*?): *["„“”«](.*)["„“”»]$/);
        return { id, series: '', group: m ? m[1] : '', title: m ? m[1] : title, season: '', episode: m ? m[2] : '', at: 0, of: 0 };
      });
      await wait(250);
    }
    return [];
  };
  const run = async () => {
    // Startseite und Profilwahl zeigen keinen Verlauf.
    if (/^(\/[a-z]{2}(-[a-z]{2})?)?\/?$|\/(browse|title|watch|ProfilesGate|SwitchProfile)/i.test(location.pathname)) return;
    let m = null;
    for (let n = 0; n < 80 && !((m = models()) && m.userInfo && m.userInfo.data); n++) await wait(250);
    const me = m && m.userInfo && m.userInfo.data;
    if (me && (!me.membershipStatus || me.membershipStatus === 'ANONYMOUS')) { tell({}); return; }
    const build = m && m.serverDefs && m.serverDefs.data && m.serverDefs.data.BUILD_IDENTIFIER, key = v => encodeURIComponent(v);
    let raw = null, status = 0;
    for (const b of me ? [build, 'mre'] : []) {
      if (!b || raw) continue;
      const a = await json('/api/shakti/' + key(b) + '/viewingactivity?pg=0&pgSize=100' + (me.guid ? '&guid=' + key(me.guid) : '') + (me.authURL ? '&authURL=' + key(me.authURL) : ''));
      if (a && a.viewedItems) raw = a.viewedItems.map(v => ({ id: String(v.movieID || ''), series: v.series ? String(v.series) : '', seriesTitle: v.seriesTitle || '',
        title: v.title || v.videoTitle || '', season: v.seasonDescriptor || '', episode: v.episodeTitle || '', at: v.bookmark || 0, of: v.duration || 0 }));
      else status = a;
    }
    if (!raw) raw = await shown();
    if (!raw.length && status) throw new Error('Antwort ' + status);
    const seen = new Set(), first = raw.filter(v => { const k = v.series || v.group || v.id; return seen.has(k) ? false : seen.add(k); }).slice(0, 20);
    const art = {}, rows = first.map(v => v.group ? { ...v, series: 'x' + v.id, seriesTitle: v.group } : v);
    await Promise.race([wait(12000), Promise.all(first.map(async (row, n) => {
      let v = null;
      for (const b of ['release', build]) if (b && !v) { const a = await json('/nq/website/memberapi/' + key(b) + '/metadata?movieid=' + key(row.series || row.id)); v = a && a.video; }
      if (!v || !v.id) return;
      const all = [].concat(v.artwork || [], v.storyart || [], v.boxart || []).filter(a => a && a.url), best = all.find(a => a.w >= 300 && a.w > a.h) || all[0];
      if (best) art[v.id] = best.url;
      const mark = x => (x.bookmark && x.bookmark.offset > 0 ? x.bookmark.offset : 0), over = x => x.runtime > 0 && mark(x) >= x.runtime * 0.9;
      const list = [].concat(...(v.seasons || []).map(s => (s.episodes || []).map(e => ({ ...e, id: e.id || e.episodeId, season: s.longName || s.title || '' }))));
      if (!list.length) { rows[n] = v.type === 'show' ? rows[n] : mark(v) && !over(v) ? { id: String(v.id), series: '', title: v.title || row.title, at: mark(v), of: v.runtime || 0, exact: true } : null; return; }
      let at = list.findIndex(e => e.id === v.currentEpisode);
      if (at < 0) at = list.findIndex(e => String(e.id) === row.id);
      if (at < 0) return;
      if (over(list[at])) at++;
      const e = list[at];
      // Alles gesehen: nichts zum Weiterschauen.
      rows[n] = e ? { id: String(e.id), series: String(v.id), seriesTitle: v.title || row.seriesTitle || row.group, title: '', season: e.season, episode: (e.seq ? 'Folge ' + e.seq + (e.title ? ': ' : '') : '') + (e.title || ''), at: mark(e), of: e.runtime || 0, exact: true } : null;
    }))]);
    tell({ rows: rows.filter(Boolean), art, latest: raw.length ? raw[0].seriesTitle || raw[0].group || raw[0].title : '' });
  };
  run().catch(e => tell({ error: String(e.message || e) }));
})();
"""
}

/** Bleibt im Netz: Sprünge in die Netflix-App laufen ins Leere. */
internal open class NetflixClient : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme != "https"
}

@Composable
internal fun ResumeSection(list: ResumeList, compact: Boolean = false, onPick: (Resume) -> Unit) {
    val ui by list.ui.collectAsStateWithLifecycle()
    var login by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { list.refresh() }
    var crunchyLogin by remember { mutableStateOf(false) }
    val app = LocalContext.current.applicationContext
    val hidden by (app as StreamingApp).services.hidden.collectAsStateWithLifecycle()
    Stay(login || crunchyLogin)
    if (login) NetflixLogin({ list.connect(it); login = false }) { login = false }
    if (crunchyLogin) CrunchyLogin(false, { crunchyLogin = false; (app as? StreamingApp)?.crunchy?.connect(it); list.refresh(true) }) { crunchyLogin = false }
    if (compact) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (Service.NETFLIX !in ui.linked) FilledTonalButton({ login = true }) { Text("Netflix verbinden") }
            if (Service.CRUNCHYROLL !in ui.linked) FilledTonalButton({ crunchyLogin = true }) { Text("Crunchyroll verbinden") }
        }
        return
    }
    Fold("weiter", "Weiterschauen", fixed = true, plain = true) {
        for (service in listOf(Service.CRUNCHYROLL, Service.NETFLIX).filter { it !in hidden }) {
            Text(service.label, style = MaterialTheme.typography.titleSmall)
            val items = ui.items[service].orEmpty()
            if (items.isNotEmpty()) CoverStrip(items, { it.url }, { it.image }) { item, width, shift -> ResumeCard(item, width, shift, onPick) }
            when {
                service !in ui.linked && service == Service.NETFLIX -> FilledTonalButton({ login = true }) { Text("Bei Netflix anmelden") }
                service !in ui.linked -> FilledTonalButton({ crunchyLogin = true }) { Text("Bei Crunchyroll anmelden") }
                service in ui.signIn && service == Service.NETFLIX -> FilledTonalButton({ login = true }) { Text("Neu bei Netflix anmelden") }
                service in ui.signIn -> FilledTonalButton({ crunchyLogin = true }) { Text("Neu bei Crunchyroll anmelden") }
                service in ui.problem -> Text(ui.problem.getValue(service), style = MaterialTheme.typography.bodySmall)
                items.isEmpty() -> Text(if (ui.busy) "Wird geladen" else "Nichts angefangen", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (ui.linked.isNotEmpty()) TextButton({ list.refresh(true) }, enabled = !ui.busy, contentPadding = PaddingValues(0.dp)) { Text(if (ui.busy) "Wird geladen" else "Aktualisieren") }
    }
}

@Composable
private fun ResumeCard(item: Resume, width: Dp, shift: () -> Float, onPick: (Resume) -> Unit) = Column(Modifier.width(width).clip(MaterialTheme.shapes.medium).toned(posterTone(item.image)).clickable(role = Role.Button, onClickLabel = "Am Fernseher weiterschauen") { onPick(item) }) {
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).clipToBounds(), contentAlignment = Alignment.BottomStart) {
        // Etwas größer als der Rahmen, damit beim Verschieben kein Rand frei wird.
        AsyncImage(item.image, null, Modifier.fillMaxSize().graphicsLayer { scaleX = 1.16f; scaleY = 1.16f; translationX = -shift() * size.width * 0.08f }, contentScale = ContentScale.Crop)
        item.progress?.let { p -> LinearProgressIndicator({ p }, Modifier.fillMaxWidth().height(4.dp), trackColor = Color.Black.copy(alpha = 0.5f), gapSize = 0.dp, drawStopIndicator = {}) }
    }
    Column(Modifier.padding(12.dp)) {
        Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        Text(item.line, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun NetflixLogin(onDone: (NetflixHistory) -> Unit, onClose: () -> Unit) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    val context = LocalContext.current
    var address by remember { mutableStateOf(NetflixPage.URL) }
    var history by remember { mutableStateOf<NetflixHistory?>(null) }
    var problem by remember { mutableStateOf(if (NetflixPage.available) null else "Bitte „Android System WebView“ im Play Store aktualisieren.") }
    val web = remember {
        if (problem != null) null else NetflixPage.create(context) { r -> r.onSuccess { history = it; problem = null }.onFailure { problem = it.message } }.apply {
            webViewClient = object : NetflixClient() {
                override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) { address = url; history = null }
                // Nach Anmeldung oder Profilwahl führt Netflix zur Startseite; der Verlauf steht woanders.
                override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) { address = url; if (Uri.parse(url).path.orEmpty().trimEnd('/').endsWith("/browse")) view.loadUrl(NetflixPage.URL) }
            }
            loadUrl(NetflixPage.URL)
        }
    }
    DisposableEffect(Unit) { onDispose { CookieManager.getInstance().flush(); web?.destroy() } }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(Uri.parse(address).host.orEmpty(), Modifier.weight(1f))
                IconButton(onClose) { Icon(Icons.Default.Close, "Anmeldung abbrechen") }
            }
            problem?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error) }
            if (web != null) AndroidView({ web }, Modifier.weight(1f).fillMaxWidth().clipToBounds())
            val now = history
            if (now == null) Text("Einmal anmelden, danach kommt die Liste von selbst. Das Lesen dauert ein paar Sekunden.", Modifier.padding(16.dp))
            else Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
                Text("Zuletzt gesehen: ${now.latest ?: "nichts"}")
                Button({ onDone(now) }, Modifier.fillMaxWidth().height(56.dp)) { Text("Dieses Profil nehmen") }
                TextButton({ web?.loadUrl(NetflixPage.PROFILES) }) { Text("Anderes Profil wählen") }
            }
        }
    }
}
