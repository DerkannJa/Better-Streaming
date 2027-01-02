package betterstreaming.app

import androidx.compose.ui.layout.layout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import betterstreaming.core.PlayerState.Status
import betterstreaming.core.YouTubeLink
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

// Kinosaal am Abend: dunkles Pflaumen-Schwarz (Saal), warmes Weiß (Leinwand), Apricot nur für Aktionen (Lampe),
// Türkis nur für „läuft bei deinen Diensten“. Gewähltes und Rahmen hellen den Grund auf, damit sie zu jeder Coverfarbe passen.
private val colors = darkColorScheme(
    primary = Color(0xFFF2B59B), onPrimary = Color(0xFF3B1A0B),
    secondary = Color(0xFFF1EADB), secondaryContainer = Color(0x29F1EADB), onSecondaryContainer = Color(0xFFF1EADB),
    tertiary = Color(0xFF5FD3B0), onTertiary = Color(0xFF00382B),
    background = Color(0xFF16131C), onBackground = Color(0xFFF1EADB),
    surface = Color(0xFF16131C), onSurface = Color(0xFFF1EADB), onSurfaceVariant = Color(0xFFBDB6AA),
    surfaceContainerLowest = Color(0xFF100E15), surfaceContainerLow = Color(0xFF211D29), surfaceContainer = Color(0xFF211D29),
    surfaceContainerHigh = Color(0xFF2B2634), surfaceContainerHighest = Color(0xFF352F40), surfaceVariant = Color(0xFF2B2634),
    outline = Color(0x80F1EADB), outlineVariant = Color(0x38F1EADB),
)

/** Eine Familie: Fließtext normal, Titel schmal und kräftig wie ein Filmplakat. */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private val body = FontFamily(
    listOf(400, 500, 600, 700).map { w -> Font(R.font.bricolage, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w), FontVariation.width(100f), FontVariation.Setting("opsz", 14f))) },
)
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private val poster = FontFamily(
    Font(R.font.bricolage, FontWeight.ExtraBold, variationSettings = FontVariation.Settings(FontVariation.weight(800), FontVariation.width(75f), FontVariation.Setting("opsz", 36f))),
)

private val type = Typography().let { base ->
    fun androidx.compose.ui.text.TextStyle.body() = copy(fontFamily = body)
    fun androidx.compose.ui.text.TextStyle.poster() = copy(fontFamily = poster, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.2).sp)
    base.copy(
        displayLarge = base.displayLarge.poster(), displayMedium = base.displayMedium.poster(), displaySmall = base.displaySmall.poster(),
        headlineLarge = base.headlineLarge.poster(), headlineMedium = base.headlineMedium.poster(), headlineSmall = base.headlineSmall.poster(),
        titleLarge = base.titleLarge.poster(), titleMedium = base.titleMedium.poster(),
        titleSmall = base.titleSmall.body(), bodyLarge = base.bodyLarge.body(), bodyMedium = base.bodyMedium.body(), bodySmall = base.bodySmall.body(),
        labelLarge = base.labelLarge.body(), labelMedium = base.labelMedium.body(), labelSmall = base.labelSmall.body(),
    )
}

private val shapes = Shapes(extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp), extraLarge = RoundedCornerShape(20.dp))

@Composable
fun StreamingTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = colors, typography = type, shapes = shapes, content = content)

/** Schriftfarbe mit dem höheren Kontrast auf [background]: hell oder dunkel, nie eine Farbe, die dort verschwindet. */
internal fun readableOn(background: Color): Color {
    val light = Color(0xFFF1EADB); val dark = Color(0xFF16131C)
    val ground = background.luminance() + 0.05f
    return if ((light.luminance() + 0.05f) / ground >= ground / (dark.luminance() + 0.05f)) light else dark
}

// Gewähltes ist hell wie die Schrift, damit Farbe den Covern und den Aktionen bleibt.
@Composable
internal fun switchColors() = MaterialTheme.colorScheme.run { SwitchDefaults.colors(checkedTrackColor = onSurface, checkedThumbColor = background, checkedBorderColor = onSurface, uncheckedTrackColor = Color.Transparent) }

@Composable
private fun checkColors() = MaterialTheme.colorScheme.run { CheckboxDefaults.colors(checkedColor = onSurface, checkmarkColor = background) }

@Composable
private fun radioColors() = RadioButtonDefaults.colors(selectedColor = MaterialTheme.colorScheme.onSurface)

/** Gleicht den Innenabstand einer Listenzeile aus, damit sie links und rechts mit dem Rest des Menüs abschließt. */
private fun Modifier.flush() = layout { item, limits ->
    val edge = 16.dp.roundToPx()
    val placed = item.measure(limits.copy(minWidth = limits.maxWidth + 2 * edge, maxWidth = limits.maxWidth + 2 * edge))
    layout(limits.maxWidth, placed.height) { placed.place(-edge, 0) }
}

/** Normal: antippen wählt genau ein Gerät. Mit Multishare: mehrere ankreuzen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TvPicker(ui: RemoteUi, remote: TvRemote, onSettings: () -> Unit = {}, onClose: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var codeOpen by remember { mutableStateOf(false) }
    var multi by remember { mutableStateOf(ui.selected.size > 1 || ui.withPhone) }
    var renaming by remember { mutableStateOf<Tv?>(null) }
    // Ein Code gehört meist zum gewählten Gerät, das sich nicht von selbst koppeln ließ.
    val candidate = ui.selected.singleOrNull()?.takeIf { it.kind == Tv.Kind.DIAL }
    var forCandidate by remember(candidate?.key) { mutableStateOf(candidate != null) }
    var others by remember { mutableStateOf(false) }
    var hidden by remember { mutableStateOf(false) }
    // Solange die Auswahl offen ist: Ein gerade eingeschalteter Fernseher taucht von selbst auf.
    LaunchedEffect(Unit) { while (true) { remote.search(); delay(12_000) } }
    renaming?.let { RenameDialog(it, { name -> remote.rename(it, name); renaming = null }, { remote.setHidden(it, true); renaming = null }) { renaming = null } }
    val row: @Composable (Tv) -> Unit = { tv ->
        val on = ui.selected.any { it.key == tv.key }
        val row = if (multi) Modifier.toggleable(on, role = Role.Checkbox) {
            remote.select(if (it) ui.selected + tv else ui.selected.filter { s -> s.key != tv.key })
        } else Modifier.selectable(on, role = Role.RadioButton) { remote.select(listOf(tv)); onClose() }
        ListItem(
            headlineContent = { Text(tv.title) },
            supportingContent = {
                val link = ui.links[tv.key]
                val account = "mit deinem YouTube-Konto".takeIf { link?.signedIn == true }
                val text = listOfNotNull(tv.type.takeIf { it != tv.title }, account, "aus".takeIf { ui.on[tv.key] == false }).joinToString(", ")
                if (text.isNotEmpty()) Text(text)
            },
            trailingContent = {
                val standard = tv.key in ui.standard
                Row {
                    IconToggleButton(standard, { remote.setStandard(tv, it) }) {
                        Icon(if (standard) Icons.Default.Star else Icons.Default.StarBorder, "${tv.title} als Standardgerät", tint = if (standard) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton({ renaming = tv }) { Icon(Icons.Default.Edit, "${tv.title} umbenennen oder ausblenden") }
                }
            },
            leadingContent = { if (multi) Checkbox(on, null, colors = checkColors()) else RadioButton(on, null, colors = radioColors()) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.flush().then(row),
        )
    }
    Sheet(onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp).imePadding()) {
            Text("Abspielen auf", style = MaterialTheme.typography.titleLarge)
            if (ui.fireTvs.isNotEmpty()) RemoteButton(ui, remote) { open -> FilledTonalButton(open, Modifier.fillMaxWidth().padding(top = 12.dp).height(48.dp)) { Text("Fernbedienung für ${ui.fireTvs.joinToString(" und ") { it.title }}") } }
            Row(
                Modifier.fillMaxWidth().toggleable(multi, role = Role.Switch) { on ->
                    multi = on
                    if (on && ui.phone) remote.select(emptyList())
                    if (!on) {
                        remote.usePhone(false)
                        if (ui.selected.size > 1) remote.select(ui.selected.take(1))
                    }
                }.padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 16.dp)) {
                    Text("Auf mehreren Geräten")
                    Text("Dasselbe zugleich zeigen, auch auf diesem Handy", style = MaterialTheme.typography.bodySmall)
                }
                Switch(multi, onCheckedChange = null, colors = switchColors())
            }
            if (ui.searching && ui.active.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
            if (!ui.searching && ui.tvs.isNotEmpty() && ui.active.isEmpty()) Text("Gerade ist kein Fernseher an.", Modifier.padding(vertical = 12.dp))
            ui.active.forEach { row(it) }
            if (!multi) ListItem(
                headlineContent = { Text("Dieses Handy") },
                supportingContent = { Text("Spielt hier ab, ohne Fernseher") },
                leadingContent = { RadioButton(ui.phone, null, colors = radioColors()) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.flush().selectable(ui.phone, role = Role.RadioButton) { remote.selectPhone(); onClose() },
            )
            if (multi) ListItem(
                headlineContent = { Text("Dieses Handy") },
                supportingContent = { Text(if (ui.selected.isEmpty()) "Erst einen Fernseher ankreuzen" else "Läuft mit dem Fernseher mit") },
                leadingContent = { Checkbox(ui.withPhone, null, enabled = ui.selected.isNotEmpty(), colors = checkColors()) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.flush().toggleable(ui.withPhone, enabled = ui.selected.isNotEmpty(), role = Role.Checkbox, onValueChange = remote::usePhone),
            )
            // Ausgeschaltetes bleibt erreichbar: Ein Chromecast kann den Fernseher selbst einschalten.
            val off = ui.inactive.filter { ui.on[it.key] == false }
            if (off.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().clickable { others = !others }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Ausgeschaltet: ${off.size}", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Icon(if (others) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (others) "Einklappen" else "Aufklappen")
                }
                if (others) off.forEach { row(it) }
            }
            val away = ui.tvs.filter { it.key in ui.hidden }
            if (away.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().clickable { hidden = !hidden }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Ausgeblendet: ${away.size}", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Icon(if (hidden) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (hidden) "Einklappen" else "Aufklappen")
                }
                if (hidden) away.forEach { tv ->
                    ListItem(headlineContent = { Text(tv.title) }, trailingContent = { TextButton({ remote.setHidden(tv, false) }) { Text("Einblenden") } }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
                }
            }
            if (!ui.searching && ui.tvs.isEmpty()) Text("Nichts gefunden. Ist das Handy im selben WLAN?", Modifier.padding(vertical = 12.dp))
            if (multi) Button(onClose, Modifier.fillMaxWidth().height(56.dp), enabled = ui.selected.isNotEmpty()) {
                val count = ui.selected.size + if (ui.withPhone) 1 else 0
                Text(if (count == 1) "Fertig, 1 Gerät" else "Fertig, $count Geräte")
            }
            if (ui.tvs.isNotEmpty()) Text("Mit Stern: wählt sich von selbst, wenn es als einziges an ist.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider(Modifier.padding(top = 16.dp))
            // Einmalig nötig, deshalb eingeklappt, solange Geräte da sind.
            val showCode = codeOpen || ui.tvs.isEmpty()
            Row(Modifier.fillMaxWidth().clickable { codeOpen = !codeOpen }.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Mit TV-Code koppeln", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (ui.tvs.isNotEmpty()) Icon(if (showCode) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (showCode) "Einklappen" else "Aufklappen")
            }
            if (showCode) {
            Text("Nur nötig, wenn ein Gerät fehlt oder nicht startet. Den Code zeigt YouTube am Fernseher unter Einstellungen, „Mit TV-Code verknüpfen“.")
            if (candidate != null) {
                Pick(forCandidate, "Für ${candidate.title}") { forCandidate = true }
                Pick(!forCandidate, "Für ein anderes Gerät") { forCandidate = false }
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
            HorizontalDivider(Modifier.padding(top = 16.dp))
            TextButton(onSettings, Modifier.fillMaxWidth().height(56.dp)) { Text("Einstellungen") }
        }
    }
}

/** Installierte Version und Suche von Hand. */
@Composable
internal fun VersionRow() {
    val context = LocalContext.current
    val update by Updates.ui.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Better Streaming ${BuildConfig.VERSION_NAME}")
            if (update.text.isNotEmpty()) Text(update.text, style = MaterialTheme.typography.bodySmall)
        }
        TextButton({ Updates.start(context, Updates.Trigger.MANUAL) }, enabled = !update.busy) { Text(if (update.step == UpdateUi.Step.READY) "Installieren" else "Nach Updates suchen") }
    }
}

/** Fragt je Version einmal. „Später“ heißt: beim Verlassen der App. */
@Composable
fun AskUpdate() {
    val context = LocalContext.current
    val update by Updates.ui.collectAsStateWithLifecycle()
    AskUpdate(update) { Updates.start(context, Updates.Trigger.MANUAL) }
}

@Composable
internal fun AskUpdate(update: UpdateUi, onInstall: () -> Unit) {
    var answered by rememberSaveable { mutableIntStateOf(0) }
    if (!update.worthAsking || update.version == answered) return
    AlertDialog(
        onDismissRequest = { answered = update.version },
        title = { Text("Update verfügbar") },
        text = { Text("Installiert ist ${BuildConfig.VERSION_NAME}, neu ist ${update.name}. Jetzt aktualisieren?") },
        confirmButton = { TextButton({ answered = update.version; onInstall() }) { Text("Aktualisieren") } },
        dismissButton = { TextButton({ answered = update.version }) { Text("Später") } },
    )
}

/** Zeigt ein Update von sich aus. Beim Verlassen der App installiert es sich selbst, der Knopf macht es sofort. */
@Composable
fun UpdateBar() {
    val context = LocalContext.current
    val update by Updates.ui.collectAsStateWithLifecycle()
    if (update.worthShowing) UpdateBar(update) { Updates.start(context, Updates.Trigger.MANUAL) }
}

@Composable
internal fun UpdateBar(update: UpdateUi, onInstall: () -> Unit) = Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
    Column {
        if (update.step == UpdateUi.Step.LOADING) LinearProgressIndicator({ update.percent / 100f }, Modifier.fillMaxWidth().height(2.dp), gapSize = 0.dp, drawStopIndicator = {})
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(update.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (!update.busy) TextButton(onInstall) { Text(if (update.step == UpdateUi.Step.FAILED) "Erneut" else "Aktualisieren") }
        }
    }
}

@Composable
private fun RenameDialog(tv: Tv, onSave: (String) -> Unit, onHide: () -> Unit, onClose: () -> Unit) {
    var name by remember { mutableStateOf(tv.title) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Gerät bearbeiten") },
        text = {
            Column {
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Name, z. B. Wohnzimmer") }, singleLine = true)
                if (tv.host.isNotEmpty()) SelectionContainer { Text("IP-Adresse: ${tv.host}", Modifier.padding(top = 12.dp)) }
                TextButton(onHide, Modifier.padding(top = 8.dp)) { Text("Gerät ausblenden") }
            }
        },
        confirmButton = { TextButton({ onSave(name) }) { Text("Speichern") } },
        dismissButton = { TextButton(onClose) { Text("Abbrechen") } },
    )
}

/** Fragt nur, wenn am Fernseher schon etwas läuft. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayChoice(tvName: String, onPick: (PlayMode) -> Unit, onClose: () -> Unit) {
    Sheet(onClose) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Auf $tvName", style = MaterialTheme.typography.titleLarge)
            Button({ onPick(PlayMode.NOW) }, Modifier.fillMaxWidth().height(56.dp)) { Text("Jetzt abspielen") }
            FilledTonalButton({ onPick(PlayMode.NEXT) }, Modifier.fillMaxWidth().height(56.dp)) { Text("Als Nächstes") }
            FilledTonalButton({ onPick(PlayMode.LAST) }, Modifier.fillMaxWidth().height(56.dp)) { Text("Ans Ende der Warteschlange") }
        }
    }
}

/** Öffnet die Geräteauswahl. Farbig, sobald ein Gerät gewählt ist. */
@Composable
fun CastButton(ui: RemoteUi, modifier: Modifier = Modifier, dark: Boolean = true, onClick: () -> Unit) {
    val chosen = ui.ready
    IconButton(onClick, modifier.size(48.dp)) {
        if (ui.busy) CircularProgressIndicator(Modifier.size(38.dp), strokeWidth = 2.dp, color = if (dark) MaterialTheme.colorScheme.primary else Color.Black)
        Icon(
            if (chosen) Icons.Default.CastConnected else Icons.Default.Cast,
            if (chosen) "Gerät wechseln, gewählt: ${ui.names}" else "Gerät wählen",
            tint = if (!dark) Color.Black else if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground,
        )
    }
}

/** Schmale Leiste, nur solange etwas läuft. Antippen klappt Spulen und Springen auf. */
@Composable
fun Player(ui: RemoteUi, remote: TvRemote) {
    val p = ui.player
    val video = p.videoId ?: return
    var open by rememberSaveable { mutableStateOf(false) }
    val position by produceState(ui.shown.positionNow(), p, ui.shown.positionAt) {
        while (true) { value = ui.shown.positionNow(); delay(500) }
    }
    BackHandler(open) { open = false }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().animateContentSize()) {
            if (!open && p.duration > 0) LinearProgressIndicator(
                progress = { (position / p.duration).toFloat().coerceIn(0f, 1f) },
                Modifier.fillMaxWidth().height(2.dp), gapSize = 0.dp, drawStopIndicator = {},
            )
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).fillMaxHeight().clickable(onClickLabel = if (open) "Steuerung einklappen" else "Steuerung aufklappen") { open = !open },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AsyncImage("https://i.ytimg.com/vi/$video/mqdefault.jpg", null, Modifier.fillMaxHeight().aspectRatio(16f / 9), contentScale = ContentScale.Crop)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(ui.title ?: ui.names, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        if (p.duration > 0) Text("${clock(position)} / ${clock(p.duration)}" + if (ui.title != null) ", ${ui.names}" else "", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(if (open) Icons.Default.ExpandMore else Icons.Default.ExpandLess, null, Modifier.padding(end = if (open) 16.dp else 0.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!open) PlayPause(p.status == Status.PAUSED, remote)
            }
            if (!open) return@Column
            if (p.duration > 0) Timeline(position, p.duration, onSeek = remote::seekTo)
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                IconButton(remote::previous) { Icon(Icons.Default.SkipPrevious, "Vorheriges Video") }
                IconButton({ remote.jump(-10.0) }) { Icon(Icons.Default.Replay10, "10 Sekunden zurück") }
                PlayPause(p.status == Status.PAUSED, remote)
                IconButton({ remote.jump(10.0) }) { Icon(Icons.Default.Forward10, "10 Sekunden vor") }
                IconButton(remote::next) { Icon(Icons.Default.SkipNext, "Nächstes Video") }
            }
            MoreControls(ui, remote)
        }
    }
}

/** Zeitstrahl zum Ziehen; beim Ziehen steht die gewählte Stelle darüber. Ohne den Punkt, den Material ans Ende setzt. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Timeline(position: Double, duration: Double, modifier: Modifier = Modifier, onSeek: (Double) -> Unit) = Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    var drag by remember { mutableStateOf<Float?>(null) }
    drag?.let { Text(clock(it.toDouble()), style = MaterialTheme.typography.titleMedium) }
    Slider(
        value = drag ?: position.toFloat().coerceIn(0f, duration.toFloat()),
        onValueChange = { drag = it },
        onValueChangeFinished = { drag?.let { onSeek(it.toDouble()) }; drag = null },
        valueRange = 0f..duration.toFloat(),
        modifier = Modifier.padding(horizontal = 16.dp).semantics { contentDescription = "Stelle im Video" },
        track = { SliderDefaults.Track(it, drawStopIndicator = null) },
    )
}

@Composable
private fun PlayPause(paused: Boolean, remote: TvRemote) = IconButton(remote::toggle, Modifier.size(56.dp)) {
    Icon(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, if (paused) "Weiter" else "Pause", Modifier.size(32.dp))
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
