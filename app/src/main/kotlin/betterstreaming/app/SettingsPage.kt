package betterstreaming.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import betterstreaming.core.Service

/** Alles, was man einmal einrichtet und danach selten braucht. */
@Composable
internal fun SettingsPage(app: StreamingApp, modifier: Modifier, onDevices: () -> Unit, onClose: () -> Unit) = Surface(modifier.pageGround(true), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
    BackHandler(onBack = onClose)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Row(Modifier.padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Einstellungen schließen") }
            Text("Einstellungen", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        }
        Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
            Group("Meine Dienste") { ServiceRows(app.services) }
            Group("Konten") { NetflixAccount(app.resume); MalAccount(app.anime); CrunchyAccount(app.anime, app.crunchy, app.resume); ClaudeAccount(app.lists) }
            Group("Fernseher") { Account("Geräte", "Standardgerät, Namen, Ausblenden, TV-Code") { TextButton(onDevices) { Text("Verwalten") } } }
            Group("App") { VersionRow(); YouTubeLinksRow(); ProfileHelperRow() }
        }
    }
}

@Composable
private fun Group(label: String, content: @Composable ColumnScope.() -> Unit) = Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, Color.Black.copy(alpha = 0.24f), LocalContentColor.current) {
    Column(Modifier.padding(16.dp), Arrangement.spacedBy(4.dp)) {
        Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable
private fun Account(name: String, state: String, bad: Boolean = false, buttons: @Composable RowScope.() -> Unit) = Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
        Text(name)
        Text(state, style = MaterialTheme.typography.bodySmall, color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
    buttons()
}

/** Trennen fragt nach: Neu verbinden heißt neu anmelden. */
@Composable
private fun Disconnect(name: String, loss: String, onYes: () -> Unit) {
    var sure by remember { mutableStateOf(false) }
    TextButton({ sure = true }) { Text(if (name == "Claude") "Entfernen" else "Trennen") }
    if (sure) AlertDialog({ sure = false }, { TextButton({ sure = false; onYes() }) { Text("Ja") } }, title = { Text(if (name == "Claude") "Claude-Schlüssel entfernen?" else "$name trennen?") }, text = { Text(loss) }, dismissButton = { TextButton({ sure = false }) { Text("Abbrechen") } })
}

@Composable
private fun ServiceRows(services: MyServices) {
    val hidden by services.hidden.collectAsStateWithLifecycle()
    Text("Abgewählte Dienste kommen bei Vorschlägen, Neu und Beliebt nicht mehr vor. Bei der Suche zeigen sie sich nur noch als anderer Anbieter.", style = MaterialTheme.typography.bodySmall)
    Service.entries.forEach { s ->
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = s !in hidden, role = Role.Switch, onValueChange = { services.toggle(s) }), verticalAlignment = Alignment.CenterVertically) {
            Text(s.label, Modifier.weight(1f))
            Switch(checked = s !in hidden, onCheckedChange = null, colors = switchColors())
        }
    }
}

@Composable
private fun NetflixAccount(list: ResumeList) {
    val ui by list.ui.collectAsStateWithLifecycle()
    var login by remember { mutableStateOf(false) }
    val linked = Service.NETFLIX in ui.linked; val expired = Service.NETFLIX in ui.signIn
    Account("Netflix", if (expired) "Anmeldung abgelaufen" else if (linked) "Verbunden" else "Für „Weiterschauen“ und gesehene Filme", expired) {
        if (!linked || expired) TextButton({ login = true }) { Text("Anmelden") }
        if (linked) Disconnect("Netflix", "„Weiterschauen“ zeigt Netflix dann nicht mehr. Abgehaktes bleibt.", list::disconnectNetflix)
    }
    if (login) NetflixLogin({ list.connect(it); login = false }) { login = false }
}

@Composable
private fun MalAccount(anime: AnimeList) {
    val ui by anime.ui.collectAsStateWithLifecycle()
    var setup by remember { mutableStateOf(false) }
    var login by remember { mutableStateOf<String?>(null) }
    Account("MyAnimeList", ui.problem ?: if (ui.connected) "Verbunden" else "Für deine Anime-Liste unter „Serien“", ui.problem != null) {
        if (ui.connected) Disconnect("MyAnimeList", "Der Abgleich mit Crunchyroll pausiert dann. Deine Liste bei MyAnimeList bleibt, wie sie ist.", anime::disconnect) else TextButton({ setup = true }) { Text("Verbinden") }
    }
    if (setup) MalSetup(anime, { login = it }) { setup = false }
    login?.let { url -> MalLoginPage(url, { login = null; anime.finish(it) }) { login = null } }
}

@Composable
private fun CrunchyAccount(anime: AnimeList, sync: CrunchySync, resume: ResumeList) {
    val mal by anime.ui.collectAsStateWithLifecycle()
    val ui by sync.ui.collectAsStateWithLifecycle()
    val list by resume.ui.collectAsStateWithLifecycle()
    var login by remember { mutableStateOf(false) }
    var extra by remember { mutableStateOf(false) }
    val expired = ui.connected && (ui.signIn || Service.CRUNCHYROLL in list.signIn)
    Account("Crunchyroll", if (expired) "Anmeldung abgelaufen" else if (ui.connected && mal.connected) "Verbunden, gleicht von selbst ab" else if (ui.connected) "Verbunden für „Weiterschauen“. Damit gesehene Folgen eingetragen werden, noch MyAnimeList verbinden." else "Für „Weiterschauen“ und den Abgleich", expired) {
        if (!ui.connected || expired) TextButton({ login = true }) { Text("Anmelden") }
        if (ui.connected) Disconnect("Crunchyroll", "Gesehene Folgen werden dann nicht mehr eingetragen.", sync::disconnect)
    }
    if (ui.connected && ui.last > 0 && ui.plan.isEmpty()) TextButton({ extra = true }, enabled = !ui.busy, contentPadding = PaddingValues(0.dp)) { Text("Weiteren Crunchyroll-Account einmalig übernehmen") }
    if (ui.plan.isNotEmpty()) Text("Die Vorschau wartet unter „Serien“ auf dein Okay.", style = MaterialTheme.typography.bodySmall)
    CrunchyRules(ui, sync)
    if (extra) CrunchyLogin(true, { extra = false; sync.takeOver(it) }) { extra = false; CrunchyPage.forgetExtra() }
    if (login) CrunchyLogin(false, { login = false; sync.connect(it) }) { login = false }
}

@Composable
private fun ClaudeAccount(lists: FilmLists) {
    val ui by lists.ui.collectAsStateWithLifecycle()
    var asking by remember { mutableStateOf(false) }
    Account("Claude", if (ui.hasKey) "Schlüssel eingetragen, Modell Haiku 5.5" else "Für Filmlisten nach jedem Wunsch") {
        if (ui.hasKey) Disconnect("Claude", "Gespeicherte Filmlisten bleiben. Bestenlisten gehen auch ohne.", lists::forgetKey) else TextButton({ asking = true }) { Text("Eintragen") }
    }
    if (asking) KeyDialog(lists) { asking = false }
}
