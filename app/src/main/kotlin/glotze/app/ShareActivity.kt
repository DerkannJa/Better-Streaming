package glotze.app

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import glotze.core.YouTubeLink

/** „Teilen“ aus der YouTube-App: schickt das Video an den Fernseher, ohne die App zu wechseln. */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val remote = (application as GlotzeApp).remote
        val link = intent.getStringExtra(Intent.EXTRA_TEXT)?.let(YouTubeLink::parse)
        if (link == null) {
            toast("Kein YouTube-Video")
            finish()
            return
        }
        setContent {
            GlotzeTheme {
                val ui by remote.ui.collectAsStateWithLifecycle()
                var sent by remember { mutableStateOf(false) }
                var checked by remember { mutableStateOf(false) }
                // Erst nachsehen, ob schon etwas läuft, damit Teilen kein laufendes Video ersetzt.
                LaunchedEffect(ui.selected?.key) { checked = false; remote.resumeQuietly { runOnUiThread { checked = true } } }
                fun send(mode: PlayMode) {
                    sent = true
                    remote.play(link, mode) {
                        runOnUiThread { remote.ui.value.message?.let(::toast); remote.messageShown(); finish() }
                    }
                }
                when {
                    sent -> Unit
                    ui.selected == null -> TvPicker(ui, remote) { if (remote.ui.value.selected == null) finish() }
                    !checked -> Unit
                    ui.askFirst(link) -> PlayChoice(ui.selected!!.name, ::send, ::finish)
                    else -> LaunchedEffect(Unit) { send(PlayMode.NOW) }
                }
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
}
