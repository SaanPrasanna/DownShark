package downshark.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import downshark.engine.requireSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

class Release(val version: String, val notes: String, val url: String, val size: Long, val sha256: String)

class Updater(private val activity: MainActivity, private val scope: CoroutineScope) {
    private val app = activity.app
    private val folder = File(activity.cacheDir, "update")
    private val current = activity.packageManager.getPackageInfo(activity.packageName, 0).versionName.orEmpty()
    private var job: Job? = null
    private var ready: File? = null
    var release by mutableStateOf<Release?>(null)
    var progress by mutableStateOf<Float?>(null)
    var checking by mutableStateOf(false)
        private set

    fun checkDaily() {
        val now = System.currentTimeMillis()
        if (!app.settings.autoUpdate || now - app.settings.prefs.getLong(CHECKED, 0) in 0..DAY) return
        check(quiet = true)
    }

    fun check(quiet: Boolean = false) {
        if (checking) return
        checking = true
        scope.launch {
            try {
                val found = withContext(Dispatchers.IO) { latest() }
                app.settings.prefs.edit().putLong(CHECKED, System.currentTimeMillis()).apply()
                if (found != null && newer(found.version, current)) release = found
                else if (!quiet) activity.toast("You have the newest version")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!quiet) activity.toast("Could not check for updates: ${e.message}")
            } finally { checking = false }
        }
    }

    private suspend fun latest(): Release? {
        val json = JSONObject(app.http.text(API, PLAIN + ("Accept" to "application/vnd.github+json"), API).second)
        val assets = json.getJSONArray("assets")
        val files = (0 until assets.length()).map(assets::getJSONObject).filter { it.getString("name").endsWith(".apk") }
        val file = Build.SUPPORTED_ABIS.firstNotNullOfOrNull { abi -> files.firstOrNull { it.getString("name").endsWith("-$abi.apk") } }
            ?: files.firstOrNull { it.getString("name").endsWith("-universal.apk") } ?: return null
        val digest = file.optString("digest").removePrefix("sha256:")
        val url = file.getString("browser_download_url")
        if (digest.length != 64 || !url.startsWith("https://github.com/$REPOSITORY/")) throw IOException("The release is incomplete")
        return Release(json.getString("tag_name").removePrefix("v"), json.optString("body").replace("**", "").replace(Regex("(?m)^#+ "), "").trim(), url, file.getLong("size"), digest)
    }

    fun start() {
        val wanted = release ?: return
        if (progress != null) return
        ready?.takeIf { it.exists() }?.let { install(it); return }
        progress = 0f
        job = scope.launch {
            try {
                val file = withContext(Dispatchers.IO) { download(wanted) }
                ready = file
                install(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                activity.toast("The update failed: ${e.message}")
            } finally { progress = null }
        }
    }

    fun close() { job?.cancel(); progress = null; release = null }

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
            if (!activity.packageManager.canRequestPackageInstalls()) {
                activity.toast("Allow DownShark to install apps, then tap Update again")
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
                return
            }
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
            activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: ActivityNotFoundException) { activity.toast("This phone cannot open the installer") }
    }

    companion object {
        const val REPOSITORY = "SaanPrasanna/DownShark"
        private const val API = "https://api.github.com/repos/$REPOSITORY/releases/latest"
        private const val CHECKED = "updateChecked"
        private const val DAY = 24 * 60 * 60 * 1000L
        private val PLAIN = mapOf("Cookie" to "", "Authorization" to "", "User-Agent" to "DownShark")

        fun newer(a: String, b: String): Boolean {
            fun parts(v: String) = v.split('.').map { p -> p.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val x = parts(a); val y = parts(b)
            for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
            return false
        }
    }
}

@Composable
fun UpdateDialog(updater: Updater) {
    val release = updater.release ?: return
    val progress = updater.progress
    AlertDialog({ if (progress == null) updater.close() },
        { TextButton({ updater.start() }, enabled = progress == null) { Text("Update") } },
        dismissButton = { TextButton({ updater.close() }) { Text(if (progress == null) "Later" else "Cancel") } },
        title = { Text("Version ${release.version} is available") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (progress != null) LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) { androidx.compose.material3.Text(release.notes) }
            }
        })
}
