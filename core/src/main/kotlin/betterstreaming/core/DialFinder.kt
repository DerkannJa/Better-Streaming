package betterstreaming.core

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory

/** Findet Fire TV und Smart-TVs im WLAN über DIAL. */
object DialFinder {
    data class Device(val name: String, val youtubeUrl: String, val type: String = "Smart-TV", val id: String = "")

    fun locations(waitMs: Int = 3_000): Set<String> {
        val search = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n" +
            "ST: urn:dial-multiscreen-org:service:dial:1\r\n\r\n"
        val found = linkedSetOf<String>()
        DatagramSocket().use { socket ->
            val packet = DatagramPacket(search.toByteArray(), search.length, InetAddress.getByName("239.255.255.250"), 1900)
            repeat(2) { socket.send(packet) }
            val end = System.nanoTime() + waitMs * 1_000_000L
            while (true) {
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0) break
                socket.soTimeout = left.toInt().coerceAtLeast(1)
                val answer = DatagramPacket(ByteArray(4096), 4096)
                try { socket.receive(answer) } catch (_: SocketTimeoutException) { break }
                location(String(answer.data, 0, answer.length))?.let(found::add)
            }
        }
        return found
    }

    internal fun location(answer: String): String? = answer.lineSequence()
        .firstOrNull { it.startsWith("location:", ignoreCase = true) }?.substringAfter(':')?.trim()

    fun describe(location: String): Device? {
        val connection = open(location)
        try {
            if (connection.responseCode != 200) return null
            val apps = connection.getHeaderField("Application-URL") ?: return null
            val xml = connection.inputStream.use { it.readBytes() }
            val maker = text(xml, "manufacturer").orEmpty()
            if (isConsole(maker)) return null
            return Device(
                text(xml, "friendlyName") ?: "Fernseher", apps.trimEnd('/') + "/YouTube",
                typeOf(maker), text(xml, "UDN").orEmpty(),
            )
        } finally { connection.disconnect() }
    }

    /** Ob das Gerät antwortet, egal was. */
    fun reachable(device: Device): Boolean {
        val connection = open(device.youtubeUrl)
        return try { connection.responseCode > 0 } catch (_: java.io.IOException) { false } finally { connection.disconnect() }
    }

    /** Kennung der YouTube-App oder null, solange sie nicht läuft. */
    fun screenId(device: Device): String? {
        val connection = open(device.youtubeUrl)
        try {
            if (connection.responseCode != 200) return null
            val xml = connection.inputStream.use { it.readBytes() }
            // Manche Geräte nennen die Kennung auch bei geschlossener App.
            return if (text(xml, "state") == "stopped") null else text(xml, "screenId")
        } finally { connection.disconnect() }
    }

    /** Eine Xbox meldet sich auch im Standby als Empfänger, ist aber keiner, auf den hier gestreamt werden soll. Gilt für Hersteller und [Device.type]. */
    fun isConsole(maker: String) = maker.startsWith("Microsoft", true)

    internal fun typeOf(manufacturer: String): String {
        val maker = manufacturer.trim().substringBefore(' ').trimEnd(',')
        return when {
            maker.equals("Amazon", true) || maker.startsWith("Amazon", true) -> "Fire TV"
            maker.equals("Google", true) -> "Chromecast"
            maker.isEmpty() -> "Smart-TV"
            else -> "$maker-Fernseher"
        }
    }

    /**
     * Startet YouTube und liefert den HTTP-Status. Mit [pairingCode] meldet sich die TV-App bei YouTube an;
     * so klappt die Kopplung auch bei Geräten, die über DIAL keine Kennung nennen.
     */
    fun launch(device: Device, pairingCode: String): Int {
        val connection = open(device.youtubeUrl)
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            connection.outputStream.use { it.write("pairingCode=$pairingCode&theme=cl".toByteArray()) }
            return connection.responseCode
        } finally { connection.disconnect() }
    }

    internal fun text(xml: ByteArray, tag: String): String? {
        val nodes = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true; isExpandEntityReferences = false }
            .newDocumentBuilder().parse(xml.inputStream()).getElementsByTagNameNS("*", tag)
        return nodes.item(0)?.textContent?.trim()?.ifEmpty { null }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 3_000; readTimeout = 3_000
    }
}
