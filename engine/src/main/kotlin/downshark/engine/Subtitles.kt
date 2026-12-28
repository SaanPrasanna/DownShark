package downshark.engine

import kotlinx.serialization.Serializable
import java.io.File

@Serializable data class Subtitle(val label: String, val url: String)

object Subtitles {
    data class Cue(val start: Double, val end: Double, val text: String)

    private val TIMES = Regex("(?:(\\d+):)?(\\d{1,2}):(\\d{2})[.,](\\d{3})\\s*-->\\s*(?:(\\d+):)?(\\d{1,2}):(\\d{2})[.,](\\d{3})")
    private val MAP = Regex("X-TIMESTAMP-MAP=(\\S+)")

    suspend fun download(http: Http, url: String, headers: Map<String, String>, from: String, videoStart: Double = 0.0): String {
        val (address, text) = http.text(url, headers, from)
        val cues = if (text.trimStart('\uFEFF').startsWith("#EXTM3U"))
            Hls.parseMedia(text, address).first.filter { !it.init }.flatMap { parse(http.text(it.url, headers, from).second, videoStart) }
        else parse(text, videoStart)
        if (cues.isEmpty()) throw DownloadException("The subtitles are empty or in an unknown format")
        return srt(cues)
    }

    fun parse(text: String, videoStart: Double = 0.0): List<Cue> {
        val lines = text.trimStart('\uFEFF').lines()
        val shift = MAP.find(text)?.let { m ->
            val parts = m.groupValues[1].split(',').associate { it.substringBefore(':') to it.substringAfter(':') }
            val local = parts["LOCAL"]?.let { l -> l.split(':').fold(0.0) { a, p -> a * 60 + (p.toDoubleOrNull() ?: 0.0) } } ?: 0.0
            (parts["MPEGTS"]?.toDoubleOrNull() ?: 0.0) / 90_000 - local - videoStart
        } ?: 0.0
        val out = mutableListOf<Cue>()
        var i = 0
        while (i < lines.size) {
            val m = TIMES.find(lines[i++]) ?: continue
            fun at(g: Int) = (m.groupValues[g].toIntOrNull() ?: 0) * 3600 + m.groupValues[g + 1].toInt() * 60 + m.groupValues[g + 2].toInt() + m.groupValues[g + 3].toInt() / 1000.0
            val body = mutableListOf<String>()
            while (i < lines.size && lines[i].isNotBlank()) body += lines[i++]
            val clean = body.joinToString("\n").replace(Regex("</?(?:c|v|lang|ruby|rt|\\d)[^>]*>"), "").replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").trim()
            if (clean.isNotEmpty() && at(5) + shift > 0) out += Cue((at(1) + shift).coerceAtLeast(0.0), at(5) + shift, clean)
        }
        return out
    }

    fun srt(cues: List<Cue>): String {
        val merged = mutableListOf<Cue>()
        for (c in cues.sortedBy { it.start }) {
            val same = merged.lastOrNull { it.text == c.text }
            if (same != null && c.start <= same.end + 0.05) merged[merged.lastIndexOf(same)] = same.copy(end = maxOf(same.end, c.end)) else merged += c
        }
        return merged.withIndex().joinToString("\n") { (i, c) -> "${i + 1}\n${time(c.start)} --> ${time(c.end)}\n${c.text}\n" }
    }

    private fun time(s: Double): String { val ms = Math.round(s * 1000); return "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000) }

    fun videoStart(file: File): Double {
        val first = HashMap<Int, Double>()
        file.inputStream().buffered(1 shl 16).use { input ->
            val p = ByteArray(188)
            repeat(20_000) {
                var n = 0
                while (n < 188) { val r = input.read(p, n, 188 - n); if (r < 0) return@use; n += r }
                if (p[0].toInt() != 0x47) return if (first.isEmpty()) 0.0 else first.values.min()
                val pid = (p[1].toInt() and 0x1F shl 8) or (p[2].toInt() and 0xFF)
                if (p[1].toInt() and 0x40 == 0 || pid in first) return@repeat
                val at = 4 + if (p[3].toInt() and 0x20 != 0) 1 + (p[4].toInt() and 0xFF) else 0
                if (at + 14 > 188 || p[at].toInt() != 0 || p[at + 1].toInt() != 0 || p[at + 2].toInt() != 1 || p[at + 7].toInt() and 0x80 == 0) return@repeat
                fun b(i: Int) = p[at + i].toLong() and 0xFF
                first[pid] = ((b(9) and 0x0E shl 29) or (b(10) shl 22) or (b(11) and 0xFE shl 14) or (b(12) shl 7) or (b(13) shr 1)) / 90_000.0
                if (first.size >= 2) return first.values.min()
            }
        }
        return first.values.minOrNull() ?: 0.0
    }
}
