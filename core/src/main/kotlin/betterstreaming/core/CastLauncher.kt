package betterstreaming.core

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import org.json.JSONObject

/** Startet YouTube auf einem Chromecast und liefert die Kennung für [LoungeClient]. */
object CastLauncher {
    private const val YOUTUBE = "233637DE"
    private const val PLATFORM = "receiver-0"
    private const val CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
    private const val HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
    private const val RECEIVER = "urn:x-cast:com.google.cast.receiver"
    private const val MDX = "urn:x-cast:com.google.youtube.mdx"

    internal data class Message(val source: String, val target: String, val namespace: String, val payload: String)

    /** Mit [launch] = false kommt null zurück, falls YouTube dort gerade nicht läuft. */
    fun screenId(host: String, port: Int = 8009, launch: Boolean = true, timeoutMs: Int = 20_000): String? =
        tls(host, port).use { screenId(it, timeoutMs, launch) }

    internal fun screenId(socket: Socket, timeoutMs: Int, launch: Boolean = true): String? {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        val input = DataInputStream(socket.getInputStream().buffered())
        fun send(target: String, namespace: String, json: String) {
            socket.getOutputStream().apply { write(frame(encode(Message("sender-0", target, namespace, json)))); flush() }
        }
        send(PLATFORM, CONNECTION, """{"type":"CONNECT"}""")
        send(PLATFORM, RECEIVER, """{"type":"GET_STATUS","requestId":1}""")
        var launched = false
        var transport: String? = null
        while (true) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) throw SocketTimeoutException("Chromecast antwortet nicht")
            socket.soTimeout = left.toInt().coerceAtLeast(1)
            val size = input.readInt()
            if (size !in 0..65_536) throw IOException("Ungültige Antwort vom Chromecast")
            val message = decode(ByteArray(size).also(input::readFully))
            val json = runCatching { JSONObject(message.payload) }.getOrNull() ?: continue
            when (json.optString("type")) {
                "PING" -> send(message.source, HEARTBEAT, """{"type":"PONG"}""")
                "LAUNCH_ERROR" -> throw IOException("YouTube startet nicht: ${json.optString("reason")}")
                "RECEIVER_STATUS" -> {
                    if (transport != null) continue
                    val apps = json.optJSONObject("status")?.optJSONArray("applications")
                    val app = (0 until (apps?.length() ?: 0)).map { apps!!.getJSONObject(it) }
                        .firstOrNull { it.optString("appId") == YOUTUBE }
                    val id = app?.optString("transportId").orEmpty()
                    if (id.isNotEmpty()) {
                        transport = id
                        send(id, CONNECTION, """{"type":"CONNECT"}""")
                        send(id, MDX, """{"type":"getMdxSessionStatus"}""")
                    } else if (!launch) {
                        return null
                    } else if (!launched) {
                        launched = true
                        send(PLATFORM, RECEIVER, """{"type":"LAUNCH","appId":"$YOUTUBE","requestId":2}""")
                    }
                }
                "mdxSessionStatus" -> json.optJSONObject("data")?.optString("screenId")
                    ?.takeIf { it.isNotEmpty() }?.let { return it }
            }
        }
    }

    /** Ob der Fernseher am Chromecast an ist. Der Chromecast selbst läuft immer; meldet er nichts dazu, gilt er als an. */
    fun awake(host: String, port: Int = 8009): Boolean = tls(host, port).use { awake(it, 4_000) }

    internal fun awake(socket: Socket, timeoutMs: Int): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        val input = DataInputStream(socket.getInputStream().buffered())
        for ((namespace, json) in listOf(CONNECTION to """{"type":"CONNECT"}""", RECEIVER to """{"type":"GET_STATUS","requestId":1}""")) {
            socket.getOutputStream().apply { write(frame(encode(Message("sender-0", PLATFORM, namespace, json)))); flush() }
        }
        while (true) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) throw SocketTimeoutException("Chromecast antwortet nicht")
            socket.soTimeout = left.toInt().coerceAtLeast(1)
            val size = input.readInt()
            if (size !in 0..65_536) throw IOException("Ungültige Antwort vom Chromecast")
            val json = runCatching { JSONObject(decode(ByteArray(size).also(input::readFully)).payload) }.getOrNull() ?: continue
            if (json.optString("type") == "RECEIVER_STATUS") return json.optJSONObject("status")?.optBoolean("isStandBy") != true
        }
    }

    internal fun tls(host: String, port: Int): Socket {
        // Chromecasts zeigen selbst signierte Zertifikate, die sich nicht gegen System-CAs prüfen lassen.
        // Gilt nur für diese Verbindung im Heimnetz; hier werden keine Zugangsdaten übertragen.
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) = Unit
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        val factory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }.socketFactory
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(host, port), 5_000)
            return factory.createSocket(plain, host, port, true)
        } catch (e: IOException) {
            plain.close()
            throw e
        }
    }

    // CastMessage ist ein kleines Protobuf mit festen Feldern; dafür lohnt keine Bibliothek.
    internal fun frame(body: ByteArray): ByteArray =
        byteArrayOf((body.size ushr 24).toByte(), (body.size ushr 16).toByte(), (body.size ushr 8).toByte(), body.size.toByte()) + body

    internal fun encode(m: Message): ByteArray = ByteArrayOutputStream().apply {
        fun varint(value: Int) { var v = value; while (v > 127) { write((v and 127) or 128); v = v ushr 7 }; write(v) }
        fun text(field: Int, value: String) { val b = value.toByteArray(); varint(field shl 3 or 2); varint(b.size); write(b, 0, b.size) }
        varint(1 shl 3); varint(0)
        text(2, m.source); text(3, m.target); text(4, m.namespace)
        varint(5 shl 3); varint(0)
        text(6, m.payload)
    }.toByteArray()

    internal fun decode(data: ByteArray): Message {
        var at = 0
        fun varint(): Int {
            var result = 0; var shift = 0
            while (shift < 35) {
                if (at >= data.size) throw IOException("Abgeschnittene Nachricht")
                val b = data[at++].toInt()
                result = result or ((b and 127) shl shift)
                if (b and 128 == 0) return result
                shift += 7
            }
            throw IOException("Ungültige Nachricht")
        }
        val texts = HashMap<Int, String>()
        while (at < data.size) {
            val key = varint()
            when (key and 7) {
                0 -> varint()
                2 -> {
                    val n = varint()
                    if (n < 0 || n > data.size - at) throw IOException("Abgeschnittene Nachricht")
                    texts[key ushr 3] = String(data, at, n)
                    at += n
                }
                else -> throw IOException("Ungültige Nachricht")
            }
        }
        return Message(texts[2].orEmpty(), texts[3].orEmpty(), texts[4].orEmpty(), texts[6].orEmpty())
    }
}
