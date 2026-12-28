package downshark.app

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import downshark.engine.FilterEngine
import downshark.engine.FilterSource
import downshark.engine.Http
import downshark.engine.Load
import downshark.engine.Media
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.Reader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class AdBlocker(private val context: Context, private val http: Http, private val settings: Settings) {
    private val folder = File(context.filesDir, "adblock").apply { mkdirs() }
    private val newer = File(folder, "lists")
    @Volatile private var filters = FilterEngine.EMPTY
    private val loaded = CountDownLatch(1)
    private val started = AtomicBoolean()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var update: Deferred<Int>? = null
    val updating get() = synchronized(this) { update?.isActive == true }
    val size get() = filters.size
    val updated get() = File(newer, LISTS.keys.first() + ".txt").lastModified()

    fun prepare() {
        if (!started.compareAndSet(false, true)) return
        thread(name = "filters") {
            try { reload() } finally { loaded.countDown() }
            val age = System.currentTimeMillis() - maxOf(updated, context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime)
            if (settings.adBlock && age > TimeUnit.DAYS.toMillis(3)) scope.launch { runCatching { update(settings.adListUrl.trim()) } }
        }
    }

    private fun ready(): FilterEngine { if (loaded.count > 0) { prepare(); loaded.await(6, TimeUnit.SECONDS) }; return filters }

    @Synchronized fun reload() {
        fun own(name: String) = File(folder, name).takeIf { it.exists() }?.let { f -> FilterSource(false) { f.reader() } }
        filters = FilterEngine.load(LISTS.keys.map { name -> FilterSource(name != "adguard-mobile") { list(name) } } + listOfNotNull(own(EXTRA), own(CUSTOM)))
        loaded.countDown()
    }

    private fun list(name: String): Reader = File(newer, "$name.txt").takeIf { it.exists() }?.reader() ?: context.assets.open("adblock/lists/$name.txt").reader()

    fun check(url: String, load: Int, page: String, frame: String, method: String, origin: String?): WebResourceResponse? {
        val hit = ready().check(url, load, page, frame, method) ?: return null
        val replacement = hit.redirect?.let(replacements::get)
        val headers = mapOf("Access-Control-Allow-Origin" to (origin ?: "*"), "Access-Control-Allow-Credentials" to "true", "Cache-Control" to "no-store")
        if (replacement != null) return WebResourceResponse(typeOf(replacement), "utf-8", 200, "OK", headers, context.assets.open("adblock/replacements/$replacement"))
        return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", headers, ByteArrayInputStream(ByteArray(0)))
    }

    fun blocksPage(url: String, from: String) = ready().check(url, Load.DOCUMENT or Load.POPUP, from) != null
    fun skip(url: String, from: String) = ready().skip(url, from)

    private val replacements: Map<String, String> by lazy {
        context.assets.open("adblock/replacements.txt").bufferedReader().useLines { l -> l.flatMap { line -> line.split(' ').let { names -> names.map { it to names[0] } } }.toMap() }
    }

    @SuppressLint("JavascriptInterface")
    fun attach(view: WebView, on: () -> Boolean, page: () -> String) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        view.addJavascriptInterface(Bridge(on, page), NAME)
        WebViewCompat.addDocumentStartJavaScript(view, script, setOf("*"))
    }

    private val script by lazy {
        fun read(name: String) = context.assets.open("adblock/$name").bufferedReader().use { it.readText() }
        "(function () {\nconst NAME = '$NAME';\nif (!window[NAME]) return;\n${read("scriptlets.js")}\n${read("page.js")}\n})();"
    }

    private inner class Bridge(private val on: () -> Boolean, private val page: () -> String) {
        @JavascriptInterface fun ask(what: String, address: String, text: String): String = runCatching {
            if (!on()) return "null"
            val f = ready()
            when (what) {
                "start" -> f.page(address, page().ifEmpty { address }).let { r ->
                    JSONObject().put("hide", JSONArray(r.hide)).put("procedural", JSONArray(r.procedural)).put("scripts", JSONArray(r.scripts.map(::JSONArray))).put("generic", r.generic).toString()
                }
                "names" -> JSONArray(f.generic(address, text.split('\n'))).toString()
                "frame" -> (f.check(text, Load.FRAME, page().ifEmpty { address }, address) != null).toString()
                "image" -> (f.check(text, Load.IMAGE, page().ifEmpty { address }, address) != null).toString()
                else -> "null"
            }
        }.getOrDefault("null")
    }

    suspend fun update(extra: String): Int = synchronized(this) { update?.takeIf { it.isActive } ?: scope.async { renew(extra) }.also { update = it } }.await()

    private suspend fun renew(extra: String): Int {
        newer.mkdirs()
        val results = coroutineScope {
            (LISTS.map { (name, url) -> async { runCatching { store(File(newer, "$name.txt"), fetch(url, url.substringBeforeLast('/') + "/")) } } } +
                async { runCatching { Bypass.update(context, http) } } +
                async { runCatching { if (extra.isEmpty()) File(folder, EXTRA).delete() else store(File(folder, EXTRA), fetch(extra, null)) } }).awaitAll()
        }
        if (results.all { it.isFailure }) throw IOException(results.first().exceptionOrNull()?.message ?: "No connection")
        reload()
        return results.count { it.isFailure }
    }

    private suspend fun fetch(url: String, base: String?, depth: Int = 0): String {
        val text = http.text(url, mapOf("Cookie" to "", "Authorization" to ""), url, 48L shl 20).second
        if (text.trimStart().startsWith("<") || text.length < 20 && depth == 0) throw IOException("Not a filter list")
        if (base == null || depth > 2 || "!#include " !in text) return text
        val out = StringBuilder(text.length)
        for (line in text.lineSequence()) {
            val part = line.removePrefix("!#include ").trim()
            if (line.startsWith("!#include ")) { if (Regex("[\\w.-]+").matches(part)) out.append(fetch(base + part, base, depth + 1)) } else out.append(line)
            out.append('\n')
        }
        return out.toString()
    }

    private fun store(file: File, text: String) {
        val temp = File(file.path + ".tmp"); temp.writeText(text)
        if (!temp.renameTo(file)) throw IOException("Cannot store the list")
    }

    fun custom(): String = File(folder, CUSTOM).takeIf { it.exists() }?.readText().orEmpty()
    fun setCustom(text: String) { File(folder, CUSTOM).writeText(text); reload() }

    companion object {
        private const val EXTRA = "downloaded.txt"
        private const val CUSTOM = "custom.txt"
        private val NAME = "_" + java.util.UUID.randomUUID().toString().replace("-", "").take(12)
        private const val UBLOCK = "https://ublockorigin.github.io/uAssets/filters/"
        private val LISTS = linkedMapOf(
            "easylist" to "https://easylist.to/easylist/easylist.txt", "easyprivacy" to "https://easylist.to/easylist/easyprivacy.txt",
            "ublock-filters" to UBLOCK + "filters.txt", "ublock-badware" to UBLOCK + "badware.txt", "ublock-privacy" to UBLOCK + "privacy.txt",
            "ublock-unbreak" to UBLOCK + "unbreak.txt", "ublock-quick-fixes" to UBLOCK + "quick-fixes.txt", "adguard-mobile" to "https://filters.adtidy.org/extension/ublock/filters/11.txt",
        )

        private fun typeOf(name: String) = when (name.substringAfterLast('.', "")) {
            "js" -> "application/javascript"; "css" -> "text/css"; "html" -> "text/html"; "json" -> "application/json"; "xml" -> "text/xml"; "gif" -> "image/gif"; "png" -> "image/png"; "mp3" -> "audio/mpeg"; "mp4" -> "video/mp4"
            else -> "text/plain"
        }

        fun loadOf(request: WebResourceRequest): Int {
            val headers = request.requestHeaders.orEmpty(); val accept = headers["Accept"].orEmpty()
            if (request.isForMainFrame) return Load.DOCUMENT
            if (accept.startsWith("text/css")) return Load.STYLE
            if (accept.startsWith("image/")) return Load.IMAGE
            if (accept.startsWith("text/html")) return Load.FRAME
            if (headers["X-Requested-With"] == "XMLHttpRequest") return Load.XHR
            if (request.method != "GET") return Load.XHR or Load.PING
            return when (Media.extension(request.url.toString())) {
                "js", "mjs" -> Load.SCRIPT
                "css" -> Load.STYLE
                "png", "jpg", "jpeg", "gif", "webp", "svg", "avif", "ico" -> Load.IMAGE
                "woff", "woff2", "ttf", "otf" -> Load.FONT
                "json", "xml", "vast", "vtt" -> Load.XHR
                "mp4", "webm", "m3u8", "mpd", "ts", "m4s", "mp3", "m4a", "aac", "ogg" -> Load.MEDIA or Load.XHR
                else -> Load.SCRIPT or Load.XHR
            }
        }
    }
}
