package betterstreaming.app

import android.content.Context
import android.util.Log
import betterstreaming.core.FireKeys
import dadb.AdbShellPacket
import dadb.AdbShellStream
import dadb.Dadb
import java.util.zip.CRC32
import okio.Buffer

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

    private fun press(code: String): Boolean {
        prepare()
        val stream = helper ?: return false
        return try { stream.write("$code\n"); line(stream) == "1" } catch (e: Exception) { drop(e); false }
    }

    private fun line(stream: AdbShellStream): String {
        while ('\n' !in rest) when (val p = stream.read()) {
            is AdbShellPacket.StdOut -> rest += String(p.payload)
            is AdbShellPacket.Exit -> error("Helfer beendet")
            else -> Log.i("BetterStreaming", "Helfer: " + String(p.payload).take(200))
        }
        return rest.substringBefore('\n').trim().also { rest = rest.substringAfter('\n') }
    }

    private fun drop(e: Exception) { Log.w("BetterStreaming", "Schnelle Tasten", e); runCatching { helper?.close() }; helper = null }
    override fun close() { runCatching { helper?.close() }; runCatching { adb.close() } }
}
