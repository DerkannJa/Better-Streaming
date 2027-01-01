package betterstreaming.app

import android.content.Context
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import betterstreaming.core.Episode
import betterstreaming.core.Service
import betterstreaming.core.Title
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Dienste, die man abgewählt hat. Ohne sie gibt es keine Vorschläge, keine Neu- und Beliebt-Listen und keine Schnellknöpfe dafür. */
/** Abgewählte Dienste, auch ohne laufende App lesbar (für den Hintergrundabgleich). */
internal fun hiddenServices(app: Context): Set<Service> =
    app.getSharedPreferences("dienste", Context.MODE_PRIVATE).getStringSet("aus", null).orEmpty().mapNotNull { n -> Service.entries.firstOrNull { it.name == n } }.toSet()

class MyServices(app: Context) {
    private val prefs = app.getSharedPreferences("dienste", Context.MODE_PRIVATE)
    private val live = MutableStateFlow(hiddenServices(app))
    val hidden: StateFlow<Set<Service>> = live.asStateFlow()

    fun toggle(service: Service) {
        val now = if (service in live.value) live.value - service else live.value + service
        live.value = now
        prefs.edit { putStringSet("aus", now.map { it.name }.toSet()) }
    }
}

/** Ohne die abgewählten Dienste bleibt nur, was bei den übrigen läuft. Ohne Angebot bleibt der Titel als „nicht bei deinen Diensten“ stehen. */
internal fun Title.without(hidden: Set<Service>): Title = if (hidden.isEmpty()) this else copy(offers = offers - hidden)

/** Für Vorschläge und Listen: nur Titel, die bei den übrigen Diensten laufen. */
internal fun List<Title>?.mine(hidden: Set<Service>): List<Title>? = this?.map { it.without(hidden) }?.filter { it.offers.isNotEmpty() }

/** Die nächste Folge hinter der zuletzt abgehakten. Ohne Stand ist es Staffel 1, Folge 1. */
internal fun upcoming(last: Episode?): Episode = last?.let { Episode(it.season, it.number + 1) } ?: Episode(1, 1)

/** Erste Folge der nächsten Staffel. */
internal fun nextSeason(last: Episode?): Episode = last?.let { Episode(it.season + 1, 1) } ?: Episode(1, 1)

internal fun parseEpisode(text: String): Episode? {
    val (season, number) = text.split(':').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return null
    return Episode(season, number)
}

/** Bei Serien: bis zu welcher Folge man von Hand gekommen ist. Unabhängig vom Dienst und ohne Netz. */
class Progress(app: Context) {
    private val prefs = app.getSharedPreferences("folgen", Context.MODE_PRIVATE)
    private val live = MutableStateFlow<Map<String, Episode>>(prefs.all.mapNotNull { (id, text) -> (text as? String)?.let(::parseEpisode)?.let { id to it } }.toMap())
    val ui: StateFlow<Map<String, Episode>> = live.asStateFlow()

    fun check(title: Title) = set(title.id, upcoming(live.value[title.id]))
    fun nextSeason(title: Title) = set(title.id, nextSeason(live.value[title.id]))
    fun reset(title: Title) = set(title.id, null)

    private fun set(id: String, episode: Episode?) {
        prefs.edit { if (episode == null) remove(id) else putString(id, "${episode.season}:${episode.number}") }
        live.update { now -> if (episode == null) now - id else now + (id to episode) }
    }
}

/** Bei Serien: bis wohin man geschaut hat. Abhaken zählt weiter, eine neue Staffel beginnt mit Folge 1. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EpisodeRow(title: Title) {
    val progress = (LocalContext.current.applicationContext as StreamingApp).progress
    val now by progress.ui.collectAsStateWithLifecycle()
    val last = now[title.id]
    val newest = title.episode
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            when {
                last == null -> "Noch keine Folge abgehakt"
                newest != null && last >= newest -> "Zuletzt gesehen: $last. Du bist auf dem neuesten Stand."
                else -> "Zuletzt gesehen: $last"
            },
            style = MaterialTheme.typography.bodySmall,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val next = upcoming(last)
            FilledTonalButton({ progress.check(title) }) { Text("Staffel ${next.season}, Folge ${next.number} abhaken") }
            if (last != null) LinkButton("Neue Staffel") { progress.nextSeason(title) }
            if (last != null) LinkButton("Zurücksetzen") { progress.reset(title) }
        }
    }
}

/** Tippen öffnet den Titel, langes Drücken merkt ihn oder hakt ihn ab. [onPick] null: nur das lange Drücken. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Quick(title: Title, modifier: Modifier, onPick: (() -> Unit)?, content: @Composable () -> Unit) {
    val app = LocalContext.current.applicationContext as StreamingApp
    val remembered by app.watchlist.items.collectAsStateWithLifecycle()
    val seen by app.seen.ui.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    Box(modifier.combinedClickable(
        interactionSource = source,
        indication = if (onPick == null) null else LocalIndication.current,
        role = Role.Button,
        onClick = { onPick?.invoke() },
        onLongClickLabel = "Merken oder abhaken",
        onLongClick = { menu = true },
    )) {
        content()
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text(if (remembered.any { it.title.id == title.id }) "Nicht mehr merken" else "Für später merken") }, { app.watchlist.toggle(title); menu = false })
            DropdownMenuItem({ Text(if (seen.has(title)) "Gesehen zurücknehmen" else "Als gesehen abhaken") }, { app.seen.toggle(title); menu = false })
        }
    }
}
