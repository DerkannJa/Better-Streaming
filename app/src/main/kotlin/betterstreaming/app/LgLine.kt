package betterstreaming.app

import android.annotation.SuppressLint
import betterstreaming.core.LgApps
import java.io.Closeable
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import okhttp3.*

/** WebSocket zum LG-Fernseher. */
class LgLine private constructor(private val host: String) : LgApps.Line, Closeable {
    private val inbox = LinkedBlockingQueue<Any>()
    private var socket: WebSocket? = null

    private fun connect(url: String): Boolean {
        inbox.clear()
        socket = CLIENT.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { inbox += OPEN }
            override fun onMessage(webSocket: WebSocket, text: String) { inbox += text }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { inbox += CLOSED }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { inbox += CLOSED }
        })
        return inbox.poll(6, TimeUnit.SECONDS) === OPEN
    }

    override fun send(text: String) { if (socket?.send(text) != true) throw IOException("Verbindung zum Fernseher getrennt") }

    override fun receive(seconds: Long): String? {
        val next = inbox.poll(seconds, TimeUnit.SECONDS) ?: return null
        return next as? String ?: throw IOException("Verbindung zum Fernseher getrennt")
    }

    override fun close() { socket?.cancel() }

    companion object {
        private val OPEN = Any()
        private val CLOSED = Any()

        /** Neuere Geräte nehmen nur verschlüsselte Verbindungen, ältere nur unverschlüsselte. */
        fun open(host: String): LgLine {
            for (url in listOf("wss://$host:3001", "ws://$host:3000")) {
                val line = LgLine(host)
                if (line.connect(url)) return line
                line.close()
            }
            error("Fernseher ist aus oder nicht erreichbar")
        }

        // LG-Fernseher zeigen selbst signierte Zertifikate. Gilt nur für diese Verbindung im Heimnetz.
        private val CLIENT by lazy {
            val trust = @SuppressLint("CustomX509TrustManager") object : X509TrustManager {
                @SuppressLint("TrustAllX509TrustManager") override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = Unit
                @SuppressLint("TrustAllX509TrustManager") override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) = Unit
                override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            }
            val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
            OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS)
                .sslSocketFactory(tls.socketFactory, trust).hostnameVerifier { _, _ -> true }.build()
        }
    }
}
