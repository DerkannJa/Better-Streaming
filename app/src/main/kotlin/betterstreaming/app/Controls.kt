package betterstreaming.app

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import betterstreaming.core.FireKeys
import betterstreaming.core.FireKeys.Key

/** Zweite Reihe der Steuerung: Warteschlange, Tempo, Untertitel, Timer, Sponsorblöcke. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MoreControls(ui: RemoteUi, remote: TvRemote) {
    var queue by remember { mutableStateOf(false) }
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip({ queue = true }, { Text(if (ui.queue.isEmpty()) "Warteschlange" else "Warteschlange: ${ui.queue.size}") })
        val speed = ui.player.speed
        // Das mitlaufende Handy spielt immer in normalem Tempo.
        if (!ui.withPhone) Choice(if (speed == 1.0) "Tempo" else "Tempo ${speedText(speed)}", listOf(0.75, 1.0, 1.25, 1.5, 1.75, 2.0).map { v -> speedText(v) to { remote.setSpeed(v) } })
        Choice("Untertitel" + ui.player.subtitles?.let { " ($it)" }.orEmpty(), listOf("Aus" to { remote.setSubtitles(null) }, "Deutsch" to { remote.setSubtitles("de") }, "Englisch" to { remote.setSubtitles("en") }, "Japanisch" to { remote.setSubtitles("ja") }))
        val sleep = ui.sleep
        val label = if (sleep == null) "Einschlaftimer" else if (sleep.at == null) "Stoppt nach dem Video" else "Stoppt in ${(sleep.at - SystemClock.elapsedRealtime()) / 60_000 + 1} Min."
        Choice(label, listOf(15, 30, 45, 60, 90).map { m -> "$m Minuten" to { remote.sleepIn(m) } } + ("Nach diesem Video" to { remote.sleepAfterVideo() }) + if (sleep != null) listOf("Timer aus" to { remote.stayAwake() }) else emptyList())
        FilterChip(ui.skipSponsors, { remote.skipSponsors(!ui.skipSponsors) }, { Text("Sponsoren überspringen") })
        if (ui.fireTvs.isNotEmpty()) RemoteButton(ui, remote) { open -> AssistChip(open, { Text("Fernbedienung") }) }
    }
    if (queue) QueueSheet(ui, remote) { queue = false }
}

private fun speedText(v: Double) = if (v == 1.0) "Normal" else "$v".replace('.', ',') + "x"

@Composable
private fun Choice(label: String, options: List<Pair<String, () -> Unit>>) = Box {
    var open by remember { mutableStateOf(false) }
    AssistChip({ open = true }, { Text(label) })
    DropdownMenu(open, { open = false }) { options.forEach { (text, action) -> DropdownMenuItem({ Text(text) }, { open = false; action() }) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueueSheet(ui: RemoteUi, remote: TvRemote, onClose: () -> Unit) = ModalBottomSheet(onDismissRequest = onClose) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
        Text("Warteschlange", style = MaterialTheme.typography.titleLarge)
        Text(if (ui.queue.isEmpty()) "Nichts vorgemerkt. Läuft schon ein Video, fragt die App beim nächsten, ob es sofort oder danach kommen soll." else "Zeigt, was du über diese App vorgemerkt hast.", style = MaterialTheme.typography.bodySmall)
        ui.queue.forEachIndexed { i, video ->
            val name = ui.titles[video.id] ?: "Video ${i + 1}"
            ListItem(
                headlineContent = { Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                trailingContent = {
                    Row {
                        if (i > 0) IconButton({ remote.moveUp(video.id) }) { Icon(Icons.Default.ArrowUpward, "$name nach oben") }
                        IconButton({ remote.unqueue(video.id) }) { Icon(Icons.Default.Delete, "$name entfernen") }
                    }
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
        }
    }
}

/** [button] bekommt die Aktion, die die Fernbedienung öffnet. */
@Composable
internal fun RemoteButton(ui: RemoteUi, remote: TvRemote, button: @Composable (() -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    button { open = true }
    if (open) RemoteSheet(ui, remote) { open = false }
}

@Composable
internal fun RemoteSheet(ui: RemoteUi, remote: TvRemote, onClose: () -> Unit) {
    LaunchedEffect(Unit) { ui.fireTvs.firstOrNull()?.let(remote::fireReady) }
    val watch = (LocalContext.current.applicationContext as StreamingApp).fire
    val fire by watch.ui.collectAsStateWithLifecycle()
    FireRemote(ui.fireTvs, remote::fireKey, remote::fireHold, fire, watch::seekTo) { onClose(); remote.fireDone() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FireRemote(tvs: List<Tv>, onKey: (Tv, FireKeys.() -> Unit) -> Unit, onHold: (Tv, Key, Boolean) -> Unit = { _, _, _ -> }, fire: FireUi? = null, onSeek: (Double) -> Unit = {}, onClose: () -> Unit): Unit = ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    var chosen by remember { mutableStateOf(tvs.firstOrNull()) }
    var text by remember { mutableStateOf("") }
    val tv = chosen ?: return@ModalBottomSheet
    fun tap(key: Key) = onKey(tv) { press(key) }
    fun hold(key: Key, on: Boolean) = onHold(tv, key, on)
    Column(Modifier.verticalScroll(rememberScrollState()).fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp).imePadding(), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        if (tvs.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { tvs.forEach { FilterChip(it == tv, { chosen = it }, { Text(it.title) }) } }
        else Text(tv.title, style = MaterialTheme.typography.titleLarge)
        Keys { K(Icons.Default.PowerSettingsNew, "Ein oder aus") { onKey(tv) { power() } }; K(Icons.Default.KeyboardArrowUp, "Hoch", { hold(Key.UP, it) }) { tap(Key.UP) }; K(Icons.Default.Menu, "Menü") { tap(Key.MENU) } }
        Keys { K(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Links", { hold(Key.LEFT, it) }) { tap(Key.LEFT) }; K(null, "OK") { tap(Key.OK) }; K(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Rechts", { hold(Key.RIGHT, it) }) { tap(Key.RIGHT) } }
        Keys { K(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") { tap(Key.BACK) }; K(Icons.Default.KeyboardArrowDown, "Runter", { hold(Key.DOWN, it) }) { tap(Key.DOWN) }; K(Icons.Default.Home, "Startseite") { tap(Key.HOME) } }
        fire?.takeIf { it.tv.key == tv.key }?.let { FirePosition(it, onSeek) }
        Keys { K(Icons.Default.FastRewind, "Zurückspulen", { hold(Key.REWIND, it) }) { tap(Key.REWIND) }; K(Icons.Default.PlayArrow, "Wiedergabe oder Pause") { tap(Key.PLAY_PAUSE) }; K(Icons.Default.FastForward, "Vorspulen", { hold(Key.FORWARD, it) }) { tap(Key.FORWARD) } }
        val send = { if (text.isNotBlank()) { val now = text; onKey(tv) { type(now) }; text = "" } }
        OutlinedTextField(
            text, { text = it.take(100) }, Modifier.fillMaxWidth(), label = { Text("Text am Fernseher eingeben") }, singleLine = true,
            trailingIcon = { TextButton(send) { Text("Senden") } }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions { send() },
        )
    }
}

@Composable
private fun Keys(content: @Composable RowScope.() -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp), content = content)

@Composable
private fun K(icon: ImageVector?, label: String, onHold: ((Boolean) -> Unit)? = null, onClick: () -> Unit) {
    val held = onHold?.let { holdable(it, onClick) }
    FilledTonalButton(held?.click ?: onClick, Modifier.size(88.dp, 64.dp), contentPadding = PaddingValues(0.dp), interactionSource = held?.source) {
        if (icon == null) Text(label, style = MaterialTheme.typography.titleMedium) else Icon(icon, label, Modifier.size(32.dp))
    }
}
