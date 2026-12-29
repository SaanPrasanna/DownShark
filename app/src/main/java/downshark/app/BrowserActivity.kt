package downshark.app

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import downshark.engine.NewDownload
import downshark.engine.PageLink
import downshark.engine.Torrents
import downshark.engine.Kind
import downshark.engine.Media
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

abstract class BrowserActivity : ComponentActivity() {
    val app get() = application as App
    val dark get() = when (app.settings.theme) { "" -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES; "light" -> false; else -> true }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(if (dark || app.isPrivate) R.style.AppTheme else R.style.AppTheme_Light)
        super.onCreate(savedInstanceState)
        val clear = android.graphics.Color.TRANSPARENT
        val bars = if (dark || app.isPrivate) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, 0x66000000)
        enableEdgeToEdge(SystemBarStyle.dark(clear), bars)
    }

    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val work: CoroutineScope get() = scope
    var taking by mutableStateOf<Float?>(null)
    var join by mutableStateOf<JoinRequest?>(null)
    lateinit var tabs: Tabs
    protected var chosen by mutableStateOf<Found?>(null)
    protected var checking by mutableStateOf(false)
    var linkMenu by mutableStateOf<LinkMenu?>(null)
    var login by mutableStateOf<LoginRequest?>(null)
    var torrent by mutableStateOf<TorrentRequest?>(null)
    var links by mutableStateOf<List<PageLink>?>(null)
    var pageText by mutableStateOf<PageText?>(null)
    var showTabs by mutableStateOf(false)
    private val prompts = mutableStateListOf<Prompt>()

    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(it.resultCode, it.data)); fileCallback = null
    }
    private var permissionCallback: ((Boolean) -> Unit)? = null
    private val permissionAsker = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r -> permissionCallback?.invoke(r.values.all { it }); permissionCallback = null }

    abstract fun lastTabClosed()
    abstract fun onStartDownload(new: NewDownload)
    open val canAdd get() = false
    open fun onAddPaused(new: NewDownload) = Unit
    open fun onStartMany(links: List<PageLink>) = links.forEach { onStartDownload(quick(it)) }

    protected fun quick(l: PageLink) = NewDownload(
        l.url, linkName(l), pageUrl = l.page, autoName = true, kind = if (l.url.startsWith("magnet:") || Media.extension(l.url) == "torrent") Kind.TORRENT else Kind.FILE, options = app.settings.defaults(),
        headers = buildMap { put("User-Agent", android.webkit.WebSettings.getDefaultUserAgent(this@BrowserActivity)); if (l.page.isNotEmpty()) put("Referer", l.page) },
    )

    override fun onDestroy() { scope.cancel(); tabs.destroyAll(); super.onDestroy() }

    fun chooseFiles(params: WebChromeClient.FileChooserParams, callback: ValueCallback<Array<Uri>>) {
        fileCallback?.onReceiveValue(null)
        fileCallback = callback
        try { filePicker.launch(params.createIntent()) } catch (e: ActivityNotFoundException) { fileCallback = null; callback.onReceiveValue(null) }
    }

    fun ask(prompt: Prompt) { prompts += prompt }

    fun askSite(origin: String, wanted: List<SitePermission>, done: (Boolean) -> Unit) {
        val remembered = wanted.map { app.library.site(origin, it.name) }
        val grant = { asked: Boolean ->
            if (!asked) done(false)
            else if (wanted.all { checkSelfPermission(it.android) == PackageManager.PERMISSION_GRANTED }) done(true)
            else { permissionCallback?.invoke(false); permissionCallback = done; permissionAsker.launch(wanted.map { it.android }.toTypedArray()) }
        }
        when {
            remembered.any { it == "block" } -> done(false)
            remembered.all { it == "allow" } -> grant(true)
            else -> ask(Prompt("Permission", "Allow ${Uri.parse(origin).host} to use your ${wanted.joinToString(" and ") { it.label }}?", "Allow", "Block") { ok ->
                if (!app.isPrivate) wanted.forEach { app.library.setSite(origin, it.name, if (ok) "allow" else "block") }
                grant(ok)
            })
        }
    }

    open fun openExternal(url: String) {
        val intent = runCatching { if (url.startsWith("intent:")) Intent.parseUri(url, Intent.URI_INTENT_SCHEME) else Intent(Intent.ACTION_VIEW, Uri.parse(url)) }.getOrNull() ?: return
        intent.addCategory(Intent.CATEGORY_BROWSABLE); intent.component = null; intent.selector = null
        ask(Prompt("Open another app?", "This page wants to open ${intent.dataString?.take(120) ?: "another app"}", "Open") {
            if (it) try { startActivity(intent) } catch (e: Exception) { intent.getStringExtra("browser_fallback_url")?.takeIf { u -> u.startsWith("https://") }?.let(tabs::go) ?: toast("No app can open this link") }
        })
    }

    val sizer by lazy { Sniffer(app.http) }

    fun check(url: String, sniffer: Sniffer) {
        if (url.startsWith("magnet:")) { torrent = TorrentRequest(url, Torrents.magnetName(url), "") ; return }
        if (!url.startsWith("http")) { toast("This kind of link cannot be downloaded"); return }
        if (checking) return
        checking = true
        scope.launch {
            val site = withContext(Dispatchers.IO) { if (sniffer.sites.handles(url)) runCatching { sniffer.fromSite(url.trim()) } else null }
            if (site != null && site.getOrNull().orEmpty().isNotEmpty()) {
                checking = false
                val items = site.getOrThrow()
                if (items.size == 1 || items.any { it.kind != Kind.FILE }) chosen = items.first() else links = items.map { PageLink(it.url, it.fileName, url) }
                return@launch
            }
            if (downshark.engine.Mega.isLink(url)) { checking = false; toast(site?.exceptionOrNull()?.message ?: "This folder is empty"); return@launch }
            val result = withContext(Dispatchers.IO) { runCatching { sniffer.inspect(url.trim(), emptyMap(), sniffer.pageUrl, any = true) } }
            checking = false
            result.onSuccess { if (it != null && (it.mime == "application/x-bittorrent" || Media.extension(it.fileName) == "torrent")) torrent = TorrentRequest(it.url, it.fileName.removeSuffix(".torrent"), it.pageUrl, headers = it.headers) else if (it != null) chosen = it else { toast("That is a web page. Opening it in the browser."); showBrowser(); tabs.go(url) } }
                .onFailure { toast(it.message ?: "Could not reach that link") }
        }
    }

    open fun showBrowser() = Unit
    fun pick(found: Found) { chosen = found }

    fun copy(text: String) {
        app.settings.lastClip = text.hashCode()
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("link", text))
    }
    fun copySecret(text: String) {
        val clip = ClipData.newPlainText("password", text)
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        app.settings.lastClip = text.hashCode()
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    }
    fun shareText(text: String) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
    fun toast(text: String) = Toast.makeText(this, t(text), Toast.LENGTH_LONG).show()

    @Composable
    fun AppTheme(content: @Composable () -> Unit) {
        isSystemInDarkTheme()
        CompositionLocalProvider(LocalLayoutDirection provides if (Language.rightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr) { MaterialTheme(Palette.scheme(this, app.settings.accent, dark, app.settings.theme == "black"), content = content) }
    }

    @Composable
    fun Dialogs() {
        chosen?.let { found ->
            if (app.settings.skipEditor && found.problem.isEmpty()) androidx.compose.runtime.LaunchedEffect(found) { chosen = null; onStartDownload(NewDownload(found.url, found.fileName, found.kind, found.headers, found.pageUrl, options = app.settings.defaults())) }
            else DownloadDialog(this, found, app.settings.defaults(), { chosen = null }) { new, start -> chosen = null; if (start) onStartDownload(new) else onAddPaused(new) }
        }
        join?.let { JoinDialog(this, it) { join = null } }
        pageText?.let { PageTextDialog(this, it) { pageText = null } }
        prompts.firstOrNull()?.let { p ->
            fun close(ok: Boolean) { prompts.remove(p); p.answer(ok) }
            AlertDialog({ close(false) }, { TextButton({ close(true) }) { Text(p.yes) } }, dismissButton = { TextButton({ close(false) }) { Text(p.no) } }, title = { Text(p.title) }, text = { Text(p.text) })
        }
        login?.let { r ->
            var user by remember(r) { mutableStateOf("") }
            var password by remember(r) { mutableStateOf("") }
            var keep by remember(r) { mutableStateOf(false) }
            AlertDialog({ login = null; r.answer(null, "", false) }, { TextButton({ login = null; r.answer(user, password, keep) }) { Text("Sign in") } }, title = { Text("${r.host} needs a login") }, text = {
                Column {
                    OutlinedTextField(user, { user = it }, label = { Text("User name") }, singleLine = true)
                    PasswordField(password) { password = it }
                    if (!app.isPrivate) Toggle("Remember", keep) { keep = it }
                }
            })
        }
        torrent?.let { r -> TorrentDialog(this, r) { torrent = null } }
        links?.let { LinksDialog(this, it) { links = null } }
        linkMenu?.let { m ->
            val target = m.link ?: m.image ?: return@let
            AlertDialog({ linkMenu = null }, { TextButton({ linkMenu = null }) { Text("Close") } }, title = { Text(target, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall) }, text = {
                Column {
                    @Composable fun Row(label: String, action: () -> Unit) = Text(label, Modifier.fillMaxWidth().clickable { linkMenu = null; action() }.padding(vertical = 12.dp))
                    val from = tabs.current
                    m.link?.let { l ->
                        Row("Open in new tab") { tabs.open(l, from = from) }
                        Row("Open in background") { tabs.open(l, background = true, from = from) }
                        if (!app.isPrivate) Row("Open in private tab") { IncognitoActivity.open(this@BrowserActivity, l) }
                        Row("Download link") { from?.let { check(l, it.sniffer) } }
                        Row("Copy link") { copy(l) }
                    }
                    m.image?.takeIf { it.startsWith("http") }?.let { i ->
                        Row("Download image") { from?.let { check(i, it.sniffer) } }
                        Row("Copy image link") { copy(i) }
                    }
                }
            })
        }
    }
}
