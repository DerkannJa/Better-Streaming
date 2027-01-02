package betterstreaming.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import betterstreaming.core.*
import androidx.compose.ui.draw.clip
import coil3.compose.AsyncImage
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun euro(amount: Double): String = NumberFormat.getCurrencyInstance(Locale.GERMANY).format(amount)

/** Eingaben wie „4,99“ oder „5 €“. */
internal fun parseEuro(text: String): Double? = text.replace("€", "").trim().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it < 1000 }

internal fun facts(title: Title): String = listOfNotNull(
    if (title.series) "Serie" else "Film", title.year?.toString(),
    title.details.minutes?.let { if (title.series) "$it\u00a0Min. je Folge" else if (it >= 60) "${it / 60}\u00a0Std. ${it % 60}\u00a0Min." else "$it\u00a0Min." },
    title.details.age?.let { "ab\u00a0$it" },
).joinToString(", ")

/** Eckdaten, darunter in eigener Zeile der IMDb-Wert: gelb, fett und führt zur Seite des Titels. Nur diese Zeile öffnet IMDb, der Rest klappt auf. */
@Composable
internal fun Facts(title: Title, onImdb: (String) -> Unit) {
    val url = title.imdb
    val score = title.details.rating?.let { "IMDb\u00a0" + "%.1f".format(Locale.GERMANY, it) } ?: "IMDb"
    Column {
        Text(facts(title), style = MaterialTheme.typography.bodySmall)
        if (url != null) Box(Modifier.heightIn(min = 48.dp).clickable(null, null, onClickLabel = "Bei IMDb öffnen", role = Role.Button) { onImdb(url) }, contentAlignment = Alignment.CenterStart) {
            Text(score, color = Color(0xFFF5C518), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun Shelf(key: String, label: String, titles: List<Title>?, onRetry: (() -> Unit)? = null, onPick: (Title) -> Unit) {
    Fold(key, label, fixed = true, plain = true) {
        // Steht von Anfang an da, damit beim Laden nichts verrutscht.
        if (titles.isNullOrEmpty()) {
            Text(if (titles == null) "Wird geladen" else "Gerade nicht erreichbar")
            if (titles != null && onRetry != null) LinkButton("Noch einmal", onRetry)
        }
        else LazyRow(Modifier.bleed(16.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) { items(titles, { it.id }) { Poster(it, Modifier.width(104.dp), onPick) } }
    }
}

@Composable
private fun Poster(title: Title, modifier: Modifier, onPick: (Title) -> Unit) = Quick(title, modifier, { onPick(title) }) {
    Column(Modifier.fillMaxWidth()) {
        Box {
            AsyncImage(title.poster, null, Modifier.fillMaxWidth().aspectRatio(2f / 3).clip(MaterialTheme.shapes.small))
            if (isSeen(title)) SeenBadge(Modifier.align(Alignment.TopEnd).padding(4.dp))
        }
        Text(title.name, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
    }
}

/** „Was schauen wir?“: Länge und Stimmung wählen, drei Vorschläge aus den eigenen Diensten bekommen. */
/** Textknopf, dessen Schrift mit dem Text darüber abschließt. Ohne seitlichen Abstand schnitte die runde Form große Schrift an. */
@Composable
internal fun LinkButton(label: String, onClick: () -> Unit) = TextButton(onClick, Modifier.offset(x = (-12).dp), shape = MaterialTheme.shapes.small, contentPadding = PaddingValues(12.dp, 8.dp)) { Text(label) }

/** Auswahlchip, gewählt hell mit Haken, damit die gewählte Option auch auf der Karte deutlich ist. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Pick(on: Boolean, label: String, onClick: () -> Unit) = FilterChip(
    on, onClick, { Text(label) },
    leadingIcon = if (on) ({ Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }) else null,
    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.onSurface, selectedLabelColor = MaterialTheme.colorScheme.background, selectedLeadingIconColor = MaterialTheme.colorScheme.background),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Suggest(find: (Mood, Length) -> List<Title> = TitleSearch()::suggestions, onPick: (Title) -> Unit) {
    var mood by rememberSaveable { mutableStateOf(Mood.LAUGH) }
    var length by rememberSaveable { mutableStateOf(Length.ANY) }
    // Bereits gezeigte Titel kommen erst wieder, wenn alle durch sind.
    var rest by remember(mood, length) { mutableStateOf<List<Title>?>(null) }
    var three by remember(mood, length) { mutableStateOf(emptyList<Title>()) }
    var status by remember(mood, length) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val seen = seenStore()
    fun pick() {
        scope.launch {
            var pool = rest.orEmpty()
            if (pool.size < 3) {
                status = "Sucht"
                pool = try { withContext(Dispatchers.IO) { find(mood, length) }.shuffled().filter { seen?.has(it) != true } } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    status = "Gerade nicht erreichbar"
                    return@launch
                }
            }
            three = pool.take(3)
            rest = pool.drop(3)
            status = if (three.isEmpty()) "Dazu gibt es bei deinen Diensten nichts" else null
        }
    }
    Fold("vorschlag", "Was schauen wir?", fixed = true, plain = true) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Length.entries.forEach { e -> Pick(e == length, e.label) { length = e } } }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Mood.entries.forEach { m -> Pick(m == mood, m.label) { mood = m } } }
        Button(::pick, Modifier.fillMaxWidth().height(56.dp), enabled = status != "Sucht") { Text(if (three.isEmpty()) "Drei Vorschläge" else "Drei andere") }
        status?.let { Text(it); if (it == "Gerade nicht erreichbar") LinkButton("Noch einmal") { pick() } }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            three.forEach { Poster(it, Modifier.weight(1f), onPick) }
            repeat(if (three.isEmpty()) 0 else 3 - three.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TitleSheet(title: Title, remembered: Boolean, onRemember: () -> Unit, onTrailer: (Title) -> Unit, onImdb: (String) -> Unit, onOpen: (Service, String) -> Unit, lists: FilmLists? = null, onClose: () -> Unit) {
    Sheet(onClose, color = posterTone(title.poster)?.page) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            TitleRow(title, remembered, false, onRemember, onTrailer = onTrailer, onImdb = onImdb, onOpen = onOpen)
            lists?.let { ListChoice(it, title) }
            if (title.details.text.isNotEmpty()) Text(title.details.text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun PriceAlarm(start: Double?, active: Boolean, onSet: (Double?) -> Unit, onClose: () -> Unit) {
    var text by remember { mutableStateOf(start?.let { "%.2f".format(Locale.GERMANY, it) }.orEmpty()) }
    val amount = parseEuro(text)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Preisalarm") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Meldung, sobald Leihen, Kaufen oder Disc höchstens so viel kostet:")
                OutlinedTextField(text, { text = it.take(8) }, label = { Text("Wunschpreis in Euro") }, singleLine = true, isError = amount == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }
        },
        confirmButton = { TextButton({ onSet(amount) }, enabled = amount != null) { Text("Speichern") } },
        dismissButton = { if (active) TextButton({ onSet(null) }) { Text("Alarm löschen") } else TextButton(onClose) { Text("Abbrechen") } },
    )
}
