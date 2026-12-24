package betterstreaming.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import betterstreaming.core.PlayerState.Status
import betterstreaming.core.YouTubeLink
import kotlinx.coroutines.delay

private val colors = darkColorScheme(
    primary = Color(0xFFFFD166), onPrimary = Color(0xFF2A1F00),
    background = Color(0xFF111418), surface = Color(0xFF111418), surfaceContainer = Color(0xFF1C2127),
    surfaceContainerLow = Color(0xFF1C2127), surfaceContainerHigh = Color(0xFF262C34), secondaryContainer = Color(0xFF2B323B), onSecondaryContainer = Color(0xFFE8EAED),
)

@Composable
fun StreamingTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = colors, content = content)

/** Normal: antippen wählt genau ein Gerät. Mit Multishare: mehrere ankreuzen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TvPicker(ui: RemoteUi, remote: TvRemote, startMulti: Boolean = false, onClose: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var multi by remember { mutableStateOf(startMulti || ui.selected.size > 1 || ui.withPhone) }
    var renaming by remember { mutableStateOf<Tv?>(null) }
    // Ein Code gehört meist zum gewählten Gerät, das sich nicht von selbst koppeln ließ.
    val candidate = ui.selected.singleOrNull()?.takeIf { it.kind == Tv.Kind.DIAL }
    var forCandidate by remember(candidate?.key) { mutableStateOf(candidate != null) }
    LaunchedEffect(Unit) { remote.search() }
    renaming?.let { RenameDialog(it, { name -> remote.rename(it, name); renaming = null }) { renaming = null } }
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp).imePadding()) {
            Text("Fernseher", style = MaterialTheme.typography.titleLarge)
            Row(
                Modifier.fillMaxWidth().toggleable(multi, role = Role.Switch) { on ->
                    multi = on
                    if (!on) {
                        remote.usePhone(false)
                        if (ui.selected.size > 1) remote.select(ui.selected.take(1))
                    }
                }.padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Multishare")
                    Text("Dasselbe auf mehreren Geräten zeigen, auch am Handy", style = MaterialTheme.typography.bodySmall)
                }
                Switch(multi, onCheckedChange = null)
            }
            if (ui.searching) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
            ui.tvs.forEach { tv ->
                val on = ui.selected.any { it.key == tv.key }
                val row = if (multi) Modifier.toggleable(on, role = Role.Checkbox) {
                    remote.select(if (it) ui.selected + tv else ui.selected.filter { s -> s.key != tv.key })
                } else Modifier.selectable(on, role = Role.RadioButton) { remote.select(listOf(tv)); onClose() }
                ListItem(
                    headlineContent = { Text(tv.title) },
                    supportingContent = if (tv.type != tv.title) ({ Text(tv.type) }) else null,
                    trailingContent = { IconButton({ renaming = tv }) { Icon(Icons.Default.Edit, "${tv.title} umbenennen") } },
                    leadingContent = { if (multi) Checkbox(on, null) else RadioButton(on, null) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = row,
                )
            }
            if (multi) ListItem(
                headlineContent = { Text("Dieses Handy") },
                supportingContent = { Text(if (ui.selected.isEmpty()) "Erst einen Fernseher ankreuzen" else "Läuft mit dem Fernseher mit") },
                leadingContent = { Checkbox(ui.withPhone, null, enabled = ui.selected.isNotEmpty()) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.toggleable(ui.withPhone, enabled = ui.selected.isNotEmpty(), role = Role.Checkbox, onValueChange = remote::usePhone),
            )
            if (!ui.searching && ui.tvs.isEmpty()) Text("Nichts gefunden. Ist das Handy im selben WLAN?", Modifier.padding(vertical = 12.dp))
            if (multi) Button(onClose, Modifier.fillMaxWidth().height(56.dp), enabled = ui.selected.isNotEmpty()) {
                val count = ui.selected.size + if (ui.withPhone) 1 else 0
                Text(if (count == 1) "Fertig, 1 Gerät" else "Fertig, $count Geräte")
            }
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Text("Mit TV-Code koppeln", style = MaterialTheme.typography.titleMedium)
            Text("Nur nötig, wenn ein Gerät fehlt oder nicht startet. Den Code zeigt YouTube am Fernseher unter Einstellungen, „Mit TV-Code verknüpfen“.")
            if (candidate != null) {
                FilterChip(forCandidate, { forCandidate = true }, { Text("Für ${candidate.title}") })
                FilterChip(!forCandidate, { forCandidate = false }, { Text("Für ein anderes Gerät") })
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
                OutlinedTextField(
                    code, { code = it.filter(Char::isDigit).take(12) }, label = { Text("TV-Code") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(12.dp))
                Button(enabled = code.length == 12, onClick = { remote.pair(code, candidate.takeIf { forCandidate }, multi); if (multi) code = "" else onClose() }) { Text("Koppeln") }
            }
        }
    }
}

@Composable
private fun RenameDialog(tv: Tv, onSave: (String) -> Unit, onClose: () -> Unit) {
    var name by remember { mutableStateOf(tv.title) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Gerät umbenennen") },
        text = { OutlinedTextField(name, { name = it.take(40) }, label = { Text("Name, z. B. Wohnzimmer") }, singleLine = true) },
        confirmButton = { TextButton({ onSave(name) }) { Text("Speichern") } },
        dismissButton = { TextButton(onClose) { Text("Abbrechen") } },
    )
}

/** Fragt nur, wenn am Fernseher schon etwas läuft. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayChoice(tvName: String, onPick: (PlayMode) -> Unit, onClose: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Auf $tvName", style = MaterialTheme.typography.titleLarge)
            Button({ onPick(PlayMode.NOW) }, Modifier.fillMaxWidth().height(56.dp)) { Text("Jetzt abspielen") }
            FilledTonalButton({ onPick(PlayMode.NEXT) }, Modifier.fillMaxWidth().height(56.dp)) { Text("Als Nächstes") }
            FilledTonalButton({ onPick(PlayMode.LAST) }, Modifier.fillMaxWidth().height(56.dp)) { Text("Ans Ende der Warteschlange") }
        }
    }
}

@Composable
fun Player(ui: RemoteUi, remote: TvRemote, onPickTv: (multi: Boolean) -> Unit) {
    val p = ui.player
    var drag by remember { mutableStateOf<Float?>(null) }
    val position by produceState(ui.shown.positionNow(), p, ui.shown.positionAt) {
        while (true) { value = ui.shown.positionNow(); delay(500) }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { TextButton({ onPickTv(false) }, Modifier.weight(1f)) {
                Icon(Icons.Default.Tv, null)
                Spacer(Modifier.width(8.dp))
                Text(ui.names.ifEmpty { "Fernseher wählen" }, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (ui.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Wechseln")
            }
                IconButton({ onPickTv(true) }) {
                    Icon(Icons.Default.Devices, "Multishare: auf mehreren Geräten zeigen", tint = if (ui.selected.size > 1 || ui.withPhone) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                }
            }
            if (p.videoId == null) return@Column
            if (p.duration > 0) {
                Slider(
                    value = drag ?: position.toFloat().coerceIn(0f, p.duration.toFloat()),
                    onValueChange = { drag = it },
                    onValueChangeFinished = { drag?.let { remote.seekTo(it.toDouble()) }; drag = null },
                    valueRange = 0f..p.duration.toFloat(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(clock(drag?.toDouble() ?: position), style = MaterialTheme.typography.labelMedium)
                    Text(clock(p.duration), style = MaterialTheme.typography.labelMedium)
                }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                IconButton(remote::previous) { Icon(Icons.Default.SkipPrevious, "Vorheriges Video") }
                IconButton({ remote.jump(-10.0) }) { Icon(Icons.Default.Replay10, "10 Sekunden zurück") }
                FilledIconButton(remote::toggle, Modifier.size(56.dp)) {
                    if (p.status == Status.PAUSED) Icon(Icons.Default.PlayArrow, "Weiter") else Icon(Icons.Default.Pause, "Pause")
                }
                IconButton({ remote.jump(10.0) }) { Icon(Icons.Default.Forward10, "10 Sekunden vor") }
                IconButton(remote::next) { Icon(Icons.Default.SkipNext, "Nächstes Video") }
            }
        }
    }
}

fun clock(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Ob vor dem Abspielen nachgefragt wird. */
fun RemoteUi.askFirst(link: YouTubeLink) = link.videoId != null && selected.any { tv ->
    val p = links[tv.key]?.player
    p?.videoId != null && p.status in setOf(Status.PLAYING, Status.PAUSED, Status.BUFFERING, Status.AD)
}
