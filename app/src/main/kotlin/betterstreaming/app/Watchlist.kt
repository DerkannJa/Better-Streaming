package betterstreaming.app

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.edit
import androidx.work.*
import betterstreaming.core.Elsewhere
import betterstreaming.core.Episode
import betterstreaming.core.Service
import betterstreaming.core.Title
import betterstreaming.core.TitleSearch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * [title] ist der zuletzt bekannte Stand; Angebote anderer Anbieter werden nicht gespeichert, sondern frisch geholt.
 * [limit]: Wunschpreis in Euro. [told]: Hinweise, die schon gemeldet wurden und noch gelten.
 */
data class Remembered(val title: Title, val arrived: Boolean = false, val limit: Double? = null, val told: Set<String> = emptySet())

/** Billigster Einzelpreis, für den Preisalarm. Abos zählen nicht. */
val Title.bestPrice: Elsewhere? get() = elsewhere.filter { it.price != null && it.kind != Elsewhere.Kind.SUBSCRIPTION }.minByOrNull { it.price!! }

/** Was sich zwischen zwei Prüfungen Meldenswertes getan hat: Kennung, damit nichts doppelt kommt, Überschrift und Text. */
internal data class News(val key: String, val title: String, val text: String)

internal fun compare(old: Remembered, now: Title, today: LocalDate): List<News> = buildList {
    val services = now.offers.keys.joinToString(" und ") { it.label }
    if (now.offers.isNotEmpty() && old.title.offers.isEmpty()) add(News("da", "${now.name} ist jetzt verfügbar", "Bei $services, von deiner Liste „Für später“"))
    val before = old.title.episode; val episode = now.episode
    // Ohne früheren Stand ist unklar, ob die Folge neu ist.
    if (before != null && episode != null && episode > before) add(News("folge$episode", if (episode.season > before.season) "${now.name}: neue Staffel" else "${now.name}: neue Folge", "$episode bei $services"))
    val best = now.bestPrice; val limit = old.limit
    if (best != null && limit != null && best.price!! <= limit && now.offers.isEmpty()) add(News("preis", "${now.name} für ${euro(best.price!!)}", "${best.kind.label} bei ${best.provider}, dein Wunschpreis ist ${euro(limit)}"))
    val end = now.leaves?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    if (end != null && end >= today && end <= today.plusDays(14)) add(News("ende$end", "Letzte Chance: ${now.name}", "Nur noch bis ${end.format(DateTimeFormatter.ofPattern("d.M."))} bei $services"))
}

/** „Für später“: beobachtet, ob ein Titel bei einem eigenen Dienst auftaucht. Liegt nur auf diesem Handy. */
class Watchlist(private val app: Context, private val lookup: (List<String>) -> List<Title> = TitleSearch { hiddenServices(app) }::lookup) {
    private val prefs = app.getSharedPreferences("merkliste", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())
    val items: StateFlow<List<Remembered>> = state.asStateFlow()

    fun toggle(title: Title) = change { now ->
        if (now.any { it.title.id == title.id }) now.filter { it.title.id != title.id } else listOf(Remembered(title)) + now
    }

    /** Meldet, sobald der Titel irgendwo höchstens [euro] kostet; null schaltet den Alarm ab. */
    fun alarm(title: Title, euro: Double?) = change { now ->
        now.map { if (it.title.id == title.id) it.copy(limit = euro, told = it.told - "preis") else it }
    }

    /** Fragt den aktuellen Stand ab und meldet Titel, die neu bei einem eigenen Dienst sind. */
    fun check() {
        val ids = state.value.map { it.title.id }
        if (ids.isEmpty()) return
        val fresh = lookup(ids).associateBy { it.id }
        val news = mutableListOf<Pair<Title, News>>()
        change { now ->
            news.clear()
            now.map { old ->
                val title = fresh[old.title.id] ?: return@map old
                val found = compare(old, title, LocalDate.now())
                found.filter { it.key !in old.told }.forEach { news += title to it }
                // Eine fehlende Folgenangabe ist kein Rückschritt, sonst käme dieselbe Folge später noch einmal.
                val episode = listOfNotNull(title.episode, old.title.episode).maxOrNull()
                old.copy(
                    title = title.copy(episode = episode), told = found.mapTo(mutableSetOf()) { it.key },
                    arrived = title.offers.isNotEmpty() && (found.any { it.key == "da" } || old.arrived),
                )
            }
        }
        news.forEach { (title, it) -> Updates.tell(app, it.title, it.text, Intent(OPEN), id = (title.id + it.key).hashCode(), channel = "Für später") }
    }

    @Synchronized
    private fun change(edit: (List<Remembered>) -> List<Remembered>) {
        state.value = edit(state.value)
        prefs.edit { putString("titel", save(state.value)) }
    }

    private fun save(items: List<Remembered>) = JSONArray(items.map { (t, arrived, limit, told) ->
        JSONObject().put("id", t.id).put("name", t.name).put("year", t.year ?: 0).put("series", t.series).put("poster", t.poster.orEmpty())
            .put("arrived", arrived).put("offers", JSONObject(t.offers.mapKeys { it.key.name }))
            .put("limit", limit ?: 0.0).put("told", JSONArray(told)).put("season", t.episode?.season ?: 0).put("episode", t.episode?.number ?: 0)
    }).toString()

    private fun load(): List<Remembered> = runCatching {
        val list = JSONArray(prefs.getString("titel", "[]"))
        (0 until list.length()).map { list.getJSONObject(it) }.map { o ->
            val offers = o.getJSONObject("offers")
            val title = Title(
                o.getString("id"), o.getString("name"), o.getInt("year").takeIf { it > 0 }, o.getBoolean("series"), o.getString("poster").ifEmpty { null },
                Service.entries.filter { offers.has(it.name) }.associateWith { offers.getString(it.name) },
                episode = Episode(o.optInt("season"), o.optInt("episode")).takeIf { it.number > 0 },
            )
            val told = o.optJSONArray("told")
            Remembered(title, o.getBoolean("arrived"), o.optDouble("limit").takeIf { it > 0 }, (0 until (told?.length() ?: 0)).mapTo(mutableSetOf()) { told!!.getString(it) })
        }
    }.onFailure { Log.w("BetterStreaming", "Merkliste", it) }.getOrDefault(emptyList())

    companion object {
        const val OPEN = "betterstreaming.WATCHLIST"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<WatchlistWorker>(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("merkliste", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}

class WatchlistWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result = try {
        (applicationContext as StreamingApp).watchlist.check()
        Result.success()
    } catch (e: Exception) {
        Log.i("BetterStreaming", "Merkliste nicht geprüft: $e")
        if (runAttemptCount < 3) Result.retry() else Result.success()
    }
}
