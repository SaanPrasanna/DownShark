package downshark.app

import androidx.compose.animation.ExitTransition
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.Alignment
import android.webkit.CookieManager
import android.webkit.WebStorage
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.reflect.KMutableProperty0

val SettingsPages = listOf(
    "General settings" to Icons.Default.Settings, "Download location" to Icons.Default.Folder, "Automation" to Icons.Default.AutoMode, "Scheduler" to Icons.Default.Schedule,
    "Notification settings" to Icons.Default.Notifications, "Retry settings" to Icons.Default.Refresh, "Proxy settings" to Icons.Default.VpnLock, "Torrent settings" to MagnetIcon,
    "Browser settings" to Icons.Default.Public, "Ad blocker" to Icons.Default.Block, "Userscripts" to Icons.Default.Extension, "Private DNS" to Icons.Default.Dns, "Password manager" to Icons.Default.Key, "Backup" to Icons.Default.Save,
)

private val Query = compositionLocalOf { "" }
@Composable private fun wanted(label: String): Boolean = Query.current.let { q -> q.isBlank() || label.contains(q.trim(), true) || t(label).contains(q.trim(), true) }
@Composable private fun Note(text: String) { if (Query.current.isBlank()) Text(text, style = MaterialTheme.typography.bodySmall) }
@Composable private fun SettingButton(label: String, onClick: () -> Unit) { if (wanted(label)) OutlinedButton(onClick) { Text(label) } }

@Composable private fun Pick(label: String, options: List<Pair<String, String>>, value: String, onChange: (String) -> Unit) { if (wanted(label)) Choice(label, options, value, onChange) }
@Composable private fun Flip(label: String, value: Boolean, onChange: (Boolean) -> Unit) { if (wanted(label)) Toggle(label, value, onChange) }

@Composable
fun SettingsScreen(activity: MainActivity) {
    val page = activity.page
    var search by remember { mutableStateOf(if (activity.searchSettings) "" else null) }
    fun back() { if (search != null) { search = null; activity.searchSettings = false } else if (page.isNotEmpty()) activity.page = "" else activity.showHome() }
    BackHandler { back() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().background(Bars.back).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            BarButton(Icons.AutoMirrored.Filled.ArrowBack, "Back") { back() }
            if (search != null) BarSearch(search!!, "Settings search", Modifier.weight(1f)) { search = it }
            else {
                AnimatedContent(page.ifEmpty { "Settings" }, Modifier.weight(1f).padding(start = 8.dp), transitionSpec = { barTurn(if (targetState == "Settings") -1 else 1) }, label = "title") { Text(it, Modifier.fillMaxWidth(), color = Bars.front, style = MaterialTheme.typography.titleLarge) }
                BarButton(Icons.Default.Search, "Settings search") { search = "" }
            }
        }
        val query = search.orEmpty()
        val listScroll = rememberScrollState()
        val entrance = rememberEntrance()
        AnimatedContent(page to query.isBlank(), transitionSpec = {
            val way = if (initialState.first.isEmpty()) 1 else -1
            pageTurn(way)
        }, label = "page") { (page, listed) -> Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).verticalScroll(if (page.isEmpty() && listed) listScroll else rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))) {
            if (listed && page.isEmpty()) SettingsPages.forEachIndexed { i, (name, icon) ->
                Row(Modifier.reveal(entrance, i).fillMaxWidth().clickable { search = null; activity.searchSettings = false; activity.page = name }.padding(20.dp, 16.dp), verticalAlignment = Alignment.CenterVertically) { Icon(icon, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(24.dp)); Text(name, style = MaterialTheme.typography.bodyLarge) }
                HorizontalDivider(thickness = 0.5.dp)
            } else CompositionLocalProvider(Query provides query) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    (if (listed) listOf(page) else SettingsPages.map { it.first }).forEach { key(it) { Page(it, activity) } }
                }
            }
        } }
    }
}

@Composable
private fun Page(name: String, activity: MainActivity) = when (name) {
    "General settings" -> GeneralSettings(activity)
    "Download location" -> LocationSettings(activity)
    "Automation" -> AutomationSettings(activity)
    "Scheduler" -> SchedulerSettings(activity)
    "Notification settings" -> NotificationSettings(activity)
    "Retry settings" -> RetrySettings(activity)
    "Proxy settings" -> ProxySettingsPage(activity)
    "Torrent settings" -> TorrentSettingsPage(activity)
    "Browser settings" -> BrowserSettings(activity)
    "Ad blocker" -> AdSettings(activity)
    "Userscripts" -> if (Query.current.isBlank()) ScriptSettings(activity) else Unit
    "Private DNS" -> DnsSettings(activity)
    "Password manager" -> LoginSettings(activity)
    else -> BackupSettings(activity)
}

@Composable
private fun GeneralSettings(activity: MainActivity) {
    val app = activity.app
    val s = app.settings
    var theme by remember { mutableStateOf(s.theme) }
    Pick("Theme", listOf("" to "Same as the phone", "light" to "Light", "dark" to "Dark", "black" to "Black"), theme) { theme = it; s.theme = it; activity.restyle() }
    var accent by remember { mutableStateOf(s.accent) }
    Pick("Colour", Palette.names, accent) { accent = it; s.accent = it; activity.restyle() }
    var language by remember { mutableStateOf(s.language) }
    Pick("Language", listOf("" to "Same as the phone") + Language.available, language) { language = it; s.language = it; activity.restyle() }
    SwitchSetting("Darken web pages in dark mode", s::darkPages) { activity.restyle() }
    SliderSetting("Number of downloads", s::maxActive, 1..10) { app.applySettings() }
    SliderSetting("Number of parts", s::connections, 1..32)
    NumberSetting("Total speed limit (KB/s, empty = none)", s::globalLimitKb) { app.applySettings() }
    SwitchSetting("Wi-Fi only", s::wifiOnly)
    SwitchSetting("Skip download editor", s::skipEditor)
    SwitchSetting("Offer links copied to the clipboard", s::clipboard)
    SwitchSetting("Keep the screen on while the app is open", s::keepScreenOn) { activity.applyScreen() }
}

@Composable
private fun LocationSettings(activity: MainActivity) {
    val app = activity.app
    val s = app.settings
    var folder by remember { mutableStateOf(s.folder) }
    val label by produceState("", folder) { value = withContext(Dispatchers.IO) { app.storage.label(folder) } }
    if (Query.current.isBlank()) Text("Download folder: $label")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingButton("Choose folder or SD card") { activity.chooseFolder { s.folder = it; folder = it } }
        if (folder.isNotEmpty()) TextButton({ s.folder = ""; folder = "" }) { Text("Use default") }
    }
    SwitchSetting("Sort files into folders by type", s::categories)
    ChoiceSetting("When the file already exists", s::duplicates, Duplicates.entries.map { it.name to it.label })
}

@Composable
private fun AutomationSettings(activity: MainActivity) {
    val app = activity.app
    val s = app.settings
    SwitchSetting("Remove finished downloads from the list (files stay)", s::removeFinished)
    SwitchSetting("Only download while charging", s::onlyCharging) { app.applySettings() }
    SliderSetting("Stop below battery percent (0 = off)", s::minBattery, 0..90) { app.applySettings() }
}

@Composable
fun SchedulerSettings(activity: MainActivity) {
    val app = activity.app
    val s = app.settings
    var scheduled by remember { mutableStateOf(s.scheduleOn) }
    Flip("Only download during set hours", scheduled) { scheduled = it; s.scheduleOn = it; app.applySettings() }
    if (scheduled) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { TimeSetting("From", s::scheduleFrom) { app.applySettings() }; TimeSetting("To", s::scheduleTo) { app.applySettings() } }
        var days by remember { mutableIntStateOf(s.scheduleDays) }
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
            java.time.DayOfWeek.entries.forEachIndexed { i, d -> FilterChip(days shr i and 1 == 1, { days = days xor (1 shl i); s.scheduleDays = days; app.applySettings() }, { Text(d.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault())) }) }
        }
        if (!app.conditions.exact()) {
            if (Query.current.isBlank()) Text("Android does not allow this app to start at an exact time yet. Without it, a notification stays visible while downloads wait.")
            SettingButton("Allow alarms") { if (android.os.Build.VERSION.SDK_INT >= 31) activity.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:" + activity.packageName))) }
        }
    }
}

@Composable
private fun NotificationSettings(activity: MainActivity) {
    val app = activity.app
    val s = app.settings
    SwitchSetting("Tell me when a download is finished", s::notifyDone)
    SwitchSetting("Tell me when a download fails", s::notifyFailed)
    SettingButton("Sound and vibration") { Alerts.openSettings(activity) }
}

@Composable
private fun RetrySettings(activity: MainActivity) {
    val app = activity.app
    val s = app.settings
    SliderSetting("Tries per connection problem", s::retries, 0..20)
    SliderSetting("Restart failed downloads, times", s::autoRetries, 0..50) { app.applySettings() }
    NumberSetting("Minutes between restarts", s::autoRetryMinutes) { app.applySettings() }
    SwitchSetting("Also retry when the server says the file is gone (uses more data)", s::autoRetryAlways) { app.applySettings() }
}

@Composable
private fun ProxySettingsPage(activity: MainActivity) {
    val app = activity.app
    val s = app.settings
    SwitchSetting("Use proxy", s::proxyOn) { app.applyProxy() }
    var type by remember { mutableStateOf(s.proxyType) }
    Pick("Proxy type", listOf("" to "No proxy", "http" to "HTTP", "socks" to "SOCKS5"), type) { type = it; s.proxyType = it; app.applyProxy() }
    if (type.isNotEmpty()) {
        TextSetting("Server", s::proxyHost) { app.applyProxy() }
        NumberSetting("Port", s::proxyPort) { app.applyProxy() }
        TextSetting("User name (optional)", s::proxyUser) { app.applyProxy() }
        var password by remember { mutableStateOf("") }
        PasswordField(password) { password = it; s.proxyPassword = Vault.seal(it); app.applyProxy() }
        Note("Used for web pages and downloads. If the proxy fails, nothing is sent directly.")
        if (type == "socks") Note("Android cannot send a user name to a SOCKS5 proxy for web pages, only for downloads. If your proxy needs a login, use an HTTP proxy to browse.")
    }
}

@Composable
private fun TorrentSettingsPage(activity: MainActivity) {
    val app = activity.app
    val s = app.settings
    NumberSetting("Upload limit (KB/s, 0 = none)", s::torrentUploadKb) { app.applySettings() }
    NumberSetting("Keep sharing until this % is uploaded (0 = stop when finished)", s::seedPercent)
    NumberSetting("Connections to other people", s::torrentPeers) { app.applySettings() }
    NumberSetting("Port", s::torrentPort) { app.applySettings() }
    SwitchSetting("Find people without a tracker (DHT and local network)", s::torrentDiscovery) { app.applySettings() }
    SwitchSetting("Ask the router to open the port", s::torrentMapping) { app.applySettings() }
    TextSetting("Extra trackers", s::torrentTrackers) { app.applySettings() }
    Note("While a torrent downloads, its parts are also uploaded to others, and they can see your IP address.")
}

@Composable
private fun BrowserSettings(activity: MainActivity) {
    val app = activity.app
    val s = app.settings
    TextSetting("Home page", s::home)
    ChoiceSetting("Search engine", s::search, listOf("https://www.google.com/search?q=" to "Google", "https://duckduckgo.com/?q=" to "DuckDuckGo", "https://www.bing.com/search?q=" to "Bing", "https://www.startpage.com/sp/search?query=" to "Startpage"))
    SwitchSetting("Address bar at the bottom", s::addressAtBottom)
    SwitchSetting("Allow pop-ups that pages open by themselves", s::popups)
    SwitchSetting("Allow third-party cookies", s::thirdPartyCookies)
    SwitchSetting("Save history", s::saveHistory)
    SwitchSetting("Clear history and cookies on exit", s::clearOnExit)
    SwitchSetting("Block screenshots in private tabs", s::secureIncognito)
    SwitchSetting("Capture audio and video", s::capture)
    SettingButton("Clear browser data") { activity.clearBrowser() }
    SettingButton("Import cookies.txt") { activity.importCookies() }
}

@Composable
private fun AdSettings(activity: MainActivity) {
    val app = activity.app
    val s = app.settings
    val scope = rememberCoroutineScope()
    SwitchSetting("Block ads and trackers", s::adBlock)
    SwitchSetting("AdsBypasser: skip waiting pages", s::bypass) { activity.tabs.applyBypass() }
    Note("Works on the sites AdsBypasser knows. Turn it off if one of them stops working.")
    if (!wanted("Block list")) return
    var rules by remember { mutableIntStateOf(app.ads.size) }
    androidx.compose.runtime.LaunchedEffect(Unit) { app.ads.prepare(); while (rules == 0) { kotlinx.coroutines.delay(300); rules = app.ads.size } }
    var updating by remember { mutableStateOf(app.ads.updating) }
    androidx.compose.runtime.LaunchedEffect(updating) { while (updating) { kotlinx.coroutines.delay(500); rules = app.ads.size; updating = app.ads.updating } }
    if (Query.current.isBlank()) Text(if (rules == 0) "The filters are being loaded." else "$rules filters" + if (app.ads.updated > 0) ", updated " + java.text.DateFormat.getDateInstance().format(app.ads.updated) else "")
    Note("Uses EasyList, EasyPrivacy, uBlock and AdGuard filters. They are updated every three days while you use the browser.")
    TextSetting("Extra filter list address (optional)", s::adListUrl)
    OutlinedButton({
        updating = true
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { app.ads.update(s.adListUrl.trim()) } }.onSuccess { failed -> activity.toast(if (failed == 0) "Filters updated" else "Updated, but some lists could not be loaded") }.onFailure { activity.toast("Could not update the filters: ${it.message}") }
            rules = app.ads.size; updating = false
        }
    }, enabled = !updating) { Text(if (updating) "Updating" else "Update filters") }
    var custom by remember { mutableStateOf(app.ads.custom()) }
    OutlinedTextField(custom, { custom = it }, Modifier.fillMaxWidth(), label = { Text("My filters or blocked sites, one per line") }, maxLines = 6)
    TextButton({ scope.launch { withContext(Dispatchers.IO) { app.ads.setCustom(custom) }; rules = app.ads.size; activity.toast("Saved") } }) { Text("Save my list") }
}

@Composable
private fun LoginSettings(activity: MainActivity) {
    val app = activity.app
    var locks by remember { mutableStateOf(app.settings.lockPasswords) }
    if (locks && !activity.unlocked) {
        if (Query.current.isBlank()) {
            Text("Your saved logins are locked.")
            Button({ Lock.check(activity, "Open saved logins") { activity.unlocked = true } }) { Text("Unlock") }
        }
        return
    }
    Flip("Lock with fingerprint or screen lock", locks) { on -> Lock.check(activity, if (on) "Lock saved logins" else "Remove the lock") { activity.unlocked = true; locks = on; app.settings.lockPasswords = on } }
    Note("The lock hides this page. Saved logins are still used by themselves on their sites.")
    Note("For sites that ask for a user name and password in a pop-up, such as file hosts.")
    var shown by remember { mutableStateOf<String?>(null) }
    shown?.let { host ->
        val login = remember(host) { app.library.login(host) }
        AlertDialog({ shown = null }, { TextButton({ login?.let { activity.copySecret(it.second) }; shown = null }) { Text("Copy password") } }, dismissButton = { TextButton({ shown = null }) { Text("Close") } }, title = { androidx.compose.material3.Text(host) },
            text = { Column { androidx.compose.material3.Text(login?.first.orEmpty()); if (login == null) Text("This password can no longer be read") else androidx.compose.material3.Text(login.second, style = MaterialTheme.typography.titleMedium) } },
            properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn))
    }
    val version by app.library.version.collectAsState()
    val logins = remember(version) { app.library.logins() }
    if (Query.current.isBlank()) logins.forEach { (host, user) -> Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { androidx.compose.material3.Text("$host  ·  $user", Modifier.weight(1f)); TextButton({ if (activity.unlocked) shown = host else Lock.check(activity, "Show the password") { activity.unlocked = true; shown = host } }) { Text("Show") }; TextButton({ app.library.removeLogin(host) }) { Text("Remove") } } }
    var adding by remember { mutableStateOf(false) }
    SettingButton("Add login") { adding = true }
    if (adding) {
        var host by remember { mutableStateOf("") }; var user by remember { mutableStateOf("") }; var password by remember { mutableStateOf("") }
        AlertDialog({ adding = false }, { TextButton({ app.library.saveLogin(if ("://" in host) downshark.engine.Media.host(host) else host, user, password); adding = false }, enabled = host.isNotBlank() && user.isNotBlank()) { Text("Save") } }, title = { Text("Add login") }, text = {
            Column { OutlinedTextField(host, { host = it }, label = { Text("Site, for example files.com") }, singleLine = true); OutlinedTextField(user, { user = it }, label = { Text("User name") }, singleLine = true); PasswordField(password) { password = it } }
        })
    }
}

@Composable
private fun DnsSettings(activity: MainActivity) {
    val app = activity.app
    val s = app.settings
    val scope = rememberCoroutineScope()
    var choice by remember { mutableStateOf(s.dns) }
    var own by remember { mutableStateOf(s.dnsAddress) }
    var testing by remember { mutableStateOf(false) }
    fun use(next: String) {
        if (next.isEmpty()) { s.dns = ""; app.applyProxy(); activity.tabs.reload(); return }
        testing = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { (DnsChoice.make(next, own) ?: error("The address must start with https://")).lookup("example.com") } }
            testing = false
            result.onSuccess { s.dnsAddress = own.trim(); s.dns = next; app.applyProxy(); activity.tabs.reload(); activity.toast("Private DNS is on") }
                .onFailure { choice = s.dns; activity.toast("This DNS service does not answer: ${it.message}") }
        }
    }
    Pick("DNS service", DnsChoice.options, choice) { choice = it; if (it != DnsChoice.OWN) use(it) }
    if (choice == DnsChoice.OWN) {
        OutlinedTextField(own, { own = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Address, for example https://dns.example.com/dns-query") })
        SettingButton("Use this address") { use(DnsChoice.OWN) }
    }
    if (testing) LinearProgressIndicator(Modifier.fillMaxWidth())
    Note("DNS turns a website name into its address. With this, your internet provider cannot read or block those questions. It only works inside DownShark and needs no VPN.")
    Note("It opens sites that are blocked by name only. Your provider can still see which site you connect to. Torrents do not use it.")
    if (s.proxyOn && s.proxyType.isNotEmpty()) Note("You use a proxy, so the proxy looks up the names and this setting waits.")
}

@Composable
private fun BackupSettings(activity: MainActivity) {
    Note("Contains settings, bookmarks, history, site choices and unfinished links. Passwords and cookies are left out.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { SettingButton("Create backup") { activity.saveBackup() }; SettingButton("Restore backup") { activity.restoreBackup() } }
}

@Composable
fun SwitchSetting(label: String, property: KMutableProperty0<Boolean>, changed: () -> Unit = {}) {
    if (!wanted(label)) return
    var value by remember { mutableStateOf(property.get()) }
    Toggle(label, value) { value = it; property.set(it); changed() }
}

@Composable
fun SliderSetting(label: String, property: KMutableProperty0<Int>, range: IntRange, changed: () -> Unit = {}) {
    if (!wanted(label)) return
    var value by remember { mutableIntStateOf(property.get()) }
    Column {
        Text("$label: $value")
        Slider(value.toFloat(), { value = it.roundToInt() }, onValueChangeFinished = { property.set(value); changed() }, valueRange = range.first.toFloat()..range.last.toFloat(), steps = range.last - range.first - 1)
    }
}

@Composable
fun NumberSetting(label: String, property: KMutableProperty0<Int>, changed: () -> Unit = {}) {
    if (!wanted(label)) return
    var value by remember { mutableStateOf(property.get().takeIf { it > 0 }?.toString().orEmpty()) }
    Number(label, value) { value = it; property.set(it.toIntOrNull() ?: 0); changed() }
}

@Composable
fun TimeSetting(label: String, property: KMutableProperty0<Int>, changed: () -> Unit) {
    var value by remember { mutableIntStateOf(property.get()) }
    val context = androidx.compose.ui.platform.LocalContext.current
    OutlinedButton({ android.app.TimePickerDialog(context, { _, h, m -> value = h * 60 + m; property.set(value); changed() }, value / 60, value % 60, true).show() }) { Text("$label ${Conditions.clock(value)}") }
}

@Composable
fun TextSetting(label: String, property: KMutableProperty0<String>, changed: () -> Unit = {}) {
    if (!wanted(label)) return
    var value by remember { mutableStateOf(property.get()) }
    OutlinedTextField(value, { value = it; property.set(it.trim()); changed() }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(label) })
}

@Composable
fun ChoiceSetting(label: String, property: KMutableProperty0<String>, options: List<Pair<String, String>>, changed: () -> Unit = {}) {
    if (!wanted(label)) return
    var value by remember { mutableStateOf(property.get()) }
    Choice(label, options, value) { value = it; property.set(it); changed() }
}
