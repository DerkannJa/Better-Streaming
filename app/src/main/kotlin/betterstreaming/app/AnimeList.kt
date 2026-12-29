package betterstreaming.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import betterstreaming.core.*
import coil3.compose.AsyncImage
import java.time.LocalDate
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class AnimeUi(val connected: Boolean = false, val list: List<Anime> = emptyList(), val problem: String? = null, val byHand: Map<Int, String> = emptyMap())

/** Verbindung zu MyAnimeList. Anmeldung nur auf deren Seite; die Schlüssel liegen in der App und nicht in der Sicherung. */
class AnimeList(private val app: Context, private val make: (String) -> MyAnimeList = { MyAnimeList(it, gap = 350) }) {
    private val prefs = app.getSharedPreferences("mal", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val live = MutableStateFlow(AnimeUi(prefs.contains("access"), byHand = byHand()))
    val ui: StateFlow<AnimeUi> = live.asStateFlow()
    val client get() = prefs.getString("client", "").orEmpty()

    /** Gibt die Seite zum Anmelden zurück. */
    fun begin(client: String): String {
        val verifier = MyAnimeList.secret()
        prefs.edit().putString("client", client.trim()).putString("verifier", verifier).apply()
        return make(client.trim()).page(verifier)
    }

    fun finish(answer: String) = work("Anmeldung bei MyAnimeList fehlgeschlagen") {
        val verifier = prefs.getString("verifier", "").orEmpty()
        prefs.edit().remove("verifier").apply()
        save(make(client).login(answer, verifier) ?: throw LoungeException("abgelehnt"))
        live.update { it.copy(connected = true, list = make(client).watching(login())) }
    }

    fun refresh() { if (live.value.connected) work("MyAnimeList nicht erreichbar") { val now = make(client).watching(login()); live.update { it.copy(list = now) } } }

    fun watched(anime: Anime, episodes: Int) = work("${anime.name} nicht eingetragen") {
        val now = make(client).watched(login(), anime, episodes)
        prefs.edit().putString("hand:${now.id}", LocalDate.now().toString()).apply()
        live.update { it.copy(byHand = byHand()) }
        live.update { old -> old.copy(list = if (now.status == "completed") old.list.filter { it.id != now.id } else listOf(now) + old.list.filter { it.id != now.id }) }
    }

    /** Tag des letzten Eintrags von Hand in dieser App. */
    private fun byHand() = prefs.all.filterKeys { it.startsWith("hand:") }.entries.associate { it.key.removePrefix("hand:").toInt() to it.value as String }

    /** Für den Abgleich: blockiert und wirft bei Fehlern. */
    internal fun <T> use(block: MyAnimeList.(MalLogin) -> T): T = make(client).block(login())

    fun search(text: String): List<Anime> = make(client).search(login(), text)

    fun disconnect() { prefs.edit().remove("access").remove("refresh").remove("until").apply(); live.value = AnimeUi() }

    @Synchronized
    private fun login(): MalLogin {
        val now = MalLogin(prefs.getString("access", "").orEmpty(), prefs.getString("refresh", "").orEmpty(), prefs.getLong("until", 0))
        if (now.until > System.currentTimeMillis() + 300_000) return now
        return make(client).renew(now).also(::save)
    }
    private fun save(l: MalLogin) = prefs.edit().putString("access", l.access).putString("refresh", l.refresh).putLong("until", l.until).apply()

    private fun work(problem: String, block: () -> Unit) {
        scope.launch {
            try { live.update { it.copy(problem = null) }; block() } catch (e: Exception) {
                Log.w("BetterStreaming", problem, e)
                if (e is LoungeException && e.httpStatus == 401) disconnect()
                live.update { it.copy(problem = if (e is LoungeException && e.httpStatus == 401) "Bitte neu bei MyAnimeList anmelden" else "$problem (${e.message})") }
            }
        }
    }
}

/** [onFind]: sucht den Titel bei den eigenen Diensten. */
@Composable
internal fun AnimeSection(anime: AnimeList, onFind: (String) -> Unit) {
    val ui by anime.ui.collectAsStateWithLifecycle()
    var setup by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var login by remember { mutableStateOf<String?>(null) }
    val crunchy = (LocalContext.current.applicationContext as StreamingApp).crunchy
    val sync by crunchy.ui.collectAsStateWithLifecycle()
    LaunchedEffect(ui.connected) { anime.refresh() }
    // Außerhalb des Abschnitts, damit der Abgleich auch zugeklappt läuft.
    LaunchedEffect(ui.connected, sync.connected) { if (ui.connected) crunchy.refresh() }
    Fold("anime", "MyAnimeList", ui.problem ?: if (ui.connected) sync.hint() else null) {
        ui.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (!ui.connected) FilledTonalButton({ setup = true }, Modifier.fillMaxWidth().height(56.dp)) { Text("Mit MyAnimeList verbinden") }
        else {
            val (through, rest) = ui.list.partition { it.upToDate() }
            val (paused, now) = rest.partition { a -> a.paused(listOfNotNull(CrunchyMatch.last(a, sync.played), ui.byHand[a.id]).maxOrNull()) }
            Fold("schaue", "Schaue ich gerade (${now.size})", inner = true) {
                if (now.isEmpty()) Text("Gerade schaust du laut MyAnimeList nichts.")
                now.forEach { a -> AnimeRow(a, { onFind(a.name) }) { anime.watched(a, a.watched + 1) } }
                TextButton({ adding = true }, contentPadding = PaddingValues(0.dp)) { Text("Hinzufügen") }
            }
            // Kommt eine neue Folge oder Staffel dazu, wandert der Anime von selbst zurück nach oben.
            if (through.isNotEmpty()) Fold("aktuell", "Auf dem neuesten Stand (${through.size})", inner = true) {
                through.forEach { a -> AnimeRow(a, { onFind(a.name) }) { anime.watched(a, a.watched + 1) } }
            }
            if (paused.isNotEmpty()) Fold("pausiert", "Pausiert (${paused.size})", inner = true) {
                Text("Seit über 60 Tagen nichts gesehen. Schaust du weiter, stehen sie wieder oben.", style = MaterialTheme.typography.bodySmall)
                paused.forEach { a -> AnimeRow(a, { onFind(a.name) }) { anime.watched(a, a.watched + 1) } }
            }
            CrunchySection(sync, crunchy) { TextButton(anime::disconnect, contentPadding = PaddingValues(0.dp)) { Text("MyAnimeList trennen") } }
        }
    }
    Stay(setup || adding || login != null)
    if (setup) MalSetup(anime, { login = it }) { setup = false }
    login?.let { url -> MalLoginPage(url, { login = null; anime.finish(it) }) { login = null } }
    if (adding) AddAnime(anime) { adding = false }
}

@Composable
internal fun AnimeRow(a: Anime, onFind: () -> Unit, onNext: () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    Row(Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Bei deinen Diensten suchen") { onFind() }, verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(a.poster, null, Modifier.size(48.dp, 68.dp))
        Column(Modifier.padding(horizontal = 12.dp)) {
            Text(a.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("Folge ${a.watched}" + if (a.total > 0) " von ${a.total}" else "", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (a.total == 0 || a.watched < a.total) FilledTonalButton(onNext) { Text("Folge ${a.watched + 1} gesehen") }
}

@Composable
private fun MalSetup(anime: AnimeList, onLogin: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    var client by remember { mutableStateOf(anime.client) }
    fun open(url: String) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("MyAnimeList verbinden") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Text("Einmalig verlangt MyAnimeList eine eigene Kennung. Auf deren Seite als „App Type“ Android wählen und als „App Redirect URL“ ${MyAnimeList.REDIRECT} eintragen.")
                TextButton({ context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Adresse", MyAnimeList.REDIRECT)); open("https://myanimelist.net/apiconfig/create") }) { Text("Adresse kopieren und Seite öffnen") }
                OutlinedTextField(client, { client = it.trim().take(64) }, label = { Text("Client ID") }, singleLine = true)
            }
        },
        confirmButton = { TextButton({ onLogin(anime.begin(client)); onClose() }, enabled = client.length >= 16) { Text("Anmelden") } },
        dismissButton = { TextButton(onClose) { Text("Abbrechen") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddAnime(anime: AnimeList, start: String = "", title: String = "Anime suchen", onPick: (Anime) -> Unit = { anime.watched(it, it.watched) }, onClose: () -> Unit) = ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    var text by remember { mutableStateOf(start) }
    var found by remember { mutableStateOf(emptyList<Anime>()) }
    var status by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(text) {
        if (text.trim().length < 3) { found = emptyList(); status = null; return@LaunchedEffect }
        delay(500)
        withContext(Dispatchers.IO) { runCatching { anime.search(text.trim()) } }.onSuccess { found = it; status = if (it.isEmpty()) "Nichts gefunden" else null }.onFailure { status = "Suche nicht erreichbar" }
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp).imePadding(), Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(title) }, singleLine = true)
        status?.let { Text(it) }
        found.forEach { a ->
            Row(Modifier.fillMaxWidth().clickable { onPick(a); onClose() }.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(a.name, Modifier.weight(1f)); Icon(Icons.Default.Add, "Auswählen")
            }
        }
    }
}
