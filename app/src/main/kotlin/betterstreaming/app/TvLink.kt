package betterstreaming.app

import android.os.SystemClock
import android.util.Log
import betterstreaming.core.*
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** [positionAt]: Zeitpunkt, zu dem die Position galt; der Fernseher meldet sie nur bei Änderungen. */
data class LinkState(val player: PlayerState = PlayerState(), val positionAt: Long = 0, val busy: Boolean = false) {
    fun positionNow(): Double {
        val passed = if (player.status == PlayerState.Status.PLAYING) (SystemClock.elapsedRealtime() - positionAt) / 1000.0 else 0.0
        return (player.position + passed).coerceIn(0.0, maxOf(player.duration, player.position))
    }
}

/** Verbindung zu genau einem Fernseher, mit eigener Warteschleife: Ein langsames Gerät bremst die anderen nicht. */
class TvLink(@Volatile var tv: Tv, deviceId: String, private val onChange: (LinkState) -> Unit) {
    private val work = Executors.newSingleThreadExecutor()
    @Volatile private var closed = false
    @Volatile var state = LinkState()
        private set

    private val client = LoungeClient("Better Streaming", deviceId, onState = { p ->
        change { old ->
            val same = old.player.copy(volume = p.volume) == p
            old.copy(player = p, positionAt = if (same) old.positionAt else SystemClock.elapsedRealtime())
        }
    })

    init {
        thread(isDaemon = true, name = "tv-meldungen") {
            while (!closed) {
                val pause = try {
                    if (client.connected && client.listen()) 0L else 500L
                } catch (e: Exception) {
                    Log.i(TAG, "Meldungen von ${tv.name} unterbrochen: $e")
                    2_000L
                }
                if (!client.connected) change { it.copy(player = PlayerState()) }
                if (pause > 0) Thread.sleep(pause)
            }
        }
    }

    @Synchronized
    private fun change(edit: (LinkState) -> LinkState) {
        val next = edit(state)
        if (closed || next == state) return
        state = next
        onChange(next)
    }

    fun play(link: YouTubeLink, mode: PlayMode, done: (Exception?) -> Unit) = run(done) {
        prepare()
        val video = link.videoId
        when {
            mode == PlayMode.NOW || video == null -> client.play(link)
            mode == PlayMode.NEXT -> client.playNext(video)
            else -> client.enqueue(video)
        }
    }

    fun control(done: (Exception?) -> Unit, action: LoungeClient.() -> Unit) = run(done) {
        if (!client.connected) prepare()
        client.action()
    }

    fun showVolume(percent: Int) = change { it.copy(player = it.player.copy(volume = percent)) }

    /** Verbindet nur, falls am Fernseher schon YouTube läuft. Startet dort nichts. */
    fun resumeQuietly(done: () -> Unit) = run({ e -> e?.let { Log.i(TAG, "Kein stiller Verbindungsaufbau: $it") }; done() }) {
        val id = when (tv.kind) {
            Tv.Kind.DIAL -> DialFinder.screenId(DialFinder.Device(tv.name, tv.address))
            Tv.Kind.CODE -> tv.screenId
            Tv.Kind.CAST -> castScreen(launch = false)
        } ?: return@run
        client.use(Screen(id, tv.name))
        if (!client.connected) client.connect()
        // Der Fernseher meldet kurz nach dem Verbinden, was gerade läuft.
        repeat(15) { if (client.state.videoId == null) Thread.sleep(100) }
    }

    /** Beendet nur die Fernsteuerung, das Video am Fernseher läuft weiter. */
    fun close() {
        closed = true
        work.execute { client.close() }
        work.shutdown()
    }

    private fun prepare() {
        val id = when (tv.kind) {
            Tv.Kind.CODE -> tv.screenId
            Tv.Kind.CAST -> castScreen(launch = true) ?: error("YouTube startet auf ${tv.name} nicht")
            Tv.Kind.DIAL -> dialScreen()
        }
        client.use(Screen(id, tv.name))
        if (!client.connected) client.connect()
    }

    private fun castScreen(launch: Boolean) =
        CastLauncher.screenId(tv.address.substringBeforeLast(':'), tv.address.substringAfterLast(':').toInt(), launch)

    private fun dialScreen(): String {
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

    private fun run(done: (Exception?) -> Unit, block: () -> Unit) {
        if (closed) return done(IllegalStateException("${tv.name} ist abgewählt"))
        work.execute {
            change { it.copy(busy = true) }
            val problem = try { block(); null } catch (e: Exception) { Log.w(TAG, "Befehl an ${tv.name}", e); e }
            change { it.copy(busy = false) }
            done(problem)
        }
    }

    private companion object { const val TAG = "BetterStreaming" }
}
