package downshark.app

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.togetherWith
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.CookieManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import downshark.engine.Category
import downshark.engine.Links
import downshark.engine.Media
import downshark.engine.NewDownload
import downshark.engine.PageLink
import downshark.engine.Snapshot
import downshark.engine.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : BrowserActivity() {
    private var section by mutableIntStateOf(HOME)
    var page by mutableStateOf("")
    var unlocked by mutableStateOf(false)
    val scriptOffers = androidx.compose.runtime.mutableStateListOf<ScriptOffer>()
    var searchSettings by mutableStateOf(false)
    var relink: Snapshot? = null
    private var restored = false

    fun showHome() { section = HOME }
    fun showSettings(name: String, search: Boolean = false) { page = name; searchSettings = search; section = SETTINGS }
    fun background(work: suspend () -> Unit) { scope.launch(Dispatchers.IO) { work() } }
    fun applyScreen() { if (app.settings.keepScreenOn) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }

    private fun restoreTabs() { if (!restored) { restored = true; tabs.restore() } }
    override fun showBrowser() { restoreTabs(); if (tabs.all.isEmpty()) tabs.open(app.settings.home); section = BROWSER }

    fun openBrowser() {
        if (restored && tabs.all.isNotEmpty()) return showBrowser()
        section = BROWSER
        scope.launch { kotlinx.coroutines.delay(Motion.MEDIUM + 60L); if (section == BROWSER) showBrowser() }
    }

    fun clearBrowser() = ask(Prompt("Clear browser data?", "This removes history, cookies, saved site data and site permissions. You will be signed out of websites. Bookmarks and downloads are kept.", "Clear") {
        if (it) { app.library.clearHistory(); app.library.clearSites(); CookieManager.getInstance().removeAllCookies(null); android.webkit.WebStorage.getInstance().deleteAllData(); android.webkit.WebView(this).apply { clearCache(true); destroy() }; toast("Browser data cleared") }
    })

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putInt("section", section); out.putString("page", page) }
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val direct by lazy { Sniffer(app.http).apply { userAgent = android.webkit.WebSettings.getDefaultUserAgent(this@MainActivity) } }

    private var folderChosen: ((String) -> Unit)? = null
    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            folderChosen?.invoke(uri.toString())
        }
        folderChosen = null
    }
    fun chooseFolder(done: (String) -> Unit) {
        folderChosen = done
        try { folderPicker.launch(null) } catch (e: ActivityNotFoundException) { toast("This phone has no folder picker") }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tabs = Tabs(this, private = false)
        applyScreen()
        scope.launch(Dispatchers.IO) { kotlinx.coroutines.delay(700); runCatching { android.webkit.WebSettings.getDefaultUserAgent(app) } }
        page = savedInstanceState?.getString("page").orEmpty()
        when (savedInstanceState?.getInt("section")) { BROWSER -> showBrowser(); SETTINGS -> section = SETTINGS }
        if (savedInstanceState == null) handle(intent)
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        scope.launch {
            app.downloads.loaded.join()
            if (app.downloads.downloads.value.any { it.status in DownloadService.ACTIVE }) runCatching { DownloadService.start(this@MainActivity) }
        }
        scope.launch { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { updater.checkQuietly(); kotlinx.coroutines.delay(Updater.EVERY) } } }
        setContent {
            AppTheme {
                val list by app.downloads.downloads.collectAsState()
                BackHandler(section == HOME) { moveTaskToBack(true) }
                BackHandler(section == BROWSER) { if (!tabs.back()) showHome() }
                Surface(Modifier.fillMaxSize()) {
                    AnimatedContent(section, transitionSpec = { pageTurn(if (targetState == HOME) -1 else 1, still = initialState == BROWSER) }, label = "section") { shown -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) { when (shown) {
                        BROWSER -> BrowserScreen(this@MainActivity)
                        SETTINGS -> SettingsScreen(this@MainActivity)
                        else -> HomeScreen(list, this@MainActivity, checking)
                    } } }
                }
                Dialogs()
                UpdateSheet(updater, busy = section == BROWSER)
                scriptOffers.firstOrNull()?.let { offer -> ScriptOfferDialog(this, offer) { scriptOffers.remove(offer) } }
                grab?.let { GrabDialog(this, it) { grab = null } }
            }
        }
    }

    override fun onStop() { super.onStop(); unlocked = false }

    override fun onResume() { super.onResume(); updater.returned() }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handle(intent) }

    override fun onDestroy() {
        if (isFinishing && app.settings.clearOnExit) { app.library.clearHistory(); CookieManager.getInstance().removeAllCookies(null) }
        super.onDestroy()
    }

    fun offerCode(code: String, source: String): Boolean {
        val offer = runCatching { app.scripts.offer(code, source) }.getOrElse { toast(it.message.orEmpty()); return false }
        if (offer == null) toast("This is not a userscript") else scriptOffers += offer
        return offer != null
    }
    fun offerScript(url: String, otherwise: () -> Unit = { toast("This is not a userscript") }) {
        scope.launch { runCatching { app.scripts.offer(url) }.onSuccess { if (it == null) otherwise() else scriptOffers += it }.onFailure { toast("The script could not be loaded: ${it.message}") } }
    }
    private val scriptFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) read(uri) { offerCode(it, "") } }
    fun importScript() = scriptFile.launch(arrayOf("*/*"))

    var grab by mutableStateOf<String?>(null)
    val updater by lazy { Updater(this, scope) }

    private val linkFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) read(uri) { showLinks(it) } }
    private val cookieFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) read(uri) { text ->
            val cookies = Links.cookies(text)
            cookies.forEach { (url, cookie) -> CookieManager.getInstance().setCookie(url, cookie) }
            CookieManager.getInstance().flush()
            toast(if (cookies.isEmpty()) "No cookies found. The file must be in cookies.txt format." else "${cookies.size} cookies imported")
        }
    }
    private var exporting: String = ""
    private val exportFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(exporting.toByteArray()) } }.onSuccess { toast("Saved") }.onFailure { toast("Could not save the file") }
    }
    private val torrentFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) openTorrent(uri) }
    fun openTorrent() = torrentFile.launch(arrayOf("application/x-bittorrent", "application/octet-stream"))
    private fun openTorrent(uri: Uri) {
        scope.launch {
            val data = withContext(Dispatchers.IO) { runCatching { contentResolver.openInputStream(uri)!!.use { it.readNBytes(MAX_IMPORT) } }.getOrNull() }
            if (data == null) toast("Could not read the file") else torrent = TorrentRequest("", "", "", data)
        }
    }
    private val backupFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) read(uri) { text ->
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { Backup.restore(app, text) } }
                    .onSuccess { toast(it); recreate() }.onFailure { toast("This is not a DownShark backup") }
            }
        }
    }
    fun restoreBackup() = backupFile.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
    fun saveBackup() { scope.launch { exportText("downshark-backup.json", withContext(Dispatchers.IO) { Backup.create(app) }) } }
    fun importLinks() = linkFile.launch(arrayOf("*/*"))
    fun importCookies() = cookieFile.launch(arrayOf("*/*"))
    fun exportText(name: String, text: String) { exporting = text; exportFile.launch(name) }
    fun exportLinks(urls: List<String>) = if (urls.isEmpty()) toast("Nothing to export") else exportText("links.txt", urls.joinToString("\n", postfix = "\n"))

    fun read(uri: Uri, done: (String) -> Unit) {
        scope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { contentResolver.openInputStream(uri)!!.use { s -> val b = s.readNBytes(MAX_IMPORT + 1); require(b.size <= MAX_IMPORT); String(b) } }.getOrNull() }
            if (text == null) toast("Could not read the file") else done(text)
        }
    }

    private fun showLinks(text: String) { val found = Links.extract(text); if (found.isEmpty()) toast("No links found") else links = found.map { PageLink(it, "", "") } }

    fun fromClipboard(ask: Boolean) {
        val clip = getSystemService(ClipboardManager::class.java)
        if (clip.primaryClipDescription?.hasMimeType("text/*") != true) { if (ask) toast("The clipboard has no text"); return }
        val text = clip.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (ask) { showLinks(text); return }
        if (text.hashCode() == app.settings.lastClip) return
        app.settings.lastClip = text.hashCode()
        val found = Links.extract(text).filter { it.startsWith("magnet:") || Category.of(Media.fileName(it, "", "")) != Category.OTHER || Media.extension(it) in setOf("m3u8", "mpd", "torrent") }
        if (found.size == 1) ask(Prompt("Link in clipboard", "Download ${found[0].take(200)}?", "Download") { if (it) add(found[0]) })
        else if (found.size > 1) links = found.map { PageLink(it, "", "") }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && app.settings.clipboard) runCatching { fromClipboard(ask = false) }
    }

    override fun lastTabClosed() { showTabs = false; showHome() }
    override val canAdd get() = true
    override fun onAddPaused(new: NewDownload) { app.downloads.addAll(listOf(new), paused = true); toast("Added"); showHome() }
    override fun onStartDownload(new: NewDownload) {
        relink?.let { old ->
            relink = null
            ask(Prompt("Refresh link", "Use this link to continue ${old.fileName}?", "Continue", "New download") { if (it) { app.downloads.replaceLink(old.id, new.url, new.headers); DownloadService.start(this); showHome() } else begin(new) })
            return
        }
        begin(new)
    }

    private fun begin(new: NewDownload) {
        val start = { app.start(new); showHome() }
        if (app.downloads.downloads.value.any { it.url == new.url }) ask(Prompt("Download again?", "This link is already in your list.", "Download again") { if (it) start() }) else start()
    }

    override fun onStartMany(links: List<PageLink>) {
        val known = app.downloads.downloads.value.map { it.url }.toSet()
        val fresh = links.filter { it.url !in known }
        app.downloads.addAll(fresh.map(::quick))
        DownloadService.start(this)
        toast("${fresh.size} added" + if (fresh.size < links.size) ", ${links.size - fresh.size} already in the list" else "")
        showHome()
    }

    fun add(url: String) = check(url, direct)

    private fun handle(intent: Intent): Boolean {
        val data = intent.data
        if (intent.action == Intent.ACTION_VIEW && data?.scheme == "content") { openTorrent(data); return false }
        if (intent.action == Intent.ACTION_VIEW && data?.scheme == "magnet") { add(data.toString()); return false }
        val link = when (intent.action) {
            SHOW_DOWNLOADS -> { showHome(); return false }
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let(Links::extract)?.let { found -> if (found.size > 1) { links = found.map { PageLink(it, "", "") }; return false }; found.firstOrNull()?.also { if (it.startsWith("magnet:")) { add(it); return false } } }
            else -> null
        }?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return false
        restoreTabs()
        tabs.open(link)
        section = BROWSER
        return true
    }

    fun restyle() { Language.load(app); recreate() }

    fun open(item: Snapshot) = launchFile(item, Intent.ACTION_VIEW)
    fun share(item: Snapshot) = launchFile(item, Intent.ACTION_SEND)

    private fun launchFile(item: Snapshot, action: String) {
        if (item.status != Status.COMPLETED && item.status != Status.SEEDING) return
        val uri = Uri.parse(item.output)
        val type = contentResolver.getType(uri) ?: "*/*"
        val intent = Intent(action).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (action == Intent.ACTION_SEND) intent.setType(type).putExtra(Intent.EXTRA_STREAM, uri) else intent.setDataAndType(uri, type)
        try { startActivity(if (action == Intent.ACTION_SEND) Intent.createChooser(intent, null) else intent) }
        catch (e: ActivityNotFoundException) { toast("No app can open this file") }
    }

    companion object { private const val HOME = 0; private const val BROWSER = 1; private const val SETTINGS = 2; const val SHOW_DOWNLOADS = "downshark.SHOW_DOWNLOADS"; private const val MAX_IMPORT = 20 shl 20 }
}
