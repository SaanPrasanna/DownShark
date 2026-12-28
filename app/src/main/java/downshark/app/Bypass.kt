package downshark.app

import android.content.Context
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import downshark.engine.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetAddress

object Bypass {
    private const val FILE = "adsbypasser/adsbypasser.user.js"
    private const val LATEST = "https://adsbypasser.github.io/releases/adsbypasser.full.user.js"
    private val NAME = "_" + java.util.UUID.randomUUID().toString().replace("-", "").take(12)

    private val BEFORE = """
(function () {
  if (window.top !== window.self) return;
  var values = {}, realFetch = window.fetch, channel = window['$NAME'], open = {}, count = 0;
  try { delete window['$NAME']; } catch (e) {}
  if (channel) channel.onmessage = function (m) { var a = JSON.parse(m.data), r = open[a.id]; delete open[a.id]; if (r) a.status ? r.onload({ status: a.status, responseText: a.text }) : r.onerror && r.onerror({ status: 0, responseText: '' }); };
  var GM = {
    info: { scriptHandler: 'DownShark' },
    getValue: function (k) { return Promise.resolve(values[k]); },
    setValue: function (k, v) { values[k] = v; return Promise.resolve(); },
    deleteValue: function (k) { delete values[k]; return Promise.resolve(); },
    openInTab: function () {}, registerMenuCommand: function () {},
    xmlHttpRequest: function (r) {
      var fail = function () { r.onerror && r.onerror({ status: 0, responseText: '' }); };
      try {
        var headers = {}, target = new URL(r.url, location.href);
        Object.keys(r.headers || {}).forEach(function (k) { if (!/^(host|origin|referer|content-length)$/i.test(k)) headers[k] = r.headers[k]; });
        if (target.origin !== location.origin) {
          if (!channel || (r.data && typeof r.data !== 'string')) return fail();
          open[++count] = r;
          channel.postMessage(JSON.stringify({ id: count, url: target.href, method: r.method || 'GET', data: r.data || '', headers: r.headers || {} }));
          return;
        }
        realFetch.call(window, r.url, { method: r.method, headers: headers, body: r.method === 'GET' ? undefined : r.data, credentials: 'same-origin' })
          .then(function (a) { return a.text().then(function (t) { r.onload({ status: a.status, responseText: t }); }); }).catch(fail);
      } catch (e) { fail(); }
    }
  };
  var GM_info = GM.info, GM_getValue = GM.getValue, GM_setValue = GM.setValue, GM_deleteValue = GM.deleteValue, GM_openInTab = GM.openInTab,
    GM_registerMenuCommand = GM.registerMenuCommand, GM_xmlhttpRequest = GM.xmlHttpRequest, unsafeWindow = window;
""".trimIndent()

    @Volatile private var loaded: Pair<String, Set<String>>? = null

    private fun load(context: Context): Pair<String, Set<String>> = loaded ?: read(context).let { text ->
        (BEFORE + "\n" + text + "\n})();") to origins(text)
    }.also { loaded = it }

    fun origins(script: String): Set<String> = Regex("(?m)^// @match\\s+\\*://(?:\\*\\.)?([a-z0-9.-]+)/").findAll(script).map { it.groupValues[1] }
        .flatMap { host -> listOf("http://$host", "https://$host", "http://*.$host", "https://*.$host") }.toSet()

    private fun newer(context: Context) = File(context.filesDir, "adblock/adsbypasser.user.js")
    private fun read(context: Context): String {
        val own = context.assets.open(FILE).bufferedReader().use { it.readText() }
        return newer(context).takeIf { it.exists() }?.readText()?.takeIf { version(it) > version(own) } ?: own
    }
    private fun version(script: String) = Regex("(?m)^// @version\\s+(\\d+)\\.(\\d+)\\.(\\d+)\\s*$").find(script)?.groupValues?.drop(1)?.fold(0L) { a, n -> a * 100_000 + n.toLong() } ?: 0L

    suspend fun update(context: Context, http: Http) {
        val text = http.text(LATEST, mapOf("Cookie" to "", "Authorization" to ""), LATEST).second
        if (Regex("(?m)^// @name\\s+AdsBypasser\\s*$") !in text || origins(text).size < 50 || "==/UserScript==" !in text) throw IOException("Not the AdsBypasser script")
        if (version(text) <= version(read(context))) return
        val temp = File(context.filesDir, "adblock/adsbypasser.tmp"); temp.writeText(text); temp.renameTo(newer(context))
        loaded = null
    }

    fun listen(view: WebView, http: Http) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        val agent = view.settings.userAgentString
        WebViewCompat.addWebMessageListener(view, NAME, load(view.context).second) { _, message, _, top, reply ->
            if (!top) return@addWebMessageListener
            CoroutineScope(Dispatchers.IO).launch {
                val ask = runCatching { JSONObject(message.data!!) }.getOrNull() ?: return@launch
                val answer = JSONObject().put("id", ask.optInt("id"))
                runCatching { fetch(ask, http, agent) }.onSuccess { (status, text) -> answer.put("status", status).put("text", text) }
                withContext(Dispatchers.Main) { runCatching { reply.postMessage(answer.toString()) } }
            }
        }
    }

    private suspend fun fetch(ask: JSONObject, http: Http, agent: String): Pair<Int, String> {
        val url = ask.getString("url")
        val host = url.toHttpUrlOrNull()?.host ?: throw IOException("Not a web address")
        if (InetAddress.getAllByName(host).any { it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress || it.isAnyLocalAddress }) throw IOException("Local address")
        val given = ask.getJSONObject("headers")
        val headers = given.keys().asSequence().filter { !it.lowercase().let { n -> n == "host" || n == "cookie" || n == "content-length" || n == "authorization" } }.associateWith { given.getString(it) }
        val data = ask.getString("data")
        val request = http.request(url, mapOf("User-Agent" to agent) + headers + mapOf("Cookie" to "", "Authorization" to ""), url).newBuilder()
        if (ask.getString("method").equals("POST", true)) request.post(data.toRequestBody((headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value ?: "application/x-www-form-urlencoded").toMediaTypeOrNull()))
        return withTimeout(30_000) { http.execute(request.build()) { r -> val body = r.body!!.source(); body.request(2L shl 20); r.code to body.buffer.readUtf8(minOf(body.buffer.size, 2L shl 20)) } }
    }

    fun attach(view: WebView): ScriptHandler? {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return null
        val (script, origins) = load(view.context)
        return runCatching { WebViewCompat.addDocumentStartJavaScript(view, script, origins) }.getOrNull()
    }
}
