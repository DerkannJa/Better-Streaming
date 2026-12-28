package betterstreaming.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import betterstreaming.core.Elsewhere
import betterstreaming.core.Service
import betterstreaming.core.Title
import betterstreaming.core.TitleSearch
import coil3.compose.AsyncImage
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Eine Suche über alle Anbieter, darunter die Merkliste. Eigene Dienste öffnen am gewählten Fernseher, andere auf Tipp im Browser. */
@Composable
fun TitlesPage(remote: TvRemote, watchlist: Watchlist, modifier: Modifier = Modifier, castButton: @Composable () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var titles by remember { mutableStateOf(emptyList<Title>()) }
    var status by remember { mutableStateOf<String?>(null) }
    val remembered by watchlist.items.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        // Preise und Verfügbarkeit frisch holen; ohne Netz bleibt der letzte Stand stehen.
        withContext(Dispatchers.IO) { runCatching { watchlist.check() } }
    }
    LaunchedEffect(text) {
        val query = text.trim()
        if (query.length < 2) { titles = emptyList(); status = null; return@LaunchedEffect }
        delay(400)
        status = "Suche läuft"
        try {
            titles = withContext(Dispatchers.IO) { TitleSearch().search(query) }
            status = if (titles.isEmpty()) "Nichts gefunden" else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            titles = emptyList()
            status = "Suche nicht erreichbar"
        }
    }
    LazyColumn(modifier, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) { OutlinedTextField(
                text, { text = it }, Modifier.weight(1f), singleLine = true, label = { Text("Film oder Serie") },
                leadingIcon = { Icon(Icons.Default.Search, null) }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            )
                castButton()
            }
        }
        status?.let { item { Text(it) } }
        if (text.isBlank() && remembered.isNotEmpty()) {
            item {
                Text("Für später", style = MaterialTheme.typography.titleMedium)
                Text("Du bekommst eine Meldung, sobald einer deiner Dienste den Titel hat.", style = MaterialTheme.typography.bodySmall)
            }
            items(remembered.sortedByDescending { it.title.offers.isNotEmpty() }, { "merk" + it.title.id }) { (title, arrived) ->
                TitleRow(title, true, arrived, { watchlist.toggle(title) }, remote::open)
            }
        }
        if (text.isBlank()) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("App am Fernseher öffnen", style = MaterialTheme.typography.titleMedium)
                Service.entries.forEach { s ->
                    FilledTonalButton({ remote.open(s, null) }, Modifier.fillMaxWidth().height(56.dp)) { Text(s.label) }
                }
            }
        }
        items(titles, { it.id }) { title ->
            TitleRow(title, remembered.any { it.title.id == title.id }, false, { watchlist.toggle(title) }, remote::open)
        }
        if (titles.isNotEmpty()) item { Text("Angebote und Preise von JustWatch, Angaben ohne Gewähr", style = MaterialTheme.typography.bodySmall) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TitleRow(title: Title, remembered: Boolean, arrived: Boolean, onRemember: () -> Unit, onOpen: (Service, String) -> Unit) = Row {
    var all by rememberSaveable(title.id) { mutableStateOf(false) }
    val browser = LocalUriHandler.current
    AsyncImage(title.poster, null, Modifier.size(80.dp, 120.dp))
    Spacer(Modifier.width(16.dp))
    Column(Modifier.weight(1f)) {
        Row {
            Column(Modifier.weight(1f)) {
                Text(title.name, style = MaterialTheme.typography.titleMedium)
                Text(listOfNotNull(if (title.series) "Serie" else "Film", title.year?.toString()).joinToString(", "), style = MaterialTheme.typography.bodySmall)
            }
            IconToggleButton(remembered, { onRemember() }) {
                Icon(
                    if (remembered) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                    if (remembered) "${title.name} nicht mehr merken" else "${title.name} für später merken",
                )
            }
        }
        if (arrived) Text("Neu bei deinen Diensten", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            title.offers.forEach { (service, url) -> Button({ onOpen(service, url) }) { Text(service.label) } }
        }
        if (title.offers.isNotEmpty()) return@Column
        Text("Nicht bei deinen Diensten", style = MaterialTheme.typography.bodyMedium)
        title.cheapest?.let { best ->
            Text(if (best.price == null) "Kostenlos bei ${best.provider}" else "Am günstigsten: ${best.kind.label} bei ${best.provider}, ${price(best)}", style = MaterialTheme.typography.bodyMedium)
        }
        if (title.elsewhere.isEmpty()) return@Column
        TextButton({ all = !all }, contentPadding = PaddingValues(0.dp)) { Text(if (all) "Weniger" else "Alle Anbieter") }
        if (all && title.series) Text("Kaufpreise gelten teils nur für einzelne Staffeln.", style = MaterialTheme.typography.bodySmall)
        if (all) title.elsewhere.groupBy { it.kind }.forEach { (kind, offers) ->
            Text(kind.label, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
            offers.forEach { offer ->
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { runCatching { browser.openUri(offer.url) } }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (offer.needsPrime) "${offer.provider}, nur mit Prime" else offer.provider, Modifier.weight(1f))
                    if (offer.price != null) Text(price(offer))
                }
            }
        }
    }
}

private fun price(offer: Elsewhere): String {
    val amount = NumberFormat.getCurrencyInstance(Locale.GERMANY).format(offer.price)
    return if (offer.kind == Elsewhere.Kind.SUBSCRIPTION) "ab $amount im Monat" else amount
}
