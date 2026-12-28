package downshark.app

import kotlin.math.roundToInt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import downshark.engine.Category
import downshark.engine.Grabber
import downshark.engine.Links
import downshark.engine.Media
import downshark.engine.PageLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun linkName(l: PageLink): String = if (l.text.isNotEmpty() && Category.of(l.text) != Category.OTHER && Media.host(l.url).let { it.endsWith("google.com") || it.startsWith("mega.") }) l.text else if (l.url.startsWith("magnet:")) Media.safeName(downshark.engine.Torrents.magnetName(l.url)).ifEmpty { "torrent" } else Media.fileName(l.url, "", "")
private fun categoryOf(l: PageLink) = if (l.url.startsWith("magnet:")) Category.OTHER else Category.of(linkName(l))

@Composable
fun LinksDialog(activity: BrowserActivity, links: List<PageLink>, close: () -> Unit) {
    val groups = remember(links) { links.groupBy { categoryOf(it) } }
    var filter by remember(links) { mutableStateOf(if (groups.size > 1) groups.keys.filter { it != Category.OTHER }.toSet() else groups.keys) }
    var search by remember { mutableStateOf("") }
    val shown = links.filter { categoryOf(it) in filter && (search.isBlank() || it.url.contains(search, true) || it.text.contains(search, true)) }
    val picked = remember(links) { mutableStateMapOf<String, Boolean>().apply { links.forEach { if (categoryOf(it) != Category.OTHER || groups.size == 1) put(it.url, true) } } }
    val chosen = shown.filter { picked[it.url] == true }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(12.dp)) {
                Text("${links.size} links", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Filter, for example 1080 or .pdf") })
                Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    groups.entries.sortedBy { it.key }.forEach { (c, l) -> FilterChip(c in filter, { filter = if (c in filter) filter - c else filter + c }, { Text("${c.folder} ${l.size}") }) }
                }
                Row {
                    TextButton({ shown.forEach { picked[it.url] = true } }) { Text("Select all") }
                    TextButton({ shown.forEach { picked.remove(it.url) } }) { Text("Select none") }
                    if (activity is MainActivity) TextButton({ activity.exportLinks(chosen.map { it.url }) }) { Text("Export") }
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(shown, key = { it.url }) { l ->
                        Row(Modifier.fillMaxWidth().clickable { if (picked[l.url] == true) picked.remove(l.url) else picked[l.url] = true }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(picked[l.url] == true, null, Modifier.padding(8.dp))
                            Column {
                                Text(l.text.ifEmpty { if (l.url.startsWith("magnet:")) "Torrent link" else Media.fileName(l.url, "", "") }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(l.url, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                Row {
                    TextButton(close, Modifier.weight(1f)) { Text("Cancel") }
                    Button({ activity.onStartMany(chosen); close() }, Modifier.weight(1f), enabled = chosen.isNotEmpty()) { Text("Download ${chosen.size}") }
                }
            }
        }
    }
}

@Composable
fun BatchDialog(activity: MainActivity, close: () -> Unit) {
    var pattern by remember { mutableStateOf("") }
    val result = remember(pattern) { if (pattern.isBlank()) null else runCatching { Links.expand(pattern) } }
    val list = result?.getOrNull()
    AlertDialog(close, { TextButton({ activity.links = list!!.map { PageLink(it, "", "") }; close() }, enabled = list != null) { Text("Show links") } }, dismissButton = { TextButton(close) { Text("Cancel") } }, title = { Text("Batch download") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Put a range in brackets where the link changes:\nhttps://site.com/photo[001-120].jpg\nLetters [a-f] and steps [0-100:5] work too.")
            OutlinedTextField(pattern, { pattern = it }, label = { Text("Link pattern") })
            result?.exceptionOrNull()?.let { Text(it.message ?: "Check the pattern", color = MaterialTheme.colorScheme.error) }
            if (list != null) Text("${list.size} links, from\n${list.first()}\nto\n${list.last()}", style = MaterialTheme.typography.bodySmall)
        }
    })
}

@Composable
fun GrabDialog(activity: MainActivity, url: String, close: () -> Unit) {
    var depth by remember { mutableFloatStateOf(0f) }
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(Grabber.Progress(0, 0, 0)) }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        try {
            val agent = activity.tabs.current?.sniffer?.userAgent.orEmpty()
            val found = withContext(Dispatchers.IO) { Grabber(activity.app.http).run(url, mapOf("User-Agent" to agent), depth.roundToInt()) { progress = it } }
            if (found.isEmpty()) activity.toast("No links found") else activity.links = found
            close()
        } catch (e: CancellationException) { throw e } catch (e: Exception) { activity.toast(e.message ?: "Could not read the page"); running = false }
    }
    AlertDialog(close, { TextButton({ running = true }, enabled = !running) { Text("Start") } }, dismissButton = { TextButton(close) { Text("Cancel") } }, title = { Text("Grab links from site") }, text = {
        Column {
            Text(url, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            if (running) { Spacer(Modifier.height(12.dp)); LinearProgressIndicator(Modifier.fillMaxWidth()); Text("${progress.pages} pages read, ${progress.links} links found") }
            else {
                Text(if (depth.roundToInt() == 0) "This page only" else "This page and links up to ${depth.roundToInt()} level(s) deep on the same site", Modifier.padding(top = 12.dp))
                Slider(depth, { depth = it }, valueRange = 0f..3f, steps = 2)
                Text("Reads at most 200 pages. Links created by scripts are not seen here; use \"Links on this page\" for those.", style = MaterialTheme.typography.bodySmall)
            }
        }
    })
}

@Composable
fun PasswordField(value: String, onChange: (String) -> Unit) = OutlinedTextField(value, onChange, label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
