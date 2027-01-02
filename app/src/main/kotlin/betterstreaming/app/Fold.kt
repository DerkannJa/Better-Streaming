package betterstreaming.app

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp

/** Hält einen Listeneintrag am Leben, solange er ein Fenster offen hat; sonst schlösse es sich, sobald er aus dem Bild rutscht. */
@Composable
internal fun Stay(on: Boolean) {
    val place = LocalPinnableContainer.current
    if (on) DisposableEffect(place) { val hold = place?.pin(); onDispose { hold?.release() } }
}

private const val TIME = 220

/** Klappt Abschnitte von außen auf, etwa wenn eine Meldung dorthin führt. */
internal object Folds {
    /** Zusatz einer Meldung: die Abschnitte, um die es geht. */
    const val EXTRA = "abschnitte"
    var changes by mutableIntStateOf(0)
        private set
    /** Der zuletzt verlangte Abschnitt, bis die Seite dorthin gesprungen ist. */
    var wanted by mutableStateOf<String?>(null)

    fun open(context: Context, keys: List<String>) {
        context.getSharedPreferences("sections", Context.MODE_PRIVATE).edit().apply { keys.forEach { putBoolean(it, true) } }.apply()
        changes++
        wanted = keys.firstOrNull()
    }
}

/** Aufklappbarer Abschnitt, mit [fixed] nur eine Karte mit Überschrift. Merkt sich unter [key] dauerhaft, ob er offen ist. [note]: was man zugeklappt wissen sollte. [plain]: ohne Kasten, direkt auf dem Seitengrund. */
@Composable
internal fun Fold(key: String, label: String, note: String? = null, inner: Boolean = false, start: Boolean = false, fixed: Boolean = false, plain: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("sections", Context.MODE_PRIVATE) }
    var open by remember(key, fixed, Folds.changes) { mutableStateOf(fixed || prefs.getBoolean(key, start)) }
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(TIME), label = "Pfeil")
    val body = @Composable {
        Column {
            Row(
                (if (fixed) Modifier.fillMaxWidth().semantics { heading() } else Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open; prefs.edit().putBoolean(key, open).apply() }
                    .semantics { heading(); stateDescription = if (open) "aufgeklappt" else "zugeklappt" })
                    .heightIn(min = if (inner) 48.dp else 56.dp).padding(horizontal = if (inner || plain) 0.dp else 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = if (inner) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium)
                    if (!open) note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                }
                if (!fixed) Icon(Icons.Default.ExpandMore, null, Modifier.rotate(turn))
            }
            AnimatedVisibility(
                open,
                enter = expandVertically(tween(TIME), Alignment.Top) + fadeIn(tween(TIME)),
                exit = shrinkVertically(tween(TIME), Alignment.Top) + fadeOut(tween(TIME / 2)),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = if (inner || plain) 0.dp else 16.dp).padding(bottom = if (inner) 8.dp else 16.dp), Arrangement.spacedBy(8.dp), content = content)
            }
        }
    }
    if (inner || plain) body() else Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, Color.Black.copy(alpha = 0.24f), LocalContentColor.current) { body() }
}
