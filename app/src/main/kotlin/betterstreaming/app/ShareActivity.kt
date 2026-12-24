package betterstreaming.app

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import betterstreaming.core.YouTubeLink

/** „Teilen“ aus der YouTube-App: schickt das Video an den Fernseher, ohne die App zu wechseln. */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val remote = (application as StreamingApp).remote
        val link = intent.getStringExtra(Intent.EXTRA_TEXT)?.let(YouTubeLink::parse)
        if (link == null) {
            toast("Kein YouTube-Video")
            finish()
            return
        }
        setContent {
            StreamingTheme {
                val ui by remote.ui.collectAsStateWithLifecycle()
                var sent by remember { mutableStateOf(false) }
                var picking by remember { mutableStateOf(remote.ui.value.selected.isEmpty()) }
                var checked by remember { mutableStateOf(false) }
                // Erst nachsehen, ob schon etwas läuft, damit Teilen kein laufendes Video ersetzt.
                LaunchedEffect(picking) { if (picking) return@LaunchedEffect
                    remote.resumeQuietly { runOnUiThread { checked = true } } }
                fun send(mode: PlayMode) {
                    sent = true
                    remote.play(link, mode) {
                        runOnUiThread { remote.ui.value.notice?.let { toast(it.text) }; remote.noticeShown()
                            if (remote.ui.value.withPhone) startActivity(Intent(this@ShareActivity, MainActivity::class.java))
                            finish() }
                    }
                }
                when {
                    sent -> Unit
                    picking -> TvPicker(ui, remote) { if (remote.ui.value.selected.isEmpty()) finish() else picking = false }
                    !checked -> Unit
                    ui.askFirst(link) -> PlayChoice(ui.names, ::send, ::finish)
                    else -> LaunchedEffect(Unit) { send(PlayMode.NOW) }
                }
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
}
