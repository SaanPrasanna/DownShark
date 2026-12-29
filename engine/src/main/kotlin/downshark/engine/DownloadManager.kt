package downshark.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

fun interface Finisher {
    suspend fun finish(record: Record, files: List<File>): String
}

@Serializable
data class NewDownload(
    val url: String,
    val fileName: String,
    val kind: Kind = Kind.FILE,
    val headers: Map<String, String> = emptyMap(),
    val pageUrl: String = "",
    val videoTrack: String = "",
    val audioTrack: String = "",
    val options: Options = Options(),
    val folder: String = "",
    val autoName: Boolean = false,
    val subtitles: List<Subtitle> = emptyList(),
    val torrent: String = "",
    val torrentFiles: List<Int> = emptyList(),
    val expected: Long = 0,
    val file: String = "",
)

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadManager(
    private val folder: File,
    val http: Http,
    private val finisher: Finisher,
    private val clock: () -> Long = System::currentTimeMillis,
    initialHold: String = "",
    megaApi: String = Mega.API,
    private val torrentEngine: suspend () -> Unit = {},
) {
    private val serial: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + serial)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val index = File(folder, "downloads.json")
    private val records = LinkedHashMap<String, Record>()
    private val jobs = HashMap<String, Job>()
    private val limiters = HashMap<String, RateLimiter>()
    private val speeds = HashMap<String, Speed>()
    private var ticker: Job? = null

    val probe = Probe(http)
    val globalLimiter = RateLimiter()
    val streams = StreamDownloader(http, probe, globalLimiter)
    private val files = FileDownloader(http, probe, globalLimiter)
    private val mega = Mega(http, megaApi)
    val torrents by lazy { Torrents(http).also { it.settings = torrentSettings } }
    @Volatile var torrentSettings = TorrentSettings()
        set(value) { field = value; if (usesTorrents) scope.launch(Dispatchers.IO) { torrents.settings = value } }
    @Volatile private var usesTorrents = false
    fun proxyChanged() = act {
        if (usesTorrents) withContext(Dispatchers.IO) { torrents.networkChanged() }
        records.values.filter { it.status == Status.RUNNING && it.kind != Kind.TORRENT }.forEach { stop(it, Status.QUEUED) }
    }
    suspend fun lookUp(magnet: String): TorrentMeta = withContext(Dispatchers.IO) { openTorrents(); torrents.metadata(magnet) }
    private suspend fun openTorrents() { torrentEngine(); usesTorrents = true }

    @Volatile var maxActive = 3
        set(value) { field = value.coerceIn(1, 10); act {} }

    @Volatile var autoRetries = 0
    @Volatile var autoRetryDelayMs = 60_000L
    @Volatile var autoRetryAlways = false

    private val saving = Mutex()
    private var hold = initialHold
    private var ready = false
    private var online = true
    private var unmetered = true

    private val state = MutableStateFlow<List<Snapshot>>(emptyList())
    val downloads: StateFlow<List<Snapshot>> = state

    val loaded: Job = scope.launch {
        folder.mkdirs()
        var readable = true
        val saved = withContext(Dispatchers.IO) {
            if (!index.exists()) emptyList()
            else runCatching { json.decodeFromString(ListSerializer(Record.serializer()), index.readText()) }.getOrElse {
                index.copyTo(File(folder, "downloads.broken.json"), overwrite = true)
                readable = false
                emptyList()
            }
        }
        saved.forEach {
            if (it.status == Status.RUNNING || it.status == Status.FINISHING) it.status = Status.QUEUED
            records[it.id] = it
        }
        if (readable) withContext(Dispatchers.IO) {
            File(folder, "work").listFiles()?.filter { it.name !in records }?.forEach { it.deleteRecursively() }
        }
        ready = true
        publish()
        wake()
    }

    fun add(new: NewDownload): String = addAll(listOf(new)).single()

    suspend fun unfinished(): List<NewDownload> = withContext(serial) { records.values.toList().filter { it.status != Status.COMPLETED && it.status != Status.SEEDING && !it.url.startsWith("torrent:") && !it.local }.map {
        NewDownload(it.url, it.fileName, it.kind, it.headers.filterKeys { k -> !k.equals("Cookie", true) && !k.equals("Authorization", true) }, it.pageUrl, it.videoTrack, it.audioTrack, it.options, "", it.autoName, it.subtitles, torrentFiles = it.torrentFiles)
    } }

    fun addAll(items: List<NewDownload>, paused: Boolean = false): List<String> {
        val ids = items.map { UUID.randomUUID().toString() }
        act { items.zip(ids).forEach { (new, id) -> create(new, id); if (paused) records[id]!!.status = Status.PAUSED } }
        return ids
    }

    private suspend fun create(new: NewDownload, id: String) {
        val rec = Record(
                id = id, url = new.url, headers = new.headers, pageUrl = new.pageUrl,
                fileName = Media.safeName(new.fileName).ifEmpty { "download" }, kind = new.kind,
                videoTrack = new.videoTrack, audioTrack = new.audioTrack, options = new.options, folder = new.folder, autoName = new.autoName, subtitles = new.subtitles, torrentFiles = new.torrentFiles, expected = new.expected,
            )
        if (new.torrent.isNotEmpty()) withContext(Dispatchers.IO) {
            val file = File(new.torrent)
            runCatching { work(id).mkdirs(); file.copyTo(File(work(id), "meta.torrent")) }
            file.delete()
        }
        if (new.file.isNotEmpty()) withContext(Dispatchers.IO) { take(rec, File(new.file)) }
        records[id] = rec
    }

    private fun take(rec: Record, from: File) {
        val to = File(work(rec.id).apply { mkdirs() }, "file")
        if (!from.renameTo(to)) runCatching { from.copyTo(to, overwrite = true) }
        from.delete()
        val size = to.length()
        if (size == 0L) { rec.status = Status.FAILED; rec.error = "The page gave an empty file"; return }
        rec.size = size; rec.ranges = true; rec.parts = listOf(Part(0, size - 1, size))
    }

    fun pause(id: String) = act { records[id]?.let { if (it.status == Status.SEEDING) endSeeding(it) else if (it.status in ACTIVE) stop(it, Status.PAUSED) } }

    private suspend fun endSeeding(rec: Record) {
        rec.status = Status.COMPLETED
        jobs.remove(rec.id)?.cancelAndJoin()
        withContext(Dispatchers.IO) { work(rec.id).deleteRecursively() }
    }

    fun setTorrentFiles(id: String, files: List<Int>) = act {
        val rec = records[id] ?: return@act
        if (rec.status == Status.COMPLETED || rec.status == Status.SEEDING || rec.status == Status.FINISHING) return@act
        val running = rec.status == Status.RUNNING
        if (running) stop(rec, Status.QUEUED)
        rec.torrentFiles = files
    }

    suspend fun torrentMeta(id: String): TorrentMeta? = withContext(Dispatchers.IO) { File(work(id), "meta.torrent").takeIf { it.exists() }?.let { runCatching { torrentEngine(); Torrents.parse(it.readBytes()) }.getOrNull() } }

    fun resume(id: String) = act {
        records[id]?.let {
            if (it.status == Status.PAUSED || it.status == Status.FAILED) {
                it.status = Status.QUEUED; it.error = ""; it.needsNewLink = false; it.retryAt = 0; it.autoRetries = 0
            }
        }
    }

    fun pauseAll() = act { records.values.filter { it.status in ACTIVE && it.status != Status.SEEDING }.forEach { stop(it, Status.PAUSED) } }
    fun resumeAll() = act { records.values.filter { it.status == Status.PAUSED }.forEach { it.status = Status.QUEUED } }

    fun remove(id: String) = act {
        val rec = records[id] ?: return@act
        stop(rec, Status.PAUSED)
        records.remove(id); limiters.remove(id); speeds.remove(id)
        withContext(Dispatchers.IO) { work(id).deleteRecursively() }
    }

    fun replaceLink(id: String, url: String, headers: Map<String, String>? = null) = act {
        val rec = records[id] ?: return@act
        stop(rec, Status.PAUSED)
        rec.url = url
        if (headers != null) rec.headers = headers
        rec.error = ""; rec.needsNewLink = false; rec.retryAt = 0; rec.autoRetries = 0; rec.status = Status.QUEUED
    }

    fun relocate(id: String, fileName: String, output: String? = null, folder: String? = null) = act {
        val rec = records[id] ?: return@act
        rec.fileName = Media.safeName(fileName).ifEmpty { rec.fileName }
        output?.let { rec.output = it }
        folder?.let { rec.folder = it }
    }

    fun move(ids: Set<String>, up: Boolean) = act {
        val order = records.values.toMutableList()
        val range = if (up) 1 until order.size else order.size - 2 downTo 0
        for (i in range) {
            val other = if (up) i - 1 else i + 1
            if (order[i].id in ids && order[other].id !in ids) order[i] = order.set(other, order[i])
        }
        records.clear()
        order.forEach { records[it.id] = it }
    }

    fun again(id: String) = act {
        val rec = records[id]?.takeIf { !it.local } ?: return@act
        create(NewDownload(rec.url, rec.fileName, rec.kind, rec.headers, rec.pageUrl, rec.videoTrack, rec.audioTrack, rec.options.copy(startAt = 0), rec.folder, false, rec.subtitles, torrentFiles = rec.torrentFiles, expected = rec.expected), UUID.randomUUID().toString())
    }

    fun setOptions(id: String, options: Options) = act {
        val rec = records[id] ?: return@act
        val restart = rec.options.connections != options.connections && rec.status == Status.RUNNING
        rec.options = options
        limiters[id]?.bytesPerSecond = options.speedLimit
        if (restart) stop(rec, Status.QUEUED)
    }

    fun setHold(reason: String) = act {
        hold = reason
        records.values.filter { (it.status == Status.RUNNING || it.status == Status.SEEDING) && !allowed(it) }.forEach { stop(it, Status.QUEUED) }
    }

    fun nextStart(): Long? {
        val queued = state.value.filter { it.status == Status.QUEUED }
        if (queued.isEmpty() || state.value.any { it.status == Status.RUNNING || it.status == Status.FINISHING }) return null
        return queued.minOf { maxOf(it.options.startAt, it.retryAt) }.takeIf { it > clock() }
    }

    fun setNetwork(online: Boolean, unmetered: Boolean) = act {
        this.online = online; this.unmetered = unmetered
        records.values.filter { (it.status == Status.RUNNING || it.status == Status.SEEDING) && !allowed(it) }.forEach { stop(it, Status.QUEUED) }
    }

    suspend fun shutdown() {
        loaded.join()
        withContext(serial) {
            jobs.values.toList().forEach { it.cancelAndJoin() }
            save()
        }
        scope.coroutineContext[Job]!!.cancelAndJoin()
    }

    private fun act(block: suspend () -> Unit): Job = scope.launch {
        loaded.join()
        block()
        save(); publish(); wake()
    }

    private suspend fun stop(rec: Record, status: Status) {
        if (rec.status == Status.SEEDING && status == Status.QUEUED) { jobs.remove(rec.id)?.cancelAndJoin(); return }
        if (rec.status in ACTIVE) rec.status = status
        jobs.remove(rec.id)?.cancelAndJoin()
    }

    private fun allowed(rec: Record) = blockedBy(rec).isEmpty()

    private fun blockedBy(rec: Record): String = when {
        rec.local -> ""
        !online -> "Waiting for a connection"
        rec.options.wifiOnly && !unmetered -> "Waiting for Wi-Fi"
        hold.isNotEmpty() && !rec.options.ignoreHold -> hold
        else -> ""
    }

    private fun wake() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            var ticks = 0
            while (true) {
                startEligible()
                if (++ticks % 4 == 0) save()
                publish()
                if (records.values.none { it.status in ACTIVE }) { ticker = null; break }
                delay(500)
            }
            save()
        }
    }

    private fun startEligible() {
        records.values.filter { it.status == Status.SEEDING && it.id !in jobs && allowed(it) }.forEach { rec -> track(rec, scope.launch { seed(rec, attached = false) }) }
        val free = maxActive - records.values.count { it.status == Status.RUNNING || it.status == Status.FINISHING }
        if (free <= 0) return
        records.values
            .filter { it.status == Status.QUEUED && it.id !in jobs && it.options.startAt <= clock() && it.retryAt <= clock() && allowed(it) }
            .sortedWith(compareByDescending<Record> { it.options.priority })
            .take(free)
            .forEach { rec ->
                rec.status = Status.RUNNING
                track(rec, scope.launch { execute(rec) })
            }
    }

    private fun track(rec: Record, job: Job) {
        jobs[rec.id] = job
        job.invokeOnCompletion { scope.launch { if (jobs[rec.id] === job) jobs.remove(rec.id) } }
    }

    private suspend fun seed(rec: Record, attached: Boolean) {
        try {
            openTorrents()
            withContext(Dispatchers.IO) { torrents.seed(rec, work(rec.id), attached) }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { rec.error = describe(e) }
        rec.status = Status.COMPLETED
        withContext(Dispatchers.IO) { work(rec.id).deleteRecursively() }
        save(); publish()
    }

    private suspend fun execute(rec: Record) {
        try {
            val dir = work(rec.id)
            val limiter = limiters.getOrPut(rec.id) { RateLimiter() }.apply { bytesPerSecond = rec.options.speedLimit }
            val parts = withContext(Dispatchers.IO) {
                dir.mkdirs()
                if (rec.kind == Kind.FILE) {
                    prepare(rec)
                    if (dir.usableSpace < rec.size - rec.downloaded) throw DownloadException("Not enough free storage")
                }
                if (rec.kind == Kind.FILE) {
                    val file = File(dir, "file")
                    files.run(rec, file, limiter)
                    if (rec.direct?.key?.matches(file) == false) { synchronized(rec) { rec.parts = emptyList() }; throw ChecksumException() }
                    verify(rec, file)
                    listOf(file)
                } else if (rec.kind == Kind.TORRENT) {
                    rec.swarm = Swarm(phase = "Getting the torrent engine")
                    try { openTorrents() } finally { rec.swarm = null }
                    val files = torrents.run(rec, dir, keep = rec.options.seedPercent > 0)
                    rec.paths = files.map { it.first }
                    files.map { it.second }
                } else streams.run(rec, dir, limiter)
            }
            if (rec.status != Status.RUNNING) return
            rec.status = Status.FINISHING
            publish()
            val missing = withContext(Dispatchers.IO) { subtitles(rec, dir, parts) }
            val output = withContext(Dispatchers.IO) { finisher.finish(rec, parts) }
            rec.output = output
            rec.error = if (missing.isEmpty()) "" else "Subtitles not available: ${missing.joinToString()}"
            rec.status = Status.COMPLETED
            rec.headers = rec.headers.filterKeys { !it.equals("Cookie", true) && !it.equals("Authorization", true) }
            if (rec.kind == Kind.TORRENT && rec.options.seedPercent > 0) {
                rec.status = Status.SEEDING
                save(); publish()
                seed(rec, attached = true)
                return
            }
            save()
            withContext(Dispatchers.IO) { dir.deleteRecursively() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnsatisfiedLinkError) {
            rec.error = "Torrents are not supported on this device"; rec.status = Status.FAILED
        } catch (e: Exception) {
            rec.error = describe(e)
            val expired = e is HttpStatusException && e.linkExpired && rec.direct == null
            val temporary = e is IOException || e is HttpStatusException && !expired || autoRetryAlways
            if (temporary && rec.autoRetries < autoRetries) {
                rec.autoRetries++
                rec.retryAt = clock() + autoRetryDelayMs
                rec.status = Status.QUEUED
            } else {
                rec.status = Status.FAILED
                rec.needsNewLink = expired
            }
        }
        save(); publish()
    }

    private suspend fun subtitles(rec: Record, dir: File, parts: List<File>): List<String> {
        if (rec.subtitles.isEmpty()) return emptyList()
        val start = if (rec.kind == Kind.HLS) Subtitles.videoStart(parts.first()) else 0.0
        val failed = mutableListOf<String>()
        rec.subtitleFiles = rec.subtitles.mapIndexedNotNull { i, s ->
            try {
                val file = File(dir, "subtitle$i.srt")
                file.writeText(Subtitles.download(http, s.url, rec.headers, rec.url, start))
                s.label to file
            } catch (e: CancellationException) { throw e } catch (e: Exception) { failed += s.label; null }
        }
        return failed
    }

    private suspend fun prepare(rec: Record) {
        if (Mega.isLink(rec.url)) {
            val direct = mega.resolve(rec.url)
            rec.direct = direct
            if (rec.size != direct.size) synchronized(rec) { rec.size = direct.size; rec.parts = emptyList() }
            rec.ranges = true
            if (rec.autoName) { rec.fileName = direct.name; rec.autoName = false }
            return
        }
        if (rec.parts.isNotEmpty() && rec.size > 0) return
        val info = probe.run(rec.url, rec.headers)
        if (info.kind == Kind.HLS || info.kind == Kind.DASH) { rec.kind = info.kind; return }
        if (Media.host(info.url) in setOf("drive.usercontent.google.com", "accounts.google.com") && info.mime == "text/html")
            throw DownloadException("Google Drive refused this file. It may be private, or was downloaded too often today")
        if (rec.autoName && info.fileName.isNotEmpty()) { rec.fileName = info.fileName; rec.autoName = false }
        rec.size = info.size; rec.ranges = info.ranges; rec.etag = info.etag
        rec.lastModified = info.lastModified; rec.mime = info.mime
    }

    private fun verify(rec: Record, file: File) {
        val expected = rec.options.checksum.trim().lowercase()
        if (expected.isEmpty()) return
        val algorithm = when (expected.length) {
            32 -> "MD5"; 40 -> "SHA-1"; 64 -> "SHA-256"
            else -> throw DownloadException("Checksum must be MD5, SHA-1 or SHA-256")
        }
        val digest = MessageDigest.getInstance(algorithm)
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != expected) {
            synchronized(rec) { rec.parts = emptyList() }
            throw ChecksumException()
        }
    }

    private fun describe(e: Exception) = when {
        e is HttpStatusException && e.linkExpired -> "The link has expired or access was refused (HTTP ${e.code})"
        e is DownloadException -> e.message.orEmpty()
        e is IOException -> "Network or storage error: ${e.message ?: e.javaClass.simpleName}"
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun work(id: String) = File(folder, "work/$id")

    private suspend fun save() = saving.withLock {
        if (!ready) return@withLock
        val text = records.values.joinToString(",", "[", "]") { rec -> synchronized(rec) { json.encodeToString(Record.serializer(), rec) } }
        withContext(Dispatchers.IO) {
            try {
                val temp = File(folder, "downloads.json.tmp")
                temp.writeText(text)
                Files.move(temp.toPath(), index.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: IOException) {
                System.err.println("The download list could not be saved: $e")
            }
        }
    }

    private class Speed(var bytes: Long, var at: Long, var value: Double = 0.0)

    private fun publish() {
        val now = System.nanoTime()
        state.value = records.values.mapIndexed { position, rec ->
            val bytes = rec.downloaded
            val speed = speeds.getOrPut(rec.id) { Speed(bytes, now) }
            val elapsed = (now - speed.at) / 1e9
            if (rec.status != Status.RUNNING) { speed.value = 0.0; speed.bytes = bytes; speed.at = now }
            else if (elapsed >= 0.4) {
                val current = (bytes - speed.bytes).coerceAtLeast(0) / elapsed
                speed.value = if (speed.value == 0.0) current else speed.value * 0.7 + current * 0.3
                speed.bytes = bytes; speed.at = now
            }
            val perSecond = speed.value.toLong()
            val fraction = when {
                rec.status == Status.COMPLETED -> 1f
                rec.status == Status.SEEDING -> 1f
                rec.kind == Kind.TORRENT -> if (rec.size > 0) bytes.toFloat() / rec.size else null
                rec.kind != Kind.FILE && rec.segmentsTotal > 0 -> rec.segmentsDone.toFloat() / rec.segmentsTotal
                rec.kind == Kind.FILE && rec.size > 0 -> bytes.toFloat() / rec.size
                else -> null
            }
            val left = when {
                (rec.kind == Kind.FILE || rec.kind == Kind.TORRENT) && rec.size > 0 -> rec.size - bytes
                fraction != null && fraction > 0.02f -> (bytes / fraction - bytes).toLong()
                else -> -1
            }
            Snapshot(
                rec.id, rec.fileName, rec.url, rec.kind, rec.status, if (rec.status == Status.COMPLETED && rec.savedSize > 0) rec.savedSize else bytes, rec.size, fraction, perSecond,
                if (perSecond > 0 && left >= 0 && rec.status == Status.RUNNING) left / perSecond else null,
                rec.error, rec.needsNewLink, rec.output, rec.mime, rec.options, rec.pageUrl, rec.createdAt, rec.folder, rec.retryAt, if (rec.status == Status.QUEUED) blockedBy(rec) else "", rec.outputs, rec.torrentFiles, rec.swarm, position,
                if (rec.kind == Kind.FILE || rec.kind == Kind.TORRENT) 0 else if (fraction != null && fraction > 0.1f) (bytes / fraction).toLong() else maxOf(rec.expected, bytes),
            )
        }.asReversed()
    }

    private companion object { val ACTIVE = setOf(Status.QUEUED, Status.RUNNING, Status.FINISHING, Status.SEEDING) }
}
