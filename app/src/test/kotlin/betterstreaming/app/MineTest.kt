package betterstreaming.app

import betterstreaming.core.Episode
import betterstreaming.core.Service
import betterstreaming.core.Title
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MineTest {
    private fun title(vararg offers: Service) = Title("t", "Serie", 2020, true, null, offers.associateWith { "https://example.org/${it.name}" })

    @Test fun `Abgewaehlte Dienste fallen weg und ohne Angebot bleibt der Titel`() {
        assertEquals(setOf(Service.DISNEY), title(Service.NETFLIX, Service.DISNEY).without(setOf(Service.NETFLIX)).offers.keys)
        assertEquals(emptySet<Service>(), title(Service.NETFLIX).without(setOf(Service.NETFLIX)).offers.keys)
        assertEquals(0, listOf(title(Service.NETFLIX)).mine(setOf(Service.NETFLIX)).orEmpty().size)
    }

    @Test fun `Folgenstand zaehlt weiter und beginnt mit einer neuen Staffel von vorn`() {
        assertEquals(Episode(1, 1), upcoming(null))
        assertEquals(Episode(1, 5), upcoming(Episode(1, 4)))
        assertEquals(Episode(2, 1), nextSeason(Episode(1, 9)))
        assertEquals(Episode(1, 1), nextSeason(null))
        assertEquals(Episode(2, 7), parseEpisode("2:7"))
        assertNull(parseEpisode("kaputt"))
        assertNull(parseEpisode("2"))
    }
}
