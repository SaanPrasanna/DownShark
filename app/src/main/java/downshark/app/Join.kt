package downshark.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import downshark.engine.Kind
import downshark.engine.Media
import downshark.engine.NewDownload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class JoinRequest(val video: String = "", val sound: String = "", val name: String = "", val page: String = "", val headers: Map<String, String> = emptyMap())

@Composable
fun JoinDialog(activity: BrowserActivity, request: JoinRequest, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var video by remember { mutableStateOf(request.video) }
    var sound by remember { mutableStateOf(request.sound) }
    var name by remember { mutableStateOf(request.name.substringBeforeLast('.', request.name)) }
    var problem by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun link(text: String) = text.trim().let { it.startsWith("http://") || it.startsWith("https://") }
    AlertDialog({ if (!busy) close() }, {
        Button({
            busy = true; problem = ""
            scope.launch {
                val look = activity.sizer.apply { if (userAgent.isEmpty()) userAgent = android.webkit.WebSettings.getDefaultUserAgent(activity) }
                suspend fun read(url: String) = withContext(Dispatchers.IO) { runCatching { look.inspect(url, request.headers, request.page, any = true) } }
                val a = read(video.trim()); val b = read(sound.trim())
                busy = false
                val first = a.getOrNull(); val second = b.getOrNull()
                when {
                    first == null -> problem = if (a.isSuccess) "The video link opens a web page, not a file" else "The video link does not work: ${a.exceptionOrNull()?.message}"
                    second == null -> problem = if (b.isSuccess) "The sound link opens a web page, not a file" else "The sound link does not work: ${b.exceptionOrNull()?.message}"
                    first.problem.isNotEmpty() || second.problem.isNotEmpty() -> problem = first.problem.ifEmpty { second.problem }
                    else -> {
                        close()
                        activity.onStartDownload(NewDownload(first.url, Media.safeName(name.ifBlank { first.fileName.substringBeforeLast('.') }) + ".mp4", Kind.PAIR, first.headers, request.page, audioTrack = second.url,
                            options = activity.app.settings.defaults(), expected = if (first.size > 0 && second.size > 0) first.size + second.size else 0))
                    }
                }
            }
        }, enabled = !busy && link(video) && link(sound)) { Text(if (busy) "Checking" else "Start") }
    }, dismissButton = { TextButton(close, enabled = !busy) { Text("Cancel") } }, title = { Text("Join video and sound") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("For sites that keep the picture and the sound in two files. You get one video.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(video, { video = it }, label = { Text("Video link") }, maxLines = 3)
            OutlinedTextField(sound, { sound = it }, label = { Text("Sound link") }, maxLines = 3)
            OutlinedTextField(name, { name = it }, label = { Text("File name") }, singleLine = true)
            if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
        }
    })
}
