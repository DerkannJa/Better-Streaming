package betterstreaming.app

import android.os.SystemClock
import android.util.Log
import betterstreaming.core.*
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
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
    /** Öffnet YouTube dort per ADB, gleich mit dem Video. Null, wenn das Gerät kein Fire TV ist. */
    private val openByAdb: (Tv, String?, Boolean) -> TvApps.YouTube?,
    /** Spielt dort per ADB weiter oder hält an. True: ist schon so, false: geschickt, null: geht nicht. Darf blockieren. */
    private val setByAdb: (Tv, Boolean) -> Boolean?,
    /** Springt oder wechselt das Video per ADB; false, wenn das dort nicht geht. Fragt erst direkt vor dem Schicken, ob es noch darf. */
    private val moveByAdb: (Tv, Move, () -> Boolean) -> Boolean,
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
    /** Wie oft hintereinander die offene TV-App einen direkt geschickten Link überhört hat. */
    @Volatile private var ignored = 0

    /** Was zuletzt getippt wurde. Bis der Fernseher folgt, zeigt die App das und nicht seinen alten Stand. */
    private class Wish(val play: Boolean) { fun met(s: PlayerState.Status) = s == PlayerState.Status.AD || if (play) s == PlayerState.Status.PLAYING || s == PlayerState.Status.BUFFERING else s == PlayerState.Status.PAUSED }
    @Volatile private var wish: Wish? = null

    private fun wanted(play: Boolean) = if (play) PlayerState.Status.PLAYING else PlayerState.Status.PAUSED

    /** Zeigt schon, was gerade auf anderem Weg geschickt wurde. */
    fun expect(play: Boolean) = change { if (it.player.videoId == null) it else it.copy(player = it.player.copy(status = wanted(play), position = it.positionNow()), positionAt = SystemClock.elapsedRealtime()) }

    /**
     * Weiter oder Pause. Die Anzeige wechselt sofort. Geschickt wird am Fire TV direkt, sonst und falls das hängt über YouTube,
     * und noch einmal, bis es stimmt: Nach längerer Pause muss die TV-App erst aufwachen und überhört den ersten Befehl.
     */
    fun setPlaying(play: Boolean, done: (Exception?) -> Unit) {
        if (closed) return done(IllegalStateException("${tv.title} ist abgewählt"))
        val mine = Wish(play)
        wish = mine
        change { it.copy(player = it.player.copy(status = wanted(play), position = it.positionNow()), positionAt = SystemClock.elapsedRealtime()) }
        // Eigener Thread: In der Warteschlange kann noch ein Videostart stehen.
        thread(isDaemon = true, name = "tv-wiedergabe") {
            var problem: Exception? = null
            fun over() = wish !== mine || closed
            for (round in 0 until 6) {
                if (over()) return@thread done(null)
                val direct = FutureTask { if (over()) null else setByAdb(tv, play) }.also { thread(isDaemon = true, block = it::run) }
                val answer = runCatching { direct.get(700, TimeUnit.MILLISECONDS) }.getOrNull()
                if (answer == true) {
                    done(null)
                    // Was YouTube meldet, kommt später; bis dahin gilt weiter der Tipp.
                    repeat(60) { if (over()) return@thread; Thread.sleep(100) }
                    if (wish === mine) wish = null
                    return@thread
                }
                if (answer == null || round > 0) problem = try { if (!client.connected) prepare(); if (over()) return@thread done(null); if (play) client.resume() else client.pause(); null } catch (e: Exception) { Log.w(TAG, "Wiedergabe auf ${tv.title}", e); e }
                repeat(if (answer == false) 6 else 15) { if (over()) return@thread done(null); Thread.sleep(100) }
            }
            if (over()) return@thread done(null)
            wish = null
            change { it.copy(player = it.player.copy(status = reported.status), positionAt = SystemClock.elapsedRealtime()) }
            done(problem ?: IllegalStateException("${tv.title} reagiert nicht"))
        }
    }

    private fun show(news: PlayerState) {
        val asked = wish
        if (asked != null && asked.met(news.status)) wish = null
        change { old ->
            val p = if (asked == null || asked.met(news.status) || news.videoId != old.player.videoId) news else news.copy(status = wanted(asked.play))
            // Lautstärke, Tempo und Untertitel kommen ohne neue Stelle; die alte läuft dann weiter.
            val same = reported.copy(volume = news.volume, speed = news.speed, subtitles = news.subtitles) == news
            reported = news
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

    fun play(link: YouTubeLink, mode: PlayMode, done: (Exception?) -> Unit) {
        // Der Start wartet nicht in der Schlange hinter Abfragen bei YouTube, die gerade noch laufen.
        val start = if (closed || tv.kind != Tv.Kind.DIAL || mode != PlayMode.NOW && link.videoId != null) null
            else FutureTask { openByAdb(tv, link.videoId, ignored < 2) }.also { thread(isDaemon = true, name = "tv-start", block = it::run) }
        run(done) { play(link, mode, start) }
    }

    private fun play(link: YouTubeLink, mode: PlayMode, start: FutureTask<TvApps.YouTube?>?) {
        val video = link.videoId
        if (mode != PlayMode.NOW && video != null) {
            prepare()
            if (mode == PlayMode.NEXT) client.playNext(video) else client.enqueue(video)
            return
        }
        client.requireAccount()
        var trouble: Exception? = null
        val shown = try { start?.get() } catch (e: ExecutionException) { Log.w(TAG, "YouTube per ADB auf ${tv.title}", e); trouble = e.cause as? Exception ?: e; null }
        if (shown == TvApps.YouTube.OPENED) return opened(link)
        if (shown == TvApps.YouTube.SENT && video != null) {
            if (!client.connected) prepare()
            if (shows(video, 4)) { ignored = 0; if (link.startSeconds > 0) seekTo(link.startSeconds.toDouble()) {}; return }
            // Nimmt die offene TV-App den Link nicht an, geht es ab dem dritten Mal gleich über YouTube.
            ignored++
            return client.play(link)
        }
        // YouTube ist schon vorn und verbunden: gleich los. Nur wenn nichts ankommt, wird neu verbunden.
        if (shown == TvApps.YouTube.ALREADY && client.connected && video != null) {
            if (runCatching { client.play(link) }.isSuccess && shows(video)) return
            client.close()
        }
        prepare()
        client.play(link)
        // Ohne ADB weiß niemand, ob YouTube zu sehen ist. Kommt das Video nicht an, zählt der Grund.
        if (trouble != null && video != null && !shows(video)) error("${tv.title}: ${trouble.message ?: trouble.javaClass.simpleName}")
    }

    /** YouTube wurde gerade per ADB geöffnet und spielt schon; jetzt fehlt nur noch die Verbindung zum Steuern. */
    private fun opened(link: YouTubeLink) {
        client.close() // hängt noch an der alten, schlafenden App
        val device = DialFinder.Device(tv.name, tv.address)
        var id: String? = null
        for (round in 1..20) {
            Thread.sleep(if (round == 1) 2_500L else 1_000L)
            id = runCatching { runningScreen(device) }.getOrNull()
            if (id != null) break
        }
        if (id == null) error(if (link.videoId != null) "Das Video öffnet auf ${tv.title}, lässt sich von hier aber noch nicht steuern. $CODE_HINT" else "YouTube ist auf ${tv.title} offen, lässt sich aber nicht koppeln. $CODE_HINT")
        client.use(Screen(id, tv.name))
        client.connect()
        // Läuft es schon, würde ein zweiter Befehl es nur von vorn beginnen. Beim Kaltstart meldet es sich spät.
        val video = link.videoId
        if (video == null || !shows(video, 15)) client.play(link)
        else if (link.startSeconds > 0) client.seekTo(link.startSeconds.toDouble())
    }

    private fun shows(video: String, seconds: Int = 8): Boolean {
        repeat(seconds * 5) { if (client.state.videoId == video) return true; Thread.sleep(200) }
        return false
    }

    fun control(done: (Exception?) -> Unit, action: LoungeClient.() -> Unit) = run(done) {
        if (!client.connected) prepare()
        client.action()
    }

    fun seekTo(seconds: Double, done: (Exception?) -> Unit) {
        change { it.copy(player = it.player.copy(position = seconds), positionAt = SystemClock.elapsedRealtime()) }
        move(Move.To(seconds), done) { seekTo(seconds) }
    }
    fun next(done: (Exception?) -> Unit) = move(Move.Next, done) { next() }
    fun previous(done: (Exception?) -> Unit) = move(Move.Previous, done) { previous() }

    /** Erst direkt am Fire TV, sonst über YouTube. Genau einer der beiden Wege schickt, sonst übersprünge „Weiter“ zwei Videos. */
    private fun move(how: Move, done: (Exception?) -> Unit, action: LoungeClient.() -> Unit) {
        if (closed || tv.kind != Tv.Kind.DIAL) return control(done, action)
        thread(isDaemon = true, name = "tv-sprung") {
            val taken = AtomicBoolean()
            val direct = FutureTask { moveByAdb(tv, how) { taken.compareAndSet(false, true) } }.also { thread(isDaemon = true, block = it::run) }
            val sent = try { direct.get(700, TimeUnit.MILLISECONDS) } catch (e: Exception) {
                // Hängt die Leitung, darf ab hier nur noch der andere Weg. Hat sie schon geschickt, zählt ihre Antwort.
                if (e is TimeoutException && !taken.compareAndSet(false, true)) runCatching { direct.get(3, TimeUnit.SECONDS) }.getOrDefault(true) else false
            }
            if (sent) done(null) else control(done, action)
        }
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

    private fun prepare() {
        client.requireAccount()
        val id = when (tv.kind) {
            Tv.Kind.CODE -> tv.screenId.also { if (!client.isOnline(it)) error("${tv.title} ist nur per TV-Code gekoppelt, darüber lässt sich YouTube nicht öffnen. Bitte über das Cast-Symbol den Fire TV selbst wählen oder YouTube dort öffnen.") }
            Tv.Kind.CAST -> castScreen(launch = true) ?: error("YouTube startet auf ${tv.title} nicht")
            Tv.Kind.DIAL -> runningScreen(DialFinder.Device(tv.name, tv.address)) ?: dialScreen()
        }
        client.use(Screen(id, tv.name))
        if (!client.connected || client.accountChanged()) client.connect()
    }

    private fun castScreen(launch: Boolean) =
        CastLauncher.screenId(tv.address.substringBeforeLast(':'), tv.address.substringAfterLast(':').toInt(), launch)

    /** YouTube läuft noch nicht: per DIAL starten, sonst per ADB. */
    private fun dialScreen(): String {
        val device = DialFinder.Device(tv.name, tv.address)
        val code = UUID.randomUUID().toString()
        val status = runCatching { DialFinder.launch(device, code) }.onFailure { Log.i(TAG, "DIAL: $it") }.getOrDefault(0)
        if (status in 200..201) {
            client.close()
            repeat(20) {
                Thread.sleep(1_000)
                val id = runCatching { DialFinder.screenId(device) }.getOrNull() ?: try { client.pairWith(code).id } catch (e: LoungeException) { null }
                if (id != null) {
                    Thread.sleep(1_500) // Die TV-App nimmt Befehle erst kurz nach der Anmeldung an.
                    return id.also(onScreen)
                }
            }
            error("YouTube läuft auf ${tv.title}, lässt sich aber nicht koppeln. $CODE_HINT")
        }

        Log.w(TAG, "${tv.title} lehnt den Start per DIAL ab: $status")
        val started = runCatching { openByAdb(tv, null, false) }.onFailure { Log.i(TAG, "Start per ADB: $it") }.getOrNull().let { it == TvApps.YouTube.OPENED || it == TvApps.YouTube.ALREADY }
        if (tv.screenId.isEmpty()) error("${tv.title} lehnt den Start von YouTube ab (Code $status). $CODE_HINT")
        repeat(if (started) 15 else 1) {
            if (client.isOnline(tv.screenId)) return tv.screenId
            Thread.sleep(1_000)
        }
        error("Bitte YouTube auf ${tv.title} öffnen. Automatisch starten geht dort nur mit eingeschaltetem ADB-Debugging (Code $status).")
    }

    private fun runningScreen(device: DialFinder.Device): String? =
        runCatching { DialFinder.screenId(device) }.getOrNull() ?: tv.screenId.takeIf { it.isNotEmpty() && client.isOnline(it) }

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
