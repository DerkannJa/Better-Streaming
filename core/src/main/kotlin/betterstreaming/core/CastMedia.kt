package betterstreaming.core

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import org.json.JSONObject

data class MediaState(val status: Status = Status.LOADING, val position: Double = 0.0, val duration: Double = 0.0) {
    enum class Status { LOADING, PLAYING, PAUSED, ENDED, FAILED }
}

/** Spielt eine Videoadresse mit dem Standard-Player des Chromecasts. [run] blockiert bis zum Ende der Verbindung. */
class CastMedia(private val socket: Socket, private val onState: (MediaState) -> Unit) : Closeable {
    constructor(host: String, port: Int, onState: (MediaState) -> Unit) : this(CastLauncher.tls(host, port), onState)

    private val out = socket.getOutputStream()
    @Volatile private var transport = ""
    @Volatile private var media = 0
    private var request = 10

    @Synchronized
    private fun send(target: String, namespace: String, json: JSONObject) {
        out.write(CastLauncher.frame(CastLauncher.encode(CastLauncher.Message("sender-0", target, "urn:x-cast:com.google.cast.$namespace", json.toString()))))
        out.flush()
    }

    fun run(url: String, type: String, title: String, fmp4: Boolean) {
        val input = DataInputStream(socket.getInputStream().buffered())
        send(PLATFORM, "tp.connection", JSONObject().put("type", "CONNECT"))
        send(PLATFORM, "receiver", JSONObject().put("type", "LAUNCH").put("appId", PLAYER).put("requestId", 1))
        socket.soTimeout = 10_000
        var quiet = 0
        while (true) {
            val size = try { input.readInt() } catch (_: SocketTimeoutException) {
                if (++quiet > 2) throw IOException("Chromecast antwortet nicht")
                send(PLATFORM, "tp.heartbeat", JSONObject().put("type", "PING"))
                continue
            }
            quiet = 0
            if (size !in 0..1_000_000) throw IOException("Ungültige Antwort vom Chromecast")
            val message = CastLauncher.decode(ByteArray(size).also(input::readFully))
            val json = runCatching { JSONObject(message.payload) }.getOrNull() ?: continue
            when (json.optString("type")) {
                "PING" -> send(message.source, "tp.heartbeat", JSONObject().put("type", "PONG"))
                "LAUNCH_ERROR" -> throw IOException("Der Player startet nicht")
                "RECEIVER_STATUS" -> {
                    val apps = json.optJSONObject("status")?.optJSONArray("applications")
                    val app = (0 until (apps?.length() ?: 0)).map { apps!!.getJSONObject(it) }.firstOrNull { it.optString("appId") == PLAYER }
                    if (app == null) { if (transport.isNotEmpty()) return onState(MediaState(MediaState.Status.ENDED)) else continue }
                    if (transport.isNotEmpty()) continue
                    transport = app.getString("transportId")
                    send(transport, "tp.connection", JSONObject().put("type", "CONNECT"))
                    val source = JSONObject().put("contentId", url).put("contentType", type).put("streamType", "BUFFERED")
                        .put("metadata", JSONObject().put("metadataType", 0).put("title", title))
                    if (fmp4) source.put("hlsSegmentFormat", "fmp4").put("hlsVideoSegmentFormat", "fmp4")
                    send(transport, "media", JSONObject().put("type", "LOAD").put("requestId", 2).put("autoplay", true).put("currentTime", 0).put("media", source))
                }
                "LOAD_FAILED", "LOAD_CANCELLED", "INVALID_REQUEST" -> if (media == 0) return onState(MediaState(MediaState.Status.FAILED))
                "MEDIA_STATUS" -> if (!report(json)) return
                "CLOSE" -> if (message.source == transport) return onState(MediaState(MediaState.Status.ENDED))
            }
        }
    }

    private var duration = 0.0

    /** False, wenn das Video vorbei ist. */
    private fun report(json: JSONObject): Boolean {
        val status = json.optJSONArray("status")?.optJSONObject(0) ?: return true
        media = status.optInt("mediaSessionId", media)
        status.optJSONObject("media")?.optDouble("duration")?.takeIf { it > 0 }?.let { duration = it }
        val state = when (status.optString("playerState")) {
            "PLAYING" -> MediaState.Status.PLAYING
            "PAUSED" -> MediaState.Status.PAUSED
            "IDLE" -> when (status.optString("idleReason")) { "ERROR" -> MediaState.Status.FAILED; "" -> return true; else -> MediaState.Status.ENDED }
            else -> MediaState.Status.LOADING
        }
        onState(MediaState(state, status.optDouble("currentTime").takeIf { it >= 0 } ?: 0.0, duration))
        return state != MediaState.Status.ENDED && state != MediaState.Status.FAILED
    }

    private fun command(type: String, edit: JSONObject.() -> Unit = {}) {
        if (media != 0) send(transport, "media", JSONObject().put("type", type).put("mediaSessionId", media).put("requestId", ++request).apply(edit))
    }
    fun play() = command("PLAY")
    fun pause() = command("PAUSE")
    fun stop() = command("STOP")
    fun seekTo(seconds: Double) = command("SEEK") { put("currentTime", maxOf(seconds, 0.0)) }

    override fun close() = socket.close()

    private companion object {
        const val PLAYER = "CC1AD845"
        const val PLATFORM = "receiver-0"
    }
}
