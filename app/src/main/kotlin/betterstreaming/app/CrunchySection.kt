package betterstreaming.app

import android.graphics.Bitmap
import android.net.Uri
import android.text.format.DateUtils
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import betterstreaming.core.Anime
import betterstreaming.core.CrunchyMatch
import betterstreaming.core.Seen

@Composable
internal fun CrunchySection(ui: CrunchyUi, sync: CrunchySync, onRead: (String) -> Unit = {}, accounts: @Composable () -> Unit) {
    var login by remember { mutableStateOf(false) }
    var extra by remember { mutableStateOf(false) }
    var assigning by remember { mutableStateOf<Seen?>(null) }
    CrunchyStatus(ui, sync, { login = true }, { extra = true }, accounts, onRead) { assigning = it }
    Stay(login || extra || assigning != null)
    if (extra) CrunchyLogin(true, { extra = false; sync.takeOver(it) }) { extra = false; CrunchyPage.forgetExtra() }
    if (login) CrunchyLogin(false, { login = false; sync.connect(it) }) { login = false }
    assigning?.let { CrunchyAssign(it, sync) { assigning = null } }
}

@Composable
internal fun CrunchyStatus(ui: CrunchyUi, sync: CrunchySync, onLogin: () -> Unit, onExtra: () -> Unit = {}, accounts: @Composable () -> Unit = {}, onRead: (String) -> Unit = {}, onAssign: (Seen) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (!ui.connected) {
        FilledTonalButton(onLogin, Modifier.fillMaxWidth().height(56.dp)) { Text("Crunchyroll automatisch abgleichen") }
        accounts()
        return@Column
    }
    val read by CrunchyPage.count.collectAsStateWithLifecycle()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            when {
                ui.busy && read > 0 -> "Crunchyroll-Verlauf wird gelesen: $read Einträge"
                ui.busy -> "Crunchyroll wird abgeglichen" + ui.step?.let { (now, all) -> ": $now von $all" }.orEmpty()
                ui.last > 0 -> "Crunchyroll abgeglichen: " + DateUtils.getRelativeTimeSpanString(ui.last, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                else -> "Crunchyroll noch nicht abgeglichen"
            },
            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
        )
        TextButton(sync::start, enabled = !ui.busy) { Text("Abgleichen") }
    }
    val step = ui.step
    if (ui.busy && step != null) LinearProgressIndicator({ step.first.toFloat() / step.second }, Modifier.fillMaxWidth()) else if (ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    ui.problem?.let {
        Text(it, color = MaterialTheme.colorScheme.error)
        if (ui.signIn) TextButton(onLogin, contentPadding = PaddingValues(0.dp)) { Text("Neu bei Crunchyroll anmelden") }
    }
    if (ui.plan.isNotEmpty()) Fold("vorschau", "Das würde eingetragen (${ui.plan.size})", inner = true, start = true) {
        Column {
            Text(if (ui.extra) "Aus deinem weiteren Account. Dessen Anmeldung ist schon wieder gelöscht." else "Nur dieses eine Mal zur Kontrolle, danach läuft es von selbst.", style = MaterialTheme.typography.bodySmall)
            ui.plan.forEach { c ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(c.anime.name)
                        Text(if (!c.count) listOfNotNull(c.begun?.let { "Beginn ${german(it)}" }, c.ended?.let { "Ende ${german(it)}" }).joinToString() else if (c.anime.status.isEmpty()) "neu, Folge ${c.episode}" else "Folge ${c.anime.watched} auf ${c.episode}", style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton({ if (c.count) sync.ignore(c.seen) else sync.drop(c) }, enabled = !ui.busy) { Icon(Icons.Default.Close, "${c.anime.name} nicht abgleichen") }
                }
            }
            Button(sync::agree, Modifier.fillMaxWidth().padding(top = 8.dp).height(56.dp), enabled = !ui.busy) { Text(if (ui.extra) "Alle ${ui.plan.size} eintragen" else "Eintragen und automatisch weiterführen") }
            if (ui.extra) TextButton(sync::discard, Modifier.fillMaxWidth(), enabled = !ui.busy) { Text("Verwerfen") }
        }
    }
    val (skipped, unclear) = ui.open.partition { it.key in ui.skipped }
    if (skipped.isNotEmpty()) Fold("uebersprungen", "Übersprungen (${skipped.size})", inner = true) {
        Text("Jeder Abgleich versucht es wieder; was klappt, verschwindet hier von selbst. Selbst eingetragen? Dann auf den Haken tippen.", style = MaterialTheme.typography.bodySmall)
        skipped.forEach { s ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.label)
                    Text("Bis Folge ${s.episode}" + s.span()?.let { ", $it" }.orEmpty(), style = MaterialTheme.typography.bodySmall)
                    Text(ui.skipped.getValue(s.key), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton({ onRead("https://myanimelist.net/anime.php?cat=anime&q=" + Uri.encode(CrunchyMatch.query(s) ?: s.series)) }) { Text("Eintragen") }
                IconButton({ sync.settled(s) }, enabled = !ui.busy) { Icon(Icons.Default.Check, "${s.label} ist eingetragen") }
            }
        }
    }
    if (unclear.isNotEmpty()) Fold("offen", "Zuordnung fehlt (${unclear.size})", inner = true) {
        Column {
            unclear.forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(s.label); Text("Folge ${s.episode}", style = MaterialTheme.typography.bodySmall) }
                    TextButton({ onAssign(s) }, enabled = !ui.busy) { Text("Zuordnen") }
                    IconButton({ sync.ignore(s) }, enabled = !ui.busy) { Icon(Icons.Default.Close, "${s.label} nicht abgleichen") }
                }
            }
        }
    }
    val ruled = ui.ruled.distinctBy { it.key }
    if (ruled.isNotEmpty()) Fold("geregelt", "Ausgeblendet oder zugeordnet (${ruled.size})", inner = true) {
        ruled.forEach { s ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(s.label); Text(if (sync.ignored(s)) "ausgeblendet" else "von Hand zugeordnet", style = MaterialTheme.typography.bodySmall) }
                TextButton({ sync.restore(s) }, enabled = !ui.busy) { Text("Zurückholen") }
            }
        }
    }
    Fold("konten", "Accounts", inner = true) {
        if (ui.last > 0 && ui.plan.isEmpty()) TextButton(onExtra, enabled = !ui.busy, contentPadding = PaddingValues(0.dp)) { Text("Weiteren Account einmalig übernehmen") }
        TextButton(sync::disconnect, contentPadding = PaddingValues(0.dp)) { Text("Crunchyroll trennen") }
        accounts()
    }
}

@Composable
private fun CrunchyAssign(seen: Seen, sync: CrunchySync, onClose: () -> Unit) {
    val app = LocalContext.current.applicationContext as StreamingApp
    var entry by remember { mutableStateOf<Anime?>(null) }
    var episode by remember { mutableStateOf(seen.episode.toString()) }
    val picked = entry
    if (picked == null) {
        // Das Blatt schließt sich auch nach der Auswahl, dann geht es mit der Folge weiter.
        var chosen by remember { mutableStateOf<Anime?>(null) }
        AddAnime(app.anime, seen.label.replace(":", ""), "${seen.label} bei MyAnimeList", { chosen = it; entry = it }) { if (chosen == null) onClose() }
        return
    }
    val number = episode.toIntOrNull()?.takeIf { it >= 1 }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(picked.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Folge ${seen.episode} bei Crunchyroll ist bei MyAnimeList Folge:")
                OutlinedTextField(episode, { episode = it.filter(Char::isDigit).take(4) }, singleLine = true, isError = number == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    supportingText = { if (picked.total > 0) Text(if ((number ?: 0) > picked.total) "Hat ${picked.total} Folgen. Die App rechnet die übrigen Teile und Staffeln mit ein." else "1 bis ${picked.total}") })
            }
        },
        confirmButton = { TextButton({ sync.assign(seen, picked, number!!); onClose() }, enabled = number != null) { Text("Merken") } },
        dismissButton = { TextButton(onClose) { Text("Abbrechen") } },
    )
}

@Composable
private fun CrunchyLogin(extra: Boolean, onDone: (CrunchyHistory) -> Unit, onClose: () -> Unit) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    val context = LocalContext.current
    var address by remember { mutableStateOf(CrunchyPage.URL) }
    var history by remember { mutableStateOf<CrunchyHistory?>(null) }
    var problem by remember { mutableStateOf(if (if (extra) CrunchyPage.separate else CrunchyPage.available) null else "Bitte „Android System WebView“ im Play Store aktualisieren.") }
    val web = remember {
        if (problem != null) null else CrunchyPage.create(context, extra).apply {
            CrunchyPage.prepare(this, emptySet(), CrunchyPage.LATEST) { r -> r.onSuccess { if (it != null) { history = it; problem = null } }.onFailure { problem = it.message } }
            webViewClient = object : CrunchyClient() { override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) { address = url } }
            loadUrl(CrunchyPage.URL)
        }
    }
    DisposableEffect(Unit) { onDispose { if (!extra) CookieManager.getInstance().flush(); web?.destroy() } }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(Uri.parse(address).host.orEmpty(), Modifier.weight(1f))
                IconButton(onClose) { Icon(Icons.Default.Close, "Anmeldung abbrechen") }
            }
            problem?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error) }
            if (web != null) AndroidView({ web }, Modifier.weight(1f).fillMaxWidth().clipToBounds())
            val now = history
            if (now == null) Text(if (extra) "Mit dem anderen Account anmelden und das Profil wählen. Dein verknüpfter Account bleibt, wie er ist." else "Anmelden und dein Profil wählen.", Modifier.padding(16.dp))
            else Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
                Text("Zuletzt gesehen: ${now.latest ?: "nichts"}. Falsches Profil? Dann oben auf der Seite wechseln.")
                Button({ onDone(now) }, Modifier.fillMaxWidth().height(56.dp)) { Text(if (extra) "Dieses Profil einmalig übernehmen" else "Dieses Profil abgleichen") }
            }
        }
    }
}

/** Zeitraum zum Eintragen von Hand, soweit bekannt. */
private fun Seen.span(): String? = days.values.takeIf { it.isNotEmpty() }?.let { d -> german(d.min()) + if (d.min() == d.max()) "" else " bis ${german(d.max())}" }

private fun german(day: String) = day.split('-').reversed().joinToString(".")

/** Was man auch bei zugeklapptem Abschnitt wissen sollte. */
internal fun CrunchyUi.hint(): String? = when {
    !connected -> null
    problem != null -> problem
    plan.isNotEmpty() -> "Vorschau wartet auf dein Okay (${plan.size})"
    busy -> "Wird abgeglichen"
    open.isNotEmpty() -> "Zuordnung fehlt (${open.size})"
    else -> null
}
