package downshark.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private const val AUTHOR = "Sandun Prasanna"

private sealed interface Line {
    data class Version(val name: String, val date: String) : Line
    data class Section(val name: String) : Line
    data class Change(val title: String, val text: String) : Line
}

private fun changelog(text: String): List<Line> {
    val lines = text.lines().mapNotNull { l ->
        when {
            l.startsWith("## [") -> Line.Version(l.substringAfter('[').substringBefore(']'), l.substringAfter("] - ", ""))
            l.startsWith("### ") -> Line.Section(l.drop(4).trim())
            l.startsWith("- ") -> Regex("^- \\*\\*(.+?)\\*\\*\\s*(.*)$").find(l)?.let { Line.Change(it.groupValues[1], it.groupValues[2]) } ?: Line.Change("", l.drop(2))
            else -> null
        }
    }
    return lines.dropWhile { it !is Line.Version || it.date.isEmpty() }
}

private val LICENCES = listOf(
    "DownShark. Copyright (C) 2026 $AUTHOR. GNU General Public License, version 3" to "LICENSE.txt",
    "AdsBypasser" to "adsbypasser/LICENSE.txt",
    "uBlock Origin helper scripts and filters, AdGuard filters, EasyList and EasyPrivacy (all GPL-3.0, see the text above)" to "licences/filters.txt",
    "libtorrent4j" to "licences/libtorrent4j.txt",
    "libtorrent, with Boost (BSL-1.0) and OpenSSL (Apache-2.0)" to "licences/libtorrent.txt",
    "OkHttp, Kotlin, kotlinx.coroutines, kotlinx.serialization, AndroidX" to "licences/Apache-2.0.txt",
)

private fun licences(assets: android.content.res.AssetManager) = LICENCES.joinToString("\n") { "• " + it.first } + LICENCES.joinToString("") { (name, file) ->
    "\n\n════════════\n$name\n════════════\n\n" + assets.open(file).bufferedReader().use { it.readText() }.trim()
}

@Composable
fun AboutPage(activity: MainActivity, close: () -> Unit) {
    val log = remember { runCatching { activity.assets.open("CHANGELOG.md").bufferedReader().use { changelog(it.readText()) } }.getOrDefault(emptyList()) }
    val version = remember { activity.packageManager.getPackageInfo(activity.packageName, 0).versionName.orEmpty() }
    var licences by remember { mutableStateOf(false) }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, t("Back")) }
                    Text("About", style = MaterialTheme.typography.titleLarge)
                }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp, 8.dp, 20.dp, 24.dp)) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(72.dp).background(Color(0xFF2A2A29), RoundedCornerShape(20.dp)), Alignment.Center) { Image(painterResource(R.drawable.ic_launcher_front), null, Modifier.requiredSize(96.dp)) }
                            Column(Modifier.padding(start = 16.dp)) {
                                androidx.compose.material3.Text("DownShark", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                                androidx.compose.material3.Text(t("Version") + " $version", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                androidx.compose.material3.Text(t("Made by") + " $AUTHOR", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            TextButton({ activity.updater.check() }, enabled = !activity.updater.checking, contentPadding = PaddingValues(0.dp)) { Text(if (activity.updater.checking) "Checking" else activity.updater.release?.let { "Update to ${it.version}" } ?: "Check for updates") }
                            TextButton({ licences = true }, contentPadding = PaddingValues(0.dp)) { Text("Licences") }
                        }
                        SwitchSetting("Show new versions automatically", activity.app.settings::autoUpdate)
                        HorizontalDivider()
                        Text("What's new", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
                    }
                    items(log) { line ->
                        when (line) {
                            is Line.Version -> Row(Modifier.padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.material3.Text(line.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                androidx.compose.material3.Text(line.date, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            is Line.Section -> Text(line.name, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            is Line.Change -> androidx.compose.material3.Text(buildAnnotatedString {
                                if (line.title.isNotEmpty()) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(line.title + " ") }
                                append(line.text)
                            }, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
    val translatedLicences = t("Licences")
    if (licences) PageTextDialog(activity, remember { PageText(translatedLicences, licences(activity.assets), false) }) { licences = false }
}
