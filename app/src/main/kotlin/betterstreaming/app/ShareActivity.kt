package betterstreaming.app

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import betterstreaming.core.Service
import betterstreaming.core.YouTubeLink
import kotlinx.coroutines.flow.first

/** „Teilen“ aus YouTube und den anderen Diensten: schickt es an den Fernseher, ohne die App zu wechseln. Alle übrigen Links öffnen die Webseite in der App. */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val remote = (application as StreamingApp).remote
        val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val link = YouTubeLink.parse(text)
        if (link == null) {
            val shared = Service.shared(text)
            if (shared != null) return openAt(remote, shared.first, shared.second)
            val page = Regex("""https?://\S+""").find(text)?.value
            if (page == null) toast("Darin steckt kein Link")
            else startActivity(Intent(this, MainActivity::class.java).setAction(MainActivity.WEB).putExtra(Intent.EXTRA_TEXT, page))
            finish()
            return
        }
        setContent {
            StreamingTheme {
                val ui by remote.ui.collectAsStateWithLifecycle()
                var sent by remember { mutableStateOf(false) }
                var picking by remember { mutableStateOf<Boolean?>(null) }
                LaunchedEffect(Unit) { picking = !found(remote) }
                var checked by remember { mutableStateOf(false) }
                // Erst nachsehen, ob schon etwas läuft, damit Teilen kein laufendes Video ersetzt.
                LaunchedEffect(picking) { if (picking != false) return@LaunchedEffect
                    remote.resumeQuietly { runOnUiThread { checked = true } } }
                fun send(mode: PlayMode) {
                    sent = true
                    if (remote.ui.value.phone) {
                        startActivity(Intent(this@ShareActivity, MainActivity::class.java).setAction(MainActivity.PLAY).putExtra(Intent.EXTRA_TEXT, text))
                        return finish()
                    }
                    remote.play(link, mode) {
                        runOnUiThread { remote.ui.value.notice?.let { toast(it.text) }; remote.noticeShown()
                            if (remote.ui.value.withPhone) startActivity(Intent(this@ShareActivity, MainActivity::class.java))
                            finish() }
                    }
                }
                when {
                    sent -> Unit
                    picking == null -> Unit
                    picking == true -> TvPicker(ui, remote) { if (!remote.ui.value.ready) finish() else picking = false }
                    !checked -> Unit
                    ui.askFirst(link) -> PlayChoice(ui.names, ::send, ::finish)
                    else -> LaunchedEffect(Unit) { send(PlayMode.NOW) }
                }
            }
        }
    }

    /** Anderer Dienst: Gerät wählen, falls nötig, dann dort öffnen. */
    private fun openAt(remote: TvRemote, service: Service, url: String) = setContent {
        StreamingTheme {
            val ui by remote.ui.collectAsStateWithLifecycle()
            var picking by remember { mutableStateOf<Boolean?>(null) }
            LaunchedEffect(Unit) { picking = !found(remote) }
            if (picking == true) TvPicker(ui, remote) { if (!remote.ui.value.ready) finish() else picking = false }
            else if (picking == false) LaunchedEffect(Unit) {
                if (remote.ui.value.phone) { PhoneApps.open(this@ShareActivity, PhoneLink(service, url)); return@LaunchedEffect finish() }
                toast("${service.label} wird auf ${remote.ui.value.names} geöffnet")
                remote.open(service, url) { runOnUiThread { remote.ui.value.notice?.let { toast(it.text) }; remote.noticeShown() } }
                finish()
            }
        }
    }

    /** Ob ein Ziel feststeht, notfalls nach kurzer Suche nach dem Standardgerät. */
    private suspend fun found(remote: TvRemote): Boolean {
        remote.detect()
        if (remote.ui.value.detecting) toast("Suche Geräte …")
        return remote.ui.first { !it.detecting }.ready
    }

    private fun toast(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
}
