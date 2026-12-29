package downshark.app

import android.annotation.SuppressLint
import android.net.Uri
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.compose.runtime.mutableStateListOf
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import downshark.engine.Guard
import downshark.engine.HostRefused
import downshark.engine.Media
import downshark.engine.Rule
import downshark.engine.Site
import downshark.engine.Userscript
import downshark.engine.requireSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.internal.http.HttpMethod
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

class Script(
    val id: String, val info: Userscript, val code: String, val source: String, val enabled: Boolean, val hosts: Set<String>,
    val key: String = UUID.randomUUID().toString(), val channel: String = "_" + UUID.randomUUID().toString().replace("-", "").take(12),
) {
    fun with(enabled: Boolean = this.enabled, hosts: Set<String> = this.hosts) = Script(id, info, code, source, enabled, hosts, key, channel)
}

class ScriptOffer(val info: Userscript, val code: String, val source: String, val old: Script?)

class ScriptCommand(val script: String, val id: Int, val label: String, val from: JavaScriptReplyProxy)

class Attached(val listeners: List<String>, val handlers: List<ScriptHandler>)

class Userscripts(private val app: App) {
    private val folder = File(app.filesDir, "scripts").apply { mkdirs() }
    private val index = File(folder, "index.json")
    val all = mutableStateListOf<Script>()
    private val values = ConcurrentHashMap<String, MutableMap<String, String>>()
    private val extras = ConcurrentHashMap<String, JSONObject>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val saving = HashMap<String, Job>()
    private val refused = ConcurrentHashMap.newKeySet<String>()
    private val asking = Mutex()
    private val template by lazy { app.assets.open("page/userscript.js").bufferedReader().use { it.readText() } }

    init {
        val rows = runCatching { JSONArray(index.readText()) }.getOrDefault(JSONArray())
        for (i in 0 until rows.length()) runCatching {
            val r = rows.getJSONObject(i)
            val code = File(folder, r.getString("id") + ".user.js").readText()
            all += Script(r.getString("id"), Userscript.parse(code)!!, code, r.optString("source"), r.getBoolean("enabled"), texts(r.optJSONArray("hosts")).toSet())
        }
    }

    private fun texts(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map(a::getString)
    private fun write(file: File, text: String) { val temp = File(file.path + ".tmp"); temp.writeText(text); if (!temp.renameTo(file)) throw IOException("Cannot store the script") }
    private fun store() { if (!app.isPrivate) write(index, JSONArray(all.map { JSONObject().put("id", it.id).put("source", it.source).put("enabled", it.enabled).put("hosts", JSONArray(it.hosts)) }).toString()) }
    private fun replace(script: Script) { val at = all.indexOfFirst { it.id == script.id }; if (at < 0) all += script else all[at] = script; store() }

    fun enable(script: Script, on: Boolean) = replace(script.with(enabled = on))
    fun remove(script: Script) {
        all.removeAll { it.id == script.id }; store()
        synchronized(saving) { saving.remove(script.id)?.cancel() }
        listOf(".user.js", ".extra.json", ".values.json").forEach { File(folder, script.id + it).delete() }
        values -= script.id; extras -= script.id
    }

    private suspend fun load(url: String) = app.http.text(url, mapOf("Authorization" to ""), url, LIMIT).second

    suspend fun offer(url: String): ScriptOffer? = withContext(Dispatchers.IO) { offer(load(url), url) }
    fun offer(code: String, source: String): ScriptOffer? {
        val info = Userscript.parse(code) ?: return null
        if (info.on.isEmpty()) throw IOException("The script does not say on which websites it runs")
        return ScriptOffer(info, code, source, all.firstOrNull { it.info.name == info.name && it.info.namespace == info.namespace })
    }

    suspend fun install(offer: ScriptOffer) {
        val id = offer.old?.id ?: UUID.randomUUID().toString()
        withContext(Dispatchers.IO) {
            val extra = JSONObject().put("requires", JSONArray(offer.info.requires.map { load(it.substringBefore('#')) }))
            val resources = JSONObject()
            for ((name, url) in offer.info.resources) resources.put(name, app.http.execute(app.http.request(url.substringBefore('#'), mapOf("Authorization" to ""), url)) { r ->
                r.requireSuccess()
                val body = r.body!!.source(); body.request(LIMIT)
                JSONArray(listOf(r.header("Content-Type").orEmpty().ifEmpty { "application/octet-stream" }, Base64.encodeToString(body.buffer.readByteArray(minOf(body.buffer.size, LIMIT)), Base64.NO_WRAP)))
            })
            write(File(folder, "$id.extra.json"), extra.put("resources", resources).toString())
            write(File(folder, "$id.user.js"), offer.code)
            extras[id] = extra
        }
        replace(Script(id, offer.info, offer.code, offer.source.ifEmpty { offer.old?.source.orEmpty() }, offer.old?.enabled ?: true, offer.old?.hosts.orEmpty()))
    }

    suspend fun updates(): Pair<List<ScriptOffer>, Int> {
        var failed = 0
        val found = all.toList().mapNotNull { s ->
            val url = s.info.download.ifEmpty { s.source }.takeIf { it.startsWith("http") } ?: return@mapNotNull null
            try { offer(url)?.takeIf { it.old?.id == s.id && Userscript.newer(it.info.version, s.info.version) } } catch (e: CancellationException) { throw e } catch (e: Exception) { failed++; null }
        }
        return found to failed
    }

    private fun extra(id: String): JSONObject = extras.getOrPut(id) { runCatching { JSONObject(File(folder, "$id.extra.json").readText()) }.getOrDefault(JSONObject()) }
    private fun valuesOf(id: String): MutableMap<String, String> = values.getOrPut(id) {
        ConcurrentHashMap(runCatching { JSONObject(File(folder, "$id.values.json").readText()).let { o -> o.keys().asSequence().associateWith { o.getString(it) } } }.getOrDefault(emptyMap()))
    }

    private fun changed(id: String) {
        if (app.isPrivate) return
        synchronized(saving) {
            if (saving[id]?.isActive == true) return
            saving[id] = scope.launch { delay(400); synchronized(saving) { saving.remove(id) }; runCatching { write(File(folder, "$id.values.json"), JSONObject(valuesOf(id).toMap()).toString()) } }
        }
    }

    private fun build(s: Script): String {
        fun rules(list: List<Rule>) = JSONArray(list.map { JSONArray(listOf(it.pattern, it.flags)) })
        val meta = JSONObject().put("noFrames", s.info.noFrames).put("runAt", s.info.runAt).put("on", rules(s.info.on)).put("off", rules(s.info.off)).put("grants", JSONArray(s.info.grants))
            .put("script", JSONObject().put("name", s.info.name).put("namespace", s.info.namespace).put("version", s.info.version).put("description", s.info.description).put("grant", JSONArray(s.info.grants)))
            .put("header", s.code.substringBefore("==/UserScript==").take(20_000)).put("app", app.packageManager.getPackageInfo(app.packageName, 0).versionName)
        val head = template.substringBefore("%CODE%").replace("%META%", meta.toString()).replace("%KEY%", s.key).replace("%BRIDGE%", BRIDGE).replace("%CHANNEL%", s.channel)
        return head + (texts(extra(s.id).optJSONArray("requires")) + s.code).joinToString("\n;\n") + template.substringAfter("%CODE%")
    }

    @SuppressLint("JavascriptInterface")
    fun open(view: WebView) { view.addJavascriptInterface(Bridge(), BRIDGE) }

    fun attach(view: WebView, tab: Tab, activity: BrowserActivity): Attached {
        val listeners = ArrayList<String>(); val handlers = ArrayList<ScriptHandler>()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) for (s in all.filter { it.enabled }) runCatching {
            val jobs = HashMap<Int, Job>()
            val origins = s.info.origins()
            WebViewCompat.addWebMessageListener(view, s.channel, origins) { v, message, origin, _, reply -> runCatching { heard(s, tab, activity, v, origin, JSONObject(message.data!!), reply, jobs) } }
            listeners += s.channel
            handlers += WebViewCompat.addDocumentStartJavaScript(view, build(s), origins)
        }
        return Attached(listeners, handlers)
    }

    fun detach(view: WebView, old: Attached) { old.handlers.forEach { runCatching { it.remove() } }; old.listeners.forEach { runCatching { WebViewCompat.removeWebMessageListener(view, it) } } }

    private fun heard(s: Script, tab: Tab, activity: BrowserActivity, view: WebView, origin: Uri, m: JSONObject, reply: JavaScriptReplyProxy, jobs: HashMap<Int, Job>) {
        fun may(what: String) = what in s.info.grants
        when {
            m.has("url") -> if (may("GM_xmlhttpRequest")) {
                val id = m.getInt("id")
                val agent = view.settings.userAgentString
                jobs[id] = activity.work.launch {
                    val answer = JSONObject().put("id", id)
                    try { ask(s, activity, origin, m, agent, answer) }
                    catch (e: TimeoutCancellationException) { answer.put("error", "Timed out").put("late", true) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { answer.put("error", e.message ?: "No connection") }
                    jobs -= id
                    runCatching { reply.postMessage(answer.toString()) }
                }
            }
            m.has("abort") -> jobs.remove(m.getInt("abort"))?.cancel()
            m.has("open") -> m.getString("open").takeIf { it.startsWith("http") && may("GM_openInTab") }?.let { activity.tabs.open(it, background = m.optBoolean("background"), from = tab) }
            m.has("copy") -> if (may("GM_setClipboard")) activity.copy(m.getString("copy"))
            m.has("notice") -> if (may("GM_notification")) activity.toast(s.info.name + ": " + m.getString("notice").take(300))
            m.has("download") -> if (may("GM_download")) activity.check(m.getString("download"), tab.sniffer)
            m.has("menu") -> if (may("GM_registerMenuCommand") && tab.commands.size < 50) { val id = m.getInt("menu"); tab.commands += ScriptCommand(s.info.name, id, m.getString("label").take(80), reply) }
            m.has("unmenu") -> { val id = m.getInt("unmenu"); tab.commands.removeAll { it.id == id && it.script == s.info.name } }
        }
    }

    private fun known(id: String, home: String, host: String): Boolean {
        val s = all.firstOrNull { it.id == id } ?: return false
        return s.info.mayConnect(host) || host in s.hosts || home.isNotEmpty() && Site.of(host).domain == Site.of(home).domain
    }

    private suspend fun permit(s: Script, activity: BrowserActivity, home: String, host: String): Boolean = asking.withLock {
        if (known(s.id, home, host)) return true
        if ("${s.id} $host" in refused) return false
        val ok = suspendCancellableCoroutine { done -> activity.ask(Prompt("Allow this script to connect?", "${s.info.name} wants to load data from $host.", "Allow", "Block") { if (done.isActive) done.resume(it) }) }
        if (ok) all.firstOrNull { it.id == s.id }?.let { replace(it.with(hosts = it.hosts + host)) } else refused += "${s.id} $host"
        ok
    }

    private suspend fun ask(s: Script, activity: BrowserActivity, origin: Uri, m: JSONObject, agent: String, answer: JSONObject) {
        val url = m.getString("url")
        if (!url.startsWith("http://") && !url.startsWith("https://")) throw IOException("Not a web address")
        val home = origin.host.orEmpty().lowercase()
        val method = m.getString("method")
        if (!Regex("[A-Z]{3,10}").matches(method)) throw IOException("Unknown method")
        val given = m.getJSONObject("headers")
        val headers = given.keys().asSequence().associateWith { given.getString(it) }.toMutableMap()
        if (headers.keys.none { it.equals("User-Agent", true) }) headers["User-Agent"] = agent
        if (m.optBoolean("anonymous") && headers.keys.none { it.equals("Cookie", true) }) headers["Cookie"] = ""
        if (m.optString("user").isNotEmpty()) headers["Authorization"] = okhttp3.Credentials.basic(m.getString("user"), m.optString("password"))
        else if (headers.keys.none { it.equals("Authorization", true) }) headers["Authorization"] = ""
        if (!permit(s, activity, home, Media.host(url))) throw HostRefused(Media.host(url))
        val data = if (m.has("body")) Base64.decode(m.getString("body"), Base64.DEFAULT) else if (HttpMethod.requiresRequestBody(method)) ByteArray(0) else null
        val request = app.http.request(url, headers, url).newBuilder().tag(Guard::class.java, Guard { known(s.id, home, it) })
            .method(method, data?.takeIf { HttpMethod.permitsRequestBody(method) }?.toRequestBody(headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value?.toMediaTypeOrNull())).build()
        val wait = m.optLong("timeout").takeIf { it > 0 }?.coerceAtMost(300_000) ?: 120_000
        repeat(5) {
            try {
                return withTimeout(wait) { app.http.execute(request) { r ->
                    val body = r.body!!.source(); body.request(LIMIT)
                    if (body.buffer.size > LIMIT) throw IOException("The answer is too large")
                    answer.put("status", r.code).put("reason", r.message).put("url", r.request.url.toString())
                        .put("headers", r.headers.filter { h -> !h.first.equals("Set-Cookie", true) }.joinToString("\r\n") { h -> h.first.lowercase() + ": " + h.second })
                        .put("data", Base64.encodeToString(body.buffer.readByteArray(), Base64.NO_WRAP))
                    Unit
                } }
            } catch (e: HostRefused) { if (method != "GET" || !permit(s, activity, home, e.host)) throw e }
        }
        throw IOException("Too many redirects")
    }

    private inner class Bridge {
        @JavascriptInterface fun call(key: String, what: String, a: String, b: String): String {
            val s = all.toList().firstOrNull { it.key == key } ?: return ""
            fun may(name: String) = name in s.info.grants
            return when (what) {
                "get" -> if (may("GM_getValue")) valuesOf(s.id)[a].orEmpty() else ""
                "set" -> { if (may("GM_setValue") && a.length + b.length < 5_000_000) { valuesOf(s.id)[a] = b; changed(s.id) }; "" }
                "delete" -> { if (may("GM_deleteValue")) { valuesOf(s.id).remove(a); changed(s.id) }; "" }
                "list" -> JSONArray(if (may("GM_listValues")) valuesOf(s.id).keys.toList() else emptyList<String>()).toString()
                "resource" -> extra(s.id).optJSONObject("resources")?.optJSONArray(a)?.toString().orEmpty()
                else -> ""
            }
        }
    }

    private companion object {
        const val LIMIT = 25L shl 20
        val BRIDGE = "_" + UUID.randomUUID().toString().replace("-", "").take(12)
    }
}
