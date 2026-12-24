package betterstreaming.core

import java.net.URI
import java.net.URLDecoder

/** Video- und Playlist-Angaben aus einem YouTube-Link oder geteiltem Text. */
data class YouTubeLink(val videoId: String?, val listId: String?, val startSeconds: Int) {
    companion object {
        private val url = Regex("""https?://\S+""")
        private val id = Regex("""[A-Za-z0-9_-]{11}""")
        private val hosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")

        fun parse(text: String): YouTubeLink? =
            url.findAll(text).firstNotNullOfOrNull { parseUrl(it.value) }

        private fun parseUrl(raw: String): YouTubeLink? {
            val uri = runCatching { URI(raw) }.getOrNull() ?: return null
            val host = uri.host?.lowercase() ?: return null
            val query = uri.rawQuery.orEmpty().split('&').filter { '=' in it }.associate {
                it.substringBefore('=') to
                    runCatching { URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrDefault("")
            }
            val path = uri.path.orEmpty().trim('/').split('/')
            val video = when {
                host == "youtu.be" -> path.first()
                host !in hosts -> return null
                path.first() == "watch" -> query["v"]
                path.first() in setOf("shorts", "live", "embed") -> path.getOrNull(1)
                else -> null
            }?.takeIf { id.matches(it) }
            val list = query["list"]?.takeIf { it.isNotBlank() }
            if (video == null && list == null) return null
            return YouTubeLink(video, list, seconds(query["t"] ?: query["start"]))
        }

        private fun seconds(value: String?): Int {
            if (value == null) return 0
            value.toIntOrNull()?.let { return maxOf(it, 0) }
            val match = Regex("""(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?""").matchEntire(value) ?: return 0
            val (h, m, s) = match.destructured
            return (h.toIntOrNull() ?: 0) * 3600 + (m.toIntOrNull() ?: 0) * 60 + (s.toIntOrNull() ?: 0)
        }
    }
}
