package betterstreaming.app

import android.app.Application
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import betterstreaming.core.*
import dadb.AdbKeyPair
import dadb.Dadb
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

class StreamingApp : Application() {
    lateinit var remote: TvRemote
        private set
    val watchlist by lazy { Watchlist(this) }

    override fun onCreate() {
        super.onCreate()
        remote = TvRemote(this)
        if (!BuildConfig.DEBUG) { Updates.schedule(this); Watchlist.schedule(this) }
    }
}

/**
 * [name]: wie sich das Gerät selbst nennt, [alias]: vom Nutzer vergeben, [type]: z. B. „Fire TV“ oder „LG-Fernseher“.
 * [address]: DIAL-Adresse der YouTube-App bzw. host:port (Chromecast). [id]: feste Gerätekennung.
 */
data class Tv(
    val name: String, val kind: Kind, val address: String = "", val screenId: String = "",
    val type: String = "Smart-TV", val id: String = "", val alias: String = "",
) {
    enum class Kind { DIAL, CAST, CODE }
    val key get() = "$kind:${id.ifEmpty { name }}"
    /** „TV“ sagt nichts aus, dann lieber die Geräteart. */
    val title get() = alias.ifEmpty { if (name.trim().lowercase() in GENERIC) type else name }

    /** IP-Adresse, leer bei Kopplung per TV-Code. */
    val host get() = address.substringAfter("://").substringBefore('/').substringBefore(':')

    /** Ein Chromecast meldet sich über Cast und zusätzlich über DIAL; steuern lässt er sich nur über Cast richtig. */
    fun isSecondEntryOf(other: Tv): Boolean {
        if (kind != Kind.DIAL || other.kind != Kind.CAST) return false
        fun plain(id: String) = id.lowercase().removePrefix("uuid:").replace("-", "")
        return (id.isNotEmpty() && plain(id) == plain(other.id)) || (type in GOOGLE && host == other.host)
    }

    private companion object {
        val GOOGLE = setOf("Chromecast", "Google-Fernseher") // zweiter Name aus Versionen bis 0.3.7
        val GENERIC = setOf("", "tv", "smart tv", "fernseher", "smarttv")
    }
}

/** Fasst doppelt gefundene Geräte zusammen und übernimmt dabei den vergebenen Namen. */
fun RemoteUi.withoutDoubles(): RemoteUi {
    val merged = tvs.associateWith { tv -> tvs.firstOrNull { tv.isSecondEntryOf(it) } }
    if (merged.values.all { it == null }) return this
    val kept = tvs.filter { merged[it] == null }.map { tv ->
        tv.copy(alias = tv.alias.ifEmpty { merged.entries.firstOrNull { it.value == tv }?.key?.alias.orEmpty() })
    }
    fun current(tv: Tv) = (merged[tvs.firstOrNull { it.key == tv.key }] ?: tv).let { target -> kept.firstOrNull { it.key == target.key } ?: tv }
    return copy(tvs = kept, selected = selected.map(::current).distinctBy { it.key })
}

enum class PlayMode { NOW, NEXT, LAST }

/** Hinweis für den Nutzer; [phoneUrl] bietet an, stattdessen am Handy zu öffnen. */
data class Notice(val text: String, val phoneUrl: String? = null)

data class RemoteUi(
    val tvs: List<Tv> = emptyList(),
    /** Gewählte Geräte. Das erste gibt bei Multishare den Takt vor. */
    val selected: List<Tv> = emptyList(),
    val links: Map<String, LinkState> = emptyMap(),
    /** Multishare schließt dieses Handy ein. Gilt nur bis zum Beenden der App, nie stillschweigend beim nächsten Start. */
    val withPhone: Boolean = false,
    val searching: Boolean = false,
    val opening: Boolean = false,
    val notice: Notice? = null,
) {
    /** Angezeigt wird das erste gewählte Gerät, auf dem etwas läuft. */
    val shown: LinkState get() = selected.mapNotNull { links[it.key] }.let { all -> all.firstOrNull { it.player.videoId != null } ?: all.firstOrNull() } ?: LinkState()
    val player: PlayerState get() = shown.player
    val busy: Boolean get() = opening || selected.any { links[it.key]?.busy == true }
    val names: String get() = (selected.map { it.title } + listOfNotNull("Handy".takeIf { withPhone })).joinToString(" + ")
}

/** Eine Fernsteuerung für die ganze App. Gewählte Fernseher bleiben gewählt, bis du sie wechselst. */
class TvRemote(private val app: Context) {
    private val prefs = app.getSharedPreferences("streaming", Context.MODE_PRIVATE)
    private val work = Executors.newSingleThreadScheduledExecutor()
    private val state = MutableStateFlow(load())
    val ui: StateFlow<RemoteUi> = state.asStateFlow()
    private val links = ConcurrentHashMap<String, TvLink>()
    private val accounts = PhoneAccount(app)

    /** Von der YouTube-Seite gemeldet, siehe [PhoneAccount]. */
    fun accountSeen(message: String) = accounts.seen(message)

    init { matchLinks() }

    fun usePhone(on: Boolean) = state.update { it.copy(withPhone = on && it.selected.isNotEmpty()) }

    fun report(text: String) = notify(text)

    fun select(tvs: List<Tv>) {
        state.update { it.copy(selected = tvs, withPhone = it.withPhone && tvs.isNotEmpty()) }
        save()
        matchLinks()
        resumeQuietly()
    }

    @Synchronized
    private fun matchLinks() {
        val wanted = state.value.selected.associateBy { it.key }
        links.keys.filter { it !in wanted }.forEach { key ->
            links.remove(key)?.close()
            state.update { it.copy(links = it.links - key) }
        }
        wanted.forEach { (key, tv) ->
            links.getOrPut(key) {
                // Jede Verbindung braucht eine eigene Kennung, sonst hält YouTube sie für dieselbe Fernbedienung.
                val id = UUID.nameUUIDFromBytes("${deviceId()}/$key".toByteArray()).toString()
                TvLink(tv, id, startByAdb = { fireTv(it) { shell -> TvApps(shell).startYouTube() } }, account = accounts::current, onScreen = { found -> edit(key) { it.copy(screenId = found) } }) { s -> state.update { it.copy(links = it.links + (key to s)) } }
            }.tv = tv
        }
    }

    private fun active() = state.value.selected.mapNotNull { links[it.key] }

    fun noticeShown() = state.update { it.copy(notice = null) }
    private fun notify(text: String, phoneUrl: String? = null) = state.update { it.copy(notice = Notice(text, phoneUrl)) }

    /** Führt [step] auf allen gewählten Geräten gleichzeitig aus und meldet jedes, bei dem es scheitert. */
    private fun onAll(success: String? = null, done: () -> Unit = {}, step: TvLink.((Exception?) -> Unit) -> Unit) {
        val targets = active()
        if (targets.isEmpty()) { notify("Kein Fernseher ausgewählt"); return done() }
        val open = AtomicInteger(targets.size)
        val failed = ConcurrentLinkedQueue<String>()
        targets.forEach { target ->
            target.step { problem ->
                if (problem != null) failed += if (problem is IllegalStateException) problem.message.orEmpty()
                    else "${target.tv.title} nicht erreichbar (${problem.message ?: problem.javaClass.simpleName})"
                if (open.decrementAndGet() == 0) {
                    if (failed.isNotEmpty()) notify(failed.joinToString("\n")) else success?.let { notify(it) }
                    done()
                }
            }
        }
    }

    fun play(link: YouTubeLink, mode: PlayMode = PlayMode.NOW, done: () -> Unit = {}) {
        val names = state.value.names
        onAll(if (mode == PlayMode.NOW) "Spielt auf $names" else "In der Warteschlange auf $names", {
            // Geräte laden unterschiedlich schnell; danach einmal auf dieselbe Stelle bringen.
            if (mode == PlayMode.NOW && active().size > 1) work.schedule({ align() }, 8, TimeUnit.SECONDS)
            done()
        }) { play(link, mode, it) }
    }

    /** Bringt alle gewählten Geräte auf die Stelle des ersten. */
    fun align() {
        val all = active()
        val leader = all.firstOrNull() ?: return
        val video = leader.state.player.videoId
        val positions = all.associateWith { l ->
            l.state.takeIf { it.player.videoId == video && it.player.status == PlayerState.Status.PLAYING }?.positionNow()
        }
        GroupSync.corrections(leader, positions).keys.forEach { late ->
            late.control({}) { seekTo(leader.state.positionNow()) }
        }
    }

    fun toggle() {
        val paused = state.value.player.status == PlayerState.Status.PAUSED
        onAll { control(it) { if (paused) resume() else pause() } }
    }
    fun next() = onAll { control(it) { next() } }
    fun previous() = onAll { control(it) { previous() } }
    fun seekTo(seconds: Double) = onAll { control(it) { seekTo(seconds) } }
    fun jump(by: Double) = seekTo(state.value.shown.positionNow() + by)

    /** Jedes Gerät behält seine eigene Lautstärke und wird nur um denselben Schritt verändert. */
    fun changeVolume(by: Int) = active().forEach { link ->
        val now = link.state.player.volume ?: return@forEach
        val target = (now + by).coerceIn(0, 100)
        link.showVolume(target)
        link.control({}) { setVolume(target) }
    }

    fun resumeQuietly(done: () -> Unit = {}) {
        val targets = active()
        if (targets.isEmpty()) return done()
        val open = AtomicInteger(targets.size)
        targets.forEach { it.resumeQuietly { if (open.decrementAndGet() == 0) done() } }
    }

    fun rename(tv: Tv, alias: String) = edit(tv.key) { it.copy(alias = alias.trim()) }

    /** Ändert ein gespeichertes Gerät überall, wo es vorkommt. */
    private fun edit(key: String, change: (Tv) -> Tv) {
        state.update { old ->
            fun apply(list: List<Tv>) = list.map { if (it.key == key) change(it) else it }
            old.copy(tvs = apply(old.tvs), selected = apply(old.selected))
        }
        state.value.tvs.firstOrNull { it.key == key }?.let { links[key]?.tv = it }
        save()
    }

    /** Mit [target] gehört der Code zu diesem schon gefundenen Gerät, sonst entsteht ein neuer Eintrag. */
    fun pair(code: String, target: Tv?, addToGroup: Boolean) = work.execute {
        try {
            val screen = LoungeClient("Better Streaming", deviceId()).pair(code)
            if (target != null) {
                edit(target.key) { it.copy(screenId = screen.id) }
                resumeQuietly()
                notify("${target.title} gekoppelt")
                return@execute
            }
            val tv = Tv(screen.name, Tv.Kind.CODE, screenId = screen.id, type = "Per TV-Code gekoppelt")
            remember(tv)
            select(if (addToGroup) state.value.selected.filter { it.key != tv.key } + tv else listOf(tv))
            notify("${tv.title} gekoppelt")
        } catch (e: Exception) {
            Log.w("BetterStreaming", "Koppeln", e)
            notify("Koppeln fehlgeschlagen. Ist der TV-Code noch gültig?")
        }
    }

    // --- Andere Dienste am Fire TV ---

    fun open(service: Service, url: String?, done: () -> Unit = {}) {
        val phone = url ?: service.home
        val targets = state.value.selected
        if (targets.isEmpty()) { notify("Kein Fernseher ausgewählt"); return done() }
        state.update { it.copy(opening = true) }
        val open = AtomicInteger(targets.size)
        val answers = ConcurrentLinkedQueue<String>()
        val anyFailed = AtomicInteger()
        targets.forEach { tv ->
            thread(isDaemon = true) {
                answers += try { tv.let {
                    if (tv.type == "LG-Fernseher") {
                        lg(tv, service, url)
                        return@let "${service.label} öffnet auf ${tv.title}"
                    }
                    check(tv.kind == Tv.Kind.DIAL && tv.type == "Fire TV") { "${tv.title}: ${service.label} geht dort nur über die App am Handy" }
                    when (fireTv(tv) { TvApps(it).open(service, url) }) {
                        TvApps.Result.TITLE -> "${service.label} öffnet auf ${tv.title}"
                        TvApps.Result.APP_ONLY -> if (url == null) "${service.label} öffnet auf ${tv.title}" else "${tv.title}: nur ${service.label} geöffnet, Titel dort suchen"
                        TvApps.Result.NOT_INSTALLED -> error("${service.label} ist auf ${tv.title} nicht installiert")
                    }
                } } catch (e: Exception) {
                    Log.w("BetterStreaming", "Öffnen auf ${tv.title}", e)
                    anyFailed.incrementAndGet()
                    if (e is IllegalStateException && e.message != null) e.message!!
                    else "${tv.title}: Zugriff fehlt. Am Fire TV in den Entwickleroptionen ADB-Debugging einschalten und die Nachfrage bestätigen."
                }
                if (open.decrementAndGet() == 0) {
                    state.update { it.copy(opening = false) }
                    notify(answers.joinToString("\n"), phone.takeIf { anyFailed.get() > 0 })
                    done()
                }
            }
        }
    }

    private fun lg(tv: Tv, service: Service, url: String?) = try {
        LgLine.open(tv.host).use { line -> LgApps(line, prefs.getString("lg:${tv.key}", "").orEmpty()) { prefs.edit().putString("lg:${tv.key}", it).apply() }.open(service, url) }
    } catch (e: Exception) {
        throw IllegalStateException("${tv.title}: ${if (e is IllegalStateException) e.message else "Fernseher antwortet nicht"}", e)
    }

    private fun <T> fireTv(tv: Tv, block: ((String) -> String) -> T): T {
        val host = java.net.URI(tv.address).host
        // Langes Zeitlimit: Beim ersten Mal wartet der Fire TV auf die Bestätigung mit der Fernbedienung.
        return Dadb.create(host, 5555, adbKey(), 3_000, 45_000).use { adb -> block { adb.shell(it).allOutput } }
    }

    @Synchronized
    private fun adbKey(): AdbKeyPair {
        val private = File(app.filesDir, "adbkey")
        val public = File(app.filesDir, "adbkey.pub")
        if (!private.exists() || !public.exists()) AdbKeyPair.generate(private, public)
        return AdbKeyPair.read(private, public)
    }

    // --- Gerätesuche ---

    fun search() {
        if (state.value.searching) return
        state.update { it.copy(searching = true) }
        thread(isDaemon = true) {
            runCatching {
                DialFinder.locations().forEach { url ->
                    runCatching { DialFinder.describe(url) }.getOrNull()?.let { remember(Tv(it.name, Tv.Kind.DIAL, it.youtubeUrl, type = it.type, id = it.id)) }
                }
            }.onFailure { Log.i("BetterStreaming", "DIAL-Suche: $it") }
        }
        val nsd = app.getSystemService(NsdManager::class.java)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) = resolve(nsd, info)
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) { Log.i("BetterStreaming", "Cast-Suche: $code") }
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }
        runCatching { nsd.discoverServices("_googlecast._tcp", NsdManager.PROTOCOL_DNS_SD, listener) }
        thread(isDaemon = true) {
            TimeUnit.SECONDS.sleep(8)
            runCatching { nsd.stopServiceDiscovery(listener) }
            state.update { it.copy(searching = false) }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolve(nsd: NsdManager, info: NsdServiceInfo, attempt: Int = 0) {
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onServiceResolved(found: NsdServiceInfo) {
                val host = found.host?.hostAddress ?: return
                val name = found.attributes["fn"]?.toString(Charsets.UTF_8) ?: found.serviceName
                val model = found.attributes["md"]?.toString(Charsets.UTF_8)?.ifBlank { null } ?: "Chromecast"
                val id = found.attributes["id"]?.toString(Charsets.UTF_8).orEmpty()
                remember(Tv(name, Tv.Kind.CAST, "$host:${found.port}", type = model, id = id))
            }
            override fun onResolveFailed(failed: NsdServiceInfo, code: Int) {
                // Ältere Android-Versionen lösen nur ein Gerät gleichzeitig auf.
                if (code == NsdManager.FAILURE_ALREADY_ACTIVE && attempt < 8) {
                    runCatching { work.schedule({ resolve(nsd, info, attempt + 1) }, 500, TimeUnit.MILLISECONDS) }
                }
            }
        })
    }

    private fun remember(found: Tv) {
        var stored = found
        state.update { old ->
            // Einträge aus älteren Versionen haben noch keine Kennung und werden übernommen.
            fun same(it: Tv) = it.key == found.key || (it.kind == found.kind && it.id.isEmpty() && it.name == found.name)
            val known = old.tvs.firstOrNull(::same)
            stored = found.copy(alias = known?.alias.orEmpty(), screenId = found.screenId.ifEmpty { known?.screenId.orEmpty() })
            old.copy(
                tvs = (old.tvs.filterNot(::same) + stored).sortedBy { it.title.lowercase() },
                selected = old.selected.map { if (same(it)) stored else it }.distinctBy { it.key }, // neue IP übernehmen
            ).withoutDoubles()
        }
        matchLinks()
        save()
    }

    // --- Speicher ---

    @Synchronized
    private fun save() {
        val now = state.value
        val list = JSONArray(now.tvs.map { JSONObject().put("n", it.name).put("k", it.kind.name).put("a", it.address).put("s", it.screenId).put("t", it.type).put("i", it.id).put("l", it.alias) })
        prefs.edit().putString("tvs", list.toString()).putString("selected", JSONArray(now.selected.map { it.key }).toString()).apply()
    }

    private fun load(): RemoteUi = runCatching {
        val list = JSONArray(prefs.getString("tvs", "[]"))
        val tvs = (0 until list.length()).map { list.getJSONObject(it) }
            .map { Tv(it.getString("n"), Tv.Kind.valueOf(it.getString("k")), it.getString("a"), it.getString("s"), it.optString("t", "Smart-TV"), it.optString("i"), it.optString("l")) }
        val keys = JSONArray(prefs.getString("selected", "[]"))
        RemoteUi(tvs, (0 until keys.length()).mapNotNull { i -> tvs.firstOrNull { it.key == keys.getString(i) } }).withoutDoubles()
    }.getOrDefault(RemoteUi())

    @Synchronized
    private fun deviceId(): String = prefs.getString("device", null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString("device", it).apply() }
}
