package betterstreaming.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import betterstreaming.core.Service
import betterstreaming.core.Title
import coil3.compose.AsyncImage
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun seenStore(): SeenTitles? = (LocalContext.current.applicationContext as? StreamingApp)?.seen

@Composable
internal fun isSeen(title: Title): Boolean = seenStore()?.ui?.collectAsStateWithLifecycle()?.value?.has(title) == true

@Composable
internal fun SeenBadge(modifier: Modifier = Modifier) = Surface(modifier, MaterialTheme.shapes.small, MaterialTheme.colorScheme.primary) {
    Icon(Icons.Default.Check, "Schon gesehen", Modifier.padding(4.dp).size(16.dp))
}

/** Abhaken als gesehen, ein zweiter Tipp nimmt es zurück. */
@Composable
internal fun SeenButton(title: Title) {
    val store = seenStore() ?: return
    val seen = isSeen(title)
    IconToggleButton(seen, { store.toggle(title) }) {
        Icon(if (seen) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, if (seen) "${title.name}: gesehen, zurücknehmen" else "${title.name} als gesehen abhaken")
    }
}

/** Im Fenster eines Titels: in welche gespeicherten Listen er gehört. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ListChoice(lists: FilmLists, title: Title) {
    val ui by lists.ui.collectAsStateWithLifecycle()
    if (ui.saved.isEmpty()) return
    Column {
        Text("In deinen Listen", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ui.saved.forEach { l -> FilterChip(l.titles.any { it.id == title.id }, { lists.toggle(l.id, title) }, { Text(l.name) }) }
        }
    }
}

/** Abschnitt „Meine Filmlisten“: Wunsch eintippen, gespeicherte Listen öffnen. */
@Composable
internal fun FilmListSection(lists: FilmLists) {
    val ui by lists.ui.collectAsStateWithLifecycle()
    val seen = seenStore()?.ui?.collectAsStateWithLifecycle()?.value ?: SeenUi()
    var wish by rememberSaveable { mutableStateOf("") }
    var asking by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    fun go() { focus.clearFocus(); lists.make(wish) }
    Stay(asking)
    if (asking) KeyDialog(lists) { ok -> asking = false; if (ok && ui.locked) go() }
    Fold("listen", if (ui.saved.isEmpty()) "Meine Filmlisten" else "Meine Filmlisten (${ui.saved.size})") {
        OutlinedTextField(
            wish, { wish = it.take(300) }, Modifier.fillMaxWidth().testTag("wunsch"), label = { Text("Welche Liste möchtest du?") }, placeholder = { Text(if (ui.hasKey) "Alle Marvel-Filme in Reihenfolge" else "Die besten Fantasyfilme") },
            maxLines = 3, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { go() }),
        )
        val busy = ui.busy
        if (busy == null) Button(::go, Modifier.fillMaxWidth().height(56.dp), enabled = wish.trim().length >= 3) { Text("Liste erstellen") }
        else {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("„$busy“ wird erstellt. Das kann eine Minute dauern, du kannst solange weitermachen.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(lists::cancel) { Text("Abbrechen") }
            }
        }
        ui.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (!ui.hasKey) {
            if (!ui.locked) Text("Bestenlisten gehen sofort. Mit einem Claude-Schlüssel auch jeder andere Wunsch, etwa Filmreihen.", style = MaterialTheme.typography.bodySmall)
            TextButton({ asking = true }, contentPadding = PaddingValues(0.dp)) { Text("Claude-Schlüssel eintragen") }
        }
        ui.saved.forEach { list ->
            key(list.id) {
                val done = list.titles.count(seen::has)
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { lists.open(list) }.heightIn(min = 56.dp).padding(vertical = 8.dp), Arrangement.spacedBy(4.dp)) {
                    Text(list.name, style = MaterialTheme.typography.titleSmall)
                    Text("$done von ${list.titles.size} gesehen", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator({ if (list.titles.isEmpty()) 0f else done / list.titles.size.toFloat() }, Modifier.fillMaxWidth())
                }
            }
        }
        if (ui.hasKey) TextButton(lists::forgetKey, contentPadding = PaddingValues(0.dp)) { Text("Claude-Schlüssel entfernen") }
    }
}

@Composable
private fun KeyDialog(lists: FilmLists, onClose: (Boolean) -> Unit) {
    var key by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val browser = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = { onClose(false) },
        title = { Text("Claude-Schlüssel") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Eine Liste mit 100 Filmen kostet weniger als einen Cent von deinem API-Guthaben (Claude Haiku 5.5). Der Schlüssel bleibt auf diesem Handy und geht nur an Anthropic.")
                OutlinedTextField(key, { key = it.trim() }, label = { Text("Schlüssel, beginnt mit sk-ant") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), isError = problem != null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                TextButton({ runCatching { browser.openUri("https://platform.claude.com/settings/keys") } }, contentPadding = PaddingValues(0.dp)) { Text("Schlüssel im Browser erstellen") }
            }
        },
        confirmButton = {
            TextButton({ busy = true; scope.launch { problem = withContext(Dispatchers.IO) { lists.useKey(key) }; busy = false; if (problem == null) onClose(true) } }, enabled = !busy && key.length > 20) { Text(if (busy) "Wird geprüft" else "Speichern") }
        },
        dismissButton = { TextButton({ onClose(false) }) { Text("Abbrechen") } },
    )
}

private enum class Show(val label: String) { ALL("Alle"), OPEN("Noch nicht gesehen"), MINE("Bei meinen Diensten") }

/** Eine Filmliste auf der ganzen Seite, gespeichert oder als frischer Vorschlag. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FilmListPage(lists: FilmLists, ui: FilmListsUi, modifier: Modifier, onOpen: (Pair<Service, String>) -> Unit, castButton: @Composable () -> Unit, onDetails: (Title) -> Unit) {
    val list = ui.shown ?: return
    val seen = seenStore()?.ui?.collectAsStateWithLifecycle()?.value ?: SeenUi()
    var show by rememberSaveable(list.id) { mutableStateOf(Show.ALL) }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    BackHandler { lists.close() }
    val rows = list.titles.withIndex().filter { (_, t) -> when (show) { Show.ALL -> true; Show.OPEN -> !seen.has(t); Show.MINE -> t.offers.isNotEmpty() } }
    LazyColumn(modifier.testTag("filmliste"), contentPadding = PaddingValues(vertical = 8.dp)) {
        item("kopf") {
            Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(lists::close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") }
                    Text(list.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    castButton()
                    if (!ui.draft) Box {
                        IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Mehr") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Umbenennen") }, { menu = false; renaming = true })
                            DropdownMenuItem({ Text("Liste löschen") }, { menu = false; deleting = true })
                        }
                    }
                }
                if (ui.draft) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(lists::save, Modifier.weight(1f).height(56.dp)) { Text("Speichern") }
                    OutlinedButton(lists::close, Modifier.height(56.dp)) { Text("Verwerfen") }
                }
                val done = list.titles.count(seen::has)
                Text("$done von ${list.titles.size} gesehen", style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator({ if (list.titles.isEmpty()) 0f else done / list.titles.size.toFloat() }, Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Show.entries.forEach { FilterChip(it == show, { show = it }, { Text(it.label) }) } }
                if (rows.isEmpty()) Text(if (show == Show.OPEN) "Alles gesehen" else "Nichts dabei")
            }
        }
        itemsIndexed(rows, { _, r -> r.value.id }) { _, (place, title) ->
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onDetails(title) }.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${place + 1}", Modifier.width(32.dp), style = MaterialTheme.typography.labelLarge)
                AsyncImage(title.poster, null, Modifier.size(56.dp, 84.dp))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(title.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    Text(listOfNotNull(title.year?.toString(), title.details.rating?.let { "IMDb " + "%.1f".format(Locale.GERMANY, it) }).joinToString(", "), style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { title.offers.forEach { (service, url) -> TextButton({ onOpen(service to url) }, contentPadding = PaddingValues(0.dp)) { Text(service.label) } } }
                }
                if (!ui.draft) IconButton({ lists.toggle(list.id, title) }) { Icon(Icons.Default.Close, "${title.name} aus der Liste nehmen") }
                SeenButton(title)
            }
        }
        if (list.missing.isNotEmpty()) item("fehlt") { Text("Nicht im Katalog gefunden: ${list.missing.joinToString(", ")}", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall) }
    }
    if (renaming) {
        var name by remember { mutableStateOf(list.name) }
        AlertDialog({ renaming = false }, { TextButton({ lists.rename(list.id, name); renaming = false }, enabled = name.isNotBlank()) { Text("Speichern") } }, title = { Text("Umbenennen") },
            text = { OutlinedTextField(name, { name = it.take(60) }, singleLine = true, label = { Text("Name") }) }, dismissButton = { TextButton({ renaming = false }) { Text("Abbrechen") } })
    }
    if (deleting) AlertDialog({ deleting = false }, { TextButton({ deleting = false; lists.delete(list.id) }) { Text("Löschen") } }, title = { Text("„${list.name}“ löschen?") },
        text = { Text("Was du als gesehen abgehakt hast, bleibt erhalten.") }, dismissButton = { TextButton({ deleting = false }) { Text("Abbrechen") } })
}
