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

    override fun onServiceConnected() { live = this }
    override fun onUnbind(intent: Intent?): Boolean { stop(); live = null; return false }
    override fun onDestroy() { stop(); live = null; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit
    override fun onInterrupt() = Unit

    private fun stop() { handler.removeCallbacksAndMessages(null); wait = null }

    private fun watch(url: String) { stop(); this.url = url; wait = ProfileWait(SystemClock.elapsedRealtime()); handler.postDelayed(::look, 700) }

    private fun look() {
        val now = wait ?: return
        val action = runCatching {
            val root = rootInActiveWindow?.takeIf { it.packageName?.contains("crunchyroll") == true }
            val profile = root?.let { profile(it, name(this)) }
            now.step(SystemClock.elapsedRealtime(), root?.let { profile != null || asks(it) }).also { if (it == ProfileWait.Do.TAP) profile?.let(::tap) }
        }.onFailure { Log.w("ProfileHelper", "Bildschirm nicht lesbar", it) }.getOrDefault(ProfileWait.Do.NOTHING)
        if (action == ProfileWait.Do.END) return stop()
        if (action == ProfileWait.Do.SEND) PhoneApps.Crunchyroll.resend(this, url)
        handler.postDelayed(::look, 500)
    }

    private fun tap(node: AccessibilityNodeInfo) {
        if (generateSequence(node) { it.parent }.take(6).firstOrNull { it.isClickable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
        val at = Rect().also(node::getBoundsInScreen)
        if (at.isEmpty) return
        val path = Path().apply { moveTo(at.exactCenterX(), at.exactCenterY()) }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build(), null, null)
    }

    companion object {
        @Volatile private var live: ProfileHelper? = null
        private val ASKS = Regex("""wer (schaut|guckt|sieht)|who.?s watching|profil (aus)?wählen|(choose|select) (a )?profile""", RegexOption.IGNORE_CASE)
        private fun prefs(context: Context) = context.getSharedPreferences("crunchyweg", Context.MODE_PRIVATE)

        fun name(context: Context) = prefs(context).getString("profil", "").orEmpty()
        fun name(context: Context, name: String) = prefs(context).edit().putString("profil", name.trim()).apply()

        /** Übernimmt nach einem Start das Profil. false: nicht eingerichtet. */
        fun follow(url: String): Boolean = live?.let { it.handler.post { it.watch(url) }; true } ?: false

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

        private fun profile(root: AccessibilityNodeInfo, name: String) = all(root).firstOrNull { it.isVisibleToUser && (matches(it.text, name) || matches(it.contentDescription, name)) }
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
        Text(if (on && name.isNotBlank()) "Crunchyroll-Profil am Handy: $name" else "Crunchyroll-Profil am Handy selbst wählen", Modifier.weight(1f))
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
                if (on) Text("Bedienungshilfe ist an.") else {
                    Text("Dafür braucht sie einmalig die Bedienungshilfe. Sie sieht nur Crunchyroll, keine andere App.")
                    FilledTonalButton({ show(Settings.ACTION_ACCESSIBILITY_SETTINGS) }, Modifier.fillMaxWidth().height(48.dp)) { Text("Bedienungshilfe öffnen") }
                    Text("Ist der Schalter gesperrt: in der App-Info oben rechts auf die drei Punkte, „Eingeschränkte Einstellungen zulassen“, dann noch einmal.")
                    TextButton({ show(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")) }) { Text("App-Info öffnen") }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Fertig") } },
    )
}
