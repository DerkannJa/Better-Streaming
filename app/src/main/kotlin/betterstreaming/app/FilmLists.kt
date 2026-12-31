package betterstreaming.app

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import betterstreaming.core.*
import java.util.UUID
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/** [ids]: selbst abgehakt. [netflix]: Netflix-Nummern fertig gesehener Filme. [not]: trotz Netflix ausdrücklich nicht gesehen. */
data class SeenUi(val ids: Set<String> = emptySet(), val netflix: Set<String> = emptySet(), val not: Set<String> = emptySet()) {
    fun has(title: Title) = title.id in ids || title.id !in not && title.offers[Service.NETFLIX]?.let { NUMBER.find(it)?.groupValues?.get(1) } in netflix
    private companion object { val NUMBER = Regex("""netflix\.com/(?:[a-z-]+/)?title/(\d+)""") }
}

/** Welche Filme und Serien schon gesehen sind. */
class SeenTitles(app: Context) {
    private val prefs = app.getSharedPreferences("gesehen", Context.MODE_PRIVATE)
    private fun read(key: String) = prefs.getStringSet(key, null).orEmpty().toSet()
    private val live = MutableStateFlow(SeenUi(read("ids"), read("netflix"), read("nicht")))
    val ui: StateFlow<SeenUi> = live.asStateFlow()

    fun has(title: Title) = live.value.has(title)
    fun toggle(title: Title) = change { if (it.has(title)) it.copy(ids = it.ids - title.id, not = it.not + title.id) else it.copy(ids = it.ids + title.id, not = it.not - title.id) }

    /** Fertige Filme stehen im Verlauf kurz vor dem Ende oder wieder am Anfang. Serien zählen nicht, dort ist nur eine Folge fertig. */
    fun fromNetflix(rows: JSONArray) {
        val done = (0 until rows.length()).mapNotNull(rows::optJSONObject).filter { r ->
            val at = r.optDouble("at", 0.0); val of = r.optDouble("of", 0.0)
            r.optString("series").let { it.isEmpty() || it == "0" || it == "null" } && of > 45 * 60 && (at <= 0 || at / of >= 0.9)
        }.map { it.optString("id") }.filter { id -> id.isNotEmpty() && id.all(Char::isDigit) }
        if (!live.value.netflix.containsAll(done)) change { it.copy(netflix = it.netflix + done) }
    }

    @Synchronized
    private fun change(edit: (SeenUi) -> SeenUi) {
        live.value = edit(live.value)
        prefs.edit { live.value.let { putStringSet("ids", it.ids); putStringSet("netflix", it.netflix); putStringSet("nicht", it.not) } }
    }
}

data class FilmList(val id: String, val name: String, val titles: List<Title>, val missing: List<String> = emptyList())

/** [shown]: gerade offene Liste, auch eine noch nicht gespeicherte. [busy]: Wunsch, an dem gearbeitet wird. [locked]: Der letzte Wunsch braucht einen Schlüssel. */
data class FilmListsUi(val saved: List<FilmList> = emptyList(), val shown: FilmList? = null, val busy: String? = null, val problem: String? = null, val locked: Boolean = false, val hasKey: Boolean = false) {
    val draft get() = shown != null && saved.none { it.id == shown.id }
}

/** Filmlisten nach Wunsch. Rechnet weiter, auch wenn man die Seite verlässt. */
class FilmLists(app: Context, private val maker: ListMaker = ListMaker(), private val claude: Claude = Claude(), private val lookup: (List<String>) -> List<Title> = TitleSearch()::lookup) {
    private val prefs = app.getSharedPreferences("filmlisten", Context.MODE_PRIVATE)
    /** Eigene Datei, damit der Schlüssel nicht in der Android-Sicherung landet. */
    private val secret = app.getSharedPreferences("claude", Context.MODE_PRIVATE)
    private fun key() = secret.getString("key", null)
    private val live = MutableStateFlow(FilmListsUi(load(), hasKey = key() != null))
    val ui: StateFlow<FilmListsUi> = live.asStateFlow()

    fun make(wish: String) {
        val text = wish.trim()
        if (text.length < 3) return
        live.update { it.copy(busy = text, problem = null, locked = false) }
        thread(isDaemon = true) {
            val made = runCatching { maker.make(text, key()) }
            live.update { now ->
                if (now.busy != text) return@update now // Abgebrochen oder ein neuer Wunsch.
                made.fold({ now.copy(busy = null, shown = FilmList(UUID.randomUUID().toString(), it.name, it.titles, it.missing)) }, { e ->
                    Log.w("BetterStreaming", "Filmliste", e)
                    now.copy(busy = null, locked = e is NeedsKeyException, problem = if (e is LoungeException || e is NeedsKeyException) e.message else "Gerade nicht erreichbar, bitte noch einmal versuchen")
                })
            }
        }
    }

    fun cancel() = live.update { it.copy(busy = null) }

    fun open(list: FilmList) {
        live.update { it.copy(shown = list) }
        // Wo etwas läuft, ändert sich ständig.
        thread(isDaemon = true) {
            val fresh = runCatching { lookup(list.titles.map { it.id }) }.getOrDefault(emptyList()).associateBy { it.id }
            if (fresh.isNotEmpty()) edit(list.id) { l -> l.copy(titles = l.titles.map { fresh[it.id] ?: it }) }
        }
    }

    fun close() = live.update { it.copy(shown = null) }
    fun save() = change { ui -> ui.shown?.takeIf { ui.draft }?.let { ui.copy(saved = listOf(it) + ui.saved) } ?: ui }
    fun delete(id: String) = change { ui -> ui.copy(saved = ui.saved.filter { it.id != id }, shown = ui.shown?.takeIf { it.id != id }) }
    fun rename(id: String, name: String) { if (name.isNotBlank()) edit(id) { it.copy(name = name.trim()) } }
    fun toggle(id: String, title: Title) = edit(id) { l -> l.copy(titles = if (l.titles.any { it.id == title.id }) l.titles.filter { it.id != title.id } else l.titles + title) }

    /** Blockiert. Null, wenn der Schlüssel gilt, sonst der Grund. */
    fun useKey(key: String): String? = try {
        claude.check(key.trim())
        secret.edit { putString("key", key.trim()) }
        live.update { it.copy(hasKey = true, locked = false, problem = null) }
        null
    } catch (e: Exception) { (e as? LoungeException)?.message ?: "Claude ist gerade nicht erreichbar" }

    fun forgetKey() { secret.edit { clear() }; live.update { it.copy(hasKey = false) } }

    private fun edit(id: String, how: (FilmList) -> FilmList) = change { ui -> ui.copy(saved = ui.saved.map { if (it.id == id) how(it) else it }, shown = ui.shown?.let { if (it.id == id) how(it) else it }) }

    @Synchronized
    private fun change(how: (FilmListsUi) -> FilmListsUi) {
        live.update(how)
        prefs.edit { putString("listen", JSONArray(live.value.saved.map(::write)).toString()) }
    }

    private fun write(l: FilmList) = JSONObject().put("id", l.id).put("name", l.name).put("missing", JSONArray(l.missing)).put("titles", JSONArray(l.titles.map { t ->
        JSONObject().put("id", t.id).put("name", t.name).put("year", t.year ?: 0).put("series", t.series).put("poster", t.poster.orEmpty()).put("offers", JSONObject(t.offers.mapKeys { it.key.name }))
            .put("rating", t.details.rating ?: 0.0).put("minutes", t.details.minutes ?: 0).put("imdb", t.details.imdb.orEmpty())
    }))

    private fun load(): List<FilmList> = runCatching {
        fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
        JSONArray(prefs.getString("listen", "[]")).objects().map { l ->
            val missing = l.getJSONArray("missing")
            FilmList(l.getString("id"), l.getString("name"), l.getJSONArray("titles").objects().map { o ->
                val offers = o.getJSONObject("offers")
                Title(
                    o.getString("id"), o.getString("name"), o.getInt("year").takeIf { it > 0 }, o.getBoolean("series"), o.getString("poster").ifEmpty { null },
                    Service.entries.filter { offers.has(it.name) }.associateWith { offers.getString(it.name) },
                    details = Details(o.optInt("minutes").takeIf { it > 0 }, o.optDouble("rating").takeIf { it > 0 }, imdb = o.optString("imdb").ifEmpty { null }),
                )
            }, (0 until missing.length()).map(missing::getString))
        }
    }.onFailure { Log.w("BetterStreaming", "Filmlisten", it) }.getOrDefault(emptyList())
}
