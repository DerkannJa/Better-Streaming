package betterstreaming.app

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.onFirst
import okio.buffer
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasClickAction
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.core.app.ApplicationProvider
import betterstreaming.core.Elsewhere
import betterstreaming.core.Episode
import betterstreaming.core.PlayerState
import betterstreaming.core.Service
import betterstreaming.core.Title
import betterstreaming.core.YouTubeLink
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.compose.runtime.mutableStateOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StartTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun `Hauptbildschirm startet und bietet Fernsehersuche`() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithContentDescription("Gerät wählen").assertIsDisplayed()
        }
    }

    @Test fun `Multishare und Dienste sind erreichbar`() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithText("Filme & Serien").performClick(); compose.onNodeWithTag("titel").performScrollToNode(hasText("App am Fernseher öffnen"))
            compose.onNodeWithText("MagentaTV").assertExists(); compose.onNodeWithContentDescription("Gerät wählen").performClick()
            compose.onNodeWithText("Auf mehreren Geräten").performClick()
            compose.onNodeWithText("Dieses Handy").assertExists()
            compose.onNodeWithText("Erst einen Fernseher ankreuzen").assertExists()
            compose.onNodeWithText("Fertig, 0 Geräte").assertExists()
        }
    }

    @Test fun `Teilen ohne Fernseher fragt nach dem Geraet`() {
        val share = Intent(app, ShareActivity::class.java).setAction(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_TEXT, "https://youtu.be/dQw4w9WgXcQ?si=x")
        ActivityScenario.launch<ShareActivity>(share).use {
            compose.onNodeWithText("Koppeln").assertExists()
        }
    }

    @Test fun `Nachfrage nur wenn schon etwas laeuft`() {
        val link = YouTubeLink("dQw4w9WgXcQ", null, 0)
        val a = Tv("A", Tv.Kind.CODE); val b = Tv("B", Tv.Kind.CODE)
        // Bei Multishare reicht ein Gerät, auf dem schon etwas läuft.
        val group = RemoteUi(selected = listOf(a, b), links = mapOf(a.key to LinkState(), b.key to LinkState(PlayerState("aaaaaaaaaaa", PlayerState.Status.PAUSED))))
        assertEquals("aaaaaaaaaaa", group.player.videoId)
        assertFalse(RemoteUi().askFirst(link))
        assertTrue(group.askFirst(link))
        assertEquals("1:02:03", clock(3723.0))
    }

    @Test fun `Geraete sind unterscheidbar benannt`() {
        assertEquals("LG-Fernseher", Tv("TV", Tv.Kind.DIAL, type = "LG-Fernseher").title)
        assertEquals("Stick", Tv("Stick", Tv.Kind.DIAL, type = "Fire TV").title)
        assertEquals("Wohnzimmer", Tv("TV", Tv.Kind.DIAL, type = "LG-Fernseher", alias = "Wohnzimmer").title)
    }

    @Test fun `Handy macht nur zusammen mit einem Fernseher mit`() {
        val remote = TvRemote(app)
        remote.usePhone(true)
        assertFalse(remote.ui.value.withPhone)
        val tv = Tv("A", Tv.Kind.DIAL, "http://127.0.0.1:1/apps/YouTube")
        remote.select(listOf(tv))
        remote.usePhone(true)
        assertEquals("A + Handy", remote.ui.value.names)
        remote.select(emptyList())
        assertFalse(remote.ui.value.withPhone)
        // Nach einem Neustart spielt das Handy nie ungefragt mit.
        remote.select(listOf(tv)); remote.usePhone(true)
        assertFalse(TvRemote(app).ui.value.withPhone)
    }

    @Test fun `Leiste klappt auf und zu`() {
        val tv = Tv("Wohnzimmer", Tv.Kind.DIAL, type = "Fire TV")
        val ui = RemoteUi(tvs = listOf(tv), selected = listOf(tv), withPhone = true, links = mapOf(tv.key to LinkState(PlayerState("aaaaaaaaaaa", PlayerState.Status.PAUSED, 83.0, 600.0))))
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { Player(ui, TvRemote(app)) } } }
            compose.onNodeWithText("Wohnzimmer + Handy").assertIsDisplayed()
            compose.onNodeWithContentDescription("10 Sekunden vor").assertDoesNotExist()
            compose.onNodeWithText("Wohnzimmer + Handy").performClick()
            compose.onNodeWithContentDescription("10 Sekunden vor").assertIsDisplayed()
        }
    }

    @Test fun `Stand des Handyvideos aus der Seite`() {
        val state = TubeState.parse("""player:{"url":"https://m.youtube.com/watch?v=aqz-KE-bpKQ&t=5s","time":83.7,"paused":false,"top":48,"bottom":279.75}""")!!
        assertEquals("aqz-KE-bpKQ", state.link()?.videoId); assertEquals(83, state.link()?.startSeconds)
        assertNull(TubeState.parse("""player:{"url":"","time":0,"paused":true,"top":0,"bottom":0}""")); assertNull(TubeState.parse("player:x"))
        assertEquals("https://m.youtube.com/watch?v=aqz-KE-bpKQ&t=83s", watchUrl(state.link()!!))
    }

    @Test fun `YouTube-Links aus anderen Apps`() {
        for (u in listOf("https://youtu.be/aqz-KE-bpKQ", "https://www.youtube.com/watch?v=aqz-KE-bpKQ", "http://m.youtube.com/@Kanal")) {
            assertTrue(u, YouTubeLinks.ours(u))
            val found = app.packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(u)).addCategory(Intent.CATEGORY_BROWSABLE), 0)
            assertTrue(u, found.any { it.activityInfo.name == MainActivity::class.java.name })
        }
        assertFalse(YouTubeLinks.ours("betterstreaming://mal?code=1")); assertFalse(YouTubeLinks.ours("https://youtube.com.example.com/")); assertFalse(YouTubeLinks.ours(null))
        assertEquals("https://m.youtube.com/@Kanal", YouTubeLinks.mobile("https://www.youtube.com/@Kanal"))
    }

    @Test fun `Werbeblocker laesst nur angetippte Links hinaus`() {
        val hosts = betterstreaming.core.AdHosts.read(listOf("# Liste\nads.example\nzaehler.beispiel.de\n".reader().buffered()))
        val leaving = Leaving { hosts.blocks(android.net.Uri.parse(it).host) }
        val page = "https://www.serien.example.org/a"
        leaving.opened(0)
        assertTrue("Kurzlink", leaving.allowed(page, "https://ziel.de/", byItself = true, 1_000))
        assertFalse("Werbung auch dann nicht", leaving.allowed(page, "https://x.ads.example/", byItself = true, 1_000))
        assertFalse("später von selbst", leaving.allowed(page, "https://fremd.de/", byItself = true, 60_000))
        assertFalse("Tipp ohne sichtbaren Link", leaving.allowed(page, "https://fremd.de/", byItself = false, 60_000))
        assertTrue("dieselbe Seite", leaving.allowed(page, "https://video.example.org/b", byItself = false, 60_000))
        assertTrue("und deren Weiterleitung", leaving.allowed(page, "https://voe.example/e/1", byItself = true, 60_500))
        assertTrue("Anmeldung", leaving.allowed(page, "https://accounts.google.com/x", byItself = false, 60_000))
        leaving.tapped("https://ziel.de/b", 60_000)
        assertTrue(leaving.allowed(page, "https://ziel.de/b", byItself = false, 60_200)); assertFalse(leaving.allowed(page, "https://anders.de/", byItself = false, 60_300))
        val ads = AdBlock(app)
        ads.setActive(page, false); assertFalse(AdBlock(app).active("https://example.org/")); ads.setActive(page, true); assertTrue(ads.active(page))
    }

    @Test fun `Ausgeblendetes Geraet taucht nirgends mehr auf`() {
        val box = Tv("Magenta", Tv.Kind.DIAL, "http://127.0.0.1:1/YouTube"); val tv = Tv("TV", Tv.Kind.DIAL, "http://127.0.0.1:2/YouTube")
        app.getSharedPreferences("streaming", Context.MODE_PRIVATE).edit().putString("tvs", """[{"n":"Magenta","k":"DIAL","a":"${box.address}","s":""},{"n":"TV","k":"DIAL","a":"${tv.address}","s":""}]""").commit()
        val remote = TvRemote(app)
        remote.select(listOf(box)); remote.setHidden(box, true)
        val ui = TvRemote(app).ui.value
        assertEquals(listOf(tv.key), (ui.active + ui.inactive).map { it.key }); assertFalse(box.key in ui.standard); assertTrue(remote.ui.value.selected.isEmpty())
        assertTrue(ui.copy(standard = setOf(box.key), on = mapOf(box.key to true)).automatic.isEmpty())
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { val now = remote.ui.collectAsStateWithLifecycle().value; TvPicker(now, remote) {} } } }
            compose.onNodeWithText("Magenta").assertDoesNotExist()
            compose.onNodeWithText("Ausgeblendet: 1").performScrollTo().performClick(); compose.onNodeWithText("Einblenden").performScrollTo().performClick()
            compose.waitForIdle(); assertTrue(remote.ui.value.hidden.isEmpty())
        }
    }

    @Test fun `Crunchyroll bekommt am Handy seinen eigenen Link`() {
        assertEquals("crunchyroll://episode/GABC1", betterstreaming.core.crunchyrollLink("https://www.crunchyroll.com/de/watch/GABC1/titel"))
        assertEquals("crunchyroll://series/GXYZ", betterstreaming.core.crunchyrollLink("https://www.crunchyroll.com/series/GXYZ"))
        assertNull(betterstreaming.core.crunchyrollLink("https://www.crunchyroll.com/history"))
        val pm = shadowOf(app.packageManager); val cr = "com.crunchyroll.crunchyroid"; val url = "https://www.crunchyroll.com/watch/GABC1"
        val name = android.content.ComponentName(cr, "$cr.Main"); pm.addActivityIfNotPresent(name)
        pm.addIntentFilterForActivity(name, android.content.IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        fun accept(scheme: String) = pm.addIntentFilterForActivity(name, android.content.IntentFilter(Intent.ACTION_VIEW).apply { addCategory(Intent.CATEGORY_DEFAULT); addCategory(Intent.CATEGORY_BROWSABLE); addDataScheme(scheme) })
        fun started() = shadowOf(app as android.app.Application).nextStartedActivity
        accept("crunchyroll"); accept("https")
        assertEquals(listOf("episode", "watch", "web"), PhoneApps.Crunchyroll.ways(app, cr, url).map { it.first })
        assertTrue(PhoneApps.open(app, PhoneLink(Service.CRUNCHYROLL, url)))
        val one = started(); assertTrue(one.dataString!!.startsWith("crunchyroll://episode/GABC1?bs=")); assertEquals(cr, one.`package`)
        assertEquals("darf die App nicht neu beginnen", 0, one.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK)
        PhoneApps.open(app, PhoneLink(Service.CRUNCHYROLL, url)); assertFalse("gleicher Link käme nicht an", one.filterEquals(started()))
        // Eine Meldung beim ersten Start, danach keine mehr, auch nicht beim Tippen auf die Meldung.
        val notes = shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        shadowOf(app as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        fun later() = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
        app.getSharedPreferences("crunchyweg", 0).edit().clear().commit()
        PhoneApps.open(app, PhoneLink(Service.CRUNCHYROLL, url)); later(); assertEquals(1, notes.size()); started()
        PhoneApps.Crunchyroll.again(app, url, "episode"); later(); assertEquals(0, notes.size()); started()
        PhoneApps.open(app, PhoneLink(Service.CRUNCHYROLL, url)); later(); assertEquals(0, notes.size()); started()
        // „Anderer Weg“ gilt ab dann.
        PhoneApps.Crunchyroll.again(app, url, "web"); assertTrue(started().dataString!!.startsWith("$url?bs="))
        PhoneApps.open(app, PhoneLink(Service.CRUNCHYROLL, url)); assertTrue(started().dataString!!.startsWith("$url?bs="))
    }

    @Test fun `Profil am Handy wird gewaehlt und die Folge danach noch einmal geschickt`() {
        fun run(end: Int, choosing: (Int, Int, Int) -> Boolean?): List<ProfileWait.Do> {
            val wait = ProfileWait(0); val done = mutableListOf<ProfileWait.Do>()
            for (t in 0..end step 500) { val d = wait.step(t.toLong(), choosing(t, done.count { it == ProfileWait.Do.TAP }, done.count { it == ProfileWait.Do.SEND })); if (d != ProfileWait.Do.NOTHING) done += d; if (d == ProfileWait.Do.END) break }
            return done
        }
        val (tap, send, end) = listOf(ProfileWait.Do.TAP, ProfileWait.Do.SEND, ProfileWait.Do.END)
        assertEquals("Profil war schon offen", listOf(end), run(70_000) { _, _, _ -> false })
        assertEquals("Auswahl, Tipp, Folge", listOf(tap, send, end), run(70_000) { t, taps, _ -> if (t < 3_000) null else taps == 0 })
        assertEquals("fragt nach dem Link noch einmal", listOf(tap, send, tap, send, end), run(70_000) { _, taps, sent -> taps <= sent && sent < 2 })
        assertEquals("Tipp wirkt nicht: höchstens drei", listOf(tap, tap, tap, end), run(70_000) { _, _, _ -> true })
        assertEquals("App verlassen", listOf(end), run(70_000) { _, _, _ -> null })
        assertTrue(ProfileHelper.matches(" luka ", "Luka")); assertFalse(ProfileHelper.matches("Luka empfiehlt", "Luka")); assertFalse(ProfileHelper.matches("", ""))
        assertTrue(ProfileHelper.asks("Wer schaut gerade?")); assertTrue(ProfileHelper.asks("Who’s Watching?")); assertFalse(ProfileHelper.asks("Weiterschauen"))
        // Maße aus Lukas Screenshot der Profilauswahl (903 breit).
        fun r(l: Int, t: Int, right: Int, b: Int) = android.graphics.Rect(l, t, right, b)
        val spots = listOf(r(0, 0, 903, 2000), r(118, 638, 373, 893), r(517, 638, 772, 893), r(318, 1080, 573, 1335), r(53, 1716, 850, 1802))
        assertEquals("Luka", 1, ProfileHelper.nearest(r(207, 920, 297, 960), spots, 903)); assertEquals("Lisa", 2, ProfileHelper.nearest(r(612, 920, 688, 960), spots, 903))
        assertEquals("nie Verwalten", -1, ProfileHelper.nearest(r(207, 920, 297, 960), listOf(spots[0], spots[4]), 903))
        assertTrue(ProfileHelper.asks("Wer möchte Crunchyroll nutzen?")); assertTrue(ProfileHelper.has("Profil Luka, Bild", "luka")); assertFalse(ProfileHelper.has("Lukas", "Luka"))
        assertNull(ProfileHelper.problem(app)); ProfileHelper.name(app, "Luka"); assertTrue(ProfileHelper.problem(app)!!.startsWith("Profilwahl ist aus"))
        assertFalse("nicht eingerichtet", ProfileHelper.follow("https://a.b")); assertFalse(ProfileHelper.on(app))
        val info = app.packageManager.getServiceInfo(android.content.ComponentName(app, ProfileHelper::class.java), 0)
        assertEquals(android.Manifest.permission.BIND_ACCESSIBILITY_SERVICE, info.permission)
    }

    @Test fun `Teilstuecke eines Streams zaehlen nicht als Video`() {
        fun v(u: String) = betterstreaming.core.WebVideo(u, "https://x.com/a/status/1", "t")
        val hls = "https://video.twimg.com/amplify_video/1234567890123456/pl/a.m3u8"; val piece = "https://video.twimg.com/amplify_video/1234567890123456/vid/avc1/0/0/x.mp4"
        val finds = Finds({ if ("klein" in it.url) 826 else if ("/vid/" in it.url) 900_000 else 50_000_000 }) { emptyList() }
        finds.add(v(hls)); finds.add(v(piece)); assertEquals(listOf(hls), finds.videos.value.map { it.url })
        finds.clear(); finds.add(v(piece)); finds.add(v(hls)); assertEquals(listOf(hls), finds.videos.value.map { it.url })
        finds.add(v("https://b.c/klein.mp4")); assertEquals(1, finds.videos.value.size)
        val film = "https://video.twimg.com/film.mp4"; finds.add(v(film)); assertEquals("ein ganzer Film bleibt", listOf(film, hls), finds.videos.value.map { it.url }); finds.clear(); finds.add(v(hls))
        val gif = "https://video.twimg.com/tweet_video/G.mp4"; finds.add(v(gif), element = true); assertEquals(listOf(gif, hls), finds.videos.value.map { it.url })
        val other = "https://video.twimg.com/amplify_video/9999999999999999/pl/b.m3u8"; finds.add(v(other))
        finds.prefer("https://pbs.twimg.com/amplify_video_thumb/1234567890123456/img/p.jpg"); assertEquals(hls, finds.videos.value.first().url)
    }

    @Test fun `Eigene Seiten in der Schnellauswahl`() {
        val marks = Bookmarks(app); assertEquals(SITES.size, marks.all.size)
        val mine = Bookmark("Anime", "https://a.b/"); marks.save(Bookmark("", ""), mine); assertEquals(mine, Bookmarks(app).all.last())
        marks.save(mine, mine.copy(name = "Serien")); assertEquals(SITES.size + 1, marks.all.size); assertEquals("Serien", marks.all.last().name)
        marks.save(Bookmark("", ""), Bookmark("Doppelt", mine.url)); assertEquals(SITES.size + 1, marks.all.size)
        marks.remove(marks.all.last()); marks.remove(marks.all.first()); assertEquals("X", Bookmarks(app).all.first().name)
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { BookmarkDialog(Bookmark("", ""), marks) {} } } }
            compose.onNodeWithText("Speichern").assertIsNotEnabled()
            compose.onNodeWithText("Name").performTextInput("Test"); compose.onNodeWithText("Adresse").performTextInput("test.de"); compose.onNodeWithText("Speichern").performClick()
            compose.waitForIdle(); assertEquals(Bookmark("Test", "https://test.de"), marks.all.last())
        }
    }

    /** Aufgebaut wie bei X: Übersicht, Bild und Ton getrennt, Teilstücke mit eigenem Anfang. */
    @Test fun `Handy-Player liest einen Stream ueber die Weitergabe`() {
        val dir = java.io.File(javaClass.getResource("/stream/master.m3u8")!!.toURI()).parentFile
        val server = java.net.ServerSocket(0)
        kotlin.concurrent.thread(isDaemon = true) { while (!server.isClosed) runCatching { val c = server.accept(); kotlin.concurrent.thread(isDaemon = true) { c.use {
            val name = it.getInputStream().bufferedReader().readLine().split(' ')[1].substringAfterLast('/'); val body = java.io.File(dir, name).readBytes()
            it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
        } } } }
        betterstreaming.core.Relay({ _, _ -> emptyMap() }) { true }.use { relay ->
            fun open(name: String): String {
                val video = betterstreaming.core.WebVideo("http://127.0.0.1:${server.localPort}/$name", "https://x.com/", "t")
                val player = androidx.media3.exoplayer.ExoPlayer.Builder(app).build()
                var end = ""
                player.addListener(object : androidx.media3.common.Player.Listener {
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) { end = error.errorCodeName }
                    override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) { if (player.duration > 0) end = "${player.duration / 1000}s" }
                })
                player.setMediaItem(phoneItem(video, relay.address(video, "127.0.0.1"))); player.prepare()
                val stop = System.currentTimeMillis() + 10_000
                while (end.isEmpty() && System.currentTimeMillis() < stop) { shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(20) }
                player.release(); return end
            }
            assertEquals("6s", open("master.m3u8"))
            // So scheiterte 0.3.51 bei X: Der bloße Anfang ist kein Video, deshalb sortiert Finds ihn aus.
            assertEquals("ERROR_CODE_PARSING_CONTAINER_MALFORMED", open("init0.mp4"))
        }
        server.close()
    }

    @Test fun `Update installiert sich nur wenn es nicht stoert`() {
        val open = Updates.Trigger.OPEN; val back = Updates.Trigger.BACKGROUND; val manual = Updates.Trigger.MANUAL
        assertFalse(Updates.installNow(open, visible = true, allowed = true, asked = false))
        assertTrue(Updates.installNow(back, visible = false, allowed = true, asked = false))
        assertFalse(Updates.installNow(back, visible = true, allowed = true, asked = false))
        assertFalse(Updates.installNow(back, visible = false, allowed = true, asked = true))
        assertTrue(Updates.installNow(manual, visible = true, allowed = true, asked = true))
        assertFalse(Updates.installNow(manual, visible = true, allowed = false, asked = false))
    }

    @Test fun `Rueckfrage bei geschlossener App geht nicht verloren`() {
        shadowOf(app as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Updates.visible = false
        Updates.confirm(app, 9, null)
        assertEquals(UpdateUi.Step.READY, Updates.ui.value.step)
        val note = shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).allNotifications.single()
        assertEquals("Update 0.3.9 ist bereit", note.extras.getString("android.title"))
        assertEquals(Updates.INSTALL, shadowOf(note.contentIntent).savedIntent.action)
        Updates.failed(9, 4, "Test")
        assertEquals("Installation fehlgeschlagen (4): Test", Updates.ui.value.text)
    }

    @Test fun `Leiste meldet Update und Knopf startet es`() {
        var pressed = 0
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { UpdateBar(UpdateUi(UpdateUi.Step.READY, 9)) { pressed++ } } } }
            compose.onNodeWithText("Version 0.3.9 ist bereit").assertIsDisplayed()
            compose.onNodeWithText("Aktualisieren").performClick()
            compose.runOnIdle { assertEquals(1, pressed) }
        }
    }

    @Test fun `Suche von Hand steht in den Einstellungen`() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithContentDescription("Gerät wählen").performClick()
            compose.onNodeWithText("Einstellungen").performScrollTo().performClick(); compose.onNodeWithText("Nach Updates suchen").assertExists(); compose.onNodeWithText("Abspielen auf").assertDoesNotExist()
        }
    }

    @Test fun `Handyvideo als Fenster laesst sich vergroessern und schliessen`() {
        val said = mutableListOf<String>()
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme {
                var small by remember { mutableStateOf(true) }
                PhoneTube(YouTubeLink("aqz-KE-bpKQ", null, 0), 1, small, { small = it; said += "klein $it" }, RemoteUi(phone = true), {}, {}, {}, {}, { said += "zu" })
            } } }
            compose.onNodeWithContentDescription("Video schließen").performClick(); compose.waitForIdle()
            assertEquals(listOf("zu"), said)
            compose.onNode(hasClickAction() and hasAnyChild(hasContentDescription("Video schließen"))).performTouchInput { click(androidx.compose.ui.geometry.Offset(20f, 20f)) }
            compose.waitForIdle(); assertEquals("klein false", said.last())
            compose.onNodeWithContentDescription("Video schließen").assertDoesNotExist()
            s.onActivity { it.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle(); assertEquals("klein true", said.last())
        }
    }

    @Test fun `Kleines Video laesst sich schieben und ziehen und weicht Menues aus`() {
        val area = androidx.compose.ui.geometry.Size(1000f, 2000f); val r = 9f / 16; val o = androidx.compose.ui.geometry.Offset.Zero
        val start = FloatWindow(); val a = start.place(area, r)
        assertEquals(1000f, a.right, .5f); assertEquals(2000f, a.bottom, .5f)
        val up = start.moved(area, r, androidx.compose.ui.geometry.Offset(-100f, -300f), 1f, o); val b = up.place(area, r)
        assertEquals(a.left - 100, b.left, .5f); assertEquals(a.top - 300, b.top, .5f)
        val far = up.moved(area, r, androidx.compose.ui.geometry.Offset(-9000f, -9000f), 1f, o).place(area, r); assertEquals(0f, far.left, .1f); assertEquals(0f, far.top, .1f)
        val big = up.moved(area, r, o, 1.3f, b.size.let { androidx.compose.ui.geometry.Offset(it.width / 2, it.height / 2) }).place(area, r)
        assertEquals(b.width * 1.3f, big.width, 1f); assertEquals("wächst um die Finger", b.center.y, big.center.y, 1f)
        assertEquals("höchstens volle Breite", 1000f, start.moved(area, r, o, 9f, o).place(area, r).width, .5f)
        assertEquals("nicht winzig", 350f, start.moved(area, r, o, .1f, o).place(area, r).width, .5f)
        assertEquals("über dem Menü", 900f, start.place(area, r, 900f).bottom, .5f); assertEquals("oben bleibt es", b.top.coerceAtMost(far.top), far.top, .1f)
        assertTrue("hochkant passt", start.moved(area, 16f / 9, o, 9f, o).place(area, 16f / 9).height <= 1601f)
        up.save(app); assertEquals(up, FloatWindow.load(app)); app.getSharedPreferences("fenster", 0).edit().clear().commit()
    }

    @Test fun `Kleines Video folgt den Fingern und bleibt antippbar`() {
        app.getSharedPreferences("fenster", 0).edit().clear().commit()
        var floor by mutableStateOf<Float?>(null); val said = mutableListOf<String>()
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { PhoneTube(YouTubeLink("aqz-KE-bpKQ", null, 0), 1, true, { said += "klein $it" }, RemoteUi(phone = true), {}, {}, {}, {}, { said += "zu" }, floor = floor) } } }
            val node = compose.onNode(hasClickAction() and hasAnyChild(hasContentDescription("Video schließen")))
            fun at() = node.fetchSemanticsNode().boundsInRoot
            val a = at()
            node.performTouchInput { down(center); repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(-6f, -12f)) }; up() }; compose.waitForIdle()
            val b = at(); assertTrue("$a $b", b.top < a.top - 60 && b.left < a.left - 30); assertEquals(a.width, b.width, 1f)
            node.performTouchInput { down(0, center); down(1, center + androidx.compose.ui.geometry.Offset(30f, 0f)); repeat(10) { moveBy(1, androidx.compose.ui.geometry.Offset(4f, 0f)) }; up(0); up(1) }; compose.waitForIdle()
            val c = at(); assertTrue("$b $c", c.width > b.width * 1.15f)
            assertEquals("Ziehen ist kein Tipp", emptyList<String>(), said)
            floor = 200f; compose.waitForIdle(); assertTrue("${at()}", at().bottom <= 201f)
            floor = null; compose.waitForIdle(); assertEquals(c.top, at().top, 2f)
        }
        app.getSharedPreferences("fenster", 0).edit().clear().commit()
    }

    @Test fun `Menue liegt unter dem kleinen Video und meldet seine Oberkante`() {
        val sheets = Sheets(); var shown by mutableStateOf(true)
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { androidx.compose.runtime.CompositionLocalProvider(LocalSheets provides sheets) {
                androidx.compose.foundation.layout.Box {
                    if (shown) Sheet({ shown = false }) { androidx.compose.material3.Text("Beschreibung") }
                    SheetHost(sheets, androidx.compose.ui.unit.Dp(100f))
                }
            } } } }
            compose.onNodeWithText("Beschreibung").assertIsDisplayed(); compose.waitForIdle(); assertTrue(sheets.top!! > 100)
            s.onActivity { it.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle()
            compose.onNodeWithText("Beschreibung").assertDoesNotExist(); assertNull(sheets.top); assertFalse(shown)
        }
    }

    @Test fun `Auf X und TikTok spielt das Handy auf der Seite`() {
        assertTrue(isFeed("https://x.com/a/status/1")); assertTrue(isFeed("https://www.tiktok.com/@a")); assertTrue(isFeed("https://m.instagram.com/"))
        assertFalse(isFeed("https://netflix.com/")); assertFalse(isFeed("https://xx.com/")); assertFalse(isFeed("https://www.arte.tv/")); assertFalse(isFeed(null)); assertFalse(isFeed("about:blank"))
    }

    @Test fun `Chromecast erscheint nur einmal`() {
        val cast = Tv("Schlafzimmer", Tv.Kind.CAST, "10.0.0.5:8009", type = "Chromecast", id = "aabb01")
        val sameId = Tv("Schlafzimmer", Tv.Kind.DIAL, "http://10.0.0.9:8008/apps/YouTube", type = "Google-Fernseher", id = "uuid:AABB-01", alias = "Bett")
        val sameHost = sameId.copy(address = "http://10.0.0.5:8008/apps/YouTube", id = "uuid:ff")
        // Ein anderes Gerät kann eine frühere Adresse des Chromecast bekommen haben.
        val stick = Tv("Stick", Tv.Kind.DIAL, "http://10.0.0.5:8009/apps/YouTube", type = "Fire TV", id = "uuid:cc")
        for (double in listOf(sameId, sameHost)) {
            val ui = RemoteUi(tvs = listOf(double, cast, stick), selected = listOf(double, stick)).withoutDoubles()
            assertEquals(listOf("Bett", "Stick"), ui.tvs.map { it.title })
            assertEquals(listOf(Tv.Kind.CAST, Tv.Kind.DIAL), ui.selected.map { it.kind })
        }
        assertEquals("10.0.0.5", stick.host)
    }

    @Test fun `App fragt je Version einmal nach dem Update`() {
        var pressed = 0
        val update = mutableStateOf(UpdateUi(UpdateUi.Step.CHECKING))
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { AskUpdate(update.value) { pressed++ } } } }
            compose.onNodeWithText("Update verfügbar").assertDoesNotExist()
            compose.runOnIdle { update.value = UpdateUi(UpdateUi.Step.LOADING, 98, 10) }; compose.waitForIdle()
            compose.onNodeWithText("Später").performClick()
            compose.runOnIdle { update.value = UpdateUi(UpdateUi.Step.READY, 98) }
            compose.onNodeWithText("Update verfügbar").assertDoesNotExist()
            compose.runOnIdle { update.value = UpdateUi(UpdateUi.Step.AVAILABLE, 99) }; compose.waitForIdle()
            compose.onNodeWithText("Aktualisieren").performClick()
            compose.onNodeWithText("Update verfügbar").assertDoesNotExist()
            compose.runOnIdle { assertEquals(1, pressed) }
        }
    }

    private fun title(id: String, vararg own: Service, elsewhere: List<Elsewhere> = emptyList()) =
        Title(id, "Titel $id", 2024, false, null, own.associateWith { "https://x/$id" }, elsewhere)

    @Test fun `Merkliste meldet jeden neuen Titel genau einmal und ueberlebt einen Neustart`() {
        val application = app as android.app.Application
        shadowOf(application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val notes = shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        var answer = listOf(title("a"), title("b", Service.NETFLIX))
        Watchlist(app).apply { toggle(title("a")); toggle(title("b", Service.NETFLIX)); toggle(title("c")); toggle(title("d")); toggle(title("d")) }
        fun list() = Watchlist(app) { ids -> assertEquals(listOf("c", "b", "a"), ids); answer }

        list().check() // b war schon beim Merken dabei
        assertEquals(0, notes.size())
        answer = listOf(title("a", Service.CRUNCHYROLL, Service.NETFLIX))
        list().check(); list().check()
        val note = notes.allNotifications.single()
        assertEquals("Titel a ist jetzt verfügbar", note.extras.getString("android.title"))
        assertTrue("Crunchyroll und Netflix" in note.extras.getString("android.text")!!)
        assertEquals(Watchlist.OPEN, shadowOf(note.contentIntent).savedIntent.action)
        assertEquals(listOf(false, false, true), Watchlist(app).items.value.map { it.arrived })
        answer = listOf(title("a")); list().check()
        assertFalse(Watchlist(app).items.value.last().arrived)
    }

    @Test fun `Titel ausserhalb der eigenen Dienste zeigt den guenstigsten Anbieter`() {
        val t = title("x", elsewhere = listOf(Elsewhere(Elsewhere.Kind.RENT, "MagentaTV", 2.99, "https://m"), Elsewhere(Elsewhere.Kind.SUBSCRIPTION, "MUBI", 15.99, "https://u")))
        var saved = 0
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { TitleRow(t, false, false, { saved++ }) { _, _ -> } } } }
            compose.onNodeWithText("Nicht bei deinen Diensten").assertIsDisplayed()
            compose.onNodeWithText("Am günstigsten: Leihen bei MagentaTV, 2,99\u00a0€").assertIsDisplayed()
            compose.onNodeWithText("MUBI").assertDoesNotExist()
            compose.onNodeWithText("Alle Anbieter").performClick()
            compose.onNodeWithText("ab 15,99\u00a0€ im Monat").assertExists()
            compose.onNodeWithContentDescription("Titel x für später merken").performClick()
            compose.runOnIdle { assertEquals(1, saved) }
        }
    }

    @Test fun `Coverfarben lassen helle Schrift lesbar`() {
        fun light(c: androidx.compose.ui.graphics.Color) = androidx.core.graphics.ColorUtils.calculateLuminance(c.toArgb())
        fun contrast(a: androidx.compose.ui.graphics.Color, b: androidx.compose.ui.graphics.Color) = (maxOf(light(a), light(b)) + 0.05) / (minOf(light(a), light(b)) + 0.05)
        for (hue in 0 until 360 step 15) for (strength in listOf(0f, 0.3f, 1f)) for (value in listOf(0.1f, 1f)) {
            val cover = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.HSVToColor(floatArrayOf(hue.toFloat(), strength, value))) }
            val tone = toneOf(cover)
            for (text in listOf(0xFFF1EADB, 0xFF5FD3B0, 0xFFF2B59B)) assertTrue("$hue $strength $text", contrast(androidx.compose.ui.graphics.Color(text), tone.row) >= 4.5)
            for (text in listOf(0xFFF1EADB, 0xFFBDB6AA, 0xFFF2B59B)) assertTrue("$hue $strength $text", contrast(androidx.compose.ui.graphics.Color(text), tone.page) >= 4.5)
        }
    }

    @Test fun `Titelzeile klappt auf und wieder zu`() {
        val t = title("x", elsewhere = listOf(Elsewhere(Elsewhere.Kind.RENT, "MagentaTV", 2.99, "https://m")))
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { TitleRow(t, false, false, {}, folds = true) { _, _ -> } } } }
            compose.onNodeWithText("Alle Anbieter").assertDoesNotExist()
            compose.onNodeWithText("Titel x", useUnmergedTree = true).performClick()
            compose.onNodeWithText("Alle Anbieter").assertExists()
            compose.onNodeWithText("Titel x", useUnmergedTree = true).performClick()
            compose.onNodeWithText("Alle Anbieter").assertDoesNotExist()
        }
    }

    @Test fun `Meldung oeffnet die Merkliste`() {
        Watchlist(app).toggle(title("z"))
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).setAction(Watchlist.OPEN)).use {
            compose.onNodeWithText("Für später (1)").assertIsDisplayed()
            compose.onNodeWithText("Titel z").assertIsDisplayed()
            // Zugeklappt und bei laufender App erneut angetippt: wieder offen.
            compose.onNodeWithText("Für später (1)").performClick(); compose.onNodeWithText("Titel z").assertDoesNotExist()
            it.onActivity { a -> InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(a, Intent(app, MainActivity::class.java).setAction(Watchlist.OPEN)) }
            compose.waitForIdle(); compose.mainClock.advanceTimeBy(1_000)
            compose.onNodeWithText("Titel z").assertIsDisplayed()
        }
    }

    @Test fun `Merkliste meldet Folgen, Wunschpreis und Ablauf je einmal`() {
        val application = app as android.app.Application
        shadowOf(application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val notes = shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        val series = title("s", Service.CRUNCHYROLL); val film = title("f", elsewhere = listOf(Elsewhere(Elsewhere.Kind.RENT, "MagentaTV", 4.99, "https://m")))
        Watchlist(app).apply { toggle(series); toggle(film); alarm(film, 3.0) }
        fun check(vararg now: Title): List<String> { notes.setNotificationsEnabled(true); app.getSystemService(android.app.NotificationManager::class.java).cancelAll(); Watchlist(app) { now.toList() }.check(); return notes.allNotifications.map { it.extras.getString("android.title")!! }.sorted() }
        fun rent(p: Double) = film.copy(elsewhere = listOf(Elsewhere(Elsewhere.Kind.RENT, "MagentaTV", p, "https://m"), Elsewhere(Elsewhere.Kind.SUBSCRIPTION, "MUBI", 1.0, "https://u")))
        assertEquals(emptyList<String>(), check(series.copy(episode = Episode(1, 5)), rent(4.99))) // erste Kenntnis ist keine Neuigkeit
        assertEquals(listOf("Titel f für 2,99\u00a0€", "Titel s: neue Folge"), check(series.copy(episode = Episode(1, 6)), rent(2.99)))
        assertEquals(emptyList<String>(), check(series.copy(episode = null), rent(2.99)))
        assertEquals(emptyList<String>(), check(series.copy(episode = Episode(1, 6)), rent(4.99)))
        val soon = java.time.LocalDate.now().plusDays(5).toString()
        assertEquals(listOf("Letzte Chance: Titel s", "Titel f für 2,99\u00a0€", "Titel s: neue Staffel"), check(series.copy(episode = Episode(2, 1), leaves = soon), rent(2.99)))
        assertEquals(emptyList<String>(), check(series.copy(episode = Episode(2, 1), leaves = soon), rent(2.99)))
        assertEquals(3.0, Watchlist(app).items.value.first().limit!!, 0.0)
        assertEquals(4.5, parseEuro("4,50 €")!!, 0.0); assertNull(parseEuro("x"))
    }

    @Test fun `Vorschlaege wiederholen sich erst wenn alle dran waren`() {
        val all = (1..7).map { title("v$it", Service.NETFLIX) }
        var calls = 0
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { Suggest({ _, _ -> calls++; all }) {} } } }
            compose.onNodeWithText("Was schauen wir?").performClick()
            compose.onNodeWithText("Drei Vorschläge").performClick()
            fun shown() = all.map { it.name }.filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }.toSet()
            compose.waitUntil(5_000) { shown().size == 3 }
            val first = shown()
            compose.onNodeWithText("Drei andere").performClick()
            compose.waitUntil(5_000) { shown().size == 3 && shown() != first }
            assertTrue((shown() intersect first).isEmpty())
            assertEquals(1, calls)
        }
    }

    @Test fun `Teilen kennt andere Dienste`() {
        val share = Intent(app, ShareActivity::class.java).setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "https://www.netflix.com/title/81234")
        ActivityScenario.launch<ShareActivity>(share).use { compose.onNodeWithText("Abspielen auf").assertExists() }
    }

    private val v = "dQw4w9WgXcQ"
    private fun running(status: PlayerState.Status, at: Double = 10.0, speed: Double = 1.0) = LinkState(PlayerState(v, status, at, 100.0, 40, speed), android.os.SystemClock.elapsedRealtime())

    @Test fun `Stelle beruecksichtigt Tempo und faengt nach dem Ende vorn an`() {
        val playing = running(PlayerState.Status.PLAYING, speed = 2.0)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(10))
        assertEquals(30.0, playing.positionNow(), 0.5)
        assertEquals(Video(v, 50.0), Watch.resumeAt(v, running(PlayerState.Status.PAUSED, 50.0)))
        assertEquals(Video(v, 0.0), Watch.resumeAt(v, running(PlayerState.Status.PAUSED, 97.0)))
    }

    @Test fun `Sperrbildschirm und Widget starten`() {
        val service = org.robolectric.Robolectric.buildService(PlayerService::class.java, Intent(app, PlayerService::class.java)).create().startCommand(0, 1)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertNotNull(shadowOf(service.get()).lastForegroundNotification)
        assertTrue(PlayerService.running)
        service.destroy()
        assertFalse(PlayerService.running)
        val view = TvWidget.view(app).apply(app, android.widget.FrameLayout(app))
        assertEquals("Fernseher wählen", view.findViewById<android.widget.TextView>(R.id.tv).text.toString())
    }

    @Test fun `Steuerung zeigt Warteschlange und Fernbedienung`() {
        val stick = Tv("Stick", Tv.Kind.DIAL, "http://10.0.0.9:8009/apps/YouTube", type = "Fire TV")
        val ui = RemoteUi(selected = listOf(stick), links = mapOf(stick.key to running(PlayerState.Status.PLAYING)), queue = listOf(Video("aaaaaaaaaaa"), Video("bbbbbbbbbbb")), titles = mapOf("bbbbbbbbbbb" to "Zweites"))
        val remote = (app as StreamingApp).remote
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { MoreControls(ui, remote) } } }
            compose.onNodeWithText("Warteschlange: 2").performClick()
            compose.onNodeWithContentDescription("Zweites nach oben").assertExists()
            compose.onNodeWithContentDescription("Video 1 nach oben").assertDoesNotExist()
        }
        val pressed = mutableListOf<String>()
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { FireRemote(listOf(stick), { _, action -> betterstreaming.core.FireKeys { c -> pressed += c; "" }.action() }) {} } } }
            compose.onNodeWithContentDescription("Hoch").performClick(); compose.onNodeWithText("OK").performClick()
            compose.waitForIdle()
            assertEquals(listOf("input keyevent 19", "input keyevent 23"), pressed)
        }
    }

    @Test fun `Warteschlange ueberlebt den Neustart`() {
        app.getSharedPreferences("streaming", Context.MODE_PRIVATE).edit().putString("queue", """["aaaaaaaaaaa","bbbbbbbbbbb","ccccccccccc"]""").putString("last", v).putFloat("lastAt", 12f).commit()
        val remote = TvRemote(app)
        assertEquals(Video(v, 12.0), remote.ui.value.last)
        remote.moveUp("ccccccccccc")
        assertEquals(listOf("aaaaaaaaaaa", "ccccccccccc", "bbbbbbbbbbb"), TvRemote(app).ui.value.queue.map { it.id })
        remote.started("ccccccccccc")
        assertEquals(listOf("bbbbbbbbbbb"), TvRemote(app).ui.value.queue.map { it.id })
    }

    @Test fun `Auswahl zeigt nur eingeschaltete Geraete`() {
        val on = Tv("An", Tv.Kind.CAST, "10.0.0.1:8009"); val off = Tv("Aus", Tv.Kind.CAST, "10.0.0.2:8009"); val chosen = Tv("Gewählt", Tv.Kind.DIAL, "http://10.0.0.3/YouTube"); val open = Tv("Ungeprüft", Tv.Kind.DIAL)
        val ui = RemoteUi(tvs = listOf(on, off, chosen, open), selected = listOf(chosen), on = mapOf(on.key to true, off.key to false, chosen.key to false))
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { TvPicker(ui, (app as StreamingApp).remote) {} } } }
            compose.onNodeWithText("An").assertExists(); compose.onNodeWithText("Gewählt").assertExists()
            compose.onNodeWithText("Aus").assertDoesNotExist(); compose.onNodeWithText("Ungeprüft").assertDoesNotExist()
            compose.onNodeWithText("Ausgeschaltet: 1").performClick()
            compose.onNodeWithText("Aus").assertExists()
        }
    }

    @Test fun `Suche erkennt erreichbare und fehlende Geraete`() {
        val server = java.net.ServerSocket(0)
        val gone = java.net.ServerSocket(0).run { close(); localPort }
        kotlin.concurrent.thread(isDaemon = true) { runCatching { while (true) server.accept().use { it.getInputStream().read(ByteArray(2048)); it.getOutputStream().write("HTTP/1.1 404 x\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()) } } }
        fun tv(n: String, port: Int) = """{"n":"$n","k":"DIAL","a":"http://127.0.0.1:$port/YouTube","s":""}"""
        app.getSharedPreferences("streaming", Context.MODE_PRIVATE).edit().putString("tvs", "[${tv("da", server.localPort)},${tv("weg", gone)}]").commit()
        val remote = TvRemote(app)
        remote.search()
        val end = System.nanoTime() + 5_000_000_000
        while (remote.ui.value.on.size < 2 && System.nanoTime() < end) Thread.sleep(20)
        server.close()
        assertEquals(mapOf("DIAL:da" to true, "DIAL:weg" to false), remote.ui.value.on)
    }

    @Test fun `Webseite sammelt Videos ohne einzelne Qualitaeten`() {
        fun v(u: String) = betterstreaming.core.WebVideo(u, "https://x.com/1", "T")
        val finds = Finds { if ("master" in it.url) listOf("https://a.b/hd.m3u8") else emptyList() }
        finds.add(v("https://a.b/hd.m3u8")); finds.add(v("https://a.b/master.m3u8")); finds.add(v("https://a.b/hd.m3u8")); finds.add(v("https://a.b/2.mp4")); finds.add(v("https://a.b/x.ts"))
        assertEquals(listOf("https://a.b/2.mp4", "https://a.b/master.m3u8"), finds.videos.value.map { it.url })
        finds.add(v("https://a.b/master.m3u8"), playing = true)
        assertEquals("https://a.b/master.m3u8", finds.videos.value.first().url)
        assertEquals("https://x.com/a", address("x.com/a")); assertTrue(address("katzen video").startsWith("https://duckduckgo.com/?q=katzen%20video"))
        assertEquals("https://a.b:8", WebCast.origin("https://a.b:8/c?d")); assertNull(WebCast.origin("about:blank"))
    }

    @Test fun `Geteilte Webseite oeffnet die Webansicht und fragt nach dem Geraet`() {
        val open = Intent(app, MainActivity::class.java).setAction(MainActivity.WEB).putExtra(Intent.EXTRA_TEXT, "https://www.tiktok.com/@a/video/1")
        ActivityScenario.launch<MainActivity>(open).use {
            compose.onNodeWithText("Abspielen auf").assertExists()
            compose.onNodeWithText("Adresse oder Suche").assertExists()
        }
    }

    @Test fun `Webansicht uebersteht den Seitenwechsel`() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithText("Web").performClick(); compose.onNodeWithText("TikTok").performClick()
            compose.onNodeWithText("Filme & Serien").performClick(); compose.onNodeWithText("Web").performClick()
            compose.onNodeWithText("Adresse oder Suche").assertIsDisplayed(); compose.onNodeWithText("TikTok").assertDoesNotExist()
            // Drei Wege hinaus: Knopf oben, „Web“ noch einmal antippen, „Zurück“.
            compose.onNodeWithContentDescription("Seite schließen").performClick(); compose.onNodeWithText("TikTok").performClick()
            compose.onNodeWithText("Web").performClick(); compose.onNodeWithText("TikTok").performClick()
            compose.waitForIdle(); it.onActivity { a -> a.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithText("TikTok").assertIsDisplayed()
        }
    }

    @Test fun `Anmeldung bei MyAnimeList wird angenommen und die Folge eingetragen`() {
        val sent = java.util.concurrent.LinkedBlockingQueue<String>()
        val server = java.net.ServerSocket(0)
        kotlin.concurrent.thread(isDaemon = true) { runCatching { while (true) server.accept().use { c ->
            val input = c.getInputStream().bufferedReader(); val first = input.readLine(); var size = 0
            while (true) { val h = input.readLine(); if (h.isEmpty()) break; if (h.startsWith("content-length:", true)) size = h.substringAfter(':').trim().toInt() }
            sent += first + " " + String(CharArray(size) { input.read().toChar() })
            val answer = if ("token" in first) """{"access_token":"A","refresh_token":"R","expires_in":9999}""" else if (first.startsWith("PUT")) "{}" else """{"data":[{"node":{"id":5,"title":"Frieren","num_episodes":28},"list_status":{"status":"watching","num_episodes_watched":4}}]}"""
            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${answer.length}\r\nConnection: close\r\n\r\n$answer".toByteArray())
        } } }
        val url = "http://127.0.0.1:${server.localPort}"; val list = AnimeList(app) { betterstreaming.core.MyAnimeList(it, url, url) }
        fun until(ok: () -> Boolean) { val end = System.nanoTime() + 5_000_000_000; while (!ok() && System.nanoTime() < end) Thread.sleep(20); assertTrue(list.ui.value.toString(), ok()) }
        list.begin("0123456789abcdef")
        list.finish("betterstreaming://mal?code=C"); until { list.ui.value.list.size == 1 }
        list.watched(list.ui.value.list.first(), 5); until { list.ui.value.list.first().watched == 5 }
        assertTrue(sent.any { "num_watched_episodes=5" in it })
        assertTrue(AnimeList(app).ui.value.connected)
        list.finish("betterstreaming://mal?code=X"); until { list.ui.value.problem != null }
        list.disconnect(); assertFalse(AnimeList(app).ui.value.connected)
        server.close()
    }

    @Test fun `Rueckkehr von MyAnimeList wird auf jedem Weg genau einmal erkannt`() {
        fun request(url: String) = object : android.webkit.WebResourceRequest {
            override fun getUrl() = android.net.Uri.parse(url)
            override fun isForMainFrame() = true
            override fun isRedirect() = true
            override fun hasGesture() = false
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }
        val back = "betterstreaming://mal?code=C"
        val ways = listOf<(MalClient, android.webkit.WebView) -> Unit>(
            { c, w -> assertTrue(c.shouldOverrideUrlLoading(w, request(back))) }, { c, w -> c.onPageStarted(w, back, null) }, { c, w -> c.onReceivedError(w, request(back), null) },
        )
        for (first in ways) {
            val seen = mutableListOf<String>(); val refused = mutableListOf<Int>()
            val client = MalClient(onRefused = refused::add) { seen += it }; val web = android.webkit.WebView(app)
            assertFalse(client.shouldOverrideUrlLoading(web, request("https://myanimelist.net/login.php")))
            client.onReceivedHttpError(web, request("https://myanimelist.net/submission/authorization"), android.webkit.WebResourceResponse("text/html", "utf-8", 400, "Bad Request", emptyMap(), null))
            assertEquals(listOf(400), refused); assertTrue(seen.isEmpty())
            first(client, web); ways.forEach { it(client, web) }
            assertEquals(listOf(back), seen)
        }
    }

    @Test fun `MyAnimeList meldet sich in der App an`() {
        app.getSharedPreferences("mal", Context.MODE_PRIVATE).edit().putString("client", "0123456789abcdef").commit()
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithText("Filme & Serien").performClick(); compose.onNodeWithText("Serien").performClick()
            compose.onNodeWithTag("titel").performScrollToNode(hasText("Mit MyAnimeList verbinden")); compose.onNodeWithText("Mit MyAnimeList verbinden").performClick()
            compose.onNodeWithText("Anmelden").performClick()
            compose.onNodeWithText("myanimelist.net").assertExists(); compose.onNodeWithContentDescription("Anmeldung abbrechen").performClick()
            compose.onNodeWithText("myanimelist.net").assertDoesNotExist()
        }
    }

    @Test fun `Zurueck bleibt nicht an Weiterleitungen haengen`() {
        val guard = BackGuard()
        assertFalse(guard.stuck("a", 10_000)); assertTrue(guard.stuck("a", 11_000))
        assertFalse(guard.stuck("a", 12_000)); assertFalse(guard.stuck("b", 12_500)); assertFalse(guard.stuck("b", 20_000))
    }

    @Test fun `Webvideo ohne Geraet startet nichts`() {
        val application = app as StreamingApp
        application.webCast.play(betterstreaming.core.WebVideo("https://a.b/1.mp4", "https://a.b/", "T"))
        assertNull(application.webCast.ui.value.video)
        assertTrue(application.remote.ui.value.asking)
        // Wer dann das Handy wählt, bekommt das Video dort, ohne noch einmal zu tippen.
        application.remote.selectPhone(); application.remote.asked()
        until({ application.webCast.ui.value }) { application.webCast.ui.value.local != null }
        assertTrue(application.webCast.ui.value.local!!.startsWith("http://127.0.0.1:")); assertFalse(application.remote.ui.value.asking)
        application.webCast.stop()
        assertNull(application.webCast.ui.value.video)
    }

    /** Liest dieselbe Struktur, die Android dem Passwortmanager gibt. */
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun `Passwortmanager sieht die Webseite neben der Adresszeile`() {
        class Page(c: Context) : android.view.View(c) {
            init { importantForAutofill = IMPORTANT_FOR_AUTOFILL_YES }
            override fun onProvideAutofillVirtualStructure(structure: android.view.ViewStructure, flags: Int) = structure.setWebDomain("example.com")
        }
        fun domains(): List<String> {
            var found = emptyList<String>()
            ActivityScenario.launch(ComponentActivity::class.java).use { s ->
                s.onActivity { it.setContent { androidx.compose.foundation.layout.Column {
                    androidx.compose.material3.OutlinedTextField("", {})
                    androidx.compose.ui.viewinterop.AndroidView(::Page, androidx.compose.ui.Modifier.fillMaxSize())
                } } }
                compose.waitForIdle()
                s.onActivity { a ->
                    val all = android.app.assist.AssistStructure::class.java.getDeclaredConstructor(android.app.Activity::class.java, Boolean::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }.newInstance(a, true, 0)
                    fun read(n: android.app.assist.AssistStructure.ViewNode): List<String> = listOfNotNull(n.webDomain) + (0 until n.childCount).flatMap { read(n.getChildAt(it)) }
                    found = (0 until all.windowNodeCount).flatMap { read(all.getWindowNodeAt(it).rootViewNode) }
                }
            }
            return found
        }
        val flags = androidx.compose.ui.ComposeUiFlags
        assertFalse(flags.isSemanticAutofillEnabled)
        assertEquals(listOf("example.com"), domains())
        // Gegenprobe: Wird das hier einmal gefunden, hat Compose den Fehler behoben, und der Schalter kann weg.
        try { flags.isSemanticAutofillEnabled = true; assertEquals(emptyList<String>(), domains()) } finally { flags.isSemanticAutofillEnabled = false }
    }

    @Test fun `Weiter wirkt sofort und wird wiederholt bis der Fernseher folgt`() {
        val asked = java.util.concurrent.CopyOnWriteArrayList<Boolean>(); val moves = java.util.concurrent.CopyOnWriteArrayList<Move>(); val ends = java.util.concurrent.CopyOnWriteArrayList<Exception?>()
        val tv = Tv("Stick", Tv.Kind.DIAL, "http://127.0.0.1:1/YouTube", type = "Fire TV")
        // Die TV-App überhört den ersten Befehl, beim zweiten ist sie wach.
        val link = TvLink(tv, "id", { _, _, _ -> null }, { _, play -> asked += play; asked.size > 1 }, { _, how, may -> may().also { if (it) moves += how } }, { null }, {}, {})
        link.setPlaying(true) { ends += it }
        assertEquals(PlayerState.Status.PLAYING, link.state.player.status)
        until({ asked.toList() to ends.toList() }) { ends.isNotEmpty() }
        assertEquals(listOf(true, true), asked.toList()); assertNull(ends.single())
        // Springen zeigt die neue Stelle sofort und geht genau einmal raus.
        link.seekTo(90.0) { ends += it }; assertEquals(90.0, link.state.player.position, 0.01)
        until({ moves.toList() to ends.toList() }) { ends.size == 2 }; assertEquals(listOf<Move>(Move.To(90.0)), moves.toList()); assertNull(ends.last()); ends.removeAt(1)
        // Ein neuer Tipp löst den alten ab.
        link.setPlaying(false) { ends += it }; assertEquals(PlayerState.Status.PAUSED, link.state.player.status)
        until({ asked.toList() }) { ends.size == 2 }; assertEquals(false, asked.last())
        link.close()
    }

    @Test fun `Filmliste speichern, abhaken und nach Neustart wiederfinden`() {
        fun film(id: String, name: String, vararg offers: Pair<betterstreaming.core.Service, String>) = betterstreaming.core.Title(id, name, 2000, false, null, mapOf(*offers))
        val one = film("1", "Alpha"); val two = film("2", "Beta", betterstreaming.core.Service.NETFLIX to "https://www.netflix.com/title/777")
        val lists = FilmLists(app, lookup = { emptyList() }); val seen = (app as StreamingApp).seen
        lists.open(FilmList("x", "Fantasy", listOf(one, two), listOf("Gamma")))
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { val ui by lists.ui.collectAsStateWithLifecycle(); if (ui.shown != null) FilmListPage(lists, ui, androidx.compose.ui.Modifier.fillMaxSize(), {}, {}) {} else FilmListSection(lists) } } }
            compose.onNodeWithText("0 von 2 gesehen").assertExists(); compose.onNodeWithText("Speichern").performClick()
            compose.onNodeWithContentDescription("Alpha als gesehen abhaken").performClick(); compose.onNodeWithText("1 von 2 gesehen").assertExists()
            // Netflix meldet Beta als fertig; eine Serienfolge und ein angefangener Film zählen nicht.
            seen.fromNetflix(org.json.JSONArray("""[{"id":"777","at":7000,"of":7200},{"id":"778","series":"9","at":0,"of":7200},{"id":"779","at":600,"of":7200}]"""))
            compose.onNodeWithText("2 von 2 gesehen").assertExists(); assertEquals(setOf("777"), seen.ui.value.netflix)
            compose.onNodeWithText("Noch nicht gesehen").performClick(); compose.onNodeWithText("Alles gesehen").assertExists()
            seen.toggle(two); compose.onNodeWithText("Beta").assertExists()
            compose.onNodeWithContentDescription("Zurück").performClick(); compose.onNodeWithText("Meine Filmlisten (1)").assertExists()
        }
        assertEquals(listOf("Alpha", "Beta"), FilmLists(app).ui.value.saved.single().titles.map { it.name })
        assertTrue(SeenTitles(app).has(one)); assertFalse(SeenTitles(app).has(two))
        lists.delete("x"); assertTrue(FilmLists(app).ui.value.saved.isEmpty())
    }

    @Test fun `Kachel richtet sich nach dem Stand am Fernseher`() {
        val sent = mutableListOf<Boolean>()
        // Läuft gerade: „weiter“ ist schon so, also anhalten.
        assertEquals(false, flip { sent += it; it }); assertEquals(listOf(true, false), sent); sent.clear()
        assertEquals(true, flip { sent += it; false }); assertEquals(listOf(true), sent)
        assertNull(flip { null })
    }

    @Test fun `Nach dem Wischen kommt genau das gezeigte Video`() {
        fun video(url: String) = betterstreaming.core.WebVideo(url, "https://x.com/i/status/1", "X")
        val finds = Finds { emptyList() }
        val one = "https://video.twimg.com/amplify_video/1111111111111111/pl/a.m3u8"; val two = "https://video.twimg.com/amplify_video/2222222222222222/pl/b.m3u8"
        finds.add(video(two)); finds.add(video(one))
        assertEquals(two, finds.match("blob:https://x.com/9", "https://pbs.twimg.com/amplify_video_thumb/2222222222222222/img/x.jpg")!!.url)
        assertNull("Nachbar statt des gezeigten", finds.match("blob:https://x.com/9", "https://pbs.twimg.com/amplify_video_thumb/3333333333333333/img/x.jpg"))
        assertNull(finds.match("blob:https://x.com/9", "")); assertEquals(one, finds.match(one, "")!!.url)
    }

    @Test fun `Mitlaufen beim Wischen gilt nur am Fernseher und endet mit dem Beenden`() {
        val application = app as StreamingApp; val cast = application.webCast; val remote = application.remote
        fun video(n: Int, page: String = "https://x.com/i/status/$n") = betterstreaming.core.WebVideo("https://a.b/$n.mp4", page, "T")
        remote.select(listOf(Tv("Stick", Tv.Kind.DIAL, "http://127.0.0.1:1/YouTube", type = "Fire TV")))
        cast.play(video(1)); assertTrue(cast.follows.value)
        cast.next(video(2)); assertTrue(cast.follows.value)
        cast.stop(); assertFalse(cast.follows.value)
        cast.play(video(3, "https://www.arte.tv/x")); assertFalse(cast.follows.value); cast.stop()
        remote.selectPhone(); cast.play(video(4)); assertFalse(cast.follows.value); cast.stop()
    }

    @Test fun `Handy ist ein eigenes Ziel und bleibt es nicht nach dem Neustart`() {
        val remote = TvRemote(app)
        remote.selectPhone()
        assertTrue(remote.ui.value.ready); assertEquals("Handy", remote.ui.value.names)
        remote.open(Service.CRUNCHYROLL, "https://www.crunchyroll.com/watch/G1", "https://www.crunchyroll.com/series/S1")
        until({ remote.ui.value }) { remote.ui.value.notice?.direct == true }
        assertEquals("https://www.crunchyroll.com/watch/G1", remote.ui.value.notice?.phone?.url)
        assertFalse(TvRemote(app).ui.value.ready)
        remote.select(listOf(Tv("A", Tv.Kind.DIAL, "http://127.0.0.1:1/YouTube")))
        assertFalse(remote.ui.value.phone)
    }

    @Test fun `Ohne eingeschalteten Fernseher bietet sich das Handy an`() {
        val off = Tv("Aus", Tv.Kind.CAST, "10.0.0.2:8009")
        val remote = (app as StreamingApp).remote
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { TvPicker(RemoteUi(tvs = listOf(off), on = mapOf(off.key to false)), remote) {} } } }
            compose.onNodeWithText("Dieses Handy").performClick()
            compose.waitForIdle(); assertTrue(remote.ui.value.phone)
        }
    }

    @Test fun `Einziges eingeschaltetes Standardgeraet waehlt sich selbst, bei mehreren entscheidet der Nutzer`() {
        fun server() = java.net.ServerSocket(0).also { s -> kotlin.concurrent.thread(isDaemon = true) { runCatching { while (true) s.accept().use { it.getInputStream().read(ByteArray(2048)); it.getOutputStream().write("HTTP/1.1 404 x\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()) } } } }
        val a = server(); val b = server(); val gone = java.net.ServerSocket(0).run { close(); localPort }
        fun start(portA: Int, portB: Int, standard: String, chosen: String): TvRemote {
            fun tv(n: String, port: Int) = """{"n":"$n","k":"DIAL","a":"http://127.0.0.1:$port/YouTube","s":""}"""
            app.getSharedPreferences("streaming", Context.MODE_PRIVATE).edit().clear().putString("tvs", "[${tv("A", portA)},${tv("B", portB)}]").putString("standard", standard).putString("selected", chosen).commit()
            return TvRemote(app).also { r -> r.detect(); until({ r.ui.value }) { !r.ui.value.detecting } }
        }
        val both = """["DIAL:A","DIAL:B"]"""; val onlyA = """["DIAL:A"]"""
        // Zuletzt lief A, an ist nur B.
        assertEquals("B", start(gone, b.localPort, both, onlyA).ui.value.names)
        // Beide an: selbst wählen. Die Wahl gilt dann, auch wenn neu gesucht wird.
        val many = start(a.localPort, b.localPort, both, onlyA)
        assertFalse(many.ui.value.ready)
        many.select(many.ui.value.tvs.take(1)); many.detect()
        assertEquals("A", many.ui.value.names)
        // Keins an: nichts gewählt, das zuletzt gewählte bleibt fürs Widget gemerkt.
        val none = start(gone, gone, both, onlyA)
        assertFalse(none.ui.value.ready); assertTrue("DIAL:A" in app.getSharedPreferences("streaming", Context.MODE_PRIVATE).getString("selected", "")!!)
        // Ohne Stern wählt sich nichts, auch nicht nach einer Wahl von Hand.
        val free = start(a.localPort, gone, both, "[]")
        val tv = free.ui.value.selected.single(); free.setStandard(tv, false); free.select(listOf(tv))
        assertFalse(tv.key in free.ui.value.standard); assertFalse(tv.key in TvRemote(app).ui.value.standard)
        a.close(); b.close()
    }

    /** Nachgebautes MyAnimeList mit veränderlichem Stand. */
    private class FakeMal(var more: String = "", val refuse: (String) -> Boolean = { false }, val sent: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())) {
        /** Nur der eingetragene Stand, ohne Beginn und Ende. */
        val counts get() = sent.toList().filter { "episodes=" in it }.map { it.replace(Regex("&(start|finish)_date=[^&]*"), "") }
        val watched = java.util.concurrent.ConcurrentHashMap(mapOf(1 to 4, 2 to 0, 3 to 0))
        private val names = mapOf(1 to "Alpha", 2 to "Beta Final", 3 to "Alpha Part 2")
        private fun node(id: Int) = """{"id":$id,"title":"${names[id]}","num_episodes":12,"media_type":"tv","start_date":"2020-01-01"${if (watched[id]!! > 0) ""","my_list_status":{"status":"${if (watched[id] == 12) "completed" else "watching"}","num_episodes_watched":${watched[id]}$more}""" else ""}}"""
        val server = java.net.ServerSocket(0).also { server -> kotlin.concurrent.thread(isDaemon = true) { runCatching { while (true) server.accept().use { c ->
            val input = c.getInputStream().bufferedReader(); val first = input.readLine(); var size = 0
            while (true) { val h = input.readLine(); if (h.isEmpty()) break; if (h.startsWith("content-length:", true)) size = h.substringAfter(':').trim().toInt() }
            val body = String(CharArray(size) { input.read().toChar() }); val id = Regex("/anime/([0-9]+)").find(first)?.groupValues?.get(1)?.toInt()
            val answer = when {
                "token" in first -> """{"access_token":"A","refresh_token":"R","expires_in":9999}"""
                refuse(first) -> ""
                first.startsWith("PUT") -> { sent += "$id $body"; Regex("episodes=([0-9]+)").find(body)?.let { watched[id!!] = it.groupValues[1].toInt() }; "{}" }
                "related_anime" in first -> if (id == 1) """{"id":1,"related_anime":[{"node":{"id":2},"relation_type":"side_story"},{"node":{"id":3},"relation_type":"sequel"}]}""" else "{}"
                id != null -> node(id)
                "q=" in first -> """{"data":[{"node":${node(1)}},{"node":${node(2)}},{"node":${node(3)}}]}"""
                else -> """{"data":[]}"""
            }.toByteArray()
            if (refuse(first)) c.getOutputStream().write("HTTP/1.1 307 X\r\nLocation: https://anderswo.example/login?x=1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            else c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${answer.size}\r\nConnection: close\r\n\r\n".toByteArray() + answer)
        } } } }
        val url = "http://127.0.0.1:${server.localPort}"
    }
    private fun until(what: () -> Any?, ok: () -> Boolean) { val end = System.nanoTime() + 5_000_000_000; while (!ok() && System.nanoTime() < end) Thread.sleep(10); assertTrue(what().toString(), ok()) }

    @Test fun `Crunchyroll-Abgleich fragt einmal und laeuft dann von selbst`() {
        val mal = FakeMal(); val list = AnimeList(app) { betterstreaming.core.MyAnimeList(it, mal.url, mal.url) }
        list.begin("0123456789abcdef"); list.finish("betterstreaming://mal?code=C"); until({ list.ui.value }) { list.ui.value.connected }
        fun row(season: String, series: String, title: String, number: Int, episode: Int) = org.json.JSONObject().put("season", season).put("series", series).put("title", title).put("number", number).put("episode", episode).put("played", "2026-12-01").put("watched", true)
        var profile = "P"; var rows = listOf(row("GA", "Alpha", "Alpha", 1, 6), row("GB", "Beta", "Season 4", 4, 3)); val asked = mutableListOf<Boolean>()
        fun history() = CrunchyHistory(profile, org.json.JSONArray(rows), mapOf("GA" to 1))
        val sync = CrunchySync(app, list) { _, since -> asked += since.isEmpty(); history() }
        assertTrue(sync.sync()); assertTrue(asked.isEmpty())
        sync.connect(history()); until({ sync.ui.value }) { sync.ui.value.last > 0 && !sync.ui.value.busy }
        // Erst Vorschau, noch nichts geschrieben.
        assertTrue(mal.sent.isEmpty()); assertEquals(listOf(6), sync.ui.value.plan.map { it.episode }); assertEquals(listOf("GB"), sync.ui.value.open.map { it.season })
        // Zwischenzeitlich weiter geschaut: nichts fällt zurück.
        mal.watched[1] = 8
        sync.agree(); until({ sync.ui.value }) { sync.ui.value.plan.isEmpty() && !sync.ui.value.busy }
        assertTrue(mal.counts.toString(), mal.counts.isEmpty())
        rows = listOf(row("GA", "Alpha", "Alpha", 1, 9)); assertTrue(sync.sync())
        assertEquals(listOf("1 num_watched_episodes=9&status=watching"), mal.counts.toList()); assertEquals(listOf(true, true), asked) // Nach der Zustimmung einmal ganz, für Beginn und Ende.
        // Die offene Staffel bleibt, auch über einen Neustart; einmal zugeordnet zählt sie weiter.
        assertEquals(listOf("GB"), CrunchySync(app, list) { _, _ -> history() }.ui.value.open.map { it.season })
        sync.assign(sync.ui.value.open.single(), betterstreaming.core.Anime(2, "Beta Final", null, 0, 12, ""), 1); until({ sync.ui.value }) { sync.ui.value.open.isEmpty() && !sync.ui.value.busy }
        rows = listOf(row("GB", "Beta", "Season 4", 4, 14)); sync.sync()
        assertEquals(listOf("2 num_watched_episodes=1&status=watching&start_date=2026-12-01", "2 num_watched_episodes=12&status=completed&finish_date=2026-12-01"), mal.sent.filter { it.startsWith("2 ") })
        sync.sync(); assertEquals(3, mal.counts.size)
        // Fremdes Profil wird nicht übernommen.
        profile = "Q"; rows = listOf(row("GA", "Alpha", "Alpha", 1, 11)); assertTrue(sync.sync()); assertTrue(sync.ui.value.signIn); assertEquals(3, mal.counts.size); assertTrue("anderes Profil" in sync.ui.value.problem!!)
        sync.disconnect(); list.disconnect(); mal.server.close()
    }

    @Test fun `Crunchyroll vor MyAnimeList verbunden traegt danach trotzdem ein`() {
        val mal = FakeMal(); val list = AnimeList(app) { betterstreaming.core.MyAnimeList(it, mal.url, mal.url) }
        list.disconnect(); app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE).edit().clear().commit()
        val row = org.json.JSONObject().put("season", "GA").put("series", "Alpha").put("title", "Alpha").put("number", 1).put("episode", 9).put("played", "2026-12-01").put("watched", true)
        val history = CrunchyHistory("P", org.json.JSONArray(listOf(row)), mapOf("GA" to 1)); var asked = 0
        val sync = CrunchySync(app, list) { _, _ -> asked++; history }
        // Nur für „Weiterschauen“ angemeldet: nichts wird gelesen oder als erledigt gemerkt.
        sync.connect(history); assertTrue(sync.sync()); assertTrue(sync.ui.value.connected); assertEquals(0, asked); assertEquals(0L, sync.ui.value.last)
        list.begin("0123456789abcdef"); list.finish("betterstreaming://mal?code=C"); until({ list.ui.value }) { list.ui.value.connected }
        sync.refresh(); until({ sync.ui.value }) { sync.ui.value.plan.isNotEmpty() && !sync.ui.value.busy }
        assertEquals(listOf(9), sync.ui.value.plan.map { it.episode }); assertTrue(mal.sent.isEmpty())
        sync.agree(); until({ mal.counts }) { mal.counts.isNotEmpty() }
        assertEquals(listOf("1 num_watched_episodes=9&status=watching"), mal.counts.toList())
        until({ sync.ui.value }) { !sync.ui.value.busy }; sync.disconnect(); list.disconnect(); mal.server.close()
    }

    @Test fun `Antwort der Crunchyroll-Seite`() {
        assertNull(CrunchyPage.parse("{}")); assertTrue(runCatching { CrunchyPage.parse("""{"error":"Antwort 401"}""") }.isFailure)
        val h = CrunchyPage.parse("""{"profile":"P","rows":[{"season":"G1","series":"Alpha","episode":3}],"starts":{"G1":1,"a/b":2}}""")!!
        assertEquals("Alpha, Folge 3", h.latest); assertEquals(mapOf("G1" to 1), h.starts)
        assertTrue("new Set([\"G1\"]), lookup = [], since = ''," in CrunchyPage.script(setOf("G1", "\"]);x"), "';x"))
        assertTrue("since = '2026-12-01T00:00:00Z'," in CrunchyPage.script(emptySet(), "2026-12-01T00:00:00Z")); assertTrue("since = '9999-12-31'," in CrunchyPage.script(emptySet(), CrunchyPage.LATEST))
        assertEquals(300, CrunchyPage.alive("""{"alive":300}""")); assertNull(CrunchyPage.alive("""{"profile":"P"}"""))
    }

    @Test fun `Durchgezaehlte Staffel landet in Teil 2 und alte Zuordnung wird berichtigt`() {
        val mal = FakeMal(); val list = AnimeList(app) { betterstreaming.core.MyAnimeList(it, mal.url, mal.url) }
        list.begin("0123456789abcdef"); list.finish("betterstreaming://mal?code=C"); until({ list.ui.value }) { list.ui.value.connected }
        // Stand vor dem Update: Folge 14 lag notgedrungen auf Teil 1, Folge 12.
        app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE).edit().clear().putString("profile", "P").putBoolean("agreed", true).putString("rule:GA", "1:2").putInt("done:GA", 14).commit()
        var episode = 14
        val sync = CrunchySync(app, list) { _, _ -> CrunchyHistory("P", org.json.JSONArray(listOf(org.json.JSONObject().put("season", "GA").put("series", "Alpha").put("title", "Alpha").put("number", 1).put("episode", episode).put("played", "2026-12-01").put("watched", true))), mapOf("GA" to 1)) }
        assertTrue(sync.sync()); assertEquals(listOf("1 num_watched_episodes=12&status=completed", "3 num_watched_episodes=2&status=watching"), mal.counts.toList())
        episode = 15; assertTrue(sync.sync()); assertEquals("3 num_watched_episodes=3&status=watching", mal.counts.last()); assertTrue(sync.ui.value.open.isEmpty())
        // Von Hand: Folge 19 auf Teil 1 gelegt, zählt in Teil 2 weiter. Ohne nächsten Teil gibt es eine klare Meldung statt eines falschen Eintrags.
        val seen = betterstreaming.core.Seen("GX", "Anders", "Anders", 1, 19, "2026-12-01", 1)
        fun pick(id: Int) = betterstreaming.core.MyAnimeList("x", mal.url, mal.url).find(betterstreaming.core.MalLogin("A", "R", 0), id)
        sync.assign(seen, pick(1), 19); until({ mal.counts }) { mal.counts.last() == "3 num_watched_episodes=7&status=watching" }; until({ sync.ui.value }) { !sync.ui.value.busy }
        val before = mal.counts.size; sync.assign(seen.copy(season = "GY"), pick(2), 19); until({ sync.ui.value }) { sync.ui.value.problem?.contains("passt nicht zu") == true && !sync.ui.value.busy }; assertFalse(sync.ui.value.signIn)
        assertEquals(before, mal.counts.size)
        sync.disconnect(); list.disconnect(); mal.server.close()
    }

    @Test fun `Ausgeblendete Staffel laesst sich zurueckholen`() {
        val mal = FakeMal(); val list = AnimeList(app) { betterstreaming.core.MyAnimeList(it, mal.url, mal.url) }
        list.begin("0123456789abcdef"); list.finish("betterstreaming://mal?code=C"); until({ list.ui.value }) { list.ui.value.connected }
        // In der alten Version mit dem X ausgeblendet, der Titel ist nicht gespeichert.
        val prefs = app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("profile", "P").putBoolean("agreed", true).putString("rule:GA", "-").commit()
        val asked = mutableListOf<Boolean>()
        val sync = CrunchySync(app, list) { _, since -> asked += since.isEmpty(); CrunchyHistory("P", org.json.JSONArray(listOf(org.json.JSONObject().put("season", "GA").put("series", "Alpha").put("title", "Alpha").put("number", 1).put("episode", 19).put("played", "2026-12-01").put("watched", true))), mapOf("GA" to 1)) }
        assertTrue(sync.sync()); assertTrue(mal.sent.isEmpty()); assertEquals(listOf("GA"), sync.ui.value.ruled.map { it.season }); assertTrue(sync.ignored(sync.ui.value.ruled.single()))
        assertTrue(sync.sync()); assertEquals(listOf(true, false), asked)
        sync.restore(sync.ui.value.ruled.single()); until({ mal.counts }) { mal.counts.size == 2 }; until({ sync.ui.value }) { !sync.ui.value.busy }
        assertEquals(listOf("1 num_watched_episodes=12&status=completed", "3 num_watched_episodes=7&status=watching"), mal.counts.toList())
        assertTrue(sync.ui.value.ruled.isEmpty() && sync.ui.value.open.isEmpty())
        // Ausblenden bleibt über einen Neustart hinweg umkehrbar.
        sync.ignore(betterstreaming.core.Seen("GZ", "Zeta", "Zeta", 1, 2, "2026-12-01", 1)); assertEquals(listOf("GZ"), CrunchySync(app, list) { _, _ -> error("") }.ui.value.ruled.map { it.season })
        sync.disconnect(); list.disconnect(); mal.server.close()
    }

    @Test fun `Wischgeste fuehrt in jedem Tab zurueck statt hinaus`() {
        ActivityScenario.launch(MainActivity::class.java).use {
            fun back() { compose.waitForIdle(); it.onActivity { a -> a.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }
            fun open(): Boolean { var caught = false; it.onActivity { a -> caught = !a.isFinishing }; return caught }
            compose.onNodeWithText("Web").performClick(); compose.onNodeWithText("Filme & Serien").performClick()
            // Erst die Suche, dann die vorige Seite, dann YouTube.
            compose.onNodeWithText("Suchen").performTextInput("Frieren"); back()
            compose.onNodeWithText("Frieren").assertDoesNotExist(); compose.onNodeWithText("Suchen").assertIsDisplayed()
            back(); compose.onNodeWithText("Adresse oder Suche").assertIsDisplayed()
            back(); compose.onNodeWithText("Adresse oder Suche").assertDoesNotExist(); compose.onNodeWithText("Suchen").assertDoesNotExist(); assertTrue(open())
            // Hin und her ergibt keine endlose Kette, und erst auf YouTube schließt die Geste die App.
            repeat(3) { compose.onNodeWithText("Filme & Serien").performClick(); compose.onNodeWithText("YouTube").performClick() }
            back(); assertTrue(open()); compose.onNodeWithText("Suchen").assertIsDisplayed()
            back(); assertTrue(open()); compose.onNodeWithText("Suchen").assertDoesNotExist()
            it.onActivity { a -> assertFalse(a.onBackPressedDispatcher.hasEnabledCallbacks()) }
        }
    }

    @Test fun `Aus einer Meldung geoeffnet fuehrt zurueck zu YouTube`() {
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).setAction(Watchlist.OPEN)).use {
            compose.onNodeWithText("Suchen").assertIsDisplayed(); compose.waitForIdle()
            it.onActivity { a -> a.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithText("Suchen").assertDoesNotExist(); assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, it.state)
        }
    }

    @Test fun `Sprachfassungen stehen nur einmal da und werden gemeinsam geregelt`() {
        val mal = FakeMal(); val list = AnimeList(app) { betterstreaming.core.MyAnimeList(it, mal.url, mal.url) }
        list.begin("0123456789abcdef"); list.finish("betterstreaming://mal?code=C"); until({ list.ui.value }) { list.ui.value.connected }
        fun row(season: String, series: String, title: String, episode: Int) = org.json.JSONObject().put("season", season).put("series", series).put("title", title).put("number", 1).put("episode", episode).put("played", "2026-12-01").put("watched", true)
        // So lag es vor dem Update: jede Fassung einzeln unter „Zuordnung fehlt“.
        val old = org.json.JSONArray(listOf(row("Z1", "Zeta", "Rest", 3), row("Z2", "Zeta", "Rest (German Dub)", 5), row("A2", "Alpha", "Season 1 Part 2", 8)))
        app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE).edit().clear().putString("profile", "P").putBoolean("agreed", true).putInt("first:A2", 7).putString("open", old.toString()).commit()
        var rows = listOf(row("Z1", "Zeta", "Rest", 3), row("Z2", "Zeta", "Rest (German Dub)", 5), row("A1", "Alpha", "Season 1 Part 2 (English Dub)", 9))
        val sync = CrunchySync(app, list) { _, _ -> CrunchyHistory("P", org.json.JSONArray(rows), emptyMap()) }
        assertEquals(2, sync.ui.value.open.size)
        sync.sync(); assertEquals(listOf("1 num_watched_episodes=9&status=watching"), mal.counts.toList()); assertEquals(listOf("Z2"), sync.ui.value.open.map { it.season })
        // Einmal ausgeblendet gilt für jede Fassung, auch für eine neue.
        sync.ignore(sync.ui.value.open.single()); rows = listOf(row("Z1", "Zeta", "Rest", 9), row("Z3", "Zeta", "Rest (French Dub)", 11)); sync.sync()
        assertTrue(sync.ui.value.open.isEmpty()); assertEquals(1, mal.counts.size)
        sync.restore(sync.ui.value.ruled.single()); until({ sync.ui.value }) { sync.ui.value.open.map { it.episode } == listOf(11) && !sync.ui.value.busy }
        sync.assign(sync.ui.value.open.single(), betterstreaming.core.MyAnimeList("x", mal.url, mal.url).find(betterstreaming.core.MalLogin("A", "R", 0), 2), 11); until({ sync.ui.value }) { sync.ui.value.open.isEmpty() && !sync.ui.value.busy }
        rows = listOf(row("Z1", "Zeta", "Rest", 12)); sync.sync(); assertEquals("2 num_watched_episodes=12&status=completed&finish_date=2026-12-01", mal.sent.last())
        sync.disconnect(); list.disconnect(); mal.server.close()
    }

    @Test fun `Weiterer Account wird einmal mit Vorschau uebernommen`() {
        val mal = FakeMal(); val list = AnimeList(app) { betterstreaming.core.MyAnimeList(it, mal.url, mal.url) }
        list.begin("0123456789abcdef"); list.finish("betterstreaming://mal?code=C"); until({ list.ui.value }) { list.ui.value.connected }
        fun row(season: String, series: String, episode: Int) = org.json.JSONObject().put("season", season).put("series", series).put("title", series).put("number", 1).put("episode", episode).put("played", "2026-12-01").put("watched", true)
        fun history(profile: String, vararg rows: org.json.JSONObject) = CrunchyHistory(profile, org.json.JSONArray(rows.toList()), emptyMap())
        app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE).edit().clear().putString("profile", "P").putBoolean("agreed", true).putString("open", org.json.JSONArray(listOf(row("OO", "Offen", 2))).toString()).commit()
        val second = history("Q", row("GA", "Alpha", 3), row("GB", "Beta Final", 7), row("GZ", "Zeta", 1)); val asked = mutableListOf<Boolean>()
        val sync = CrunchySync(app, list, { second }) { _, since -> asked += since.isEmpty(); history("P", row("GA", "Alpha", 6)) }
        sync.takeOver(history("P")); until({ sync.ui.value }) { sync.ui.value.problem?.contains("schon verknüpft") == true && !sync.ui.value.busy }
        // Alpha steht schon weiter und bekommt nur den Beginn, Beta ist neu, Zeta unklar. Geschrieben wird erst nach Zustimmung.
        sync.takeOver(second); until({ sync.ui.value }) { sync.ui.value.plan.isNotEmpty() && !sync.ui.value.busy }
        assertTrue(mal.sent.isEmpty()); assertTrue(sync.ui.value.extra); assertEquals(listOf(Triple("Alpha", 3, false), Triple("Beta Final", 7, true)), sync.ui.value.plan.map { Triple(it.anime.name, it.episode, it.count) })
        // Eine reine Datumsänderung wegzuklicken blendet die Serie nicht aus.
        sync.ui.value.plan.first().let { sync.drop(it); assertEquals(1, sync.ui.value.plan.size); assertFalse(sync.ignored(it.seen)) }; assertEquals(setOf("OO", "GZ"), sync.ui.value.open.map { it.season }.toSet())
        // Der normale Abgleich läuft derweil weiter und lässt die Vorschau stehen; er holt einmal alles, dann nur Neues.
        sync.sync(); sync.sync(); assertEquals(listOf(true, false), asked); assertEquals(listOf("1 num_watched_episodes=6&status=watching"), mal.counts.toList()); assertEquals(1, sync.ui.value.plan.size)
        sync.agree(); until({ sync.ui.value }) { sync.ui.value.plan.isEmpty() && !sync.ui.value.busy }
        assertEquals("2 num_watched_episodes=7&status=watching", mal.counts.last()); assertFalse(sync.ui.value.extra); assertTrue(sync.ui.value.connected)
        // Ein zweiter Durchlauf findet nichts Neues.
        sync.takeOver(second); until({ sync.ui.value }) { sync.ui.value.problem != null && !sync.ui.value.busy }; assertEquals(2, mal.counts.size)
        sync.disconnect(); list.disconnect(); mal.server.close()
    }

    @Test fun `Langer Verlauf wird ganz gelesen, danach nur das Neue`() {
        val mal = FakeMal(); val list = AnimeList(app) { betterstreaming.core.MyAnimeList(it, mal.url, mal.url) }
        list.begin("0123456789abcdef"); list.finish("betterstreaming://mal?code=C"); until({ list.ui.value }) { list.ui.value.connected }
        app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE).edit().clear().putString("profile", "P").putBoolean("agreed", true).commit()
        val asked = mutableListOf<String>(); var fail = true; var day = "2026-12-01T10:00:00Z"
        val sync = CrunchySync(app, list) { _, since ->
            asked += since; if (fail) error("weg")
            CrunchyHistory("P", org.json.JSONArray(listOf(org.json.JSONObject().put("season", "GA").put("series", "Alpha").put("title", "Alpha").put("number", 1).put("episode", 6).put("played", day).put("watched", true))), emptyMap())
        }
        // Ein Fehlschlag setzt keine Marke; erst ein vollständiger Lauf verkürzt den nächsten.
        sync.sync(); fail = false; sync.sync(); day = "2026-12-02T10:00:00Z"; sync.sync(); day = "2026-11-01T10:00:00Z"; sync.sync(); sync.sync()
        assertEquals(listOf("", "", "2026-12-01T10:00:00Z", "2026-12-02T10:00:00Z", "2026-12-02T10:00:00Z"), asked)
        // Anderes Profil: wieder von vorn.
        sync.connect(CrunchyHistory("P2", org.json.JSONArray(), emptyMap())); until({ asked }) { asked.size == 6 && !sync.ui.value.busy }; assertEquals("", asked.last())
        sync.disconnect(); list.disconnect(); mal.server.close()
    }

    @Test fun `Reiter trennen Filme, Serien und Listen, Einstellungen liegen hinter dem Zahnrad`() {
        ActivityScenario.launch(MainActivity::class.java).use {
            fun back() { compose.waitForIdle(); it.onActivity { a -> a.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }
            compose.onNodeWithText("Filme & Serien").performClick()
            compose.onNodeWithTag("titel").performScrollToNode(hasText("Was schauen wir?")); compose.onNodeWithText("MyAnimeList").assertDoesNotExist()
            compose.onNodeWithText("Filme").performClick(); compose.onNodeWithText("Neu bei deinen Diensten").assertExists(); compose.onNodeWithText("MyAnimeList").assertDoesNotExist()
            compose.onNodeWithText("Serien").performClick(); compose.onNodeWithTag("titel").performScrollToNode(hasText("MyAnimeList"))
            compose.onNodeWithText("Listen").performClick(); compose.onNodeWithText("Meine Filmlisten").assertExists(); compose.onNodeWithTag("titel").performScrollToNode(hasText("Für später"))
            compose.onNodeWithText("Einstellungen").assertDoesNotExist()
            compose.onNodeWithContentDescription("Einstellungen").performClick()
            for (name in listOf("Netflix", "Crunchyroll", "Claude", "Verwalten")) compose.onAllNodesWithText(name).onFirst().assertExists()
            back(); compose.onNodeWithContentDescription("Einstellungen schließen").assertDoesNotExist(); compose.onNodeWithText("Meine Filmlisten").assertExists()
        }
    }

    @Test fun `Offenes Fenster bleibt, wenn sich die Liste darueber verschiebt`() {
        val above = androidx.compose.runtime.mutableStateOf(1)
        app.getSharedPreferences("sections", Context.MODE_PRIVATE).edit().putBoolean("anime", true).commit()
        app.getSharedPreferences("mal", Context.MODE_PRIVATE).edit().putString("client", "0123456789abcdef").commit()
        ActivityScenario.launch(ComponentActivity::class.java).use {
            it.onActivity { a -> a.setContent { StreamingTheme { androidx.compose.foundation.lazy.LazyColumn {
                items(above.value) { androidx.compose.material3.Button({}) { androidx.compose.material3.Text("oben") } }
                item("anime") { AnimeSection((app as StreamingApp).anime) {} }
            } } } }
            compose.onNodeWithText("Mit MyAnimeList verbinden").performClick()
            compose.runOnIdle { above.value = 40 }; compose.waitForIdle()
            compose.onNodeWithText("Anmelden").performClick(); compose.waitForIdle()
            compose.onNodeWithText("myanimelist.net").assertExists()
        }
    }

    @Test fun `Eine abgelehnte Serie haelt den Abgleich nicht auf`() {
        var refuse = { l: String -> "q=Kaputt" in l }
        val mal = FakeMal(refuse = { refuse(it) }); val list = AnimeList(app) { betterstreaming.core.MyAnimeList(it, mal.url, mal.url, listOf(1)) }
        list.begin("0123456789abcdef"); list.finish("betterstreaming://mal?code=C"); until({ list.ui.value }) { list.ui.value.connected }
        fun row(season: String, series: String, episode: Int) = org.json.JSONObject().put("season", season).put("series", series).put("title", series).put("number", 1).put("episode", episode).put("played", "2026-12-01").put("watched", true)
        app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE).edit().clear().putString("profile", "P").putBoolean("agreed", true).commit()
        var rows = listOf(row("K", "Kaputt", 2), row("A", "Alpha", 6)); var later = 0
        val sync = CrunchySync(app, list, { CrunchyHistory("Q", org.json.JSONArray(rows), emptyMap()) }, later = { later++ }) { _, _ -> CrunchyHistory("P", org.json.JSONArray(rows), emptyMap()) }
        sync.sync()
        assertEquals(listOf("1 num_watched_episodes=6&status=watching"), mal.counts.toList()); assertEquals(listOf("K"), sync.ui.value.open.map { it.season })
        assertTrue(sync.ui.value.problem!!, sync.ui.value.problem!!.startsWith("1 Serie übersprungen")); assertTrue("307, Ziel anderswo.example/login" in sync.ui.value.skipped.getValue("kaputt|kaputt|1"))
        // Steht auch nach einem Neustart noch da, mit allem zum Eintragen von Hand.
        CrunchySync(app, list) { _, _ -> error("") }.let { again ->
            var read = ""; val now = again.ui.value; assertEquals(sync.ui.value.skipped, again.ui.value.skipped)
            app.getSharedPreferences("sections", Context.MODE_PRIVATE).edit().putBoolean("uebersprungen", true).commit()
            ActivityScenario.launch(ComponentActivity::class.java).use { s ->
                s.onActivity { it.setContent { StreamingTheme { CrunchyStatus(now, again, {}, onRead = { read = it }) {} } } }; compose.waitForIdle()
                compose.onNodeWithText("Übersprungen (1)").assertExists(); compose.onNodeWithText("Bis Folge 2, 01.12.2026").assertExists(); compose.onNodeWithText("Zuordnung fehlt", substring = true).assertDoesNotExist()
                compose.onNodeWithText("Eintragen").performClick(); compose.runOnIdle { assertTrue(read, read.startsWith("https://myanimelist.net/anime.php") && read.endsWith("Kaputt")) }
            }
        }
        assertFalse(sync.ui.value.signIn); assertTrue(sync.ui.value.last > 0); assertEquals(0, later)
        // Lehnt MyAnimeList alles ab, ist Schluss, aber der Verlauf gilt nicht als gelesen.
        val last = sync.ui.value.last; refuse = { "/anime" in it }; rows = (1..9).map { row("N$it", "Neu $it", 1) }; sync.sync()
        assertTrue(sync.ui.value.problem!!, "15 Minuten" in sync.ui.value.problem!!); assertFalse(sync.ui.value.signIn); assertEquals(last, sync.ui.value.last); assertEquals(1, later); assertTrue(sync.ui.value.open.any { it.season == "K" })
        sync.takeOver(CrunchyHistory("Q", org.json.JSONArray(), emptyMap())); until({ sync.ui.value }) { "später noch einmal" in sync.ui.value.problem.orEmpty() && !sync.ui.value.busy }; assertEquals(1, later)
        // Von Hand Eingetragenes ist erledigt, auch wenn MyAnimeList weiter ablehnt; ausgeblendet ist es nicht.
        sync.ui.value.open.first { it.season == "K" }.let { sync.settled(it); assertFalse(sync.ignored(it)); assertFalse(it.key in sync.ui.value.skipped) }
        // Danach geht es weiter, auch beim Schreiben Abgelehntes wird nachgeholt.
        rows = listOf(row("B", "Beta Final", 12)); refuse = { it.startsWith("PUT") }; sync.sync(); assertTrue(sync.ui.value.open.any { it.season == "B" }); assertTrue(sync.ui.value.skipped.keys.any { "beta" in it }); assertTrue(sync.ui.value.open.none { it.season == "K" })
        refuse = { false }; sync.sync(); assertEquals("2 num_watched_episodes=12&status=completed&start_date=2026-12-01&finish_date=2026-12-01", mal.sent.last()); assertTrue(sync.ui.value.open.none { it.season == "B" }); assertNull(sync.ui.value.problem); assertTrue(sync.ui.value.skipped.keys.none { "beta" in it })
        sync.disconnect(); list.disconnect(); mal.server.close()
    }

    @Test fun `IMDb-Wert oeffnet die Seite und Zurueck fuehrt wieder zum Titel`() {
        val t = title("i").copy(details = betterstreaming.core.Details(rating = 8.9, imdb = "tt22248376")); val opened = mutableListOf<String>()
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { TitleRow(t, false, false, {}, onImdb = { opened += it }, folds = true) { _, _ -> } } } }
            // Nur die IMDb-Zeile führt hinaus, die Eckdaten klappen auf.
            compose.onNodeWithText("Film, 2024", useUnmergedTree = true).performClick(); compose.runOnIdle { assertEquals(emptyList<String>(), opened) }
            compose.onNode(androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "aufgeklappt")).assertExists()
            compose.onNodeWithText("IMDb\u00a08,9").performClick(); compose.runOnIdle { assertEquals(listOf("https://www.imdb.com/title/tt22248376/"), opened) }
        }
        // Nur lesen: spielt nichts ab, fragt nicht nach einem Gerät, und Zurück verlässt die Seite in einem Schritt.
        val shared = androidx.compose.runtime.mutableStateOf<SharedPage?>(null); var picks = 0; var returns = 0
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            val main = app as StreamingApp
            s.onActivity { it.setContent { StreamingTheme { WebPage(true, shared.value, 0, main.remote, main.webCast, androidx.compose.ui.Modifier, { picks++ }, { returns++ }) {} } } }
            compose.runOnIdle { shared.value = SharedPage(opened[0], 1, play = false) }; compose.waitForIdle()
            compose.onNodeWithContentDescription("Seite schließen").assertIsDisplayed(); assertEquals(0, picks)
            s.onActivity { it.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle()
            assertEquals(1, returns); compose.onNodeWithText("Videos von Webseiten").assertIsDisplayed()
            // Geteilte Seiten spielen weiterhin von selbst, Zurück führt dort zur Startseite.
            compose.runOnIdle { shared.value = SharedPage("https://example.com/", 2) }; compose.waitForIdle(); assertEquals(1, picks)
            s.onActivity { it.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle(); assertEquals(1, returns)
        }
    }

    @Test fun `Letzter Tag je Serie wird einmal ganz geholt und bleibt gemerkt`() {
        val mal = FakeMal(); val list = AnimeList(app) { betterstreaming.core.MyAnimeList(it, mal.url, mal.url) }
        list.begin("0123456789abcdef"); list.finish("betterstreaming://mal?code=C"); until({ list.ui.value }) { list.ui.value.connected }
        // Stand vor dem Update: schon abgeglichen, aber ohne gemerkte Tage.
        app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE).edit().clear().putString("profile", "P").putBoolean("agreed", true).putString("newest", "2026-12-20T10:00:00Z").putInt("done:GA", 6).commit()
        fun row(day: String) = org.json.JSONObject().put("season", "GA").put("series", "Alpha").put("title", "Alpha").put("number", 1).put("episode", 6).put("played", day).put("watched", true)
        val asked = mutableListOf<String>(); var day = "2026-05-01T10:00:00Z"
        val sync = CrunchySync(app, list) { _, since -> asked += since; CrunchyHistory("P", org.json.JSONArray(listOf(row(day))), emptyMap()) }
        sync.sync(); day = "2026-04-01T10:00:00Z"; sync.sync()
        assertEquals(listOf("", "2026-12-20T10:00:00Z"), asked); assertTrue(mal.counts.isEmpty())
        assertEquals(mapOf("alpha" to "2026-05-01T10:00:00Z"), CrunchySync(app, list) { _, _ -> error("") }.ui.value.played)
        // Von Hand eingetragen zählt ebenfalls als gesehen.
        list.watched(betterstreaming.core.Anime(1, "Alpha", null, 4, 12, "watching"), 5); until({ list.ui.value }) { list.ui.value.byHand[1] == java.time.LocalDate.now().toString() }
        sync.disconnect(); list.disconnect(); mal.server.close()
    }

    @Test fun `Beginn und Ende kommen aus dem Verlauf, auch nachtraeglich`() {
        val mal = FakeMal(more = ""","updated_at":"2026-12-29T09:00:00+00:00","finish_date":"2026-12-29"""")
        val list = AnimeList(app) { betterstreaming.core.MyAnimeList(it, mal.url, mal.url) }
        list.begin("0123456789abcdef"); list.finish("betterstreaming://mal?code=C"); until({ list.ui.value }) { list.ui.value.connected }
        fun row(series: String, episode: Int, day: String) = org.json.JSONObject().put("season", "G" + series.take(4)).put("series", series).put("title", series).put("number", 1).put("episode", episode).put("played", day + "T20:00:00Z").put("watched", true)
        // Alpha steht schon ganz drin, mit dem Tag des Eintragens als Ende. Beta ist neu.
        mal.watched[1] = 12
        app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE).edit().clear().putString("profile", "P").putBoolean("agreed", true).putString("newest", "2026-12-20T10:00:00Z").putInt("done:GAlph", 12).commit()
        val rows = listOf(row("Alpha", 12, "2026-04-20"), row("Alpha", 1, "2026-03-01"), row("Beta Final", 2, "2026-05-02"), row("Beta Final", 1, "2026-05-01"))
        val sync = CrunchySync(app, list) { _, _ -> CrunchyHistory("P", org.json.JSONArray(rows), mapOf("GAlph" to 1, "GBeta" to 1)) }
        sync.sync(); assertNull(sync.ui.value.problem)
        assertEquals(setOf("1 start_date=2026-03-01&finish_date=2026-04-20", "2 num_watched_episodes=2&status=watching&start_date=2026-05-01"), mal.sent.toSet())
        // Einmal genügt.
        sync.sync(); assertEquals(2, mal.sent.size)
        sync.disconnect(); list.disconnect(); mal.server.close()
    }

    @Test fun `Belegte Tage ersetzen Geschaetztes, der zweite Account korrigiert nur nach vorn`() {
        val mal = FakeMal(more = ""","updated_at":"2026-12-01T09:00:00+00:00","start_date":"2015-01-01"""")
        val list = AnimeList(app) { betterstreaming.core.MyAnimeList(it, mal.url, mal.url) }
        list.begin("0123456789abcdef"); list.finish("betterstreaming://mal?code=C"); until({ list.ui.value }) { list.ui.value.connected }
        mal.watched[1] = 9
        app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE).edit().clear().putString("profile", "P").putBoolean("agreed", true).commit()
        fun row(episode: Int, day: String) = org.json.JSONObject().put("season", "GA").put("series", "Alpha").put("title", "Alpha").put("number", 1).put("episode", episode).put("played", day).put("watched", true)
        // Die ersten Folgen fehlen: Beginn ist die früheste bekannte.
        var rows = listOf(row(9, "2024-05-03"), row(8, "2024-05-02"))
        var old = listOf(row(2, "2021-02-02"), row(1, "2021-02-01"))
        val sync = CrunchySync(app, list, { CrunchyHistory("Q", org.json.JSONArray(old), mapOf("GA" to 1)) }) { _, _ -> CrunchyHistory("P", org.json.JSONArray(rows), mapOf("GA" to 1)) }
        sync.sync(); assertEquals(listOf("1 start_date=2024-05-02"), mal.sent.toList())
        sync.takeOver(CrunchyHistory("Q", org.json.JSONArray(), emptyMap())); until({ sync.ui.value }) { sync.ui.value.plan.isNotEmpty() && !sync.ui.value.busy }
        sync.ui.value.plan.single().let { assertFalse(it.count); assertEquals("2021-02-01", it.begun) }; assertEquals(1, mal.sent.size)
        sync.agree(); until({ sync.ui.value }) { sync.ui.value.plan.isEmpty() && !sync.ui.value.busy }; assertEquals("1 start_date=2021-02-01", mal.sent.last())
        // Neue Folgen schieben den Beginn nicht wieder nach hinten, und derselbe Account bringt nichts Neues.
        rows = listOf(row(10, "2026-12-29")); sync.sync(); assertEquals("1 num_watched_episodes=10&status=watching", mal.sent.last())
        sync.takeOver(CrunchyHistory("Q", org.json.JSONArray(), emptyMap())); until({ sync.ui.value }) { sync.ui.value.problem != null && !sync.ui.value.busy }; assertEquals(3, mal.sent.size)
        sync.disconnect(); list.disconnect(); mal.server.close()
    }

    @Test fun `Noch einmal gesehen verschiebt keine alten Daten`() {
        val mal = FakeMal(more = ""","updated_at":"2024-01-05T09:00:00+00:00","start_date":"2023-12-01","finish_date":"2024-01-04"""")
        val list = AnimeList(app) { betterstreaming.core.MyAnimeList(it, mal.url, mal.url) }
        list.begin("0123456789abcdef"); list.finish("betterstreaming://mal?code=C"); until({ list.ui.value }) { list.ui.value.connected }
        mal.watched[1] = 12
        app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE).edit().clear().putString("profile", "P").putBoolean("agreed", true).commit()
        fun row(episode: Int, day: String) = org.json.JSONObject().put("season", "GA").put("series", "Alpha").put("title", "Alpha").put("number", 1).put("episode", episode).put("played", day).put("watched", true)
        val sync = CrunchySync(app, list) { _, _ -> CrunchyHistory("P", org.json.JSONArray(listOf(row(12, "2026-04-20"), row(1, "2026-03-01"))), emptyMap()) }
        sync.sync(); assertTrue(mal.sent.toString(), mal.sent.isEmpty()); sync.disconnect(); list.disconnect(); mal.server.close()
    }

    @Test fun `Bewerten mit einem Tipp`() {
        val mal = FakeMal(); val list = AnimeList(app) { betterstreaming.core.MyAnimeList(it, mal.url, mal.url) }
        list.begin("0123456789abcdef"); list.finish("betterstreaming://mal?code=C"); until({ list.ui.value }) { list.ui.value.connected }
        val a = betterstreaming.core.Anime(1, "Alpha", null, 11, 12, "watching"); var given = 0
        list.watched(a, 12); until({ list.ui.value }) { list.ui.value.finished.size == 1 }
        assertTrue(mal.sent.last(), mal.sent.last().endsWith("status=completed&finish_date=" + java.time.LocalDate.now()))
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { RateDialog(a, { n -> given = n }) {} } } }; compose.waitForIdle()
            compose.onNodeWithText("Bewertung löschen").assertDoesNotExist(); compose.onNodeWithText("9").performClick(); compose.runOnIdle { assertEquals(9, given) }
        }
        list.rate(a, 9); until({ list.ui.value }) { list.ui.value.finished.single().score == 9 }; assertEquals("1 score=9", mal.sent.last())
        list.disconnect(); mal.server.close()
    }

    private fun install(id: String, name: String, vararg hosts: String) {
        val packages = shadowOf(app.packageManager); val part = android.content.ComponentName(id, "$id.Start")
        packages.addActivityIfNotPresent(part)
        packages.addIntentFilterForActivity(part, android.content.IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        hosts.forEach { h -> packages.addIntentFilterForActivity(part, android.content.IntentFilter(Intent.ACTION_VIEW).apply { addCategory(Intent.CATEGORY_DEFAULT); addCategory(Intent.CATEGORY_BROWSABLE); addDataScheme("https"); addDataAuthority(h, null) }) }
        @Suppress("DEPRECATION") packages.getInternalMutablePackageInfo(id).applicationInfo!!.nonLocalizedLabel = name
    }

    @Test fun `Am Handy oeffnet sich die App und nicht die Webseite`() {
        install("com.netflix.mediaclient", "Netflix", "www.netflix.com"); val activity = shadowOf(app as android.app.Application)
        assertTrue(PhoneApps.open(app, PhoneLink(Service.NETFLIX, "https://www.netflix.com/title/1")))
        activity.nextStartedActivity.let { assertEquals("com.netflix.mediaclient", it.`package`); assertEquals("https://www.netflix.com/title/1", it.dataString) }
        assertTrue(PhoneApps.open(app, PhoneLink(Service.NETFLIX)))
        activity.nextStartedActivity.let { assertNull(it.data); assertEquals("com.netflix.mediaclient", it.component?.packageName ?: it.`package`) }
        // Ohne App bleibt die Webseite.
        PhoneApps.open(app, PhoneLink(Service.TWITCH)); assertEquals("https://www.twitch.tv/", activity.nextStartedActivity.dataString)
    }

    @Test fun `Nur Chromecast gewaehlt fuehrt direkt in die App, eine Folge erst nach Tipp`() {
        val remote = TvRemote(app); remote.select(listOf(Tv("Schlafzimmer", Tv.Kind.CAST, "127.0.0.1:1")))
        remote.open(Service.NETFLIX, null); remote.ui.value.notice!!.let { assertTrue(it.direct); assertEquals(PhoneLink(Service.NETFLIX), it.phone); assertTrue(it.text, "Cast-Symbol" in it.text && "Schlafzimmer" in it.text) }
        remote.open(Service.CRUNCHYROLL, "https://www.crunchyroll.com/watch/G1", "https://www.crunchyroll.com/series/S1"); assertTrue(remote.ui.value.notice!!.direct); assertEquals("https://www.crunchyroll.com/series/S1", remote.ui.value.notice!!.phone!!.url)
        remote.open(Service.CRUNCHYROLL, "https://www.crunchyroll.com/watch/G1"); assertFalse(remote.ui.value.notice!!.direct)
    }

    @Test fun `Weiterschauen zeigt beide Dienste und behaelt bei Fehlern die letzte Liste`() {
        app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE).edit().clear().putString("profile", "P").commit(); app.getSharedPreferences("resume", Context.MODE_PRIVATE).edit().clear().commit()
        val rows = org.json.JSONArray("""[{"id":"G1","series":"Alpha","seriesId":"S1","episode":"5","title":"Turm","at":300,"of":1200}]"""); var fail: Exception? = null; var broken = false
        fun list() = ResumeList(app, { fail?.let { throw it }; CrunchyHistory("P", org.json.JSONArray(), emptyMap(), rows.takeIf { !broken }) }) { fail?.let { throw it }; NetflixPage.parse("""{"rows":[{"id":"11","series":"1","seriesTitle":"Dark","episode":"Lügen","at":600,"of":3000}],"art":{}}""")!! }
        val list = list(); list.connect(NetflixPage.parse("""{"rows":[],"art":{}}""")!!); list.refresh(); until({ list.ui.value }) { !list.ui.value.busy && list.ui.value.items[Service.NETFLIX]!!.isNotEmpty() }
        var picked: betterstreaming.core.Resume? = null
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { androidx.compose.foundation.layout.Column { ResumeSection(list) { r -> picked = r } } } } }; compose.waitForIdle(); compose.onNodeWithText("Weiterschauen").assertExists()
            compose.onNodeWithText("Dark").assertExists(); compose.onNodeWithText("Alpha").performClick(); compose.runOnIdle { assertEquals("https://www.crunchyroll.com/watch/G1", picked!!.url) }
        }
        broken = true; list.refresh(true); until({ list.ui.value }) { !list.ui.value.busy && Service.CRUNCHYROLL in list.ui.value.problem }; assertEquals("Alpha", list.ui.value.items[Service.CRUNCHYROLL]!!.single().title)
        fail = NetflixLoginException(); list.refresh(true); until({ list.ui.value }) { !list.ui.value.busy && list.ui.value.signIn.size == 2 }
        assertEquals("Dark", list.ui.value.items[Service.NETFLIX]!!.single().title); assertEquals("Alpha", list().ui.value.items[Service.CRUNCHYROLL]!!.single().title)
        list.disconnectNetflix(); assertEquals(setOf(Service.CRUNCHYROLL), list.ui.value.linked)
        assertNull(NetflixPage.parse("{}")); assertThrows(betterstreaming.core.LoungeException::class.java) { NetflixPage.parse("""{"error":"Antwort 404"}""") }
        app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun `Webseiten bekommen eine feste Hoehe`() {
        fun webs(v: android.view.View): List<android.webkit.WebView> = if (v is android.webkit.WebView) listOf(v) else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { webs(g.getChildAt(it)) } }.orEmpty()
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).setAction(MainActivity.WEB).putExtra(Intent.EXTRA_TEXT, "https://myanimelist.net/")).use { s ->
            compose.waitForIdle()
            s.onActivity { a ->
                val all = webs(a.window.decorView); assertTrue("${all.size}", all.any { shadowOf(it).lastLoadedUrl == "https://myanimelist.net/" })
                all.forEach { assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT, it.layoutParams.height) }
            }
        }
    }

    @Test fun `Fire TV nennt den wahren Grund`() {
        val dir = java.nio.file.Files.createTempDirectory("adb").toFile(); val a = java.io.File(dir, "k"); val b = java.io.File(dir, "k.pub")
        dadb.AdbKeyPair.generate(a, b); val key = dadb.AdbKeyPair.read(a, b)
        fun fail(port: Int): Exception = try { dadb.Dadb.create("127.0.0.1", port, key, 1_000, 700).use { it.shell("true") }; error("ging durch") } catch (e: dadb.AdbException) { e }
        fun answering(talk: (java.net.Socket) -> Unit): Exception = java.net.ServerSocket(0).use { server ->
            kotlin.concurrent.thread(isDaemon = true) { runCatching { while (true) talk(server.accept()) } }; fail(server.localPort)
        }
        fun packet(command: String, arg: Int, data: ByteArray): ByteArray {
            val c = java.nio.ByteBuffer.wrap(command.toByteArray()).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
            return java.nio.ByteBuffer.allocate(24 + data.size).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(c).putInt(arg).putInt(4096).putInt(data.size).putInt(data.sumOf { it.toInt() and 255 }).putInt(c.inv()).put(data).array()
        }
        val closed = java.net.ServerSocket(0).use { it.localPort }
        fail(closed).let { assertTrue(FireAccess.explain("TV", it), "ADB-Debugging ist aus" in FireAccess.explain("TV", it)); assertFalse(FireAccess.again(it)) }
        val open = mutableListOf<java.net.Socket>()
        answering { open += it }.let { assertTrue(FireAccess.explain("TV", it), "wartet auf deine Bestätigung" in FireAccess.explain("TV", it)); assertFalse(FireAccess.again(it)) }
        answering { it.getInputStream().read(); it.close() }.let { assertTrue(FireAccess.explain("TV", it), "abgebrochen" in FireAccess.explain("TV", it)); assertTrue(FireAccess.again(it)) }
        answering { open += it; repeat(3) { _ -> it.getOutputStream().write(packet("AUTH", 1, ByteArray(20))) } }.let { assertTrue(FireAccess.explain("TV", it), "abgelehnt" in FireAccess.explain("TV", it)); assertFalse(FireAccess.again(it)) }
        answering { open += it; it.getOutputStream().write(packet("CNXN", 0x01000000, "device::ro.product.name=x;".toByteArray())) }.let { assertTrue(FireAccess.explain("TV", it), "zu altes Fire OS" in FireAccess.explain("TV", it)); assertFalse(FireAccess.again(it)) }
        val far = dadb.AdbConnectException("Failed to connect to x", java.net.SocketTimeoutException()); assertTrue("selben WLAN" in FireAccess.explain("TV", far))
        assertEquals("Netflix fehlt", FireAccess.explain("TV", IllegalStateException("Netflix fehlt")))
        open.forEach { it.close() }; dir.deleteRecursively()
    }

    @Test fun `Crunchyroll-Serie aus der Suche geht dort weiter, wo man war`() {
        app.getSharedPreferences("crunchyseries", Context.MODE_PRIVATE).edit().clear().commit()
        var asked = 0; var answer: (Set<String>) -> Map<String, String> = { error("offline") }
        val series = CrunchySeries(app) { asked++; answer(it) }
        val begun = listOf(betterstreaming.core.Resume(Service.CRUNCHYROLL, "Alpha", "Folge 5", null, 0.2f, "https://www.crunchyroll.com/watch/G5", "https://www.crunchyroll.com/series/SA"))
        val first = "https://www.crunchyroll.com/watch/G1/der-anfang"; val other = "https://www.crunchyroll.com/watch/H1"
        assertEquals(first, series.find(first, begun)) // Ohne Antwort wie bisher.
        answer = { mapOf("G1" to "SA", "H1" to "SB", "X" to "böse/../") }; series.prepare(listOf(first, other)); assertEquals(2, asked)
        assertEquals("https://www.crunchyroll.com/watch/G5", series.find(first, begun)); assertEquals("https://www.crunchyroll.com/series/SB", series.find(other, begun))
        assertEquals("https://www.crunchyroll.com/series/SC", series.find("https://www.crunchyroll.com/series/SC", begun))
        assertEquals("gemerkt, nicht neu gefragt", 2, asked)
        assertTrue(CrunchyPage.script(emptySet(), CrunchyPage.LATEST, setOf("G1", "';x")).let { "lookup = [\"G1\"]" in it })
    }

    @Test fun `Leiste und Sperrbildschirm fuer Netflix und Co`() {
        val stick = Tv("Stick", Tv.Kind.DIAL, "http://10.0.0.9:8009/apps/YouTube", type = "Fire TV"); val remote = TvRemote(app); remote.select(listOf(stick))
        var asked = 0; var now: betterstreaming.core.FirePlaying? = betterstreaming.core.FirePlaying(Service.NETFLIX, betterstreaming.core.FirePlaying.State.PLAYING, "Dark", 65.0); var fail = false
        val fire = FireWatch(app, remote) { asked++; if (fail) error("weg"); now }
        fire.look(); assertEquals("ohne Freigabe keine Abfrage", 0, asked)
        app.getSharedPreferences("streaming", Context.MODE_PRIVATE).edit().putBoolean("adb:${stick.key}", true).commit()
        fire.look(); assertEquals("Dark", fire.ui.value!!.title); assertEquals("Netflix, Stick", fire.ui.value!!.line)
        // Ein einzelner Aussetzer lässt die Leiste stehen, der zweite nicht.
        fail = true; fire.look(); assertNotNull(fire.ui.value); fire.look(); assertNull(fire.ui.value); fail = false; now = null; fire.look(); assertNull(fire.ui.value)

        val pressed = mutableListOf<String>(); val shown = androidx.compose.runtime.mutableStateOf(FireUi(stick, betterstreaming.core.FirePlaying(Service.NETFLIX, betterstreaming.core.FirePlaying.State.PLAYING, "Dark", 65.0), android.os.SystemClock.elapsedRealtime()))
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { FirePlayer(shown.value, { k -> pressed += k.name }, { pressed += "toggle" }, { k, on -> pressed += k.name + on }) { pressed += "remote" } } } }
            compose.onNodeWithText("Dark").assertExists(); compose.onNodeWithText("1:05, Netflix, Stick").assertExists()
            for (b in listOf("Zurückspulen", "Pause", "Vorspulen", "Fernbedienung öffnen")) compose.onNodeWithContentDescription(b).performClick()
            compose.runOnIdle { assertEquals(listOf("REWIND", "toggle", "FORWARD", "remote"), pressed); pressed.clear() }
            // Halten spult bis zum Loslassen und zählt danach nicht noch als Tipp; der nächste Tipp zählt wieder.
            compose.onNodeWithContentDescription("Vorspulen").performTouchInput { down(center) }; compose.mainClock.advanceTimeBy(700); compose.waitForIdle()
            compose.runOnIdle { assertEquals(listOf("FORWARDtrue"), pressed) }
            compose.onNodeWithContentDescription("Vorspulen").performTouchInput { up() }; compose.waitForIdle()
            compose.onNodeWithContentDescription("Vorspulen").performClick()
            compose.runOnIdle { assertEquals(listOf("FORWARDtrue", "FORWARDfalse", "FORWARD"), pressed); shown.value = shown.value.copy(now = shown.value.now.copy(state = betterstreaming.core.FirePlaying.State.IDLE, title = null, position = null)) }
            compose.waitForIdle(); compose.onNodeWithText("Netflix").assertExists(); compose.onNodeWithContentDescription("Pause").assertDoesNotExist(); compose.onNodeWithContentDescription("Fernbedienung öffnen").assertExists()
        }
        val service = org.robolectric.Robolectric.buildService(FireService::class.java, Intent(app, FireService::class.java)).create().startCommand(0, 1)
        assertEquals(4, shadowOf(service.get()).lastForegroundNotification.actions.size); assertTrue(FireService.running); service.destroy(); assertFalse(FireService.running)
        // Der Helfer liegt übersetzt in der App.
        java.util.zip.ZipInputStream(app.assets.open("tvkeys.jar")).use { zip -> assertEquals("classes.dex", zip.nextEntry.name); assertTrue("betterstreaming/tv/Keys" in String(zip.readBytes(), Charsets.ISO_8859_1)) }
    }

    /** Fire TV, der nur Text kennt. [quick]: Der Helfer startet dort. */
    private class FakeStick(val quick: Boolean, val fragile: Boolean = false) : dadb.Dadb {
        val asked = mutableListOf<String>(); val typed = mutableListOf<String>(); var refuse = false
        override fun open(destination: String): dadb.AdbStream {
            val command = destination.substringAfter(':'); asked += command
            val out = okio.Buffer(); val got = okio.Buffer()
            fun say(id: Int, text: String) { out.writeByte(id).writeIntLe(text.length).writeUtf8(text) }
            if ("app_process" in command) { if (quick) { say(1, "ber"); say(1, "eit\n") } else { say(2, "Aborted"); out.writeByte(3).writeIntLe(1).writeByte(134) } }
            else { if ("echo da" in command) say(1, "da\n"); out.writeByte(3).writeIntLe(1).writeByte(0) }
            return object : dadb.AdbStream {
                override val source = object : okio.ForwardingSource(out) {
                    override fun read(sink: okio.Buffer, byteCount: Long): Long {
                        while (got.size > 5) { got.skip(1); typed += got.readUtf8(got.readIntLe().toLong()).trim(); if (fragile && typed.last() == "?") out.writeByte(3).writeIntLe(1).writeByte(1) else say(1, if (refuse) "0\n" else "1\n") }
                        return super.read(sink, byteCount)
                    }
                }.buffer()
                override val sink = got
                override fun close() = Unit
            }
        }
        override fun supportsFeature(feature: String) = true
        override fun close() = Unit
    }

    @Test fun `Schnelle Tasten mit Rueckfall`() {
        val stick = FakeStick(true); val line = FireLine(app, stick)
        line.keys().press(betterstreaming.core.FireKeys.Key.OK); line.keys().press(betterstreaming.core.FireKeys.Key.BACK)
        assertEquals(listOf("23", "4"), stick.typed); assertEquals("Der Helfer startet nur einmal", 2, stick.asked.size)
        line.seek("org.videolan.vlc", 61.5); assertEquals("=org.videolan.vlc:61500", stick.typed.last()); assertNull(line.media())
        stick.refuse = true; line.keys().press(betterstreaming.core.FireKeys.Key.UP); assertTrue(stick.asked.last().contains("input keyevent 19"))
        val weak = FakeStick(true, fragile = true); val again = FireLine(app, weak)
        assertNull(again.media()); again.keys().press(betterstreaming.core.FireKeys.Key.OK); assertNull(again.media())
        assertEquals("Tasten bleiben schnell, gefragt wird nur einmal", listOf("?", "23"), weak.typed); assertTrue(weak.asked.none { "keyevent" in it })
        val old = FakeStick(false); FireLine(app, old).keys().press(betterstreaming.core.FireKeys.Key.OK)
        assertTrue(old.typed.isEmpty()); assertTrue(old.asked.last().contains("input keyevent 23"))
    }

    @Test fun `Projectivy Update`() {
        assertTrue(Projectivy.newer("4.74", "4.73")); assertTrue(Projectivy.newer("4.100", "4.74")); assertFalse(Projectivy.newer("4.74", "4.74")); assertFalse(Projectivy.newer("4.74", "4.75")); assertTrue(Projectivy.newer("5.0", "4.74"))
        val url = "https://github.com/spocky/miproja1/releases/download/4.74/P.apk"
        assertEquals("4.74" to url, Projectivy.read("""{"tag_name":"4.74","assets":[{"browser_download_url":"https://example.com/x.apk"},{"browser_download_url":"$url"}]}"""))
        assertNull(Projectivy.read("""{"tag_name":"4.74","assets":[]}"""))
        val stick = Tv("Stick", Tv.Kind.DIAL, "http://10.0.0.9:8009/apps/YouTube", type = "Fire TV"); val remote = TvRemote(app)
        var here: String? = null; var problem: String? = null
        val p = Projectivy(app, remote, { "4.74" to url }, { here }) { _, _ -> problem?.let { error(it) }; here = "4.74" }
        p.look(stick); assertNull("ohne Projectivy kein Hinweis", p.ui.value)
        here = "4.73"; p.look(stick); assertEquals("Projectivy 4.74 für Stick", p.ui.value!!.text)
        problem = "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: x]"; p.install(p.ui.value!!); assertTrue(p.ui.value!!.text.contains("anderen Quelle")); assertFalse(p.ui.value!!.busy); assertEquals("4.73", here)
        problem = null; p.install(p.ui.value!!); assertNull(p.ui.value); assertTrue(remote.ui.value.notice!!.text.contains("4.74 ist auf Stick installiert"))
        var pressed = 0
        ActivityScenario.launch(ComponentActivity::class.java).use { a ->
            a.onActivity { it.setContent { StreamingTheme { LauncherBar(LauncherUi(stick, "4.74", url)) { pressed++ } } } }
            compose.onNodeWithText("Aktualisieren").performClick(); compose.runOnIdle { assertEquals(1, pressed) }
        }
    }

    @Test fun `Anmeldefenster im Web`() {
        for (u in listOf("https://accounts.google.com/gsi/select?x=1", "https://example.com/auth/google", "https://example.com/oauth2/authorize", "https://example.com/login")) assertTrue(u, SignInWindow.matches(u))
        for (u in listOf("https://example.com/redirect/123", "https://example.com/author/login-tricks/1".replace("login-tricks", "tricks"), "https://voe.example/e/abc")) assertFalse(u, SignInWindow.matches(u))
        val links = mutableListOf<String>(); val shown = mutableListOf<String?>(); val w = SignInWindow(app, { shown += it }) { links += it }
        fun ask(tap: Boolean = true): android.webkit.WebView? {
            val host = android.webkit.WebView(app); val t = host.WebViewTransport(); val m = android.os.Message.obtain(android.os.Handler(android.os.Looper.getMainLooper()), 1, t)
            return if (w.open(tap, m)) t.webView else null
        }
        assertNull("Werbung ohne Tipp", ask(tap = false))
        // Google: beginnt leer, wird dann zum Fenster, und schließt sich selbst.
        val google = ask()!!; val client = shadowOf(google).webViewClient; client.onPageStarted(google, "about:blank", null); assertNull(w.window.value)
        client.onPageStarted(google, "https://accounts.google.com/gsi/select", null); assertSame(google, w.window.value); assertEquals("https://accounts.google.com/gsi/select", shown.last())
        client.onPageStarted(google, "https://example.com/done", null); assertSame("Rückkehr bleibt im Fenster", google, w.window.value); assertTrue(links.isEmpty())
        shadowOf(google).webChromeClient.onCloseWindow(google); assertNull(w.window.value); assertNull(shown.last())
        // Ein gewöhnlicher Link geht in der Seite auf.
        val link = ask()!!; shadowOf(link).webViewClient.onPageStarted(link, "https://example.com/redirect/5", null); assertNull(w.window.value); assertEquals(listOf("https://example.com/redirect/5"), links)
    }

    @Test fun `Fernbedienung zeigt die Stelle`() {
        val stick = Tv("Stick", Tv.Kind.DIAL, "http://10.0.0.9:8009/apps/YouTube", type = "Fire TV")
        val ui = FireUi(stick, betterstreaming.core.FirePlaying(Service.CRUNCHYROLL, betterstreaming.core.FirePlaying.State.PAUSED, "Alpha", 754.0), 0)
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { FireRemote(listOf(stick), { _, _ -> }, fire = ui) {} } } }
            compose.onNodeWithText("12:34").assertExists(); compose.onNodeWithText("Alpha").assertExists()
        }
    }

    @Test fun `Zeitstrahl fuer Webvideos und Fernbedienung`() {
        val cast = (app as StreamingApp).webCast; val video = betterstreaming.core.WebVideo("https://a.b/1.mp4", "https://a.b/", "Mein Video")
        val ui = WebUi(video, "Stick", betterstreaming.core.MediaState(betterstreaming.core.MediaState.Status.PAUSED, 60.0, 600.0), 0, exact = true)
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { WebPlayer(ui, cast) } } }
            compose.onNodeWithText("1:00 / 10:00, Stick").assertExists(); compose.onNodeWithContentDescription("Stelle im Video").assertDoesNotExist()
            compose.onNodeWithText("Mein Video").performClick(); compose.waitForIdle(); compose.onNodeWithContentDescription("Stelle im Video").assertExists()
        }
        val sought = mutableListOf<Double>()
        ActivityScenario.launch(ComponentActivity::class.java).use { s ->
            s.onActivity { it.setContent { StreamingTheme { Timeline(60.0, 600.0) { t -> sought += t } } } }
            compose.onNodeWithContentDescription("Stelle im Video").performTouchInput { down(centerLeft); moveTo(center); up() }; compose.waitForIdle()
            compose.runOnIdle { assertEquals(300.0, sought.last(), 30.0) }
        }
        val service = org.robolectric.Robolectric.buildService(WebCastService::class.java, Intent(app, WebCastService::class.java)).create().startCommand(0, 1)
        assertNotNull(shadowOf(service.get()).lastForegroundNotification); service.destroy()
    }
}
