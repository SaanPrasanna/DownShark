package downshark.app

import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.print.PrintManager
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.TextDecrease
import androidx.compose.material.icons.filled.TextIncrease
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import downshark.engine.Media
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope

class PageText(val title: String, val text: String, val code: Boolean)

object PageTools {
    private const val SOURCE = "document.documentElement.outerHTML"
    private const val ARTICLE = "(function(){var b=null,s=0;document.querySelectorAll('article,main,section,div,td,body').forEach(function(e){var n=0;for(var i=0;i<e.children.length;i++){var c=e.children[i];if(c.tagName=='P')n+=c.innerText.length}if(n>s){s=n;b=e}});" +
        "if(!b)return '';var r=[];b.querySelectorAll('h1,h2,h3,h4,p,li,blockquote,pre').forEach(function(x){var t=x.innerText.trim();if(t)r.push(t)});return r.join('\\n\\n')})()"

    private fun run(tab: Tab, script: String, done: (String) -> Unit) {
        val view = tab.view ?: return
        view.evaluateJavascript(script) { result -> done(runCatching { JSONTokener(result).nextValue() as? String }.getOrNull().orEmpty()) }
    }

    fun source(activity: BrowserActivity, tab: Tab) = run(tab, SOURCE) { if (it.isEmpty()) activity.toast("The page could not be read") else activity.pageText = PageText(tab.url, it.take(400_000), code = true) }
    fun reader(activity: BrowserActivity, tab: Tab) = run(tab, ARTICLE) { if (it.length < 200) activity.toast("No article found on this page") else activity.pageText = PageText(tab.title, it, code = false) }

    fun print(activity: BrowserActivity, tab: Tab) {
        val view = tab.view ?: return
        val name = tab.title.ifEmpty { "page" }
        activity.getSystemService(PrintManager::class.java).print(name, view.createPrintDocumentAdapter(name), null)
    }

    fun save(activity: BrowserActivity, tab: Tab) {
        val file = File(activity.cacheDir, "page-${System.nanoTime()}.mht")
        tab.view?.saveWebArchive(file.path, false) { path ->
            if (path == null) { activity.toast("The page could not be saved"); return@saveWebArchive }
            CoroutineScope(Dispatchers.IO).launch {
                val saved = runCatching { activity.app.storage.save(file, Media.safeName(tab.title.ifEmpty { "page" }) + ".mht", "") }
                file.delete()
                launch(Dispatchers.Main) { activity.toast(if (saved.isSuccess) "Page saved" else saved.exceptionOrNull()?.message ?: "The page could not be saved") }
            }
        }
    }

    fun shortcut(activity: BrowserActivity, tab: Tab) {
        val manager = activity.getSystemService(ShortcutManager::class.java)
        if (!manager.isRequestPinShortcutSupported) { activity.toast("The home screen does not accept shortcuts"); return }
        val label = tab.title.ifEmpty { Media.host(tab.url) }.ifEmpty { "Page" }
        manager.requestPinShortcut(ShortcutInfo.Builder(activity, tab.url.take(900)).setShortLabel(label.take(24)).setLongLabel(label.take(60)).setIcon(Icon.createWithResource(activity, R.mipmap.ic_launcher))
            .setIntent(Intent(Intent.ACTION_VIEW, Uri.parse(tab.url), activity, MainActivity::class.java)).build(), null)
    }

    fun clearSite(activity: BrowserActivity, tab: Tab) {
        val cookies = CookieManager.getInstance()
        cookies.getCookie(tab.url)?.split(';')?.forEach { c -> cookies.setCookie(tab.url, c.substringBefore('=').trim() + "=; Max-Age=0; Path=/") }
        WebStorage.getInstance().deleteOrigin(Uri.parse(tab.url).let { "${it.scheme}://${it.authority}" })
        activity.tabs.reload()
    }
}

@Composable
fun PageTextDialog(activity: BrowserActivity, page: PageText, close: () -> Unit) {
    var size by remember { mutableFloatStateOf(if (page.code) 12f else 18f) }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, t("Back")) }
                    androidx.compose.material3.Text(page.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton({ size = (size - 2).coerceAtLeast(8f) }) { Icon(Icons.Default.TextDecrease, t("Smaller text")) }
                    IconButton({ size = (size + 2).coerceAtMost(40f) }) { Icon(Icons.Default.TextIncrease, t("Larger text")) }
                    IconButton({ activity.copy(page.text) }) { Icon(Icons.Default.ContentCopy, t("Copy")) }
                }
                HorizontalDivider()
                val parts = remember(page) { page.text.lines().chunked(if (page.code) 60 else 1).map { it.joinToString("\n") } }
                SelectionContainer {
                    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp).then(if (page.code) Modifier.horizontalScroll(rememberScrollState()) else Modifier)) {
                        items(parts.size) { i -> androidx.compose.material3.Text(parts[i], fontSize = size.sp, lineHeight = (size * 1.45f).sp, fontFamily = if (page.code) FontFamily.Monospace else FontFamily.Default, softWrap = !page.code) }
                    }
                }
            }
        }
    }
}
