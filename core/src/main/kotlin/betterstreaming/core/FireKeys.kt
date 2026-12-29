package betterstreaming.core

import java.text.Normalizer

/** Fernbedienung für den Fire TV über die ADB-Shell. [fast] drückt eine Taste ohne Umweg; false, wenn das gerade nicht geht. */
class FireKeys(private val fast: (String) -> Boolean = { false }, private val shell: (String) -> String) {
    enum class Key(internal val code: Int) {
        UP(19), DOWN(20), LEFT(21), RIGHT(22), OK(23), BACK(4), HOME(3), MENU(82), PLAY_PAUSE(85), REWIND(89), FORWARD(90), WAKE(224), SLEEP(223)
    }

    fun press(key: Key) { if (!fast("${key.code}")) shell("input keyevent ${key.code}") }

    /** Bis [release]. [taps]: schnell hintereinander tippen statt gedrückt halten, für Apps, die nur in festen Schritten springen. */
    fun hold(key: Key, taps: Boolean = false) { if (!fast((if (taps) "*" else "+") + key.code)) shell("input keyevent ${key.code}") }
    fun release(key: Key) { fast("-${key.code}") }

    /** Ein oder aus, je nachdem, was gerade gilt. */
    fun power() = press(if ("mWakefulness=Awake" in shell("dumpsys power | grep mWakefulness=")) Key.SLEEP else Key.WAKE)

    /** Bildschirmschoner zählt als an. */
    fun asleep() = "mWakefulness=Asleep" in shell("dumpsys power | grep mWakefulness=")

    /** Landet in einer Shell: nur Buchstaben, Ziffern und harmlose Zeichen. Umlaute kann Android hier nicht, aus ä wird a. */
    fun type(text: String) {
        val plain = Normalizer.normalize(text.replace("ß", "ss"), Normalizer.Form.NFD).filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in " .,-_@:" }.trim()
        if (plain.isNotEmpty()) shell("input text '${plain.replace(" ", "%s")}'")
    }
}
