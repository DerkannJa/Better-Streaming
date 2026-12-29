package betterstreaming.app

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import betterstreaming.core.MyAnimeList

/**
 * Fängt die Rückkehr von MyAnimeList ab. Je nach WebView-Version meldet sich die Weiterleitung nach dem Absenden
 * als Seitenwechsel, als Seitenstart oder als Fehler „unbekannte Adresse“; [onAnswer] kommt trotzdem nur einmal.
 */
internal class MalClient(private val onAddress: (String) -> Unit = {}, private val onRefused: (Int) -> Unit = {}, private val onAnswer: (String) -> Unit) : WebViewClient() {
    private var done = false

    private fun take(url: String): Boolean {
        if (!url.startsWith(MyAnimeList.REDIRECT)) return false
        if (!done) { done = true; onAnswer(url) }
        return true
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = take(request.url.toString()) || request.url.scheme !in setOf("https", "http")
    override fun onPageStarted(view: WebView, url: String, icon: android.graphics.Bitmap?) { if (take(url)) view.stopLoading() else onAddress(url) }
    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError?) { if (request.isForMainFrame) take(request.url.toString()) }
    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
        if (request.isForMainFrame && request.url.host == "myanimelist.net" && !done) onRefused(response.statusCode)
    }
}

/** Anmeldung direkt in der App: Manche Browser geben die Rückkehr nicht an die App weiter, und MyAnimeList zeigt dann nur „400“. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun MalLoginPage(url: String, onAnswer: (String) -> Unit, onClose: () -> Unit) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    val context = LocalContext.current
    val answer by rememberUpdatedState(onAnswer)
    var address by remember { mutableStateOf(url) }
    var refused by remember { mutableStateOf<Int?>(null) }
    val web = remember {
        fullPage(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = MalClient({ address = it; refused = null }, { refused = it }) { answer(it) }
            loadUrl(url)
        }
    }
    DisposableEffect(Unit) { onDispose { web.destroy() } }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(Uri.parse(address).host.orEmpty(), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                // Google lässt seine Anmeldung in App-Fenstern nicht zu.
                TextButton({
                    val view = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    runCatching { context.startActivity(Intent(view).setPackage("com.android.chrome")) }.recoverCatching { context.startActivity(view) }
                    onClose()
                }) { Text("In Chrome öffnen") }
                IconButton(onClose) { Icon(Icons.Default.Close, "Anmeldung abbrechen") }
            }
            refused?.let { Text("MyAnimeList lehnt ab (Fehler $it).", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error) }
            AndroidView({ web }, Modifier.weight(1f).fillMaxWidth().clipToBounds())
        }
    }
}
