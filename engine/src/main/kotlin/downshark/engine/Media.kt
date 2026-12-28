package downshark.engine

import java.net.URI
import java.net.URLDecoder

object Media {
    private val VIDEO = setOf("mp4", "m4v", "mkv", "webm", "mov", "avi", "flv", "wmv", "mpg", "mpeg", "3gp", "ogv")
    private val AUDIO = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav", "wma")
    private val NOISE = setOf(
        "js", "mjs", "css", "png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "ico", "bmp",
        "woff", "woff2", "ttf", "otf", "eot", "json", "map", "html", "htm", "xml", "wasm",
    )
    private val SEGMENT = setOf("ts", "m4s", "cmfv", "cmfa")
    private val HLS_TYPES = setOf(
        "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl",
        "video/x-mpegurl", "application/mpegurl",
    )
    private val DASH_TYPES = setOf("application/dash+xml", "video/vnd.mpeg.dash.mpd")
    private val SEGMENT_NAME = Regex("(^|[_\\-.])(seg|segment|chunk|frag|fragment|init)([_\\-.]?\\d+)?([_\\-.]|$)", RegexOption.IGNORE_CASE)
    private const val MIN_MEDIA_BYTES = 10 * 1024L

    fun extension(url: String): String {
        val name = url.substringBefore('#').substringBefore('?').substringAfterLast('/')
        return if ('.' in name) name.substringAfterLast('.').lowercase() else ""
    }

    fun host(url: String): String = runCatching { URI(url).host }.getOrNull()?.lowercase()
        ?: url.substringAfter("://", "").substringBefore('/').substringBefore(':').lowercase()

    fun worthProbing(url: String, contentType: String = ""): Boolean {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
        val ext = extension(url)
        if (ext in NOISE || ext in SEGMENT || looksLikeSegment(url)) return false
        val type = contentType.substringBefore(';').trim().lowercase()
        if (type == "video/mp2t") return false
        return ext in VIDEO || ext in AUDIO || ext == "m3u8" || ext == "mpd" ||
            type.startsWith("video/") || type.startsWith("audio/") || type in HLS_TYPES || type in DASH_TYPES
    }

    fun looksLikeSegment(url: String): Boolean =
        SEGMENT_NAME.containsMatchIn(url.substringBefore('?').substringAfterLast('/'))

    fun kindOf(url: String, contentType: String, head: String): Kind? {
        val type = contentType.substringBefore(';').trim().lowercase()
        val text = head.trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        if (text.startsWith("#EXTM3U")) return Kind.HLS
        if (text.startsWith("<") && text.contains("<MPD")) return Kind.DASH
        if (type.contains("html") || text.startsWith("<!doctype", true) || text.startsWith("<html", true)) return null
        if (type in HLS_TYPES) return Kind.HLS
        if (type in DASH_TYPES) return Kind.DASH
        return Kind.FILE
    }

    fun isMediaFile(url: String, contentType: String, size: Long): Boolean {
        val type = contentType.substringBefore(';').trim().lowercase()
        if (type == "video/mp2t" || size in 0 until MIN_MEDIA_BYTES) return false
        val ext = extension(url)
        return type.startsWith("video/") || type.startsWith("audio/") || ext in VIDEO || ext in AUDIO
    }

    fun cleanUrl(url: String): String {
        val base = url.substringBefore('#')
        val query = base.substringAfter('?', "")
        if (query.isEmpty()) return base
        val kept = query.split('&').filter { it.substringBefore('=').lowercase() !in setOf("range", "bytestart", "byteend") }
        return if (kept.isEmpty()) base.substringBefore('?') else base.substringBefore('?') + "?" + kept.joinToString("&")
    }

    fun resolve(base: String, ref: String): String =
        runCatching { java.net.URL(java.net.URL(base), ref.trim()).toString() }.getOrDefault(ref)

    fun fileName(url: String, disposition: String, contentType: String): String {
        val star = Regex("filename\\*\\s*=\\s*[^']*'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(disposition)?.groupValues?.get(1)
        val plain = Regex("filename\\s*=\\s*\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(disposition)?.groupValues?.get(1)
        val raw = star?.let(::decode) ?: plain ?: decode(url.substringBefore('#').substringBefore('?').substringAfterLast('/'))
        val name = safeName(raw).ifEmpty { "download" }
        return if ('.' in name) name else name + defaultExtension(contentType)
    }

    fun safeName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]+"), "_").trim(' ', '.').take(150)

    private fun decode(s: String) = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    private fun defaultExtension(contentType: String) = when (contentType.substringBefore(';').trim().lowercase()) {
        "video/mp4" -> ".mp4"; "video/webm" -> ".webm"; "audio/mpeg" -> ".mp3"; "audio/mp4" -> ".m4a"
        "application/pdf" -> ".pdf"; "application/zip" -> ".zip"
        else -> ""
    }
}
