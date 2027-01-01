package betterstreaming.app

import android.app.Application
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.SystemClock
import android.util.Log
import betterstreaming.core.*
import dadb.AdbException
import dadb.AdbKeyPair
import dadb.Dadb
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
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
    val seen by lazy { SeenTitles(this) }
    val services by lazy { MyServices(this) }
    val progress by lazy { Progress(this) }
    val lists by lazy { FilmLists(this) }
    val webCast by lazy { WebCast(this, remote) }
    val anime by lazy { AnimeList(this) }
    val crunchy by lazy { CrunchySync(this, anime) }
    val resume by lazy { ResumeList(this, watched = seen::fromNetflix) }
    val series by lazy { CrunchySeries(this) }
    val fire by lazy { FireWatch(this, remote) }
    val ads by lazy { AdBlock(this) }
    val projectivy by lazy { Projectivy(this, remote) }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    override fun onCreate() {
        super.onCreate()
        // Sonst meldet Compose Android nur seine eigenen Textfelder, etwa die Adresszeile, und verdeckt die Webseite
        // darunter: Bitwarden und andere Passwortmanager sähen deren Anmeldefelder nie. Eigene Anmeldefelder hat die App nicht.
        androidx.compose.ui.ComposeUiFlags.isSemanticAutofillEnabled = false
        remote = TvRemote(this)
        Watch(this, remote)
        if (!BuildConfig.DEBUG) { Updates.schedule(this); Watchlist.schedule(this); CrunchySync.schedule(this) }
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
    return copy(
        tvs = kept, selected = selected.map(::current).distinctBy { it.key },
        standard = standard.map { key -> tvs.firstOrNull { it.key == key }?.let(::current)?.key ?: key }.toSet(),
        hidden = hidden.map { key -> tvs.firstOrNull { it.key == key }?.let(::current)?.key ?: key }.toSet(),
    )
}

enum class PlayMode { NOW, NEXT, LAST }

/** Hinweis für den Nutzer; [phone] bietet an, stattdessen die App am Handy zu öffnen. [direct]: ohne Rückfrage, weil es nur dort weitergeht. */
data class Notice(val text: String, val phone: PhoneLink? = null, val direct: Boolean = false)

/** Vorgemerktes oder zuletzt gesehenes Video. */
data class Video(val id: String, val position: Double = 0.0)

/** Einschlaftimer: [at] nach SystemClock.elapsedRealtime, null = am Ende des laufenden Videos [video]. */
data class Sleep(val at: Long?, val video: String? = null)

data class RemoteUi(
    val tvs: List<Tv> = emptyList(),
    /** Gewählte Geräte. Das erste gibt bei Multishare den Takt vor. */
    val selected: List<Tv> = emptyList(),
    val links: Map<String, LinkState> = emptyMap(),
    /** Multishare schließt dieses Handy ein. Gilt nur bis zum Beenden der App, nie stillschweigend beim nächsten Start. */
    val withPhone: Boolean = false,
    /** Das Handy ist selbst das Ziel, ohne Fernseher. Gilt wie [withPhone] nie stillschweigend beim nächsten Start. */
    val phone: Boolean = false,
    /** Geräte, die sich von selbst auswählen, sobald genau eins davon an ist. */
    val standard: Set<String> = emptySet(),
    /** Von dir ausgeblendet, z. B. ein fremdes Gerät. Bleibt es auch, wenn die Suche es wieder findet. */
    val hidden: Set<String> = emptySet(),
    /** Beim Öffnen wird gerade geprüft, welches Standardgerät an ist. */
    val detecting: Boolean = false,
    /** Es soll etwas abspielen, aber kein Ziel steht fest: Auswahl zeigen. */
    val asking: Boolean = false,
    val searching: Boolean = false,
    /** Je Gerät, ob es gerade an ist; fehlt, solange nicht geprüft. */
    val on: Map<String, Boolean> = emptyMap(),
    val opening: Boolean = false,
    val notice: Notice? = null,
    /** Was über diese App vorgemerkt wurde. Der Fernseher selbst verrät seine Warteschlange nicht. */
    val queue: List<Video> = emptyList(),
    val last: Video? = null,
    val titles: Map<String, String> = emptyMap(),
    val sleep: Sleep? = null,
    val skipSponsors: Boolean = true,
) {
    val playing: Boolean get() = player.videoId != null && player.status in setOf(PlayerState.Status.PLAYING, PlayerState.Status.PAUSED, PlayerState.Status.BUFFERING, PlayerState.Status.AD)
    val title: String? get() = player.videoId?.let { titles[it] }
    /** Ob feststeht, wo etwas abspielt. */
    val ready: Boolean get() = phone || selected.isNotEmpty()
    val fireTvs: List<Tv> get() = selected.filter { it.kind == Tv.Kind.DIAL && it.type == "Fire TV" }
    /** Angezeigt wird das erste gewählte Gerät, auf dem etwas läuft. */
    val shown: LinkState get() = selected.mapNotNull { links[it.key] }.let { all -> all.firstOrNull { it.player.videoId != null } ?: all.firstOrNull() } ?: LinkState()
    val player: PlayerState get() = shown.player
    /** Für die Auswahl: was an ist, dazu das schon Gewählte, damit es sich abwählen lässt. Standardgeräte stehen vorn. */
    val active: List<Tv> get() = visible.filter { on[it.key] == true || selected.any { s -> s.key == it.key } }.sortedBy { it.key !in standard }
    /** Was ohne Zutun gewählt wird: das einzige eingeschaltete Standardgerät. Bei keinem oder mehreren entscheidest du. */
    val automatic: List<Tv> get() = visible.filter { it.key in standard && on[it.key] == true }.takeIf { it.size == 1 }.orEmpty()
    val inactive: List<Tv> get() = visible - active.toSet()
    val visible: List<Tv> get() = tvs.filter { it.key !in hidden }
    val busy: Boolean get() = opening || selected.any { links[it.key]?.busy == true }
    val names: String get() = (selected.map { it.title } + listOfNotNull("Handy".takeIf { withPhone || phone })).joinToString(" + ")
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

    /** Auswahl von Hand. Was du wählst, wird Standardgerät, außer du hast ihm das genommen. */
    fun select(tvs: List<Tv>) {
        decided = true
        val refused = prefs.getStringSet("keinStandard", emptySet()).orEmpty()
        state.update { it.copy(standard = it.standard + (tvs.map(Tv::key) - refused)) }
        choose(tvs)
    }

    /** Das Handy selbst als Ziel. */
    fun selectPhone() { decided = true; choose(emptyList(), phone = true) }

    fun setStandard(tv: Tv, on: Boolean) {
        val refused = prefs.getStringSet("keinStandard", emptySet()).orEmpty()
        prefs.edit().putStringSet("keinStandard", if (on) refused - tv.key else refused + tv.key).apply()
        state.update { it.copy(standard = if (on) it.standard + tv.key else it.standard - tv.key) }
        save()
    }

    fun setHidden(tv: Tv, on: Boolean) {
        if (on) {
            setStandard(tv, false)
            if (state.value.selected.any { it.key == tv.key }) choose(state.value.selected.filter { it.key != tv.key })
        } else prefs.edit().putStringSet("keinStandard", prefs.getStringSet("keinStandard", emptySet()).orEmpty() - tv.key).apply()
        state.update { it.copy(hidden = if (on) it.hidden + tv.key else it.hidden - tv.key) }
        save()
    }

    // --- Standardgerät erkennen ---

    /** Am Handy läuft gerade ein YouTube-Video; dann bleibt es das Ziel. */
    @Volatile var phoneBusy = false

    /** Solange noch nichts gewählt ist: Ist inzwischen ein Standardgerät an? */
    fun lookAgain() {
        val now = state.value
        if (!decided && !now.ready && !now.detecting) now.visible.filter { it.key in now.standard }.forEach(::check)
    }

    /** Deine Wahl oder ein Start gilt, bis die App eine Weile weg war. Solange wechselt nichts von selbst. */
    @Volatile private var decided = false
    @Volatile private var leftAt = 0L

    fun left() { leftAt = SystemClock.elapsedRealtime() }

    /** Beim Öffnen: nachsehen, welches Standardgerät an ist. */
    fun detect() {
        if (leftAt > 0 && SystemClock.elapsedRealtime() - leftAt > AWAY) { decided = false; leftAt = 0 }
        val known = state.value.tvs.filter { it.key in state.value.standard }
        if (decided || known.isEmpty() || state.value.detecting) { search(); return resumeQuietly() }
        val searching = state.value.searching
        // Was vorhin an war, zählt nicht mehr.
        state.update { it.copy(detecting = true, on = it.on - known.map(Tv::key).toSet()) }
        // Erst wenn klar ist, ob dort schon etwas läuft, darf die Auswahl wechseln.
        val asked = CountDownLatch(1)
        resumeQuietly { asked.countDown() }
        if (searching) known.forEach(::check) else search()
        thread(isDaemon = true) {
            val end = SystemClock.elapsedRealtime() + 6_000
            while (SystemClock.elapsedRealtime() < end && (asked.count > 0 || known.any { k -> state.value.let { now -> now.tvs.any { it.key == k.key } && k.key !in now.on } })) Thread.sleep(50)
            settle()
            state.update { it.copy(detecting = false) }
        }
    }

    private fun settle() {
        val now = state.value
        val app = app.applicationContext as? StreamingApp
        if (decided || phoneBusy || now.standard.isEmpty() || now.playing || now.opening || app?.webCast?.ui?.value?.video != null || app?.fire?.ui?.value != null) return
        val tvs = now.automatic
        if (now.phone || tvs.map { it.key } != now.selected.map { it.key }) choose(tvs)
    }

    // --- Erst wählen, dann starten ---

    private var later: (() -> Unit)? = null

    /** Führt [start] aus, sobald ein Ziel feststeht, und fragt danach, falls sich keins von selbst ergibt. */
    internal fun whenReady(start: () -> Unit) {
        if (state.value.detecting) {
            notify("Suche Geräte …")
            thread(isDaemon = true) { while (state.value.detecting) Thread.sleep(50); whenReady(start) }
        } else if (state.value.ready) { decided = true; start() }
        else { later = start; state.update { it.copy(asking = true) } }
    }

    /** Die Auswahl ist zu. */
    fun asked() {
        val start = later.also { later = null }
        state.update { it.copy(asking = false) }
        if (state.value.ready) start?.invoke()
    }

    private fun choose(tvs: List<Tv>, phone: Boolean = false) {
        state.update { it.copy(selected = tvs, phone = phone, withPhone = it.withPhone && tvs.isNotEmpty()) }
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
                TvLink(tv, id, openByAdb = { to, video, whenOpen ->
                    if (to.type != "Fire TV") null else {
                        if (!trusts(to)) notify("${to.title}: Falls dort eine Nachfrage erscheint, „Immer zulassen“ bestätigen")
                        // Solange die App offen ist, steht meist schon eine Leitung; eine neue kostet rund eine Sekunde.
                        val fast = if (video == null || !trusts(to)) null else runCatching { onLine(to) { TvApps(::shell).youTubeFast(video, whenOpen) } }.onFailure { Log.i("BetterStreaming", "Schneller Start: $it") }.getOrNull()
                        // Danach steht die Leitung für Pause und Weiter schon bereit.
                        (fast ?: fireTv(to) { shell -> TvApps(shell).youTube(video) }).also { fireReady(to) }
                    }
                }, setByAdb = { to, play -> if (to.type != "Fire TV" || !trusts(to)) null else onLine(to) { setPlaying(TvApps.YOUTUBE, play) } },
                    moveByAdb = { to, how, may -> to.type == "Fire TV" && trusts(to) && onLine(to) { may() && move(TvApps.YOUTUBE, how) } }, account = accounts::current, onScreen = { found -> edit(key) { it.copy(screenId = found) } }) { s -> state.update { it.copy(links = it.links + (key to s)) } }
            }.tv = tv
        }
    }

    private fun active() = state.value.selected.mapNotNull { links[it.key] }

    fun noticeShown() = state.update { it.copy(notice = null) }
    private fun notify(text: String, phone: PhoneLink? = null, direct: Boolean = false) = state.update { it.copy(notice = Notice(text, phone, direct)) }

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
        decided = true
        onAll(if (mode == PlayMode.NOW) "Spielt auf $names" else "In der Warteschlange auf $names", {
            // Geräte laden unterschiedlich schnell; danach einmal auf dieselbe Stelle bringen.
            link.videoId?.let { id ->
                setQueue { q -> when (mode) { PlayMode.NOW -> emptyList(); PlayMode.NEXT -> listOf(Video(id)) + (q - Video(id)); PlayMode.LAST -> (q - Video(id)) + Video(id) } }
            }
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
        onAll { setPlaying(paused, it) }
    }
    fun pause() = onAll { setPlaying(false, it) }
    fun resume() = onAll { setPlaying(true, it) }
    fun setSpeed(speed: Double) = onAll { control(it) { setSpeed(speed) } }
    fun setSubtitles(language: String?) { active().forEach { l -> l.state.player.videoId?.let { id -> l.control(::report) { setSubtitles(id, language) } } } }
    private fun report(problem: Exception?) { if (problem != null) notify("Fernseher nicht erreichbar") }

    // --- Warteschlange, Timer, zuletzt gesehen ---

    private fun setQueue(change: (List<Video>) -> List<Video>) {
        state.update { it.copy(queue = change(it.queue)) }
        prefs.edit().putString("queue", JSONArray(state.value.queue.map { it.id }).toString()).apply()
    }

    fun unqueue(id: String) {
        setQueue { q -> q.filter { it.id != id } }
        onAll { control(it) { remove(id) } }
    }

    /** Der Fernseher kennt nur Entfernen und Anhängen: alles Vorgemerkte raus und in neuer Reihenfolge wieder an. */
    fun moveUp(id: String) {
        val old = state.value.queue
        val at = old.indexOfFirst { it.id == id }
        if (at < 1) return
        val new = old.toMutableList().apply { add(at - 1, removeAt(at)) }
        setQueue { new }
        // Was davor steht, bleibt unberührt.
        onAll { control(it) { new.drop(at - 1).run { forEach { v -> remove(v.id) }; forEach { v -> enqueue(v.id) } } } }
    }

    internal fun started(id: String) {
        val at = state.value.queue.indexOfFirst { it.id == id }
        if (at >= 0) setQueue { it.drop(at + 1) }
    }

    fun sleepIn(minutes: Int) = state.update { it.copy(sleep = Sleep(SystemClock.elapsedRealtime() + minutes * 60_000L)) }
    fun sleepAfterVideo() = state.update { it.copy(sleep = Sleep(null, it.player.videoId)) }
    fun stayAwake() = state.update { it.copy(sleep = null) }

    fun skipSponsors(on: Boolean) {
        state.update { it.copy(skipSponsors = on) }
        prefs.edit().putBoolean("sponsors", on).apply()
    }

    internal fun named(id: String, title: String) = state.update { it.copy(titles = it.titles + (id to title)) }

    internal fun seen(video: Video) {
        if (video == state.value.last) return
        state.update { it.copy(last = video) }
        prefs.edit().putString("last", video.id).putFloat("lastAt", video.position.toFloat()).apply()
    }

    fun playLast(done: () -> Unit = {}) {
        val last = state.value.last ?: return done()
        play(YouTubeLink(last.id, null, last.position.toInt()), done = done)
    }

    /** Für Kachel und Widget: Die App lief vielleicht gar nicht, deshalb erst verbinden. */
    fun toggleFromOutside(orLast: Boolean, done: (String?) -> Unit) {
        // Hat sich beim Öffnen nichts von selbst ergeben, gilt hier das zuletzt gewählte Gerät.
        if (state.value.selected.isEmpty()) choose(remembered(state.value.tvs))
        val tv = state.value.fireTvs.singleOrNull()?.takeIf { state.value.selected.size == 1 && trusts(it) }
        if (tv == null) return resumeQuietly { toggleNow(orLast, done) }
        // Am Fire TV sofort, ohne vorher über das Internet zu verbinden.
        thread(isDaemon = true, name = "tv-kachel") {
            val play = runCatching { onLine(tv) { flip(TvApps.YOUTUBE) } }.onFailure { Log.i("BetterStreaming", "Kachel: $it") }.getOrNull()
            if (play == null) return@thread resumeQuietly { toggleNow(orLast, done) }
            active().singleOrNull()?.expect(play)
            // Aus dem Bildschirmschoner überhört die TV-App den ersten Befehl manchmal.
            for (round in 0 until 4) { Thread.sleep(700); if (runCatching { onLine(tv) { setPlaying(TvApps.YOUTUBE, play) } }.getOrNull() != false) break }
            resumeQuietly { done(null) }
        }
    }

    private fun toggleNow(orLast: Boolean, done: (String?) -> Unit) {
        val end = { done(state.value.notice?.text.takeIf { state.value.player.videoId == null }) }
        when {
            state.value.selected.isEmpty() -> done("Erst in der App einen Fernseher wählen")
            state.value.playing -> { val paused = state.value.player.status == PlayerState.Status.PAUSED; onAll(done = end) { setPlaying(paused, it) } }
            orLast && state.value.last != null -> playLast(end)
            else -> done("Am Fernseher läuft gerade nichts")
        }
    }

    internal fun activeLinks(): List<TvLink> = active()

    // --- Fernbedienung für den Fire TV ---

    private val keys = Executors.newSingleThreadExecutor()
    private var line: Pair<String, FireLine>? = null

    private fun line(tv: Tv): FireLine {
        if (line?.first != tv.host) { closeLine(); line = tv.host to FireLine(app, Dadb.create(tv.host, 5555, adbKey(), 3_000, if (trusts(tv)) 8_000 else 45_000)) }
        return line!!.second
    }

    /** Die Leitung bleibt zwischen zwei Tasten offen, sonst reagiert der Fire TV träge. */
    fun fireKey(tv: Tv, action: FireKeys.() -> Unit) = keys.execute {
        try {
            val old = line?.first == tv.host
            // Eine länger offene Leitung kann inzwischen tot sein, etwa nach einem WLAN-Wechsel.
            try { line(tv).keys().action() } catch (e: Exception) { if (!old) throw e; closeLine(); line(tv).keys().action() }
            trusted(tv)
        } catch (e: Exception) {
            Log.w("BetterStreaming", "Fernbedienung ${tv.title}", e)
            closeLine()
            notify(FireAccess.explain(tv.title, e))
        }
    }
    /** Solange eine Taste gehalten wird, fragt niemand den Stand ab; sonst käme das Loslassen zu spät an. */
    @Volatile internal var holding = false
        private set

    fun fireHold(tv: Tv, key: FireKeys.Key, on: Boolean) {
        val fire = (app.applicationContext as? StreamingApp)?.fire
        // Crunchyroll springt je Druck nur zehn Sekunden und kennt kein Halten.
        val taps = (key == FireKeys.Key.FORWARD || key == FireKeys.Key.REWIND) && fire?.ui?.value?.now?.service == Service.CRUNCHYROLL
        holding = on
        if (on) fire?.follow(tv)
        fireKey(tv) { if (on) hold(key, taps) else release(key) }
        if (!on) fire?.wakeSoon()
    }

    /** Baut die Leitung schon auf, bevor die erste Taste kommt. */
    fun fireReady(tv: Tv) { if (trusts(tv)) keys.execute { runCatching { line(tv).prepare() }.onFailure { closeLine() } } }
    /** Hält die Leitung offen, solange am Fire TV etwas läuft; ist sie tot, entsteht gleich eine neue und nicht erst beim nächsten Tipp. */
    internal fun keepReady() {
        val tv = state.value.fireTvs.firstOrNull()?.takeIf(::trusts) ?: return
        keys.execute { runCatching { line(tv).run { prepare(); shell("true") } }.onFailure { closeLine(); runCatching { line(tv).prepare() }.onFailure { closeLine() } } }
    }
    /** Läuft am Fire TV noch etwas, bleibt die Leitung für die Leiste offen. */
    fun fireDone() { if ((app.applicationContext as? StreamingApp)?.fire?.ui?.value == null) keys.execute(::closeLine) }
    internal fun trusts(tv: Tv) = prefs.getBoolean("adb:${tv.key}", false)

    /** Blockiert, bis das Paket auf dem Fire TV installiert ist. */
    internal fun install(tv: Tv, apk: java.io.File) = Dadb.create(tv.host, 5555, adbKey(), 5_000, 180_000).use { adb ->
        val answer = adb.install(apk, "-r")
        check(answer is dadb.InstallResult.Success) { answer.toString() }
    }

    /** Blockiert. Null, wenn am Fire TV keine der Dienst-Apps offen ist. */
    internal fun firePlaying(tv: Tv): FirePlaying? = onLine(tv) { FirePlaying.read(shell(FirePlaying.ASK))?.let { it.with(media()) } }

    /** Blockiert. Benutzt die offene Leitung der Fernbedienung. */
    internal fun <T> onLine(tv: Tv, block: FireLine.() -> T): T = try {
        keys.submit<T> { try { line(tv).block() } catch (e: Exception) { closeLine(); throw e } }.get(20, TimeUnit.SECONDS)
    } catch (e: java.util.concurrent.ExecutionException) { throw e.cause as? Exception ?: e }
    private fun closeLine() { runCatching { line?.second?.close() }; line = null }

    fun next() = onAll { next(it) }
    fun previous() = onAll { previous(it) }
    fun seekTo(seconds: Double) = onAll { seekTo(seconds, it) }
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

    /** [find] sucht zu [url] kurz vor dem Start am Fire TV das bessere Ziel und darf blockieren. [page]: was am Handy aufgeht, falls es am Fernseher nicht geht; dort soll nichts von selbst abspielen. */
    fun open(service: Service, url: String?, page: String? = url, find: (String) -> String = { it }, done: () -> Unit = {}) {
        if (state.value.detecting || !state.value.ready) return whenReady { open(service, url, page, find, done) }
        if (state.value.phone) {
            // Hier hast du das Handy ausdrücklich gewählt, also darf es die Folge selbst sein.
            thread(isDaemon = true) { notify("${service.label} öffnet am Handy", PhoneLink(service, url?.let(find) ?: page), direct = true); done() }
            return
        }
        decided = true
        val phone = PhoneLink(service, page)
        val turn = opened.incrementAndGet()
        val targets = state.value.selected
        // Chromecast und Co. nehmen einen Dienst nur von dessen eigener App an.
        if (targets.none { it.type == "LG-Fernseher" || it.kind == Tv.Kind.DIAL && it.type == "Fire TV" }) {
            notify("${service.label}: in der App über das Cast-Symbol mit ${targets.joinToString(" und ") { it.title }} verbinden", phone, direct = !phone.plays)
            return done()
        }
        state.update { it.copy(opening = true) }
        val open = AtomicInteger(targets.size)
        val answers = ConcurrentLinkedQueue<String>()
        val anyFailed = AtomicInteger()
        targets.forEach { tv ->
            thread(isDaemon = true) {
                var follow = false; var goal = url; var stale = emptySet<String>()
                answers += try { tv.let {
                    if (tv.type == "LG-Fernseher") {
                        lg(tv, service, url)
                        return@let "${service.label} öffnet auf ${tv.title}"
                    }
                    check(tv.kind == Tv.Kind.DIAL && tv.type == "Fire TV") { "${tv.title}: ${service.label} geht dort nur über die App am Handy" }
                    if (!prefs.getBoolean("adb:${tv.key}", false)) notify("${tv.title}: Falls dort eine Nachfrage erscheint, „Immer zulassen“ bestätigen")
                    goal = url?.let(find)
                    when (fireTv(tv) { shell -> TvApps(shell).run { open(service, goal).also { stale = this.stale } } }) {
                        TvApps.Result.TITLE -> { follow = service == Service.CRUNCHYROLL; "${service.label} öffnet auf ${tv.title}" }
                        TvApps.Result.APP_ONLY -> if (url == null) "${service.label} öffnet auf ${tv.title}" else "${tv.title}: nur ${service.label} geöffnet, Titel dort suchen"
                        TvApps.Result.NOT_INSTALLED -> error("${service.label} ist auf ${tv.title} nicht installiert")
                    }
                } } catch (e: Exception) {
                    Log.w("BetterStreaming", "Öffnen auf ${tv.title}", e)
                    anyFailed.incrementAndGet()
                    FireAccess.explain(tv.title, e)
                }
                if (open.decrementAndGet() == 0) {
                    state.update { it.copy(opening = false) }
                    notify(answers.joinToString("\n"), phone.takeIf { anyFailed.get() > 0 })
                    done()
                    (app.applicationContext as? StreamingApp)?.fire?.wake()
                }
                goal?.takeIf { follow }?.let { settle(tv, it, turn, stale) }
            }
        }
    }

    private val opened = AtomicInteger()

    /** Bleibt nach dem Start dran, bis Crunchyroll wirklich beim Titel ist. */
    private fun settle(tv: Tv, url: String, turn: Int, stale: Set<String>) = try {
        fireTv(tv) { TvApps(it).settle(url, stale, { opened.get() == turn }, { notify("Falls ${tv.title} nach dem Profil fragt: auswählen, der Titel öffnet sich danach von selbst") }) }
            ?.let { notify("${tv.title}: Crunchyroll öffnet den Titel nicht (hängt bei $it)") }
    } catch (e: Exception) { Log.w("BetterStreaming", "Crunchyroll auf ${tv.title}", e) }

    private fun lg(tv: Tv, service: Service, url: String?) = lg(tv) { open(service, url) }

    internal fun <T> lg(tv: Tv, action: LgApps.() -> T): T = try {
        LgLine.open(tv.host).use { line -> LgApps(line, prefs.getString("lg:${tv.key}", "").orEmpty()) { prefs.edit().putString("lg:${tv.key}", it).apply() }.action() }
    } catch (e: Exception) {
        throw IllegalStateException("${tv.title}: ${if (e is IllegalStateException) e.message else "Fernseher antwortet nicht"}", e)
    }

    internal fun <T> fireTv(tv: Tv, block: ((String) -> String) -> T): T {
        val host = java.net.URI(tv.address).host
        // Langes Zeitlimit: Beim ersten Mal wartet der Fire TV auf die Bestätigung mit der Fernbedienung.
        fun run() = Dadb.create(host, 5555, adbKey(), 3_000, 45_000).use { adb -> block { adb.shell(it).allOutput } }
        return try {
            try { run() } catch (e: AdbException) { if (!FireAccess.again(e)) throw e; Thread.sleep(500); run() }
        } catch (e: AdbException) { throw IllegalStateException(FireAccess.explain(tv.title, e), e) }.also { trusted(tv) }
    }

    /** Ohne frühere Freigabe würde schon eine Nachfrage am Fernseher aufgehen; geprüft wird per ADB deshalb nur danach. */
    private fun trusted(tv: Tv) { if (!prefs.getBoolean("adb:${tv.key}", false)) prefs.edit().putBoolean("adb:${tv.key}", true).apply() }

    /** Prüft im Hintergrund, ob das Gerät an ist. Startet und weckt nichts. */
    private fun check(tv: Tv) {
        thread(isDaemon = true) {
            val on = runCatching { isOn(tv) }.onFailure { Log.i("BetterStreaming", "${tv.title} antwortet nicht: $it") }.getOrDefault(false)
            // Eine Prüfung der alten Adresse darf die neue nicht überschreiben.
            state.update { now -> if (now.tvs.any { it.key == tv.key && it.address == tv.address }) now.copy(on = now.on + (tv.key to on)) else now }
            // Kam ein Standardgerät erst nach dem Öffnen dazu, zählt es auch noch.
            if (!state.value.detecting) settle()
        }
    }

    private fun isOn(tv: Tv): Boolean = when (tv.kind) {
        Tv.Kind.CAST -> CastLauncher.awake(tv.address.substringBeforeLast(':'), tv.address.substringAfterLast(':').toInt())
        Tv.Kind.CODE -> LoungeClient("Better Streaming", deviceId()).isOnline(tv.screenId)
        Tv.Kind.DIAL -> DialFinder.reachable(DialFinder.Device(tv.name, tv.address)) &&
            !(prefs.getBoolean("adb:${tv.key}", false) && runCatching { Dadb.create(tv.host, 5555, adbKey(), 2_000, 4_000).use { adb -> FireKeys { adb.shell(it).allOutput }.asleep() } }.getOrDefault(false))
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
        state.value.tvs.forEach(::check)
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
        if (state.value.on[stored.key] != true) state.value.tvs.firstOrNull { it.key == stored.key }?.let(::check)
    }

    // --- Speicher ---

    @Synchronized
    private fun save() {
        val now = state.value
        val list = JSONArray(now.tvs.map { JSONObject().put("n", it.name).put("k", it.kind.name).put("a", it.address).put("s", it.screenId).put("t", it.type).put("i", it.id).put("l", it.alias) })
        prefs.edit().putString("tvs", list.toString()).putString("standard", JSONArray(now.standard.toList()).toString()).putString("hidden", JSONArray(now.hidden.toList()).toString())
            .apply { if (now.selected.isNotEmpty()) putString("selected", JSONArray(now.selected.map { it.key }).toString()) }.apply()
    }

    /** Das zuletzt gewählte Gerät; bleibt gemerkt, auch wenn gerade nichts gewählt ist. */
    private fun remembered(tvs: List<Tv>) = keys("selected").mapNotNull { key -> tvs.firstOrNull { it.key == key } }
    private fun keys(name: String) = JSONArray(prefs.getString(name, "[]")).let { list -> (0 until list.length()).map(list::getString) }

    private fun load(): RemoteUi = runCatching {
        val list = JSONArray(prefs.getString("tvs", "[]"))
        val tvs = (0 until list.length()).map { list.getJSONObject(it) }
            .map { Tv(it.getString("n"), Tv.Kind.valueOf(it.getString("k")), it.getString("a"), it.getString("s"), it.optString("t", "Smart-TV"), it.optString("i"), it.optString("l")) }
            .filterNot { DialFinder.isConsole(it.type) } // bis 0.3.47 gespeichert
        val queue = JSONArray(prefs.getString("queue", "[]"))
        RemoteUi(
            tvs, remembered(tvs),
            standard = keys(if (prefs.contains("standard")) "standard" else "selected").toSet(), // bis 0.3.48 gab es nur die Auswahl
            hidden = keys("hidden").toSet(),
            queue = (0 until queue.length()).map { Video(queue.getString(it)) }, skipSponsors = prefs.getBoolean("sponsors", true),
            last = prefs.getString("last", null)?.let { Video(it, prefs.getFloat("lastAt", 0f).toDouble()) },
        ).withoutDoubles()
    }.getOrDefault(RemoteUi())

    @Synchronized
    private fun deviceId(): String = prefs.getString("device", null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString("device", it).apply() }

    private companion object { const val AWAY = 15 * 60_000L }
}
