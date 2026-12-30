package betterstreaming.app

import android.content.Context
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_NONE
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/** YouTube-Links aus anderen Apps landen hier. Android verlangt dafür seit Version 12 eine Freigabe von Hand. */
object YouTubeLinks {
    private val HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be")
    const val YOUTUBE = "com.google.android.youtube"

    fun ours(url: String?) = url != null && Uri.parse(url).run { scheme in setOf("https", "http") && host?.lowercase() in HOSTS }

    /** Kanäle, Playlists und Suchen auf der Seite, die die App zeigt. */
    fun mobile(url: String): String = Uri.parse(url).buildUpon().scheme("https").authority("m.youtube.com").build().toString()

    /** Ob alle Adressen freigegeben sind. Vor Android 12 fragt das System selbst beim ersten Link. */
    fun on(context: Context): Boolean = Build.VERSION.SDK_INT < 31 || runCatching {
        val state = context.getSystemService(DomainVerificationManager::class.java).getDomainVerificationUserState(context.packageName)
        state != null && state.isLinkHandlingAllowed && HOSTS.all { state.hostToStateMap[it] != DOMAIN_STATE_NONE }
    }.getOrDefault(true)

    @RequiresApi(31)
    fun settings(context: Context, app: String) {
        val uri = Uri.parse("package:$app")
        listOf(Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, uri), Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
            .any { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
    }
}

/** Steht in der Geräteauswahl, bis alles freigegeben ist. */
@Composable
internal fun YouTubeLinksRow() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(YouTubeLinks.on(context)) }
    var open by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { on = YouTubeLinks.on(context) }
    if (on || Build.VERSION.SDK_INT < 31) return
    Row(Modifier.fillMaxWidth().clickable { open = true }.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("YouTube-Links aus anderen Apps hier öffnen", Modifier.weight(1f))
        TextButton({ open = true }) { Text("Einrichten") }
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("YouTube-Links hier öffnen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Android erlaubt das nur von Hand, einmalig in zwei Schritten.")
                Text("1. Bei YouTube „Unterstützte Links öffnen“ ausschalten.")
                FilledTonalButton({ YouTubeLinks.settings(context, YouTubeLinks.YOUTUBE) }, Modifier.fillMaxWidth().height(48.dp)) { Text("YouTube-Einstellung öffnen") }
                Text("2. Bei Better Streaming „Link hinzufügen“ antippen und alle ankreuzen.")
                FilledTonalButton({ YouTubeLinks.settings(context, context.packageName) }, Modifier.fillMaxWidth().height(48.dp)) { Text("Better-Streaming-Einstellung öffnen") }
            }
        },
        confirmButton = { TextButton({ open = false }) { Text("Fertig") } },
    )
}
