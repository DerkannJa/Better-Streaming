package betterstreaming.core

import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import org.json.JSONArray
import org.json.JSONObject

/** Eine Filmliste nach freiem Wunsch. [missing]: Titel, die der Katalog nicht kennt. */
data class MadeList(val name: String, val titles: List<Title>, val missing: List<String> = emptyList())

/** [count]: gewünschte Anzahl, 0 bei vollständigen Reihen. */
data class Answer(val name: String, val count: Int, val titles: List<Wanted>)

/** Was Claude nennt, noch ohne Zuordnung im Katalog. [name]: englischer Titel. */
data class Wanted(val name: String, val german: String, val year: Int, val series: Boolean)

/** Wunsch, der sich ohne Claude erfüllen lässt: Bestenliste nach Genre und Jahren. Länder gehören nicht dazu: Im Katalog zählt auch „Fight Club“ als deutsch. */
data class Ranking(val count: Int = 50, val series: Boolean = false, val genre: String? = null, val from: Int? = null, val to: Int? = null, val country: String? = null) {
    companion object {
        private val GENRES = mapOf(
            "act" to "action|actionfilme", "ani" to "anime|animes|animation|animations|animationsfilme|trickfilme|zeichentrickfilme", "cmy" to "komödie|komödien|comedy|comedys|lustige|lustigsten",
            "crm" to "krimi|krimis|gangster|gangsterfilme|mafia|mafiafilme", "doc" to "doku|dokus|dokumentation|dokumentationen|dokumentarfilme", "drm" to "drama|dramen", "fml" to "familie|familien|familienfilme|kinder|kinderfilme",
            "fnt" to "fantasy|fantasyfilme|fantasie", "hst" to "historische|historischen|historienfilme|geschichtsfilme", "hrr" to "horror|horrorfilme|grusel|gruselfilme|gruseligsten", "msc" to "musik|musicals|musikfilme|musical",
            "rma" to "liebe|liebesfilme|romantik|romantische|romantischen|romanzen", "scf" to "scifi|sciencefiction|sciencefictionfilme|scififilme", "spt" to "sport|sportfilme", "trl" to "thriller", "war" to "krieg|kriegs|kriegsfilme|antikriegsfilme", "wsn" to "western|westernfilme",
        ).flatMap { (code, words) -> words.split("|").map { it to code } }.toMap()
        private val FILLER = ("top die der das den dem ein eine einer beste besten bester bestes alle aller allen zeiten zeit ever film filme filmen serie serien man gesehen haben muss musst sollte sollten soll sehen see must have " +
            "liste list ich du jeder jede jeden mir gib zeig mach erstelle bitte von aus in für und nach best movies movie of all time top100 top50 bewertet bewerteten bewertete imdb unbedingt mal klassiker meisten gut gute guten jahre jahren jahr").split(" ").toSet()

        /** Null, sobald ein Wort vorkommt, das hier niemand versteht. Lieber gar keine Liste als eine falsche. */
        fun parse(wish: String): Ranking? {
            var r = Ranking(); var genres = emptySet<String>(); var best = false
            val text = wish.lowercase().replace(Regex("sci(ence)?[- ]?fi(ction)?")) { "scifi" }.replace(Regex("top(\\d)"), "top $1")
            for (word in Regex("[\\p{L}\\d]+").findAll(text).map { it.value }) {
                val number = word.toIntOrNull(); val decade = Regex("(\\d{2}|\\d{4})er").matchEntire(word)?.groupValues?.get(1)?.toInt()
                when {
                    decade != null -> { val start = if (decade >= 1900) decade else if (decade >= 30) 1900 + decade else 2000 + decade; r = r.copy(from = start, to = start + 9) }
                    number != null && number in 1900..2100 -> r = r.copy(from = minOf(number, r.from ?: number), to = maxOf(number, r.to ?: number))
                    number != null -> { if (number !in 1..500) return null; r = r.copy(count = number.coerceAtMost(100)) }
                    word in GENRES -> genres = genres + GENRES.getValue(word)
                    word !in FILLER -> return null
                }
                if (word.startsWith("anime") ) r = r.copy(country = "JP")
                if (word.startsWith("serie")) r = r.copy(series = true)
                if (word.startsWith("best") || word.startsWith("top") || word == "muss" || word == "must" || word.startsWith("bewertet") || word.endsWith("sten")) best = true
            }
            // „alle Horrorfilme“ ist keine Bestenliste, aber eine sinnvolle Auswahl davon. Ganz ohne Angaben ist es kein Wunsch.
            if (genres.size > 1 || !best && genres.isEmpty() && r.from == null) return null
            return r.copy(genre = genres.firstOrNull())
        }
    }
}

/** Macht aus einem Satz eine Filmliste. Mit Schlüssel fragt es Claude, ohne gehen Bestenlisten nach IMDb-Wert. */
class ListMaker(private val search: TitleSearch = TitleSearch(), private val claude: Claude = Claude()) {
    fun make(wish: String, key: String?): MadeList {
        val ranking = Ranking.parse(wish)
        if (key == null) return ranking?.let { rank(wish, it) } ?: throw NeedsKeyException()
        val first = try { claude.list(wish, key) } catch (e: Exception) {
            // Ist Claude nicht erreichbar oder das Guthaben leer, hilft oft noch die einfache Liste.
            return ranking?.let { rank(wish, it) } ?: throw e
        }
        var (titles, missing) = resolve(first.titles)
        // Kleine Modelle verzählen sich, und nicht jeder Titel steht im Katalog: einmal nachfragen, damit „Top 50“ auch 50 hat.
        if (first.count > 0 && titles.isNotEmpty() && titles.size < first.count) runCatching { claude.list(wish, key, first.titles, first.count - titles.size + 8) }.onSuccess { titles = (titles + resolve(it.titles).first).distinctBy { t -> t.id } }
        if (titles.isEmpty()) throw LoungeException("Dazu ließ sich kein Titel finden")
        if (first.count > 0 && titles.size >= first.count) { titles = titles.take(first.count); missing = emptyList() }
        return MadeList(first.name.ifBlank { wish }, titles, missing)
    }

    private fun resolve(wanted: List<Wanted>): Pair<List<Title>, List<String>> {
        val found = search.identify(wanted)
        val full = search.lookup(found.values.toList().distinct()).associateBy { it.id }
        return wanted.mapNotNull { full[found[it]] }.distinctBy { it.id } to wanted.filter { full[found[it]] == null }.map { it.german.ifBlank { it.name } }
    }

    private fun rank(wish: String, ranking: Ranking) = MadeList(wish.trim().replaceFirstChar(Char::uppercase), search.best(ranking).ifEmpty { throw LoungeException("Dazu ließ sich kein Titel finden") })
}

class NeedsKeyException : Exception("Dieser Wunsch braucht Claude. Ohne Schlüssel gehen Bestenlisten, etwa „Die besten Horrorfilme der 80er“.")

/** Fragt Claude mit dem Schlüssel des Nutzers. Der Schlüssel geht nur an Anthropic. */
class Claude(private val endpoint: String = "https://api.anthropic.com") {
    /** Kostenlose Prüfung, ob der Schlüssel gilt. */
    fun check(key: String) { call("/v1/models?limit=1", key, null) }

    /** [known]: schon genannte Titel, zu denen noch [more] weitere fehlen. */
    fun list(wish: String, key: String, known: List<Wanted> = emptyList(), more: Int = 0): Answer {
        val text0 = wish.take(500) + if (known.isEmpty()) "" else "\n\nSchon in der Liste: ${known.joinToString("; ") { "${it.name} (${it.year})" }}\nNenne nur $more weitere, die noch nicht dabei sind."
        val answer = JSONObject(call("/v1/messages", key, request(text0)))
        when (answer.optString("stop_reason")) {
            "max_tokens" -> throw LoungeException("Die Liste ist zu lang geworden. Bitte enger fassen, etwa „Top 100“.")
            "refusal" -> throw LoungeException("Dazu macht Claude keine Liste")
        }
        val blocks = answer.optJSONArray("content") ?: JSONArray()
        val text = (0 until blocks.length()).map { blocks.getJSONObject(it) }.lastOrNull { it.optString("type") == "text" }?.optString("text")
        val made = runCatching { JSONObject(text!!) }.getOrElse { throw LoungeException("Claude liefert keine lesbare Liste") }
        val rows = made.optJSONArray("titles") ?: JSONArray()
        return Answer(made.optString("name").take(60), made.optInt("count").coerceIn(0, MOST), (0 until rows.length()).map { rows.getJSONObject(it) }.map { Wanted(it.optString("title"), it.optString("german"), it.optInt("year"), it.optBoolean("series")) }.filter { it.name.isNotBlank() }.take(MOST))
    }

    private fun request(wish: String): String {
        fun type(name: String) = JSONObject().put("type", name)
        fun shape(vararg fields: Pair<String, JSONObject>) = type("object").put("properties", JSONObject(fields.toMap())).put("required", JSONArray(fields.map { it.first })).put("additionalProperties", false)
        val title = shape("title" to type("string"), "german" to type("string"), "year" to type("integer"), "series" to type("boolean"))
        val schema = shape("name" to type("string"), "count" to type("integer"), "titles" to type("array").put("items", title))
        return JSONObject().put("model", MODEL).put("max_tokens", 16_000).put("system", RULES)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", wish)))
            .put("output_config", JSONObject().put("format", type("json_schema").put("schema", schema))).toString()
    }

    private fun call(path: String, key: String, body: String?): String {
        val c = URL(endpoint + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 240_000
            c.setRequestProperty("x-api-key", key); c.setRequestProperty("anthropic-version", "2023-06-01")
            if (body != null) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
            val code = c.responseCode
            if (code == 200) return c.inputStream.reader().use { it.readText() }
            val why = runCatching { JSONObject(c.errorStream.reader().use { it.readText() }).getJSONObject("error").getString("message") }.getOrDefault("")
            throw LoungeException(when {
                code == 401 || code == 403 -> "Claude nimmt den Schlüssel nicht an"
                "credit" in why.lowercase() || code == 402 -> "Das Guthaben bei Claude ist aufgebraucht"
                code == 429 || code >= 500 -> "Claude ist gerade überlastet, bitte gleich noch einmal versuchen"
                else -> "Claude antwortet mit $code: ${why.take(120)}"
            })
        } finally { c.disconnect() }
    }

    private companion object {
        const val MODEL = "claude-haiku-5-5"
        const val MOST = 250
        const val RULES = "Du stellst Film- und Serienlisten zusammen. Der Nutzer nennt einen Wunsch, du antwortest mit der fertigen Liste. " +
            "Nur Titel, die es wirklich gibt und die schon erschienen sind. title: internationaler englischer Titel, nie eine Umschrift aus dem Japanischen, Koreanischen oder Chinesischen (also „Spirited Away“, nicht „Sen to Chihiro no Kamikakushi“). german: genauer deutscher Verleihtitel, sonst derselbe Titel wie title. year: Erscheinungsjahr des Originals. series: true bei Serien. " +
            "Nur Filme, wenn der Nutzer nicht ausdrücklich Serien möchte. count: die Anzahl, die er nennt; sonst bei Bestenlisten 50; bei Reihen und Universen 0, dann vollständig alle Teile. Ist count größer als 0, nenne am Ende zusätzlich 8 weitere passende Titel als Ersatz. " +
            "Reihenfolge: bei Bestenlisten das Wichtigste zuerst, bei Reihen nach Erscheinen, außer er wünscht eine andere, etwa chronologisch nach Handlung. Keine Dopplungen. " +
            "name: kurzer deutscher Name der Liste, höchstens 50 Zeichen, bei Reihen mit Art der Reihenfolge."
    }
}

internal fun plain(text: String) = Normalizer.normalize(text.lowercase().replace("ß", "ss").replace("&", "und"), Normalizer.Form.NFD).filter { it.isLetterOrDigit() }

/** Ein Treffer der Katalogsuche; [names]: deutscher und Originaltitel. */
internal data class Hit(val id: String, val names: List<String>, val year: Int, val series: Boolean)

/** Sucht den gemeinten Titel. Ein ähnlicher Name mit anderem Jahr zählt nicht: Remakes und Fortsetzungen heißen oft fast gleich. [hits] stehen in der Reihenfolge der Suche. */
internal fun pick(wanted: Wanted, hits: List<Hit>): String? {
    val names = setOf(plain(wanted.name), plain(wanted.german)) - ""
    val same = hits.filter { it.series == wanted.series && it.year > 0 }
    fun off(h: Hit) = kotlin.math.abs(h.year - wanted.year)
    fun exact(h: Hit) = h.names.any { plain(it) in names }
    fun close(h: Hit) = h.names.map(::plain).any { a -> a.length >= 4 && names.any { b -> b.length >= 4 && (a in b || b in a) && minOf(a.length, b.length) * 5 >= maxOf(a.length, b.length) * 2 } }
    fun words(text: String) = Regex("""\p{L}{5,}""").findAll(text.lowercase()).map { plain(it.value).take(6) }.toSet()
    val mine = words(wanted.name) + words(wanted.german)
    // Der oberste Treffer aus genau dem Jahr: Es genügt ein gemeinsames Wort, oder der Originaltitel ist in fremder Schrift und lässt sich gar nicht vergleichen.
    fun likely(h: Hit) = off(h) == 0 && (h.names.any { n -> words(n).any { it in mine } } || h.names.any { n -> n.any { it.isLetter() && it.code >= 0x370 } })
    return (same.filter { exact(it) && off(it) <= 1 }.minByOrNull(::off) ?: same.filter { close(it) && off(it) <= 1 }.minByOrNull(::off)
        ?: hits.firstOrNull()?.takeIf { it in same && likely(it) } ?: same.filter(::exact).let { all -> all.filter { off(it) <= if (all.size == 1) 5 else 3 }.minByOrNull(::off) })?.id
}
