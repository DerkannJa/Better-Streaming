package betterstreaming.core

import java.text.Normalizer
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Höchste gesehene Folge einer Staffel bei Crunchyroll. [first]: Nummer ihrer ersten Folge, denn manche Staffeln
 * zählen die vorige weiter; null, wenn unbekannt. [played]: Zeitpunkt, z. B. „2026-12-28T20:15:00Z“. [days]: Tag je gesehener Folge.
 */
data class Seen(val season: String, val series: String, val title: String, val number: Int, val episode: Int, val played: String, val first: Int?, val days: Map<Int, String> = emptyMap()) {
    /** Gleich für alle Sprachfassungen einer Staffel; Crunchyroll führt jede als eigene. */
    val key get() = "${CrunchyMatch.plain(series)}|${CrunchyMatch.plain(title)}|$number"
    val label get() = if (CrunchyMatch.plain(title).let { it.isEmpty() || CrunchyMatch.plain(series) in it }) title.ifBlank { series } else "$series: $title"
}

/** Ordnet Staffeln von Crunchyroll den Einträgen bei MyAnimeList zu. Im Zweifel lieber gar nicht als falsch. */
object CrunchyMatch {
    private val DUB = Regex("""\s*\([^)]*\b(dub|dubbed|sub|subbed)\b[^)]*\)""", RegexOption.IGNORE_CASE)
    private val ORDINAL = Regex("""\b(\d+)(?:st|nd|rd|th) season\b""")
    private val BARE = Regex("""season \d+( (part|cour) \d+)?""")
    private val FIRST = Regex("""(?:season 1)?(?: ?(?:part|cour) (\d+))?""")

    /** Vergleichsform: ohne Groß- und Kleinschreibung, Akzente, Satzzeichen und Synchronfassung. */
    fun plain(title: String): String = Normalizer.normalize(DUB.replace(title, ""), Normalizer.Form.NFKD).replace(Regex("\\p{M}"), "").lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().replace(ORDINAL) { "season ${it.groupValues[1]}" }.removeSuffix(" season 1")

    /** Suchbegriff bei MyAnimeList; null, wenn Crunchyroll die Staffel nicht eindeutig benennt. */
    fun query(seen: Seen): String? {
        val title = plain(seen.title); val series = plain(seen.series)
        val clean = DUB.replace(seen.title, "").trim()
        return when {
            title.isEmpty() || title == series -> seen.series.takeIf { seen.number <= 1 }
            FIRST.matches(title) -> seen.series
            BARE.matches(title) -> "${seen.series} $clean"
            else -> clean
        }
    }

    /** Der passende Eintrag und die dortige Folge, oder null. Die Folge kann hinter dem Ende liegen, siehe [parts]. */
    fun match(seen: Seen, found: List<Anime>): Pair<Anime, Int>? {
        fun named(name: String, kinds: Set<String> = SHOWS) = plain(name).let { p -> found.distinctBy { it.id }.filter { a -> a.kind in kinds && (a.names + a.name).any { plain(it) == p } } }.singleOrNull()
        query(seen)?.let(::named)?.let { anime ->
            // „Season 1 Part 3“ eines durchlaufenden Eintrags: nur sicher, wenn Crunchyroll dort weiterzählt.
            val part = FIRST.matchEntire(plain(seen.title))?.groupValues?.get(1)?.toIntOrNull() ?: 1
            if (part > 1) return if ((seen.first ?: 1) > 1) anime to seen.episode else null
            // Die erste Staffel zählt ab eins, auch wenn Crunchyroll nicht alle Folgen hat.
            val first = if (plain(seen.series).let { s -> (anime.names + anime.name).any { plain(it) == s } }) 1 else seen.first ?: 1
            return anime to seen.episode - maxOf(first, 1) + 1
        }
        // Ableger wie „Kaiju No. 8: Narumi's Week at Work“, bei Crunchyroll eine Staffel der Serie.
        if (plain(seen.title).isNotEmpty() && plain(seen.title) != plain(seen.series)) named("${seen.series} ${seen.title}", SHOWS + EXTRAS)?.let { return it to seen.episode - maxOf(seen.first ?: 1, 1) + 1 }
        // Dauerläufer wie One Piece: bei Crunchyroll in Staffeln zerlegt, bei MyAnimeList ein Eintrag ohne Ende.
        // Beendete ebenso, solange die Staffel mitten im Eintrag beginnt; eine echte zweite Staffel finge erst dahinter an.
        val first = seen.first ?: return null
        return named(seen.series)?.takeIf { if (it.total == 0) seen.number <= 1 || first > 1 else first in 2..it.total && seen.episode <= it.total }?.let { it to seen.episode }
    }

    /**
     * Verteilt die Folge auf geteilte Staffeln: Crunchyroll zählt bei „86“ bis 23 durch, MyAnimeList führt Teil 1 mit 11 und
     * Teil 2 mit 12 Folgen. Ergebnis: alle Teile bis zum aktuellen mit der dort erreichten Folge, oder null, wenn etwas unklar ist.
     */
    fun parts(seen: Seen, start: Anime, episode: Int, sequels: (Anime) -> List<Anime>): List<Pair<Anime, Int>>? {
        val done = mutableListOf<Pair<Anime, Int>>()
        var now = start; var rest = episode
        while (now.total in 1 until rest && done.size < 6) {
            done += now to now.total
            rest -= now.total
            now = sequels(now).filter { isPart(start, it) && done.none { (old) -> old.id == it.id } }.singleOrNull() ?: return null
        }
        return (done + (now to rest)).takeIf { fits(now, rest, seen) }
    }

    /**
     * Wie [parts], zählt aber auch die Staffeln vor [start] mit: Folge 48 von „Slime“ Staffel 2 ist nach 24 Folgen Staffel 1
     * die Folge 24 der zweiten. [episode]: Folge laut Crunchyrolls Staffelanfang oder, bei [chosen], von Hand eingetragen.
     */
    fun place(seen: Seen, start: Anime, episode: Int, chosen: Boolean, sequels: (Anime) -> List<Anime>, prequels: (Anime) -> List<Anime>): List<Pair<Anime, Int>>? {
        val before by lazy { before(start, prequels) }
        fun at(count: Int) = if (count < 1) null else parts(seen, start, count, sequels)
        val shift = seen.episode - episode
        return when {
            chosen -> at(episode) ?: before.mapNotNull { at(episode - it) }.singleOrNull()
            // Unbekannt, ob durchgezählt wird: nur wenn genau eine Lesart möglich ist.
            seen.first == null && seen.number > 1 -> if (before.isEmpty()) null else (listOf(0) + before).mapNotNull { at(seen.episode - it) }.singleOrNull()
            // Zwischenfolgen verschieben Crunchyrolls Anfang um eins oder zwei, die Summe der Vorgänger ist genauer.
            shift > 0 -> at(seen.episode - (before.filter { abs(it - shift) <= 2 }.minByOrNull { abs(it - shift) } ?: shift))
            else -> at(episode)
        }
    }

    /** Folgen vor [start]: eine Staffel zurück, zwei zurück und so weiter. */
    private fun before(start: Anime, prequels: (Anime) -> List<Anime>): List<Int> {
        val sums = mutableListOf<Int>(); val seen = mutableSetOf(start.id); var now = start
        repeat(8) {
            val all = prequels(now).filter { it.id !in seen }
            now = all.singleOrNull { it.kind in SHOWS } ?: all.singleOrNull() ?: return sums
            seen += now.id
            if (now.kind in SHOWS) { if (now.total == 0) return sums; sums += (sums.lastOrNull() ?: 0) + now.total }
        }
        return sums
    }

    /** Ob [next] nur ein weiterer Teil derselben Staffel ist und keine neue Staffel. */
    private fun isPart(start: Anime, next: Anime): Boolean {
        if (next.kind !in SHOWS) return false
        val base = (start.names + start.name).map { plain(it).replace(Regex(" (part|cour) 1$"), "") }.filter { it.isNotEmpty() }
        return (next.names + next.name).map(::plain).any { name -> base.any { name.startsWith("$it ") && PART.containsMatchIn(name.removePrefix(it)) && "season" !in name.removePrefix(it) } }
    }

    /** Ob es die Folge dort gibt und sie nicht vor der Erstausstrahlung gesehen wurde. */
    fun fits(anime: Anime, episode: Int, seen: Seen) = episode >= 1 && (anime.total == 0 || episode <= anime.total) &&
        (anime.start.isEmpty() || anime.start.take(7) <= seen.played.take(anime.start.length.coerceAtMost(7)))

    private val PART = Regex(""" (part|cour) (\d+|ii|iii|iv)\b| (\d+(st|nd|rd|th)|second|third) (part|cour)\b""")
    private val SHOWS = setOf("tv", "ona", "")
    private val EXTRAS = setOf("special", "tv_special", "ova")

    /** Antwort der Seite: `{"rows":[…],"starts":{…}}`. Halb gesehene Folgen und Extras ohne ganze Nummer fallen weg. */
    fun read(rows: JSONArray, starts: Map<String, Int>): List<Seen> = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.mapNotNull { r ->
        val season = r.optString("season"); val episode = r.optInt("episode")
        if (!r.optBoolean("watched") || !ID.matches(season) || episode < 1 || r.optString("series").isBlank()) null
        else Seen(season, r.getString("series"), r.optString("title"), r.optInt("number", 1), episode, r.optString("played"), starts[season],
            r.optJSONObject("days")?.let { d -> d.keys().asSequence().filter { it.toIntOrNull() != null }.associate { it.toInt() to d.getString(it) } } ?: day(r.optString("played"))?.let { mapOf(episode to it) }.orEmpty())
    }.groupBy { it.season }.map { (_, all) -> all.maxBy { it.episode }.copy(days = days(all)) }

    /** Je Folge zählt der früheste Tag. */
    private fun days(all: List<Seen>): Map<Int, String> = all.flatMap { it.days.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.min() }
    private val DAY = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    /** Kalendertag vor Ort; Crunchyroll nennt Weltzeit, spät abends wäre das sonst der falsche Tag. */
    private fun day(played: String): String? = runCatching { OffsetDateTime.parse(played).atZoneSameInstant(ZoneId.systemDefault()).toLocalDate().toString() }.getOrNull() ?: played.take(10).takeIf(DAY::matches)

    /** Je Teil der früheste belegte Tag, auch wenn die ersten Folgen fehlen, und der Tag der letzten Folge. [parts] wie von [place]. */
    fun dates(seen: Seen, parts: List<Pair<Anime, Int>>): List<Pair<String?, String?>> {
        var before = seen.episode - parts.sumOf { it.second }
        return parts.map { (anime, reached) ->
            val begun = seen.days.filterKeys { it in before + 1..before + reached }.values.minOrNull(); val ended = if (anime.total in 1..reached) seen.days[before + anime.total] else null
            before += reached
            begun to ended
        }
    }

    /** Fasst die Sprachfassungen einer Staffel zusammen; es zählt die weiteste Folge. */
    fun merge(all: List<Seen>): List<Seen> = all.groupBy { it.key }.values.map { same ->
        same.maxBy { it.episode }.let { top -> top.copy(first = top.first ?: same.mapNotNull { it.first }.minOrNull(), days = days(same)) }
    }

    /** Letzter Tag je Serie, auch bei nur angefangenen Folgen. */
    fun played(rows: JSONArray): Map<String, String> = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
        .map { plain(it.optString("series")) to it.optString("played") }.filter { it.first.isNotEmpty() && it.second.isNotEmpty() }
        .groupBy({ it.first }, { it.second }).mapValues { it.value.max() }

    /** Wann zuletzt etwas aus der Serie von [anime] lief, egal welche Staffel. */
    fun last(anime: Anime, played: Map<String, String>): String? {
        val names = (anime.names + anime.name).map(::plain)
        return played.filterKeys { s -> names.any { it == s || it.startsWith("$s ") } }.values.maxOrNull()
    }

    val ID = Regex("[A-Za-z0-9]{1,40}")

    fun write(seen: Seen): JSONObject = JSONObject().put("season", seen.season).put("series", seen.series).put("title", seen.title).put("number", seen.number)
        .put("episode", seen.episode).put("played", seen.played).put("watched", true).put("days", JSONObject(seen.days.mapKeys { "${it.key}" }))
}
