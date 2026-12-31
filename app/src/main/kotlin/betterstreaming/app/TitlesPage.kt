package betterstreaming.app

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.lazy.rememberLazyListState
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
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Überlebt den Wechsel der Seite, damit man etwa nach einem Blick zu IMDb genau dort weitermacht. */
class TitlesMemory {
    internal var query by mutableStateOf("")
    internal var titles by mutableStateOf(emptyList<Title>())
    internal var fresh by mutableStateOf<List<Title>?>(null)
    internal var popular by mutableStateOf<List<Title>?>(null)
    internal var details by mutableStateOf<Title?>(null)
}

/** Eine Suche über alle Anbieter, darunter die Merkliste. Eigene Dienste öffnen am gewählten Fernseher, andere auf Tipp im Browser. */
@Composable
fun TitlesPage(remote: TvRemote, watchlist: Watchlist, modifier: Modifier = Modifier, anime: AnimeList? = null, resume: ResumeList? = null, series: CrunchySeries? = null, onTrailer: (Title) -> Unit = {}, memory: TitlesMemory = remember { TitlesMemory() }, lists: FilmLists? = null, onImdb: (String) -> Unit = {}, castButton: @Composable () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Wo man vor der Suche stand; dorthin führt „Zurück“.
    var row by rememberSaveable { mutableIntStateOf(0) }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    fun search(now: String) {
        if (text.isBlank() && now.isNotBlank()) { row = list.firstVisibleItemIndex; offset = list.firstVisibleItemScrollOffset; if (row > 0) list.requestScrollToItem(0) }
        text = now
    }
    BackHandler(text.isNotEmpty()) { text = ""; focus.clearFocus(); scope.launch { withFrameNanos {}; list.scrollToItem(row, offset) } }
    var titles by memory::titles
    var status by remember { mutableStateOf<String?>(null) }
    val remembered by watchlist.items.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        // Preise und Verfügbarkeit frisch holen; ohne Netz bleibt der letzte Stand stehen.
        withContext(Dispatchers.IO) { runCatching { watchlist.check() } }
    }
    LaunchedEffect(text) {
        val query = text.trim()
        if (query == memory.query && titles.isNotEmpty()) return@LaunchedEffect // Zurück von einer anderen Seite.
        if (query.length < 2) { memory.query = ""; titles = emptyList(); status = null; return@LaunchedEffect }
        delay(400)
        status = "Suche läuft"
        try {
            titles = withContext(Dispatchers.IO) { TitleSearch().search(query) }
            memory.query = query
            status = if (titles.isEmpty()) "Nichts gefunden" else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            titles = emptyList()
            status = "Suche nicht erreichbar"
        }
    }
    var fresh by memory::fresh
    var popular by memory::popular
    var details by memory::details
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { TitleSearch().fresh() } }.let { fresh = it.getOrDefault(fresh.orEmpty()) } }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { TitleSearch().popular() } }.let { popular = it.getOrDefault(popular.orEmpty()) } }
    fun start(service: Service, url: String) = remote.open(service, url, find = { if (service == Service.CRUNCHYROLL && series != null) series.find(it, resume?.ui?.value?.items?.get(service).orEmpty()) else it })
    // Vorab nachschlagen, damit der Tipp danach nicht warten muss.
    LaunchedEffect(titles, details) {
        val urls = (titles + listOfNotNull(details)).mapNotNull { it.offers[Service.CRUNCHYROLL] }
        if (series != null && urls.isNotEmpty()) { delay(800); withContext(Dispatchers.IO) { series.prepare(urls) } }
    }
    details?.let { title ->
        TitleSheet(title, remembered.any { it.title.id == title.id }, { watchlist.toggle(title) }, { details = null; onTrailer(it) }, onImdb, { s, u -> start(s, u); details = null }, lists) { details = null }
    }
    val filmLists = lists?.ui?.collectAsStateWithLifecycle()?.value
    if (lists != null && filmLists?.shown != null) return FilmListPage(lists, filmLists, modifier, { start(it.first, it.second) }, castButton) { details = it }
    LazyColumn(modifier.testTag("titel"), list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(if (text.isBlank()) 8.dp else 16.dp)) {
        // Feste Schlüssel: Nachgeladenes darüber darf keinem Abschnitt den Zustand nehmen, etwa ein offenes Anmeldefenster.
        item("suche") {
            Row(verticalAlignment = Alignment.CenterVertically) { OutlinedTextField(
                text, ::search, Modifier.weight(1f), singleLine = true, label = { Text("Film oder Serie") },
                leadingIcon = { Icon(Icons.Default.Search, null) }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            )
                castButton()
            }
        }
        status?.let { item("status") { Text(it) } }
        if (text.isBlank() && resume != null) item("weiter") { ResumeSection(resume) { remote.open(it.service, it.url, it.page) } }
        if (text.isBlank()) item("vorschlag") { Suggest { details = it } }
        if (text.isBlank() && remembered.isNotEmpty()) item("merken") {
            val news = remembered.count { it.arrived }
            Fold("merken", "Für später (${remembered.size})", if (news > 0) "$news jetzt bei deinen Diensten" else null) {
                Text("Du bekommst eine Meldung, wenn ein Titel bei deinen Diensten auftaucht, bald endet oder neue Folgen hat.", style = MaterialTheme.typography.bodySmall)
                remembered.sortedByDescending { it.title.offers.isNotEmpty() }.forEach { (title, arrived, limit) ->
                    key(title.id) { TitleRow(title, true, arrived, { watchlist.toggle(title) }, limit, { watchlist.alarm(title, it) }, onImdb = onImdb) { s, u -> start(s, u) } }
                }
            }
        }
        if (text.isBlank() && lists != null) item("listen") { FilmListSection(lists) }
        if (text.isBlank()) item("neu") { Shelf("neu", "Neu bei deinen Diensten", fresh) { details = it } }
        if (text.isBlank()) item("beliebt") { Shelf("beliebt", "Beliebt bei deinen Diensten", popular) { details = it } }
        if (text.isBlank()) item("apps") {
            Fold("apps", "App am Fernseher öffnen") {
                Service.entries.forEach { s ->
                    FilledTonalButton({ remote.open(s, null) }, Modifier.fillMaxWidth().height(56.dp)) { Text(s.label) }
                }
            }
        }
        // Läuft von selbst, deshalb ganz unten.
        if (text.isBlank() && anime != null) item("anime") { AnimeSection(anime, onImdb, ::search) }
        items(titles, { "titel" + it.id }) { title ->
            TitleRow(title, remembered.any { it.title.id == title.id }, false, { watchlist.toggle(title) }, onTrailer = onTrailer, onImdb = onImdb) { s, u -> start(s, u) }
        }
        if (titles.isNotEmpty()) item("quelle") { Text("Angebote und Preise von JustWatch, Angaben ohne Gewähr", style = MaterialTheme.typography.bodySmall) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TitleRow(title: Title, remembered: Boolean, arrived: Boolean, onRemember: () -> Unit, limit: Double? = null, onAlarm: ((Double?) -> Unit)? = null, onTrailer: ((Title) -> Unit)? = null, onImdb: (String) -> Unit = {}, onOpen: (Service, String) -> Unit) = Row {
    var asking by remember { mutableStateOf(false) }
    var all by rememberSaveable(title.id) { mutableStateOf(false) }
    val browser = LocalUriHandler.current
    AsyncImage(title.poster, null, Modifier.size(80.dp, 120.dp))
    Spacer(Modifier.width(16.dp))
    Column(Modifier.weight(1f)) {
        Row {
            Column(Modifier.weight(1f)) {
                Text(title.name, style = MaterialTheme.typography.titleMedium)
                Facts(title, onImdb)
                if (title.details.genres.isNotEmpty()) Text(title.details.genres.take(3).joinToString(", "), style = MaterialTheme.typography.bodySmall)
            }
            SeenButton(title)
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
        title.leaves?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let {
            Text("Nur noch bis ${it.format(DateTimeFormatter.ofPattern("d.M.yyyy"))}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
        if (onTrailer != null) TextButton({ onTrailer(title) }, contentPadding = PaddingValues(0.dp)) { Text("Trailer auf YouTube suchen") }
        if (title.offers.isNotEmpty()) return@Column
        Text("Nicht bei deinen Diensten", style = MaterialTheme.typography.bodyMedium)
        title.cheapest?.let { best ->
            Text(if (best.price == null) "Kostenlos bei ${best.provider}" else "Am günstigsten: ${best.kind.label} bei ${best.provider}, ${price(best)}", style = MaterialTheme.typography.bodyMedium)
        }
        if (onAlarm != null && title.bestPrice != null) TextButton({ asking = true }, contentPadding = PaddingValues(0.dp)) { Text(if (limit == null) "Preisalarm setzen" else "Preisalarm ab ${euro(limit)}") }
        if (asking && onAlarm != null) PriceAlarm(limit ?: title.bestPrice?.price, limit != null, { onAlarm(it); asking = false }) { asking = false }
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
    val amount = euro(offer.price!!)
    return if (offer.kind == Elsewhere.Kind.SUBSCRIPTION) "ab $amount im Monat" else amount
}
