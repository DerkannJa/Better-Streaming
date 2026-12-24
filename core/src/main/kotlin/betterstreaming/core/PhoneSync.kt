package betterstreaming.core

import kotlin.math.abs

/**
 * Hält das Handy auf der Stelle des Fernsehers. Nach einem Sprung lädt das Video kurz nach und hinkt hinterher;
 * den gemessenen Rückstand rechnet der nächste Sprung ein, damit es sich einpendelt.
 */
class PhoneSync {
    private var lead = 0.0
    private var correcting = false

    /** Zielstelle für einen Sprung oder null, wenn es passt. */
    fun target(tv: Double, phone: Double): Double? {
        val behind = tv - phone
        if (abs(behind) <= TOLERANCE) {
            correcting = false
            return null
        }
        if (correcting) lead = (lead + behind).coerceIn(0.0, MAX_LEAD)
        correcting = true
        return maxOf(tv + lead, 0.0)
    }

    /** Der Fernseher ist selbst gesprungen: Die Abweichung sagt dann nichts über die Ladezeit. */
    fun tvJumped() { correcting = false }

    companion object {
        const val TOLERANCE = 0.7
        const val MAX_LEAD = 4.0
    }
}
