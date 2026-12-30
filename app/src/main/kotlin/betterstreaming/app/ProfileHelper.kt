package betterstreaming.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import betterstreaming.core.Service

/** Was nach einem Folgenstart zu tun ist: Profil antippen und den Link danach noch einmal schicken, weil Crunchyroll ihn bei der Profilwahl vergisst. */
internal class ProfileWait(private val start: Long) {
    enum class Do { NOTHING, TAP, SEND, END }

    private var seen = false
    private var gone = 0L
    private var taps = 0
    private var tapped = 0L
    private var sent = 0
    private var since = start

    /** [choosing]: die Profilauswahl ist zu sehen; null, solange Crunchyroll nicht vorn ist. */
    fun step(now: Long, choosing: Boolean?): Do {
        if (now - start > 60_000) return Do.END
        if (choosing == null) return Do.NOTHING
        if (choosing) {
            seen = true; gone = 0
            if (taps == 3 || taps > 0 && now - tapped < 4_000) return Do.NOTHING
            taps++; tapped = now
            return Do.TAP
        }
        // Keine Auswahl: Das Profil war schon offen, die Folge läuft.
        if (!seen) return if (now - since > 20_000) Do.END else Do.NOTHING
        if (gone == 0L) gone = now
        // Die Startseite braucht einen Moment, sonst geht der Link wieder verloren. Beim zweiten Mal länger.
        if (now - gone < 2_500L * (sent + 1)) return Do.NOTHING
        if (sent == 2) return Do.END
        sent++; seen = false; taps = 0; since = now
        return Do.SEND
    }
}

/** Bedienungshilfe nur für Crunchyroll. Sie schaut ausschließlich kurz nach einem Folgenstart aus dieser App hin. */
class ProfileHelper : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var wait: ProfileWait? = null
    private var url = ""
    private var tries = 0

    override fun onServiceConnected() { live = this }
    override fun onUnbind(intent: Intent?): Boolean { stop(); live = null; return false }
    override fun onDestroy() { stop(); live = null; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit
    override fun onInterrupt() = Unit

    private fun stop() { handler.removeCallbacksAndMessages(null); wait = null }

    private fun watch(url: String) { stop(); this.url = url; tries = 0; wait = ProfileWait(SystemClock.elapsedRealtime()); handler.postDelayed(::look, 700) }

    private fun look() {
        val now = wait ?: return
        val action = runCatching {
            val root = rootInActiveWindow?.takeIf { it.packageName?.contains("crunchyroll") == true }
            val asks = root != null && asks(root)
            val profile = root?.let { profile(it, name(this), asks) }
            now.step(SystemClock.elapsedRealtime(), root?.let { profile != null || asks }).also {
                if (it != ProfileWait.Do.TAP) return@also
                if (profile != null) tap(root, profile, tries++) else Toast.makeText(this, "Profil „${name(this)}“ nicht gefunden, bitte selbst wählen. Die Folge startet danach.", Toast.LENGTH_LONG).show()
            }
        }.onFailure { Log.w("ProfileHelper", "Bildschirm nicht lesbar", it) }.getOrDefault(ProfileWait.Do.NOTHING)
        if (action == ProfileWait.Do.END) return stop()
        if (action == ProfileWait.Do.SEND) PhoneApps.Crunchyroll.resend(this, url)
        handler.postDelayed(::look, 500)
    }

    /** Ob Bild, Name oder beides antippbar ist, verrät Crunchyroll nicht. Deshalb jeder Versuch anders. */
    private fun tap(root: AccessibilityNodeInfo, node: AccessibilityNodeInfo, attempt: Int) {
        val screen = Rect().also(root::getBoundsInScreen)
        val name = Rect().also(node::getBoundsInScreen)
        if (attempt < 2) {
            val spots = all(root).filter { it.isClickable && it.isVisibleToUser }.toList()
            val at = nearest(name, spots.map { Rect().also(it::getBoundsInScreen) }, screen.width())
            if (at >= 0) {
                if (attempt == 0 && spots[at].performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
                return press(Rect().also(spots[at]::getBoundsInScreen).let { it.exactCenterX() to it.exactCenterY() })
            }
        }
        // Das Bild steht über dem Namen.
        press(name.exactCenterX() to if (attempt == 1) name.exactCenterY() else name.exactCenterY() - screen.width() * 0.19f)
    }

    private fun press(at: Pair<Float, Float>) {
        if (at.first <= 0 || at.second <= 0) return
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(at.first, at.second) }, 0, 60)).build(), null, null)
    }

    companion object {
        @Volatile private var live: ProfileHelper? = null
        private val ASKS = Regex("""wer möchte crunchyroll|wer (schaut|guckt|sieht)|who.?s watching|profil (aus)?wählen|(choose|select) (a )?profile""", RegexOption.IGNORE_CASE)
        private fun prefs(context: Context) = context.getSharedPreferences("crunchyweg", Context.MODE_PRIVATE)

        fun name(context: Context) = prefs(context).getString("profil", "").orEmpty()
        fun name(context: Context, name: String) = prefs(context).edit().putString("profil", name.trim()).apply()

        /** Übernimmt nach einem Start das Profil. false: nicht eingerichtet. */
        fun follow(url: String): Boolean = live?.let { it.handler.post { it.watch(url) }; true } ?: false

        /** Warum die eingerichtete Profilwahl gerade nicht hilft; null, wenn sie läuft oder nie eingerichtet wurde. */
        fun problem(context: Context): String? = when {
            live != null || name(context).isBlank() -> null
            on(context) -> "Profilwahl reagiert nicht: Bedienungshilfe einmal aus- und wieder einschalten"
            else -> "Profilwahl ist aus: in der Geräteauswahl bei „Crunchyroll-Profil“ einschalten"
        }

        fun on(context: Context): Boolean {
            val me = ComponentName(context, ProfileHelper::class.java)
            return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().split(':').any { ComponentName.unflattenFromString(it) == me }
        }

        private fun all(root: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
            val open = ArrayDeque(listOf(root)); var left = 1_500
            while (open.isNotEmpty() && left-- > 0) { val node = open.removeFirst(); yield(node); for (i in 0 until node.childCount) node.getChild(i)?.let(open::add) }
        }

        internal fun matches(text: CharSequence?, name: String) = name.isNotBlank() && text?.toString()?.trim().equals(name.trim(), ignoreCase = true)
        internal fun asks(text: CharSequence?) = text != null && text.length < 60 && ASKS.containsMatchIn(text)

        /** Steht die Frage nach dem Profil da, reicht der Name auch als Teil einer Beschreibung wie „Profil Luka“. */
        private fun profile(root: AccessibilityNodeInfo, name: String, asks: Boolean): AccessibilityNodeInfo? {
            val shown = all(root).filter { it.isVisibleToUser }.toList()
            return shown.firstOrNull { matches(it.text, name) || matches(it.contentDescription, name) }
                ?: shown.takeIf { asks }?.firstOrNull { has(it.text, name) || has(it.contentDescription, name) }
        }

        internal fun has(text: CharSequence?, name: String) = name.isNotBlank() && text != null && Regex("(?<![\\p{L}\\d])${Regex.escape(name.trim())}(?![\\p{L}\\d])", RegexOption.IGNORE_CASE).containsMatchIn(text)

        /** Das zum Namen gehörende Bild: die nächste antippbare Fläche in derselben Spalte. Ganze Zeilen zählen nicht. */
        internal fun nearest(name: Rect, spots: List<Rect>, width: Int): Int = spots.indices
            .filter { i -> spots[i].let { !it.isEmpty && it.width() < width * 0.6 && name.centerX() in it.left..it.right } && kotlin.math.abs(spots[i].centerY() - name.centerY()) < width * 0.4 }
            .minByOrNull { kotlin.math.abs(spots[it].centerY() - name.centerY()) } ?: -1
        private fun asks(root: AccessibilityNodeInfo) = all(root).any { it.isVisibleToUser && (asks(it.text) || asks(it.contentDescription)) }
    }
}

/** Einrichtung in der Geräteauswahl. */
@Composable
internal fun ProfileHelperRow() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(ProfileHelper.on(context)) }
    var name by remember { mutableStateOf(ProfileHelper.name(context)) }
    var open by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { on = ProfileHelper.on(context) }
    if (!remember { PhoneApps.installed(context, Service.CRUNCHYROLL) }) return
    Row(Modifier.fillMaxWidth().clickable { open = true }.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (name.isNotBlank()) "Crunchyroll-Profil am Handy: $name" + if (on) "" else " (aus)" else "Crunchyroll-Profil am Handy selbst wählen", Modifier.weight(1f))
        TextButton({ open = true }) { Text(if (on && name.isNotBlank()) "Ändern" else "Einrichten") }
    }
    if (open) ProfileHelperDialog(on, name, { name = it; ProfileHelper.name(context, it) }) { open = false }
}

@Composable
internal fun ProfileHelperDialog(on: Boolean, name: String, onName: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    fun show(action: String, data: Uri? = null) { runCatching { context.startActivity(Intent(action, data).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Crunchyroll-Profil") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Die App tippt nach dem Start einer Folge dein Profil an und öffnet dann die Folge.")
                OutlinedTextField(name, { onName(it.take(40)) }, label = { Text("Profilname wie bei Crunchyroll") }, singleLine = true)
                if (on) Text("Bedienungshilfe ist an. Das schwebende Symbol brauchst du nicht: in der Bedienungshilfe „Verknüpfung“ ausschalten.") else {
                    Text("Dafür braucht sie einmalig die Bedienungshilfe. Sie sieht nur Crunchyroll, keine andere App.")
                    FilledTonalButton({ show(Settings.ACTION_ACCESSIBILITY_SETTINGS) }, Modifier.fillMaxWidth().height(48.dp)) { Text("Bedienungshilfe öffnen") }
                    Text("Dort „Crunchyroll-Profil wählen“ öffnen und den oberen Schalter einschalten. „Verknüpfung“ bleibt aus, das wäre nur ein schwebendes Symbol.")
                    Text("Ist der Schalter gesperrt: in der App-Info oben rechts auf die drei Punkte, „Eingeschränkte Einstellungen zulassen“, dann noch einmal.")
                    TextButton({ show(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")) }) { Text("App-Info öffnen") }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Fertig") } },
    )
}
