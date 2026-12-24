package betterstreaming.core

import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/** [catalog]: Namen bei JustWatch. [packages]: Teile des App-Namens am Fernseher, in Suchreihenfolge. */
enum class Service(val label: String, val home: String, internal val catalog: Set<String>, internal val packages: List<String>) {
    CRUNCHYROLL("Crunchyroll", "https://www.crunchyroll.com/", setOf("crunchyroll"), listOf("crunchyroll")),
    NETFLIX("Netflix", "https://www.netflix.com/", setOf("netflix", "netflixbasicwithads"), listOf("netflix.ninja", "netflix")),
    DISNEY("Disney+", "https://www.disneyplus.com/", setOf("disneyplus"), listOf("disneyplus")),
    TWITCH("Twitch", "https://www.twitch.tv/", setOf("twitch"), listOf("twitch")),
    MAGENTA("MagentaTV", "https://web.magentatv.de/", setOf("entertaintv", "magentatvplus"), listOf("magentatv", "magenta")),
}

data class Title(val name: String, val year: Int?, val series: Boolean, val poster: String?, val offers: Map<Service, String>)

/** Sucht Filme und Serien über alle Dienste. Inoffizielle JustWatch-Schnittstelle. */
class TitleSearch(private val endpoint: String = "https://apis.justwatch.com/graphql") {
    fun search(text: String): List<Title> {
        val body = JSONObject().put("query", QUERY).put("variables", JSONObject().put("s", text)).toString()
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray()) }
            if (connection.responseCode != 200) throw LoungeException("Suche antwortet mit ${connection.responseCode}")
            return parse(connection.inputStream.reader().use { it.readText() })
        } finally { connection.disconnect() }
    }

    internal fun parse(answer: String): List<Title> {
        val edges = JSONObject(answer).optJSONObject("data")?.optJSONObject("popularTitles")?.optJSONArray("edges")
            ?: throw LoungeException("Suche liefert keine lesbare Antwort")
        return (0 until edges.length()).mapNotNull { i ->
            val node = edges.getJSONObject(i).getJSONObject("node")
            val content = node.getJSONObject("content")
            val offers = node.optJSONArray("offers")
            val found = (0 until (offers?.length() ?: 0)).map { offers!!.getJSONObject(it) }
                .filter { it.optString("monetizationType") in INCLUDED }
                .mapNotNull { offer ->
                    val source = offer.getJSONObject("package").getString("technicalName")
                    Service.entries.firstOrNull { source in it.catalog }?.let { it to offer.optString("standardWebURL") }
                }
                .filter { it.second.startsWith("https://") }
                .distinctBy { it.first }.sortedBy { it.first }.toMap()
            if (found.isEmpty()) return@mapNotNull null
            Title(
                content.getString("title"), content.optInt("originalReleaseYear").takeIf { it > 0 },
                node.optString("objectType") == "SHOW",
                content.optString("posterUrl").takeIf { it.startsWith("/") }
                    ?.let { "https://images.justwatch.com" + it.replace("{profile}", "s166").replace("{format}", "jpg") },
                found,
            )
        }
    }

    private companion object {
        /** Kauf und Leihe zeigen wir nicht. */
        val INCLUDED = setOf("FLATRATE", "FREE", "ADS")
        const val QUERY = "query(\$s:String!){popularTitles(country:DE,first:20,filter:{searchQuery:\$s}){edges{node{objectType " +
            "content(country:DE,language:\"de\"){title originalReleaseYear posterUrl} " +
            "offers(country:DE,platform:WEB){monetizationType standardWebURL package{technicalName}}}}}}"
    }
}

/** Startet Apps am Fire TV. [shell] führt einen Befehl dort aus und liefert dessen Ausgabe. */
class TvApps(private val shell: (String) -> String) {
    enum class Result { TITLE, APP_ONLY, NOT_INSTALLED }

    private fun installed(options: String = "") =
        shell("pm list packages$options").lines().map { it.trim().removePrefix("package:") }.filter(PACKAGE::matches)

    /** Startet die YouTube-App des Fernsehers, notfalls SmartTube. False, wenn keine aktive App da ist. */
    fun startYouTube(): Boolean {
        val active = installed(" -e")
        val app = YOUTUBE.firstNotNullOfOrNull { part -> active.firstOrNull { part in it } } ?: return false
        return start(app)
    }

    private fun start(app: String) = listOf("LEANBACK_LAUNCHER", "LAUNCHER").any {
        "Events injected: 1" in shell("monkey -p $app -c android.intent.category.$it 1")
    }

    fun open(service: Service, url: String?): Result {
        val installed = installed()
        val app = service.packages.firstNotNullOfOrNull { part -> installed.firstOrNull { part in it } } ?: return Result.NOT_INSTALLED
        // Die Adresse kommt aus dem Netz und landet in einer Shell: nur unverfängliche Zeichen zulassen.
        if (url != null && ADDRESS.matches(url)) {
            val extra = if (service == Service.NETFLIX) " -e source 30" else ""
            val answer = shell("am start -a android.intent.action.VIEW -d '$url'$extra -p $app")
            if ("Error" !in answer && "Exception" !in answer) return Result.TITLE
        }
        if (start(app)) return Result.APP_ONLY
        throw LoungeException("${service.label} lässt sich am Fernseher nicht starten")
    }

    private companion object {
        val YOUTUBE = listOf("firetv.youtube", "youtube.tv", "smarttube", "teamsmart.videomanager")
        val PACKAGE = Regex("""[A-Za-z0-9_.]+""")
        val ADDRESS = Regex("""https://[A-Za-z0-9:/?&=._%~+#-]+""")
    }
}
