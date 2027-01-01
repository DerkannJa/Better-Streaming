package betterstreaming.core

import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.test.*

class CoreTest {
    /** Nachgebauter YouTube-Server: zählt Sitzungen und kann Befehle ablehnen. */
    private class FakeLounge : AutoCloseable {
        val commands = mutableListOf<Map<String, String>>()
        val queries = mutableListOf<Map<String, String>>()
        var binds = 0
        val rejectWith = ArrayDeque<Int>()
        val rejectBindWith = ArrayDeque<Int>()
        val cookies = mutableListOf<Pair<String, String?>>()
        var greeting = ""
        var events = ""
        private val pool = Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = pool
            createContext("/") { x ->
                val query = fields(x.requestURI.rawQuery.orEmpty())
                val body = fields(x.requestBody.reader().readText())
                var status = 200
                cookies += x.requestURI.path.substringAfterLast('/') to x.requestHeaders.getFirst("Cookie")
                val answer = when {
                    x.requestURI.path.endsWith("get_screen") -> """{"screen":{"screenId":"S1","name":"Wohnzimmer","loungeToken":"T"}}"""
                    x.requestURI.path.endsWith("token_batch") -> """{"screens":[{"screenId":"S1","loungeToken":"T"}]}"""
                    x.requestMethod == "GET" -> events
                    "req0__sc" in body -> {
                        val code = rejectWith.removeFirstOrNull()
                        if (code != null) { status = code; "Unknown SID" } else { commands += body; queries += query; "OK" }
                    }
                    else -> {
                        binds++; queries += query
                        val code = rejectBindWith.removeFirstOrNull()
                        if (code != null) { status = code; "{}" } else chunk("""[[0,["c","sid$binds","",8]],[1,["S","g$binds"]]$greeting]""" + "\n")
                    }
                }.toByteArray()
                x.sendResponseHeaders(status, answer.size.toLong())
                x.responseBody.use { it.write(answer) }
            }
            start()
        }
        val url get() = "http://127.0.0.1:${server.address.port}"
        override fun close() { server.stop(0); pool.shutdownNow() }
        private fun fields(s: String) = s.split('&').filter { '=' in it }
            .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        companion object { fun chunk(json: String) = "${json.length}\n$json" }
    }

    private fun client(server: FakeLounge) = LoungeClient("Test", "id", server.url).also { it.use(it.pair("123 456-789")) }
    private fun video(id: String) = YouTubeLink(id, null, 0)

    @Test fun `zweites Video bleibt in derselben Sitzung`() = FakeLounge().use { tv ->
        val c = client(tv)
        c.play(video("aaaaaaaaaaa")); c.play(video("bbbbbbbbbbb")); c.enqueue("ccccccccccc")
        assertEquals(1, tv.binds)
        assertEquals(listOf("setPlaylist", "setPlaylist", "addVideo"), tv.commands.map { it["req0__sc"] })
        assertEquals(listOf("0", "1", "2"), tv.commands.map { it["ofs"] })
        assertEquals("sid1", tv.queries.last()["SID"])
    }

    @Test fun `abgelaufene Sitzung wird unbemerkt erneuert`() {
        for (code in listOf(400, 401, 404, 410)) FakeLounge().use { tv ->
            val c = client(tv)
            c.play(video("aaaaaaaaaaa"))
            tv.rejectWith += code
            c.play(video("bbbbbbbbbbb"))
            assertEquals(2, tv.binds)
            assertEquals("bbbbbbbbbbb", tv.commands.last()["req0_videoId"])
            assertEquals("sid2", tv.queries.last()["SID"])
        }
    }

    @Test fun `Serverfehler wird gemeldet und nicht wiederholt`() = FakeLounge().use { tv ->
        val c = client(tv)
        c.play(video("aaaaaaaaaaa"))
        tv.rejectWith += 500
        assertEquals(500, assertFailsWith<LoungeException> { c.enqueue("bbbbbbbbbbb") }.httpStatus)
        assertEquals(1, tv.commands.size)
    }

    @Test fun `Meldungen vom Fernseher auch mit Umlauten`() = FakeLounge().use { tv ->
        tv.events = FakeLounge.chunk("""[[2,["nowPlaying",{"videoId":"aaaaaaaaaaa","title":"Käse 🧀","state":"1","currentTime":"12.5","duration":"100"}]]]""" + "\n") +
            FakeLounge.chunk("""[[3,["onVolumeChanged",{"volume":"40","muted":"false"}]],[4,["onStateChange",{"state":"2","currentTime":"13"}]]]""" + "\n")
        val c = client(tv); c.connect()
        assertTrue(c.listen())
        assertEquals(PlayerState("aaaaaaaaaaa", PlayerState.Status.PAUSED, 13.0, 100.0, 40), c.state)
    }

    @Test fun `ausgeschalteter Fernseher beendet die Sitzung, naechstes Video verbindet neu`() = FakeLounge().use { tv ->
        tv.events = FakeLounge.chunk("""[[2,["loungeScreenDisconnected",{"reason":"x"}]]]""" + "\n")
        val c = client(tv); c.connect()
        assertFalse(c.listen()); assertFalse(c.connected)
        c.play(video("aaaaaaaaaaa"))
        assertEquals(2, tv.binds)
    }

    @Test fun `Links`() {
        val id = "dQw4w9WgXcQ"
        for (s in listOf("https://youtu.be/$id?si=abc", "Schau mal: https://www.youtube.com/watch?v=$id&pp=x", "https://m.youtube.com/shorts/$id", "https://youtube.com/live/$id"))
            assertEquals(id, YouTubeLink.parse(s)?.videoId, s)
        assertEquals(YouTubeLink(id, "PL1", 3723), YouTubeLink.parse("https://www.youtube.com/watch?v=$id&list=PL1&t=1h2m3s"))
        assertEquals(YouTubeLink(null, "PL1", 0), YouTubeLink.parse("https://www.youtube.com/playlist?list=PL1"))
        assertNull(YouTubeLink.parse("https://example.com/watch?v=$id"))
        assertNull(YouTubeLink.parse("https://www.youtube.com/@kanal"))
    }

    private fun cast(running: Boolean): List<String> {
        val seen = mutableListOf<String>()
        ServerSocket(0).use { server ->
            val tv = thread {
                server.accept().use { s ->
                    val input = DataInputStream(s.getInputStream())
                    fun say(from: String, json: String) = s.getOutputStream().write(CastLauncher.frame(CastLauncher.encode(CastLauncher.Message(from, "sender-0", "n", json))))
                    val app = """{"type":"RECEIVER_STATUS","status":{"applications":[{"appId":"233637DE","transportId":"web-1"}]}}"""
                    while (true) {
                        val m = CastLauncher.decode(ByteArray(input.readInt()).also(input::readFully))
                        val type = org.json.JSONObject(m.payload).getString("type")
                        seen += "$type>${m.target}"
                        when (type) {
                            "GET_STATUS" -> { say("receiver-0", """{"type":"PING"}"""); say("receiver-0", if (running) app else """{"type":"RECEIVER_STATUS","status":{}}""") }
                            "LAUNCH" -> say("receiver-0", app)
                            "getMdxSessionStatus" -> { say("web-1", """{"type":"mdxSessionStatus","data":{"screenId":"CAST1"}}"""); return@thread }
                        }
                    }
                }
            }
            Socket("127.0.0.1", server.localPort).use { assertEquals("CAST1", CastLauncher.screenId(it, 5_000)) }
            tv.join(5_000)
        }
        return seen
    }

    @Test fun `Chromecast startet YouTube nur wenn noetig`() {
        val cold = cast(running = false)
        assertTrue("LAUNCH>receiver-0" in cold && "PONG>receiver-0" in cold && "CONNECT>web-1" in cold)
        assertFalse("LAUNCH>receiver-0" in cast(running = true))
    }

    @Test fun `Chromecast wird beim stillen Nachsehen nicht gestartet`() = ServerSocket(0).use { server ->
        val seen = mutableListOf<String>()
        thread {
            server.accept().use { s ->
                val input = DataInputStream(s.getInputStream())
                runCatching {
                    while (true) {
                        val m = CastLauncher.decode(ByteArray(input.readInt()).also(input::readFully))
                        synchronized(seen) { seen += m.payload }
                        if ("GET_STATUS" in m.payload) s.getOutputStream().write(CastLauncher.frame(CastLauncher.encode(CastLauncher.Message("receiver-0", "sender-0", "n", """{"type":"RECEIVER_STATUS","status":{}}"""))))
                    }
                }
            }
        }.let { tv ->
            Socket("127.0.0.1", server.localPort).use { assertNull(CastLauncher.screenId(it, 5_000, launch = false)) }
            tv.join(5_000)
        }
        assertTrue(seen.none { "LAUNCH" in it })
    }

    @Test fun `Fire TV Beschreibung`() {
        val ns = """<service xmlns="urn:dial-multiscreen-org:schemas:dial"><state>running</state><additionalData><screenId>F1</screenId></additionalData></service>"""
        assertEquals("F1", DialFinder.text(ns.toByteArray(), "screenId"))
        assertEquals("http://1.2.3.4:8008/dd.xml", DialFinder.location("HTTP/1.1 200 OK\r\nLOCATION: http://1.2.3.4:8008/dd.xml\r\n"))
    }

    private fun offer(kind: String, name: String, url: String, price: Double? = null, form: String = "HD", plans: String = "") =
        """{"monetizationType":"$kind","presentationType":"$form","retailPriceValue":$price,"currency":"EUR","standardWebURL":"$url","package":{"technicalName":"$name","clearName":"$name","planOffers":[$plans]}}"""
    private fun node(title: String, vararg offers: String) =
        """{"id":"$title","objectType":"SHOW","content":{"title":"$title","originalReleaseYear":2023,"posterUrl":"/poster/1/{profile}/x.{format}"},"offers":[${offers.joinToString(",")}]}"""

    @Test fun `Suche trennt eigene Dienste von anderen Anbietern`() {
        val found = TitleSearch().parse("""{"data":{"popularTitles":{"edges":[{"node":${node("Frieren", offer("FLATRATE", "netflix", "https://n/1"), offer("FLATRATE", "netflix", "https://n/2"), offer("FLATRATE", "crunchyroll", "https://c/1"), offer("BUY", "entertaintv", "https://d/1", 9.99))}}]}}}""")
        val title = found.single()
        assertEquals(mapOf(Service.CRUNCHYROLL to "https://c/1", Service.NETFLIX to "https://n/1"), title.offers)
        assertEquals(Service.CRUNCHYROLL, title.offers.keys.first())
        assertEquals("https://images.justwatch.com/poster/1/s166/x.jpg", title.poster)
        // Der Kauf bei einem eigenen Dienst ist nicht im Abo enthalten.
        assertEquals(listOf(Elsewhere(Elsewhere.Kind.BUY, "entertaintv", 9.99, "https://d/1")), title.elsewhere)
    }

    @Test fun `guenstigster Anbieter`() {
        val plans = """{"retailPriceValue":3.99,"durationDays":30,"isTrial":false},{"retailPriceValue":0.99,"durationDays":7,"isTrial":true},{"retailPriceValue":1.5,"durationDays":365,"isTrial":false}"""
        fun first(vararg offers: String) = TitleSearch().parseLookup("""{"data":{"nodes":[${node("X", *offers)}]}}""").single()
        val t = first(
            offer("RENT", "teuer", "https://a", 4.99), offer("RENT", "guenstig", "https://b", 3.49), offer("RENT", "guenstig", "https://c", 2.99),
            offer("RENT", "ohnepreis", "https://d"), offer("BUY", "laden", "https://e", 2.49, "BLURAY"), offer("FLATRATE", "abo", "https://f", plans = plans),
            offer("CINEMA", "kino", "https://g"), offer("RENT", "unsicher", "http://h", 0.5),
        )
        assertEquals(listOf("guenstig", "teuer", "ohnepreis"), t.elsewhere.filter { it.kind == Elsewhere.Kind.RENT }.map { it.provider })
        assertEquals("https://c", t.elsewhere.first().url)
        assertEquals(3.99, t.elsewhere.first { it.kind == Elsewhere.Kind.SUBSCRIPTION }.price)
        assertEquals("laden", t.cheapest?.provider)
        assertEquals("frei", first(offer("RENT", "a", "https://a", 0.99), offer("ADS", "frei", "https://b")).cheapest?.provider)
        assertEquals(null, first().cheapest)
        assertEquals(null, first(offer("FLATRATE", "BBC Player Amazon channel", "https://a", plans = plans)).cheapest)
    }

    @Test fun `Merkliste haelt unklare Antworten nicht fuer nicht verfuegbar`() {
        val answer = """{"errors":[{}],"data":{"nodes":[null,{"id":"a","content":null,"offers":null},{"id":"b","content":{"title":"B"},"offers":null},${node("C")}]}}"""
        assertEquals(listOf("C"), TitleSearch().parseLookup(answer).map { it.id })
        assertFailsWith<LoungeException> { TitleSearch().parseLookup("""{"data":null}""") }
    }

    @Test fun `Bildschirmschoner wird vor dem Start beendet`() {
        fun run(states: List<String>): List<String> {
            val sent = mutableListOf<String>(); val left = states.toMutableList()
            val apps = TvApps({}) { c -> sent += c; when { c.startsWith("pm") -> "package:com.netflix.ninja"; "mWakefulness" in c -> "mWakefulness=" + if (left.size > 1) left.removeAt(0) else left[0]; else -> "" } }
            assertEquals(TvApps.Result.TITLE, apps.open(Service.NETFLIX, "https://www.netflix.com/watch/1")); return sent.filter { it.startsWith("input") || it.startsWith("am start") }.map { it.take(18) }
        }
        val start = "am start -a androi"
        assertEquals(listOf("input keyevent 224", start), run(listOf("Awake")))
        assertEquals(listOf("input keyevent 224", start), run(listOf("Dreaming", "Dreaming", "Awake")))
        assertEquals(listOf("input keyevent 224", start), run(listOf("Asleep", "Awake")))
        assertEquals(listOf("input keyevent 224", "input keyevent 3", start), run(listOf("Dreaming")))
    }

    @Test fun `Player am Fire TV`() {
        val all = FireMedia.read(":org.videolan.vlc,3,61500,3600000,823;com.crunchyroll.crunchyroid,2,5000,-1,256;kaputt;")!!
        assertEquals(listOf(FireMedia("org.videolan.vlc", 3, 61.5, 3600.0, true), FireMedia("com.crunchyroll.crunchyroid", 2, 5.0, 0.0, false)), all); assertTrue(all[0].active); assertTrue(all[1].paused)
        assertNull(FireMedia.read("0")); assertNull(FireMedia.read(null)); assertEquals(emptyList<FireMedia>(), FireMedia.read(":"))
        val now = FirePlaying(Service.CRUNCHYROLL, FirePlaying.State.PLAYING, "A", 4.0); assertEquals(5.0, now.with(all).position!!, 0.0); assertEquals(now, now.with(null)); assertEquals(FirePlaying(Service.NETFLIX, FirePlaying.State.PLAYING), FirePlaying(Service.NETFLIX, FirePlaying.State.PLAYING).with(all))
        // Das alte Video wird beendet, bevor das neue startet, und zwar in dieser Reihenfolge.
        val sent = mutableListOf<String>(); val apps = TvApps { sent += it; if ("pm list" in it) "package:org.videolan.vlc" else "" }
        assertEquals("org.videolan.vlc", apps.video("http://10.0.0.2:4000/a/b.mp4", "video/mp4")); val stop = sent.indexOfFirst { "force-stop org.videolan.vlc" in it }; assertTrue(stop >= 0 && stop < sent.indexOfFirst { "am start" in it }); assertFalse("position" in sent.last())
        apps.video("http://10.0.0.2:4000/a/b.mp4", "video/mp4", 90.0); assertTrue(sent.last().endsWith("--ez from_start false --el position 90000"))
    }

    @Test fun `Was am Fire TV laeuft`() {
        fun top(app: String) = "1000.50 3000.10\n  mResumedActivity: ActivityRecord{1f2 u0 $app/.MainActivity t9}\nMEDIA SESSION SERVICE (dumpsys media_session)\n"
        fun session(app: String, state: String, meta: String = "null, null, null") = "    Tag $app/Tag (userId=0)\n      ownerPid=1, ownerUid=2, userId=0\n      package=$app\n      active=true\n      state=PlaybackState {state=$state, position=60000, buffered position=0, speed=1.0, updated=990500, actions=1, error=null}\n      metadata: size=3, description=$meta\n"
        val cr = "com.crunchyroll.crunchyroid"; val nf = "com.netflix.ninja"
        assertEquals(FirePlaying(Service.CRUNCHYROLL, FirePlaying.State.PLAYING, "Der Turm, Alpha", 70.0), FirePlaying.read(top(cr) + session("com.amazon.x", "3") + session(cr, "3", "Der Turm, Alpha, null")))
        assertEquals(FirePlaying(Service.NETFLIX, FirePlaying.State.PAUSED, null, 60.0), FirePlaying.read(top(nf) + session(nf, "PAUSED(2)")))
        assertEquals(FirePlaying(Service.NETFLIX, FirePlaying.State.IDLE), FirePlaying.read(top(nf) + session(nf, "0")))
        assertEquals(FirePlaying(Service.NETFLIX, FirePlaying.State.UNKNOWN), FirePlaying.read(top(nf) + session(cr, "3")))
        // Startbildschirm oder YouTube: keine Leiste, auch wenn im Hintergrund noch etwas pausiert ist.
        assertNull(FirePlaying.read(top("com.spocky.projengmenu") + session(cr, "2"))); assertNull(FirePlaying.read(top("com.amazon.firetv.youtube"))); assertNull(FirePlaying.read(""))
        val slow = mutableListOf<String>(); val quick = mutableListOf<String>(); var works = true
        val keys = FireKeys({ quick += it; works }) { slow += it; "" }
        keys.press(FireKeys.Key.OK); works = false; keys.press(FireKeys.Key.BACK); assertEquals(listOf("23", "4"), quick); assertEquals(listOf("input keyevent 4"), slow)
        quick.clear(); slow.clear(); works = true
        keys.hold(FireKeys.Key.LEFT); keys.release(FireKeys.Key.LEFT); keys.hold(FireKeys.Key.FORWARD, taps = true); keys.release(FireKeys.Key.FORWARD)
        assertEquals(listOf("+21", "-21", "*90", "-90"), quick); assertTrue(slow.isEmpty())
        // Ohne Helfer bleibt ein einzelner Druck, das Loslassen drückt nichts.
        works = false; keys.hold(FireKeys.Key.LEFT); keys.release(FireKeys.Key.LEFT); assertEquals(listOf("input keyevent 21"), slow)
    }

    @Test fun `Crunchyroll am Fire TV`() {
        val ran = mutableListOf<String>(); var answer = "Starting: Intent"; val screens = ArrayDeque<String>(); var players = ""
        val tv = TvApps { c ->
            ran += c
            when { c.startsWith("pm") -> "package:com.crunchyroll.crunchyroid"; c.startsWith("am") -> answer; "mWakefulness" in c -> "mWakefulness=Awake"; c.endsWith("'ActivityRecord'") -> players; c.startsWith("dumpsys") -> "  mResumedActivity: ActivityRecord{1f u0 ${screens.removeFirst()} t9}"; else -> "Events injected: 1" }
        }
        fun links() = ran.filter { it.startsWith("am") }.map { it.substringAfter("-d '").substringBefore("'") + if ("clear-task" in it) " neu" else "" }
        val episode = "https://www.crunchyroll.com/watch/GYK5PJV7R/enter-naruto-uzumaki"
        assertEquals(TvApps.Result.TITLE, tv.open(Service.CRUNCHYROLL, episode)); assertEquals(listOf("crunchyroll://episode/GYK5PJV7R"), links())
        ran.clear(); assertEquals(TvApps.Result.TITLE, tv.open(Service.CRUNCHYROLL, "https://www.crunchyroll.com/de/series/GR49G9VP6/sword-art-online")); assertEquals(listOf("crunchyroll://series/GR49G9VP6"), links())
        ran.clear(); assertEquals(TvApps.Result.APP_ONLY, tv.open(Service.CRUNCHYROLL, "https://www.crunchyroll.com/naruto';reboot;'")); assertTrue(links().isEmpty() && ran.none { "reboot" in it })
        ran.clear(); answer = "Warning: Activity not started, its current task has been brought to the front"; tv.open(Service.CRUNCHYROLL, episode); assertEquals(listOf("crunchyroll://episode/GYK5PJV7R", "crunchyroll://episode/GYK5PJV7R neu"), links())
        ran.clear(); answer = "Error: unable to resolve Intent"; assertEquals(TvApps.Result.APP_ONLY, tv.open(Service.CRUNCHYROLL, episode)); answer = "Starting: Intent"

        val cr = "com.crunchyroll.crunchyroid/"; var waits = 0
        fun settle(vararg s: String, wanted: () -> Boolean = { true }): String? { ran.clear(); waits = 0; screens.clear(); screens += s; return tv.settle(episode, emptySet(), wanted, { waits++ }) {} }
        // Geht gleich auf: nichts nachschicken, nichts melden.
        assertNull(settle("$cr.startup.ui.StartupActivity", "$cr.player.ui.PlayerActivity")); assertEquals(0, links().size + waits)
        // Profilwahl: warten, danach von der Startseite aus noch einmal.
        assertNull(settle(*Array(20) { "$cr.profiles.WhoActivity" }, "$cr.main.ui.MainActivity", "$cr.main.ui.MainActivity", "${cr}com.crunchyroll.showdetails.ui.ShowDetailsActivity"))
        assertEquals(listOf("crunchyroll://episode/GYK5PJV7R"), links()); assertEquals(1, waits)
        // Bleibt es auf der Startseite, ist nach vier Versuchen Schluss.
        assertEquals("MainActivity", settle(*Array(45) { "$cr.main.ui.MainActivity" })); assertEquals(4, links().size)
        // Wer am Fernseher weggeht oder etwas anderes öffnet, wird nicht zurückgeholt.
        assertNull(settle("$cr.main.ui.MainActivity", "com.netflix.ninja/.MainActivity")); assertTrue(links().isEmpty())
        assertNull(settle("$cr.main.ui.MainActivity") { false }); assertTrue(links().isEmpty())

        // Eine pausierte Folge ist offen: frisch starten. Läuft trotzdem die alte weiter (gleiche Kennung 1f), noch einmal.
        ran.clear(); players = "  * Hist #1: ActivityRecord{1f u0 $cr.player.ui.PlayerActivity t9}"; tv.open(Service.CRUNCHYROLL, episode)
        assertEquals(listOf("crunchyroll://episode/GYK5PJV7R neu"), links()); assertEquals(setOf("1f"), tv.stale)
        ran.clear(); screens.clear(); screens += List(2) { "$cr.player.ui.PlayerActivity" }; var round = 0
        val moving = TvApps { c -> ran += c; when { c.startsWith("pm") -> "package:com.crunchyroll.crunchyroid"; c.endsWith("'ActivityRecord'") -> players; c.startsWith("dumpsys") -> "mResumedActivity: ActivityRecord{${if (round++ == 0) "1f" else "2a"} u0 $cr.player.ui.PlayerActivity t9}"; else -> "Starting: Intent" } }
        assertNull(moving.settle(episode, setOf("1f"), { true }, {}) {}); assertEquals(listOf("crunchyroll://episode/GYK5PJV7R neu"), links())
        ran.clear(); screens.clear(); screens += List(45) { "$cr.player.ui.PlayerActivity" }
        assertEquals("alte Folge", tv.settle(episode, setOf("1f"), { true }, {}) {}); assertEquals(4, links().size)
    }

    @Test fun `Dienste am Fire TV`() {
        val ran = mutableListOf<String>()
        fun tv(start: String) = TvApps { c ->
            ran += c
            when { c.startsWith("pm") -> "package:com.netflix.ninja\npackage:com.x\n"; c.startsWith("am") -> start; else -> "Events injected: 1" }
        }
        assertEquals(TvApps.Result.TITLE, tv("Starting: Intent").open(Service.NETFLIX, "https://www.netflix.com/title/1"))
        assertTrue(ran.last().endsWith("-p com.netflix.ninja") && "'https://www.netflix.com/title/1'" in ran.last())
        assertEquals(TvApps.Result.APP_ONLY, tv("Error: Activity not started").open(Service.NETFLIX, "https://www.netflix.com/title/1"))
        assertEquals(TvApps.Result.NOT_INSTALLED, tv("").open(Service.DISNEY, null))
        ran.clear()
        assertEquals(TvApps.Result.APP_ONLY, tv("ok").open(Service.NETFLIX, "https://x/';reboot;'"))
        assertTrue(ran.none { "reboot" in it })
    }

    @Test fun `Multishare gleicht nur Abweichler an`() {
        assertEquals(mapOf("b" to 100.0), GroupSync.corrections("a", mapOf("a" to 100.0, "b" to 96.0, "c" to 100.9, "d" to null)))
        assertEquals(emptyMap(), GroupSync.corrections("a", mapOf("a" to null, "b" to 96.0)))
    }

    @Test fun `Start am Fernseher schickt Kopplungscode und meldet den Status`() {
        for (status in listOf(201, 404)) {
            var body = ""
            val tv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            tv.createContext("/apps/YouTube") { x -> body = x.requestBody.reader().readText(); x.sendResponseHeaders(status, -1); x.close() }
            tv.start()
            try {
                assertEquals(status, DialFinder.launch(DialFinder.Device("x", "http://127.0.0.1:${tv.address.port}/apps/YouTube"), "abc-1"))
                assertEquals("pairingCode=abc-1&theme=cl", body)
            } finally { tv.stop(0) }
        }
    }

    @Test fun `Geraeteart aus dem Hersteller`() {
        assertEquals("Fire TV", DialFinder.typeOf("Amazon"))
        assertTrue(DialFinder.isConsole("Microsoft Corporation")); assertTrue(DialFinder.isConsole(DialFinder.typeOf("Microsoft Corporation"))); assertFalse(DialFinder.isConsole("LG Electronics"))
        assertEquals("LG-Fernseher", DialFinder.typeOf("LG Electronics"))
        assertEquals("Chromecast", DialFinder.typeOf("Google Inc."))
        assertEquals("Smart-TV", DialFinder.typeOf(""))
    }

    /** Ein Fire TV, bei dem [works] sagt, welcher Startbefehl YouTube wirklich nach vorn bringt. */
    private class Stick(vararg val apps: String, var front: String = "com.spocky.projengmenu", val works: (String) -> Boolean) {
        val sent = mutableListOf<String>()
        val tv = TvApps({}) { c ->
            when {
                c.startsWith("pm") -> apps.joinToString("\n") { "package:$it" }
                "mWakefulness" in c -> "mWakefulness=Awake"
                "ResumedActivity" in c -> "    mResumedActivity: ActivityRecord{1f2 u0 $front/.MainActivity t9}"
                c.startsWith("am start") || c.startsWith("monkey") -> { sent += c; if (works(c)) { front = apps.last(); "Starting: Intent" } else "Error: Activity not started, unable to resolve Intent" }
                else -> ""
            }
        }
    }

    @Test fun `YouTube oeffnet das Video direkt, auch von Projectivy aus`() {
        val stick = Stick("com.x", "com.amazon.firetv.youtube") { true }
        assertEquals(TvApps.YouTube.OPENED, stick.tv.youTube("dQw4w9WgXcQ"))
        assertEquals(listOf("am start -a android.intent.action.VIEW -d 'https://www.youtube.com/watch?v=dQw4w9WgXcQ' -n com.amazon.firetv.youtube/dev.cobalt.app.MainActivity"), stick.sent)
        assertEquals(TvApps.YouTube.ALREADY, stick.tv.youTube("dQw4w9WgXcQ")); assertEquals(1, stick.sent.size)
    }

    /** Führt den Befehl in einer echten Shell aus, mit nachgebauten Android-Befehlen. */
    @Test fun `YouTube startet mit einem einzigen Befehl`() {
        fun run(awake: String, front: String, start: String = "Starting: Intent", open: Boolean = true): Pair<TvApps.YouTube?, Int> {
            var calls = 0; var now = front
            val fake = { "dumpsys() { case \"\$1\" in power) echo '  mWakefulness=$awake';; *) echo '  mResumedActivity: ActivityRecord{1f2 u0 $now/.MainActivity t9}';; esac; }; am() { echo '$start'; }; " }
            val tv = TvApps({}) { c ->
                calls++
                // Das Skript über die Eingabe statt als Argument: unter Windows gehen Anführungszeichen im Argument verloren.
                val process = ProcessBuilder("sh").redirectErrorStream(true).start()
                process.outputStream.use { it.write((fake() + c).toByteArray()) }
                process.inputStream.reader().readText().also { if ("Starting" in it) now = "com.amazon.firetv.youtube" }
            }
            return tv.youTubeFast("dQw4w9WgXcQ", open) to calls
        }
        assertEquals(TvApps.YouTube.OPENED to 2, run("Awake", "com.spocky.projengmenu")) // ein Start, eine Kontrolle danach
        assertEquals(TvApps.YouTube.SENT to 1, run("Awake", "com.amazon.firetv.youtube")) // schon offen: Video trotzdem direkt
        assertEquals(TvApps.YouTube.ALREADY to 1, run("Awake", "com.amazon.firetv.youtube", open = false))
        assertEquals(TvApps.YouTube.ALREADY to 1, run("Awake", "org.smarttube.stable"))
        assertEquals(null to 1, run("Dreaming", "com.spocky.projengmenu"))
        assertEquals(null to 1, run("Awake", "com.spocky.projengmenu", "Error: Activity class does not exist"))
        assertNull(TvApps({}) { error("nichts davon darf in die Shell") }.youTubeFast("a';reboot'"))
    }

    @Test fun `EasyList sperrt Anzeigen und blendet Werbeflaechen aus`() {
        val rules = AdRules.read(listOf("""
            [Adblock Plus 2.0]
            ! Kommentar
            ||werbenetz.example^
            ||zaehler.example^${'$'}third-party
            ||imdb.com/_json/getads/
            ||bilder.example/werbung/${'$'}domain=www.imdb.com
            ||nur.example/skript/${'$'}popup
            @@||ruhig.example^${'$'}generichide
            ##.ad-box
            ##.odd:-abp-has(.x)
            imdb.com,andere.example##.cornerstone_slot
            ausnahme.example#@#.ad-box
            ~drei.example##.zwei
        """.trimIndent().reader().buffered()))
        val page = "https://www.imdb.com/title/tt1/"
        assertTrue(rules.blocks("https://c.werbenetz.example/a.js", page)); assertTrue(rules.blocks("https://c.werbenetz.example/a.js"))
        assertFalse(rules.blocks("https://werbenetz.example/a.js", "https://www.werbenetz.example/")); assertFalse(rules.blocks("https://zaehler.example/x", "https://zaehler.example/")); assertTrue(rules.blocks("https://zaehler.example/x", page))
        assertTrue(rules.blocks("https://www.imdb.com/_json/getads/?a=1", page)); assertFalse(rules.blocks("https://www.imdb.com/title/", page))
        assertTrue(rules.blocks("https://bilder.example/werbung/1.jpg", page)); assertFalse(rules.blocks("https://bilder.example/werbung/1.jpg", "https://a.example/")); assertFalse(rules.blocks("https://bilder.example/film/1.jpg", page)); assertFalse(rules.blocks("https://nur.example/skript/a", page))
        val css = rules.css("www.imdb.com"); assertTrue(".cornerstone_slot{display:none!important}" in css && ".ad-box{" in css && "AdhesionAdSlot" in css && "-abp-" !in css)
        assertFalse(".ad-box" in rules.css("ausnahme.example")); assertEquals("", rules.css("ruhig.example")); assertFalse(".zwei" in rules.css("drei.example")); assertTrue(".zwei" in rules.css("www.vier.example"))
    }

    @Test fun `Bestenlisten gehen ohne Schluessel, Unbekanntes nie geraten`() {
        assertEquals(Ranking(100), Ranking.parse("top 100 filme die man gesehen haben muss"))
        assertEquals(Ranking(50, genre = "fnt"), Ranking.parse("die besten Fantasy Filme ever"))
        assertEquals(Ranking(50, genre = "hrr", from = 1980, to = 1989), Ranking.parse("Die besten Horrorfilme der 80er"))
        assertEquals(Ranking(20, genre = "scf", from = 2000, to = 2009), Ranking.parse("Top20 Sci-Fi-Filme der 2000er"))
        assertEquals(Ranking(50, series = true, genre = "ani", country = "JP"), Ranking.parse("beste Anime Serien"))
        for (hard in listOf("alle Marvel Filme in einer Reihenfolge", "beste deutsche Filme", "Horror Komödien", "die besten Filme mit Tom Hanks", "Filme", "")) assertNull(Ranking.parse(hard), hard)
    }

    @Test fun `Genannte Titel finden den richtigen Film`() {
        val hits = listOf(Hit("alt", listOf("Mit Schirm, Charme und Melone", "The Avengers"), 1998, false), Hit("neu", listOf("Marvel's The Avengers", "The Avengers"), 2012, false), Hit("serie", listOf("The Avengers"), 2012, true))
        assertEquals("neu", pick(Wanted("The Avengers", "Marvel’s The Avengers", 2012, false), hits))
        assertEquals("alt", pick(Wanted("The Avengers", "", 1998, false), hits)); assertEquals("serie", pick(Wanted("The Avengers", "", 2012, true), hits))
        assertNull(pick(Wanted("The Avengers", "", 1975, false), hits)); assertNull(pick(Wanted("Erfundener Film", "", 2012, false), hits))
        // Umschrift statt Originalschrift, ungenauer deutscher Titel, abweichendes Jahr.
        val chihiro = Hit("c", listOf("Chihiros Reise ins Zauberland", "千と千尋の神隠し", "Spirited Away"), 2001, false); val other = Hit("x", listOf("Labyrinth"), 1986, false)
        for (w in listOf(Wanted("Sen to Chihiro no Kamikakushi", "Chihiro – Die Reise ins Zauberland", 2001, false), Wanted("Spirited Away", "", 2001, false))) assertEquals("c", pick(w, listOf(chihiro, other)))
        assertNull(pick(Wanted("Patlabor: The Movie", "Patlabor", 1989, false), listOf(Hit("p", listOf("The Next Generation: Patlabor - Tokyo War", "首都決戦"), 2015, false))))
        assertNull(pick(Wanted("Tokyo Moon Garden", "Mondgarten von Tokio", 2009, false), listOf(Hit("t", listOf("Tokio!", "Tokyo!"), 2008, false))))
        assertEquals("r", pick(Wanted("Robot Carnival", "", 1987, false), listOf(Hit("r", listOf("Robot Carnival"), 1991, false))))
    }

    @Test fun `Claude bekommt den Wunsch und jeder Titel wird im Katalog geprueft`() {
        var asked = JSONObject(); var stop = "end_turn"; var code = 200; var count = 0; var calls = 0
        fun node(id: String, name: String) = """{"id":"$id","objectType":"MOVIE","content":{"title":"$name","originalTitle":"$name","originalReleaseYear":2008},"offers":[]}"""
        val server = web { x ->
            val body = x.requestBody.reader().readText()
            val answer = if (x.requestURI.path == "/v1/messages") {
                assertEquals("geheim", x.requestHeaders.getFirst("x-api-key")); asked = JSONObject(body); calls++
                val list = JSONObject().put("name", "Marvel").put("count", count).put("titles", JSONArray("""[{"title":"Hulk","german":"Hulk","year":2008,"series":false},{"title":"Erfunden","german":"Erfunden","year":2008,"series":false},{"title":"Iron Man","german":"Iron Man","year":2008,"series":false}]"""))
                if (code == 200) JSONObject().put("stop_reason", stop).put("content", JSONArray().put(JSONObject().put("type", "text").put("text", list.toString()))).toString() else """{"error":{"message":"Your credit balance is too low"}}"""
            } else if ("ids" in JSONObject(body).getJSONObject("variables").keySet()) """{"data":{"nodes":[${node("b", "Iron Man")},${node("a", "Hulk")}]}}"""
            else JSONObject(body).getJSONObject("variables").let { v -> v.keySet().joinToString(",", """{"data":{""", "}}") { k -> "\"t${k.drop(1)}\":{\"edges\":[" + (when (v.getString(k)) { "Hulk" -> "a"; "Iron Man" -> "b"; else -> null }?.let { """{"node":${node(it, v.getString(k))}}""" } ?: "") + "]}" } }
            answer.toByteArray().let { x.sendResponseHeaders(if (x.requestURI.path == "/v1/messages") code else 200, it.size.toLong()); x.responseBody.use { o -> o.write(it) } }
        }
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            val maker = ListMaker(TitleSearch("$url/graphql"), Claude(url))
            val made = maker.make("alle Marvel Filme", "geheim")
            assertEquals(listOf("Hulk", "Iron Man"), made.titles.map { it.name }); assertEquals(listOf("Erfunden"), made.missing)
            assertEquals("alle Marvel Filme", asked.getJSONArray("messages").getJSONObject(0).getString("content")); assertEquals("json_schema", asked.getJSONObject("output_config").getJSONObject("format").getString("type"))
            // Zu wenige gefunden: einmal nachfragen, dann auf die gewünschte Zahl kürzen.
            count = 1; assertEquals(listOf("Hulk"), maker.make("Top 1", "geheim").titles.map { it.name }); calls = 0
            count = 5; val short = maker.make("Top 5", "geheim"); assertEquals(2, calls); assertEquals(2, short.titles.size); assertTrue("Schon in der Liste: Hulk (2008)" in asked.getJSONArray("messages").getJSONObject(0).getString("content")); count = 0
            stop = "max_tokens"; assertFailsWith<LoungeException> { maker.make("alle Marvel Filme", "geheim") }
            stop = "end_turn"; code = 400; assertTrue("Guthaben" in assertFailsWith<LoungeException> { maker.make("alle Marvel Filme", "geheim") }.message!!)
            assertFailsWith<NeedsKeyException> { maker.make("alle Marvel Filme", null) }
        } finally { server.stop(0) }
    }

    @Test fun `YouTube nimmt den naechsten Weg und nennt sonst den Grund`() {
        val late = Stick("com.amazon.firetv.youtube") { "monkey" in it }
        assertEquals(TvApps.YouTube.OPENED, late.tv.youTube("dQw4w9WgXcQ")); assertTrue(late.sent.last().startsWith("monkey"))
        val smart = Stick("org.smarttube.stable") { "VIEW" in it }
        assertEquals(TvApps.YouTube.OPENED, smart.tv.youTube("dQw4w9WgXcQ")); assertTrue(smart.sent.single().endsWith("-p org.smarttube.stable"))
        assertEquals(TvApps.YouTube.MISSING, Stick("com.x") { true }.tv.youTube())
        assertTrue("unable to resolve" in assertFailsWith<LoungeException> { Stick("com.amazon.firetv.youtube") { false }.tv.youTube() }.message!!)
        // Eine fremde Zeichenkette kommt nicht in die Shell.
        val odd = Stick("com.amazon.firetv.youtube") { true }; odd.tv.youTube("a';reboot'"); assertFalse(odd.sent.any { "reboot" in it })
    }

    @Test fun `Handy pendelt sich trotz Ladezeit auf den Fernseher ein`() {
        val sync = PhoneSync()
        var tv = 100.0; var phone = 90.0; var jumps = 0
        repeat(20) {
            sync.target(tv, phone)?.let { phone = it - 1.5; jumps++ } // jeder Sprung kostet 1,5 s Laden
            tv += 1; phone += 1
        }
        assertTrue(kotlin.math.abs(tv - phone) <= PhoneSync.TOLERANCE, "Abstand ${tv - phone}")
        assertEquals(2, jumps)
        sync.tvJumped()
        assertEquals(500.0 + 1.5, sync.target(500.0, phone)!!, 0.01)
    }

    private fun account(index: String = "1", secret: String = "abc") = Account.from("SID=x; SAPISID=$secret; __Secure-3PAPISID=$secret", index, "42", "tok", "Test")

    @Test fun `Konto geht nur mit der Verbindung mit und wird erkannt`() = FakeLounge().use { tv ->
        tv.greeting = """,[2,["loungeStatus",{"devices":"[{\"id\":\"id\",\"user\":\"L\"}]"}]]"""
        val c = LoungeClient("Test", "id", tv.url, { account() }).also { it.use(it.pair("1")) }
        c.play(video("aaaaaaaaaaa"))
        assertTrue(c.signedIn)
        assertTrue(tv.queries.all { it["authuser"] == "1" && it["pageId"] == "42" })
        assertTrue(tv.cookies.filter { it.first == "bind" }.all { "SAPISID=abc" in it.second.orEmpty() })
        assertTrue(tv.cookies.filter { it.first != "bind" }.all { it.second == null })
        assertFalse(c.accountChanged())
    }

    private val confirmed = """,[2,["loungeStatus",{"devices":"[{\"id\":\"id\",\"user\":\"L\"}]"}]]"""

    @Test fun `ohne bestaetigtes Konto wird nie abgespielt`() {
        fun attempt(prepare: FakeLounge.() -> Unit, account: () -> Account?) = FakeLounge().use { tv ->
            tv.prepare()
            val c = LoungeClient("Test", "id", tv.url, account).also { it.use(it.pair("1")) }
            assertFailsWith<AccountException> { c.play(video("aaaaaaaaaaa")) }
            assertFailsWith<AccountException> { c.enqueue("bbbbbbbbbbb") }
            assertFalse(c.connected)
            assertTrue(tv.commands.isEmpty())
            assertTrue(tv.cookies.filter { it.first == "bind" }.all { it.second != null }, "keine Verbindung ohne Konto")
        }
        attempt({}) { null }                                          // nicht angemeldet
        attempt({ rejectBindWith += List(4) { 401 } }) { account() }  // abgelehnt
        attempt({}) { account() }                                     // nicht bestätigt
        attempt({ greeting = confirmed.replace("user", "name") }) { account() }
    }

    @Test fun `einmalige Ablehnung wird mit Konto wiederholt`() = FakeLounge().use { tv ->
        tv.greeting = confirmed; tv.rejectBindWith += 401
        val c = LoungeClient("Test", "id", tv.url, { account() }).also { it.use(it.pair("1")) }
        c.play(video("aaaaaaaaaaa"))
        assertTrue(c.signedIn)
        assertEquals(1, tv.commands.size)
    }

    @Test fun `Kontowechsel wird bemerkt, Fernseher mit eigenem Konto bleiben unberuehrt`() = FakeLounge().use { tv ->
        tv.greeting = confirmed
        var now: Account? = account()
        val c = LoungeClient("Test", "id", tv.url, { now }).also { it.use(it.pair("1")) }
        c.play(video("aaaaaaaaaaa")); assertFalse(c.accountChanged())
        now = account(index = "0"); assertTrue(c.accountChanged())
        c.connect(); assertFalse(c.accountChanged())
        now = null; assertTrue(c.accountChanged())
        tv.cookies.clear()
        val own = client(tv); own.play(video("aaaaaaaaaaa"))
        assertFalse(own.accountChanged())
        assertTrue(tv.cookies.all { it.second == null })
    }

    @Test fun `Pruefwert wie in YouTubes Webversion, keine Geheimnisse im Text`() {
        // Sollwert mit YouTubes eigener Funktion berechnet, siehe getXsrfToken.
        assertEquals("LFlUOC1ZaTlqZmpFPSxZVDgtWWk5amZqRT0=", account(secret = "a?>b/c~1")!!.headers()["x-youtube-lounge-xsrf-token"])
        assertEquals("Account", account().toString())
        assertEquals(null, Account.from("PREF=x; SOCS=y", "0", "", "", "Test"))
        assertEquals(null, Account.from(null, "0", "", "", "Test"))
    }

    /** Nachgebauter LG-Fernseher. */
    private class FakeLg(val rejectSigned: Boolean = false, val confirm: Boolean = true) : LgApps.Line {
        val sent = mutableListOf<org.json.JSONObject>()
        private val answers = ArrayDeque<String>()
        override fun receive(seconds: Long) = answers.removeFirstOrNull()
        override fun send(text: String) {
            val m = org.json.JSONObject(text); sent += m
            val id = m.getString("id"); val payload = m.getJSONObject("payload")
            if (m.getString("type") == "register") {
                val signed = payload.getJSONObject("manifest").has("signed")
                if (signed && rejectSigned) { answers += """{"type":"error","id":"$id","error":"403"}"""; return }
                if (!payload.has("client-key")) answers += """{"type":"response","id":"$id","payload":{"pairingType":"PROMPT"}}"""
                if (confirm) answers += """{"type":"registered","id":"$id","payload":{"client-key":"K"}}"""
            } else {
                answers += """{"type":"response","id":"fremd","payload":{}}"""
                answers += if ("listLaunchPoints" in m.getString("uri")) """{"type":"response","id":"$id","payload":{"launchPoints":[{"id":"netflix","title":"Netflix"},{"id":"com.disney.disneyplus-prod","title":"Disney+"}]}}"""
                else """{"type":"response","id":"$id","payload":{"returnValue":true}}"""
            }
        }
    }

    @Test fun `LG startet den Titel und merkt sich die Kopplung`() {
        for (reject in listOf(false, true)) {
            val tv = FakeLg(reject); var key = ""
            assertEquals("Netflix", LgApps(tv, "") { key = it }.open(Service.NETFLIX, "https://www.netflix.com/de/title/81234?s=a"))
            assertEquals("K", key)
            val start = tv.sent.last()
            assertEquals("ssap://system.launcher/launch", start.getString("uri"))
            assertTrue("%2F81234&" in start.getJSONObject("payload").getString("contentId"))
        }
        val known = FakeLg()
        LgApps(known, "K") { fail("Schlüssel ist schon bekannt") }.open(Service.DISNEY, "https://www.disneyplus.com/x")
        assertEquals("K", known.sent.first().getJSONObject("payload").getString("client-key"))
        assertEquals("https://www.disneyplus.com/x", known.sent.last().getJSONObject("payload").getJSONObject("params").getString("contentTarget"))
        assertFailsWith<IllegalStateException> { LgApps(FakeLg(), "K") {}.open(Service.CRUNCHYROLL, null) }
        assertFailsWith<IllegalStateException> { LgApps(FakeLg(confirm = false), "") {}.open(Service.NETFLIX, null) }
    }

    @Test fun `geteilte Links anderer Dienste`() {
        assertEquals(Service.NETFLIX to "https://www.netflix.com/de/title/81234?s=a&trkid=1", Service.shared("Schau mal: https://www.netflix.com/de/title/81234?s=a&trkid=1"))
        assertEquals(Service.CRUNCHYROLL, Service.shared("https://www.crunchyroll.com/de/watch/GX1/folge.")?.first)
        assertEquals(null, Service.shared("https://netflix.com.boese.example/title/1"))
        assertEquals(null, Service.shared("http://www.netflix.com/title/1 kein https"))
    }

    @Test fun `Details, Ende und neueste Folge nur aus eigenen Diensten`() {
        fun parse(offers: String, seasons: String = "") = TitleSearch().parseLookup("""{"data":{"nodes":[{"id":"a","objectType":"SHOW","content":{"title":"A","runtime":24,"ageCertification":"12","shortDescription":null,"genres":[{"translation":"Drama"}],"scoring":{"imdbScore":8.1}},"offers":[$offers]$seasons}]}}""").single()
        fun own(end: String) = """{"monetizationType":"FLATRATE","standardWebURL":"https://n","availableTo":$end,"package":{"technicalName":"netflix"}}"""
        fun episode(n: Int, name: String) = """{"content":{"seasonNumber":2,"episodeNumber":$n},"offers":[{"monetizationType":"FLATRATE","package":{"technicalName":"$name"}}]}"""
        assertEquals("2027-01-05", parse(own("\"2027-01-05T00:00:00Z\"") + "," + own("\"2027-01-02\"")).leaves)
        assertEquals(null, parse(own("\"2027-01-05\"") + "," + own("null")).leaves)
        val t = parse(own("null"), ""","seasons":[{"episodes":[${episode(9, "amazonprime")},${episode(8, "netflix")},${episode(7, "netflix")}]}]""")
        assertEquals(Episode(2, 8), t.episode)
        assertEquals(Details(24, 8.1, 12, listOf("Drama"), ""), t.details)
        assertTrue(Episode(3, 1) > Episode(2, 99))
    }

    @Test fun `Tempo, Untertitel und Entfernen`() = FakeLounge().use { tv ->
        tv.events = FakeLounge.chunk("""[[2,["onPlaybackSpeedChanged",{"playbackSpeed":"1.5"}]],[3,["onSubtitlesTrackChanged",{"videoId":"a","languageCode":"de"}]]]""" + "\n")
        val c = client(tv)
        c.setSpeed(9.0); c.setSubtitles("aaaaaaaaaaa", "de"); c.setSubtitles("aaaaaaaaaaa", null); c.remove("bbbbbbbbbbb")
        assertEquals(listOf("setPlaybackSpeed", "setSubtitlesTrack", "setSubtitlesTrack", "removeVideo"), tv.commands.map { it["req0__sc"] })
        assertEquals("2.0", tv.commands[0]["req0_playbackSpeed"]); assertEquals("de", tv.commands[1]["req0_languageCode"]); assertFalse("req0_languageCode" in tv.commands[2])
        c.listen()
        assertEquals(1.5, c.state.speed); assertEquals("de", c.state.subtitles)
    }

    @Test fun `Sponsorbloecke nur fuer das eigene Video und nur einmal`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0); var asked = ""
        server.createContext("/") { x ->
            asked = x.requestURI.path
            val a = if (asked.startsWith("/api")) """[{"videoID":"fremdesVide","segments":[{"segment":[0,99]}]},{"videoID":"dQw4w9WgXcQ","segments":[{"segment":[60.5,90]},{"segment":[10,20]},{"segment":[30,31]}]}]""" else ""
            x.sendResponseHeaders(if (a.isEmpty()) 404 else 200, if (a.isEmpty()) -1 else a.length.toLong()); if (a.isNotEmpty()) x.responseBody.use { it.write(a.toByteArray()) }; x.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}"; val info = VideoInfo(url, url)
            val list = info.sponsored("dQw4w9WgXcQ")
            assertEquals("/api/skipSegments/".length + 4, asked.length)
            assertEquals(listOf(Segment(10.0, 20.0), Segment(60.5, 90.0)), list)
            assertEquals(emptyList(), info.sponsored("aaaaaaaaaaa")); assertNull(info.title("aaaaaaaaaaa"))
            val skip = SponsorSkip()
            assertNull(skip.target("v", 5.0, list)); assertEquals(20.0, skip.target("v", 10.2, list)); assertNull(skip.target("v", 12.0, list))
            assertEquals(90.0, skip.target("v", 70.0, list)); assertEquals(20.0, skip.target("w", 11.0, list))
        } finally { server.stop(0) }
    }

    @Test fun `Fernbedienung laesst keine Shellzeichen durch`() {
        val sent = mutableListOf<String>(); var awake = true
        val keys = FireKeys { sent += it; if (awake) "mWakefulness=Awake" else "mWakefulness=Asleep" }
        keys.type("Größe 1'; reboot \$(x) `y` | z"); keys.type("日本")
        assertEquals(listOf("input text 'Grosse%s1%sreboot%sx%sy%s%sz'"), sent)
        sent.clear(); keys.power(); awake = false; keys.power(); keys.press(FireKeys.Key.OK)
        assertEquals(listOf("input keyevent 223", "input keyevent 224", "input keyevent 23"), sent.filter { it.startsWith("input") })
    }

    @Test fun `Chromecast verraet, ob der Fernseher an ist`() {
        for ((status, on) in listOf("""{"isStandBy":true}""" to false, """{"isStandBy":false}""" to true, "{}" to true)) ServerSocket(0).use { server ->
            val tv = thread { server.accept().use { s ->
                val input = DataInputStream(s.getInputStream())
                repeat(2) { input.readFully(ByteArray(input.readInt())) }
                s.getOutputStream().write(CastLauncher.frame(CastLauncher.encode(CastLauncher.Message("receiver-0", "sender-0", "n", """{"type":"RECEIVER_STATUS","status":$status}"""))))
            } }
            Socket("127.0.0.1", server.localPort).use { assertEquals(on, CastLauncher.awake(it, 5_000), status) }
            tv.join()
        }
    }

    private fun web(handler: (com.sun.net.httpserver.HttpExchange) -> Unit) = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        createContext("/") { x -> x.use { handler(it) } }; start()
    }
    private fun com.sun.net.httpserver.HttpExchange.say(status: Int, body: String) { val b = body.toByteArray(); sendResponseHeaders(status, if (b.isEmpty()) -1 else b.size.toLong()); if (b.isNotEmpty()) responseBody.write(b) }
    private fun get(url: String, range: String? = null) = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply { if (range != null) setRequestProperty("Range", range) }

    @Test fun `Webvideos erkennen`() {
        assertTrue(WebVideo.matches("https://video.twimg.com/x/pl/a.m3u8?tag=1")); assertTrue(WebVideo.matches("https://a.b/c.MP4"))
        for (no in listOf("blob:https://x.com/1", "https://a.b/seg1.ts", "https://a.b/c.m4s", "https://a.b/?f=x.mp4", "file:///a.mp4")) assertFalse(WebVideo.matches(no), no)
    }

    @Test fun `Weitergabe schreibt Uebersichten um, reicht Bereiche durch und schuetzt das Heimnetz`() {
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val site = web { x ->
            seen += "${x.requestURI.path} ${x.requestHeaders.getFirst("Referer")} ${x.requestHeaders.getFirst("Cookie")}"
            when (x.requestURI.path) {
                "/m.m3u8" -> x.say(200, "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,URI=\"ton.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1\n/hd/v.m3u8\n")
                "/hd/v.m3u8" -> x.say(200, "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4,\n1.m4s\n")
                "/hd/1.m4s" -> { x.responseHeaders.add("Location", "/ende.bin"); x.say(302, "") }
                "/ende.bin" -> if (x.requestHeaders.getFirst("Range") == "bytes=0-2") { x.responseHeaders.add("Content-Range", "bytes 0-2/9"); x.say(206, "abc") } else x.say(200, "abcdefghi")
                else -> x.say(403, "")
            }
        }
        val base = "http://127.0.0.1:${site.address.port}"
        val headers = { url: String, page: String -> mapOf("Referer" to page, "Cookie" to "fuer=" + url.substringAfterLast('/')) }
        val video = WebVideo("$base/m.m3u8", "https://seite.example/1", "T")
        Relay(headers) { true }.use { relay ->
            assertEquals(Playlist(listOf("$base/ton.m3u8", "$base/hd/v.m3u8"), true), relay.inspect(video))
            val start = relay.address(video, "127.0.0.1"); val root = java.net.URL(start).run { "http://$host:$port" }
            val master = get(start); val text = master.inputStream.reader().readText()
            assertEquals("*", master.getHeaderField("Access-Control-Allow-Origin")); assertFalse(base in text)
            val variant = get(root + text.lines().first { it.startsWith("/") }).inputStream.reader().readText()
            val part = root + variant.lines().first { it.startsWith("/") }
            get(part, "bytes=0-2").run { assertEquals(206, responseCode); assertEquals("bytes 0-2/9", getHeaderField("Content-Range")); assertEquals("abc", inputStream.reader().readText()) }
            assertEquals("abcdefghi", get(part).inputStream.reader().readText())
            assertTrue("/ende.bin https://seite.example/1 fuer=ende.bin" in seen)
            assertEquals(404, get("$root/falsch/${start.substringAfter(root).split('/')[2]}/v.m3u8").responseCode)
        }
        Relay(headers).use { relay -> assertEquals(502, get(relay.address(video, "127.0.0.1")).responseCode) }
        for (a in listOf("192.168.178.1", "10.0.0.1", "127.0.0.1", "100.64.1.1", "169.254.1.1", "::1", "fd00::1")) assertFalse(Relay.public(java.net.InetAddress.getByName(a)), a)
        assertTrue(Relay.public(java.net.InetAddress.getByName("8.8.8.8")))
        site.stop(0)
    }

    @Test fun `Chromecast spielt eine Videoadresse und laesst sich steuern`() = ServerSocket(0).use { server ->
        val seen = java.util.concurrent.LinkedBlockingQueue<org.json.JSONObject>()
        thread(isDaemon = true) { server.accept().use { s ->
            val input = DataInputStream(s.getInputStream())
            fun say(from: String, json: String) = s.getOutputStream().write(CastLauncher.frame(CastLauncher.encode(CastLauncher.Message(from, "sender-0", "n", json))))
            fun status(state: String, more: String = "") = say("web-1", """{"type":"MEDIA_STATUS","status":[{"mediaSessionId":7,"playerState":"$state","currentTime":3,"media":{"duration":60}$more}]}""")
            while (true) {
                val m = CastLauncher.decode(ByteArray(input.readInt()).also(input::readFully)); val json = org.json.JSONObject(m.payload); seen += json
                when (json.getString("type")) {
                    "LAUNCH" -> say("receiver-0", """{"type":"RECEIVER_STATUS","status":{"applications":[{"appId":"CC1AD845","transportId":"web-1"}]}}""")
                    "LOAD" -> status("PLAYING"); "PAUSE" -> status("PAUSED"); "STOP" -> status("IDLE", ""","idleReason":"CANCELLED"""")
                }
            }
        } }
        val states = java.util.concurrent.LinkedBlockingQueue<MediaState>()
        val cast = CastMedia(Socket("127.0.0.1", server.localPort)) { states += it }
        val run = thread { cast.run("http://h/v.m3u8", "application/x-mpegURL", "T", true) }
        fun next() = states.poll(5, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(MediaState(MediaState.Status.PLAYING, 3.0, 60.0), next())
        cast.pause(); assertEquals(MediaState.Status.PAUSED, next()?.status)
        cast.stop(); assertEquals(MediaState.Status.ENDED, next()?.status)
        run.join(5_000); assertFalse(run.isAlive)
        val load = seen.first { it.getString("type") == "LOAD" }.getJSONObject("media")
        assertEquals("fmp4", load.getString("hlsSegmentFormat")); assertEquals(7, seen.first { it.getString("type") == "PAUSE" }.getInt("mediaSessionId"))
        cast.close()
    }

    @Test fun `MyAnimeList anmelden und Folgen eintragen`() {
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = web { x ->
            seen += "${x.requestMethod} ${x.requestURI.path} ${x.requestHeaders.getFirst("Authorization")} ${x.requestBody.reader().readText()}"
            x.say(200, when {
                x.requestURI.path.endsWith("token") -> """{"access_token":"A","refresh_token":"R","expires_in":3600}"""
                x.requestMethod == "PUT" -> "{}"
                else -> """{"data":[{"node":{"id":5,"title":"Sousou no Frieren","alternative_titles":{"en":"Frieren"},"num_episodes":28},"list_status":{"status":"watching","num_episodes_watched":27}}]}"""
            })
        }
        val url = "http://127.0.0.1:${server.address.port}"; val mal = MyAnimeList("ID", url, url)
        val verifier = MyAnimeList.secret(); assertTrue(verifier.length in 43..128); assertTrue(mal.page(verifier) == "$url/v1/oauth2/authorize?client_id=ID&code_challenge=$verifier&response_type=code")
        assertNull(mal.login("betterstreaming://mal?code=C", "")); assertNull(mal.login("betterstreaming://mal?error=access_denied", verifier))
        assertEquals(0, seen.size)
        val login = mal.login("betterstreaming://mal?code=C", verifier)!!
        assertTrue("code=C" in seen.last() && "code_verifier=$verifier" in seen.last())
        val anime = mal.watching(login).single(); assertEquals(Anime(5, "Frieren", null, 27, 28, "watching", setOf("Sousou no Frieren", "Frieren")), anime)
        assertEquals("completed", mal.watched(login, anime, 40).status)
        assertEquals("PUT /anime/5/my_list_status Bearer A num_watched_episodes=28&status=completed", seen.last())
        server.stop(0)
    }

    @Test fun `Crunchyroll-Staffeln sicher zuordnen`() {
        fun seen(series: String, title: String, number: Int, episode: Int, first: Int? = 1, played: String = "2026-12-01T20:00:00Z") = Seen("S", series, title, number, episode, played, first)
        fun anime(id: Int, name: String, total: Int, vararg names: String, start: String = "2020-01", kind: String = "tv") = Anime(id, name, null, 0, total, "", names.toSet(), start, kind)
        val one = anime(1, "Frieren: Beyond Journey's End", 28); val two = anime(2, "Frieren: Beyond Journey's End Season 2", 10, "Sousou no Frieren 2nd Season")
        val movie = anime(3, "Frieren: Beyond Journey's End", 1, kind = "movie"); val all = listOf(one, two, movie)
        val f = "Frieren: Beyond Journey's End"
        fun hit(s: Seen, list: List<Anime> = all) = CrunchyMatch.match(s, list)?.let { (a, e) -> CrunchyMatch.place(s, a, e, false, { emptyList() }) { if (it.id == 2) listOf(one) else emptyList() } }?.single()?.let { it.first.id to it.second }
        assertEquals(1 to 5, hit(seen(f, "$f (German Dub)", 1, 5)))
        assertEquals(2 to 3, hit(seen(f, "$f Season 2", 2, 3))); assertEquals(2 to 3, hit(seen(f, "Season 2", 2, 3)))
        assertEquals(2 to 3, hit(seen(f, "$f Season 2", 2, 31, first = 29)), "fortlaufend gezählt")
        assertEquals(2 to 3, hit(seen(f, "$f Season 2", 1, 31, first = 29)), "falsche Staffelnummer")
        // Unklar heißt: nachfragen.
        assertNull(hit(seen(f, f, 2, 3))); assertEquals(2 to 3, hit(seen(f, "$f Season 2", 2, 31, first = null))); assertNull(hit(seen(f, "$f Season 2", 2, 3, first = null), listOf(two.copy(id = 7)))); assertNull(hit(seen(f, "$f Season 3", 3, 1)))
        assertNull(hit(seen(f, "$f Season 2", 2, 11))); assertNull(hit(seen(f, f, 1, 5), listOf(one, one.copy(id = 9))))
        assertNull(hit(seen(f, "$f Season 2", 2, 3, played = "2026-12-01T20:00:00Z"), listOf(two.copy(start = "2027-01-09"))))
        assertEquals(2 to 3, hit(seen(f, "$f Season 2", 2, 3), listOf(two.copy(start = "2026"))))
        val long = anime(21, "One Piece", 0)
        assertEquals(21 to 900, hit(seen("One Piece", "Wano Kuni (892-1088)", 14, 900, first = 892), listOf(long)))
        assertNull(hit(seen("One Piece", "Egghead", 15, 3, first = 1), listOf(long))); assertNull(hit(seen("One Piece", "Egghead", 15, 3), listOf(long.copy(total = 28))))
        assertEquals("shingeki no kyojin season 3", CrunchyMatch.plain("Shingeki no Kyojin: 3rd Season")); assertEquals("pokemon", CrunchyMatch.plain("Pokémon"))
        assertEquals("One Piece: Egghead", seen("One Piece", "Egghead", 15, 3).label)
    }

    @Test fun `Crunchyroll-Verlauf lesen`() {
        fun row(season: String, episode: Int, watched: Boolean = true) = org.json.JSONObject().put("season", season).put("series", "A").put("title", "A").put("number", 1).put("episode", episode).put("watched", watched)
        val rows = org.json.JSONArray(listOf(row("G1", 4), row("G1", 6, false), row("G1", 5), row("G2", 0), row("x/../y", 3)))
        val seen = CrunchyMatch.read(rows, mapOf("G1" to 1)).single()
        assertEquals(5, seen.episode); assertEquals(1, seen.first)
        assertEquals(seen, CrunchyMatch.read(org.json.JSONArray(listOf(CrunchyMatch.write(seen))), mapOf("G1" to 1)).single())
    }

    @Test fun `Geteilte Staffeln laufen im naechsten Teil weiter`() {
        fun seen(episode: Int, played: String = "2026-12-01") = Seen("S", "86 EIGHTY-SIX", "86 EIGHTY-SIX", 1, episode, played, 1)
        val one = Anime(1, "86 Eighty-Six", null, 0, 11, "", setOf("86", "86 Eighty-Six"), "2021-04-11", "tv")
        val two = Anime(2, "86 Eighty-Six Part 2", null, 0, 12, "", setOf("86 Part 2", "86 Eighty-Six Part 2"), "2021-10-03", "tv")
        fun parts(episode: Int, vararg next: Anime, played: String = "2026-12-01") = CrunchyMatch.match(seen(episode), listOf(one, two))!!.let { (a, e) -> CrunchyMatch.parts(seen(episode, played), a, e) { if (it.id == 1) next.toList() else emptyList() } }?.map { it.first.id to it.second }
        assertEquals(listOf(1 to 11), parts(11, two)); assertEquals(listOf(1 to 11, 2 to 1), parts(12, two)); assertEquals(listOf(1 to 11, 2 to 12), parts(23, two))
        assertNull(parts(24, two)); assertNull(parts(12)); assertNull(parts(12, two, played = "2021-07-01"))
        // Eine echte neue Staffel, ein Film oder zwei Kandidaten: nachfragen.
        assertNull(parts(12, two.copy(name = "86 Season 2", names = setOf("86 2nd Season")))); assertNull(parts(12, two.copy(name = "86 Season 2 Part 1", names = emptySet())))
        assertNull(parts(12, two.copy(kind = "movie"))); assertNull(parts(12, two, two.copy(id = 3)))
        assertEquals(listOf(1 to 11, 2 to 3), parts(14, two.copy(name = "86 2nd Cour", names = emptySet(), total = 0)))
    }

    @Test fun `Ueber die ganze Serie durchgezaehlte Staffeln`() {
        val name = "That Time I Got Reincarnated as a Slime"
        fun anime(id: Int, title: String, total: Int, kind: String = "tv") = Anime(id, title, null, 0, total, "", emptySet(), "2018-10", kind)
        val one = anime(1, name, 24); val two = anime(2, "$name Season 2", 12); val part = anime(3, "$name Season 2 Part 2", 12); val three = anime(4, "$name Season 3", 24); val film = anime(5, "$name the Movie", 1, "movie")
        val next = { a: Anime -> when (a.id) { 1 -> listOf(two); 2 -> listOf(part); 3 -> listOf(film); else -> emptyList() } }
        val back = { a: Anime -> when (a.id) { 4 -> listOf(film); 5 -> listOf(part); 3 -> listOf(two); 2 -> listOf(one); else -> emptyList() } }
        fun hit(season: Int, episode: Int, first: Int?) = Seen("S", name, "Season $season", season, episode, "2026-12-01", first).let { s -> CrunchyMatch.match(s, listOf(one, two, part, three))?.let { (a, e) -> CrunchyMatch.place(s, a, e, false, next, back) } }?.map { it.first.id to it.second }
        for (first in listOf(24, 25, null)) { assertEquals(listOf(2 to 12, 3 to 12), hit(2, 48, first), "$first"); assertEquals(listOf(2 to 12, 3 to 1), hit(2, 37, first), "$first") }
        assertEquals(listOf(4 to 1), hit(3, 49, 49)); assertEquals(listOf(4 to 2), hit(3, 50, null)); assertNull(hit(2, 61, 25))
        // Mehrdeutig: Folge 30 gibt es nur durchgezählt, Folge 10 nur einzeln.
        assertEquals(listOf(2 to 6), hit(2, 30, null)); assertEquals(listOf(2 to 10), hit(2, 10, null))
        fun chosen(episode: Int) = CrunchyMatch.place(Seen("S", name, "Season 2", 2, 48, "2026-12-01", null), two, episode, true, next, back)?.map { it.first.id to it.second }
        assertEquals(listOf(2 to 12, 3 to 12), chosen(48)); assertEquals(listOf(2 to 12, 3 to 12), chosen(24)); assertNull(chosen(99))
        val spin = anime(9, "Kaiju No. 8: Narumi's Week at Work", 4, "special"); val s = Seen("K", "Kaiju No. 8", "Narumi's Week at Work", 1, 4, "2026-12-01", 1)
        assertEquals(9 to 4, CrunchyMatch.match(s, listOf(anime(8, "Kaiju No. 8", 12), spin))?.let { it.first.id to it.second })
    }

    @Test fun `Zerlegte Serie mit vielen Sprachfassungen ist ein Eintrag`() {
        val clover = Anime(1, "Black Clover", null, 151, 170, "watching", emptySet(), "2017-10-03", "tv")
        fun seen(id: String, title: String, episode: Int, first: Int?, number: Int = 1) = Seen(id, "Black Clover", title, number, episode, "2026-12-01", first)
        fun hit(s: Seen, a: Anime = clover) = CrunchyMatch.match(s, listOf(a))?.let { (x, e) -> CrunchyMatch.place(s, x, e, false, { emptyList() }, { emptyList() }) }?.single()?.second
        assertEquals("Black Clover", CrunchyMatch.query(seen("A", "Season 1 Part 2", 102, 52)))
        assertEquals(51, hit(seen("A", "Season 1 Part 1", 51, 1))); assertEquals(102, hit(seen("A", "Season 1 Part 2", 102, 52))); assertEquals(169, hit(seen("A", "Season 1 Part 4", 169, 155, 4)))
        // Zählt der Teil neu ab eins oder ist sein Anfang unbekannt, wird nicht geraten.
        assertNull(hit(seen("A", "Season 1 Part 2", 12, 1))); assertNull(hit(seen("A", "Season 1 Part 2", 102, null)))
        // Benannte Abschnitte eines beendeten Eintrags; eine echte zweite Staffel beginnt erst dahinter.
        assertEquals(120, hit(seen("A", "Spade Kingdom", 120, 103, 3))); assertNull(hit(seen("A", "Season 2", 180, 171, 2))); assertNull(hit(seen("A", "Neue Welt", 3, 1, 2)))
        val merged = CrunchyMatch.merge(listOf(seen("A", "Season 1 Part 2", 102, null), seen("B", "Season 1 Part 2 (German Dub)", 101, 52), seen("C", "Season 1 Part 1", 50, 1)))
        assertEquals(listOf("A" to 102, "C" to 50), merged.map { it.season to it.episode }); assertEquals(52, merged.first().first)
    }

    @Test fun `MyAnimeList bremst, Abfragen warten und Eintraege gehen nur einmal raus`() {
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>()); var busy = 2
        val server = web { x -> seen += x.requestMethod; if (busy-- > 0) x.say(429, "") else x.say(200, """{"data":[]}""") }
        val url = "http://127.0.0.1:${server.address.port}"; val mal = MyAnimeList("ID", url, url, listOf(1, 1)); val login = MalLogin("A", "R", 0)
        assertTrue(mal.watching(login).isEmpty()); assertEquals(listOf("GET", "GET", "GET"), seen)
        busy = 1; org.junit.jupiter.api.Assertions.assertThrows(LoungeException::class.java) { mal.watched(login, Anime(1, "A", null, 0, 5, ""), 2) }; assertEquals(4, seen.size)
        server.stop(0)
    }

    @Test fun `Weiterleitungen nur auf demselben Server, Schluessel bleibt dort`() {
        val foreign = java.util.Collections.synchronizedList(mutableListOf<String?>()); val other = web { x -> foreign += x.requestHeaders.getFirst("Authorization"); x.say(200, "{}") }
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = web { x ->
            val path = x.requestURI.path; seen += path + " " + x.requestHeaders.getFirst("Cookie")
            fun to(where: String) { x.responseHeaders.add("Location", where); x.responseHeaders.add("Set-Cookie", "k=1; Path=/"); x.say(307, "") }
            when {
                path == "/anime" && x.requestHeaders.getFirst("Cookie") == null -> to(x.requestURI.toString())
                path == "/anime" -> x.say(200, """{"data":[]}""")
                path == "/anime/5" -> to("http://127.0.0.1:${other.address.port}/login")
                else -> to("/kreis")
            }
        }
        val url = "http://127.0.0.1:${server.address.port}"; val mal = MyAnimeList("ID", url, url, listOf(1)); val login = MalLogin("A", "R", 0)
        assertTrue(mal.search(login, "x").isEmpty()); assertEquals(listOf("/anime null", "/anime k=1"), seen)
        val e = runCatching { mal.find(login, 5) }.exceptionOrNull() as LoungeException; assertEquals(307, e.httpStatus); assertTrue("Ziel 127.0.0.1/login" in e.message!!); assertTrue(foreign.isEmpty())
        seen.clear(); assertTrue(runCatching { mal.find(login, 6) }.isFailure); assertEquals(8, seen.size)
        server.stop(0); other.stop(0)
    }

    @Test fun `Auf dem neuesten Stand`() {
        val day = java.time.LocalDate.of(2026, 12, 29)
        fun at(watched: Int, total: Int, airing: Boolean = false, start: String = "2026-12-08") = Anime(1, "A", null, watched, total, "watching", start = start, airing = airing).upToDate(day)
        assertTrue(at(12, 12)); assertFalse(at(11, 12)); assertFalse(at(3, 0))
        // Vierte Folge lief heute.
        assertFalse(at(3, 12, true)); assertTrue(at(4, 12, true)); assertTrue(at(4, 0, true)); assertFalse(at(4, 12, true, "2026-12")); assertFalse(at(0, 12, true, "2027-01-05"))
    }

    @Test fun `IMDb-Link trifft den Titel, sonst die Suche`() {
        fun parse(ids: String, score: String = "8.9") = TitleSearch().parse("""{"data":{"popularTitles":{"edges":[{"node":{"id":"a","objectType":"SHOW","content":{"title":"A & B","originalReleaseYear":2023,"scoring":{"imdbScore":$score}$ids},"offers":[]}}]}}}""").single().imdb
        assertEquals("https://www.imdb.com/title/tt22248376/", parse(""","externalIds":{"imdbId":"tt22248376"}"""))
        assertEquals("https://www.imdb.com/title/tt22248376/", parse(""","externalIds":{"imdbId":"tt22248376"}""", "null"))
        for (bad in listOf("", ""","externalIds":{"imdbId":null}""", ""","externalIds":{"imdbId":"../boese"}""")) assertEquals("https://www.imdb.com/find/?q=A+%26+B+2023", parse(bad))
        assertNull(parse("", "null"))
    }

    @Test fun `Pausiert nach 60 Tagen, Verlauf schlaegt Eintragsdatum`() {
        val day = java.time.LocalDate.of(2026, 12, 29); val a = Anime(1, "Slime Season 2", null, 3, 12, "watching", touched = "2026-12-29T10:00:00+00:00")
        fun row(series: String, played: String) = org.json.JSONObject().put("series", series).put("played", played).put("watched", false)
        val played = CrunchyMatch.played(org.json.JSONArray(listOf(row("Slime", "2026-01-05T10:00:00Z"), row("Slime", "2026-03-01T10:00:00Z"), row("Sli", "2026-12-28T10:00:00Z"), row("", "2026-12-28T10:00:00Z"))))
        assertEquals("2026-03-01T10:00:00Z", CrunchyMatch.last(a, played)); assertNull(CrunchyMatch.last(a.copy(name = "Andere"), played))
        assertTrue(a.paused("2026-03-01T10:00:00Z", day)); assertFalse(a.paused(null, day)); assertFalse(a.paused("2026-10-30", day)); assertTrue(a.paused("2026-10-29", day)); assertFalse(a.copy(touched = "").paused(null, day))
    }

    @Test fun `Beginn und Ende je Teil`() {
        fun a(id: Int, total: Int) = Anime(id, "A$id", null, 0, total, "")
        val days = (1..23).associateWith { "2026-01-%02d".format(it) }; val seen = Seen("G", "A", "A", 1, 23, "2026-01-23T10:00:00Z", 1, days)
        assertEquals(listOf("2026-01-01" to "2026-01-11", "2026-01-12" to "2026-01-23"), CrunchyMatch.dates(seen, listOf(a(1, 11) to 11, a(2, 12) to 12)))
        // Mitten in der Staffel, ohne erste Folge im Verlauf, und später neu begonnen.
        assertEquals(listOf("2026-01-01" to null), CrunchyMatch.dates(seen.copy(episode = 5), listOf(a(1, 11) to 5)))
        assertEquals(listOf("2026-01-02" to "2026-01-23"), CrunchyMatch.dates(seen.copy(days = days - 1), listOf(a(1, 23) to 23)))
        assertEquals(listOf("2026-01-02" to "2026-01-23"), CrunchyMatch.dates(seen.copy(days = days + (1 to "2026-06-01")), listOf(a(1, 23) to 23)))
        assertEquals(seen, CrunchyMatch.read(org.json.JSONArray(listOf(CrunchyMatch.write(seen))), mapOf("G" to 1)).single())
        assertEquals("2026-01-02", CrunchyMatch.merge(listOf(seen.copy(days = mapOf(1 to "2026-05-01")), seen.copy(season = "H", days = mapOf(1 to "2026-01-02")))).single().days[1])
    }

    @Test fun `Fehlen die ersten 700 Folgen, zaehlt die 701, bis der alte Account sie nachliefert`() {
        val piece = Anime(21, "One Piece", null, 0, 0, "watching")
        fun row(episode: Int, played: String) = org.json.JSONObject().put("season", "OP").put("series", "One Piece").put("title", "One Piece").put("number", 1).put("episode", episode).put("played", played).put("watched", true)
        fun begun(vararg rows: org.json.JSONObject) = CrunchyMatch.read(org.json.JSONArray(rows.toList()), mapOf("OP" to 1)).single().let { CrunchyMatch.dates(it, listOf(piece to it.episode)).single() }
        assertEquals("2024-06-01" to null, begun(row(703, "2024-06-03T12:00:00Z"), row(702, "2024-06-02T12:00:00Z"), row(701, "2024-06-01T12:00:00Z")))
        assertEquals("2019-01-10" to null, begun(row(700, "2021-09-09T12:00:00Z"), row(2, "2019-01-11T12:00:00Z"), row(1, "2019-01-10T12:00:00Z")))
    }

    @Test fun `App am Handy ist die echte, kein Spiel des Anbieters`() {
        val phone = mapOf("com.netflix.NGP.Dash" to "Dash", "com.netflix.mediaclient" to "Netflix", "com.crunchyroll.gv.game" to "Spiel", "com.crunchyroll.crunchyroid" to "Crunchyroll", "com.disney.disneyplus" to "Disney+", "com.x" to "Twitch")
        assertEquals(listOf("com.crunchyroll.crunchyroid", "com.netflix.mediaclient", "com.disney.disneyplus", null, null), Service.entries.map { it.phoneApp(phone) })
        assertNull(Service.NETFLIX.phoneApp(phone - "com.netflix.mediaclient")); assertNull(Service.CRUNCHYROLL.phoneApp(phone - "com.crunchyroll.crunchyroid"))
    }

    @Test fun `Weiterschauen von Crunchyroll`() {
        val rows = org.json.JSONArray("""[{"id":"G1","series":"Alpha","seriesId":"S1","episode":"5","title":"Der Turm","image":"https://b/x.png","at":300,"of":1200,"done":false},
            {"id":"G2","series":"Beta","seriesId":"S2","episode":"1","title":"Anfang","image":"http://b/x.png","at":0,"of":1200,"done":false},
            {"id":"G3","series":"Fertig","seriesId":"S3","episode":"12","title":"Ende","at":1200,"of":1200,"done":true},{"id":"../x","series":"Böse"}]""")
        val (a, b) = Resume.crunchyroll(rows).also { assertEquals(2, it.size) }
        assertEquals(Resume(Service.CRUNCHYROLL, "Alpha", "Folge 5: Der Turm", "https://b/x.png", 0.25f, "https://www.crunchyroll.com/watch/G1", "https://www.crunchyroll.com/series/S1"), a)
        assertNull(b.image); assertNull(b.progress)
    }

    @Test fun `Weiterschauen von Netflix`() {
        val rows = org.json.JSONArray("""[{"id":"11","series":"1","seriesTitle":"Dark","season":"Staffel 1","episode":"Lügen","at":600,"of":3000},{"id":"10","series":"1","seriesTitle":"Dark","at":3000,"of":3000},
            {"id":"21","series":"2","seriesTitle":"Wednesday","season":"Staffel 2","episode":"Drei","at":2950,"of":3000},{"id":"30","series":"","title":"Film fertig","at":5900,"of":6000},{"id":"31","series":"","title":"Film offen","at":600,"of":6000}]""")
        val all = Resume.netflix(rows, org.json.JSONObject("""{"1":"https://b/1.jpg"}"""))
        assertEquals(listOf("Dark", "Wednesday", "Film offen"), all.map { it.title })
        assertEquals(listOf("watch/11", "watch/2", "watch/31"), all.map { it.url.removePrefix("https://www.netflix.com/") }); assertEquals(listOf("title/1", "title/2", "title/31"), all.map { it.page.removePrefix("https://www.netflix.com/") })
        assertEquals("Staffel 1: Lügen", all[0].line); assertEquals("Nächste Folge nach Staffel 2: Drei", all[1].line); assertNull(all[1].progress); assertEquals("https://b/1.jpg", all[0].image)
    }

    @Test fun `Haengende Abfrage bei MyAnimeList wird wiederholt und heisst danach nicht erreichbar`() {
        val server = java.net.ServerSocket(0); val asked = java.util.Collections.synchronizedList(mutableListOf<String>()); val silent = java.util.concurrent.atomic.AtomicInteger(1); val held = mutableListOf<java.net.Socket>()
        val answer = """{"id":1,"title":"Alpha"}"""
        kotlin.concurrent.thread(isDaemon = true) { runCatching { while (true) { val c = server.accept(); asked += c.getInputStream().bufferedReader().readLine().substringBefore(' ')
            if (silent.getAndDecrement() > 0) held += c else c.use { it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${answer.length}\r\nConnection: close\r\n\r\n$answer".toByteArray()) } } } }
        val url = "http://127.0.0.1:${server.localPort}"; val mal = MyAnimeList("C", url, url, listOf(1, 1), patience = 300); val login = MalLogin("A", "R", Long.MAX_VALUE)
        assertEquals("Alpha", mal.find(login, 1).name); assertEquals(2, asked.size)
        silent.set(1); mal.watched(login, Anime(1, "Alpha", null, 0, 12, ""), 3); assertEquals(listOf("PUT", "PUT"), asked.drop(2))
        silent.set(99); assertEquals(408, assertFailsWith<LoungeException> { mal.find(login, 1) }.httpStatus)
        // Anmelden nie doppelt.
        asked.clear(); assertFailsWith<LoungeException> { mal.renew(login) }; assertEquals(listOf("POST"), asked.toList()); server.close(); held.forEach { it.close() }
    }

    @Test fun `Netflix ohne Stelle heisst fertig, genaue Angaben gelten`() {
        val rows = org.json.JSONArray("""[{"id":"5","series":"x5","seriesTitle":"Edge","episode":"Dance","at":0,"of":0},{"id":"6","series":"","title":"Ma","at":0,"of":0},{"id":"7","series":"70","seriesTitle":"Neu","season":"Staffel 1","episode":"Folge 3: C","at":0,"of":1500,"exact":true}]""")
        val all = Resume.netflix(rows, org.json.JSONObject())
        assertEquals(listOf("Edge" to "Zuletzt: Dance", "Neu" to "Staffel 1: Folge 3: C"), all.map { it.title to it.line }); assertEquals("https://www.netflix.com/watch/7", all[1].url); assertEquals("https://www.netflix.com/title/5", all[0].page)
    }
}
