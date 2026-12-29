package downshark.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import downshark.engine.requireSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

class Release(val version: String, val notes: String, val url: String, val size: Long, val sha256: String) {
    val changes = notes.lines().map(String::trim).filter { it.startsWith("- ") }.map { it.drop(2).replace("**", "") }
    val highlights: String get() {
        val heads = notes.lines().mapNotNull { Regex("^\\s*- \\*\\*(.+?)\\*\\*").find(it)?.groupValues?.get(1)?.trimEnd('.') }
        return (heads.take(3) + if (heads.size > 3) listOf(t("and more")) else emptyList()).joinToString(" • ")
    }
}

class Updater(private val activity: MainActivity, private val scope: CoroutineScope) {
    private val app = activity.app
    private val folder = File(activity.cacheDir, "update")
    val current = activity.packageManager.getPackageInfo(activity.packageName, 0).versionName.orEmpty()
    private var checkedAt = 0L
    private var offered = ""
    var release by mutableStateOf<Release?>(null)
        private set
    var progress by mutableStateOf<Float?>(null)
        private set
    var ready by mutableStateOf<File?>(null)
        private set
    var needsPermission by mutableStateOf(false)
        private set
    var problem by mutableStateOf("")
        private set
    var checking by mutableStateOf(false)
        private set
    var open by mutableStateOf(false)
        private set
    var asked by mutableStateOf(false)
        private set

    fun checkQuietly() {
        if (!app.settings.autoUpdate || checkedAt != 0L && SystemClock.elapsedRealtime() - checkedAt < PAUSE) return
        check(byHand = false)
    }

    fun check(byHand: Boolean = true) {
        if (checking) return
        if (progress != null) { if (byHand) show(true); return }
        checking = true
        scope.launch {
            try {
                val found = withContext(Dispatchers.IO) { latest() }?.takeIf { newer(it.version, current) }
                checkedAt = SystemClock.elapsedRealtime()
                if (found?.version != release?.version) { release = found; ready = null; needsPermission = false; problem = "" }
                if (byHand) show(true)
                else if (found != null && offered != found.version && !putOff(found.version)) show(false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (byHand) activity.toast("Could not check for updates: ${e.message}")
            } finally { checking = false }
        }
    }

    private fun show(byHand: Boolean) { asked = byHand; open = true; offered = release?.version.orEmpty() }

    fun close() { open = false }

    fun later() {
        release?.let { app.settings.prefs.edit().putString(LATER, "${it.version}|${System.currentTimeMillis()}").apply() }
        close()
    }

    private fun putOff(version: String): Boolean {
        val saved = app.settings.prefs.getString(LATER, "").orEmpty().split('|')
        return saved[0] == version && System.currentTimeMillis() - (saved.getOrNull(1)?.toLongOrNull() ?: 0) in 0 until DAY
    }

    fun returned() { if (needsPermission && activity.packageManager.canRequestPackageInstalls()) start() }

    private suspend fun latest(): Release? {
        val json = JSONObject(app.http.text(API, PLAIN + ("Accept" to "application/vnd.github+json"), API).second)
        val assets = json.getJSONArray("assets")
        val files = (0 until assets.length()).map(assets::getJSONObject).filter { it.getString("name").endsWith(".apk") }
        val file = Build.SUPPORTED_ABIS.firstNotNullOfOrNull { abi -> files.firstOrNull { it.getString("name").endsWith("-$abi.apk") } }
            ?: files.firstOrNull { it.getString("name").endsWith("-universal.apk") } ?: return null
        val digest = file.optString("digest").removePrefix("sha256:")
        val url = file.getString("browser_download_url")
        if (digest.length != 64 || !url.startsWith("https://github.com/$REPOSITORY/")) throw IOException("The release is incomplete")
        return Release(json.getString("tag_name").removePrefix("v"), json.optString("body").trim(), url, file.getLong("size"), digest)
    }

    fun start() {
        val wanted = release ?: return
        if (progress != null) return
        problem = ""
        ready?.takeIf { it.exists() }?.let { install(it); return }
        progress = 0f
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) { download(wanted) }
                ready = file
                install(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = "The update failed: ${e.message}"
            } finally { progress = null }
        }
    }

    private suspend fun download(wanted: Release): File {
        folder.deleteRecursively(); folder.mkdirs()
        val file = File(folder, "DownShark-${wanted.version.filter { it.isDigit() || it == '.' }}.apk")
        val hash = MessageDigest.getInstance("SHA-256")
        app.http.execute(app.http.request(wanted.url, PLAIN, wanted.url)) { r ->
            r.requireSuccess()
            val input = r.body!!.byteStream(); val buffer = ByteArray(1 shl 16); var total = 0L
            file.outputStream().use { out ->
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > wanted.size) throw IOException("The file is damaged")
                    hash.update(buffer, 0, n); out.write(buffer, 0, n)
                    val part = total.toFloat() / wanted.size
                    withContext(Dispatchers.Main) { progress = part }
                }
            }
        }
        val info = activity.packageManager.getPackageArchiveInfo(file.path, 0)
        if (hash.digest().joinToString("") { "%02x".format(it) } != wanted.sha256.lowercase() || info?.packageName != activity.packageName) { file.delete(); throw IOException("The file is damaged") }
        return file
    }

    private fun install(file: File) {
        try {
            needsPermission = !activity.packageManager.canRequestPackageInstalls()
            if (needsPermission) {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
                return
            }
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
            activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: ActivityNotFoundException) { problem = "This phone cannot open the installer" }
    }

    companion object {
        const val REPOSITORY = "SaanPrasanna/DownShark"
        private const val API = "https://api.github.com/repos/$REPOSITORY/releases/latest"
        private const val LATER = "updateLater"
        private const val DAY = 24 * 60 * 60 * 1000L
        private const val PAUSE = 5 * 60 * 1000L
        const val EVERY = 30 * 60 * 1000L
        private val PLAIN = mapOf("Cookie" to "", "Authorization" to "", "User-Agent" to "DownShark")

        fun newer(a: String, b: String): Boolean {
            fun parts(v: String) = v.split('.').map { p -> p.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val x = parts(a); val y = parts(b)
            for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
            return false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateSheet(updater: Updater, busy: Boolean) {
    if (!updater.open || busy && !updater.asked) return
    val colors = MaterialTheme.colorScheme
    val release = updater.release
    var notes by remember(release) { mutableStateOf(false) }
    ModalBottomSheet({ updater.close() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 18.dp).animateContentSize(Motion.medium())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t(if (release == null) "Up to date" else "Update available").uppercase(), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp))
                    Text(if (release == null) "You have the newest version" else "DownShark ${release.version} is ready", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold))
                }
                FilledTonalIconButton({ updater.close() }, Modifier.padding(start = 12.dp).size(48.dp), colors = IconButtonDefaults.filledTonalIconButtonColors(colors.surfaceContainerHighest, colors.onSurface)) { Icon(Icons.Default.Close, t("Close")) }
            }
            Spacer(Modifier.height(14.dp))
            if (release == null) {
                Text("DownShark ${updater.current} is the latest. New versions show here as soon as they are out.", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                return@Column
            }
            Text("Update when it suits you. Your downloads, bookmarks and settings stay as they are.", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
            if (release.highlights.isNotEmpty()) {
                Text("In ${release.version}", Modifier.padding(top = 20.dp, bottom = 3.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                androidx.compose.material3.Text(release.highlights, style = MaterialTheme.typography.bodyLarge)
            }
            if (updater.problem.isNotEmpty()) Text(updater.problem, Modifier.padding(top = 12.dp), color = colors.error, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
            Spacer(Modifier.height(22.dp))
            val progress = updater.progress
            val size = bytes(release.size)
            val (title, line) = when {
                progress != null -> "Downloading" to "${(progress * 100).toInt()}% of $size"
                updater.needsPermission -> "Allow installing" to "Turn on Allow from this source, then come back"
                updater.ready != null -> "Install now" to "Opens Android's installer to finish"
                else -> "Update now" to "Downloads $size, then Android asks to install"
            }
            Option(Icons.Default.SystemUpdateAlt, title, line, progress) { updater.start() }
            Spacer(Modifier.height(12.dp))
            Option(Icons.Outlined.Info, "What's new", "Everything that changed in this version") { notes = !notes }
            if (notes) Column(Modifier.padding(start = 6.dp, end = 6.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                release.changes.forEach { androidx.compose.material3.Text("•  $it", style = MaterialTheme.typography.bodyMedium) }
            }
            Spacer(Modifier.height(12.dp))
            Option(Icons.Default.Schedule, "Later") { updater.later() }
        }
    }
}

@Composable
private fun Option(icon: ImageVector, title: String, line: String = "", progress: Float? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    Surface(onClick, Modifier.fillMaxWidth().shrinkOn(source), enabled = progress == null, shape = RoundedCornerShape(24.dp), color = Color.Transparent, border = BorderStroke(1.2.dp, colors.outline.copy(alpha = 0.5f)), interactionSource = source) {
        Box {
            if (progress != null) {
                val shown by animateFloatAsState(progress.coerceIn(0f, 1f), Motion.medium(), label = "update")
                Box(Modifier.matchParentSize().drawBehind { drawProgress(size.width * shown, colors.primary) })
            }
            Row(Modifier.padding(horizontal = 22.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(28.dp), tint = colors.onSurface)
                Column(Modifier.weight(1f).padding(horizontal = 18.dp)) {
                    Text(title, color = colors.onSurface, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                    if (line.isNotEmpty()) Text(line, Modifier.padding(top = 2.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
                if (progress != null) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.4.dp)
                else Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(26.dp), tint = colors.primary)
            }
        }
    }
}
