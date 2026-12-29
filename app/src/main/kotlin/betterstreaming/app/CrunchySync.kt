package betterstreaming.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.webkit.*
import androidx.core.content.edit
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.work.*
import betterstreaming.core.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/** Verlauf eines Profils. [next]: zum Weiterschauen, null wenn nicht lesbar. [latest]: zuletzt Gesehenes, damit man das Profil wiedererkennt. */
data class CrunchyHistory(val profile: String, val rows: JSONArray, val starts: Map<String, Int>, val next: JSONArray? = null) {
    val latest get() = rows.optJSONObject(0)?.let { "${it.optString("series")}, Folge ${it.optInt("episode")}" }
}

/** Nicht angemeldet. */
internal class CrunchyLoginException(message: String = "Bitte neu bei Crunchyroll anmelden") : Exception(message)

/** Eine Zuordnung geht nicht auf; mit der Verbindung ist alles in Ordnung. */
private class UnclearException(message: String) : Exception(message)

/** MyAnimeList lehnt mehrere Abfragen nacheinander ab. */
private class SlowException(val reason: String) : Exception("MyAnimeList nimmt gerade nichts mehr an ($reason). Der Rest folgt von selbst in 15 Minuten.")

/** Vorgemerkte Änderung: [anime] steht danach auf Folge [episode]. [begun], [ended]: Tage laut Verlauf. [count]: sonst nur diese Tage nachtragen, der Stand bleibt. */
data class CrunchyChange(val seen: Seen, val anime: Anime, val episode: Int, val begun: String? = null, val ended: String? = null, val count: Boolean = true)

/** [plan]: wartet beim ersten Mal auf Zustimmung. [open]: ohne sichere Zuordnung. [ruled]: von Hand ausgeblendet oder zugeordnet. [signIn]: neu anmelden könnte helfen.
 * [extra]: [plan] stammt aus einem weiteren Account. [step]: geprüfte und alle Staffeln. [played]: letzter Tag je Serie. [skipped]: Grund je Staffel aus [open], an der MyAnimeList gescheitert ist. */
data class CrunchyUi(
    val connected: Boolean = false, val busy: Boolean = false, val last: Long = 0, val problem: String? = null, val signIn: Boolean = false, val extra: Boolean = false, val step: Pair<Int, Int>? = null,
    val plan: List<CrunchyChange> = emptyList(), val open: List<Seen> = emptyList(), val ruled: List<Seen> = emptyList(), val played: Map<String, String> = emptyMap(), val skipped: Map<String, String> = emptyMap(),
)

/**
 * Trägt auf Crunchyroll gesehene Folgen bei MyAnimeList ein, egal auf welchem Gerät sie liefen. Zählt nur hoch,
 * fasst abgeschlossene Einträge nicht an und fragt, wenn eine Staffel nicht eindeutig ist.
 */
class CrunchySync(
    private val app: Context, private val anime: AnimeList,
    private val fetchExtra: (known: Set<String>) -> CrunchyHistory = { CrunchyPage.read(app, it, "", extra = true) },
    private val later: (Context) -> Unit = ::soon,
    /** Liest alles nach dem Zeitpunkt [since]; leer heißt: bis zum Anfang des Verlaufs. */
    private val fetch: (known: Set<String>, since: String) -> CrunchyHistory = { known, since -> CrunchyPage.read(app, known, since) },
) {
    private val prefs = app.getSharedPreferences("crunchyroll", Context.MODE_PRIVATE)
    private val live = MutableStateFlow(CrunchyUi(prefs.contains("profile"), last = prefs.getLong("last", 0), open = CrunchyMatch.merge(load("open")), ruled = load("ruled"), played = played(), skipped = skipped()))
    val ui: StateFlow<CrunchyUi> = live.asStateFlow()

    fun connect(history: CrunchyHistory) {
        prefs.edit { if (history.profile != prefs.getString("profile", "")) remove("newest"); putString("profile", history.profile) }
        live.update { it.copy(connected = true, problem = null) }
        start()
    }

    fun disconnect() {
        prefs.edit { clear() }
        live.value = CrunchyUi()
        CrunchyPage.signOut()
    }

    /** Übernimmt einmalig den ganzen Verlauf eines weiteren Accounts, mit Vorschau. Der verknüpfte Account bleibt angemeldet. */
    fun takeOver(account: CrunchyHistory) = background {
        try {
            if (account.profile == prefs.getString("profile", "")) throw UnclearException("Das ist der Account, der schon verknüpft ist.")
            val starts = starts()
            val history = fetchExtra(starts.keys)
            if (history.profile != account.profile) throw UnclearException("Das Profil hat sich geändert, bitte noch einmal versuchen.")
            remember(history.starts); remember(history.rows)
            val news = CrunchyMatch.merge(CrunchyMatch.read(history.rows, starts + history.starts)).filterNot(::ignored)
            // Die Anmeldung dieses Accounts ist danach weg, deshalb geht es hier nicht von selbst weiter.
            try { work(news, false, extra = true) } catch (e: SlowException) {
                throw UnclearException("MyAnimeList nimmt gerade nichts mehr an (${e.reason}). Trag das Gefundene ein und übernimm den Account später noch einmal, Erledigtes wird dann übersprungen.")
            }
            if (live.value.plan.isEmpty()) throw UnclearException("Von dort gibt es nichts Neues einzutragen.")
        } finally { CrunchyPage.forgetExtra() }
    }

    /** Verwirft die Vorschau des weiteren Accounts. */
    fun discard() = live.update { it.copy(plan = emptyList(), extra = false) }

    private fun starts() = prefs.all.filterKeys { it.startsWith("first:") }.entries.associate { it.key.removePrefix("first:") to it.value as Int }
    private fun remember(starts: Map<String, Int>) = prefs.edit { starts.forEach { (season, first) -> putInt("first:$season", first) } }
    private fun played(): Map<String, String> = runCatching { JSONObject(prefs.getString("played", "{}")!!).let { o -> o.keys().asSequence().associateWith(o::getString) } }.getOrDefault(emptyMap())
    private fun remember(rows: JSONArray) {
        val old = played(); val new = CrunchyMatch.played(rows)
        val all = (old.keys + new.keys).associateWith { maxOf(old[it].orEmpty(), new[it].orEmpty()) }
        prefs.edit { putString("played", JSONObject(all).toString()) }
        live.update { it.copy(played = all) }
    }
    private fun isNew(seen: Seen) = seen.episode > maxOf(prefs.getInt("done:${seen.season}", 0), prefs.getInt("done:${seen.key}", 0)) && !ignored(seen)

    /** Beim Öffnen der Seite, falls der letzte Abgleich etwas her ist. */
    fun refresh() { if (live.value.connected && !live.value.busy && live.value.plan.isEmpty() && System.currentTimeMillis() - live.value.last > 10 * 60_000) start() }
    fun start() { thread(isDaemon = true) { sync() } }

    /** Blockiert. Gibt false zurück, wenn es sich lohnt, es bald noch einmal zu versuchen. */
    @Synchronized
    fun sync(): Boolean {
        if (!live.value.connected || !anime.ui.value.connected) return true
        return guarded {
            val agreed = prefs.getBoolean("agreed", false)
            val starts = starts()
            // Regeln aus älteren Versionen kennen den Titel nicht; dafür einmal weiter zurückblättern.
            val rules = prefs.all.keys.filter { it.startsWith("rule:") && '|' !in it }.map { it.removePrefix("rule:") }.toSet()
            val unnamed = !prefs.getBoolean("named", false) && rules.any { id -> live.value.ruled.none { it.season == id } }
            val history = fetch(starts.keys, if (!agreed || unnamed || !prefs.contains("played") || !prefs.contains("dates2")) "" else prefs.getString("newest", "")!!)
            if (history.profile != prefs.getString("profile", "")) throw CrunchyLoginException("Bei Crunchyroll ist ein anderes Profil aktiv, bitte neu verbinden")
            remember(history.starts); remember(history.rows)
            val all = starts + history.starts
            val recent = CrunchyMatch.read(history.rows, all)
            repair(recent)
            if (unnamed) keepRuled(live.value.ruled + recent.filter { r -> prefs.contains("rule:${r.season}") && live.value.ruled.none { it.season == r.season } })
            prefs.edit { putBoolean("named", true) }
            // Offenes noch einmal versuchen, auch wenn es im kurzen Verlauf nicht mehr steht.
            val waiting = live.value.open.map { it.copy(first = all[it.season]) }
            val news = CrunchyMatch.merge(recent + waiting).filter { isNew(it) || agreed && !ignored(it) && !prefs.contains("dated2:${it.key}") }
            work(news, agreed)
            val now = System.currentTimeMillis()
            // Erst nach dem Eintragen: Bricht etwas ab, liest der nächste Lauf dieselbe Strecke noch einmal.
            val newest = (0 until history.rows.length()).mapNotNull { history.rows.optJSONObject(it)?.optString("played") }.filter(DATE::matches).maxOrNull()
            prefs.edit { putLong("last", now); if (agreed) putBoolean("dates2", true); if (newest != null && newest > prefs.getString("newest", "")!!) putString("newest", newest) }
            live.update { it.copy(last = now) }
        }
    }

    private fun work(news: List<Seen>, agreed: Boolean, extra: Boolean = false) {
        val plan = mutableListOf<CrunchyChange>(); val open = mutableListOf<Seen>(); val failed = mutableListOf<Pair<Seen, String>>()
        var row = 0; var slow: String? = null
        for ((i, seen) in news.withIndex()) {
            if (news.size > 3) live.update { it.copy(step = i + 1 to news.size) }
            // Eine Serie, an der MyAnimeList scheitert, hält die anderen nicht auf.
            val parts = try { locate(seen).also { row = 0 } } catch (e: LoungeException) {
                if (!skippable(e)) throw e
                failed += seen to e.message.orEmpty()
                if (++row >= 3) { slow = e.message; break }
                continue
            } ?: run { if (isNew(seen)) open += seen else done(seen); null } ?: continue
            // Schon einmal Eingetragenes nicht wieder hochzählen, falls der Stand dort bewusst geändert wurde.
            val new = isNew(seen)
            val missing = parts.filter { (entry, episode) -> new && entry.status != "completed" && (entry.watched < episode || entry.total in 1..episode) }
            val dates = CrunchyMatch.dates(seen, parts)
            // Auch bei schon Eingetragenem fehlen Beginn und Ende vielleicht noch.
            val changes = parts.zip(dates).filter { (part, days) -> part in missing || (agreed || extra) && (earlier("begun", part.first.id, days.first) || earlier("ended", part.first.id, days.second)) }
            if (changes.isEmpty()) done(seen, agreed || extra)
            for ((part, days) in changes) {
                val (entry, episode) = part
                // Zwei Fassungen derselben Staffel (Original und Synchro) sind eine Änderung.
                val twin = plan.indexOfFirst { it.anime.id == entry.id }
                val change = CrunchyChange(seen, entry, episode, days.first, days.second, part in missing)
                if (twin < 0) plan += change else plan[twin] = plan[twin].let { old ->
                    (if (old.count != change.count) listOf(old, change).first { it.count } else if (old.episode < episode) change else old).copy(begun = listOfNotNull(old.begun, change.begun).minOrNull(), ended = listOfNotNull(old.ended, change.ended).minOrNull(), count = old.count || change.count)
                }
            }
            // Bei langen Verläufen zwischendurch eintragen, damit ein Abbruch nicht alles kostet.
            if (agreed && plan.size >= 20) { failed += write(plan); plan.clear() }
        }
        if (agreed) failed += write(plan) else live.update { it.copy(plan = plan, extra = extra) }
        if (!agreed && !extra && plan.isEmpty() && failed.isEmpty()) prefs.edit { putBoolean("agreed", true) }
        val before = live.value.open.map { it.key }.toSet()
        // Übersprungenes bleibt vorgemerkt und wird jedes Mal wieder versucht.
        keepOpen(CrunchyMatch.merge((if (extra || slow != null) live.value.open else emptyList()) + open + failed.map { it.first }))
        note(failed, open)
        val fresh = open.filter { it.key !in before }
        if (agreed && fresh.isNotEmpty()) tell("Crunchyroll: Zuordnung fehlt", "Welcher Eintrag bei MyAnimeList ist ${fresh.first().label}?" + if (fresh.size > 1) " (und ${fresh.size - 1} weitere)" else "")
        slow?.let { throw SlowException(it) }
        if (failed.isNotEmpty()) live.update { it.copy(problem = failed.map { it.first.key }.distinct().size.let { if (it == 1) "1 Serie übersprungen" else "$it Serien übersprungen" } + ", siehe unten. Der nächste Abgleich versucht es wieder.") }
    }

    /** Antworten, die nur diese eine Abfrage betreffen; ohne Netz oder Anmeldung hat Weitermachen keinen Sinn. */
    private fun skippable(e: LoungeException) = e.httpStatus != null && e.httpStatus != 401

    /** Alle Teile bis zur gesehenen Folge; meist ist es nur einer. */
    private fun locate(seen: Seen): List<Pair<Anime, Int>>? {
        rule(seen)?.let { rule ->
            val (id, shift) = rule.split(':').map { it.toInt() }
            val entry = anime.use { find(it, id) }
            return CrunchyMatch.parts(seen, entry, seen.episode - shift, ::sequels)
        }
        return search(seen)
    }

    private fun sequels(of: Anime) = anime.use { sequels(it, of.id) }
    private fun place(seen: Seen, entry: Anime, episode: Int, chosen: Boolean) = CrunchyMatch.place(seen, entry, episode, chosen, ::sequels) { of -> anime.use { prequels(it, of.id) } }

    private fun search(seen: Seen): List<Pair<Anime, Int>>? {
        for (text in listOfNotNull(CrunchyMatch.query(seen), "${seen.series} ${seen.title}", seen.series).distinct()) {
            if (text.length < 3) continue
            CrunchyMatch.match(seen, anime.use { search(it, text) })?.let { (entry, episode) -> return place(seen, entry, episode, false) }
        }
        return null
    }

    /**
     * Einmalig: Vor Version 0.3.21 ließ sich eine Folge aus Teil 2 nur auf die letzte Folge von Teil 1 legen.
     * Solche Zuordnungen fallen weg, wenn sich jetzt sicher der richtige Teil findet.
     */
    private fun repair(recent: List<Seen>) {
        if (prefs.getBoolean("parts", false)) return
        for (seen in recent) {
            val (id, shift) = prefs.getString("rule:${seen.season}", IGNORE)!!.takeIf { it != IGNORE }?.split(':')?.map { it.toInt() } ?: continue
            if (shift <= 0 || prefs.getInt("done:${seen.season}", 0) - shift < anime.use { find(it, id) }.total) continue
            if (search(seen)?.last()?.first?.id.let { it != null && it != id }) prefs.edit { remove("rule:${seen.season}"); remove("done:${seen.season}") }
        }
        prefs.edit { putBoolean("parts", true) }
    }

    /** Gibt zurück, was MyAnimeList nicht angenommen hat. */
    private fun write(plan: List<CrunchyChange>): List<Pair<Seen, String>> {
        val failed = mutableListOf<Pair<Seen, String>>(); val finished = mutableListOf<String>()
        plan.forEach { change ->
            // Frischer Stand, damit nichts zurückfällt, was inzwischen woanders eingetragen wurde.
            try {
                anime.use { login ->
                    val now = find(login, change.anime.id)
                    // Belegte Tage ersetzen auch von Hand Eingetragenes. War der Eintrag schon vorher abgeschlossen, lief es bei Crunchyroll nur noch einmal.
                    fun proven(kind: String, new: String?) = new?.takeIf { earlier(kind, now.id, it) && !(now.status == "completed" && now.touched.isNotEmpty() && it > now.touched.take(10)) }
                    val end = proven("ended", change.ended)
                    val start = proven("begun", change.begun)?.takeIf { first -> (end ?: now.ended).let { it.isEmpty() || first.take(it.length) <= it } }
                    val begun = start?.takeIf { it != now.begun }; val ended = end?.takeIf { it != now.ended }
                    if (change.count && now.status != "completed" && (now.watched < change.episode || now.total in 1..change.episode)) {
                        watched(login, now, change.episode, begun, ended)
                        change.ended?.takeIf { it >= LocalDate.now().minusDays(3).toString() }?.let { finished += now.name }
                    } else if ((begun ?: ended) != null) dates(login, now, begun, ended)
                    // Erst nach dem Eintragen merken; ein weiterer Account kann die Tage dann nur noch nach vorn verschieben.
                    prefs.edit { start?.let { putString("begun:${now.id}", it) }; end?.let { putString("ended:${now.id}", it) } }
                }
            } catch (e: LoungeException) { if (skippable(e)) failed += change.seen to e.message.orEmpty() else throw e }
        }
        // Erst wenn alle Teile stehen, sonst fehlte nach einem Abbruch der letzte.
        plan.map { it.seen }.distinct().filter { seen -> failed.none { it.first == seen } }.forEach(::done)
        if (plan.isNotEmpty()) anime.refresh()
        finished.forEach { Updates.tell(app, "Wie war $it?", "Tippen und bewerten.", Intent(Watchlist.OPEN).putExtra(Folds.EXTRA, arrayOf("anime", "bewerten")), id = it.hashCode(), channel = "Crunchyroll-Abgleich") }
        return failed.distinctBy { it.first }
    }

    /** Ob [day] früher liegt als alles, was der Verlauf bisher zu diesem Eintrag belegt. */
    private fun earlier(kind: String, id: Int, day: String?) = day != null && prefs.getString("$kind:$id", null).let { it == null || day < it }

    private fun done(seen: Seen, dated: Boolean = true) = prefs.edit {
        for (id in listOf(seen.season, seen.key)) putInt("done:$id", maxOf(seen.episode, prefs.getInt("done:$id", 0)))
        if (dated) putBoolean("dated2:${seen.key}", true)
    }

    /** Regeln gelten für alle Sprachfassungen. */
    private fun rule(seen: Seen) = prefs.getString("rule:${seen.season}", null) ?: prefs.getString("rule:${seen.key}", null)
    private fun rule(seen: Seen, rule: String) {
        prefs.edit { putString("rule:${seen.season}", rule); putString("rule:${seen.key}", rule) }
        keepRuled(live.value.ruled.filter { it.season != seen.season } + seen)
    }

    /** Stimmt der Vorschau zu; ab dann läuft alles von selbst. */
    fun agree() = background {
        val failed = write(live.value.plan)
        if (failed.isNotEmpty()) { keepOpen(CrunchyMatch.merge(live.value.open + failed.map { it.first })); note(failed) }
        prefs.edit { putBoolean("agreed", true) }
        live.update { it.copy(plan = emptyList(), extra = false) }
    }

    /** Nimmt eine reine Datumsänderung aus der Vorschau, ohne die Staffel auszublenden. */
    fun drop(change: CrunchyChange) = live.update { ui -> ui.copy(plan = ui.plan - change) }

    /** Diese Staffel künftig nicht abgleichen. */
    fun ignore(seen: Seen) {
        rule(seen, IGNORE)
        live.update { ui -> ui.copy(plan = ui.plan.filter { it.seen.key != seen.key }) }
        keepOpen(live.value.open.filter { it.key != seen.key })
    }

    fun ignored(seen: Seen) = rule(seen) == IGNORE

    /** Macht Ausblenden oder Zuordnen rückgängig und ordnet neu zu; geht das nicht sicher, steht die Staffel wieder unter „Zuordnung fehlt“. */
    fun restore(seen: Seen) = background {
        val same = live.value.ruled.filter { it.key == seen.key } + seen
        prefs.edit { same.flatMap { listOf(it.season, it.key) }.forEach { remove("rule:$it"); remove("done:$it") } }
        keepRuled(live.value.ruled.filter { it.key != seen.key })
        keepOpen(live.value.open.filter { it.key != seen.key } + seen)
        sync()
    }

    /** Merkt sich: [seen] ist bei [entry] die Folge [episode]. Gilt für die ganze Staffel. Liegt die Folge hinter dem Ende, geht es im nächsten Teil weiter. */
    fun assign(seen: Seen, entry: Anime, episode: Int) = background {
        val parts = place(seen, entry, episode, true) ?: throw UnclearException("Folge $episode passt nicht zu ${entry.name} (${entry.total} Folgen). Bitte die Staffel wählen, in der die Folge liegt, und deren Nummer dort eintragen.")
        rule(seen, "${entry.id}:${seen.episode - parts.sumOf { it.second }}")
        write(parts.zip(CrunchyMatch.dates(seen, parts)).map { (part, days) -> CrunchyChange(seen, part.first, part.second, days.first, days.second) }).firstOrNull()?.let { throw UnclearException("Noch nicht eingetragen, kommt beim nächsten Abgleich wieder dran (${it.second})") }
        keepOpen(live.value.open.filter { it.key != seen.key })
    }

    private fun background(block: () -> Unit) { thread(isDaemon = true) { synchronized(this) { guarded(block) } } }

    private fun guarded(block: () -> Unit): Boolean {
        live.update { it.copy(busy = true, problem = null) }
        return try {
            block()
            prefs.edit { remove("told") }
            true
        } catch (e: Exception) {
            Log.w("BetterStreaming", "Crunchyroll-Abgleich", e)
            val text = when (e) {
                is CrunchyLoginException, is UnclearException, is SlowException -> e.message
                is TimeoutException -> "Crunchyroll antwortet nicht"
                else -> "Abgleich nicht möglich (${e.message ?: e.javaClass.simpleName})"
            }
            live.update { it.copy(problem = text, signIn = e is CrunchyLoginException || e is TimeoutException || e is LoungeException && e.httpStatus == null) }
            if (e is SlowException || e is IOException && e !is LoungeException) later(app)
            if (e is CrunchyLoginException && !prefs.getBoolean("told", false)) { prefs.edit { putBoolean("told", true) }; tell("Crunchyroll-Abgleich steht", "Bitte einmal neu anmelden.") }
            e is CrunchyLoginException
        } finally { live.update { it.copy(busy = false, step = null) } }
    }

    private fun tell(title: String, text: String) = Updates.tell(app, title, text, Intent(Watchlist.OPEN).putExtra(Folds.EXTRA, arrayOf("anime", "offen")), id = title.hashCode(), channel = "Crunchyroll-Abgleich")

    private fun keepRuled(ruled: List<Seen>) {
        save("ruled", ruled)
        live.update { it.copy(ruled = ruled) }
    }
    private fun keepOpen(open: List<Seen>) {
        save("open", open)
        live.update { it.copy(open = open) }
        note(emptyList())
    }
    private fun skipped(): Map<String, String> = runCatching { JSONObject(prefs.getString("skipped", "{}")!!).let { o -> o.keys().asSequence().associateWith(o::getString) } }.getOrDefault(emptyMap())
    /** Merkt sich, warum etwas übersprungen wurde. [unclear]: jetzt erreichbar, nur die Zuordnung fehlt. Was nicht mehr offen ist, fällt heraus. */
    private fun note(failed: List<Pair<Seen, String>>, unclear: List<Seen> = emptyList()) {
        val keys = live.value.open.map { it.key }.toSet() - unclear.map { it.key }.toSet()
        val all = (skipped() + failed.associate { (seen, why) -> seen.key to why }).filterKeys { it in keys }
        prefs.edit { putString("skipped", JSONObject(all).toString()) }
        live.update { it.copy(skipped = all) }
    }

    /** Von Hand bei MyAnimeList eingetragen: gilt bis zu dieser Folge als erledigt, spätere laufen weiter von selbst. */
    fun settled(seen: Seen) { done(seen); keepOpen(live.value.open.filter { it.key != seen.key }) }
    private fun save(key: String, list: List<Seen>) = prefs.edit { putString(key, JSONArray(list.map(CrunchyMatch::write)).toString()) }
    private fun load(key: String) = runCatching { CrunchyMatch.read(JSONArray(prefs.getString(key, "[]")), emptyMap()) }.getOrDefault(emptyList())

    companion object {
        private const val IGNORE = "-"
        internal val DATE = Regex("[0-9][0-9TZ:.+-]{9,39}")

        /** Setzt einen gebremsten Abgleich nach einer Pause fort, auch bei geschlossener App. */
        fun soon(context: Context) {
            val request = OneTimeWorkRequestBuilder<CrunchyWorker>().setInitialDelay(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork("crunchyroll-rest", ExistingWorkPolicy.REPLACE, request)
        }

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<CrunchyWorker>(3, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("crunchyroll", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}

class CrunchyWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val sync = (applicationContext as StreamingApp).crunchy
        // Solange die Vorschau wartet, gibt es nichts zu tun.
        if (sync.ui.value.plan.isNotEmpty() && !sync.ui.value.extra) return Result.success()
        return if (sync.sync() || runAttemptCount >= 2) Result.success() else Result.retry()
    }
}

/** Liest den Verlauf auf crunchyroll.com. Der Zugangsschlüssel bleibt in der Seite, die App bekommt nur Titel und Folgen. */
internal object CrunchyPage {
    const val URL = "https://www.crunchyroll.com/history"
    private val ORIGIN = setOf("https://www.crunchyroll.com")
    val available get() = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

    /** Nur die neueste Seite, etwa um das Profil zu erkennen: Kein Eintrag ist jünger. */
    const val LATEST = "9999-12-31"

    /** So viele Einträge des Verlaufs sind im laufenden Abgleich gelesen. */
    val count = MutableStateFlow(0)

    /** [onHistory] kommt nach jeder Anmeldung und jedem Profilwechsel, null heißt: nicht angemeldet. */
    @SuppressLint("SetJavaScriptEnabled")
    fun prepare(web: WebView, known: Set<String>, since: String, onAlive: (Int) -> Unit = {}, onHistory: (Result<CrunchyHistory?>) -> Unit) = web.run {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = true
        WebViewCompat.addWebMessageListener(this, "crunchy", ORIGIN) { _, message, _, main, _ -> if (main) { val text = message.data.orEmpty(); alive(text)?.let(onAlive) ?: onHistory(runCatching { parse(text) }) } }
        WebViewCompat.addDocumentStartJavaScript(this, script(known, since), ORIGIN)
    }

    /** Lebenszeichen während des Lesens, mit der Zahl der Einträge. */
    internal fun alive(text: String): Int? = if (text.startsWith("{\"alive\":")) runCatching { JSONObject(text).getInt("alive") }.getOrNull() else null

    internal fun parse(text: String): CrunchyHistory? {
        val data = JSONObject(text)
        if (data.has("error")) throw LoungeException("Crunchyroll: ${data.getString("error").take(80)}")
        val profile = data.optString("profile").ifEmpty { return null }
        val starts = data.getJSONObject("starts")
        return CrunchyHistory(profile, data.getJSONArray("rows"), starts.keys().asSequence().filter(CrunchyMatch.ID::matches).associateWith(starts::getInt), data.optJSONArray("next"))
    }

    /** Lädt die Seite unsichtbar. Blockiert, nicht auf dem Hauptthread aufrufen. */
    fun read(context: Context, known: Set<String>, since: String, extra: Boolean = false): CrunchyHistory {
        check(available) { "Bitte „Android System WebView“ aktualisieren" }
        val answer = CompletableFuture<CrunchyHistory>()
        val main = Handler(Looper.getMainLooper())
        var web: WebView? = null
        var anonymous = false
        val sign = AtomicLong(SystemClock.elapsedRealtime())
        main.post {
            try {
                web = create(context, extra).apply {
                    measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
                    layout(0, 0, 1080, 1920)
                    prepare(this, known, since, { sign.set(SystemClock.elapsedRealtime()); count.value = it }) { r -> r.onSuccess { if (it != null) answer.complete(it) else anonymous = true }.onFailure(answer::completeExceptionally) }
                    webViewClient = CrunchyClient()
                    loadUrl(URL)
                }
            } catch (e: Exception) { answer.completeExceptionally(e) }
        }
        // Keine feste Höchstdauer: Solange die Seite Fortschritt meldet, läuft es weiter.
        try {
            while (true) try { return answer.get(1, TimeUnit.SECONDS) } catch (e: TimeoutException) { if (SystemClock.elapsedRealtime() - sign.get() > 60_000) throw e }
            @Suppress("UNREACHABLE_CODE") error("")
        } catch (e: ExecutionException) { throw e.cause ?: e } catch (e: TimeoutException) {
            throw if (anonymous) CrunchyLoginException() else e
        } finally { count.value = 0; main.post { web?.destroy() } }
    }

    /** Zu Folgen die Kennung ihrer Serie. Blockiert, nicht auf dem Hauptthread aufrufen. */
    fun series(context: Context, ids: Set<String>): Map<String, String> {
        check(available) { "Bitte „Android System WebView“ aktualisieren" }
        val answer = CompletableFuture<Map<String, String>>()
        val main = Handler(Looper.getMainLooper())
        var web: WebView? = null
        main.post {
            try {
                web = create(context, false).apply {
                    measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
                    layout(0, 0, 1080, 1920)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = true
                    WebViewCompat.addWebMessageListener(this, "crunchy", ORIGIN) { _, message, _, frame, _ ->
                        if (frame) runCatching { JSONObject(message.data.orEmpty()).optJSONObject("series") }.getOrNull()?.let { o -> answer.complete(o.keys().asSequence().associateWith(o::getString)) }
                    }
                    WebViewCompat.addDocumentStartJavaScript(this, script(emptySet(), LATEST, ids), ORIGIN)
                    webViewClient = CrunchyClient()
                    loadUrl(URL)
                }
            } catch (e: Exception) { answer.completeExceptionally(e) }
        }
        try { return answer.get(20, TimeUnit.SECONDS) } finally { main.post { web?.destroy() } }
    }

    private const val EXTRA = "weiterer-account"
    val separate get() = available && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    /** [extra]: mit eigenen Cookies, damit die Anmeldung des verknüpften Accounts unberührt bleibt. Hauptthread. */
    fun create(context: Context, extra: Boolean) = fullPage(context).apply {
        if (extra) { check(separate) { "Bitte „Android System WebView“ aktualisieren" }; WebViewCompat.setProfile(this, EXTRA) }
        val cookies = if (extra) WebViewCompat.getProfile(this).cookieManager else CookieManager.getInstance()
        cookies.setAcceptThirdPartyCookies(this, true)
    }

    /** Löscht die Anmeldung des weiteren Accounts. */
    fun forgetExtra() {
        Handler(Looper.getMainLooper()).post {
            runCatching {
                if (separate) ProfileStore.getInstance().getProfile(EXTRA)?.run { cookieManager.removeAllCookies(null); cookieManager.flush(); webStorage.deleteAllData() }
            }.onFailure { Log.w("BetterStreaming", "Weiterer Account", it) }
        }
    }

    fun signOut() = CookieManager.getInstance().run {
        for (domain in listOf("", "; domain=.crunchyroll.com", "; domain=www.crunchyroll.com")) setCookie("https://www.crunchyroll.com", "etp_rt=; Max-Age=0; path=/$domain")
        flush()
    }

    internal fun script(known: Set<String>, since: String, lookup: Set<String> = emptySet()) = SCRIPT.replace("LOOKUP", JSONArray(lookup.filter(CrunchyMatch.ID::matches)).toString()).replace("KNOWN", JSONArray(known.filter(CrunchyMatch.ID::matches)).toString()).replace("SINCE", since.takeIf(CrunchySync.DATE::matches).orEmpty())

    /** Hört mit, wenn sich die Seite selbst einen Schlüssel holt, und fragt damit den eigenen Verlauf ab. */
    private const val SCRIPT = """
(() => {
  if (window.top !== window) return;
  const known = new Set(KNOWN), lookup = LOOKUP, since = 'SINCE', wait = ms => new Promise(f => setTimeout(f, ms));
  let access = '';
  let current = '';
  // Zwischenfolgen wie 24.9 tragen eine ganze Nummer, zählen aber nicht mit.
  const whole = m => Number.isInteger(m.episode_number) && (typeof m.sequence_number !== 'number' || Number.isInteger(m.sequence_number)) && !/^\d+\.\d/.test(m.episode || '');
  const tell = m => crunchy.postMessage(JSON.stringify(m));
  const plain = window.fetch.bind(window);
  const run = async token => {
    if (!token || !token.access_token) return;
    // Nur nachschlagen: geht auch ohne Anmeldung, der Verlauf bleibt außen vor.
    if (lookup.length) {
      try {
        const series = {};
        for (let i = 0; i < lookup.length; i += 20) {
          const r = await plain('/content/v2/cms/objects/' + lookup.slice(i, i + 20).join(',') + '?locale=en-US', { headers: { Authorization: 'Bearer ' + token.access_token } });
          if (!r.ok) throw new Error('Antwort ' + r.status);
          for (const x of (await r.json()).data || []) if (x && x.id && x.episode_metadata && x.episode_metadata.series_id) series[x.id] = x.episode_metadata.series_id;
        }
        tell({ series });
      } catch (e) {}
      return;
    }
    const profile = token.profile_id || token.account_id;
    if (!token.account_id) { if (!current) tell({}); return; }
    if (profile === current) { access = token.access_token; return; }
    access = token.access_token;
    current = profile;
    // Kurze Aussetzer, Bremsen (429) und ein gerade erneuerter Schlüssel (401) brechen lange Läufe nicht ab.
    const get = async path => {
      for (let n = 0; ; n++) {
        if (current !== profile) throw new Error('Profil gewechselt');
        let r = null;
        try { r = await plain(path, { headers: { Authorization: 'Bearer ' + access } }); } catch (e) { if (n >= 3) throw e; }
        if (r && r.ok) return r.json();
        if (r && (n >= 3 || !(r.status === 401 || r.status === 429 || r.status >= 500))) throw new Error('Antwort ' + r.status);
        await wait(1500 * (n + 1));
      }
    };
    try {
      const rows = [], starts = {}, paths = new Set(), items = new Set();
      let path = '/content/v2/' + encodeURIComponent(token.account_id) + '/watch-history?page_size=' + (since && since < '9' ? 20 : 100) + '&locale=en-US';
      // Bis der Verlauf endet, nichts Neues mehr kommt oder der letzte Abgleich erreicht ist. Einzelne leere Seiten sind kein Ende.
      const latest = since > '9';
      for (let empty = 0, reached = false; path && !reached && empty < 3 && !paths.has(path);) {
        paths.add(path);
        const answer = await get(path), before = items.size;
        for (const x of answer.data || []) {
          if (since && !latest && (x.date_played || '') <= since) reached = true;
          items.add([x.id || x.content_id || (x.panel && x.panel.id) || JSON.stringify(x.panel), x.date_played].join());
          const m = x.panel && x.panel.episode_metadata;
          if (!m || !m.season_id) continue;
          rows.push({ id: x.id || x.content_id || x.panel.id, seriesId: m.series_id || '', at: x.playhead || 0, season: m.season_id, series: m.series_title || '', title: m.season_title || '', number: m.season_number || 1,
            episode: whole(m) ? m.episode_number : 0, played: x.date_played || '',
            watched: !!x.fully_watched || (m.duration_ms > 0 && (x.playhead || 0) * 1000 >= m.duration_ms * 0.85) });
        }
        const next = answer.meta && answer.meta.next_page;
        empty = items.size > before ? 0 : empty + 1;
        tell({ alive: items.size });
        path = typeof next === 'string' && next.startsWith('/content/') && !(latest && paths.size >= 4) ? next : '';
      }
      const seasons = latest ? [] : [...new Set(rows.filter(r => r.watched && r.episode && !known.has(r.season)).map(r => r.season))];
      const work = async () => { for (let s; (s = seasons.pop());) {
        try {
          const numbers = ((await get('/content/v2/cms/seasons/' + encodeURIComponent(s) + '/episodes?locale=en-US')).data || []).filter(whole).map(e => e.episode_number);
          if (numbers.length) starts[s] = Math.min(...numbers);
        } catch (e) {}
        tell({ alive: items.size });
      } };
      await Promise.all([work(), work(), work()]);
      let next = null;
      if (latest) try {
        next = ((await get('/content/v2/discover/' + encodeURIComponent(token.account_id) + '/history?n=20&locale=de-DE')).data || []).filter(x => x && x.panel).map(x => {
          const p = x.panel, m = p.episode_metadata || p.movie_metadata || {}, images = ((p.images || {}).thumbnail || [])[0] || [];
          return { id: p.id || '', season: m.season_id || '', number: m.season_number || 1, count: m.episode_number || 0, series: m.series_title || m.movie_listing_title || '', seriesId: m.series_id || '', episode: m.episode || (m.episode_number == null ? '' : String(m.episode_number)), title: p.title || '',
            image: (images.find(i => i.width >= 600) || images[0] || {}).source || '', at: x.playhead || 0, of: (m.duration_ms || 0) / 1000, done: !!x.fully_watched };
        });
      } catch (e) {}
      // Crunchyroll schlägt die Folge nach der zuletzt gestarteten vor. Wer schon weiter war, macht an der weitesten Stelle weiter.
      // Der Verlauf entscheidet über Staffeln und Sprachfassungen hinweg, denn jede Fassung ist dort eine eigene Staffel.
      const beyond = (a, b) => a.number - b.number || a.episode - b.episode;
      const queue = (next || []).filter(x => x.season).slice(0, 15);
      const fix = async () => { for (let x; (x = queue.shift());) {
        try {
          const own = { number: x.number, episode: x.count };
          const best = rows.filter(r => r.episode && r.seriesId && r.seriesId === x.seriesId && (r.watched || r.at >= 60) && beyond(r, own) >= 0)
            .sort((a, b) => beyond(b, a) || b.played.localeCompare(a.played))[0];
          const from = best || x;
          const all = ((await get('/content/v2/cms/seasons/' + encodeURIComponent(from.season) + '/episodes?locale=de-DE')).data || []).filter(whole);
          let here = all.findIndex(e => e.id === from.id);
          if (here < 0 && best) here = all.findIndex(e => e.episode_number === best.episode);
          const later = here < 0 ? [] : all.slice(here), heads = {};
          try {
            for (let i = 0; i < later.length; i += 50) {
              const ids = later.slice(i, i + 50).map(e => e.id).join(',');
              for (const h of (await get('/content/v2/' + encodeURIComponent(token.account_id) + '/playheads?content_ids=' + ids + '&locale=de-DE')).data || []) heads[h.content_id] = h;
            }
          } catch (e) {}
          const over = (e, i) => { const h = heads[e.id]; return i === 0 && !!best && best.watched || !!h && (!!h.fully_watched || (e.duration_ms > 0 && (h.playhead || 0) * 1000 >= e.duration_ms * 0.85)); };
          let far = later.length - 1;
          while (far > 0 && !over(later[far], far) && !((heads[later[far].id] || {}).playhead >= 60)) far--;
          if (far < 0 || far === 0 && !best) continue;
          // Staffel schon ganz gesehen: Dann ist es ein zweiter Durchgang.
          const e = over(later[far], far) ? later[far + 1] : later[far];
          if (!e || e.id === x.id) continue;
          const pics = ((e.images || {}).thumbnail || [])[0] || [];
          Object.assign(x, { id: e.id, episode: e.episode || String(e.episode_number), title: e.title || '', image: (pics.find(i => i.width >= 600) || pics[0] || {}).source || x.image,
            at: (heads[e.id] || {}).playhead || (far === 0 && best && !best.watched ? best.at : 0), of: (e.duration_ms || 0) / 1000, done: false });
        } catch (e) {}
        tell({ alive: items.size });
      } };
      await Promise.all([fix(), fix(), fix()]);
      if (current === profile) tell({ profile, rows, starts, next });
    } catch (e) { if (current === profile) { current = ''; tell({ error: String(e.message || e) }); } }
  };
  const ours = url => { try { const u = new URL(url, location.href); return u.hostname.endsWith('crunchyroll.com') && u.pathname === '/auth/v1/token'; } catch (e) { return false; } };
  window.fetch = async (...a) => {
    const r = await plain(...a);
    if (r.ok && ours(a[0] && a[0].url || a[0])) r.clone().json().then(run, () => {});
    return r;
  };
  const open = XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open = function (method, url, ...rest) {
    if (ours(url)) this.addEventListener('load', () => { try { if (this.status < 300) run(this.responseType === 'json' ? this.response : JSON.parse(this.responseText)); } catch (e) {} });
    return open.call(this, method, url, ...rest);
  };
})();
"""
}

/** Bleibt im Netz: Sprünge in andere Apps (z. B. „In der App öffnen“) laufen ins Leere. */
internal open class CrunchyClient : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme != "https"
}
