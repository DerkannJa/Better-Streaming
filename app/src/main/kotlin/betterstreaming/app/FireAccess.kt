package betterstreaming.app

import dadb.AdbAuthException
import dadb.AdbConnectException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException

/** Warum der Fire TV per ADB nicht mitmacht, und was dagegen hilft. */
internal object FireAccess {
    private const val SWITCH = "Einstellungen > Mein Fire TV > Entwickleroptionen > ADB-Debugging"

    /** Aufgelegt, bevor es losging: Das ist oft beim zweiten Versuch weg, und ausgeführt wurde noch nichts. */
    fun again(e: Exception) = e is AdbConnectException && !unreachable(e) && e.cause != null && e.cause !is SocketTimeoutException

    fun explain(title: String, e: Exception): String = when {
        e is IllegalStateException && e.message != null -> e.message!!
        e is AdbAuthException -> "$title hat dieses Handy abgelehnt. Bitte noch einmal versuchen und am Fernseher „Immer zulassen“ bestätigen."
        e is AdbConnectException && unreachable(e) -> when (e.cause) {
            is NoRouteToHostException, is SocketTimeoutException -> "$title antwortet nicht. Ist er an und das Handy im selben WLAN?"
            is ConnectException -> "$title ist erreichbar, aber ADB-Debugging ist aus. Dort einschalten: $SWITCH"
            else -> "$title ist nicht erreichbar (${reason(e)})"
        }
        e is AdbConnectException && e.cause is SocketTimeoutException -> "$title wartet auf deine Bestätigung. Bitte noch einmal versuchen und am Fernseher „Immer zulassen“ wählen. Kommt keine Frage: ADB-Debugging dort aus- und wieder einschalten."
        e is AdbConnectException && "parse features" in e.message.orEmpty() -> "$title hat ein zu altes Fire OS für diese Steuerung"
        else -> "$title: ADB-Verbindung abgebrochen (${reason(e)}). Hilft Wiederholen nicht: ADB-Debugging dort aus- und wieder einschalten."
    }

    private fun unreachable(e: Exception) = e.message.orEmpty().startsWith("Failed to connect")
    private fun reason(e: Exception) = (e.cause ?: e).let { it.javaClass.simpleName + it.message?.let { m -> ": ${m.take(80)}" }.orEmpty() }
}
