package betterstreaming.app

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import betterstreaming.core.Resume

/**
 * Die Titelsuche kennt von Crunchyroll-Serien meist nur die erste Folge. Hier wird daraus die Serie:
 * Angefangenes geht dort weiter, wo man war, alles andere öffnet die Serienseite.
 */
class CrunchySeries(app: Context, private val ask: (Set<String>) -> Map<String, String> = { CrunchyPage.series(app, it) }) {
    private val prefs = app.getSharedPreferences("crunchyseries", Context.MODE_PRIVATE)

    private fun episode(url: String) = WATCH.find(url)?.groupValues?.get(1)

    /** Blockiert. Läuft schon eine Abfrage, wird auf sie gewartet. */
    @Synchronized
    fun prepare(urls: Collection<String>) {
        val missing = urls.mapNotNull(::episode).filterNot(prefs::contains).toSet()
        if (missing.isEmpty()) return
        try {
            val found = ask(missing).filter { (id, series) -> id in missing && ID.matches(series) }
            prefs.edit { found.forEach { (id, series) -> putString(id, series) } }
        } catch (e: Exception) { Log.w("BetterStreaming", "Crunchyroll-Serien", e) }
    }

    /** Blockiert. Ohne Antwort bleibt es bei [url]. */
    fun find(url: String, begun: List<Resume>): String {
        val id = episode(url) ?: return url
        prepare(listOf(url))
        val page = "https://www.crunchyroll.com/series/" + (prefs.getString(id, null) ?: return url)
        return begun.firstOrNull { it.page == page }?.url ?: page
    }

    private companion object {
        val ID = Regex("[A-Z0-9]{1,40}")
        val WATCH = Regex("""^https://www\.crunchyroll\.com/(?:[a-z]{2}(?:-[a-z]{2})?/)?watch/([A-Z0-9]{1,40})(?=[/?#]|$)""")
    }
}
