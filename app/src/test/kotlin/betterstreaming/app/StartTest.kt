package betterstreaming.app

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import betterstreaming.core.PlayerState
import betterstreaming.core.YouTubeLink
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
            compose.onNodeWithText("Filme & Serien").performClick()
            compose.onNodeWithText("Crunchyroll").assertIsDisplayed()
            compose.onNodeWithContentDescription("Gerät wählen").performClick()
            compose.onNodeWithText("Multishare").performClick()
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

    @Test fun `Platz des Cast-Symbols aus der Seite`() {
        assertEquals(CastSpot(96, false), CastSpot.parse("cast:96:false"))
        assertEquals(-1, CastSpot.parse("cast:-1:true")?.end)
        assertNull(CastSpot.parse("cast:x"))
    }
}
