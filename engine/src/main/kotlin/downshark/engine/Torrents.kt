package downshark.engine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.AnnounceEntry
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.ErrorCode
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.Vectors
import org.libtorrent4j.swig.add_torrent_params
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.settings_pack
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

data class TorrentFile(val index: Int, val path: String, val size: Long)
class TorrentMeta(val name: String, val size: Long, val files: List<TorrentFile>, val data: ByteArray)

data class Swarm(val peers: Int = 0, val seeds: Int = 0, val uploaded: Long = 0, val uploadSpeed: Long = 0, val phase: String = "")

data class TorrentSettings(
    val uploadLimit: Long = 0,
    val downloadLimit: Long = 0,
    val maxPeers: Int = 200,
    val port: Int = 6881,
    val discovery: Boolean = true,
    val portMapping: Boolean = true,
    val extraTrackers: List<String> = emptyList(),
)

class Torrents(private val http: Http) {
    private val session = SessionManager(false)
    private val lock = Any()
    private val lookups = Mutex()
    private var users = 0
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<ByteArray?>>()

    @Volatile var settings = TorrentSettings()
        set(value) { field = value; synchronized(lock) { if (users > 0) session.applySettings(pack()) } }

    fun networkChanged() = synchronized(lock) { if (users > 0) { session.applySettings(pack()); session.reopenNetworkSockets() } }

    init {
        val types = intArrayOf(AlertType.SAVE_RESUME_DATA.swig(), AlertType.SAVE_RESUME_DATA_FAILED.swig())
        session.addListener(object : AlertListener {
            override fun types() = types
            override fun alert(alert: Alert<*>) {
                when (alert) {
                    is SaveResumeDataAlert -> waiting.remove("save" + alert.handle().infoHash().toHex())?.complete(runCatching { AddTorrentParams.writeResumeDataBuf(alert.params()) }.getOrNull())
                    is TorrentAlert<*> -> waiting.remove("save" + alert.handle().infoHash().toHex())?.complete(null)
                }
            }
        })
    }

    private fun pack(): SettingsPack {
        val s = settings
        val proxy = http.proxy
        val socks = proxy?.socks == true
        val discover = s.discovery && proxy == null || s.discovery && socks
        fun int(t: settings_pack.int_types) = t.swigValue()
        fun bool(t: settings_pack.bool_types) = t.swigValue()
        fun str(t: settings_pack.string_types) = t.swigValue()
        return SettingsPack().apply {
            listenInterfaces("0.0.0.0:${s.port},[::]:${s.port}")
            setString(str(settings_pack.string_types.user_agent), "DownShark")
            uploadRateLimit(s.uploadLimit.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            downloadRateLimit(s.downloadLimit.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            connectionsLimit(s.maxPeers.coerceIn(10, 1000))
            activeDownloads(100); activeSeeds(100); activeLimit(200)
            setInteger(int(settings_pack.int_types.min_reconnect_time), 10)
            setEnableDht(discover)
            setEnableLsd(s.discovery && proxy == null)
            setBoolean(bool(settings_pack.bool_types.enable_upnp), s.portMapping && proxy == null)
            setBoolean(bool(settings_pack.bool_types.enable_natpmp), s.portMapping && proxy == null)
            val login = proxy != null && proxy.user.isNotEmpty()
            setInteger(int(settings_pack.int_types.proxy_type), when { proxy == null -> 0; socks -> if (login) 3 else 2; else -> if (login) 5 else 4 })
            setString(str(settings_pack.string_types.proxy_hostname), proxy?.host.orEmpty())
            setInteger(int(settings_pack.int_types.proxy_port), proxy?.port ?: 0)
            setString(str(settings_pack.string_types.proxy_username), proxy?.user.orEmpty())
            setString(str(settings_pack.string_types.proxy_password), proxy?.password.orEmpty())
            setBoolean(bool(settings_pack.bool_types.proxy_hostnames), true)
            setBoolean(bool(settings_pack.bool_types.proxy_peer_connections), true)
            setBoolean(bool(settings_pack.bool_types.proxy_tracker_connections), true)
        }
    }

    private fun acquire() = synchronized(lock) {
        if (users++ == 0) session.start(SessionParams(pack()))
    }

    private fun release() = synchronized(lock) { if (--users == 0) session.stop() }

    suspend fun metadata(magnet: String): TorrentMeta = lookups.withLock {
        val dir = java.nio.file.Files.createTempDirectory("magnet").toFile()
        acquire()
        var handle: TorrentHandle? = null
        try {
            val params = try { AddTorrentParams.parseMagnetUri(magnet) } catch (e: IllegalArgumentException) { throw DownloadException("This magnet link is not valid") }
            params.setTrackers(params.trackers + settings.extraTrackers.filter { it !in params.trackers })
            params.savePath = dir.path
            params.flags = TorrentFlags.UPDATE_SUBSCRIBE.or_(TorrentFlags.DEFAULT_DONT_DOWNLOAD)
            session.find(params.infoHashes.best)?.let { running ->
                if (running.status().hasMetadata()) return@withLock parse(resumeData(running) ?: throw java.io.IOException("The file list could not be read"))
            }
            handle = add(params)
            while (!handle.status().hasMetadata()) delay(200)
            val data = resumeData(handle) ?: throw java.io.IOException("The file list could not be read")
            parse(data)
        } finally {
            withContext(NonCancellable) { try { handle?.let { remove(it) } } finally { release(); dir.deleteRecursively() } }
        }
    }

    private fun add(params: AddTorrentParams): TorrentHandle {
        val error = ErrorCode(error_code())
        if (params.infoHashes.best.let { session.find(it) } != null) throw DownloadException("This torrent is already running")
        val handle = SessionHandle(session.swig()).addTorrent(params, error)
        if (error.isError) throw DownloadException("The torrent could not be started: ${error.message}")
        return handle
    }

    private suspend fun remove(handle: TorrentHandle) {
        if (!handle.isValid) return
        val hash = handle.infoHash()
        session.remove(handle)
        withTimeoutOrNull(5_000) { while (session.find(hash) != null) delay(50) }
    }

    suspend fun run(rec: Record, dir: File, keep: Boolean): List<Pair<String, File>> {
        val meta = File(dir, "meta.torrent")
        if (!meta.exists()) {
            rec.swarm = Swarm(phase = "Looking for the file list")
            val data = if (rec.url.startsWith("magnet:")) metadata(rec.url).data
                else http.execute(http.request(rec.url, rec.headers, rec.url)) { r -> r.requireSuccess(); r.body!!.bytes() }
            parse(data)
            meta.writeBytes(data)
        }
        val info = parse(meta.readBytes())
        if (rec.autoName) { rec.fileName = Media.safeName(info.name); rec.autoName = false }
        val wanted = info.files.filter { rec.torrentFiles.isEmpty() || it.index in rec.torrentFiles }
        rec.size = wanted.sumOf { it.size }
        if (dir.usableSpace < rec.size - rec.streamBytes) throw DownloadException("Not enough free storage")
        acquire()
        var handle: TorrentHandle? = null
        var done = false
        try {
            handle = open(rec, dir, meta)
            var ticks = 0
            while (true) {
                val status = handle.status(true)
                if (status.errorCode().isError) throw java.io.IOException("Torrent: ${status.errorCode().message}")
                update(rec, status)
                val checking = status.state() == TorrentStatus.State.CHECKING_FILES || status.state() == TorrentStatus.State.CHECKING_RESUME_DATA
                if (!checking && status.totalWantedDone() >= status.totalWanted() && (status.isFinished || status.isSeeding)) break
                if (++ticks % 40 == 0) save(handle, dir)
                delay(500)
            }
            save(handle, dir)
            done = true
        } finally {
            if (!done || !keep) withContext(NonCancellable) { close(rec, handle, dir) }
        }
        return wanted.map { it.path to File(dir, "data/" + it.path) }
    }

    suspend fun seed(rec: Record, dir: File, attached: Boolean) {
        val meta = File(dir, "meta.torrent")
        if (!attached) acquire()
        var handle: TorrentHandle? = null
        try {
            handle = if (attached) session.find(params(meta.readBytes()).infoHashes.best) else open(rec, dir, meta)
            var ticks = 0
            while (handle != null && rec.size > 0 && rec.uploaded < rec.size * rec.options.seedPercent / 100) {
                update(rec, handle.status(true))
                if (++ticks % 60 == 0) save(handle, dir)
                delay(500)
            }
        } finally { withContext(NonCancellable) { close(rec, handle, dir) } }
    }

    private suspend fun open(rec: Record, dir: File, meta: File): TorrentHandle = lookups.withLock {
        val data = File(dir, "data").apply { mkdirs() }
        val params = File(dir, "resume").takeIf { it.exists() }?.let { runCatching { params(it.readBytes()) }.getOrNull() } ?: params(meta.readBytes())
        val ti = params.torrentInfo
        val priorities = Array(ti.numFiles()) { if (rec.torrentFiles.isEmpty() || it in rec.torrentFiles) Priority.DEFAULT else Priority.IGNORE }
        params.savePath = data.path
        params.flags = if (rec.options.sequential) TorrentFlags.SEQUENTIAL_DOWNLOAD.or_(TorrentFlags.UPDATE_SUBSCRIBE) else TorrentFlags.UPDATE_SUBSCRIBE
        if (rec.url.startsWith("magnet:")) runCatching { AddTorrentParams.parseMagnetUri(rec.url).peers() }.getOrNull()?.let { named -> params.peers((params.peers() + named).distinctBy { it.toString() }) }
        val handle = add(params)
        handle.prioritizeFiles(priorities)
        handle.setDownloadLimit(rec.options.speedLimit.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        val known = handle.trackers().map { it.url() }.toSet()
        val extra = magnetTrackers(rec.url) + if (ti.isPrivate) emptyList() else settings.extraTrackers
        extra.distinct().filter { it !in known }.forEach { handle.addTracker(AnnounceEntry(it)) }
        rec.uploadedBefore = rec.uploaded - handle.status(true).totalPayloadUpload()
        handle
    }

    private fun update(rec: Record, s: TorrentStatus) {
        rec.streamBytes = s.totalWantedDone()
        rec.uploaded = rec.uploadedBefore + s.totalPayloadUpload()
        rec.swarm = Swarm(s.numPeers(), s.numSeeds(), rec.uploaded, s.uploadPayloadRate().toLong(), when (s.state()) {
            TorrentStatus.State.CHECKING_FILES, TorrentStatus.State.CHECKING_RESUME_DATA -> "Checking files"
            else -> ""
        })
    }

    private suspend fun resumeData(handle: TorrentHandle): ByteArray? {
        if (!handle.isValid) return null
        val key = "save" + handle.infoHash().toHex()
        val answer = CompletableDeferred<ByteArray?>()
        waiting[key] = answer
        handle.saveResumeData(TorrentHandle.FLUSH_DISK_CACHE.or_(TorrentHandle.SAVE_INFO_DICT))
        return withTimeoutOrNull(10_000) { answer.await() }.also { waiting.remove(key) }
    }

    private suspend fun save(handle: TorrentHandle, dir: File) {
        val data = resumeData(handle) ?: return
        val temp = File(dir, "resume.tmp")
        temp.writeBytes(data)
        java.nio.file.Files.move(temp.toPath(), File(dir, "resume").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    private suspend fun close(rec: Record, handle: TorrentHandle?, dir: File) {
        try {
            if (handle != null && handle.isValid) {
                update(rec, handle.status(true))
                handle.pause()
                save(handle, dir)
                remove(handle)
            }
        } finally {
            rec.swarm = null
            release()
        }
    }

    companion object {
        private fun params(data: ByteArray): AddTorrentParams {
            val bytes = Vectors.bytes2byte_vector(data)
            fun attempt(read: (error_code) -> add_torrent_params): AddTorrentParams? {
                val error = error_code()
                return runCatching { AddTorrentParams(read(error)) }.getOrNull()?.takeIf { error.value() == 0 && it.torrentInfo?.isValid == true }
            }
            return attempt { add_torrent_params.load_torrent_buffer(bytes, it) } ?: attempt { libtorrent.read_resume_data_ex(bytes, it) } ?: throw DownloadException("This is not a valid torrent file")
        }

        fun parse(data: ByteArray): TorrentMeta {
            val owner = params(data)
            val info = owner.torrentInfo
            val files = info.files()
            val list = (0 until files.numFiles()).filter { !files.padFileAt(it) }.map { TorrentFile(it, files.filePath(it).replace('\\', '/'), files.fileSize(it)) }
            if (list.isEmpty() || list.any { f -> f.path.startsWith("/") || f.path.split('/').any { it == ".." } }) throw DownloadException("This is not a valid torrent file")
            return TorrentMeta(info.name(), list.sumOf { it.size }, list, data).also {
                java.lang.ref.Reference.reachabilityFence(owner)
            }
        }

        fun magnetTrackers(url: String) = parameters(url, "tr")
        fun magnetName(url: String) = parameters(url, "dn").firstOrNull().orEmpty()
        private fun parameters(url: String, name: String) =
            if (!url.startsWith("magnet:?")) emptyList()
            else url.removePrefix("magnet:?").split('&').filter { it.substringBefore('=').substringBefore('.') == name }.mapNotNull { p -> runCatching { URLDecoder.decode(p.substringAfter('='), "UTF-8") }.getOrNull() }
    }
}
