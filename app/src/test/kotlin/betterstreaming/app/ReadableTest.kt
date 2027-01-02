package betterstreaming.app

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class ReadableTest {
    @Test fun `Schrift wechselt auf dunklem und hellem Grund zu der Farbe, die lesbar bleibt`() {
        val light = Color(0xFFF1EADB); val dark = Color(0xFF16131C)
        assertEquals(light, readableOn(Color.Black))
        assertEquals(light, readableOn(Color(0xFF264840)))
        assertEquals(dark, readableOn(Color.White))
        assertEquals(dark, readableOn(Color(0xFFF2B59B)))
    }
}
