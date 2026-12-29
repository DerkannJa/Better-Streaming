package betterstreaming.app

import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.*
import org.json.JSONObject

data class LauncherUi(val tv: Tv, val version: String, val url: String, val text: String = "Projectivy $version für ${tv.title}", val busy: Boolean = false)

/** Hält den Launcher Projectivy am Fire TV aktuell, wenn er dort installiert ist. Android nimmt nur Pakete mit derselben Signatur an, die Einstellungen bleiben. */
class Projectivy(
    private val app: Context, private val remote: TvRemote,
    private val latest: () -> Pair<String, String>? = { read(load(LATEST).decodeToString()) },
    private val installed: (Tv) -> String? = { tv -> remote.fireTv(tv) { shell -> VERSION.find(shell("dumpsys package $PACKAGE | grep versionName="))?.groupValues?.get(1) } },
    private val put: (Tv, String) -> Unit = { tv, url -> put(app, remote, tv, url) },
) {
    private val prefs = app.getSharedPreferences("projectivy", Context.MODE_PRIVATE)
    private val live = MutableStateFlow<LauncherUi?>(null)
    val ui: StateFlow<LauncherUi?> = live.asStateFlow()

    fun check(tv: Tv) { if (live.value == null && remote.trusts(tv) && System.currentTimeMillis() - prefs.getLong(tv.key, 0) > TimeUnit.HOURS.toMillis(12)) thread(isDaemon = true) { look(tv) } }

    internal fun look(tv: Tv) {
        try {
            val here = installed(tv)
            val new = if (here == null) null else latest() ?: return
            if (new != null && newer(new.first, here!!)) live.value = LauncherUi(tv, new.first, new.second)
            else prefs.edit().putLong(tv.key, System.currentTimeMillis()).apply()
        } catch (e: Exception) { Log.i(TAG, "Projectivy: $e") }
    }

    fun start() { val ui = live.value?.takeIf { !it.busy } ?: return; live.value = ui.copy(text = "Projectivy ${ui.version} wird installiert", busy = true); thread(isDaemon = true) { install(ui) } }

    internal fun install(ui: LauncherUi) {
        try {
            put(ui.tv, ui.url)
            check(installed(ui.tv) == ui.version) { "Projectivy meldet noch die alte Version" }
            live.value = null
            remote.report("Projectivy ${ui.version} ist auf ${ui.tv.title} installiert")
        } catch (e: Exception) {
            Log.w(TAG, "Projectivy", e)
            val why = e.message.orEmpty()
            live.value = ui.copy(busy = false, text = when {
                "UPDATE_INCOMPATIBLE" in why || "signatures do not match" in why -> "Projectivy stammt dort aus einer anderen Quelle und lässt sich so nicht aktualisieren. Es wurde nichts verändert."
                "INSUFFICIENT_STORAGE" in why -> "Auf ${ui.tv.title} ist zu wenig Speicher frei"
                else -> "Projectivy ließ sich nicht aktualisieren (${why.take(120).ifEmpty { e.javaClass.simpleName }})"
            })
        }
    }

    companion object {
        private const val TAG = "BetterStreaming"
        private const val PACKAGE = "com.spocky.projengmenu"
        private const val LATEST = "https://api.github.com/repos/spocky/miproja1/releases/latest"
        private const val HOME = "https://github.com/spocky/miproja1/releases/download/"
        private val VERSION = Regex("""versionName=(\S+)""")

        /** Version und Adresse der APK. */
        internal fun read(json: String): Pair<String, String>? {
            val release = JSONObject(json); val files = release.getJSONArray("assets")
            val url = (0 until files.length()).map { files.getJSONObject(it).getString("browser_download_url") }.firstOrNull { it.startsWith(HOME) && it.endsWith(".apk") } ?: return null
            return release.getString("tag_name").removePrefix("v") to url
        }

        internal fun newer(new: String, old: String): Boolean {
            fun parts(v: String) = Regex("""\d+""").findAll(v.substringBefore('-')).map { it.value.toInt() }.toList()
            val a = parts(new); val b = parts(old)
            for (i in 0 until maxOf(a.size, b.size)) (a.getOrElse(i) { 0 }).compareTo(b.getOrElse(i) { 0 }).let { if (it != 0) return it > 0 }
            return false
        }

        private fun <T> open(url: String, use: (HttpURLConnection) -> T): T {
            val c = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 30_000; setRequestProperty("User-Agent", "BetterStreaming") }
            try { check(c.responseCode == 200) { "HTTP ${c.responseCode}" }; return use(c) } finally { c.disconnect() }
        }
        private fun load(url: String) = open(url) { it.inputStream.readBytes() }

        private fun put(app: Context, remote: TvRemote, tv: Tv, url: String) {
            val file = File(app.cacheDir, "projectivy.apk")
            try {
                open(url) { c -> file.outputStream().use { c.inputStream.copyTo(it) } }
                check(app.packageManager.getPackageArchiveInfo(file.path, 0)?.packageName == PACKAGE) { "Die Datei ist unvollständig" }
                remote.install(tv, file)
            } finally { file.delete() }
        }
    }
}

@Composable
internal fun LauncherBar(ui: LauncherUi, onInstall: () -> Unit) = Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
    Column {
        if (ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(ui.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (!ui.busy) TextButton(onInstall) { Text("Aktualisieren") }
        }
    }
}
