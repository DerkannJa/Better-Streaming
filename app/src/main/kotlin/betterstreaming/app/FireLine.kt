package betterstreaming.app

import android.content.Context
import android.util.Log
import betterstreaming.core.FireKeys
import betterstreaming.core.FireMedia
import dadb.AdbShellPacket
import dadb.AdbShellStream
import dadb.Dadb
import java.util.zip.CRC32
import okio.Buffer

/** Was sich am laufenden Video ohne Umweg über das Internet ändern lässt. */
sealed interface Move { data object Next : Move; data object Previous : Move; data class To(val seconds: Double) : Move }

/** Fragt den Stand am Gerät selbst; der am Handy kann alt sein. [set] wie [FireLine.setPlaying]. */
internal fun flip(set: (Boolean) -> Boolean?): Boolean? = when (set(true)) { null -> null; false -> true; true -> if (set(false) == null) null else false }

/** Offene Leitung zum Fire TV mit dem Helfer für schnelle Tasten. Ohne ihn geht es langsam über „input“. Nur von einem Thread aus benutzen. */
internal class FireLine(private val app: Context, private val adb: Dadb) : AutoCloseable {
    private var helper: AdbShellStream? = null
    private var tried = false
    private var rest = ""

    fun shell(command: String) = adb.shell(command).allOutput
    fun keys() = FireKeys(::press, ::shell)

    fun prepare() {
        if (tried) return
        tried = true
        try {
            val code = app.assets.open("tvkeys.jar").use { it.readBytes() }
            val path = "/data/local/tmp/betterstreaming-%08x.jar".format(CRC32().apply { update(code) }.value)
            if ("da" !in shell("[ -s $path ] && echo da")) {
                adb.push(Buffer().write(code), "$path.neu", "644".toInt(8), System.currentTimeMillis())
                shell("rm -f /data/local/tmp/betterstreaming-*.jar; mv $path.neu $path")
            }
            val stream = adb.openShell("CLASSPATH=$path exec app_process /system/bin betterstreaming.tv.Keys")
            helper = stream
            while (line(stream) != "bereit") Unit
        } catch (e: Exception) { drop(e) }
    }

    private fun press(code: String) = ask(code) == "1"

    /** Null, wenn der Helfer nicht läuft. */
    private fun ask(command: String): String? {
        prepare()
        val stream = helper ?: return null
        return try { stream.write("$command\n"); line(stream) } catch (e: Exception) { drop(e); null }
    }

    /** Stirbt der Helfer an einer Frage nach den Playern, startet er für die Tasten neu, und gefragt wird nicht mehr. */
    private fun question(command: String): String? {
        if (mute) return null
        prepare()
        if (helper == null) return null
        return ask(command) ?: null.also { mute = true; tried = false; rest = "" }
    }

    fun media() = FireMedia.read(question("?"))
    fun seek(app: String, seconds: Double) = question("=$app:${(seconds * 1000).toLong().coerceAtLeast(0)}") == "1"

    /** Spielt weiter oder hält an, ohne umzuschalten. [apps]: Teile der Paketnamen. True: ist schon so, false: geschickt, null: geht hier nicht. */
    fun setPlaying(apps: List<String>, play: Boolean): Boolean? {
        // Nach längerer Pause liegt der Bildschirmschoner darüber; ist der Fire TV wach, passiert dabei nichts.
        if (play) press("224")
        return when (question((if (play) ">" else "|") + apps.joinToString(","))) { "2" -> true; "1" -> false; else -> null }
    }

    /** Hält an, was läuft, und spielt weiter, was pausiert. Ergebnis: ob es danach spielen soll, null wenn dort nichts offen ist. */
    fun flip(apps: List<String>): Boolean? = flip { setPlaying(apps, it) }

    /** Sprung oder Videowechsel beim Player selbst; false, wenn er das nicht anbietet. */
    fun move(apps: List<String>, how: Move) = question(when (how) { Move.Next -> ")"; Move.Previous -> "("; is Move.To -> "~${(how.seconds * 1000).toLong().coerceAtLeast(0)}:" } + apps.joinToString(",")) == "1"

    private fun line(stream: AdbShellStream): String {
        while ('\n' !in rest) when (val p = stream.read()) {
            is AdbShellPacket.StdOut -> rest += String(p.payload)
            is AdbShellPacket.Exit -> error("Helfer beendet")
            else -> Log.i("BetterStreaming", "Helfer: " + String(p.payload).take(200))
        }
        return rest.substringBefore('\n').trim().also { rest = rest.substringAfter('\n') }
    }

    private fun drop(e: Exception) { Log.w("BetterStreaming", "Schnelle Tasten", e); runCatching { helper?.close() }; helper = null }
    private companion object { @Volatile var mute = false }
    override fun close() { runCatching { helper?.close() }; runCatching { adb.close() } }
}
