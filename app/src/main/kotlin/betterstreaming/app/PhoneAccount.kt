package betterstreaming.app

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import androidx.core.content.edit
import betterstreaming.core.Account

/** Das Konto, mit dem du in der App bei YouTube angemeldet bist. Cookies bleiben im WebView, gemerkt wird nur die Nummer des Kontos. */
class PhoneAccount(private val app: Context) {
    private val prefs = app.getSharedPreferences("konto", Context.MODE_PRIVATE)
    private val agent by lazy { WebSettings.getDefaultUserAgent(app) }
    @Volatile private var identityToken = ""

    /** „account:Nummer|Kanal|Token“ aus [WATCH_PAGE]. */
    fun seen(message: String) {
        val parts = message.removePrefix("account:").split('|', limit = 3)
        if (parts.size != 3 || parts[0].any { !it.isDigit() } || parts[1].any { !it.isDigit() }) return
        identityToken = parts[2].takeIf { t -> t.length < 4096 && t.all { it in ' '..'~' } }.orEmpty()
        prefs.edit { putString("nummer", parts[0]); putString("kanal", parts[1]) }
    }

    fun current(): Account? {
        val cookies = CookieManager.getInstance().getCookie(Account.ORIGIN) ?: return null
        return Account.from(cookies, prefs.getString("nummer", "").orEmpty(), prefs.getString("kanal", "").orEmpty(), identityToken, agent)
    }
}
