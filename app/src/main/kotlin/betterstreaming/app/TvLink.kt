package betterstreaming.app

import android.os.SystemClock
import android.util.Log
import betterstreaming.core.*
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** [positionAt]: Zeitpunkt, zu dem die Position galt; der Fernseher meldet sie nur bei Änderungen. */
data class LinkState(val player: PlayerState = PlayerState(), val positionAt: Long = 0, val busy: Boolean = false, val signedIn: Boolean = false) {
    fun positionNow(): Double {
        val passed = if (player.status == PlayerState.Status.PLAYING) (SystemClock.elapsedRealtime() - positionAt) / 1000.0 * player.speed else 0.0
        return (player.position + passed).coerceIn(0.0, maxOf(player.duration, player.position))
    }
}

/** Verbindung zu genau einem Fernseher, mit eigener Warteschleife: Ein langsames Gerät bremst die anderen nicht. */
class TvLink(
    @Volatile var tv: Tv,
    deviceId: String,
    private val startByAdb: (Tv) -> Boolean,
    /** Holt eine unsichtbar laufende YouTube-App nach vorn; true, wenn das nötig war. */
    private val toFront: (Tv) -> Boolean,
    private val account: () -> Account?,
    private val onScreen: (String) -> Unit,
    private val onChange: (LinkState) -> Unit,
) {
    private val work = Executors.newSingleThreadExecutor()
    @Volatile private var closed = false
    @Volatile var state = LinkState()
        private set

    // Fire TV und Smart-TVs spielen mit ihrem eigenen Konto. Nur ein Chromecast hat keins und braucht deins.
    private val client: LoungeClient = LoungeClient("Better Streaming", deviceId, account = account.takeIf { tv.kind == Tv.Kind.CAST }, onState = { p -> show(p) })

    private var reported = PlayerState()

    private fun show(p: PlayerState) {
        change { old ->
            // Lautstärke, Tempo und Untertitel kommen ohne neue Stelle; die alte läuft dann weiter.
            val same = reported.copy(volume = p.volume, speed = p.speed, subtitles = p.subtitles) == p
            reported = p
            when {
                !same -> LinkState(p, SystemClock.elapsedRealtime(), old.busy, client.signedIn)
                old.player.speed != p.speed -> LinkState(p.copy(position = old.positionNow()), SystemClock.elapsedRealtime(), old.busy, client.signedIn)
                else -> old.copy(player = old.player.copy(volume = p.volume, subtitles = p.subtitles), signedIn = client.signedIn)
            }
        }
    }

    init {
        thread(isDaemon = true, name = "tv-meldungen") {
            while (!closed) {
                val pause = try {
                    if (client.connected && client.listen()) 0L else 500L
                } catch (e: Exception) {
                    Log.i(TAG, "Meldungen von ${tv.title} unterbrochen: $e")
                    2_000L
                }
                if (!client.connected) change { reported = PlayerState(); it.copy(player = PlayerState(), signedIn = false) }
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
        val video = link.videoId
        val now = mode == PlayMode.NOW || video == null
        val moved = prepare(show = now)
        when {
            now -> {
                client.play(link)
                // Frisch nach vorn geholt, überhört die TV-App den ersten Befehl manchmal.
                if (moved && video != null && !shows(video)) client.play(link)
            }
            mode == PlayMode.NEXT -> client.playNext(video!!)
            else -> client.enqueue(video!!)
        }
    }

    private fun shows(video: String): Boolean {
        repeat(40) { if (client.state.videoId == video) return true; Thread.sleep(200) }
        return false
    }

    fun control(done: (Exception?) -> Unit, action: LoungeClient.() -> Unit) = run(done) {
        if (!client.connected) prepare()
        client.action()
    }

    fun showVolume(percent: Int) = change { it.copy(player = it.player.copy(volume = percent)) }

    /** Verbindet nur, falls am Fernseher schon YouTube läuft. Startet dort nichts. */
    fun resumeQuietly(done: () -> Unit) = run({ e -> e?.let { Log.i(TAG, "Kein stiller Verbindungsaufbau: $it") }; done() }) {
        val id = when (tv.kind) {
            Tv.Kind.DIAL -> runningScreen(DialFinder.Device(tv.name, tv.address))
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

    /** [show]: YouTube soll danach auch zu sehen sein. True, wenn es dafür erst nach vorn geholt wurde. */
    private fun prepare(show: Boolean = false): Boolean {
        client.requireAccount()
        var moved = false
        val id = when (tv.kind) {
            Tv.Kind.CODE -> tv.screenId
            Tv.Kind.CAST -> castScreen(launch = true) ?: error("YouTube startet auf ${tv.title} nicht")
            Tv.Kind.DIAL -> {
                val running = runningScreen(DialFinder.Device(tv.name, tv.address))
                moved = running != null && show && runCatching { toFront(tv) }.onFailure { Log.i(TAG, "Nach vorn holen: $it") }.getOrDefault(false)
                if (moved) awaken(running!!) else running ?: dialScreen()
            }
        }
        client.use(Screen(id, tv.name))
        if (!client.connected || client.accountChanged()) client.connect()
        return moved
    }

    /** Die alte Verbindung hängt noch an der schlafenden App; danach neu verbinden. */
    private fun awaken(old: String): String {
        client.close()
        Thread.sleep(2_500)
        repeat(12) {
            val id = runCatching { runningScreen(DialFinder.Device(tv.name, tv.address)) ?: old.takeIf(client::isOnline) }.getOrNull()
            if (id != null) return id
            Thread.sleep(1_000)
        }
        return old
    }

    private fun castScreen(launch: Boolean) =
        CastLauncher.screenId(tv.address.substringBeforeLast(':'), tv.address.substringAfterLast(':').toInt(), launch)

    /** YouTube läuft noch nicht: per DIAL starten, sonst per ADB. */
    private fun dialScreen(): String {
        val device = DialFinder.Device(tv.name, tv.address)
        val code = UUID.randomUUID().toString()
        val status = DialFinder.launch(device, code)
        if (status in 200..201) {
            client.close()
            repeat(20) {
                Thread.sleep(1_000)
                val id = DialFinder.screenId(device) ?: try { client.pairWith(code).id } catch (e: LoungeException) { null }
                if (id != null) {
                    Thread.sleep(1_500) // Die TV-App nimmt Befehle erst kurz nach der Anmeldung an.
                    return id.also(onScreen)
                }
            }
            error("YouTube läuft auf ${tv.title}, lässt sich aber nicht koppeln. $CODE_HINT")
        }

        Log.w(TAG, "${tv.title} lehnt den Start per DIAL ab: $status")
        val started = runCatching { startByAdb(tv) }.onFailure { Log.i(TAG, "Start per ADB: $it") }.getOrDefault(false)
        if (tv.screenId.isEmpty()) error("${tv.title} lehnt den Start von YouTube ab (Code $status). $CODE_HINT")
        repeat(if (started) 15 else 1) {
            if (client.isOnline(tv.screenId)) return tv.screenId
            Thread.sleep(1_000)
        }
        error("Bitte YouTube auf ${tv.title} öffnen. Automatisch starten geht dort nur mit eingeschaltetem ADB-Debugging (Code $status).")
    }

    private fun runningScreen(device: DialFinder.Device): String? =
        DialFinder.screenId(device) ?: tv.screenId.takeIf { it.isNotEmpty() && client.isOnline(it) }

    private fun run(done: (Exception?) -> Unit, block: () -> Unit) {
        if (closed) return done(IllegalStateException("${tv.title} ist abgewählt"))
        work.execute {
            change { it.copy(busy = true) }
            val problem = try { block(); null } catch (e: Exception) { Log.w(TAG, "Befehl an ${tv.title}", e); e }
            change { it.copy(busy = false) }
            done(problem)
        }
    }

    private companion object {
        const val TAG = "BetterStreaming"
        const val CODE_HINT = "Bitte einmal über das Cast-Symbol oben rechts den TV-Code für dieses Gerät eingeben."
    }
}
