package downshark.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import downshark.engine.Kind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class Sheet { FOUND, HISTORY, SITE, SCRIPTS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(activity: BrowserActivity) {
    val tabs = activity.tabs
    val app = activity.app
    val tab = tabs.current
    val found by (tab?.sniffer?.found ?: return).collectAsState()
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    var bookmarks by remember { mutableStateOf(false) }
    var finding by remember(tab.id) { mutableStateOf(false) }
    var hiding by remember(tab.id) { mutableStateOf(false) }
    val bottom = app.settings.addressAtBottom
    val bar = @Composable { Toolbar(activity, tab, found.size, { sheet = it }, { bookmarks = true }, { hiding = true }) { finding = true } }
    Box(Modifier.fillMaxSize().background(Bars.back)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (!bottom) bar()
            if (finding) Surface { FindBar(tab) { finding = false } }
            activity.taking?.let { p -> Surface(color = MaterialTheme.colorScheme.secondaryContainer) { Column(Modifier.fillMaxWidth()) { Text("Saving the file from the page. Keep it open.", Modifier.padding(12.dp, 6.dp), style = MaterialTheme.typography.bodySmall); LinearProgressIndicator({ p }, Modifier.fillMaxWidth()) } } }
            if (tab.progress < 1f) LinearProgressIndicator({ tab.progress }, Modifier.fillMaxWidth().height(2.dp))
            AndroidView({ FrameLayout(it) }, Modifier.fillMaxWidth().weight(1f)) { frame ->
                val view = tab.view
                if (frame.childCount != 1 || frame.getChildAt(0) !== view) {
                    frame.removeAllViews()
                    view?.let { (it.parent as? ViewGroup)?.removeView(it); frame.addView(it, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) }
                }
            }
            if (hiding) PickerBar(activity, tab) { hiding = false }
            if (bottom) bar()
        }
        SidePanel(activity.showTabs, false, { activity.showTabs = false }) { TabPanel(activity) { activity.showTabs = false } }
        SidePanel(bookmarks, true, { bookmarks = false }) { BookmarkList(activity, tab) { bookmarks = false } }
    }
    sheet?.let { s ->
        ModalBottomSheet({ sheet = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = s != Sheet.FOUND)) {
            when (s) {
                Sheet.FOUND -> FoundList(activity, tab, found) { sheet = null; activity.pick(it) }
                Sheet.HISTORY -> HistoryList(activity) { sheet = null }
                Sheet.SITE -> SiteSettings(activity, tab)
                Sheet.SCRIPTS -> ScriptSheet(activity, tab) { sheet = null }
            }
        }
    }
}

@Composable
private fun Toolbar(activity: BrowserActivity, tab: Tab, found: Int, show: (Sheet) -> Unit, bookmarks: () -> Unit, hide: () -> Unit, find: () -> Unit) {
    val tabs = activity.tabs
    val app = activity.app
    val library = app.library
    val focus = LocalFocusManager.current
    var text by remember(tab.id, tab.url) { mutableStateOf(TextFieldValue(tab.url)) }
    var focused by remember { mutableStateOf(false) }
    var fresh by remember { mutableStateOf(false) }
    val suggestions by produceState(emptyList<Visit>(), text.text, focused) {
        value = if (focused && text.text.isNotBlank() && text.text != tab.url) withContext(Dispatchers.IO) { library.suggest(text.text) } else emptyList()
    }
    fun go(address: String) { focus.clearFocus(); tabs.go(address) }
    Column {
        if (app.settings.addressAtBottom) Suggestions(app.icons, suggestions, ::go)
        Row(Modifier.fillMaxWidth().background(Bars.back).height(56.dp).padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ activity.showTabs = true }) {
                Box(Modifier.size(24.dp).border(2.dp, Bars.front, RoundedCornerShape(5.dp)).semantics { contentDescription = t("Tabs") + ": ${tabs.all.size}" }, Alignment.Center) { Text("${tabs.all.size}", color = Bars.front, fontSize = 12.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold) }
            }
            Row(Modifier.weight(1f).height(40.dp).background(Bars.front.copy(alpha = 0.16f), RoundedCornerShape(6.dp)).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (activity.app.isPrivate) Icon(Icons.Default.VisibilityOff, t("Private tab"), Modifier.size(18.dp), tint = Bars.front)
                else if (tab.url.startsWith("https://")) Icon(Icons.Default.Lock, t("Secure connection"), Modifier.size(16.dp), tint = Bars.front)
                Spacer(Modifier.width(6.dp))
                BasicTextField(
                    text, { if (fresh && it.text == text.text && it.selection.collapsed) text = text.copy(selection = TextRange(0, text.text.length)) else text = it; fresh = false },
                    Modifier.weight(1f).onFocusChanged {
                        if (it.isFocused && !focused) { text = text.copy(selection = TextRange(0, text.text.length)); fresh = true }
                        if (!it.isFocused && focused) text = TextFieldValue(tab.url)
                        focused = it.isFocused
                    },
                    singleLine = true, textStyle = MaterialTheme.typography.bodyMedium.copy(color = Bars.front), cursorBrush = SolidColor(Bars.front),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { go(text.text) }),
                    decorationBox = { inner -> Box { if (text.text.isEmpty()) Text("Search or enter address", color = Bars.front.copy(alpha = 0.7f), maxLines = 1); inner() } },
                )
                if (focused) IconButton({ text = TextFieldValue("") }, Modifier.size(40.dp)) { Icon(Icons.Default.Close, t("Clear address"), Modifier.size(20.dp), tint = Bars.front) }
                else IconButton({ tabs.reload() }, Modifier.size(40.dp)) { Icon(Icons.Default.Refresh, t("Reload"), Modifier.size(20.dp), tint = Bars.front) }
            }
            IconButton({ if (found > 0) show(Sheet.FOUND) else activity.toast(if (app.settings.capture) "No media found yet. Play the video first." else "Capture audio/video is turned off in the menu.") }) {
                BadgedBox({ if (found > 0) Badge { Text("$found") } }) { Icon(Icons.Default.Download, if (found == 1) t("1 file found") else t("$found files found"), tint = Bars.front) }
            }
            BrowserMenu(activity, tab, show, bookmarks, hide, find)
        }
        if (!app.settings.addressAtBottom) Suggestions(app.icons, suggestions, ::go)
    }
}

@Composable
private fun BrowserMenu(activity: BrowserActivity, tab: Tab, show: (Sheet) -> Unit, bookmarks: () -> Unit, hide: () -> Unit, find: () -> Unit) = Box {
    val tabs = activity.tabs
    val app = activity.app
    val s = app.settings
    val library = app.library
    val main = activity as? MainActivity
    var menu by remember { mutableStateOf(false) }
    BarButton(Icons.Default.MoreVert, "Browser menu") { menu = true }
    DropdownMenu(menu, { menu = false }) {
        @Composable fun Item(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, checked: Boolean? = null, action: () -> Unit) =
            MenuItem(label, icon, checked?.let { { Checkbox(it, null) } }) { menu = false; action() }
        Row {
            IconButton({ tab.view?.goBack(); menu = false }, enabled = tab.canGoBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, t("Back")) }
            IconButton({ tab.view?.goForward(); menu = false }, enabled = tab.canGoForward) { Icon(Icons.AutoMirrored.Filled.ArrowForward, t("Forward")) }
            IconButton({ tabs.go(s.home); menu = false }) { Icon(Icons.Default.Home, t("Home page")) }
            IconButton({ activity.shareText(tab.url); menu = false }) { Icon(Icons.Default.Share, t("Share page")) }
        }
        Item("New tab", Icons.Default.Add) { tabs.open(s.home) }
        if (main != null) {
            Item("New private tab", Icons.Default.VisibilityOff) { IncognitoActivity.open(activity) }
            Item("Return to downloads", Icons.Default.Download) { main.showHome() }
        }
        Item(if (main != null) "Close all tabs and exit" else "Close private window", Icons.Default.Close) { tabs.closeAll() }
        if (s.proxyType.isNotEmpty()) Item("Use proxy", Icons.Default.VpnLock, s.proxyOn) { s.proxyOn = !s.proxyOn; app.applyProxy(); tabs.reload() }
        Item(if (tab.blocked > 0) "Block ads (${tab.blocked} blocked)" else "Block ads", Icons.Default.Block, tabs.adsBlockedOn(tab.url)) {
            if (s.adBlock) tabs.setAdsBlocked(tab.url, !tabs.adsBlockedOn(tab.url)) else activity.toast("Turn on the ad blocker in Settings first")
        }
        Item("Hide part of the page", Icons.Default.HideSource, action = hide)
        if (main != null || app.scripts.all.isNotEmpty()) Item("Userscripts", Icons.Default.Extension) { show(Sheet.SCRIPTS) }
        Item("AdsBypasser", Icons.Default.FastForward, s.bypass) { s.bypass = !s.bypass; tabs.applyBypass() }
        Item("Capture audio/video", Icons.Default.VideoLibrary, s.capture) { s.capture = !s.capture; tabs.reload() }
        if (main != null) {
            Item("Grabber", Icons.Default.TravelExplore) { main.grab = tab.url }
            Item("Links on this page", Icons.Default.Link) { tabs.pageLinks { if (it.isEmpty()) activity.toast("No links found") else activity.links = it } }
            Item("History", Icons.Default.History) { show(Sheet.HISTORY) }
        }
        Item("Bookmarks", Icons.Default.Bookmarks, action = bookmarks)
        val marked = remember(tab.url, menu) { library.isBookmarked(tab.url) }
        Item(if (marked) "Remove bookmark" else "Add bookmark", if (marked) Icons.Default.Star else Icons.Default.StarBorder) { if (marked) library.removeBookmark(tab.url) else library.addBookmarks(listOf(Bookmark(0, tab.title, tab.url, ""))) }
        Item("Find in page", Icons.Default.Search, action = find)
        Item("Copy link", Icons.Default.ContentCopy) { activity.copy(tab.url) }
        Item("Request desktop site", Icons.Default.DesktopWindows, tab.desktop) { tabs.setDesktop(tab, !tab.desktop) }
        Item("Enable JavaScript", Icons.Default.Code, tabs.scriptsOn(tab.url)) { tabs.setScripts(tab.url, !tabs.scriptsOn(tab.url)) }
        Item("Reader mode", Icons.AutoMirrored.Filled.MenuBook) { PageTools.reader(activity, tab) }
        Item("View page source", Icons.Default.DataObject) { PageTools.source(activity, tab) }
        Item("Print page", Icons.Default.Print) { PageTools.print(activity, tab) }
        if (main != null) {
            Item("Save page", Icons.Default.Save) { PageTools.save(activity, tab) }
            Item("Add to home screen", Icons.Default.AddToHomeScreen) { PageTools.shortcut(activity, tab) }
        }
        Item("Clear website data", Icons.Default.CleaningServices) { activity.ask(Prompt("Clear website data?", "This removes the cookies and data of ${downshark.engine.Media.host(tab.url)}. You will be signed out there.", "Clear") { if (it) PageTools.clearSite(activity, tab) }) }
        Item("Site settings", Icons.Default.Tune) { show(Sheet.SITE) }
        if (main != null) Item("Settings", Icons.Default.Settings) { main.showSettings("Browser settings") }
    }
}

@Composable
private fun Suggestions(icons: Favicons, items: List<Visit>, go: (String) -> Unit) = Surface { Column {
    items.forEach { v -> ListItem({ Text(v.title.ifEmpty { v.url }, maxLines = 1, overflow = TextOverflow.Ellipsis) }, Modifier.clickable { go(v.url) }, leadingContent = { SiteIcon(icons, v.url) }, supportingContent = { Text(v.url, maxLines = 1, overflow = TextOverflow.Ellipsis) }) }
} }

@Composable
private fun FindBar(tab: Tab, close: () -> Unit) {
    var text by remember { mutableStateOf("") }
    Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(text, { text = it; tab.view?.findAllAsync(it) }, Modifier.weight(1f), singleLine = true, label = { Text("Find in page") }, suffix = { Text(tab.matches) })
        IconButton({ tab.view?.findNext(false) }) { Icon(Icons.Default.KeyboardArrowUp, "Previous match") }
        IconButton({ tab.view?.findNext(true) }) { Icon(Icons.Default.KeyboardArrowDown, "Next match") }
        IconButton({ tab.view?.clearMatches(); tab.matches = ""; close() }) { Icon(Icons.Default.Close, "Close search") }
    }
}

@Composable
private fun FoundList(activity: BrowserActivity, tab: Tab, found: List<Found>, onPick: (Found) -> Unit) = LazyColumn(Modifier.padding(bottom = 24.dp)) {
    items(found.map(tab.sniffer::named), key = { it.url }) { f ->
        val detail = f.problem.ifEmpty {
            if (f.kind == Kind.FILE) "${f.mime.ifEmpty { "file" }}  ·  ${bytes(f.size)}"
            else "Stream  ·  " + (f.manifest!!.videos.sortedByDescending { it.height }.map { it.label }.filter { it.isNotEmpty() }.distinct().joinToString().ifEmpty { "single quality" }) +
                f.manifest.expected().let { if (it > 0) "  ·  ≈ ${bytes(it)}" else "" }
        }
        var menu by remember { mutableStateOf(false) }
        ListItem(
            { androidx.compose.material3.Text(f.fileName, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            Modifier.clickable(enabled = f.problem.isEmpty()) { onPick(f) },
            supportingContent = { Column { Text(detail); androidx.compose.material3.Text(f.url, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) } },
            leadingContent = { Icon(if (f.problem.isNotEmpty()) Icons.Default.Lock else if (f.mime.startsWith("audio")) Icons.Default.MusicNote else Icons.Default.Movie, null) },
            trailingContent = {
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, t("More")) }
                    DropdownMenu(menu, { menu = false }) {
                        if (f.problem.isEmpty()) MenuItem("Download", Icons.Default.Download) { menu = false; onPick(f) }
                        MenuItem("Copy download link", Icons.Default.ContentCopy) { menu = false; activity.copy(f.url) }
                        if (f.problem.isEmpty() && f.mime.startsWith("video")) MenuItem("Join with a sound link", Icons.Default.Merge) { menu = false; activity.join = JoinRequest(f.url, found.firstOrNull { it.url != f.url && it.mime.startsWith("audio") }?.url.orEmpty(), f.fileName, f.pageUrl, f.headers) }
                        MenuItem("Share link", Icons.Default.Share) { menu = false; activity.shareText(f.url) }
                    }
                }
            },
        )
    }
}

@Composable
private fun ColumnScope.TabPanel(activity: BrowserActivity, close: () -> Unit) {
    val tabs = activity.tabs
    Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Tabs", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (!activity.app.isPrivate) IconButton({ close(); IncognitoActivity.open(activity) }) { Icon(Icons.Default.VisibilityOff, t("New private tab")) }
        IconButton({ close(); tabs.closeAll() }) { Icon(Icons.Default.DeleteSweep, t("Close all")) }
        IconButton({ tabs.open(activity.app.settings.home); close() }) { Icon(Icons.Default.Add, t("New tab")) }
    }
    HorizontalDivider()
    LazyColumn(Modifier.weight(1f)) {
        items(tabs.all, key = { it.id }) { t ->
            Row(Modifier.fillMaxWidth().background(if (t === tabs.current) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow).clickable { tabs.select(t); close() }.heightIn(min = 56.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                SiteIcon(activity.app.icons, t.url, t.icon); Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    androidx.compose.material3.Text(t.title.ifEmpty { t.url.ifEmpty { t("New tab") } }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    androidx.compose.material3.Text(t.url, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
                IconButton({ tabs.close(t) }) { Icon(Icons.Default.Close, t("Close tab")) }
            }
        }
    }
    HorizontalDivider()
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
        val tab = tabs.current
        IconButton({ tab?.view?.goBack(); close() }, enabled = tab?.canGoBack == true) { Icon(Icons.AutoMirrored.Filled.ArrowBack, t("Back")) }
        IconButton({ tabs.go(activity.app.settings.home); close() }) { Icon(Icons.Default.Home, t("Home page")) }
        IconButton({ tab?.view?.goForward(); close() }, enabled = tab?.canGoForward == true) { Icon(Icons.AutoMirrored.Filled.ArrowForward, t("Forward")) }
    }
}

@Composable
private fun <T> loaded(activity: BrowserActivity, key: Any, read: () -> List<T>): List<T> {
    val version by activity.app.library.version.collectAsState()
    return produceState(emptyList<T>(), key, version) { value = withContext(Dispatchers.IO) { read() } }.value
}

@Composable
private fun ColumnScope.BookmarkList(activity: BrowserActivity, tab: Tab, close: () -> Unit) {
    val library = activity.app.library
    var search by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<Bookmark?>(null) }
    val items = loaded(activity, search) { library.bookmarks(search) }
    Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Bookmarks", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        IconButton({ library.addBookmarks(activity.tabs.all.map { Bookmark(0, it.title, it.url, "Saved tabs") }) }) { Icon(Icons.Default.LibraryAdd, t("Bookmark all tabs")) }
        IconButton({ library.addBookmarks(listOf(Bookmark(0, tab.title, tab.url, ""))) }) { Icon(Icons.Default.Star, t("Add bookmark")) }
    }
    Column(Modifier.weight(1f)) {
        SearchField(search, "Search bookmarks") { search = it }
        if (items.isEmpty()) Text("No bookmarks", Modifier.padding(24.dp))
        LazyColumn {
            items.groupBy { it.folder }.forEach { (folder, list) ->
                if (folder.isNotEmpty()) item(key = "f$folder") { Text(folder, Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall) }
                items(list, key = { it.id }) { b ->
                    ListItem({ Text(b.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, Modifier.clickable { activity.tabs.go(b.url); close() }, leadingContent = { SiteIcon(activity.app.icons, b.url) },
                        supportingContent = { Text(b.url, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingContent = { Row { IconButton({ editing = b }) { Icon(Icons.Default.Edit, "Edit bookmark") }; IconButton({ library.removeBookmark(b.id) }) { Icon(Icons.Default.Delete, "Delete bookmark") } } })
                }
            }
        }
    }
    editing?.let { b ->
        var title by remember(b.id) { mutableStateOf(b.title) }
        var url by remember(b.id) { mutableStateOf(b.url) }
        var folder by remember(b.id) { mutableStateOf(b.folder) }
        AlertDialog({ editing = null }, { TextButton({ library.updateBookmark(b.copy(title = title, url = url.trim(), folder = folder)); editing = null }, enabled = url.isNotBlank()) { Text("Save") } }, title = { Text("Edit bookmark") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Title") }); OutlinedTextField(url, { url = it }, label = { Text("Address") }); OutlinedTextField(folder, { folder = it }, label = { Text("Folder") })
            }
        })
    }
}

@Composable
private fun HistoryList(activity: BrowserActivity, close: () -> Unit) {
    val library = activity.app.library
    var search by remember { mutableStateOf("") }
    val items = loaded(activity, search) { library.history(search) }
    val day = remember { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM) }
    Column(Modifier.fillMaxHeight(0.9f)) {
        SearchField(search, "Search history") { search = it }
        TextButton({ activity.ask(Prompt("Clear history?", "This removes all visited pages. Bookmarks are kept.", "Clear") { if (it) library.clearHistory() }) }, Modifier.padding(horizontal = 8.dp)) { Text("Clear history") }
        if (items.isEmpty()) Text("No history", Modifier.padding(24.dp))
        LazyColumn {
            items.groupBy { day.format(it.time) }.forEach { (date, list) ->
                item(key = "d$date") { Text(date, Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall) }
                items(list, key = { it.url }) { v ->
                    ListItem({ Text(v.title.ifEmpty { v.url }, maxLines = 1, overflow = TextOverflow.Ellipsis) }, Modifier.clickable { activity.tabs.go(v.url); close() }, leadingContent = { SiteIcon(activity.app.icons, v.url) },
                        supportingContent = { Text(v.url, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingContent = { IconButton({ library.removeVisit(v.url) }) { Icon(Icons.Default.Close, "Remove from history") } })
                }
            }
        }
    }
}

@Composable
private fun SiteSettings(activity: BrowserActivity, tab: Tab) {
    val library = activity.app.library
    val version by library.version.collectAsState()
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(downshark.engine.Media.host(tab.url), style = MaterialTheme.typography.titleMedium)
        key(version) {
            Toggle("Block ads", activity.tabs.adsBlockedOn(tab.url)) { activity.tabs.setAdsBlocked(tab.url, it) }
            Toggle("JavaScript", activity.tabs.scriptsOn(tab.url)) { activity.tabs.setScripts(tab.url, it) }
            SitePermission.entries.forEach { p ->
                Choice(p.label.replaceFirstChar(Char::uppercase), listOf("" to "Ask", "allow" to "Allow", "block" to "Block"), library.site(tab.url, p.name).orEmpty()) { library.setSite(tab.url, p.name, it.ifEmpty { null }) }
            }
        }
        HiddenList(activity, tab)
        TextButton({ PageTools.clearSite(activity, tab) }) { Text("Clear this site's cookies and data") }
    }
}

@Composable
private fun SearchField(value: String, label: String, onChange: (String) -> Unit) = OutlinedTextField(value, onChange, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true, label = { Text(label) })
