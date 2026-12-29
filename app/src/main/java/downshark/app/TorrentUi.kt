package downshark.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import downshark.engine.DownloadManager
import downshark.engine.Kind
import downshark.engine.Media
import downshark.engine.NewDownload
import downshark.engine.Snapshot
import downshark.engine.TorrentFile
import downshark.engine.TorrentMeta
import downshark.engine.Torrents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class TorrentRequest(val url: String, val name: String, val page: String, val data: ByteArray? = null, val headers: Map<String, String> = emptyMap())

@Composable
fun TorrentDialog(activity: BrowserActivity, request: TorrentRequest, close: () -> Unit) {
    val app = activity.app
    var meta by remember(request) { mutableStateOf<TorrentMeta?>(null) }
    var problem by remember(request) { mutableStateOf("") }
    var picked by remember(request) { mutableStateOf(emptySet<Int>()) }
    var sequential by remember(request) { mutableStateOf(false) }
    var share by remember(request) { mutableStateOf(app.settings.seedPercent.takeIf { it > 0 }?.toString().orEmpty()) }
    val missing = !app.isPrivate && !app.torrentEngine.ready
    var wanted by remember(request) { mutableStateOf(!missing) }
    LaunchedEffect(request, wanted) {
        if (app.isPrivate || !wanted) return@LaunchedEffect
        android.util.Log.i("DownShark", "Reading torrent for request ${System.identityHashCode(request)}")
        try {
            meta = withContext(Dispatchers.IO) {
                app.torrentEngine.prepare()
                when {
                    request.data != null -> Torrents.parse(request.data)
                    request.url.startsWith("magnet:") -> app.downloads.lookUp(request.url)
                    else -> app.http.execute(app.http.request(request.url, request.headers, request.url)) { r -> Torrents.parse(r.body!!.bytes()) }
                }
            }.also { m -> picked = m.files.map { it.index }.toSet() }
        } catch (e: CancellationException) { throw e } catch (e: UnsatisfiedLinkError) { problem = "Torrents are not supported on this device" } catch (e: Exception) { problem = e.message ?: "The torrent could not be read" }
    }
    val m = meta
    AlertDialog(close, {
        if (missing) Button({ wanted = true }, enabled = !wanted) { Text("Get it") } else Button({
            val file = m?.let { File(activity.cacheDir, "${System.nanoTime()}.torrent").apply { writeBytes(it.data) } }
            activity.onStartDownload(NewDownload(
                request.url.ifEmpty { "torrent:" + (m?.name ?: "") }, Media.safeName(m?.name ?: request.name).ifEmpty { "torrent" }, Kind.TORRENT, request.headers, request.page,
                options = app.settings.defaults().copy(sequential = sequential, seedPercent = share.toIntOrNull() ?: 0),
                autoName = m == null, torrent = file?.path.orEmpty(), torrentFiles = if (m == null || picked.size == m.files.size) emptyList() else picked.sorted(),
            ))
            close()
        }, enabled = problem.isEmpty() && (m == null && request.data == null || picked.isNotEmpty())) { Text("Download") }
    }, dismissButton = { TextButton(close) { Text("Cancel") } }, title = { Text(m?.name ?: request.name.ifEmpty { "Torrent" }, maxLines = 2, overflow = TextOverflow.Ellipsis) }, text = {
        Column {
            when {
                problem.isNotEmpty() -> Text(problem, color = MaterialTheme.colorScheme.error)
                missing -> {
                    Text("Torrents need an extra part of 6 MB. It is downloaded only once.")
                    if (wanted) LinearProgressIndicator({ app.torrentEngine.progress }, Modifier.fillMaxWidth().padding(top = 12.dp))
                }
                m != null -> FileChoice(m.files, picked) { picked = it }
                app.isPrivate -> Text("All files of this torrent will be downloaded.")
                else -> { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Looking for people who share this torrent. You can wait for the file list, or download everything now.", Modifier.padding(top = 8.dp)) }
            }
            if (problem.isEmpty() && !missing) {
                Toggle("Download in order, to watch early", sequential) { sequential = it }
                Number("Share until % uploaded (empty = stop when finished)", share) { share = it }
            }
        }
    })
}

@Composable
private fun FileChoice(files: List<TorrentFile>, picked: Set<Int>, onChange: (Set<Int>) -> Unit) {
    Text("${picked.size} of ${files.size} files  ·  ${bytes(files.filter { it.index in picked }.sumOf { it.size })}")
    if (files.size > 1) Row {
        TextButton({ onChange(files.map { it.index }.toSet()) }) { Text("Select all") }
        TextButton({ onChange(emptySet()) }) { Text("Select none") }
    }
    LazyColumn(Modifier.heightIn(max = 280.dp)) {
        items(files, key = { it.index }) { f ->
            Row(Modifier.fillMaxWidth().clickable { onChange(if (f.index in picked) picked - f.index else picked + f.index) }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(f.index in picked, null, Modifier.padding(6.dp))
                Text(f.path.substringAfter('/'), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(bytes(f.size), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
fun TorrentFilesDialog(manager: DownloadManager, d: Snapshot, close: () -> Unit) {
    var files by remember(d.id) { mutableStateOf<List<TorrentFile>?>(null) }
    var picked by remember(d.id) { mutableStateOf(emptySet<Int>()) }
    var ready by remember(d.id) { mutableStateOf(false) }
    LaunchedEffect(d.id) {
        files = manager.torrentMeta(d.id)?.files
        picked = d.torrentFiles.ifEmpty { files.orEmpty().map { it.index } }.toSet()
        ready = true
    }
    AlertDialog(close, { TextButton({ manager.setTorrentFiles(d.id, if (picked.size == files?.size) emptyList() else picked.sorted()); close() }, enabled = files != null && picked.isNotEmpty()) { Text("Save") } }, dismissButton = { TextButton(close) { Text("Cancel") } }, title = { Text("Choose files") }, text = {
        Column { files?.let { FileChoice(it, picked) { p -> picked = p } } ?: Text(if (ready) "The file list is not known yet." else "Reading") }
    })
}
