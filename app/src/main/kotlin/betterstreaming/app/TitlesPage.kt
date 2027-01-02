package betterstreaming.app

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.rotate
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalConfiguration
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
    /** Je Art: true für Serien. Fehlt, solange es noch nie geladen wurde. */
    internal var fresh by mutableStateOf(emptyMap<Boolean, List<Title>>())
    internal var popular by mutableStateOf(emptyMap<Boolean, List<Title>>())
    internal var details by mutableStateOf<Title?>(null)
}

enum class TitlesTab(val label: String) { START("Start"), MOVIES("Filme"), SERIES("Serien"), LISTS("Listen") }

/** Eine Suche über alle Anbieter, darunter vier Reiter. Eigene Dienste öffnen am gewählten Fernseher, andere auf Tipp im Browser. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun TitlesPage(remote: TvRemote, watchlist: Watchlist, modifier: Modifier = Modifier, anime: AnimeList? = null, resume: ResumeList? = null, series: CrunchySeries? = null, onTrailer: (Title) -> Unit = {}, memory: TitlesMemory = remember { TitlesMemory() }, lists: FilmLists? = null, onImdb: (String) -> Unit = {}, castButton: @Composable () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    var tab by rememberSaveable { mutableStateOf(TitlesTab.START) }
    // Jeder Reiter und die Suche behalten ihre eigene Stelle.
    val places = TitlesTab.entries.associateWith { rememberLazyListState() }
    val results = rememberLazyListState()
    fun search(now: String) { if (text.isBlank() && now.isNotBlank()) results.requestScrollToItem(0); text = now }
    BackHandler(text.isNotEmpty()) { text = ""; focus.clearFocus() }
    // Eine Meldung führt zu ihrem Abschnitt.
    LaunchedEffect(Folds.wanted) {
        val key = Folds.wanted ?: return@LaunchedEffect
        text = ""; memory.details = null; lists?.close()
        tab = when (key) { "anime" -> TitlesTab.SERIES; "merken" -> TitlesTab.LISTS; else -> tab }
        val item = if (tab == TitlesTab.SERIES) 2 else 0
        // Noch einmal, wenn der Abschnitt ganz aufgeklappt ist; vorher reicht der Platz zum Hinscrollen oft nicht.
        repeat(2) { places.getValue(tab).requestScrollToItem(item); delay(300) }
        Folds.wanted = null
    }
    val store = LocalContext.current.applicationContext as StreamingApp
    val hidden by store.services.hidden.collectAsStateWithLifecycle()
    val linked = resume?.ui?.collectAsStateWithLifecycle()?.value?.linked?.isNotEmpty() == true
    var titles by memory::titles
    var status by remember { mutableStateOf<String?>(null) }
    val remembered by watchlist.items.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        // Preise und Verfügbarkeit frisch holen; ohne Netz bleibt der letzte Stand stehen.
        withContext(Dispatchers.IO) { runCatching { watchlist.check() } }
    }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(text, retry) {
        val query = text.trim()
        if (query == memory.query && titles.isNotEmpty()) return@LaunchedEffect // Zurück von einer anderen Seite.
        if (query.length < 2) { memory.query = ""; titles = emptyList(); status = null; return@LaunchedEffect }
        delay(400)
        status = "Suche läuft"
        try {
            titles = withContext(Dispatchers.IO) { TitleSearch { hiddenServices(store) }.search(query) }
            memory.query = query
            status = if (titles.isEmpty()) "Nichts gefunden" else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            titles = emptyList()
            status = "Suche nicht erreichbar"
        }
    }
    var details by memory::details
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(tab, reload) {
        val series = when (tab) { TitlesTab.MOVIES, TitlesTab.START -> false; TitlesTab.SERIES -> true; else -> return@LaunchedEffect }
        launch { val now = withContext(Dispatchers.IO) { runCatching { TitleSearch { hiddenServices(store) }.fresh(series) } }; memory.fresh += series to now.getOrDefault(memory.fresh[series].orEmpty()) }
        launch { val now = withContext(Dispatchers.IO) { runCatching { TitleSearch { hiddenServices(store) }.popular(series) } }; memory.popular += series to now.getOrDefault(memory.popular[series].orEmpty()) }
    }
    // Der Abgleich läuft auch, wenn man den Reiter „Serien“ nie öffnet.
    if (anime != null && tab != TitlesTab.SERIES) AnimeRefresh(anime)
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
    // Die Coverfarbe gehört zu „Weiterschauen“ auf der Startseite.
    val home = tab == TitlesTab.START && text.isBlank()
    DisposableEffect(home) { onDispose { PageTone.color = null } }
    // Heruntergescrollt ist „Weiterschauen“ noch nicht wieder aufgebaut, die Farbe kommt dann von hier.
    LaunchedEffect(home, linked) { if (home && linked) PageTone.color = PageTone.last }
    val alert = anime?.alert()
    val screen = LocalConfiguration.current
    // Handy quer: Reiter neben der Suche, sonst bleibt für die Titel kaum Höhe.
    val flat = screen.screenHeightDp < 480 && screen.screenWidthDp >= 600
    // Auf kleinen Handys und bei großer Schrift passt der ganze Name nicht ins Feld.
    val narrow = screen.screenWidthDp < 360 || LocalDensity.current.fontScale > 1.3f
    val tabs = @Composable { place: Modifier ->
        val entries = @Composable {
            TitlesTab.entries.forEach { t ->
                val news = t == TitlesTab.SERIES && alert == true || t == TitlesTab.LISTS && remembered.any { it.arrived }
                Tab(t == tab, { tab = t }, text = { BadgedBox({ if (news) Badge() }) { Text(t.label, maxLines = 1, softWrap = false) } }, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // Große Schrift passt nicht in vier gleiche Teile, dann lässt sich die Reihe schieben.
        if (LocalDensity.current.fontScale > 1.3f) PrimaryScrollableTabRow(tab.ordinal, place, containerColor = Color.Transparent, edgePadding = 0.dp, tabs = entries) else PrimaryTabRow(tab.ordinal, place, containerColor = Color.Transparent, tabs = entries)
    }
    Column(modifier) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                text, ::search, Modifier.weight(1f), singleLine = true, label = { Text(if (narrow) "Suchen" else "Film oder Serie", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Default.Search, null) }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                trailingIcon = if (text.isEmpty()) null else ({ IconButton({ text = "" }) { Icon(Icons.Default.Close, "Suche leeren") } }),
            )
            if (flat && text.isBlank()) tabs(Modifier.padding(start = 8.dp).width(360.dp))
            castButton()
        }
        if (!flat && text.isBlank()) tabs(Modifier.padding(top = 8.dp))
        LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("titel"), if (text.isBlank()) places.getValue(tab) else results, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(if (text.isBlank()) 8.dp else 16.dp)) {
            // Feste Schlüssel: Nachgeladenes darüber darf keinem Abschnitt den Zustand nehmen, etwa ein offenes Anmeldefenster.
            if (text.isNotBlank()) {
                status?.let { item("status") {
                    Text(it)
                    if (it == "Nichts gefunden") Text("Probier den deutschen oder den englischen Titel.", style = MaterialTheme.typography.bodySmall)
                    if (it == "Suche nicht erreichbar") LinkButton("Noch einmal") { retry++ }
                } }
                items(titles.map { it.without(hidden) }, { "titel" + it.id }) { title ->
                    TitleRow(title, remembered.any { it.title.id == title.id }, false, { watchlist.toggle(title) }, onTrailer = onTrailer, onImdb = onImdb, folds = true) { s, u -> start(s, u) }
                }
                if (titles.isNotEmpty()) item("quelle") { Text("Angebote und Preise von JustWatch, Angaben ohne Gewähr", style = MaterialTheme.typography.bodySmall) }
            } else when (tab) {
                TitlesTab.START -> {
                    // Ohne Anmeldung kommen zuerst die Vorschläge; die Anmeldungen bleiben knapp darunter.
                    if (resume != null && linked) item("weiter") { ResumeSection(resume) { remote.open(it.service, it.url, it.page) } }
                    item("vorschlag") { Suggest(find = { m, l -> TitleSearch { hiddenServices(store) }.suggestions(m, l) }) { details = it } }
                    if (resume != null && !linked) item("anmelden") { ResumeSection(resume, compact = true) {} }
                    item("neu") { Shelf("neu", "Neu bei deinen Diensten", memory.fresh[false].mine(hidden), onRetry = { memory.fresh -= false; reload++ }) { details = it } }
                    item("apps") {
                        Fold("apps", "App am Fernseher öffnen", fixed = true, plain = true) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Service.entries.filter { it !in hidden }.forEach { s -> FilledTonalButton({ remote.open(s, null) }) { Text(s.label) } } }
                        }
                    }
                }
                TitlesTab.MOVIES, TitlesTab.SERIES -> {
                    val series = tab == TitlesTab.SERIES
                    item("neu") { Shelf("neu", "Neu bei deinen Diensten", memory.fresh[series].mine(hidden), onRetry = { memory.fresh -= series; reload++ }) { details = it } }
                    item("beliebt") { Shelf("beliebt", "Beliebt bei deinen Diensten", memory.popular[series].mine(hidden), onRetry = { memory.popular -= series; reload++ }) { details = it } }
                    if (series && anime != null) item("anime") { AnimeSection(anime, onImdb, ::search) }
                }
                TitlesTab.LISTS -> {
                    item("merken") {
                        Fold("merken", if (remembered.isEmpty()) "Für später" else "Für später (${remembered.size})", start = true) {
                            Text(if (remembered.isEmpty()) "Tippe bei einem Titel auf das Lesezeichen, dann steht er hier." else "Du bekommst eine Meldung, wenn ein Titel bei deinen Diensten auftaucht, bald endet oder neue Folgen hat.", style = MaterialTheme.typography.bodySmall)
                            remembered.sortedByDescending { it.title.offers.isNotEmpty() }.forEach { (title, arrived, limit) ->
                                key(title.id) { TitleRow(title, true, arrived, { watchlist.toggle(title) }, limit, { watchlist.alarm(title, it) }, onImdb = onImdb, folds = true) { s, u -> start(s, u) } }
                            }
                        }
                    }
                    if (lists != null) item("listen") { FilmListSection(lists) }
                }
            }
        }
    }
}

/** Ein Titel auf der Farbe seines Covers. Mit [folds] klappt ein Tipp die Einzelheiten auf und zu, sonst stehen sie immer da. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TitleRow(title: Title, remembered: Boolean, arrived: Boolean, onRemember: () -> Unit, limit: Double? = null, onAlarm: ((Double?) -> Unit)? = null, onTrailer: ((Title) -> Unit)? = null, onImdb: (String) -> Unit = {}, folds: Boolean = false, onOpen: (Service, String) -> Unit) {
    var asking by remember { mutableStateOf(false) }
    var all by rememberSaveable(title.id) { mutableStateOf(false) }
    var open by rememberSaveable(title.id) { mutableStateOf(!folds) }
    val browser = LocalUriHandler.current
    val narrow = LocalConfiguration.current.screenWidthDp < 360
    val height by animateDpAsState(if (folds && open) (if (narrow) 132.dp else 168.dp) else if (narrow) 96.dp else 120.dp, tween(FOLD), label = "Cover")
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(FOLD), label = "Pfeil")
    val tap = if (folds) Modifier.clickable(role = Role.Button, onClickLabel = if (open) "Zuklappen" else "Aufklappen") { open = !open }.semantics { stateDescription = if (open) "aufgeklappt" else "zugeklappt" } else Modifier
    // Graue Nebentexte wären auf der Coverfarbe zu schwach.
    // Die Schrift richtet sich nach dem Grund, auf dem sie steht.
    val tone = posterTone(title.poster)
    val ink = readableOn((if (folds) tone?.row else tone?.page) ?: MaterialTheme.colorScheme.surfaceContainer)
    MaterialTheme(MaterialTheme.colorScheme.copy(onSurface = ink, onSurfaceVariant = ink)) {
        // Im Titelfenster trägt schon das ganze Fenster die Coverfarbe.
        val box = if (folds) Modifier.clip(MaterialTheme.shapes.medium).toned(tone).then(tap).padding(12.dp) else Modifier
        Row(Modifier.fillMaxWidth().then(box)) {
            Quick(title, Modifier.size(height * 2 / 3, height), if (folds) ({ open = !open }) else null) { AsyncImage(title.poster, null, Modifier.fillMaxSize().clip(MaterialTheme.shapes.extraSmall)) }
            Spacer(Modifier.width(if (narrow) 12.dp else 16.dp))
            Column(Modifier.weight(1f)) {
                Row {
                    Text(title.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    if (folds) Icon(Icons.Default.ExpandMore, null, Modifier.rotate(turn))
                }
                Facts(title, onImdb)
                if (arrived) Text("Neu bei deinen Diensten", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.labelLarge)
                // Unter dem Text, damit der Titel die ganze Breite hat.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    title.offers.forEach { (service, url) -> Button({ onOpen(service, url) }) { Text(service.label) } }
                    Row(if (title.offers.isEmpty()) Modifier.offset(x = (-12).dp) else Modifier) {
                        SeenButton(title)
                        IconToggleButton(remembered, { onRemember() }) {
                            Icon(
                                if (remembered) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                if (remembered) "${title.name} nicht mehr merken" else "${title.name} für später merken",
                            )
                        }
                    }
                }
                title.leaves?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let {
                    Text("Nur noch bis ${it.format(DateTimeFormatter.ofPattern("d.M.yyyy"))}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                }
                if (title.offers.isEmpty()) {
                    Text("Nicht bei deinen Diensten", style = MaterialTheme.typography.bodyMedium)
                    title.cheapest?.let { best ->
                        Text(if (best.price == null) "Kostenlos bei ${best.provider}" else "Am günstigsten: ${best.kind.label} bei ${best.provider}, ${price(best)}", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                AnimatedVisibility(open, enter = expandVertically(tween(FOLD), Alignment.Top) + fadeIn(tween(FOLD)), exit = shrinkVertically(tween(FOLD), Alignment.Top) + fadeOut(tween(FOLD / 2))) {
                    Column(Modifier.fillMaxWidth()) {
                        if (title.details.genres.isNotEmpty()) Text(title.details.genres.take(3).joinToString(", "), style = MaterialTheme.typography.bodySmall)
                        if (title.series) EpisodeRow(title)
                        if (onTrailer != null) LinkButton("Trailer auf YouTube suchen") { onTrailer(title) }
                        if (title.offers.isNotEmpty()) return@Column
                        if (onAlarm != null && title.bestPrice != null) LinkButton(if (limit == null) "Preisalarm setzen" else "Preisalarm ab ${euro(limit)}") { asking = true }
                        if (title.elsewhere.isEmpty()) return@Column
                        LinkButton(if (all) "Weniger" else "Alle Anbieter") { all = !all }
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
            }
        }
    }
    if (asking && onAlarm != null) PriceAlarm(limit ?: title.bestPrice?.price, limit != null, { onAlarm(it); asking = false }) { asking = false }
}

private const val FOLD = 300

private fun price(offer: Elsewhere): String {
    val amount = euro(offer.price!!)
    return if (offer.kind == Elsewhere.Kind.SUBSCRIPTION) "ab $amount im Monat" else amount
}
