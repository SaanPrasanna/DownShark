package downshark.app

import android.webkit.WebView
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import downshark.engine.Media
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

class Hidden(private val app: App) {
    private val rules = HashMap<String, List<String>>()

    init { app.library.sites().filter { it.second == NAME }.forEach { (host, _, value) -> rules[host] = read(value) } }

    private fun read(value: String) = runCatching { JSONArray(value).let { a -> (0 until a.length()).map(a::getString) } }.getOrDefault(emptyList())

    fun on(url: String) = rules[Media.host(url)].orEmpty()

    fun set(url: String, list: List<String>) {
        val host = Media.host(url)
        if (host.isEmpty()) return
        if (list.isEmpty()) rules -= host else rules[host] = list
        if (!app.isPrivate) app.library.setSite(url, NAME, if (list.isEmpty()) null else JSONArray(list).toString())
    }

    fun attach(view: WebView): ScriptHandler? {
        if (rules.isEmpty() || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return null
        val data = JSONObject().apply { rules.forEach { (host, list) -> put(host, JSONArray(list)) } }.toString()
        val script = view.context.assets.open("page/hidden.js").bufferedReader().use { it.readText() }.replace("%RULES%", data)
        return runCatching { WebViewCompat.addDocumentStartJavaScript(view, script, setOf("*")) }.getOrNull()
    }

    companion object { const val NAME = "hidden" }
}

@Composable
fun PickerBar(activity: BrowserActivity, tab: Tab, close: () -> Unit) {
    fun run(what: String, done: (String) -> Unit = {}) { tab.view?.evaluateJavascript("window.__dsPicker&&__dsPicker.$what()") { done(it.orEmpty()) } ?: close() }
    val start = tab.url
    LaunchedEffect(tab.url) { if (tab.url != start) close() }
    DisposableEffect(tab) {
        val script = activity.assets.open("page/picker.js").bufferedReader().use { it.readText() }
        tab.view?.evaluateJavascript(script) { if (it != "true") { activity.toast("This page does not allow it. JavaScript may be turned off."); close() } }
        onDispose { tab.view?.evaluateJavascript("window.__dsPicker&&__dsPicker.end()", null) }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(12.dp, 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Tap the part of the page you want to hide", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                IconButton(close) { Icon(Icons.Default.Close, t("Cancel")) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ run("closer") }) { Text("Smaller") }
                OutlinedButton({ run("wider") }) { Text("Larger") }
                Spacer(Modifier.weight(1f))
                Button({
                    run("take") { result ->
                        val selector = runCatching { JSONTokener(result).nextValue() as? String }.getOrNull().orEmpty()
                        if (selector.isEmpty()) activity.toast("Tap a part of the page first")
                        else { activity.tabs.hide(tab, selector); activity.toast("Hidden. You can bring it back in Site settings."); close() }
                    }
                }) { Text("Hide") }
            }
        }
    }
}

@Composable
fun HiddenList(activity: BrowserActivity, tab: Tab) {
    var list by remember(tab.url) { mutableStateOf(activity.tabs.hidden.on(tab.url)) }
    if (list.isEmpty()) return
    fun keep(new: List<String>) { list = new; activity.tabs.showAgain(tab, new) }
    Text("Hidden parts", style = MaterialTheme.typography.titleSmall)
    list.forEach { s ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Text(s, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            TextButton({ keep(list - s) }) { Text("Show again") }
        }
    }
    if (list.size > 1) TextButton({ keep(emptyList()) }) { Text("Show all again") }
}
