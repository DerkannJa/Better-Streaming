package betterstreaming.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Base64
import org.json.JSONObject

/** Anmeldung bei MyAnimeList. [until]: Ablauf in Millisekunden. */
data class MalLogin(val access: String, val refresh: String, val until: Long)

/** [total]: 0, solange die Folgenzahl offen ist. [names]: alle bekannten Titel. [start]: Erstausstrahlung, z. B. „2023-09-29“ oder nur „2023“. [kind]: z. B. „tv“ oder „movie“. [airing]: läuft gerade. [touched]: letzte Änderung des Eintrags. [score]: eigene Bewertung, 0 für keine. [begun], [ended]: eigene Daten, nur bei [MyAnimeList.find] gefüllt. */
data class Anime(
    val id: Int, val name: String, val poster: String?, val watched: Int, val total: Int, val status: String,
    val names: Set<String> = emptySet(), val start: String = "", val kind: String = "", val airing: Boolean = false, val touched: String = "", val score: Int = 0, val begun: String = "", val ended: String = "",
) {
    /** Länger nichts gesehen. [last]: zuletzt gesehen, falls bekannt; sonst zählt die letzte Änderung. Ohne Datum gilt nichts als pausiert. */
    fun paused(last: String?, today: LocalDate = LocalDate.now()): Boolean =
        runCatching { LocalDate.parse((last ?: touched).take(10)) }.getOrNull()?.let { ChronoUnit.DAYS.between(it, today) > 60 } ?: false

    /** Nichts mehr offen: alles gesehen oder, bei laufenden Serien, bis zur Folge dieser Woche (geschätzt ab dem Start, MyAnimeList nennt sie nicht). */
    fun upToDate(today: LocalDate = LocalDate.now()): Boolean {
        if (total > 0 && watched >= total) return true
        val first = if (airing) runCatching { LocalDate.parse(start) }.getOrNull() else null
        return first != null && watched > 0 && watched >= ChronoUnit.DAYS.between(first, today) / 7 + 1
    }
}

/** Offizielle Schnittstelle von MyAnimeList, angemeldet auf deren Seite (OAuth mit PKCE, ohne Passwort in der App). */
class MyAnimeList(private val client: String, private val site: String = "https://myanimelist.net", private val api: String = "https://api.myanimelist.net/v2", private val pauses: List<Long> = listOf(2_000, 8_000), private val gap: Long = 0, private val patience: Int = 20_000) {
    /**
     * Seite zum Anmelden. [verifier] braucht danach [login]. Nur die nötigsten Angaben, wie andere Apps sie schicken. Fremde Antworten scheitern am [verifier].
     */
    fun page(verifier: String) = "$site/v1/oauth2/authorize?" + LoungeClient.form(
        mapOf("client_id" to client, "code_challenge" to verifier, "response_type" to "code"),
    )

    /** [answer]: die Adresse, mit der der Browser zurückkommt. Null, wenn abgelehnt oder nicht von uns angestoßen. */
    fun login(answer: String, verifier: String): MalLogin? {
        val query = answer.substringAfter('?', "").substringBefore('#').split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
        val code = query["code"] ?: return null
        if (verifier.isEmpty()) return null
        return token(mapOf("grant_type" to "authorization_code", "code" to code, "code_verifier" to verifier))
    }

    fun renew(old: MalLogin): MalLogin = token(mapOf("grant_type" to "refresh_token", "refresh_token" to old.refresh))

    private fun token(fields: Map<String, String>): MalLogin {
        val answer = call("POST", "$site/v1/oauth2/token", null, fields + ("client_id" to client))
        return MalLogin(answer.getString("access_token"), answer.getString("refresh_token"), System.currentTimeMillis() + answer.getLong("expires_in") * 1000)
    }

    fun watching(login: MalLogin): List<Anime> {
        val list = call("GET", "$api/users/@me/animelist?status=watching&sort=list_updated_at&limit=100&nsfw=true&fields=list_status,$FIELDS", login).getJSONArray("data")
        return (0 until list.length()).map { list.getJSONObject(it) }.map { anime(it.getJSONObject("node"), it.optJSONObject("list_status")) }
    }

    /** Alles Abgeschlossene, zuletzt Geändertes zuerst. */
    fun completed(login: MalLogin): List<Anime> {
        val all = mutableListOf<Anime>()
        do {
            val list = call("GET", "$api/users/@me/animelist?status=completed&sort=list_updated_at&limit=500&offset=${all.size}&nsfw=true&fields=list_status,$FIELDS", login).getJSONArray("data")
            (0 until list.length()).map { list.getJSONObject(it) }.mapTo(all) { anime(it.getJSONObject("node"), it.optJSONObject("list_status")) }
        } while (list.length() == 500)
        return all
    }

    /** [score]: 1 bis 10, 0 löscht die Bewertung. */
    fun rate(login: MalLogin, anime: Anime, score: Int): Anime {
        require(score in 0..10)
        call("PUT", "$api/anime/${anime.id}/my_list_status", login, mapOf("score" to "$score"))
        return anime.copy(score = score)
    }

    /** Trägt nur Beginn und Ende nach, z. B. „2026-03-01“. */
    fun dates(login: MalLogin, anime: Anime, begun: String?, ended: String?) { call("PUT", "$api/anime/${anime.id}/my_list_status", login, dates(begun, ended)) }
    private fun dates(begun: String?, ended: String?) = listOfNotNull(begun?.let { "start_date" to it }, ended?.let { "finish_date" to it }).toMap()

    fun search(login: MalLogin, text: String): List<Anime> {
        val list = call("GET", "$api/anime?limit=10&nsfw=true&fields=my_list_status,$FIELDS&q=" + URLEncoder.encode(text.take(64), "UTF-8"), login).getJSONArray("data")
        return (0 until list.length()).map { list.getJSONObject(it).getJSONObject("node") }.map { anime(it, it.optJSONObject("my_list_status")) }
    }

    fun find(login: MalLogin, id: Int): Anime = call("GET", "$api/anime/$id?fields=my_list_status%7Bstart_date,finish_date%7D,$FIELDS", login).let { anime(it, it.optJSONObject("my_list_status")) }

    /** Direkte Fortsetzungen, z. B. der zweite Teil einer geteilten Staffel. */
    fun sequels(login: MalLogin, id: Int) = related(login, id, "sequel")
    fun prequels(login: MalLogin, id: Int) = related(login, id, "prequel")

    private fun related(login: MalLogin, id: Int, relation: String): List<Anime> {
        val list = call("GET", "$api/anime/$id?fields=related_anime", login).optJSONArray("related_anime") ?: return emptyList()
        return (0 until list.length()).map { list.getJSONObject(it) }.filter { it.optString("relation_type") == relation }.map { find(login, it.getJSONObject("node").getInt("id")) }
    }

    /** Trägt die gesehenen Folgen ein; mit der letzten wird der Anime abgeschlossen. */
    fun watched(login: MalLogin, anime: Anime, episodes: Int, begun: String? = null, ended: String? = null): Anime {
        val count = if (anime.total > 0) episodes.coerceIn(0, anime.total) else maxOf(episodes, 0)
        val status = if (anime.total > 0 && count == anime.total) "completed" else "watching"
        call("PUT", "$api/anime/${anime.id}/my_list_status", login, mapOf("num_watched_episodes" to "$count", "status" to status) + dates(begun, ended.takeIf { status == "completed" }))
        return anime.copy(watched = count, status = status)
    }

    private fun anime(node: JSONObject, status: JSONObject?) = Anime(
        node.getInt("id"), node.optJSONObject("alternative_titles")?.optString("en")?.ifEmpty { null } ?: node.getString("title"),
        node.optJSONObject("main_picture")?.optString("medium"), status?.optInt("num_episodes_watched") ?: 0, node.optInt("num_episodes"), status?.optString("status").orEmpty(),
        buildSet {
            add(node.getString("title"))
            val more = node.optJSONObject("alternative_titles") ?: return@buildSet
            more.optString("en").ifEmpty { null }?.let(::add)
            more.optJSONArray("synonyms")?.let { list -> (0 until list.length()).forEach { add(list.getString(it)) } }
        },
        node.optString("start_date"), node.optString("media_type"), node.optString("status") == "currently_airing", status?.optString("updated_at").orEmpty(),
        status?.optInt("score") ?: 0, status?.optString("start_date").orEmpty(), status?.optString("finish_date").orEmpty(),
    )

    /** Bei langen Listen bremst MyAnimeList manchmal; Abfragen warten dann kurz und versuchen es noch einmal. */
    private fun call(method: String, url: String, login: MalLogin?, fields: Map<String, String>? = null): JSONObject {
        // Anmelden (POST) darf nicht doppelt laufen; Eintragen (PUT) setzt feste Werte und schadet auch zweimal nicht.
        for (wait in if (method != "POST") pauses else emptyList()) {
            try { return once(method, url, login, fields) } catch (e: LoungeException) {
                if (e.httpStatus != SILENT && (method != "GET" || e.httpStatus != 429 && e.httpStatus !in 300..399 && e.httpStatus !in 500..599)) throw e
            }
            Thread.sleep(wait)
        }
        return once(method, url, login, fields)
    }

    /** Höchstens eine Abfrage je [gap] Millisekunden, über alle Aufrufer hinweg. */
    private fun pace() {
        if (gap <= 0) return
        val wait = synchronized(MyAnimeList) { val now = System.nanoTime() / 1_000_000; val at = maxOf(now, next); next = at + gap; at - now }
        if (wait > 0) Thread.sleep(wait)
    }

    private fun once(method: String, url: String, login: MalLogin?, fields: Map<String, String>?, hops: Int = 0, cookies: String = ""): JSONObject {
        pace()
        val connection = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 10_000; readTimeout = patience; requestMethod = method; instanceFollowRedirects = false }
        try {
            if (cookies.isNotEmpty()) connection.setRequestProperty("Cookie", cookies)
            if (login != null) connection.setRequestProperty("Authorization", "Bearer ${login.access}")
            if (fields != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                connection.outputStream.use { it.write(LoungeClient.form(fields).toByteArray()) }
            }
            val status = connection.responseCode
            if (status in 300..399) {
                // Nur innerhalb desselben Servers folgen, sonst ginge der Zugangsschlüssel an Fremde.
                val from = URL(url); val to = connection.getHeaderField("Location")?.let { runCatching { URL(from, it) }.getOrNull() }
                val same = to != null && to.protocol == from.protocol && to.host == from.host && to.port == from.port
                if (same && hops < 3 && (method == "GET" || status == 307 || status == 308)) {
                    val fresh = connection.headerFields.filterKeys { it.equals("Set-Cookie", true) }.values.flatten().map { it.substringBefore(';') }
                    return once(method, to.toString(), login, fields, hops + 1, (listOf(cookies) + fresh).filter { it.isNotEmpty() }.joinToString("; "))
                }
                throw LoungeException("MyAnimeList antwortet mit $status" + (to?.let { ", Ziel ${it.host}${it.path}".take(80) } ?: ""), status)
            }
            if (status != 200) throw LoungeException("MyAnimeList antwortet mit $status", status)
            return JSONObject(connection.inputStream.reader().use { it.readText() })
        } catch (e: IOException) {
            // Eine hängende Abfrage ist kein Grund, alles abzubrechen: wie eine Bremse behandeln.
            throw e as? LoungeException ?: LoungeException("MyAnimeList antwortet nicht", SILENT)
        } finally { connection.disconnect() }
    }

    companion object {
        private const val FIELDS = "num_episodes,alternative_titles,start_date,media_type,status"
        private var next = 0L
        private const val SILENT = 408
        const val REDIRECT = "betterstreaming://mal"
        fun secret(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(50).also(SecureRandom()::nextBytes))
    }
}
