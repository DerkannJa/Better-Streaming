package betterstreaming.app

import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.WebResourceResponse
import betterstreaming.core.AdHosts
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Werbeblocker für den Web-Tab: sperrt bekannte Werbeadressen, Werbefenster und Weiterleitungen auf fremde Seiten.
 * Die Listen (HaGeZi, Pop-Up Ads und Light) lädt er selbst und hält sie täglich aktuell.
 */
class AdBlock(app: Context) {
    private val prefs = app.getSharedPreferences("werbung", Context.MODE_PRIVATE)
    private val files = LISTS.map { File(app.filesDir, "werbung-$it.txt") }
    @Volatile internal var hosts = AdHosts(LongArray(0))
    @Volatile private var busy = false
    @Volatile private var off = prefs.getStringSet("aus", emptySet()).orEmpty()

    /** Beim Öffnen des Web-Tabs. */
    fun prepare() {
        if (busy) return
        busy = true
        thread(isDaemon = true) {
            try {
                if (hosts.size == 0 && files.any(File::exists)) read()
                if (System.currentTimeMillis() - prefs.getLong("stand", 0) > 24 * 3_600_000L) {
                    LISTS.zip(files).forEach { (name, file) -> load("$SOURCE$name-onlydomains.txt", file) }
                    prefs.edit().putLong("stand", System.currentTimeMillis()).apply()
                    read()
                }
            } catch (e: Exception) { Log.i("BetterStreaming", "Werbeliste: $e") } finally { busy = false }
        }
    }

    private fun read() { hosts = AdHosts.read(files.filter(File::exists).map(File::bufferedReader)) }

    private fun load(url: String, file: File) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 10_000; readTimeout = 30_000 }
        try {
            check(connection.responseCode == 200) { "Antwort ${connection.responseCode}" }
            val fresh = File(file.path + ".neu")
            connection.inputStream.use { from -> fresh.outputStream().use(from::copyTo) }
            check(fresh.length() > 100_000 && fresh.renameTo(file)) { "unvollständig" }
        } finally { connection.disconnect() }
    }

    fun active(page: String) = AdHosts.site(Uri.parse(page).host) !in off

    /** Für Seiten, die mit Blocker nicht richtig gehen. */
    fun setActive(page: String, on: Boolean) {
        val site = AdHosts.site(Uri.parse(page).host)
        off = if (on) off - site else off + site
        prefs.edit().putStringSet("aus", off).apply()
    }

    fun isAd(url: String) = hosts.blocks(Uri.parse(url).host)

    companion object {
        private const val SOURCE = "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/"
        private val LISTS = listOf("popupads", "light")
        fun nothing() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
    }
}

/** Entscheidet, ob eine Seite auf eine andere wechseln darf. Erlaubt ist, was du sichtbar angetippt hast. */
internal class Leaving(private val isAd: (String) -> Boolean) {
    private var tapped: String? = null
    private var tappedAt = 0L
    private var openedAt = 0L

    /** Du hast [url] sichtbar angetippt. */
    fun tapped(url: String, now: Long) { tapped = url; tappedAt = now }
    /** Du hast eine Seite geöffnet, z. B. über die Adresszeile. */
    fun opened(now: Long) { openedAt = now }

    /** [byItself]: Der Wechsel kam ohne Tipp oder vom Server. Kurz nach dem Öffnen ist das normal, z. B. bei Kurzlinks. */
    fun allowed(from: String, to: String, byItself: Boolean, now: Long): Boolean {
        fun host(url: String) = Uri.parse(url).host
        if (AdHosts.site(host(from)) == AdHosts.site(host(to))) { openedAt = now; return true } // von dort leitet oft erst der Server zum Ziel weiter
        if (isAd(to)) return false
        if (from.isEmpty() || from == "about:blank" || SignInWindow.matches(to)) return true
        if (tapped == to && now - tappedAt < 3_000) { openedAt = now; return true }
        return byItself && now - openedAt < 4_000
    }
}
