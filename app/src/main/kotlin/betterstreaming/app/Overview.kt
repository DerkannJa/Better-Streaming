package betterstreaming.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Oben auf der Startseite: drei Zahlen zu den Fragen, was man angefangen hat, was von der Merkliste verfügbar ist
 * und wie weit die Anime sind. Nur echte Stände aus der App, nichts geschätzt. Antippen springt zum Abschnitt.
 */
@Composable
internal fun Overview(resume: ResumeList?, anime: AnimeList?, watchlist: Watchlist) {
    val app = LocalContext.current.applicationContext as StreamingApp
    val hidden by app.services.hidden.collectAsStateWithLifecycle()
    val remembered by watchlist.items.collectAsStateWithLifecycle()
    val resumeUi = resume?.ui?.collectAsStateWithLifecycle()?.value
    val animeUi = anime?.ui?.collectAsStateWithLifecycle()?.value
    val sync by app.crunchy.ui.collectAsStateWithLifecycle()

    val today = LocalDate.now()
    val started = resumeUi?.items?.filterKeys { it !in hidden }?.values?.sumOf { it.size }
    val available = remembered.count { it.title.without(hidden).offers.isNotEmpty() }
    val ending = remembered.count { r ->
        val end = r.title.leaves?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        end != null && !end.isBefore(today) && !end.isAfter(today.plusDays(14))
    }
    val open = animeUi?.list?.count { !it.upToDate(today) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tile(
                "Angefangen",
                when {
                    resumeUi == null || resumeUi.linked.isEmpty() -> "–"
                    resumeUi.busy && started == 0 -> "…"
                    else -> started.toString()
                },
                when {
                    resumeUi == null || resumeUi.linked.isEmpty() -> "Noch nicht angemeldet"
                    resumeUi.problem.isNotEmpty() -> "Nicht erreichbar"
                    else -> "Serien und Filme"
                },
                null,
                Modifier.weight(1f),
            )
            Tile(
                "Gemerkt",
                if (remembered.isEmpty()) "0" else available.toString(),
                when {
                    remembered.isEmpty() -> "Noch nichts gemerkt"
                    ending > 0 -> "$ending enden bald"
                    else -> "von ${remembered.size} verfügbar"
                },
                { Folds.wanted = "merken" },
                Modifier.weight(1f),
            )
            Tile(
                "Anime",
                when {
                    animeUi == null || !animeUi.connected -> "–"
                    else -> open.toString()
                },
                when {
                    animeUi == null || !animeUi.connected -> "Nicht verbunden"
                    else -> "nicht aktuell"
                },
                { Folds.wanted = "anime" },
                Modifier.weight(1f),
            )
        }
        val hint = sync.hint()
        when {
            hint != null -> Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            sync.connected && sync.last > 0 -> Text(
                "Abgeglichen am " + Instant.ofEpochMilli(sync.last).atZone(ZoneId.systemDefault()).toLocalDateTime().format(DateTimeFormatter.ofPattern("d.M. HH:mm")),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Tile(label: String, number: String, caption: String, onTap: (() -> Unit)?, modifier: Modifier) {
    val tap = if (onTap == null) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = "$label anzeigen") { onTap() }
    Column(
        modifier.clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer).then(tap).padding(12.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Text(number, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
        Text(caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
