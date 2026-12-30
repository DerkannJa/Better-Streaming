package betterstreaming.core

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URL
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Ein auf einer Webseite gefundenes Video. */
data class WebVideo(val url: String, val page: String, val title: String) {
    val hls get() = isHls(url)
    val type get() = if (hls) "application/x-mpegURL" else if (path(url).endsWith(".webm")) "video/webm" else "video/mp4"

    companion object {
        private fun path(url: String) = runCatching { URI(url).path }.getOrNull().orEmpty().lowercase()
        internal fun isHls(url: String) = path(url).endsWith(".m3u8")

        /** Ob die Adresse ein ganzes Video ist, also kein Teilstück und kein anderes Format. */
        fun matches(url: String) = (url.startsWith("https://") || url.startsWith("http://")) && path(url).let { p -> listOf(".m3u8", ".mp4", ".m4v", ".webm").any(p::endsWith) }
    }
}

/** Was in einer HLS-Übersicht steht. [parts]: Adressen der einzelnen Qualitäten und Tonspuren. */
data class Playlist(val parts: List<String>, val fmp4: Boolean)

/**
 * Reicht Videos vom Handy an den Fernseher weiter. Nötig, weil viele Seiten Videos nur mit ihrer Herkunftsangabe
 * oder den Cookies des Handys herausgeben und der Fernseher beides nicht hat. Schutz im WLAN: nur Adressen mit geheimer Kennung.
 */
class Relay(private val headers: (url: String, page: String) -> Map<String, String>, private val allowed: (InetAddress) -> Boolean = ::public) : Closeable {
    private val server = ServerSocket(0)
    private val pool = Executors.newCachedThreadPool { Thread(it, "weitergabe").apply { isDaemon = true } }
    private val pages = ConcurrentHashMap<String, String>()

    init {
        pool.execute {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: IOException) { break }
                runCatching { pool.execute { socket.use { runCatching { serve(it) } } } }
            }
        }
    }

    /** Adresse, unter der [tv] das Video beim Handy abholt. */
    fun address(video: WebVideo, tv: String): String {
        val token = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        pages[token] = video.page
        // Der Weg zum Fernseher bestimmt die richtige eigene Adresse, auch wenn nebenbei ein VPN läuft.
        val own = DatagramSocket().use { it.connect(InetSocketAddress(tv, 9)); it.localAddress.hostAddress }
        return "http://$own:${server.localPort}" + local(token, video.url)
    }

    private fun local(token: String, url: String) =
        "/$token/" + Base64.getUrlEncoder().withoutPadding().encodeToString(url.toByteArray()) + if (WebVideo.isHls(url)) "/v.m3u8" else "/v.mp4"

    /** Liest die Übersicht, um Einzelteile zu erkennen. */
    fun inspect(video: WebVideo): Playlist {
        fun read(url: String) = fetch(url, video.page, null).let { c -> try { if (c.responseCode == 200) text(c.inputStream) else throw IOException("Antwort ${c.responseCode}") } finally { c.disconnect() } }
        val lines = read(video.url).lines()
        val parts = mutableListOf<String>()
        rewrite(video.url, lines.joinToString("\n")) { it.also(parts::add) }
        if (lines.none { it.startsWith("#EXT-X-STREAM-INF") }) return Playlist(emptyList(), lines.any { it.startsWith("#EXT-X-MAP") })
        val first = rewriteFirst(video.url, lines)
        return Playlist(parts, first != null && "#EXT-X-MAP" in read(first))
    }

    /** Größe in Bytes oder null, wenn die Seite sie nicht nennt. */
    fun size(video: WebVideo): Long? = fetch(video.url, video.page, "bytes=0-1").let { c ->
        try { c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: c.contentLengthLong.takeIf { c.responseCode == 200 && it > 0 } } finally { c.disconnect() }
    }

    private fun rewriteFirst(base: String, lines: List<String>) = lines.firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.let { URI(base).resolve(it.trim()).toString() }

    private fun serve(socket: Socket) {
        socket.soTimeout = 15_000
        val input = socket.getInputStream().buffered()
        val request = line(input) ?: return
        var range: String? = null
        while (true) {
            val header = line(input)?.ifEmpty { null } ?: break
            if (header.startsWith("range:", true)) range = header.substringAfter(':').trim().takeIf(RANGE::matches)
        }
        val out = socket.getOutputStream()
        fun answer(status: String, vararg lines: String) = out.write(("HTTP/1.1 $status\r\n" + (lines.toList() + CORS + "Connection: close").joinToString("\r\n") + "\r\n\r\n").toByteArray())
        val method = request.substringBefore(' ')
        val parts = request.split(' ').getOrNull(1).orEmpty().split('/')
        val page = pages[parts.getOrNull(1)]
        if (page == null || method !in setOf("GET", "HEAD", "OPTIONS")) return answer("404 Not Found", "Content-Length: 0")
        if (method == "OPTIONS") return answer("204 No Content")
        val url = String(Base64.getUrlDecoder().decode(parts[2]))
        val source = try { fetch(url, page, range) } catch (e: IOException) { return answer("502 Bad Gateway", "Content-Length: 0") }
        try {
            val status = source.responseCode
            if (status !in 200..299) return answer("$status Fehler", "Content-Length: 0")
            if (WebVideo.isHls(url) || source.contentType.orEmpty().contains("mpegurl", true)) {
                val body = rewrite(source.url.toString(), text(source.inputStream)) { local(parts[1], it) }.toByteArray()
                answer("200 OK", "Content-Type: application/x-mpegURL", "Content-Length: ${body.size}")
                if (method == "GET") out.write(body)
                return
            }
            answer(if (status == 206) "206 Partial Content" else "200 OK", *listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges").mapNotNull { n -> source.getHeaderField(n)?.let { "$n: $it" } }.toTypedArray())
            if (method == "GET") source.inputStream.copyTo(out, 64 * 1024)
        } finally { source.disconnect() }
    }

    /** Folgt Weiterleitungen selbst: Jede Station bekommt nur ihre eigenen Cookies, und keine darf ins Heimnetz zeigen. */
    private fun fetch(start: String, page: String, range: String?): HttpURLConnection {
        var url = start
        repeat(6) {
            val target = URL(url)
            if (target.protocol !in setOf("http", "https") || !InetAddress.getAllByName(target.host).all(allowed)) throw IOException("Adresse nicht erlaubt")
            val connection = (target.openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000; readTimeout = 20_000; instanceFollowRedirects = false
                headers(url, page).forEach(::setRequestProperty)
                setRequestProperty("Accept-Encoding", "identity") // sonst stimmen Länge und Bereich nicht
                if (range != null) setRequestProperty("Range", range)
            }
            if (connection.responseCode !in 300..399 || connection.responseCode == 304) return connection
            val next = connection.getHeaderField("Location") ?: throw IOException("Weiterleitung ohne Ziel")
            connection.disconnect()
            url = URL(target, next).toString()
        }
        throw IOException("Zu viele Weiterleitungen")
    }

    /** Danach gilt keine ausgegebene Adresse mehr. */
    fun forget() = pages.clear()

    override fun close() { server.close(); pool.shutdownNow(); pages.clear() }

    companion object {
        private val CORS = listOf("Access-Control-Allow-Origin: *", "Access-Control-Allow-Headers: *", "Access-Control-Expose-Headers: *")
        private val RANGE = Regex("""bytes=[0-9,\- ]+""")
        private val LINK = Regex("""URI="([^"]*)"""")
        private const val LIMIT = 8 shl 20

        internal fun public(a: InetAddress) = !(a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress || a.isMulticastAddress ||
            a.address.let { it.size == 16 && it[0].toInt() and 0xfe == 0xfc } || a.address.let { it.size == 4 && it[0].toInt() == 100 && it[1].toInt() and 0xc0 == 64 })

        /** Ersetzt jede Adresse in der Übersicht. */
        internal fun rewrite(base: String, text: String, change: (String) -> String): String {
            fun full(link: String) = URL(URL(base), link.trim()).toString()
            return text.lines().joinToString("\n") { line ->
                when {
                    line.isBlank() -> line
                    line.startsWith("#") -> LINK.replace(line) { m -> if (m.groupValues[1].let { it.startsWith("data:") || it.startsWith("skd:") }) m.value else "URI=\"${change(full(m.groupValues[1]))}\"" }
                    else -> change(full(line))
                }
            }
        }

        private fun text(input: InputStream): String {
            val out = java.io.ByteArrayOutputStream()
            val part = ByteArray(16_384)
            while (true) {
                val n = input.read(part)
                if (n < 0) return String(out.toByteArray())
                out.write(part, 0, n)
                if (out.size() > LIMIT) throw IOException("Übersicht zu groß")
            }
        }

        private fun line(input: InputStream): String? {
            val out = StringBuilder()
            while (out.length < 16_384) {
                val c = input.read()
                if (c < 0) return null
                if (c == '\n'.code) return out.toString().trimEnd('\r')
                out.append(c.toChar())
            }
            return null
        }
    }
}
