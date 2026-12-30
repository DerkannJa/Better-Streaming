package betterstreaming.app

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

/** Seite in der Schnellauswahl des Web-Tabs. */
data class Bookmark(val name: String, val url: String)

/** Beginnt mit den Vorschlägen aus [SITES]; alle lassen sich ändern und löschen. */
class Bookmarks(context: Context) {
    private val prefs = context.getSharedPreferences("seiten", Context.MODE_PRIVATE)
    var all by mutableStateOf(load())
        private set

    fun has(url: String) = all.any { it.url == url }

    /** Ersetzt [old] an seiner Stelle, sonst kommt die Seite ans Ende. Jede Adresse gibt es nur einmal. */
    fun save(old: Bookmark, new: Bookmark) {
        val at = all.indexOfFirst { it.url == old.url }
        val rest = all.filterIndexed { i, mark -> i == at || mark.url != new.url }
        val place = rest.indexOfFirst { it.url == old.url }
        store(if (place < 0) rest + new else rest.toMutableList().also { it[place] = new })
    }

    fun remove(mark: Bookmark) = store(all.filter { it.url != mark.url })

    private fun store(marks: List<Bookmark>) {
        all = marks
        prefs.edit().putString("seiten", JSONArray(marks.map { JSONObject().put("n", it.name).put("u", it.url) }).toString()).apply()
    }

    private fun load(): List<Bookmark> = runCatching {
        JSONArray(prefs.getString("seiten", null)).let { list -> (0 until list.length()).map { list.getJSONObject(it) }.map { Bookmark(it.getString("n"), it.getString("u")) } }
    }.getOrElse { SITES.map { (name, url) -> Bookmark(name, url) } }
}

@Composable
internal fun BookmarkDialog(mark: Bookmark, marks: Bookmarks, onClose: () -> Unit) {
    var name by remember { mutableStateOf(mark.name) }
    var url by remember { mutableStateOf(mark.url) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Seite in der Schnellauswahl") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(url, { url = it }, label = { Text("Adresse") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            }
        },
        confirmButton = { TextButton({ marks.save(mark, Bookmark(name.trim(), address(url))); onClose() }, enabled = name.isNotBlank() && url.isNotBlank()) { Text("Speichern") } },
        dismissButton = {
            Row {
                if (marks.has(mark.url)) TextButton({ marks.remove(mark); onClose() }) { Text("Löschen") }
                TextButton(onClose) { Text("Abbrechen") }
            }
        },
    )
}
