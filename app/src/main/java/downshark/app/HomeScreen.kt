package downshark.app

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import downshark.engine.Category
import downshark.engine.Kind
import downshark.engine.isLocal
import downshark.engine.Snapshot
import downshark.engine.Status
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class HomeTab(val label: String) { ALL("ALL"), DOWNLOADING("DOWNLOADING"), FINISHED("FINISHED"), ERROR("ERROR"), SCHEDULED("SCHEDULED"), SCHEDULER("SCHEDULER") }

private enum class Order(val label: String) { DATE_DESC("Date, newest first"), DATE_ASC("Date, oldest first"), NAME_DESC("Name, Z to A"), NAME_ASC("Name, A to Z"), SIZE_DESC("Size, largest first"), SIZE_ASC("Size, smallest first"), CUSTOM("Queue order") }

private enum class Period(val label: String) { TODAY("Today"), YESTERDAY("Yesterday"), WEEK("This week"), MONTH("This month"), YEAR("This year");
    fun has(day: LocalDate, today: LocalDate) = when (this) {
        TODAY -> day == today
        YESTERDAY -> day == today.minusDays(1)
        WEEK -> day >= today.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        MONTH -> day.year == today.year && day.month == today.month
        YEAR -> day.year == today.year
    }
}

private val Snapshot.scheduled get() = status == Status.QUEUED && options.startAt > System.currentTimeMillis()
private val Snapshot.done get() = status == Status.COMPLETED || status == Status.SEEDING
private val Snapshot.type get() = Category.of(fileName)
private fun Snapshot.day() = java.time.Instant.ofEpochMilli(createdAt).atZone(ZoneId.systemDefault()).toLocalDate()

private fun HomeTab.has(d: Snapshot) = when (this) {
    HomeTab.ALL, HomeTab.SCHEDULER -> true
    HomeTab.DOWNLOADING -> !d.done && d.status != Status.FAILED && !d.scheduled
    HomeTab.FINISHED -> d.done
    HomeTab.ERROR -> d.status == Status.FAILED
    HomeTab.SCHEDULED -> d.scheduled
}

private sealed interface Ask {
    class Delete(val items: List<Snapshot>) : Ask
    class Rename(val item: Snapshot) : Ask
    class Link(val item: Snapshot) : Ask
    class Edit(val item: Snapshot) : Ask
    class Files(val item: Snapshot) : Ask
    class Info(val item: Snapshot) : Ask
    class Menu(val item: Snapshot) : Ask
    data object Add : Ask
    data object Batch : Ask
    data object Grab : Ask
    data object Storage : Ask
    data object About : Ask
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(all: List<Snapshot>, activity: MainActivity, checking: Boolean) {
    val app = activity.app
    val manager = app.downloads
    val scope = rememberCoroutineScope()
    var drawer by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf<String?>(null) }
    var order by remember { mutableStateOf(Order.DATE_DESC) }
    var type by remember { mutableStateOf<Category?>(null) }
    var torrents by remember { mutableStateOf(false) }
    var period by remember { mutableStateOf<Period?>(null) }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var ask by remember { mutableStateOf<Ask?>(null) }
    var plus by remember { mutableStateOf(false) }
    val pager = rememberPagerState { HomeTab.entries.size }
    fun resume(action: () -> Unit) { action(); DownloadService.start(activity) }

    val today = LocalDate.now()
    val filtered = remember(all, type, torrents, period, search, today) { all.filter { d ->
        (type == null || d.type == type) && (!torrents || d.kind == Kind.TORRENT) && (period?.has(d.day(), today) ?: true) &&
            (search.isNullOrBlank() || d.fileName.contains(search!!.trim(), true) || d.url.contains(search!!.trim(), true))
    } }
    val counts = remember(filtered) { HomeTab.entries.map { tab -> if (tab == HomeTab.SCHEDULER) 0 else filtered.count { tab.has(it) } } }
    fun sorted(l: List<Snapshot>) = when (order) {
        Order.DATE_DESC -> l.sortedByDescending { it.createdAt }; Order.DATE_ASC -> l.sortedBy { it.createdAt }
        Order.NAME_DESC -> l.sortedByDescending { it.fileName.lowercase() }; Order.NAME_ASC -> l.sortedBy { it.fileName.lowercase() }
        Order.SIZE_DESC -> l.sortedByDescending { maxOf(it.size, it.downloaded) }; Order.SIZE_ASC -> l.sortedBy { maxOf(it.size, it.downloaded) }
        Order.CUSTOM -> l.sortedBy { it.position }
    }
    val shown = sorted(filtered.filter { HomeTab.entries[pager.currentPage].has(it) })
    val chosen = all.filter { it.id in picked }
    BackHandler(search != null) { search = null }
    BackHandler(picked.isNotEmpty()) { picked = emptySet() }
    BackHandler(plus) { plus = false }

    val actions = RowActions(activity, scope, ::resume) { ask = it as Ask? }
    val entrance = rememberEntrance(all.isEmpty())
    val behind = animateFloatAsState(if (drawer) 1f else 0f, Motion.spatial(), label = "behind")
    val aside = if (androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().graphicsLayer { translationX = behind.value * aside * size.width * 0.12f }) {
            Column(Modifier.fillMaxWidth().background(Bars.back).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
                AnimatedContent(if (picked.isNotEmpty()) 2 else if (search != null) 1 else 0, transitionSpec = { barTurn(if (targetState > initialState) 1 else -1) }, label = "bar") { mode -> Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (mode == 2) SelectionBar(chosen, shown, actions, { picked = it }) { ask = Ask.Delete(chosen) }
                    else if (mode == 1) {
                        BarButton(Icons.AutoMirrored.Filled.ArrowBack, "Close search") { search = null }
                        BarSearch(search.orEmpty(), "Search downloads", Modifier.weight(1f)) { if (search != null) search = it }
                        BarButton(Icons.Default.Close, "Clear") { search = "" }
                    } else {
                        BarButton(Icons.Default.Menu, "Open menu") { drawer = true }
                        Column(Modifier.weight(1f).padding(start = 4.dp)) {
                            Text("DownShark", color = Bars.front, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 19.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                            val speed = all.sumOf { it.speed }
                            val filter = listOfNotNull(type?.let { t(it.folder) }, if (torrents) t("Torrents") else null, period?.let { t(it.label) })
                            val line = if (filter.isNotEmpty()) filter.joinToString("  ·  ") else if (speed > 0) "${bytes(speed)}/s" else ""
                            if (line.isNotEmpty()) { if (filter.isEmpty()) Rolling(line, color = Bars.front, style = MaterialTheme.typography.labelSmall) else Text(line, color = Bars.front, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall) }
                        }
                        BarButton(Icons.Default.Search, "Search") { search = "" }
                        Box {
                            var open by remember { mutableStateOf(false) }
                            BarButton(Icons.AutoMirrored.Filled.Sort, "Sort") { open = true }
                            DropdownMenu(open, { open = false }) { Order.entries.forEach { o -> DropdownMenuItem({ Text(o.label) }, { order = o; open = false }, trailingIcon = if (o == order) ({ Icon(Icons.Default.Check, null) }) else null) } }
                        }
                        BarButton(Icons.Default.Public, "Browser") { activity.openBrowser() }
                        BarButton(MagnetIcon, "Add torrent") { activity.openTorrent() }
                        MainMenu(activity, all, { picked = shown.map { it.id }.toSet() }, ::resume) { ask = it as Ask? }
                    }
                } }
                ScrollableTabRow(pager.currentPage, containerColor = Bars.back, contentColor = Bars.front, edgePadding = 0.dp, divider = {},
                    indicator = { p -> if (pager.currentPage < p.size) TabRowDefaults.SecondaryIndicator(Modifier.then(with(TabRowDefaults) { Modifier.tabIndicatorOffset(p[pager.currentPage]) }), color = Bars.mark) }) {
                    HomeTab.entries.forEachIndexed { i, tab ->
                        val count = counts[i]
                        Tab(i == pager.currentPage, { scope.launch { pager.animateScrollToPage(i) } }, Modifier.height(44.dp), selectedContentColor = Bars.mark, unselectedContentColor = Bars.front.copy(alpha = 0.7f)) { Text(t(tab.label) + if (count > 0) " ($count)" else "", fontSize = 13.sp) }
                    }
                }
            }
            if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
            HorizontalPager(pager, Modifier.weight(1f)) { index -> Box(Modifier.fillMaxSize().graphicsLayer {
                val away = kotlin.math.abs(pager.currentPage - index + pager.currentPageOffsetFraction).coerceIn(0f, 1f)
                alpha = 1f - 0.5f * away; scaleX = 1f - 0.06f * away; scaleY = 1f - 0.06f * away
            }) {
                val tab = HomeTab.entries[index]
                if (tab == HomeTab.SCHEDULER) { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { SchedulerSettings(activity) }; return@Box }
                val list = remember(filtered, order, tab) { sorted(filtered.filter { tab.has(it) }) }
                if (list.isEmpty()) { Box(Modifier.fillMaxSize(), Alignment.Center) { Text(if (all.isEmpty()) "No downloads yet. Tap + to add a link, or open the browser." else "No records found", Modifier.padding(32.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }; return@Box }
                val scroll = rememberLazyListState()
                LaunchedEffect(list.first().id) { if (scroll.firstVisibleItemIndex <= 1) scroll.scrollToItem(0) }
                LazyColumn(Modifier.fillMaxSize(), scroll, contentPadding = PaddingValues(bottom = 96.dp)) {
                    itemsIndexed(list, key = { _, d -> d.id }) { i, d ->
                        val source = remember { MutableInteractionSource() }
                        DownloadRow(d, d.id in picked, actions, Modifier.animateItem(Motion.medium(), Motion.spatial(), Motion.fast()).reveal(entrance, i).shrinkOn(source, 0.98f).combinedClickable(
                            source, LocalIndication.current,
                            onLongClickLabel = t("Select"), onLongClick = { picked = picked xor d.id },
                            onClick = { if (picked.isNotEmpty()) picked = picked xor d.id else ask = Ask.Menu(d) },
                        ))
                    }
                }
            } }
        }
        AnimatedVisibility(plus, enter = fadeIn(Motion.medium()), exit = fadeOut(Motion.fast())) { Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.4f)).clickable(onClickLabel = t("Close")) { plus = false }) }
        if (picked.isEmpty()) Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding().padding(16.dp), verticalAlignment = Alignment.Bottom) {
            val globe = remember { MutableInteractionSource() }
            AnimatedVisibility(!plus, enter = fadeIn(Motion.medium()) + scaleIn(Motion.bouncy(), 0.5f), exit = fadeOut(Motion.fast()) + scaleOut(Motion.fast(), 0.5f)) { SmallFloatingActionButton({ activity.openBrowser() }, Modifier.shrinkOn(globe, 0.9f), shape = CircleShape, interactionSource = globe) { Icon(Icons.Default.Public, t("Open browser")) } }
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AnimatedVisibility(plus, enter = fadeIn(Motion.medium()) + scaleIn(Motion.spatial(), 0.5f, TransformOrigin(1f, 1f)) + slideInVertically(Motion.spatial()) { it / 3 }, exit = fadeOut(Motion.fast()) + scaleOut(Motion.medium(), 0.6f, TransformOrigin(1f, 1f))) { Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    @Composable fun More(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, action: () -> Unit) = ExtendedFloatingActionButton({ Text(label) }, { Icon(icon, t(label)) }, { plus = false; action() })
                    More("Add torrent file", MagnetIcon) { activity.openTorrent() }
                    More("Add from clipboard", Icons.Default.ContentPaste) { activity.fromClipboard(ask = true) }
                    More("Add link", Icons.Default.Link) { ask = Ask.Add }
                } }
                val turn = animateFloatAsState(if (plus) 45f else 0f, Motion.bouncy(), label = "plus")
                val add = remember { MutableInteractionSource() }
                FloatingActionButton({ plus = !plus }, Modifier.shrinkOn(add, 0.92f), shape = CircleShape, containerColor = MaterialTheme.colorScheme.primary, interactionSource = add) { Icon(Icons.Default.Add, t(if (plus) "Close" else "Add download"), Modifier.graphicsLayer { rotationZ = turn.value }) }
            }
        }
        SidePanel(drawer, false, { drawer = false }) {
            Drawer(activity, all, type, torrents, period, { drawer = false }) { c, isTorrent, p -> type = c; torrents = isTorrent; period = p; drawer = false }
        }
    }

    val close = { ask = null }
    when (val a = ask) {
        null -> Unit
        is Ask.Menu -> all.firstOrNull { it.id == a.item.id }?.let { RowMenu(it, actions, close) } ?: close()
        is Ask.Delete -> DeleteDialog(activity, a.items) { picked = emptySet(); close() }
        is Ask.Rename -> RenameDialog(activity, a.item, close)
        is Ask.Link -> NewLinkDialog(a.item, close) { url -> resume { manager.replaceLink(a.item.id, url) } }
        is Ask.Edit -> EditDialog(manager, a.item, close)
        is Ask.Files -> TorrentFilesDialog(manager, a.item, close)
        is Ask.Info -> all.firstOrNull { it.id == a.item.id }?.let { InfoDialog(activity, it, close) } ?: close()
        Ask.Add -> AddLinkDialog(activity, close)
        Ask.Batch -> BatchDialog(activity, close)
        Ask.Grab -> AddressDialog("Grabber", "Web page to read", "Continue", close) { activity.grab = it }
        Ask.Storage -> StorageDialog(activity, close)
        Ask.About -> AboutPage(activity, close)
    }
}

private infix fun Set<String>.xor(id: String) = if (id in this) this - id else this + id

private class RowActions(val activity: MainActivity, val scope: kotlinx.coroutines.CoroutineScope, val resume: (() -> Unit) -> Unit, val ask: (Any?) -> Unit) {
    private val app = activity.app
    private val manager = app.downloads

    fun main(d: Snapshot) = when (d.status) {
        Status.QUEUED, Status.RUNNING, Status.SEEDING -> { manager.pause(d.id); Unit }
        Status.PAUSED, Status.FAILED -> resume { manager.resume(d.id) }
        Status.COMPLETED -> activity.open(d)
        Status.FINISHING -> Unit
    }

    fun of(d: Snapshot): List<Pair<String, () -> Unit>> = buildList {
        val single = d.outputs.size <= 1 && d.status != Status.SEEDING
        val open = !d.done && d.status != Status.FINISHING
        fun item(label: String, action: () -> Unit) = add(label to action)
        if (d.done) { item("Open") { activity.open(d) }; item("Share") { activity.share(d) } }
        if (d.status == Status.PAUSED || d.status == Status.FAILED) item("Resume") { resume { manager.resume(d.id) } }
        if (d.status == Status.QUEUED || d.status == Status.RUNNING) item("Pause") { manager.pause(d.id) }
        if (d.status == Status.QUEUED && !d.options.ignoreHold) item("Force start") { resume { manager.setOptions(d.id, d.options.copy(startAt = 0, ignoreHold = true, priority = 9)) } }
        if (d.status == Status.SEEDING) item("Stop sharing") { manager.pause(d.id) }
        if (d.kind == Kind.TORRENT && open) item("Select torrent files") { ask(Ask.Files(d)) }
        if (open && d.kind != Kind.TORRENT && d.kind != Kind.PAIR && !isLocal(d.url)) {
            item("Refresh link") { ask(Ask.Link(d)) }
            if (d.pageUrl.isNotEmpty()) item("Refresh link in browser") { activity.relink = d; activity.showBrowser(); activity.tabs.open(d.pageUrl); activity.toast("Start the download on the page again. It will continue the old one.") }
        }
        if (open && !d.scheduled) item("Add to scheduler") { schedule(d) }
        if (d.scheduled) item("Remove from scheduler") { resume { manager.setOptions(d.id, d.options.copy(startAt = 0)) } }
        if (open) item("Change settings") { ask(Ask.Edit(d)) }
        if (!d.url.startsWith("torrent:") && !isLocal(d.url) && d.status != Status.FINISHING) item("Redownload") { resume { manager.again(d.id) } }
        item("Remove") { ask(Ask.Delete(listOf(d))) }
        if (!d.url.startsWith("torrent:") && !isLocal(d.url)) item("Copy download link") { activity.copy(d.url); activity.toast("Download link copied") }
        if (d.pageUrl.isNotEmpty()) item("Open source page") { activity.showBrowser(); activity.tabs.open(d.pageUrl) }
        if (single && d.status != Status.FINISHING) item("Rename") { ask(Ask.Rename(d)) }
        if (d.status == Status.COMPLETED && single) item("Move to folder") { move(d) }
        if (d.status == Status.COMPLETED && d.type == Category.VIDEO) item("Save sound as file") { sound(d) }
        item("Properties") { ask(Ask.Info(d)) }
    }

    private fun schedule(d: Snapshot) {
        val now = java.util.Calendar.getInstance()
        android.app.DatePickerDialog(activity, { _, y, m, day ->
            android.app.TimePickerDialog(activity, { _, h, min ->
                val at = java.util.Calendar.getInstance().apply { set(y, m, day, h, min, 0) }.timeInMillis
                if (at <= System.currentTimeMillis()) activity.toast("That time has already passed")
                else resume { manager.setOptions(d.id, d.options.copy(startAt = at)); manager.pause(d.id); manager.resume(d.id) }
            }, now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE), true).show()
        }, now.get(java.util.Calendar.YEAR), now.get(java.util.Calendar.MONTH), now.get(java.util.Calendar.DAY_OF_MONTH)).show()
    }

    private fun move(d: Snapshot) = activity.chooseFolder { folder ->
        scope.launch {
            activity.toast("Moving ${d.fileName}")
            runCatching { withContext(Dispatchers.IO) { app.storage.move(d.output, d.fileName, folder).let { it to (app.storage.nameOf(it) ?: d.fileName) } } }
                .onSuccess { (output, name) -> manager.relocate(d.id, name, output, folder); activity.toast("Moved") }
                .onFailure { activity.toast(it.message ?: "Could not move the file") }
        }
    }

    private fun sound(d: Snapshot) {
        activity.toast("Extracting the sound…")
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { app.finisher.extractAudio(d.output, d.fileName, d.folder).let { app.storage.nameOf(it) } } }
            activity.toast(r.fold({ "Saved $it" }, { "Not possible: ${it.message}" }))
        }
    }
}

@Composable
private fun DownloadRow(d: Snapshot, selected: Boolean, actions: RowActions, modifier: Modifier) {
    val tone = Bars.of(d.status)
    val fill = animateColorAsState(tone.copy(alpha = if (d.status == Status.COMPLETED) 0.10f else 0.18f), Motion.medium(), label = "fill")
    val fraction = animateFloatAsState(if (d.status == Status.FAILED) d.fraction?.coerceAtLeast(0.02f) ?: 1f else d.fraction ?: 0f, androidx.compose.animation.core.spring(1f, 12f, 0.0005f), label = "progress")
    val ground = animateColorAsState(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface, Motion.fast(), label = "ground")
    val front = MaterialTheme.colorScheme.onSurface
    val running = animateFloatAsState(if (d.status == Status.RUNNING) 1f else 0f, tween(500, easing = Motion.ease), label = "running")
    Row(modifier.fillMaxWidth()
        .drawBehind {
            drawRect(ground.value)
            if (selected) return@drawBehind
            val w = size.width * fraction.value
            if (running.value < 1f) drawRect(fill.value.copy(alpha = fill.value.alpha * (1f - running.value)), Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - w else 0f, 0f), Size(w, size.height))
            if (running.value > 0f) drawProgress(w, tone, running.value)
        }
        .heightIn(min = 60.dp).padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Swap(selected to if (d.kind == Kind.TORRENT && !d.done) MagnetIcon else iconOf(d.type)) { (on, type) -> Icon(if (on) Icons.Default.CheckCircle else type, null, Modifier.size(30.dp), tint = if (on) MaterialTheme.colorScheme.primary else front.copy(alpha = 0.75f)) }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            androidx.compose.material3.Text(d.fileName, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, lineHeight = 18.sp, color = front)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val (size, state, eta) = describe(d)
                if (size.isNotEmpty()) Text(size, fontSize = 11.sp, color = front, maxLines = 1)
                Text(state, Modifier.weight(1f), fontSize = 11.sp, color = if (selected) front else tone, maxLines = if (d.status == Status.FAILED) 3 else 1)
                if (eta.isNotEmpty()) Text(eta, fontSize = 11.sp, color = front, maxLines = 1)
            }
        }
        val (icon, label) = when (d.status) {
            Status.QUEUED, Status.RUNNING -> Icons.Default.Pause to "Pause"
            Status.PAUSED -> Icons.Default.PlayArrow to "Resume"
            Status.FAILED -> Icons.Default.Refresh to "Retry"
            Status.SEEDING -> Icons.Default.Stop to "Stop sharing"
            Status.COMPLETED -> Icons.Default.FileOpen to "Open"
            Status.FINISHING -> null to ""
        }
        Swap(icon to label) { (icon, label) ->
            if (icon != null) IconButton({ actions.main(d) }) { Icon(icon, t(label), tint = front) }
            else Box(Modifier.size(48.dp), Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
        }
    }
    HorizontalDivider(thickness = 0.5.dp)
}

private fun time(s: Long) = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)

private fun describe(d: Snapshot): Triple<String, String, String> {
    val now = System.currentTimeMillis()
    val amount = if (d.size > 0) "${bytes(d.downloaded)}/${bytes(d.size)}" else if (d.expected > 0) "${bytes(d.downloaded)}/≈${bytes(d.expected)}" else if (d.downloaded > 0) bytes(d.downloaded) else ""
    val percent = d.fraction?.takeIf { it > 0 }?.let { "  (${(it * 100).toInt()}%)" }.orEmpty()
    return when (d.status) {
        Status.QUEUED -> Triple(amount, if (d.scheduled) "${t("Starts")} ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(d.options.startAt)}" else if (d.retryAt > now) "Trying again in ${time((d.retryAt - now) / 1000)}  ·  ${d.error}" else d.waiting.ifEmpty { "Queued" }, "")
        Status.RUNNING -> {
            val swarm = d.swarm
            val state = if (d.kind == Kind.TORRENT && swarm != null) swarm.phase.ifEmpty { "↓ ${bytes(d.speed)}/s  ↑ ${bytes(swarm.uploadSpeed)}/s  ·  ${swarm.peers} peers, ${swarm.seeds} seeds" } else "${bytes(d.speed)}/s$percent"
            Triple(amount, state, d.etaSeconds?.let(::time).orEmpty())
        }
        Status.FINISHING -> Triple(amount, "Saving file", "")
        Status.SEEDING -> Triple(bytes(d.size), "Sharing, ${bytes(d.swarm?.uploaded ?: 0)} uploaded, ${d.swarm?.peers ?: 0} peers", "")
        Status.PAUSED -> Triple(amount, t("Paused") + percent, "")
        Status.COMPLETED -> Triple(bytes(d.downloaded), d.error.ifEmpty { "Finished" }, java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT).format(d.createdAt))
        Status.FAILED -> Triple("", t(d.error) + if (d.needsNewLink) ". ${t("Use Refresh link in the menu.")}" else "", "")
    }
}

@Composable
private fun RowScope.SelectionBar(chosen: List<Snapshot>, shown: List<Snapshot>, actions: RowActions, pick: (Set<String>) -> Unit, delete: () -> Unit) {
    val manager = actions.activity.app.downloads
    val ids = chosen.map { it.id }.toSet()
    BarButton(Icons.Default.Close, "Cancel selection") { pick(emptySet()) }
    Rolling("${chosen.size}", Modifier.weight(1f), color = Bars.front, style = MaterialTheme.typography.titleLarge)
    BarButton(Icons.Default.PlayArrow, "Resume") { actions.resume { ids.forEach { manager.resume(it) } } }
    BarButton(Icons.Default.Pause, "Pause") { chosen.filter { !it.done }.forEach { manager.pause(it.id) } }
    BarButton(Icons.Default.Delete, "Remove", delete)
    BarButton(Icons.Default.ArrowUpward, "Move up") { manager.move(ids, up = true) }
    BarButton(Icons.Default.ArrowDownward, "Move down") { manager.move(ids, up = false) }
    Box {
        var open by remember { mutableStateOf(false) }
        BarButton(Icons.Default.MoreVert, "More") { open = true }
        DropdownMenu(open, { open = false }) {
            @Composable fun Item(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, action: () -> Unit) = MenuItem(label, icon) { open = false; action() }
            Item("Select all", Icons.Default.SelectAll) { pick(shown.map { it.id }.toSet()) }
            Item("Redownload", Icons.Default.Refresh) { actions.resume { chosen.filter { !it.url.startsWith("torrent:") && !isLocal(it.url) }.forEach { manager.again(it.id) } }; pick(emptySet()) }
            Item("Copy download link", Icons.Default.ContentCopy) { actions.activity.copy(chosen.joinToString("\n") { it.url }); pick(emptySet()) }
            Item("Export download links", Icons.Default.FileUpload) { actions.activity.exportLinks(chosen.map { it.url }) }
            if (chosen.size == 1) Item("More actions", Icons.Default.MoreHoriz) { actions.ask(Ask.Menu(chosen[0])); pick(emptySet()) }
        }
    }
}

@Composable
private fun MainMenu(activity: MainActivity, all: List<Snapshot>, selectAll: () -> Unit, resume: (() -> Unit) -> Unit, ask: (Any?) -> Unit) = Box {
    val manager = activity.app.downloads
    var menu by remember { mutableStateOf<String?>(null) }
    BarButton(Icons.Default.MoreVert, "Downloads menu") { menu = "" }
    DropdownMenu(menu != null, { menu = null }) {
        @Composable fun Item(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, action: () -> Unit) = MenuItem(label, icon) { menu = null; action() }
        @Composable fun Group(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector) = MenuItem(label, icon, { Icon(Icons.Default.ChevronRight, null) }) { menu = label }
        @Composable fun Back(label: String) = DropdownMenuItem({ Text(label, style = MaterialTheme.typography.titleSmall) }, { menu = "" }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowBack, t("Back")) })
        when (menu) {
            "Action" -> {
                Back("Action")
                Item("Start all", Icons.Default.PlayArrow) { resume { manager.resumeAll(); all.filter { it.status == Status.FAILED }.forEach { manager.resume(it.id) } } }
                Item("Pause all", Icons.Default.Pause) { manager.pauseAll() }
                Item("Select all", Icons.Default.SelectAll, selectAll)
                Item("Remove all", Icons.Default.Delete) { if (all.isNotEmpty()) ask(Ask.Delete(all)) }
                Item("Remove all finished", Icons.Default.DeleteSweep) { all.filter { it.status == Status.COMPLETED }.forEach { manager.remove(it.id) } }
                Item("Import links from file", Icons.Default.UploadFile) { activity.importLinks() }
            }
            "More tools" -> {
                Back("More tools")
                Item("Batch download", Icons.Default.LibraryAdd) { ask(Ask.Batch) }
                Item("Join video and sound", Icons.Default.Merge) { activity.join = JoinRequest() }
                Item("Userscripts", Icons.Default.Code) { activity.showSettings("Userscripts") }
                Item("Export download links", Icons.Default.FileUpload) { activity.exportLinks(all.map { it.url }) }
                Item("Clear inactive notifications", Icons.Default.NotificationsOff) { activity.getSystemService(android.app.NotificationManager::class.java).activeNotifications.filter { it.tag != null }.forEach { n -> activity.getSystemService(android.app.NotificationManager::class.java).cancel(n.tag, n.id) } }
                Item("Password manager", Icons.Default.Key) { activity.showSettings("Password manager") }
                Item("Storage info", Icons.Default.Storage) { ask(Ask.Storage) }
                Item("Import cookies.txt", Icons.Default.Cookie) { activity.importCookies() }
                Item("Clear browser data and cache", Icons.Default.CleaningServices) { activity.clearBrowser() }
            }
            else -> {
                Group("Action", Icons.Default.Bolt); Group("More tools", Icons.Default.Widgets)
                Item("Download location", Icons.Default.Folder) { activity.showSettings("Download location") }
                Item("Manage ad blocker", Icons.Default.Block) { activity.showSettings("Ad blocker") }
                Item("Grabber", Icons.Default.TravelExplore) { ask(Ask.Grab) }
                Item("Disable battery optimization", Icons.Default.BatteryChargingFull) { runCatching { activity.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
                Item("Settings", Icons.Default.Settings) { activity.showSettings("") }
                Item("Settings search", Icons.Default.Search) { activity.showSettings("", search = true) }
                Item("Export data", Icons.Default.FileUpload) { activity.saveBackup() }
                Item("Import data", Icons.Default.FileDownload) { activity.restoreBackup() }
                Item("Manage open tabs", Icons.Default.Tab) { activity.showBrowser(); activity.showTabs = true }
                Item("About", Icons.Default.Info) { ask(Ask.About) }
            }
        }
    }
}

@Composable
private fun ColumnScope.Drawer(activity: MainActivity, all: List<Snapshot>, type: Category?, torrents: Boolean, period: Period?, close: () -> Unit, filter: (Category?, Boolean, Period?) -> Unit) {
    val app = activity.app
    val s = app.settings
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton({ close(); activity.showSettings("") }) { Icon(Icons.Default.Settings, null); Spacer(Modifier.width(8.dp)); Text("Settings", fontSize = 16.sp) }
        Spacer(Modifier.weight(1f))
        TextButton({ filter(null, false, null) }) { Text("View all") }
    }
    HorizontalDivider()
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        @Composable fun Header(text: String) = Text(text, Modifier.padding(16.dp, 14.dp, 16.dp, 4.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
        @Composable fun Item(label: String, count: Int?, selected: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector, action: () -> Unit) = Row(
            Modifier.fillMaxWidth().background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow).clickable(onClick = action).padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(16.dp)); Text(label, Modifier.weight(1f)); if (count != null) Text("$count", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Header("File type")
        Item("All", all.size, type == null && !torrents, Icons.Default.SelectAll) { filter(null, false, period) }
        Category.entries.forEach { c -> Item(c.folder, all.count { it.type == c }, type == c, iconOf(c)) { filter(c, false, period) } }
        Item("Torrents", all.count { it.kind == Kind.TORRENT }, torrents, MagnetIcon) { filter(null, true, period) }
        Header("Time")
        val today = LocalDate.now()
        Period.entries.forEach { p -> Item(p.label, all.count { p.has(it.day(), today) }, period == p, Icons.Default.DateRange) { filter(type, torrents, if (period == p) null else p) } }
        Header("Quick settings")
        Column(Modifier.padding(horizontal = 16.dp)) {
            SliderSetting("Number of downloads", s::maxActive, 1..10) { app.applySettings() }
            SliderSetting("Number of parts", s::connections, 1..32)
            NumberSetting("Speed limit (KB/s, empty = none)", s::globalLimitKb) { app.applySettings() }
            SwitchSetting("Wi-Fi only", s::wifiOnly)
            SwitchSetting("Use proxy", s::proxyOn) { app.applyProxy() }
        }
        Header("Settings")
        SettingsPages.forEach { (name, icon) -> Item(name, null, false, icon) { close(); activity.showSettings(name) } }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
fun BarSearch(value: String, hint: String, modifier: Modifier, onChange: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BasicTextField(value, onChange, modifier.focusRequester(focus).padding(horizontal = 8.dp), singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = Bars.front), cursorBrush = SolidColor(Bars.front),
        decorationBox = { inner -> Box { if (value.isEmpty()) Text(hint, color = Bars.front.copy(alpha = 0.7f)); inner() } })
}

@Composable
private fun RowMenu(d: Snapshot, actions: RowActions, close: () -> Unit) = AlertDialog(close, {}, title = { androidx.compose.material3.Text(d.fileName, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium) }, text = {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        actions.of(d).forEach { (label, action) -> Text(label, Modifier.fillMaxWidth().clickable { close(); action() }.padding(vertical = 13.dp), style = MaterialTheme.typography.bodyLarge) }
    }
})

@Composable
private fun AddLinkDialog(activity: MainActivity, close: () -> Unit) {
    var link by remember { mutableStateOf("") }
    val good = link.trim().let { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("magnet:") }
    AlertDialog(close, { TextButton({ close(); activity.add(link.trim()) }, enabled = good) { Text("Connect") } }, dismissButton = { TextButton(close) { Text("Cancel") } }, title = { Text("Add link") }, text = {
        OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth(), label = { Text("Download link") }, maxLines = 5, trailingIcon = {
            IconButton({ activity.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(activity)?.let { link = it.toString().trim() } }) { Icon(Icons.Default.ContentPaste, t("Paste")) }
        })
    })
}

@Composable
private fun AddressDialog(title: String, label: String, yes: String, close: () -> Unit, done: (String) -> Unit) {
    var url by remember { mutableStateOf("") }
    AlertDialog(close, { TextButton({ close(); done(url.trim().let { if ("://" in it) it else "https://$it" }) }, enabled = '.' in url) { Text(yes) } }, dismissButton = { TextButton(close) { Text("Cancel") } }, title = { Text(title) }, text = { OutlinedTextField(url, { url = it }, singleLine = true, label = { Text(label) }) })
}

@Composable
private fun DeleteDialog(activity: MainActivity, items: List<Snapshot>, close: () -> Unit) {
    val app = activity.app
    val finished = items.filter { it.done }
    var files by remember { mutableStateOf(false) }
    AlertDialog(close, {
        TextButton({
            items.forEach { app.downloads.remove(it.id) }
            if (files) activity.background {
                val left = finished.flatMap { d -> d.outputs.ifEmpty { listOf(d.output) } }.count { !app.storage.delete(it) && app.storage.exists(it) }
                if (left > 0) withContext(Dispatchers.Main) { activity.toast("The file could not be deleted; only the list entry was removed") }
            }
            close()
        }) { Text("Remove") }
    }, dismissButton = { TextButton(close) { Text("Cancel") } }, title = { Text("Remove?") }, text = {
        Column {
            Text(if (items.size == 1) items[0].fileName else "${items.size} downloads")
            if (finished.size < items.size) Text("The progress of unfinished downloads will be lost.")
            if (finished.isNotEmpty()) Row(Modifier.fillMaxWidth().clickable { files = !files }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) { Checkbox(files, null); Spacer(Modifier.width(12.dp)); Text("Also delete the downloaded files") }
        }
    })
}

@Composable
private fun RenameDialog(activity: MainActivity, d: Snapshot, close: () -> Unit) {
    var name by remember(d.id) { mutableStateOf(d.fileName) }
    AlertDialog(close, {
        TextButton({
            val target = downshark.engine.Media.safeName(name)
            if (d.status != Status.COMPLETED) activity.app.downloads.relocate(d.id, target)
            else activity.background {
                val output = activity.app.storage.rename(d.output, target)?.let { it to (activity.app.storage.nameOf(it) ?: target) }
                if (output != null) activity.app.downloads.relocate(d.id, output.second, output.first) else withContext(Dispatchers.Main) { activity.toast("The file could not be renamed") }
            }
            close()
        }, enabled = name.isNotBlank()) { Text("Rename") }
    }, dismissButton = { TextButton(close) { Text("Cancel") } }, title = { Text("Rename") }, text = { OutlinedTextField(name, { name = it }, label = { Text("File name") }) })
}

@Composable
private fun NewLinkDialog(d: Snapshot, close: () -> Unit, done: (String) -> Unit) {
    var url by remember(d.id) { mutableStateOf("") }
    AlertDialog(close, { TextButton({ done(url.trim()); close() }, enabled = url.trim().startsWith("http")) { Text("Continue") } }, dismissButton = { TextButton(close) { Text("Cancel") } },
        title = { Text("Refresh link") }, text = { Column { Text("Paste a fresh link to the same file. Progress is kept if the server confirms it is unchanged."); OutlinedTextField(url, { url = it }, singleLine = true) } })
}

@Composable
private fun EditDialog(manager: downshark.engine.DownloadManager, d: Snapshot, close: () -> Unit) {
    var limit by remember(d.id) { mutableStateOf((d.options.speedLimit / 1024).takeIf { it > 0 }?.toString().orEmpty()) }
    var connections by remember(d.id) { mutableFloatStateOf(d.options.connections.toFloat()) }
    var wifi by remember(d.id) { mutableStateOf(d.options.wifiOnly) }
    var priority by remember(d.id) { mutableStateOf(d.options.priority > 0) }
    AlertDialog(close, {
        TextButton({ manager.setOptions(d.id, d.options.copy(speedLimit = (limit.toLongOrNull() ?: 0) * 1024, connections = Math.round(connections), wifiOnly = wifi, priority = if (priority) 1 else 0)); close() }) { Text("Save") }
    }, dismissButton = { TextButton(close) { Text("Cancel") } }, title = { Text("Change settings") }, text = {
        Column {
            Text("Number of parts: ${Math.round(connections)}"); Slider(connections, { connections = it }, valueRange = 1f..32f, steps = 30)
            Number("Speed limit (KB/s, empty = none)", limit) { limit = it }
            Toggle("Wi-Fi only", wifi) { wifi = it }
            Toggle("Start before other downloads", priority) { priority = it }
        }
    })
}

@Composable
private fun InfoDialog(activity: MainActivity, d: Snapshot, close: () -> Unit) {
    val place by produceState("", d.folder) { value = withContext(Dispatchers.IO) { activity.app.storage.label(d.folder.ifEmpty { activity.app.settings.folder }) } }
    var sums by remember(d.id) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    AlertDialog(close, { TextButton(close) { Text("OK") } }, title = { Text("Properties") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            @Composable fun Line(label: String, value: String) { if (value.isNotEmpty()) Column { Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary); androidx.compose.foundation.text.selection.SelectionContainer { androidx.compose.material3.Text(value) } } }
            Line("File name", d.fileName)
            Line("Status", t(describe(d).second))
            Line("Size", if (d.size > 0 && !d.done) "${bytes(d.downloaded)} / ${bytes(d.size)}" else bytes(d.downloaded))
            Line("Download location", place)
            Line("Added", java.text.DateFormat.getDateTimeInstance().format(d.createdAt))
            Line("Number of parts", if (d.kind == Kind.TORRENT) "" else "${d.options.connections}")
            Line("Type", d.mime)
            Line("Download link", d.url)
            Line("Web page", d.pageUrl)
            Line("Checksums", sums)
            if (d.status == Status.COMPLETED && d.outputs.size <= 1 && sums.isEmpty()) TextButton({ sums = "…"; scope.launch { sums = withContext(Dispatchers.IO) { runCatching { checksums(activity, d.output) }.getOrDefault("The file could not be read") } } }) { Text("Calculate checksums") }
        }
    })
}

private fun checksums(activity: MainActivity, output: String): String {
    val digests = listOf("MD5", "SHA-1", "SHA-256").map(java.security.MessageDigest::getInstance)
    activity.contentResolver.openInputStream(android.net.Uri.parse(output))!!.use { s -> val b = ByteArray(1 shl 18); while (true) { val n = s.read(b); if (n < 0) break; digests.forEach { it.update(b, 0, n) } } }
    return digests.joinToString("\n") { d -> "${d.algorithm}: " + d.digest().joinToString("") { "%02x".format(it) } }
}

@Composable
private fun StorageDialog(activity: MainActivity, close: () -> Unit) {
    val stat = remember { android.os.StatFs(android.os.Environment.getDataDirectory().path) }
    val temporary by produceState<Long?>(null) { value = withContext(Dispatchers.IO) { java.io.File(activity.filesDir, "downloads/work").walkBottomUp().filter { it.isFile }.sumOf { it.length() } } }
    AlertDialog(close, { TextButton(close) { Text("OK") } }, title = { Text("Storage info") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            LinearProgressIndicator({ 1f - stat.availableBytes.toFloat() / stat.totalBytes }, Modifier.fillMaxWidth())
            Text("${t("Free")}: ${bytes(stat.availableBytes)}"); Text("${t("Total")}: ${bytes(stat.totalBytes)}")
            Text("${t("Unfinished downloads")}: ${temporary?.let(::bytes) ?: "…"}")
        }
    })
}
