package betterstreaming.core

import java.io.IOException
import java.io.Reader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

data class Screen(val id: String, val name: String)

data class PlayerState(
    val videoId: String? = null,
    val status: Status = Status.UNKNOWN,
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val volume: Int? = null,
    val speed: Double = 1.0,
    /** Sprachkürzel der Untertitel, null = aus. */
    val subtitles: String? = null,
) {
    enum class Status { UNKNOWN, STOPPED, PLAYING, PAUSED, BUFFERING, AD }
}

/** Ohne bestätigtes Konto wird nichts abgespielt. Die Meldung ist für den Nutzer gedacht. */
class AccountException(message: String) : IllegalStateException(message)

class LoungeException(message: String, val httpStatus: Int? = null) : IOException(message)

/**
 * Fernsteuerung der YouTube-App auf einem Fernseher.
 *
 * Die Verbindung gehört zum Fernseher, nicht zum Video: Läuft die Sitzung ab, wird sie mit demselben
 * Bildschirm neu aufgebaut und der Befehl wiederholt. Klappt das nicht, gibt es einen Fehler;
 * auf dem Handy wird nie ersatzweise abgespielt.
 */
class LoungeClient(
    private val deviceName: String,
    private val deviceId: String,
    private val base: String = "https://www.youtube.com/api/lounge",
    /** Für Geräte ohne eigene Anmeldung: Abgespielt wird dann nur mit einem von YouTube bestätigten Konto. Null: Gerät ist selbst angemeldet. */
    private val account: (() -> Account?)? = null,
    private val onState: (PlayerState) -> Unit = {},
) {
    private class Session(val token: String, val account: Account?) {
        @Volatile var sid = ""
        @Volatile var gsession = ""
        @Volatile var lastEvent = 0
        var rid = 1
        var offset = 0
    }

    private var screen: Screen? = null
    @Volatile private var session: Session? = null
    @Volatile private var listening: HttpURLConnection? = null
    @Volatile var state = PlayerState()
        private set

    val connected: Boolean get() = session != null

    /** Ob YouTube das mitgeschickte Konto erkannt hat. */
    @Volatile var signedIn = false
        private set

    /** Nach An- oder Abmelden am Handy läuft die Verbindung noch mit dem alten Konto. */
    fun accountChanged(): Boolean {
        val current = session ?: return false
        return account != null && (!signedIn || account.invoke()?.sameAs(current.account) != true)
    }

    /** Vor dem Start der TV-App aufrufen, damit dort nichts umsonst aufgeht. */
    fun requireAccount(): Account? =
        if (account == null) null else account.invoke() ?: throw AccountException(NO_LOGIN)

    /** Koppelt über den Code aus YouTube am TV: Einstellungen > Mit TV-Code verknüpfen. */
    fun pair(code: String): Screen = pairWith(code.filter(Char::isDigit))

    /** Wie [pair], aber mit dem selbst erzeugten Code aus [DialFinder.launch]. */
    fun pairWith(code: String): Screen {
        val body = post("$base/pairing/get_screen", mapOf("pairing_code" to code))
        val found = JSONObject(body).getJSONObject("screen")
        return Screen(found.getString("screenId"), found.optString("name", "Fernseher"))
    }

    /** Ob die YouTube-App dieses Bildschirms gerade läuft. */
    fun isOnline(screenId: String): Boolean {
        val answer = post("$base/pairing/get_screen_availability", mapOf("lounge_token" to token(screenId)))
        return JSONObject(answer).optJSONArray("screens")?.optJSONObject(0)?.optString("status") == "online"
    }

    private fun token(screenId: String): String {
        val answer = JSONObject(post("$base/pairing/get_lounge_token_batch", mapOf("screen_ids" to screenId)))
        return answer.optJSONArray("screens")?.optJSONObject(0)?.optString("loungeToken").orEmpty()
    }

    @Synchronized
    fun use(target: Screen) {
        if (screen?.id == target.id) return
        screen = target
        drop()
        state = PlayerState()
    }

    @Synchronized
    fun connect() {
        val target = screen ?: throw LoungeException("Kein Fernseher ausgewählt")
        drop()
        val token = token(target.id)
        if (token.isEmpty()) throw LoungeException("${target.name} ist nicht mehr gekoppelt")

        session = if (account == null) bind(token, null) else bindWithAccount(token)
        onState(state)
    }

    /** Niemals auf eine Verbindung ohne Konto ausweichen: Dann käme Werbung. */
    private fun bindWithAccount(token: String): Session {
        var problem = ""
        repeat(2) {
            val mine = requireAccount() // beim zweiten Mal mit inzwischen erneuerten Cookies
            try {
                val fresh = bind(token, mine)
                if (signedIn) return fresh
                problem = "nicht bestätigt"
            } catch (e: LoungeException) {
                if ((e.httpStatus ?: 0) !in 300..499) throw e
                problem = "abgelehnt, Code ${e.httpStatus}"
            }
        }
        throw AccountException("Nicht gestartet, sonst käme Werbung: YouTube hat dein Konto $problem. Bitte in der App bei YouTube ab- und wieder anmelden.")
    }

    private fun bind(token: String, account: Account?): Session {
        val fresh = Session(token, account)
        state = PlayerState()
        signedIn = false
        val greeting = post(
            "$base/bc/bind?" + form(mapOf<String, Any>("RID" to 1, "VER" to 8, "CVER" to 1, "auth_failure_option" to "send_error") + account?.parameters.orEmpty()),
            mapOf(
                "app" to "web", "mdx-version" to 3, "name" to deviceName, "id" to deviceId,
                "device" to "REMOTE_CONTROL", "capabilities" to "que,dsdtr,atp,vsp",
                "magnaKey" to "cloudPairedDevice", "ui" to "false", "theme" to "cl", "loungeIdToken" to token,
            ),
            account,
        )
        greeting.reader().use { reader -> readChunks(reader) { handle(fresh, it) } }
        if (fresh.sid.isEmpty() || fresh.gsession.isEmpty()) throw LoungeException("Unerwartete Antwort von YouTube")
        return fresh
    }

    fun play(link: YouTubeLink) = command(
        "setPlaylist",
        buildMap {
            link.videoId?.let { put("videoId", it) }
            link.listId?.let { put("listId", it) }
            put("currentTime", link.startSeconds)
            // Mit Video-ID bestimmt YouTube den Platz in der Liste selbst (-1).
            put("currentIndex", if (link.videoId != null) -1 else 0)
        },
    )

    fun enqueue(videoId: String) = command("addVideo", mapOf("videoId" to videoId))
    fun playNext(videoId: String) = command("insertVideo", mapOf("videoId" to videoId))
    fun resume() = command("play")
    fun pause() = command("pause")
    fun next() = command("next")
    fun previous() = command("previous")
    fun seekTo(seconds: Double) = command("seekTo", mapOf("newTime" to maxOf(seconds, 0.0)))
    fun setVolume(percent: Int) = command("setVolume", mapOf("volume" to percent.coerceIn(0, 100)))
    fun remove(videoId: String) = command("removeVideo", mapOf("videoId" to videoId))
    fun setSpeed(speed: Double) = command("setPlaybackSpeed", mapOf("playbackSpeed" to speed.coerceIn(0.25, 2.0)))
    /** Null schaltet sie aus. Gibt es die Sprache im Video nicht, bleibt der Fernseher bei „aus“. */
    fun setSubtitles(videoId: String, language: String?) = command("setSubtitlesTrack", mapOf("videoId" to videoId) + if (language != null) mapOf("languageCode" to language) else emptyMap())
    fun skipAd() = command("skipAd")

    @Synchronized
    private fun command(name: String, args: Map<String, Any> = emptyMap()) {
        val existing = session != null
        if (!existing) connect()
        try {
            send(name, args)
        } catch (e: LoungeException) {
            // Nur abgelehnte Befehle wiederholen. Nach einem Zeitlimit ist unklar, ob der
            // Fernseher ihn schon ausgeführt hat; ein Video käme sonst doppelt in die Warteschlange.
            if (!existing || e.httpStatus !in setOf(400, 401, 404, 410)) throw e
            connect()
            send(name, args)
        }
    }

    private fun send(name: String, args: Map<String, Any>) {
        val current = session ?: throw LoungeException("Nicht verbunden")
        current.rid++
        val body = mapOf("count" to 1, "ofs" to current.offset, "req0__sc" to name) +
            args.mapKeys { "req0_${it.key}" }
        post("$base/bc/bind?" + form(parameters(current) + ("RID" to current.rid)), body, current.account)
        current.offset++
    }

    /**
     * Wartet auf Meldungen des Fernsehers, bis die Leitung endet. Blockiert, gehört in einen eigenen Thread.
     * Liefert false, wenn die Sitzung ungültig ist und [connect] nötig wird.
     */
    fun listen(): Boolean {
        val current = session ?: return false
        val query = parameters(current) + mapOf("RID" to "rpc", "CI" to 0, "TYPE" to "xmlhttp")
        val connection = open("$base/bc/bind?" + form(query), current.account)
        listening = connection
        try {
            if (session !== current) return false
            connection.readTimeout = 90_000 // tote Leitungen (WLAN-Wechsel) nicht ewig halten
            val status = connection.responseCode
            if (status in setOf(400, 401, 404, 410)) {
                forget(current)
                return false
            }
            if (status != 200) throw LoungeException("YouTube antwortet mit $status", status)
            connection.inputStream.reader().use { reader -> readChunks(reader) { handle(current, it) } }
            return session === current
        } finally {
            if (listening === connection) listening = null
            connection.disconnect()
        }
    }

    /** Trennt nur die Fernsteuerung; das Video am Fernseher läuft weiter. */
    @Synchronized
    fun close() = drop()

    private fun drop() {
        session = null
        listening?.disconnect()
        listening = null
    }

    @Synchronized
    private fun forget(old: Session) {
        if (session === old) session = null
    }

    private fun parameters(s: Session) = mapOf(
        "name" to deviceName, "loungeIdToken" to s.token, "SID" to s.sid, "AID" to s.lastEvent,
        "gsessionid" to s.gsession, "device" to "REMOTE_CONTROL", "app" to "youtube-desktop", "VER" to 8, "v" to 2,
    ) + s.account?.parameters.orEmpty()

    private fun handle(source: Session, events: JSONArray) {
        for (i in 0 until events.length()) {
            val event = events.getJSONArray(i)
            source.lastEvent = event.getInt(0)
            val content = event.getJSONArray(1)
            val data = content.optJSONObject(1)
            when (content.optString(0)) {
                "c" -> source.sid = content.getString(1)
                "S" -> source.gsession = content.getString(1)
                "loungeStatus" -> if (source.account != null && data != null) signedIn = recognized(data)
                "nowPlaying" -> data?.let {
                    // Ohne Video-ID meldet der Fernseher, dass nichts mehr läuft.
                    val video = it.optString("videoId").ifEmpty { null }
                    publish(source, playback(state.copy(videoId = video), it))
                }
                "onStateChange" -> data?.let { publish(source, playback(state, it)) }
                "onVolumeChanged" -> data?.let {
                    publish(source, state.copy(volume = it.optString("volume").toDoubleOrNull()?.toInt()))
                }
                "onPlaybackSpeedChanged" -> data?.optString("playbackSpeed")?.toDoubleOrNull()?.takeIf { it > 0 }?.let { publish(source, state.copy(speed = it)) }
                "onSubtitlesTrackChanged" -> data?.let { publish(source, state.copy(subtitles = it.optString("languageCode").ifEmpty { null })) }
                "loungeScreenDisconnected" -> forget(source)
            }
        }
    }

    /** YouTube nennt zu jeder Fernbedienung das Konto, falls es sie einem zuordnen konnte. */
    private fun recognized(status: JSONObject): Boolean {
        val devices = runCatching { JSONArray(status.optString("devices")) }.getOrNull() ?: return false
        return (0 until devices.length()).mapNotNull { devices.optJSONObject(it) }
            .any { it.optString("id") == deviceId && (it.optString("user").isNotEmpty() || it.optString("obfuscatedGaiaId").isNotEmpty()) }
    }

    private fun publish(source: Session, next: PlayerState) {
        // Nachzügler einer alten Sitzung dürfen den neuen Fernseher nicht überschreiben.
        if (session != null && session !== source) return
        state = next
        onState(next)
    }

    private fun playback(old: PlayerState, data: JSONObject) = old.copy(
        status = when (data.optString("state")) {
            "-1", "0", "4" -> PlayerState.Status.STOPPED
            "1" -> PlayerState.Status.PLAYING
            "2" -> PlayerState.Status.PAUSED
            "3" -> PlayerState.Status.BUFFERING
            "1081" -> PlayerState.Status.AD
            else -> old.status
        },
        position = data.optString("currentTime").toDoubleOrNull() ?: old.position,
        duration = data.optString("duration").toDoubleOrNull() ?: old.duration,
    )

    private fun open(url: String, account: Account? = null) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 10_000
        if (account != null) {
            instanceFollowRedirects = false // Die Anmeldung darf nirgendwo anders landen.
            account.headers().forEach(::setRequestProperty)
        }
    }

    private fun post(url: String, body: Map<String, Any>, account: Account? = null): String {
        val connection = open(url, account)
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
            connection.outputStream.use { it.write(form(body).toByteArray()) }
            val status = connection.responseCode
            if (status != 200) throw LoungeException("YouTube antwortet mit $status", status)
            return connection.inputStream.reader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val NO_LOGIN = "Nicht gestartet, sonst käme Werbung: Bitte zuerst in der App bei YouTube anmelden."

        internal fun form(values: Map<String, Any>) = values.entries.joinToString("&") {
            URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value.toString(), "UTF-8")
        }

        /** Format: Zeile mit der Zeichenzahl, danach genau so viele Zeichen JSON. */
        internal fun readChunks(reader: Reader, onChunk: (JSONArray) -> Unit) {
            while (true) {
                val header = StringBuilder()
                while (true) {
                    val c = reader.read()
                    if (c < 0) return
                    if (c == '\n'.code) { if (header.isEmpty()) continue else break }
                    header.append(c.toChar())
                }
                val length = header.toString().trim().toIntOrNull()
                    ?: throw LoungeException("Unerwartete Antwort von YouTube")
                val chunk = CharArray(length)
                var filled = 0
                while (filled < length) {
                    val n = reader.read(chunk, filled, length - filled)
                    if (n < 0) return
                    filled += n
                }
                onChunk(JSONArray(String(chunk)))
            }
        }
    }
}
