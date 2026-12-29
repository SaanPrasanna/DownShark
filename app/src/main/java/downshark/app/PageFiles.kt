package downshark.app

import android.util.Base64
import android.webkit.MimeTypeMap
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import downshark.engine.Media
import downshark.engine.NewDownload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

class PageFiles(private val activity: BrowserActivity, private val scope: CoroutineScope) {
    private class Transfer(val url: String, val page: String) {
        var from: JavaScriptReplyProxy? = null
        var size = 0L
        var done = 0L
        var name = ""
        var file: File? = null
    }

    private val transfers = HashMap<String, Transfer>()
    private val folder = File(activity.cacheDir, "page-files")
    private var namedData: Pair<Int, String>? = null
    private var last = "" to 0L
    private val script by lazy { activity.assets.open("page/files.js").bufferedReader().use { it.readText() }.replace("%NAME%", NAME) }

    fun attach(view: WebView, tab: Tab) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        WebViewCompat.addWebMessageListener(view, NAME, setOf("*")) { _, message, _, _, reply -> runCatching { heard(tab, JSONObject(message.data!!), reply) }.onFailure { android.util.Log.w("DownShark", "Page file", it) } }
        WebViewCompat.addDocumentStartJavaScript(view, script, setOf("*"))
    }

    fun save(url: String, tabs: List<Tab>, page: String) {
        if (url.startsWith("data:")) return saveData(url, page)
        if (transfers.values.any { it.url == url } || last.first == url && System.nanoTime() - last.second < 3_000_000_000) return
        last = url to System.nanoTime()
        val id = UUID.randomUUID().toString()
        transfers[id] = Transfer(url, page)
        val ask = JSONObject().put("id", id).put("find", url).toString()
        tabs.flatMap { it.ports }.forEach { runCatching { it.postMessage(ask) } }
        scope.launch { delay(6000); if (transfers[id]?.from == null && transfers.remove(id) != null) activity.toast("The page no longer has this file. Reload it and try again.") }
    }

    private fun heard(tab: Tab, m: JSONObject, reply: JavaScriptReplyProxy) {
        if (m.has("hello")) { tab.ports += reply; if (tab.ports.size > 60) tab.ports.removeAt(0); return }
        if (m.has("named")) { namedData = m.getInt("length") to m.getString("named"); return }
        if (m.has("save")) { if (transfers.isEmpty()) save(m.getString("save"), listOf(tab), tab.page.ifEmpty { tab.url }); return }
        val id = m.getString("id")
        val t = transfers[id] ?: return
        if (t.from == null) {
            t.from = reply
            t.size = m.getLong("size")
            t.name = named(m.optString("name"), m.optString("type"))
            offer(t.name, t.size, { stop(id) }) { t.file = it; activity.taking = 0f; next(id, t) }
            return
        }
        val file = t.file
        if (t.from !== reply || file == null) return
        if (m.has("failed")) return fail(id)
        if (m.getLong("from") != t.done) return
        val data = m.getString("data")
        scope.launch {
            val written = withContext(Dispatchers.IO) { runCatching { val bytes = Base64.decode(data, Base64.DEFAULT); FileOutputStream(file, true).use { it.write(bytes) }; bytes.size }.getOrDefault(0) }
            if (transfers[id] !== t) return@launch
            t.done += written
            if (written == 0 || t.done > t.size) return@launch fail(id)
            activity.taking = t.done.toFloat() / t.size
            if (t.done < t.size) next(id, t) else { stop(id); hand(t.url, t.name, file, t.page) }
        }
    }

    private fun next(id: String, t: Transfer) {
        val from = t.done
        runCatching { t.from!!.postMessage(JSONObject().put("id", id).put("from", from).put("length", PIECE).toString()) }
        scope.launch { delay(30_000); if (transfers[id] === t && t.done == from) fail(id) }
    }

    private fun stop(id: String) {
        val t = transfers.remove(id) ?: return
        if (transfers.isEmpty()) activity.taking = null
        runCatching { t.from?.postMessage(JSONObject().put("id", id).put("end", true).toString()) }
    }

    private fun fail(id: String) { transfers[id]?.file?.delete(); stop(id); activity.toast("The page stopped giving the file. Try again and keep the page open.") }

    private fun offer(name: String, size: Long, refused: () -> Unit, accepted: (File) -> Unit) {
        if (size <= 0) { refused(); activity.toast("The page gave an empty file"); return }
        folder.mkdirs()
        if (folder.usableSpace < size * 2 + (50L shl 20)) { refused(); activity.toast("Not enough free storage"); return }
        activity.ask(Prompt("Save this file?", "$name\n${bytes(size)}", "Save") { ok -> if (ok) accepted(File.createTempFile("page", null, folder)) else refused() })
    }

    private fun saveData(url: String, page: String) {
        val head = url.substring(5, url.indexOf(',').takeIf { it > 0 } ?: return)
        val name = namedData?.takeIf { it.first == url.length }?.second.orEmpty()
        namedData = null
        scope.launch {
            val data = withContext(Dispatchers.Default) { runCatching {
                val body = url.substring(head.length + 6)
                if (head.endsWith(";base64", true)) Base64.decode(android.net.Uri.decode(body), Base64.DEFAULT) else percent(body)
            }.getOrNull() } ?: return@launch activity.toast("The file could not be read")
            val full = named(name, head.substringBefore(';'))
            offer(full, data.size.toLong(), {}) { file ->
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { runCatching { file.writeBytes(data) }.isSuccess }
                    if (ok) hand("blob:data", full, file, page) else { file.delete(); activity.toast("Could not save the file") }
                }
            }
        }
    }

    private fun percent(text: String): ByteArray {
        val raw = text.toByteArray(); val out = java.io.ByteArrayOutputStream(raw.size); var i = 0
        while (i < raw.size) {
            val code = if (raw[i] == '%'.code.toByte() && i + 2 < raw.size) text(raw, i + 1).toIntOrNull(16) else null
            if (code != null) { out.write(code); i += 3 } else { out.write(raw[i].toInt()); i++ }
        }
        return out.toByteArray()
    }
    private fun text(raw: ByteArray, at: Int) = String(raw, at, 2, Charsets.ISO_8859_1)

    private fun hand(url: String, name: String, file: File, page: String) {
        activity.app.start(NewDownload(url, name, pageUrl = page, options = activity.app.settings.defaults(), file = file.path))
        activity.toast("Saved from the page. It is in your downloads.")
    }

    private fun named(name: String, type: String): String {
        val safe = Media.safeName(name).ifEmpty { "download" }
        if ('.' in safe) return safe
        return safe + MimeTypeMap.getSingleton().getExtensionFromMimeType(type.substringBefore(';').trim().lowercase())?.let { ".$it" }.orEmpty()
    }

    companion object {
        private const val PIECE = 1536 * 1024
        private val NAME = "_" + UUID.randomUUID().toString().replace("-", "").take(12)
        fun tidy(app: App) { File(app.cacheDir, "page-files").listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() } }
    }
}
