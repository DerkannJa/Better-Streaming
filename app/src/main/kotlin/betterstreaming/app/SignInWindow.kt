package betterstreaming.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Anmeldungen wie „Mit Google fortfahren“ laufen in einem eigenen Fenster, das der Seite dahinter Bescheid gibt.
 * Alles andere, was ein neues Fenster will, landet wie ein normaler Link über [onLink] in der Seite selbst.
 */
internal class SignInWindow(private val context: Context, private val onAddress: (String?) -> Unit, private val isAd: (String) -> Boolean = { false }, private val onLink: (String) -> Unit) {
    private val live = MutableStateFlow<WebView?>(null)
    val window: StateFlow<WebView?> = live.asStateFlow()

    /** Nur nach einem Tipp; Werbefenster, die von selbst aufgehen wollen, bleiben zu. */
    @SuppressLint("SetJavaScriptEnabled")
    fun open(byTap: Boolean, answer: Message): Boolean {
        val transport = answer.obj as? WebView.WebViewTransport ?: return false
        if (!byTap) return false
        close()
        var decided = false
        val web = fullPage(context)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = true
        // Erst die erste richtige Adresse zeigt, ob es eine Anmeldung ist.
        fun other(url: String): Boolean {
            if (decided || !url.startsWith("http")) return false
            decided = true
            if (matches(url) && !isAd(url)) { live.value = web; return false }
            web.post { web.destroy() }
            onLink(url)
            return true
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme !in setOf("https", "http") || request.isForMainFrame && other(request.url.toString())
            override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) { if (other(url)) view.stopLoading() else if (live.value === view) onAddress(url) }
        }
        web.webChromeClient = object : WebChromeClient() { override fun onCloseWindow(window: WebView) { if (live.value === window) close() } }
        transport.webView = web
        answer.sendToTarget()
        return true
    }

    fun close() {
        val old = live.value ?: return
        live.value = null
        onAddress(null)
        old.post { old.destroy() }
    }

    companion object {
        private val HOSTS = setOf("accounts.google.com", "appleid.apple.com", "www.facebook.com", "m.facebook.com", "discord.com")
        private val PATH = Regex("""(^|[/_.-])(oauth2?|sign-?in|log-?in|auth|authorize|sso)([/_.-]|$)""", RegexOption.IGNORE_CASE)
        fun matches(url: String) = Uri.parse(url).let { it.host in HOSTS || PATH.containsMatchIn(it.path.orEmpty()) }
    }
}
