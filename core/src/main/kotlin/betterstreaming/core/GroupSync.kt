package betterstreaming.core

import kotlin.math.abs

/** Gleicht mehrere Fernseher an: Wer zu weit vom ersten abweicht, springt auf dessen Stelle. */
object GroupSync {
    const val TOLERANCE = 1.5

    /** [positions]: Stand je Gerät, null = spielt gerade nicht dasselbe Video. Ergebnis: Geräte, die springen sollen. */
    fun <K> corrections(leader: K, positions: Map<K, Double?>): Map<K, Double> {
        val target = positions[leader] ?: return emptyMap()
        return positions.filter { (key, at) -> key != leader && at != null && abs(at - target) > TOLERANCE }.mapValues { target }
    }
}
