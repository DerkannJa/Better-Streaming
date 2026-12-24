package glotze.app

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import glotze.core.PlayerState
import glotze.core.YouTubeLink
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
            compose.onNodeWithText("Fernseher wählen").assertIsDisplayed()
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
        assertFalse(RemoteUi().askFirst(link))
        assertTrue(RemoteUi(player = PlayerState("aaaaaaaaaaa", PlayerState.Status.PAUSED)).askFirst(link))
        assertEquals("1:02:03", clock(3723.0))
    }
}
