package downshark.engine

data class Track(
    val id: String,
    val video: Boolean,
    val height: Int = 0,
    val bandwidth: Long = 0,
    val label: String = "",
    val group: String = "",
    val playlist: String? = null,
    val segments: List<Segment> = emptyList(),
    val default: Boolean = false,
    val bytes: Long = 0,
)

data class Key(val uri: String, val iv: ByteArray?)

data class Segment(
    val url: String,
    val offset: Long = 0,
    val length: Long = -1,
    val key: Key? = null,
    val sequence: Long = 0,
    val init: Boolean = false,
)

data class Manifest(val videos: List<Track>, val audios: List<Track>, val seconds: Double = 0.0, val subtitles: List<Subtitle> = emptyList()) {
    fun pickVideo(id: String): Track? =
        videos.firstOrNull { it.id == id } ?: videos.maxWithOrNull(compareBy({ it.height }, { it.bandwidth }))

    fun pickAudio(id: String, video: Track?): Track? {
        val candidates = if (video != null && video.group.isNotEmpty()) audios.filter { it.group == video.group } else audios
        return candidates.firstOrNull { it.id == id }
            ?: candidates.maxWithOrNull(compareBy({ it.default }, { it.bandwidth }))
    }

    fun chosen(video: String, audio: String, audioOnly: Boolean): List<Track> {
        val picture = if (audioOnly && audios.isNotEmpty()) null else pickVideo(video)
        return listOfNotNull(picture, pickAudio(audio, picture)).distinctBy { it.id }
    }

    fun expected(video: String = "", audio: String = "", audioOnly: Boolean = false): Long =
        chosen(video, audio, audioOnly).let { list -> if (list.any { it.bytes <= 0 }) 0 else list.sumOf { it.bytes } }
}

object Hls {
    private val ATTRIBUTE = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")

    private fun attributes(line: String): Map<String, String> =
        ATTRIBUTE.findAll(line.substringAfter(':', "")).associate { it.groupValues[1] to it.groupValues[2].trim('"') }

    fun isMaster(text: String) = text.contains("#EXT-X-STREAM-INF")

    fun parseMaster(text: String, base: String): Manifest {
        val videos = mutableListOf<Track>()
        val audios = mutableListOf<Track>()
        val subtitles = mutableListOf<Subtitle>()
        var pending: Map<String, String>? = null
        for (line in text.lineSequence().map(String::trim)) {
            when {
                line.startsWith("#EXT-X-MEDIA:") -> {
                    val a = attributes(line)
                    val uri = a["URI"]
                    if (a["TYPE"] == "SUBTITLES" && uri != null) subtitles += Subtitle(a["NAME"] ?: a["LANGUAGE"] ?: "Subtitles", Media.resolve(base, uri))
                    if (a["TYPE"] == "AUDIO" && uri != null) {
                        val url = Media.resolve(base, uri)
                        audios += Track(url, false, label = a["NAME"] ?: a["LANGUAGE"].orEmpty(), group = a["GROUP-ID"].orEmpty(), playlist = url, default = a["DEFAULT"] == "YES")
                    }
                }
                line.startsWith("#EXT-X-STREAM-INF:") -> pending = attributes(line)
                line.isNotEmpty() && !line.startsWith("#") -> pending?.let { a ->
                    val url = Media.resolve(base, line)
                    val height = a["RESOLUTION"]?.substringAfter('x')?.toIntOrNull() ?: 0
                    val codecs = a["CODECS"].orEmpty()
                    val audioOnly = height == 0 && codecs.isNotEmpty() && codecs.split(',').all { it.trim().startsWith("mp4a") || it.trim().startsWith("ac-3") || it.trim().startsWith("ec-3") }
                    val track = Track(url, !audioOnly, height, a["BANDWIDTH"]?.toLongOrNull() ?: 0, if (height > 0) "${height}p" else "", a["AUDIO"].orEmpty(), url)
                    if (audioOnly) audios += track else videos += track
                    pending = null
                }
            }
        }
        val groups = audios.map { it.group }.toSet()
        return Manifest(
            videos.map { if (it.group in groups) it else it.copy(group = "") }.distinctBy { it.id },
            audios.distinctBy { it.id },
            subtitles = subtitles.distinctBy { it.url },
        )
    }

    fun parseMedia(text: String, base: String): Pair<List<Segment>, Double> {
        if (!text.contains("#EXT-X-ENDLIST")) throw UnsupportedStreamException("This is a live stream; it can be saved once it has ended")
        val out = mutableListOf<Segment>()
        var sequence = 0L
        var key: Key? = null
        var seconds = 0.0
        var range: String? = null
        var previousEnd = 0L
        for (line in text.lineSequence().map(String::trim)) {
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> sequence = line.substringAfter(':').trim().toLongOrNull() ?: 0
                line.startsWith("#EXT-X-KEY:") -> {
                    val a = attributes(line)
                    key = when (a["METHOD"]) {
                        "NONE" -> null
                        "AES-128" -> {
                            if ((a["KEYFORMAT"] ?: "identity") != "identity") throw protected()
                            Key(Media.resolve(base, a["URI"] ?: throw UnsupportedStreamException("Playlist has no key address")), a["IV"]?.let(::hex))
                        }
                        else -> throw protected()
                    }
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val a = attributes(line)
                    val (length, offset) = a["BYTERANGE"]?.let { byteRange(it, 0) } ?: (-1L to 0L)
                    val segment = Segment(Media.resolve(base, a["URI"].orEmpty()), offset, length, key, sequence, init = true)
                    if (out.none { it.init && it.url == segment.url && it.offset == offset }) out += segment
                }
                line.startsWith("#EXTINF:") -> seconds += line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                line.startsWith("#EXT-X-BYTERANGE:") -> range = line.substringAfter(':')
                line.isNotEmpty() && !line.startsWith("#") -> {
                    val (length, offset) = range?.let { byteRange(it, previousEnd) } ?: (-1L to 0L)
                    out += Segment(Media.resolve(base, line), offset, length, key, sequence++)
                    previousEnd = if (length >= 0) offset + length else 0
                    range = null
                }
            }
        }
        if (out.none { !it.init }) throw UnsupportedStreamException("The playlist is empty")
        return out to seconds
    }

    fun protected() = UnsupportedStreamException("This video is DRM protected and cannot be downloaded")

    private fun byteRange(text: String, fallback: Long): Pair<Long, Long> =
        text.substringBefore('@').trim().toLong() to (text.substringAfter('@', "").trim().toLongOrNull() ?: fallback)

    fun hex(text: String): ByteArray =
        text.removePrefix("0x").removePrefix("0X").padStart(32, '0').chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
