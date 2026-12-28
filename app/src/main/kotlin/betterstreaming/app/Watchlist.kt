package betterstreaming.app

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.edit
import androidx.work.*
import betterstreaming.core.Service
import betterstreaming.core.Title
import betterstreaming.core.TitleSearch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** [title] ist der zuletzt bekannte Stand; Angebote anderer Anbieter werden nicht gespeichert, sondern frisch geholt. */
data class Remembered(val title: Title, val arrived: Boolean = false)

/** „Für später“: beobachtet, ob ein Titel bei einem eigenen Dienst auftaucht. Liegt nur auf diesem Handy. */
class Watchlist(private val app: Context, private val lookup: (List<String>) -> List<Title> = TitleSearch()::lookup) {
    private val prefs = app.getSharedPreferences("merkliste", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())
    val items: StateFlow<List<Remembered>> = state.asStateFlow()

    fun toggle(title: Title) = change { now ->
        if (now.any { it.title.id == title.id }) now.filter { it.title.id != title.id } else listOf(Remembered(title)) + now
    }

    /** Fragt den aktuellen Stand ab und meldet Titel, die neu bei einem eigenen Dienst sind. */
    fun check() {
        val ids = state.value.map { it.title.id }
        if (ids.isEmpty()) return
        val fresh = lookup(ids).associateBy { it.id }
        val news = mutableListOf<Title>()
        change { now ->
            news.clear()
            now.map { old ->
                val title = fresh[old.title.id] ?: return@map old
                val isNew = title.offers.isNotEmpty() && old.title.offers.isEmpty()
                if (isNew) news += title
                Remembered(title, title.offers.isNotEmpty() && (isNew || old.arrived))
            }
        }
        news.forEach { title ->
            Updates.tell(
                app, "${title.name} ist jetzt verfügbar", "Bei ${title.offers.keys.joinToString(" und ") { it.label }}, von deiner Liste „Für später“",
                Intent(OPEN), id = title.id.hashCode(), channel = "Für später",
            )
        }
    }

    @Synchronized
    private fun change(edit: (List<Remembered>) -> List<Remembered>) {
        state.value = edit(state.value)
        prefs.edit { putString("titel", save(state.value)) }
    }

    private fun save(items: List<Remembered>) = JSONArray(items.map { (t, arrived) ->
        JSONObject().put("id", t.id).put("name", t.name).put("year", t.year ?: 0).put("series", t.series).put("poster", t.poster.orEmpty())
            .put("arrived", arrived).put("offers", JSONObject(t.offers.mapKeys { it.key.name }))
    }).toString()

    private fun load(): List<Remembered> = runCatching {
        val list = JSONArray(prefs.getString("titel", "[]"))
        (0 until list.length()).map { list.getJSONObject(it) }.map { o ->
            val offers = o.getJSONObject("offers")
            val title = Title(
                o.getString("id"), o.getString("name"), o.getInt("year").takeIf { it > 0 }, o.getBoolean("series"), o.getString("poster").ifEmpty { null },
                Service.entries.filter { offers.has(it.name) }.associateWith { offers.getString(it.name) },
            )
            Remembered(title, o.getBoolean("arrived"))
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
