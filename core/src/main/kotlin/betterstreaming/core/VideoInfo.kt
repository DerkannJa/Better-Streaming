package betterstreaming.core

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Gesponserter Abschnitt in Sekunden. */
data class Segment(val start: Double, val end: Double)

/** Öffentliche Angaben zu YouTube-Videos. */
class VideoInfo(private val sponsors: String = "https://sponsor.ajay.app", private val youtube: String = "https://www.youtube.com") {
    fun title(videoId: String): String? =
        get("$youtube/oembed?format=json&url=" + URLEncoder.encode("https://www.youtube.com/watch?v=$videoId", "UTF-8"))?.let { JSONObject(it).optString("title") }?.ifEmpty { null }

    /** Fragt nur mit den ersten vier Zeichen der Prüfsumme: SponsorBlock erfährt nicht, welches Video läuft. */
    fun sponsored(videoId: String): List<Segment> {
        val prefix = MessageDigest.getInstance("SHA-256").digest(videoId.toByteArray()).joinToString("") { "%02x".format(it) }.take(4)
        val answer = JSONArray(get("$sponsors/api/skipSegments/$prefix?categories=%5B%22sponsor%22%5D&actionTypes=%5B%22skip%22%5D") ?: return emptyList())
        val video = (0 until answer.length()).map { answer.getJSONObject(it) }.firstOrNull { it.optString("videoID") == videoId } ?: return emptyList()
        val list = video.getJSONArray("segments")
        return (0 until list.length()).map { list.getJSONObject(it).getJSONArray("segment") }.map { Segment(it.getDouble(0), it.getDouble(1)) }
            .filter { it.end - it.start >= 2 }.sortedBy { it.start }
    }

    /** Null, wenn es nichts gibt (404). */
    private fun get(url: String): String? {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 8_000; readTimeout = 8_000 }
        try {
            return when (val status = connection.responseCode) {
                200 -> connection.inputStream.reader().use { it.readText() }
                in 400..499 -> null
                else -> throw LoungeException("Antwort mit $status", status)
            }
        } finally { connection.disconnect() }
    }
}

/** Merkt sich, was schon übersprungen wurde: Wer absichtlich zurückspult, sieht die Stelle. */
class SponsorSkip {
    private var video = ""
    private val done = mutableSetOf<Segment>()

    /** Neue Stelle oder null. */
    fun target(videoId: String, position: Double, segments: List<Segment>): Double? {
        if (videoId != video) { video = videoId; done.clear() }
        val hit = segments.firstOrNull { position >= it.start && position < it.end - 1 && it !in done } ?: return null
        done += hit
        return hit.end
    }
}
