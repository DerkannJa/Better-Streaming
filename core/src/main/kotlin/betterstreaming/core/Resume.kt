package betterstreaming.core

import org.json.JSONArray
import org.json.JSONObject

/** Etwas zum Weiterschauen. [url] startet die Folge am Fernseher, [page] zeigt am Handy nur die Seite. [progress]: 0 bis 1, null wenn neu oder unbekannt. */
data class Resume(val service: Service, val title: String, val line: String, val image: String?, val progress: Float?, val url: String, val page: String) {
    companion object {
        private val ID = Regex("[A-Za-z0-9]{1,40}")
        private const val DONE = 0.9f
        private const val MOST = 12

        private fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }
        private fun JSONObject.text(key: String) = if (isNull(key)) "" else optString(key).trim()
        private fun image(url: String) = url.takeIf { it.startsWith("https://") }
        private fun share(at: Double, of: Double) = if (of > 0 && at > 0) (at / of).toFloat().coerceIn(0f, 1f) else null

        /** Crunchyroll führt die Liste selbst und nennt nach einer fertigen Folge schon die nächste. */
        fun crunchyroll(rows: JSONArray): List<Resume> = rows.objects().mapNotNull { r ->
            val id = r.text("id"); val series = r.text("seriesId"); val name = r.text("series").ifEmpty { r.text("title") }
            if (!ID.matches(id) || name.isEmpty() || r.optBoolean("done")) return@mapNotNull null
            val line = listOf(r.text("episode").let { if (it.isEmpty()) "" else "Folge $it" }, r.text("title").takeIf { it != name }.orEmpty()).filter { it.isNotEmpty() }.joinToString(": ")
            val url = "https://www.crunchyroll.com/watch/$id"
            Resume(Service.CRUNCHYROLL, name, line, image(r.text("image")), share(r.optDouble("at", 0.0), r.optDouble("of", 0.0)), url, if (ID.matches(series)) "https://www.crunchyroll.com/series/$series" else url)
        }.distinctBy { it.page }.take(MOST)

        /** Netflix nennt nur den Verlauf, neueste zuerst: je Serie zählt der jüngste Eintrag, fertige Filme fallen weg. „exact“: Folge und Stelle kommen vom Titel selbst und stimmen schon. */
        fun netflix(rows: JSONArray, art: JSONObject): List<Resume> = rows.objects().mapNotNull { r ->
            val id = r.text("id"); val series = r.text("series").takeIf { ID.matches(it) && it != "0" }
            val name = (if (series != null) r.text("seriesTitle") else "").ifEmpty { r.text("title") }
            if (!ID.matches(id) || name.isEmpty()) null else Triple(series ?: id, name, r)
        }.distinctBy { it.first }.mapNotNull { (key, name, r) ->
            val seen = share(r.optDouble("at", 0.0), r.optDouble("of", 0.0)); val show = key != r.text("id")
            // Fertiges führt der Verlauf oft wieder mit Stelle 0; ohne Stelle ist auch ein Film kein angefangener.
            val over = !r.optBoolean("exact") && (seen == null || seen >= DONE)
            if (over && !show) return@mapNotNull null
            val episode = if (show) listOf(r.text("season"), r.text("episode")).filter { it.isNotEmpty() }.joinToString(": ") else ""
            // „x“ davor: Die Seite nennt nur die Folge, nicht die Serie. Sonst macht Netflix über die Serie gestartet an der richtigen Folge weiter.
            val unknown = key.startsWith("x"); val target = if (unknown) r.text("id") else key
            val line = when { !over || episode.isEmpty() -> episode; unknown -> "Zuletzt: $episode"; else -> "Nächste Folge nach $episode" }
            Resume(Service.NETFLIX, name, line, image(art.text(key)), seen.takeIf { !over }, "https://www.netflix.com/watch/" + if (over) target else r.text("id"), "https://www.netflix.com/title/$target")
        }.take(MOST)
    }
}
