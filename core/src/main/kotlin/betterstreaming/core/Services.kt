package betterstreaming.core

import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

/** [catalog]: Namen bei JustWatch. [packages]: Teile des App-Namens am Fernseher, in Suchreihenfolge. */
enum class Service(val label: String, val home: String, internal val catalog: Set<String>, val packages: List<String>, private val hosts: List<String>) {
    CRUNCHYROLL("Crunchyroll", "https://www.crunchyroll.com/", setOf("crunchyroll"), listOf("crunchyroll"), listOf("crunchyroll.com")),
    NETFLIX("Netflix", "https://www.netflix.com/", setOf("netflix", "netflixbasicwithads"), listOf("netflix.ninja", "netflix"), listOf("netflix.com")),
    DISNEY("Disney+", "https://www.disneyplus.com/", setOf("disneyplus"), listOf("disneyplus"), listOf("disneyplus.com")),
    TWITCH("Twitch", "https://www.twitch.tv/", setOf("twitch"), listOf("twitch"), listOf("twitch.tv")),
    MAGENTA("MagentaTV", "https://web.magentatv.de/", setOf("entertaintv", "magentatvplus"), listOf("magentatv", "magenta"), listOf("magentatv.de", "magenta.tv"));

    /** Die App des Dienstes am Handy. [installed]: Kennung und Name aller startbaren Apps. Spiele der Anbieter zählen nicht. */
    fun phoneApp(installed: Map<String, String>): String? = installed.entries.firstOrNull { (id, name) -> name.trim().equals(label, ignoreCase = true) && packages.any { it.substringBefore('.') in id } }?.key
        ?: packages.firstNotNullOfOrNull { part -> installed.keys.firstOrNull { part in it && ".ngp." !in it.lowercase() && ".gv." !in it } }

    companion object {
        private val LINK = Regex("""https://[^\s<>"]+""")

        /** Dienst und Link aus geteiltem Text. */
        fun shared(text: String): Pair<Service, String>? = LINK.findAll(text).firstNotNullOfOrNull { match ->
            val url = match.value.trimEnd('.', ',', ')')
            val host = runCatching { URI(url).host }.getOrNull()?.lowercase() ?: return@firstNotNullOfOrNull null
            entries.firstOrNull { s -> s.hosts.any { host == it || host.endsWith(".$it") } }?.let { it to url }
        }
    }
}

/** Angebot außerhalb der eigenen Dienste. [price]: Euro, bei [Kind.SUBSCRIPTION] je Monat, null wenn unbekannt. */
data class Elsewhere(val kind: Kind, val provider: String, val price: Double?, val url: String) {
    /** Amazon-Channels kosten zusätzlich zu Prime; ihr Preis allein täuscht. */
    val needsPrime get() = kind == Kind.SUBSCRIPTION && provider.contains("Amazon Channel", ignoreCase = true)

    enum class Kind(val label: String) { FREE("Kostenlos"), RENT("Leihen"), BUY("Kaufen"), DISC("DVD/Blu-ray"), SUBSCRIPTION("Abo"), CINEMA("Kino") }
}

data class Episode(val season: Int, val number: Int) : Comparable<Episode> {
    override fun compareTo(other: Episode) = compareValuesBy(this, other, { it.season }, { it.number })
    override fun toString() = "Staffel $season, Folge $number"
}

/** [rating]: IMDb-Wert. [age]: Altersfreigabe. [imdb]: Kennung bei IMDb, z. B. „tt22248376“. */
data class Details(val minutes: Int? = null, val rating: Double? = null, val age: Int? = null, val genres: List<String> = emptyList(), val text: String = "", val imdb: String? = null)

/** [offers]: in den eigenen Diensten enthalten. [elsewhere]: alles andere, je Art der günstigste Preis zuerst. */
data class Title(
    val id: String, val name: String, val year: Int?, val series: Boolean, val poster: String?,
    val offers: Map<Service, String>, val elsewhere: List<Elsewhere> = emptyList(),
    val details: Details = Details(),
    /** Tag (JJJJ-MM-TT), an dem der Titel beim letzten eigenen Dienst endet; null, solange kein Ende bekannt ist. */
    val leaves: String? = null,
    /** Neueste Folge bei einem eigenen Dienst; nur bei [TitleSearch.lookup] gefüllt. */
    val episode: Episode? = null,
) {
    /** Der billigste Weg, den Titel zu sehen, wenn ihn kein eigener Dienst hat. */
    val cheapest: Elsewhere? get() = elsewhere.firstOrNull { it.kind == Elsewhere.Kind.FREE } ?: elsewhere.filter { it.price != null && !it.needsPrime }.minByOrNull { it.price!! }

    /** Seite des Titels bei IMDb; ohne bekannte Kennung die Suche dort. Null, wenn IMDb ihn nicht kennt. */
    val imdb: String? get() = details.imdb?.let { "https://www.imdb.com/title/$it/" } ?: details.rating?.let { "https://www.imdb.com/find/?q=" + java.net.URLEncoder.encode(listOfNotNull(name, year).joinToString(" "), "UTF-8") }
}

/** Wonach „Was schauen wir?“ auswählt. */
enum class Mood(val label: String, internal val genres: List<String>) {
    LAUGH("Lachen", listOf("cmy")), THRILL("Spannung", listOf("trl", "crm")), ACTION("Action", listOf("act")),
    FEEL("Gefühl", listOf("rma", "drm")), FANTASY("Fantasy & Sci-Fi", listOf("fnt", "scf")), ANIME("Anime", listOf("ani")),
    FEAR("Grusel", listOf("hrr")), FAMILY("Familie", listOf("fml")),
}

/** [maxMinutes] gilt nur für Filme. */
enum class Length(val label: String, internal val maxMinutes: Int?) { SHORT("Bis 95 Min.", 95), MEDIUM("Bis 2 Std.", 125), ANY("Film, jede Länge", null), SERIES("Serie", null) }

/** Sucht Filme und Serien über alle Dienste. Inoffizielle JustWatch-Schnittstelle. */
class TitleSearch(private val endpoint: String = "https://apis.justwatch.com/graphql", private val hidden: () -> Set<Service> = { emptySet() }) {
    fun search(text: String): List<Title> = parse(ask(SEARCH, JSONObject().put("s", text)))

    /** Aktueller Stand gemerkter Titel. Was nicht sicher beantwortet wurde, fehlt im Ergebnis. */
    fun lookup(ids: List<String>): List<Title> = ids.chunked(10).flatMap { part ->
        parseLookup(ask(LOOKUP, JSONObject().put("ids", JSONArray(part))))
    }

    private fun own(series: Boolean) = own().put("objectTypes", JSONArray(listOf(if (series) "SHOW" else "MOVIE")))

    /** Beliebtes, nur aus den eigenen Diensten. */
    fun popular(series: Boolean): List<Title> = parse(ask(POPULAR, JSONObject().put("n", 30).put("f", own(series)))).filter { it.offers.isNotEmpty() }

    /** Neu bei den eigenen Diensten. */
    fun fresh(series: Boolean): List<Title> {
        val edges = JSONObject(ask(FRESH, JSONObject().put("f", own(series)))).optJSONObject("data")?.optJSONObject("newTitles")?.optJSONArray("edges")
            ?: throw LoungeException("Suche liefert keine lesbare Antwort")
        return (0 until edges.length()).mapNotNull { edges.getJSONObject(it).optJSONObject("node") }
            .mapNotNull { node -> title(node.optJSONObject("show") ?: node) }.filter { it.offers.isNotEmpty() && it.series == series }.distinctBy { it.id }
    }

    /** Auswahl für „Was schauen wir?“, gut bewertet zuerst gefiltert, aber nicht sortiert. */
    fun suggestions(mood: Mood, length: Length): List<Title> {
        val filter = own().put("genres", JSONArray(mood.genres)).put("objectTypes", JSONArray(listOf(if (length == Length.SERIES) "SHOW" else "MOVIE")))
        if (mood == Mood.ANIME) filter.put("productionCountries", JSONArray(listOf("JP")))
        length.maxMinutes?.let { filter.put("runtime", JSONObject().put("max", it).put("min", 60)) }
        val all = parse(ask(POPULAR, JSONObject().put("n", 80).put("f", filter))).filter { it.offers.isNotEmpty() }
        return all.filter { (it.details.rating ?: 0.0) >= 6.5 }.ifEmpty { all }
    }

    /** Bestenliste nach IMDb-Wert über alle Anbieter. Viele Stimmen zuerst, sonst stünden Geheimtipps mit zwölf Fans oben. */
    fun best(wish: Ranking): List<Title> {
        var all = emptyList<Title>()
        for (votes in listOf(100_000, 25_000, 5_000, 1_000)) {
            val filter = JSONObject().put("objectTypes", JSONArray(listOf(if (wish.series) "SHOW" else "MOVIE"))).put("imdbVotes", JSONObject().put("min", votes)).put("imdbScore", JSONObject().put("min", 6))
            wish.genre?.let { filter.put("genres", JSONArray(listOf(it))) }
            wish.country?.let { filter.put("productionCountries", JSONArray(listOf(it))) }
            if (wish.from != null) filter.put("releaseYear", JSONObject().put("min", wish.from).put("max", wish.to))
            all = parse(ask(BEST, JSONObject().put("n", wish.count).put("f", filter)))
            if (all.size >= wish.count) break
        }
        return all
    }

    /** Ordnet genannte Titel dem Katalog zu, viele je Anfrage. Was nicht sicher passt, fehlt. */
    internal fun identify(wanted: List<Wanted>): Map<Wanted, String> {
        val found = mutableMapOf<Wanted, String>()
        for (name in listOf(Wanted::name, Wanted::german)) wanted.distinct().filter { it !in found && name(it).isNotBlank() }.chunked(20).forEach { part ->
            val heads = part.indices.joinToString(",") { "\$s$it:String!" }
            val fields = part.indices.joinToString(" ") { "t$it:popularTitles(country:DE,first:8,filter:{searchQuery:\$s$it}){edges{node{id objectType content(country:DE,language:\"de\"){title originalTitle originalReleaseYear} english:content(country:US,language:\"en\"){title}}}}" }
            val data = JSONObject(ask("query($heads){$fields}", JSONObject(part.indices.associate { "s$it" to name(part[it]) }))).optJSONObject("data") ?: throw LoungeException("Suche liefert keine lesbare Antwort")
            part.forEachIndexed { i, one ->
                val edges = data.optJSONObject("t$i")?.optJSONArray("edges") ?: JSONArray()
                val hits = (0 until edges.length()).map { edges.getJSONObject(it).getJSONObject("node") }.mapNotNull { node ->
                    val c = node.optJSONObject("content") ?: return@mapNotNull null
                    Hit(node.getString("id"), listOf(c.optString("title"), if (c.isNull("originalTitle")) "" else c.optString("originalTitle"), node.optJSONObject("english")?.optString("title").orEmpty()).filter { it.isNotBlank() }, c.optInt("originalReleaseYear"), node.optString("objectType") == "SHOW")
                }
                pick(one, hits)?.let { found[one] = it }
            }
        }
        return found
    }

    /** Abgewählte Dienste zählen wie fremde: Sie werden nicht angefragt und ihre Angebote stehen bei „Alle Anbieter“. */
    private fun own() = JSONObject().put("packages", JSONArray(OWN.filter { OWNER[it] !in hidden() })).put("monetizationTypes", JSONArray(INCLUDED))

    private fun ask(query: String, variables: JSONObject): String {
        val body = JSONObject().put("query", query).put("variables", variables).toString()
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray()) }
            if (connection.responseCode != 200) throw LoungeException("Suche antwortet mit ${connection.responseCode}")
            return connection.inputStream.reader().use { it.readText() }
        } finally { connection.disconnect() }
    }

    internal fun parse(answer: String): List<Title> {
        val edges = JSONObject(answer).optJSONObject("data")?.optJSONObject("popularTitles")?.optJSONArray("edges")
            ?: throw LoungeException("Suche liefert keine lesbare Antwort")
        return (0 until edges.length()).mapNotNull { title(edges.getJSONObject(it).getJSONObject("node")) }
    }

    internal fun parseLookup(answer: String): List<Title> {
        val nodes = JSONObject(answer).optJSONObject("data")?.optJSONArray("nodes")
            ?: throw LoungeException("Suche liefert keine lesbare Antwort")
        return (0 until nodes.length()).mapNotNull { i -> nodes.optJSONObject(i)?.let(::title) }
    }

    /** Null bei unvollständiger Antwort: „unbekannt“ darf nie als „nicht verfügbar“ gelten. */
    private fun title(node: JSONObject): Title? {
        val content = node.optJSONObject("content") ?: return null
        val list = node.optJSONArray("offers") ?: return null
        val offers = (0 until list.length()).map { list.getJSONObject(it) }.filter { it.optString("standardWebURL").startsWith("https://") }
        fun own(offer: JSONObject) = offer.getJSONObject("package").getString("technicalName")
            .takeIf { offer.optString("monetizationType") in INCLUDED }?.let { name -> Service.entries.firstOrNull { name in it.catalog } }?.takeIf { it !in hidden() }
        val elsewhere = offers.filter { own(it) == null }.mapNotNull(::elsewhere)
            .sortedWith(compareBy<Elsewhere> { it.kind }.thenBy { it.price ?: Double.MAX_VALUE }.thenBy { it.provider })
            .distinctBy { it.kind to it.provider }
        return Title(
            node.getString("id"), content.getString("title"), content.optInt("originalReleaseYear").takeIf { it > 0 },
            node.optString("objectType") == "SHOW",
            content.optString("posterUrl").takeIf { it.startsWith("/") }
                ?.let { "https://images.justwatch.com" + it.replace("{profile}", "s166").replace("{format}", "jpg") },
            offers.mapNotNull { o -> own(o)?.let { it to o.getString("standardWebURL") } }.distinctBy { it.first }.sortedBy { it.first }.toMap(),
            elsewhere,
            Details(
                content.optInt("runtime").takeIf { it > 0 }, content.optJSONObject("scoring")?.optDouble("imdbScore")?.takeIf { it > 0 },
                content.optString("ageCertification").toIntOrNull(),
                content.optJSONArray("genres")?.let { g -> (0 until g.length()).map { g.getJSONObject(it).optString("translation") } }.orEmpty(),
                if (content.isNull("shortDescription")) "" else content.optString("shortDescription"),
                content.optJSONObject("externalIds")?.optString("imdbId")?.takeIf(IMDB::matches),
            ),
            leaves(offers.filter { own(it) != null }), episode(node, ::own),
        )
    }

    /** Ein einziges Angebot ohne Enddatum genügt, und der Titel bleibt. */
    private fun leaves(own: List<JSONObject>): String? {
        val ends = own.map { if (it.isNull("availableTo")) "" else it.optString("availableTo").take(10) }
        return ends.takeIf { it.isNotEmpty() && it.all(DAY::matches) }?.max()
    }

    private fun episode(node: JSONObject, own: (JSONObject) -> Service?): Episode? {
        fun JSONObject.all(name: String) = optJSONArray(name)?.let { list -> (0 until list.length()).mapNotNull(list::optJSONObject) }.orEmpty()
        return node.all("seasons").flatMap { it.all("episodes") }.filter { e -> e.all("offers").any { own(it) != null } }
            .mapNotNull { it.optJSONObject("content") }.map { Episode(it.optInt("seasonNumber"), it.optInt("episodeNumber")) }.maxOrNull()
    }

    private fun elsewhere(offer: JSONObject): Elsewhere? {
        val source = offer.getJSONObject("package")
        val disc = offer.optString("presentationType").let { it == "DVD" || it.startsWith("BLURAY") }
        val kind = when (offer.optString("monetizationType")) {
            "FREE", "ADS" -> Elsewhere.Kind.FREE
            "FLATRATE" -> Elsewhere.Kind.SUBSCRIPTION
            "RENT" -> if (disc) Elsewhere.Kind.DISC else Elsewhere.Kind.RENT
            "BUY" -> if (disc) Elsewhere.Kind.DISC else Elsewhere.Kind.BUY
            "CINEMA" -> Elsewhere.Kind.CINEMA
            else -> return null
        }
        val price = when (kind) {
            Elsewhere.Kind.FREE, Elsewhere.Kind.CINEMA -> null
            Elsewhere.Kind.SUBSCRIPTION -> monthly(source)
            else -> price(offer)
        }
        val name = source.optString("clearName").trim().ifEmpty { source.getString("technicalName") }
        val rented = kind == Elsewhere.Kind.DISC && offer.optString("monetizationType") == "RENT"
        return Elsewhere(kind, if (rented) "$name (Verleih per Post)" else name, price, offer.getString("standardWebURL"))
    }

    private fun price(from: JSONObject) = from.optDouble("retailPriceValue").takeIf { it > 0 && from.optString("currency", "EUR") == "EUR" }

    /** Günstigster normaler Monatspreis; Probezeiten und Jahresabos zählen nicht. */
    private fun monthly(source: JSONObject): Double? {
        val plans = source.optJSONArray("planOffers") ?: return null
        return (0 until plans.length()).map { plans.getJSONObject(it) }
            .filter { !it.optBoolean("isTrial") && it.optInt("durationDays") in 28..31 }.mapNotNull(::price).minOrNull()
    }

    private companion object {
        val INCLUDED = setOf("FLATRATE", "FREE", "ADS")
        /** Kurznamen der eigenen Dienste, passend zu [Service.catalog]. */
        val OWN = listOf("cru", "nfx", "nfa", "dnp", "twc", "etv", "mag")
        /** Zu welchem Dienst die Kurznamen gehören. */
        val OWNER = mapOf("cru" to Service.CRUNCHYROLL, "nfx" to Service.NETFLIX, "nfa" to Service.NETFLIX, "dnp" to Service.DISNEY, "twc" to Service.TWITCH, "etv" to Service.MAGENTA, "mag" to Service.MAGENTA)
        val DAY = Regex("""\d{4}-\d{2}-\d{2}""")
        private val IMDB = Regex("tt[0-9]{5,12}")
        const val FIELDS = " fragment F on MovieOrShow{id objectType content(country:DE,language:\"de\"){title originalReleaseYear posterUrl runtime ageCertification shortDescription genres{translation(language:\"de\")} scoring{imdbScore} externalIds{imdbId}} " +
            "offers(country:DE,platform:WEB){monetizationType presentationType retailPriceValue currency standardWebURL availableTo " +
            "package{technicalName clearName planOffers(country:DE,platform:WEB){retailPriceValue durationDays isTrial}}}}"
        const val SEARCH = "query(\$s:String!){popularTitles(country:DE,first:20,filter:{searchQuery:\$s}){edges{node{...F}}}}$FIELDS"
        const val LOOKUP = "query(\$ids:[ID!]!){nodes(ids:\$ids){...F ... on Show{seasons(sortDirection:DESC,limit:2){episodes(sortDirection:DESC,limit:30){" +
            "content(country:DE,language:\"de\"){seasonNumber episodeNumber} offers(country:DE,platform:WEB){monetizationType package{technicalName}}}}}}}$FIELDS"
        const val POPULAR = "query(\$n:Int!,\$f:TitleFilter){popularTitles(country:DE,first:\$n,filter:\$f){edges{node{...F}}}}$FIELDS"
        const val BEST = "query(\$n:Int!,\$f:TitleFilter){popularTitles(country:DE,first:\$n,sortBy:IMDB_SCORE,filter:\$f){edges{node{...F}}}}$FIELDS"
        const val FRESH = "query(\$f:TitleFilter){newTitles(country:DE,first:40,filter:\$f,priceDrops:false){edges{node{... on Movie{...F} ... on Season{show{...F}}}}}}$FIELDS"
    }
}

/** Startet Apps am Fire TV. [shell] führt einen Befehl dort aus und liefert dessen Ausgabe. */
class TvApps(private val rest: (Long) -> Unit, private val shell: (String) -> String) {
    constructor(shell: (String) -> String) : this(Thread::sleep, shell)

    enum class Result { TITLE, APP_ONLY, NOT_INSTALLED }

    /**
     * Beendet Standby und Bildschirmschoner. Der bliebe sonst über allem liegen, was startet. Ist der Fire TV schon wach,
     * passiert nichts.
     */
    fun wake() {
        fun state() = shell("dumpsys power | grep mWakefulness=")
        val before = state()
        shell("input keyevent 224")
        if ("mWakefulness=" !in before || "Awake" in before) return
        repeat(6) { rest(400); if ("Awake" in state()) return rest(400) }
        // Die Starttaste beendet auch Bildschirmschoner, die das Wecken nicht kümmert.
        shell("input keyevent 3")
        rest(1_000)
    }

    private fun installed(options: String = "") =
        shell("pm list packages$options").lines().map { it.trim().removePrefix("package:") }.filter(PACKAGE::matches)

    /** [SENT]: YouTube war schon vorn und hat das Video direkt bekommen. */
    enum class YouTube { ALREADY, SENT, OPENED, MISSING }

    /** Was gerade zu sehen ist; leer, wenn der Fire TV es nicht verrät. */
    private fun front(): String {
        val top = shell("dumpsys activity activities | grep -E 'ResumedActivity'").lines().firstOrNull { "ActivityRecord" in it }.orEmpty()
        return Regex("""([A-Za-z0-9_.]+)/""").find(top)?.groupValues?.get(1).orEmpty()
    }

    /**
     * Der schnelle Weg für den Normalfall: prüfen und starten in einem einzigen Befehl. Jeder weitere kostet am Stick eine
     * halbe Sekunde und mehr. Null, wenn der Fire TV schläft oder YouTube so nicht aufgeht; dann ist [youTube] dran.
     */
    fun youTubeFast(video: String, whenOpen: Boolean = true): YouTube? {
        if (!VIDEO.matches(video)) return null
        val answer = shell(
            "case \"${'$'}(dumpsys power | grep mWakefulness=)\" in *Awake*) ;; *) echo bs-schlaf; exit;; esac; " +
                "case \"${'$'}(dumpsys activity activities | grep ResumedActivity | grep -m1 ActivityRecord)\" in " +
                (if (whenOpen) "*firetv.youtube/*) echo bs-direkt;; " else "") + "${YOUTUBE.joinToString("|") { "*$it*" }}) echo bs-vorn; exit;; esac; " +
                "am start -a android.intent.action.VIEW -d 'https://www.youtube.com/watch?v=$video' -n com.amazon.firetv.youtube/dev.cobalt.app.MainActivity 2>&1",
        )
        if ("bs-vorn" in answer) return YouTube.ALREADY
        if ("Starting" !in answer || "Error" in answer || "Exception" in answer) return null
        if ("bs-direkt" in answer) return YouTube.SENT
        // Das Video lädt schon; hier geht es nur noch darum, ob es wirklich zu sehen ist.
        repeat(8) { val now = front(); if (now.isEmpty() || YOUTUBE.any { it in now }) return YouTube.OPENED; rest(400) }
        return null
    }

    /**
     * Bringt YouTube auf den Bildschirm, notfalls SmartTube, und gleich zum Video [video]. Nach der Starttaste läuft die App
     * unsichtbar weiter und gilt bei YouTube noch als verbunden, deshalb zählt nur, was wirklich vorn ist. Nimmt der
     * Fire TV einen Weg nicht an, folgt der nächste.
     */
    fun youTube(video: String? = null): YouTube {
        wake()
        if (YOUTUBE.any { it in front() }) return YouTube.ALREADY
        val active = installed(" -e")
        val app = YOUTUBE.firstNotNullOfOrNull { part -> active.firstOrNull { part in it } } ?: return YouTube.MISSING
        val ways = buildList {
            if (video != null && VIDEO.matches(video)) {
                val view = "am start -a android.intent.action.VIEW -d 'https://www.youtube.com/watch?v=$video'"
                if ("firetv.youtube" in app) add("$view -n $app/dev.cobalt.app.MainActivity")
                add("$view -p $app")
            }
            for (kind in listOf("LEANBACK_LAUNCHER", "LAUNCHER")) add("am start -a android.intent.action.MAIN -c android.intent.category.$kind -p $app")
            for (kind in listOf("LEANBACK_LAUNCHER", "LAUNCHER")) add("monkey -p $app -c android.intent.category.$kind 1")
        }
        var why = ""
        for (way in ways) {
            val answer = shell(way)
            if (listOf("Error", "Exception", "aborted").any { it in answer }) { why = answer.lines().firstOrNull { l -> listOf("Error", "Exception", "aborted").any { it in l } }.orEmpty().trim(); continue }
            repeat(8) {
                rest(500)
                val now = front()
                if (now.isEmpty() || YOUTUBE.any { it in now }) return YouTube.OPENED
                why = "vorn bleibt $now"
            }
        }
        throw LoungeException("YouTube lässt sich nicht öffnen (${why.take(140)})")
    }

    private fun start(app: String) = listOf("LEANBACK_LAUNCHER", "LAUNCHER").any {
        "Events injected: 1" in shell("monkey -p $app -c android.intent.category.$it 1")
    }

    fun open(service: Service, url: String?): Result {
        val installed = installed()
        val app = service.packages.firstNotNullOfOrNull { part -> installed.firstOrNull { part in it } } ?: return Result.NOT_INSTALLED
        wake()
        if (service == Service.CRUNCHYROLL) {
            if (url != null && crunchyroll(app, url)) return Result.TITLE
            if (start(app)) return Result.APP_ONLY
            throw LoungeException("${service.label} lässt sich am Fernseher nicht starten")
        }
        // Die Adresse kommt aus dem Netz und landet in einer Shell: nur unverfängliche Zeichen zulassen.
        if (url != null && ADDRESS.matches(url)) {
            val extra = if (service == Service.NETFLIX) " -e source 30" else ""
            val answer = shell("am start -a android.intent.action.VIEW -d '$url'$extra -p $app")
            if ("Error" !in answer && "Exception" !in answer) return Result.TITLE
            // Manche Fassungen nehmen den Link nur an, wenn man ihre Startseite direkt nennt.
            if (service == Service.NETFLIX && app == "com.netflix.ninja") {
                val again = shell("am start -a android.intent.action.VIEW -d '$url'$extra -n $app/.MainActivity")
                if ("Error" !in again && "Exception" !in again) return Result.TITLE
            }
        }
        if (start(app)) return Result.APP_ONLY
        throw LoungeException("${service.label} lässt sich am Fernseher nicht starten")
    }

    /** Player der App, die schon offen waren: Crunchyroll spielt darin sonst manchmal die alte Folge weiter. */
    var stale = emptySet<String>()
        private set

    private fun players(app: String) = shell("dumpsys activity activities | grep -E 'ActivityRecord'").lines().filter { "$app/" in it && Regex("""\.Player\w*Activity""").containsMatchIn(it) }.mapNotNull(::record).toSet()
    private fun record(line: String) = RECORD.find(line)?.groupValues?.get(1)

    /** Die Crunchyroll-App am Fernseher nimmt keine Webadressen, nur eigene Links ohne Rechnername; eine Folge heißt dort „episode“. */
    private fun crunchyroll(app: String, url: String): Boolean {
        val link = crunchyrollLink(url) ?: return false
        val start = "am start -a android.intent.action.VIEW -d '$link' -p $app"
        stale = stale + players(app)
        var answer = shell(if (stale.isEmpty()) start else "$start --activity-clear-task")
        // Dann kam nur die App nach vorn, der Link aber nicht an.
        if ("brought to the front" in answer) answer = shell("$start --activity-clear-task")
        return "Error" !in answer && "Exception" !in answer
    }

    /**
     * Nach dem Start fragt Crunchyroll oft erst nach dem Profil und vergisst dabei den Titel. Wartet, bis Folge oder Serie
     * offen ist, und schickt den Link von der Startseite aus noch einmal. [onWait]: es dauert, wohl wegen der Profilwahl.
     * [before]: [stale] vom Start; läuft davon noch einer, kam die neue Folge nicht an.
     * Ergebnis: null, wenn es geklappt hat oder jemand am Fernseher woanders hin ist, sonst der Bildschirm, auf dem es hängt.
     */
    fun settle(url: String, before: Set<String>, wanted: () -> Boolean, onWait: () -> Unit, pause: (Long) -> Unit = Thread::sleep): String? {
        val app = installed().firstOrNull { "crunchyroll" in it } ?: return null
        stale = before
        var seen = false; var home = 0; var sent = 0; var last = ""
        for (round in 1..45) {
            pause(2_000)
            if (!wanted()) return null
            val top = shell("dumpsys activity activities | grep -E 'ResumedActivity'").lines().firstOrNull { "ActivityRecord" in it }.orEmpty()
            val screen = Regex(Regex.escape(app) + """/([A-Za-z0-9_.$]+)""").find(top)?.groupValues?.get(1)
            if (screen == null) { if (seen || round >= 8) return null else continue }
            seen = true; last = screen.substringAfterLast('.')
            if (last.startsWith("Player") && record(top) in stale) {
                if (sent == 4) return "alte Folge"
                crunchyroll(app, url); sent++; continue
            }
            if (last.startsWith("Player") || last.startsWith("ShowDetails")) return null
            if (round == 3) onWait()
            // Erst wenn die Startseite stehen bleibt; die Abstände wachsen, falls dort noch die Profilwahl offen ist.
            if (last == "MainActivity") home++ else home = 0
            if (home >= 2 + sent) { if (sent == 4) return last; crunchyroll(app, url); sent++; home = 0 }
        }
        return last
    }

    /** Öffnet eine Videoadresse in einem Player auf dem Fire TV; null, wenn keiner da ist, sonst dessen Kennung. Was dort noch läuft, wird vorher beendet. [at]: Beginn in Sekunden, versteht nur VLC. */
    fun video(url: String, type: String, at: Double = 0.0): String? {
        val app = PLAYERS.firstOrNull { it in installed(" -e") } ?: return null
        check(RELAY.matches(url) && TYPE.matches(type)) { "Ungültige Adresse" }
        wake()
        close(app)
        val from = if (at > 0) " --ez from_start false --el position ${(at * 1000).toLong()}" else ""
        val answer = shell("am start -a android.intent.action.VIEW -d '$url' -t '$type' -p $app$from")
        if ("Error" in answer || "Exception" in answer) throw LoungeException("Der Player startet nicht")
        return app
    }

    fun close(app: String) { if (app in PLAYERS) shell("am force-stop $app") }

    companion object {
        private val PLAYERS = listOf("org.videolan.vlc", "is.xyz.mpv", "com.mxtech.videoplayer.ad")
        private val RELAY = Regex("""http://[0-9.]+:[0-9]+/[A-Za-z0-9_/.-]+""")
        private val TYPE = Regex("""[A-Za-z0-9/-]+""")
        val YOUTUBE = listOf("firetv.youtube", "youtube.tv", "smarttube", "teamsmart.videomanager")
        private val VIDEO = Regex("""[A-Za-z0-9_-]{6,20}""")
        private val PACKAGE = Regex("""[A-Za-z0-9_.]+""")
        private val RECORD = Regex("""ActivityRecord\{(\w+)""")
        private val ADDRESS = Regex("""https://[A-Za-z0-9:/?&=._%~+#-]+""")
    }
}

private val CRUNCHYROLL = Regex("""^https://(?:www\.)?crunchyroll\.com/(?:[a-z]{2}(?:-[a-z]{2})?/)?(watch|series)/([A-Z0-9]{1,40})(?=[/?#]|$)""")

/** Der Link, den die Crunchyroll-App selbst versteht; eine Folge heißt dort „episode“. */
fun crunchyrollLink(url: String): String? =
    CRUNCHYROLL.find(url)?.destructured?.let { (kind, id) -> "crunchyroll://${if (kind == "watch") "episode" else "series"}/$id" }
