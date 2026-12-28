package downshark.app

import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Share
import androidx.compose.ui.graphics.Color
import android.view.ViewGroup
import kotlin.math.roundToInt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import downshark.engine.*

fun bytes(n: Long): String = when {
    n < 0 -> "Unknown size"
    n < 1024 -> "$n B"
    n < 1 shl 20 -> "%.0f KB".format(n / 1024.0)
    n < 1L shl 30 -> "%.1f MB".format(n / 1048576.0)
    else -> "%.2f GB".format(n / 1073741824.0)
}

private fun time(s: Long) = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)

@Composable
fun DownloadDialog(activity: BrowserActivity, found: Found, defaults: Options, onCancel: () -> Unit, onDone: (NewDownload, Boolean) -> Unit) {
    if (found.problem.isNotEmpty()) {
        AlertDialog(onCancel, { TextButton(onCancel) { Text("OK") } }, title = { Text("Cannot download") }, text = { Text(found.problem) })
        return
    }
    val manifest by produceState(found.manifest) { value = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { activity.sizer.measured(found).manifest } }.getOrNull() ?: found.manifest }
    val videos = manifest?.videos.orEmpty().sortedWith(compareByDescending<Track> { it.height }.thenByDescending { it.bandwidth })
    val audios = found.manifest?.audios.orEmpty()
    val dot = found.fileName.lastIndexOf('.').takeIf { it > 0 && found.fileName.length - it <= 8 } ?: found.fileName.length
    var base by remember { mutableStateOf(found.fileName.take(dot)) }
    var extension by remember { mutableStateOf(found.fileName.drop(dot + 1)) }
    val typed = extension.trim().trim('.')
    val name = if (typed.isEmpty()) base else "$base.$typed"
    var folder by remember { mutableStateOf("") }
    val main = activity as? MainActivity
    val place by produceState("", folder) { value = if (main == null) "" else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { main.app.storage.label(folder.ifEmpty { main.app.settings.folder }) } }
    var agent by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var video by remember { mutableStateOf(videos.firstOrNull()?.id.orEmpty()) }
    var audio by remember { mutableStateOf("") }
    var audioOnly by remember { mutableStateOf(false) }
    var connections by remember { mutableFloatStateOf(defaults.connections.toFloat()) }
    var wifi by remember { mutableStateOf(defaults.wifiOnly) }
    val subtitles = remember { mutableStateListOf<Subtitle>() }
    var more by remember { mutableStateOf(false) }
    var limit by remember { mutableStateOf("") }
    var delay by remember { mutableStateOf("") }
    var checksum by remember { mutableStateOf("") }
    var mirrors by remember { mutableStateOf("") }
    var headers by remember { mutableStateOf("") }
    var priority by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(false) }
    val expected = manifest?.expected(video, audio, audioOnly) ?: 0
    fun finish(start: Boolean) {
        val extra = headers.lines().filter { ':' in it }.associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
        val signIn = if (user.isBlank()) emptyMap() else mapOf("Authorization" to okhttp3.Credentials.basic(user, password))
        onDone(NewDownload(
            found.url, name, found.kind, found.headers + (if (agent.isEmpty()) emptyMap() else mapOf("User-Agent" to agent)) + signIn + extra, found.pageUrl, video, audio,
            defaults.copy(
                connections = connections.roundToInt(), speedLimit = (limit.toLongOrNull() ?: 0) * 1024, wifiOnly = wifi,
                startAt = delay.toLongOrNull()?.takeIf { it > 0 }?.let { System.currentTimeMillis() + it * 60_000 } ?: 0,
                priority = if (priority) 1 else 0, checksum = checksum.trim(), audioOnly = audioOnly, ignoreHold = now,
                extension = typed.takeIf { it != found.fileName.drop(dot + 1) }.orEmpty(),
                mirrors = mirrors.lines().map { it.trim() }.filter { it.startsWith("http") },
            ),
            folder = folder, subtitles = subtitles.toList(), expected = expected,
        ), start)
    }
    androidx.compose.ui.window.Dialog(onCancel, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.safeDrawingPadding().fillMaxWidth(0.96f).widthIn(max = 640.dp), shape = MaterialTheme.shapes.medium) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (found.kind == Kind.FILE) "Download file" else "Download stream", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton({ activity.copy(found.url); activity.toast("Download link copied") }) { Icon(Icons.Default.ContentCopy, t("Copy download link")) }
                    IconButton({ activity.shareText(found.url) }) { Icon(Icons.Default.Share, t("Share link")) }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.Text(found.url, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(base, { base = it }, Modifier.weight(1f), label = { Text("File name") }, maxLines = 3)
                        ExtensionField(extension, found) { extension = it }
                    }
                    if (found.kind == Kind.FILE) Text("${t("Size")}: ${bytes(found.size)}") else if (expected > 0) Text("${t("Size")}: ≈ ${bytes(expected)}")
                    if (main != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text("Download location", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary); androidx.compose.material3.Text(place) }
                        IconButton({ main.chooseFolder { folder = it } }) { Icon(Icons.Default.FolderOpen, t("Choose folder")) }
                    }
                    if (videos.size > 1 && !audioOnly) Choice("Quality", videos.map { it.id to it.label.ifEmpty { "${it.bandwidth / 1000} kbps" } + (manifest?.expected(it.id, audio) ?: 0).let { n -> if (n > 0) "  ·  ≈ ${bytes(n)}" else if (it.bandwidth > 0 && it.label.isNotEmpty()) "  ·  ${it.bandwidth / 1000} kbps" else "" } }, video) { video = it }
                    if (audios.size > 1) Choice("Audio track", listOf("" to "Automatic") + audios.map { it.id to it.label.ifEmpty { "${it.bandwidth / 1000} kbps" } }, audio) { audio = it }
                    if (found.kind != Kind.FILE || Category.of(name) == Category.VIDEO) Check("Sound only", audioOnly) { audioOnly = it }
                    if (found.subtitles.isNotEmpty()) {
                        Text("Subtitles (saved as .srt)")
                        found.subtitles.take(40).forEach { s -> Check(s.label.ifEmpty { "Subtitles" }, s in subtitles) { if (it) subtitles += s else subtitles -= s } }
                    }
                    Check("Wi-Fi only", wifi) { wifi = it }
                    Check("Advanced options", more) { more = it }
                    if (more) {
                        HorizontalDivider(color = Color(0xFFFFD54F))
                        Text("Number of parts: ${connections.roundToInt()}")
                        Slider(connections, { connections = it }, valueRange = 1f..32f, steps = 30)
                        Number("Speed limit (KB/s, empty = none)", limit) { limit = it }
                        Number("Start after (minutes)", delay) { delay = it }
                        Check("Start before other downloads", priority) { priority = it }
                        Check("Ignore the daily schedule and battery rules", now) { now = it }
                        Choice("User agent", listOf("" to "Same as the browser", DESKTOP to "Desktop Chrome", IPHONE to "iPhone Safari"), agent) { agent = it }
                        OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text("User name") }, singleLine = true)
                        PasswordField(password) { password = it }
                        if (found.kind == Kind.FILE) {
                            OutlinedTextField(checksum, { checksum = it }, Modifier.fillMaxWidth(), label = { Text("Checksum (MD5, SHA-1, SHA-256)") })
                            OutlinedTextField(mirrors, { mirrors = it }, Modifier.fillMaxWidth(), label = { Text("Mirror links, one per line") })
                        }
                        OutlinedTextField(headers, { headers = it }, Modifier.fillMaxWidth(), label = { Text("Extra headers, Name: value") })
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.End) {
                    TextButton(onCancel) { Text("Cancel") }
                    if (activity.canAdd) TextButton({ finish(false) }, enabled = base.isNotBlank()) { Text("Add") }
                    Button({ finish(true) }, enabled = base.isNotBlank()) { Text("Start") }
                }
            }
        }
    }
}

private val VIDEO_TYPES = listOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "ts")
private val AUDIO_TYPES = listOf("m4a", "mp3", "aac", "ogg", "opus", "wav", "flac")
private val OTHER_TYPES = listOf("zip", "rar", "7z", "pdf", "apk", "txt", "jpg", "png")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExtensionField(value: String, found: Found, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val options = remember(found) {
        val own = found.fileName.substringAfterLast('.', "").takeIf { it.length in 1..7 }
        val media = when { found.kind != Kind.FILE || Category.of(found.fileName) == Category.VIDEO -> VIDEO_TYPES + AUDIO_TYPES; Category.of(found.fileName) == Category.MUSIC -> AUDIO_TYPES + VIDEO_TYPES; else -> OTHER_TYPES + VIDEO_TYPES + AUDIO_TYPES }
        (listOfNotNull(own) + media).distinct()
    }
    ExposedDropdownMenuBox(open, { open = it }, Modifier.width(124.dp)) {
        OutlinedTextField(value, { onChange(it.trim()) }, Modifier.menuAnchor(MenuAnchorType.PrimaryEditable), label = { Text("Extension") }, singleLine = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open, Modifier.menuAnchor(MenuAnchorType.SecondaryEditable)) },
            keyboardOptions = KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.None, autoCorrectEnabled = false))
        ExposedDropdownMenu(open, { open = false }) { options.forEach { o -> DropdownMenuItem({ androidx.compose.material3.Text(o) }, { onChange(o); open = false }) } }
    }
}

private const val DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
private const val IPHONE = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Mobile/15E148 Safari/604.1"

@Composable
fun Check(label: String, value: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) { Checkbox(value, null); Spacer(Modifier.width(12.dp)); Text(label) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Choice(label: String, options: List<Pair<String, String>>, value: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { open = it }) {
        OutlinedTextField(t(options.firstOrNull { it.first == value }?.second.orEmpty()), {}, Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable), readOnly = true, label = { Text(label) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) })
        ExposedDropdownMenu(open, { open = false }) { options.forEach { (id, text) -> DropdownMenuItem({ Text(text) }, { onChange(id); open = false }) } }
    }
}

@Composable
fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }, verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(value, onChange) }

@Composable
fun Number(label: String, value: String, onChange: (String) -> Unit) =
    OutlinedTextField(value, { onChange(it.filter(Char::isDigit).take(7)) }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))

