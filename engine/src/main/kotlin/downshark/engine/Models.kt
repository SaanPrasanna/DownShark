package downshark.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable enum class Kind { FILE, HLS, DASH, TORRENT, PAIR }

@Serializable enum class Status { QUEUED, RUNNING, FINISHING, PAUSED, COMPLETED, FAILED,
    SEEDING,
}

@Serializable
data class Options(
    val connections: Int = 8,
    val speedLimit: Long = 0,
    val wifiOnly: Boolean = false,
    val maxRetries: Int = 5,
    val startAt: Long = 0,
    val priority: Int = 0,
    val checksum: String = "",
    val audioOnly: Boolean = false,
    val extension: String = "",
    val mirrors: List<String> = emptyList(),
    val ignoreHold: Boolean = false,
    val seedPercent: Int = 0,
    val sequential: Boolean = false,
)

@Serializable
class Part(val start: Long, @Volatile var end: Long, @Volatile var done: Long = 0) {
    val next get() = start + done
    val remaining get() = end - next + 1
}

@Serializable
class Record(
    val id: String,
    @Volatile var url: String,
    var headers: Map<String, String> = emptyMap(),
    val pageUrl: String = "",
    var fileName: String,
    var kind: Kind = Kind.FILE,
    var options: Options = Options(),
    var mime: String = "",
    @Volatile var status: Status = Status.QUEUED,
    @Volatile var size: Long = -1,
    var ranges: Boolean = false,
    var etag: String = "",
    var lastModified: String = "",
    @Volatile var parts: List<Part> = emptyList(),
    val videoTrack: String = "",
    val audioTrack: String = "",
    @Volatile var segmentsDone: Int = 0,
    @Volatile var segmentsTotal: Int = 0,
    @Volatile var streamBytes: Long = 0,
    var error: String = "",
    var needsNewLink: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    var output: String = "",
    var folder: String = "",
    var autoName: Boolean = false,
    var autoRetries: Int = 0,
    var retryAt: Long = 0,
    val subtitles: List<Subtitle> = emptyList(),
    var torrentFiles: List<Int> = emptyList(),
    @Volatile var uploaded: Long = 0,
    var savedSize: Long = 0,
    val expected: Long = 0,
    var outputs: List<String> = emptyList(),
) {
    @Transient @Volatile var swarm: Swarm? = null
    @Transient var uploadedBefore: Long = 0
    @Transient var paths: List<String> = emptyList()

    @Transient @Volatile var direct: Mega.Direct? = null
    val sourceUrl get() = direct?.url ?: url
    val local get() = isLocal(url)
    @Transient var subtitleFiles: List<Pair<String, java.io.File>> = emptyList()


    val downloaded: Long
        get() = if (kind == Kind.FILE && parts.isNotEmpty()) parts.sumOf { it.done } else streamBytes
}

fun isLocal(url: String) = url.startsWith("blob:")

data class Snapshot(
    val id: String,
    val fileName: String,
    val url: String,
    val kind: Kind,
    val status: Status,
    val downloaded: Long,
    val size: Long,
    val fraction: Float?,
    val speed: Long,
    val etaSeconds: Long?,
    val error: String,
    val needsNewLink: Boolean,
    val output: String,
    val mime: String,
    val options: Options,
    val pageUrl: String = "",
    val createdAt: Long = 0,
    val folder: String = "",
    val retryAt: Long = 0,
    val waiting: String = "",
    val outputs: List<String> = emptyList(),
    val torrentFiles: List<Int> = emptyList(),
    val swarm: Swarm? = null,
    val position: Int = 0,
    val expected: Long = 0,
)

open class DownloadException(message: String) : Exception(message)
class HttpStatusException(val code: Int, val retryAfterMs: Long?) : DownloadException("Server returned HTTP $code") {
    val linkExpired get() = code == 401 || code == 403 || code == 404 || code == 410
    val throttled get() = code == 429 || code == 503 || code == 509
}
class FileChangedException : DownloadException("The file changed on the server")
class UnsupportedStreamException(message: String) : DownloadException(message)
class ChecksumException : DownloadException("Checksum does not match; the file is damaged or different")
