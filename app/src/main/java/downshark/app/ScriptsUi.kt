package downshark.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

private fun powers(offer: ScriptOffer) = buildList {
    val g = offer.info.grants
    if ("GM_xmlhttpRequest" in g) add(when { "*" in offer.info.connects -> "Load data from any website, with your cookies"; offer.info.connects.isEmpty() -> "Load data from websites you allow, with your cookies"; else -> "Load data, with your cookies, from: " + offer.info.connects.joinToString() })
    if ("GM_setClipboard" in g) add("Change the clipboard")
    if ("GM_openInTab" in g) add("Open new tabs")
    if ("GM_download" in g) add("Offer downloads")
}

@Composable
fun ScriptOfferDialog(activity: MainActivity, offer: ScriptOffer, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember(offer) { mutableStateOf(false) }
    var problem by remember(offer) { mutableStateOf("") }
    AlertDialog({ if (!busy) close() }, {
        Button({
            busy = true; problem = ""
            scope.launch {
                runCatching { activity.app.scripts.install(offer) }
                    .onSuccess { close(); activity.tabs.applyScripts(); activity.toast("Script installed") }
                    .onFailure { problem = it.message ?: "No connection"; busy = false }
            }
        }, enabled = !busy) { Text(if (busy) "Installing" else if (offer.old != null) "Update" else "Install") }
    }, dismissButton = { TextButton(close, enabled = !busy) { Text("Cancel") } }, title = { Text(if (offer.old != null) "Update userscript?" else "Install userscript?") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.Text(offer.info.name, style = MaterialTheme.typography.titleMedium)
            if (offer.info.version.isNotEmpty()) androidx.compose.material3.Text((if (offer.old != null) offer.old.info.version + "  →  " else "") + offer.info.version, style = MaterialTheme.typography.bodySmall)
            if (offer.info.description.isNotEmpty()) androidx.compose.material3.Text(offer.info.description)
            Text("Runs on", style = MaterialTheme.typography.titleSmall)
            androidx.compose.material3.Text(offer.info.sites.take(12).joinToString("\n") + if (offer.info.sites.size > 12) "\n+${offer.info.sites.size - 12}" else "", style = MaterialTheme.typography.bodySmall)
            val can = powers(offer)
            if (can.isNotEmpty()) { Text("It can also", style = MaterialTheme.typography.titleSmall); can.forEach { Text(it, style = MaterialTheme.typography.bodySmall) } }
            Text("A script can read and change everything on these websites, also passwords you type. Install only scripts you trust.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
        }
    })
}

@Composable
fun ScriptSettings(activity: MainActivity) {
    val scripts = activity.app.scripts
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<Script?>(null) }
    var writing by remember { mutableStateOf(false) }
    var looking by remember { mutableStateOf(false) }
    Text("Small scripts that change websites or add functions to them, as in Tampermonkey.", style = MaterialTheme.typography.bodySmall)
    if (scripts.all.isEmpty()) Text("No userscripts yet. Open a script on greasyfork.org and tap Install there.")
    scripts.all.toList().forEach { s ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable { editing = s }) {
                androidx.compose.material3.Text(s.info.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                androidx.compose.material3.Text(listOf(s.info.version, s.info.sites.firstOrNull().orEmpty()).filter { it.isNotEmpty() }.joinToString("  ·  "), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            IconButton({ activity.ask(Prompt("Remove this script?", s.info.name, "Remove") { if (it) { scripts.remove(s); activity.tabs.applyScripts() } }) }) { Icon(Icons.Default.Delete, t("Remove")) }
            Switch(s.enabled, { scripts.enable(s, it); activity.tabs.applyScripts() })
        }
    }
    OutlinedButton({ activity.showBrowser(); activity.tabs.open("https://greasyfork.org/scripts") }) { Text("Find scripts") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ link = "" }) { Text("From link") }
        OutlinedButton({ activity.importScript() }) { Text("From file") }
        OutlinedButton({ writing = true }) { Text("Write") }
    }
    if (scripts.all.isNotEmpty()) OutlinedButton({
        looking = true
        scope.launch {
            val (found, failed) = scripts.updates()
            looking = false
            activity.scriptOffers += found
            if (found.isEmpty()) activity.toast(if (failed == 0) "All scripts are up to date" else "Some scripts could not be checked")
        }
    }, enabled = !looking) { Text(if (looking) "Looking for updates" else "Look for updates") }
    link?.let { value ->
        AlertDialog({ link = null }, { TextButton({ link = null; activity.offerScript(value.trim()) }, enabled = value.trim().startsWith("http")) { Text("Continue") } }, dismissButton = { TextButton({ link = null }) { Text("Cancel") } }, title = { Text("Script link") },
            text = { OutlinedTextField(value, { link = it }, label = { Text("Address ending in .user.js") }, singleLine = true) })
    }
    if (writing) CodeDialog(activity, STARTER, "") { writing = false }
    editing?.let { s -> if (s.code.length > 80_000) { LaunchedEffect(s) { activity.toast("This script is too long to edit here"); editing = null } } else CodeDialog(activity, s.code, s.source) { editing = null } }
}

@Composable
private fun CodeDialog(activity: MainActivity, start: String, source: String, close: () -> Unit) {
    var code by remember { mutableStateOf(start) }
    Dialog({ if (code == start) close() }, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth().weight(1f), label = { Text("Script code") }, textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                Row(Modifier.fillMaxWidth(), Arrangement.End) {
                    TextButton(close) { Text("Cancel") }
                    Button({ if (activity.offerCode(code, source)) close() }, enabled = code != start) { Text("Save") }
                }
            }
        }
    }
}

@Composable
fun ScriptSheet(activity: BrowserActivity, tab: Tab, close: () -> Unit) {
    val scripts = activity.app.scripts
    val here = scripts.all.filter { it.info.runsOn(tab.url) }
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Userscripts on this page", style = MaterialTheme.typography.titleMedium)
        if (here.isEmpty()) Text("No userscript runs here")
        here.forEach { s ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Text(s.info.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Switch(s.enabled, { scripts.enable(s, it); activity.tabs.applyScripts() })
            }
            tab.commands.filter { it.script == s.info.name }.forEach { c ->
                Row(Modifier.fillMaxWidth().clickable { close(); runCatching { c.from.postMessage("{\"command\":${c.id}}") } }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(12.dp)); androidx.compose.material3.Text(c.label)
                }
            }
        }
        (activity as? MainActivity)?.let { main -> TextButton({ close(); main.showSettings("Userscripts") }) { Text("Manage userscripts") } }
    }
}

private val STARTER = """
// ==UserScript==
// @name         My script
// @version      1.0
// @match        https://example.com/*
// @grant        none
// ==/UserScript==

""".trimStart()
