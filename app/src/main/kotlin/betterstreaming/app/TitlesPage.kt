package betterstreaming.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import betterstreaming.core.Service
import betterstreaming.core.Title
import betterstreaming.core.TitleSearch
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Eine Suche über alle Dienste. Antippen öffnet den Titel am gewählten Fernseher. */
@Composable
fun TitlesPage(remote: TvRemote, modifier: Modifier = Modifier, castButton: @Composable () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var titles by remember { mutableStateOf(emptyList<Title>()) }
    var status by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(text) {
        val query = text.trim()
        if (query.length < 2) { titles = emptyList(); status = null; return@LaunchedEffect }
        delay(400)
        status = "Suche läuft"
        try {
            titles = withContext(Dispatchers.IO) { TitleSearch().search(query) }
            status = if (titles.isEmpty()) "Bei deinen Diensten nicht gefunden" else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            titles = emptyList()
            status = "Suche nicht erreichbar"
        }
    }
    LazyColumn(modifier, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) { OutlinedTextField(
                text, { text = it }, Modifier.weight(1f), singleLine = true, label = { Text("Film oder Serie") },
                leadingIcon = { Icon(Icons.Default.Search, null) }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            )
                castButton()
            }
        }
        status?.let { item { Text(it) } }
        if (text.isBlank()) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("App am Fernseher öffnen", style = MaterialTheme.typography.titleMedium)
                Service.entries.forEach { s ->
                    FilledTonalButton({ remote.open(s, null) }, Modifier.fillMaxWidth().height(56.dp)) { Text(s.label) }
                }
            }
        }
        items(titles) { TitleRow(it, remote) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TitleRow(title: Title, remote: TvRemote) = Row {
    AsyncImage(title.poster, null, Modifier.size(80.dp, 120.dp))
    Spacer(Modifier.width(16.dp))
    Column(Modifier.weight(1f)) {
        Text(title.name, style = MaterialTheme.typography.titleMedium)
        Text(listOfNotNull(if (title.series) "Serie" else "Film", title.year?.toString()).joinToString(", "), style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            title.offers.forEach { (service, url) -> Button({ remote.open(service, url) }) { Text(service.label) } }
        }
    }
}
