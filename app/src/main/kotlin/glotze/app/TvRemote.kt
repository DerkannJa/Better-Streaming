package glotze.app

import android.app.Application
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.SystemClock
import android.util.Log
import glotze.core.CastLauncher
import glotze.core.DialFinder
import glotze.core.LoungeClient
import glotze.core.PlayerState
import glotze.core.Screen
import glotze.core.YouTubeLink
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

class GlotzeApp : Application() {
    lateinit var remote: TvRemote
        private set

    override fun onCreate() {
        super.onCreate()
        remote = TvRemote(this)
    }
}

/** [address]: DIAL-Adresse der YouTube-App (Fire TV) bzw. host:port (Chromecast). */
data class Tv(val name: String, val kind: Kind, val address: String = "", val screenId: String = "") {
    enum class Kind(val label: String) { DIAL("Fire TV / Smart-TV"), CAST("Chromecast"), CODE("Per TV-Code") }
    val key get() = "$kind:$name"
}

enum class PlayMode { NOW, NEXT, LAST }

data class RemoteUi(
    val tvs: List<Tv> = emptyList(),
    val selected: Tv? = null,
    val searching: Boolean = false,
    val busy: Boolean = false,
    val player: PlayerState = PlayerState(),
    val message: String? = null,
    /** Zeitpunkt, zu dem [PlayerState.position] galt; der Fernseher meldet sie nur bei Änderungen. */
    val positionAt: Long = 0,
) {
    fun positionNow(): Double {
        val passed = if (player.status == PlayerState.Status.PLAYING) (SystemClock.elapsedRealtime() - positionAt) / 1000.0 else 0.0
        return (player.position + passed).coerceIn(0.0, maxOf(player.duration, player.position))
    }
}

/** Eine Fernsteuerung für die ganze App. Der gewählte Fernseher bleibt gewählt, bis du ihn wechselst. */
class TvRemote(private val app: Context) {
    private val prefs = app.getSharedPreferences("glotze", Context.MODE_PRIVATE)
    private val work = Executors.newSingleThreadScheduledExecutor()
    private val state = MutableStateFlow(load())
    val ui: StateFlow<RemoteUi> = state.asStateFlow()

    private val client = LoungeClient("Glotze", deviceId(), onState = ::onPlayer)

    init {
        thread(isDaemon = true, name = "tv-meldungen") {
            while (true) {
                val pause = try {
                    if (client.connected && client.listen()) 0L else 500L
                } catch (e: Exception) {
                    Log.i("Glotze", "Meldungen unterbrochen: $e")
                    2_000L
                }
                if (!client.connected) state.update { it.copy(player = PlayerState()) }
                if (pause > 0) Thread.sleep(pause)
            }
        }
    }

    private fun onPlayer(p: PlayerState) = state.update { old ->
        val same = old.player.copy(volume = p.volume) == p
        old.copy(player = p, positionAt = if (same) old.positionAt else SystemClock.elapsedRealtime())
    }

    fun select(tv: Tv) {
        state.update { it.copy(selected = tv, player = PlayerState()) }
        save()
        run { client.close() }
    }

    fun messageShown() = state.update { it.copy(message = null) }

    fun play(link: YouTubeLink, mode: PlayMode = PlayMode.NOW, done: (Boolean) -> Unit = {}) = run(done) {
        prepare()
        val video = link.videoId
        when {
            mode == PlayMode.NOW || video == null -> client.play(link)
            mode == PlayMode.NEXT -> client.playNext(video)
            else -> client.enqueue(video)
        }
        val name = state.value.selected?.name
        state.update { it.copy(message = if (mode == PlayMode.NOW) "Spielt auf $name" else "In der Warteschlange auf $name") }
    }

    fun toggle() = control { if (state.value.player.status == PlayerState.Status.PAUSED) client.resume() else client.pause() }
    fun next() = control { client.next() }
    fun previous() = control { client.previous() }
    fun skipAd() = control { client.skipAd() }
    fun seekTo(seconds: Double) = control { client.seekTo(seconds) }
    fun jump(by: Double) = seekTo(state.value.positionNow() + by)
    fun changeVolume(by: Int) {
        val now = state.value.player.volume ?: return
        val target = (now + by).coerceIn(0, 100)
        state.update { it.copy(player = it.player.copy(volume = target)) }
        control { client.setVolume(target) }
    }

    /** Verbindet still im Hintergrund, falls am Fernseher schon YouTube läuft. Startet dort nichts. */
    fun resumeQuietly(done: () -> Unit = {}) = work.execute {
        runCatching {
            val tv = state.value.selected
            val id = when (tv?.kind) {
                null -> null
                Tv.Kind.DIAL -> DialFinder.screenId(DialFinder.Device(tv.name, tv.address))
                Tv.Kind.CODE -> tv.screenId
                Tv.Kind.CAST -> castScreen(tv, launch = false)
            }
            if (tv != null && id != null) {
                client.use(Screen(id, tv.name))
                if (!client.connected) client.connect()
                // Der Fernseher meldet kurz nach dem Verbinden, was gerade läuft.
                repeat(15) { if (client.state.videoId == null) Thread.sleep(100) }
            }
        }.onFailure { Log.i("Glotze", "Kein stiller Verbindungsaufbau: $it") }
        done()
    }

    private fun castScreen(tv: Tv, launch: Boolean) =
        CastLauncher.screenId(tv.address.substringBeforeLast(':'), tv.address.substringAfterLast(':').toInt(), launch)

    fun pair(code: String) = run {
        val screen = client.pair(code)
        val tv = Tv(screen.name, Tv.Kind.CODE, screenId = screen.id)
        remember(tv)
        state.update { it.copy(selected = tv, player = PlayerState(), message = "${tv.name} gekoppelt") }
        save()
        client.use(screen)
        client.connect()
    }

    private fun control(action: () -> Unit) = run {
        if (!client.connected) prepare()
        action()
    }

    private fun prepare() {
        val tv = state.value.selected ?: error("Kein Fernseher ausgewählt")
        val id = when (tv.kind) {
            Tv.Kind.CODE -> tv.screenId
            Tv.Kind.CAST -> castScreen(tv, launch = true) ?: error("YouTube startet auf ${tv.name} nicht")
            Tv.Kind.DIAL -> dialScreen(tv)
        }
        client.use(Screen(id, tv.name))
        if (!client.connected) client.connect()
    }

    private fun dialScreen(tv: Tv): String {
        val device = DialFinder.Device(tv.name, tv.address)
        DialFinder.screenId(device)?.let { return it }
        check(DialFinder.launch(device)) { "YouTube startet auf ${tv.name} nicht" }
        repeat(20) {
            Thread.sleep(1_000)
            DialFinder.screenId(device)?.let { id ->
                client.close()
                Thread.sleep(2_000) // Die TV-App meldet sich kurz nach dem Start erst bei YouTube an.
                return id
            }
        }
        error("${tv.name} nennt keine Kennung. Bitte einmal per TV-Code koppeln.")
    }

    private fun run(done: (Boolean) -> Unit = {}, block: () -> Unit) {
        work.execute {
            state.update { it.copy(busy = true) }
            val ok = try {
                block()
                true
            } catch (e: Exception) {
                Log.w("Glotze", "Befehl fehlgeschlagen", e)
                val tv = state.value.selected?.name ?: "Fernseher"
                state.update { it.copy(message = if (e is IllegalStateException) e.message else "$tv nicht erreichbar (${e.message ?: e.javaClass.simpleName})") }
                false
            }
            state.update { it.copy(busy = false) }
            done(ok)
        }
    }

    // --- Gerätesuche ---

    fun search() {
        if (state.value.searching) return
        state.update { it.copy(searching = true) }
        thread(isDaemon = true) {
            runCatching {
                DialFinder.locations().forEach { url ->
                    runCatching { DialFinder.describe(url) }.getOrNull()?.let { remember(Tv(it.name, Tv.Kind.DIAL, it.youtubeUrl)) }
                }
            }.onFailure { Log.i("Glotze", "DIAL-Suche: $it") }
        }
        val nsd = app.getSystemService(NsdManager::class.java)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) = resolve(nsd, info)
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) { Log.i("Glotze", "Cast-Suche: $code") }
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
                remember(Tv(name, Tv.Kind.CAST, "$host:${found.port}"))
            }
            override fun onResolveFailed(failed: NsdServiceInfo, code: Int) {
                // Ältere Android-Versionen lösen nur ein Gerät gleichzeitig auf.
                if (code == NsdManager.FAILURE_ALREADY_ACTIVE && attempt < 8) {
                    runCatching { work.schedule({ resolve(nsd, info, attempt + 1) }, 500, TimeUnit.MILLISECONDS) }
                }
            }
        })
    }

    private fun remember(tv: Tv) {
        state.update { old ->
            old.copy(
                tvs = (old.tvs.filter { it.key != tv.key } + tv).sortedBy { it.name.lowercase() },
                selected = if (old.selected?.key == tv.key) tv else old.selected, // neue IP übernehmen
            )
        }
        save()
    }

    // --- Speicher ---

    @Synchronized
    private fun save() {
        val now = state.value
        val list = JSONArray(now.tvs.map { JSONObject().put("n", it.name).put("k", it.kind.name).put("a", it.address).put("s", it.screenId) })
        prefs.edit().putString("tvs", list.toString()).putString("selected", now.selected?.key).apply()
    }

    private fun load(): RemoteUi {
        val tvs = runCatching {
            val list = JSONArray(prefs.getString("tvs", "[]"))
            (0 until list.length()).map { list.getJSONObject(it) }
                .map { Tv(it.getString("n"), Tv.Kind.valueOf(it.getString("k")), it.getString("a"), it.getString("s")) }
        }.getOrDefault(emptyList())
        return RemoteUi(tvs, tvs.firstOrNull { it.key == prefs.getString("selected", null) })
    }

    private fun deviceId(): String = prefs.getString("device", null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString("device", it).apply() }
}
