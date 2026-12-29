package betterstreaming.core

/** Ein Player am Fire TV, Zeiten in Sekunden. [duration] ist 0, wenn unbekannt. [seeks]: springt an eine beliebige Stelle. */
data class FireMedia(val app: String, val state: Int, val position: Double, val duration: Double, val seeks: Boolean) {
    val paused get() = state == 2
    val active get() = state in 2..11 && state != 7

    companion object {
        /** Antwort des Helfers, „:“ und dann je Player „App,Zustand,Stelle,Länge,Fähigkeiten;“. Null, wenn er nichts sagen kann. */
        fun read(answer: String?): List<FireMedia>? = answer?.takeIf { it.startsWith(":") }?.drop(1)?.split(';')?.mapNotNull { one ->
            val p = one.split(','); if (p.size != 5) return@mapNotNull null
            val n = p.drop(1).map { it.toLongOrNull() ?: return@mapNotNull null }
            FireMedia(p[0], n[0].toInt(), n[1].coerceAtLeast(0) / 1000.0, n[2].coerceAtLeast(0) / 1000.0, n[3] and 256L != 0L && n[2] > 0)
        }
    }
}

/** Die Dienst-App, die am Fire TV gerade vorn ist. [position] in Sekunden, [title] und [position] nur, wenn die App sie verrät. */
data class FirePlaying(val service: Service, val state: State, val title: String? = null, val position: Double? = null, val media: FireMedia? = null) {
    /** Genauere Angaben vom Player selbst, wenn es sie gibt. */
    fun with(all: List<FireMedia>?): FirePlaying {
        val found = all?.firstOrNull { m -> service.packages.any { it in m.app } } ?: return this
        return copy(media = found, position = found.position.takeIf { it > 0 && state != State.IDLE } ?: position)
    }

    /** UNKNOWN: Die App sagt nichts über die Wiedergabe. IDLE: Es läuft nichts, etwa in der Übersicht. */
    enum class State { PLAYING, PAUSED, IDLE, UNKNOWN }

    companion object {
        const val ASK = "cat /proc/uptime; dumpsys activity activities | grep -E 'ResumedActivity'; dumpsys media_session"
        private val STATE = Regex("""state=PlaybackState \{state=(?:[A-Z_]+\()?(\d+)\)?, position=(-?\d+).*?speed=([\d.]+), updated=(\d+)""")
        private val APP = Regex("""ActivityRecord\{\S+ \S+ ([A-Za-z0-9_.]+)/""")

        fun read(answer: String): FirePlaying? {
            val lines = answer.lines()
            val (service, app) = lines.filter { "ResumedActivity" in it }.mapNotNull { APP.find(it)?.groupValues?.get(1) }
                .firstNotNullOfOrNull { app -> Service.entries.firstOrNull { s -> s.packages.any { it in app } }?.let { it to app } } ?: return null
            val uptime = lines.first().substringBefore(' ').toDoubleOrNull()
            var owner = ""; var best: FirePlaying? = null
            for (line in lines.map(String::trim)) {
                if (line.startsWith("package=")) owner = line.removePrefix("package=").trim()
                if (owner != app) continue
                STATE.find(line)?.destructured?.let { (state, at, speed, updated) ->
                    val now = when (state.toInt()) { 3, 4, 5, 6, 8 -> State.PLAYING; 2 -> State.PAUSED; else -> State.IDLE }
                    val moved = if (state == "3" && uptime != null) ((uptime - updated.toLong() / 1000.0) * speed.toDouble()).coerceAtLeast(0.0) else 0.0
                    val found = FirePlaying(service, now, position = (at.toLong() / 1000.0 + moved).takeIf { at.toLong() > 0 && now != State.IDLE })
                    if (best == null || found.state < best!!.state) best = found
                }
                if (line.startsWith("metadata:") && best != null && best!!.title == null) {
                    val title = line.substringAfter("description=", "").split(", ").filter { it != "null" && it.isNotBlank() }.distinct().joinToString(", ").take(120)
                    best = best!!.copy(title = title.ifEmpty { null })
                }
            }
            return best ?: FirePlaying(service, State.UNKNOWN)
        }
    }
}
