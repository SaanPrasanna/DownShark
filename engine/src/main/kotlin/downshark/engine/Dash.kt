package downshark.engine

import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.ceil

object Dash {
    fun parse(text: String, manifestUrl: String): Manifest {
        if (text.contains("<!DOCTYPE", true) || text.contains("<!ENTITY", true)) throw UnsupportedStreamException("Unsafe manifest")
        val mpd = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(InputSource(StringReader(text))).documentElement
        if (mpd.getAttribute("type") == "dynamic") throw UnsupportedStreamException("This is a live stream; it can be saved once it has ended")
        val periods = mpd.children("Period")
        if (periods.size != 1) throw UnsupportedStreamException("Streams with several periods are not supported yet")
        val period = periods.single()
        val seconds = duration(period.getAttribute("duration")).takeIf { it > 0 } ?: duration(mpd.getAttribute("mediaPresentationDuration"))
        val periodBase = base(period, base(mpd, manifestUrl))
        val videos = mutableListOf<Track>()
        val audios = mutableListOf<Track>()
        val subtitles = mutableListOf<Subtitle>()
        var protectedTracks = 0
        for (set in period.children("AdaptationSet")) for (rep in set.children("Representation")) {
            val mime = rep.getAttribute("mimeType").ifEmpty { set.getAttribute("mimeType") }.ifEmpty { set.getAttribute("contentType") }
            val video = mime.startsWith("video")
            if (mime == "text/vtt" || mime == "application/x-subrip") rep.children("BaseURL").ifEmpty { set.children("BaseURL") }.firstOrNull()?.let { subtitles += Subtitle(set.getAttribute("lang").ifEmpty { "Subtitles" }, base(rep, base(set, periodBase))) }
            if (!video && !mime.startsWith("audio")) continue
            if (set.children("ContentProtection").isNotEmpty() || rep.children("ContentProtection").isNotEmpty()) { protectedTracks++; continue }
            val height = rep.getAttribute("height").ifEmpty { set.getAttribute("height") }.toIntOrNull() ?: 0
            val track = Track(
                id = rep.getAttribute("id").ifEmpty { "$mime-${rep.getAttribute("bandwidth")}" },
                video = video, height = height,
                bandwidth = rep.getAttribute("bandwidth").toLongOrNull() ?: 0,
                label = if (video) "${height}p" else set.getAttribute("lang"),
                segments = segments(rep, set, period, base(rep, base(set, periodBase)), seconds),
            )
            if (video) videos += track else audios += track
        }
        if (videos.isEmpty() && audios.isEmpty()) throw if (protectedTracks > 0) Hls.protected() else UnsupportedStreamException("No playable tracks found")
        return Manifest(videos, audios, seconds, subtitles)
    }

    private fun segments(rep: Element, set: Element, period: Element, base: String, seconds: Double): List<Segment> {
        val levels = listOf(rep, set, period)
        val templates = levels.mapNotNull { it.children("SegmentTemplate").firstOrNull() }
        if (templates.isNotEmpty()) return fromTemplate(templates, rep, base, seconds)
        levels.firstNotNullOfOrNull { it.children("SegmentList").firstOrNull() }?.let { list ->
            val out = mutableListOf<Segment>()
            list.children("Initialization").firstOrNull()?.let { init ->
                out += ranged(init.getAttribute("sourceURL"), init.getAttribute("range"), base).copy(init = true)
            }
            list.children("SegmentURL").forEach { out += ranged(it.getAttribute("media"), it.getAttribute("mediaRange"), base) }
            return out
        }
        return listOf(Segment(base))
    }

    private fun fromTemplate(templates: List<Element>, rep: Element, base: String, seconds: Double): List<Segment> {
        fun attribute(name: String) = templates.firstNotNullOfOrNull { t -> t.getAttribute(name).ifEmpty { null } }
        val timescale = attribute("timescale")?.toDoubleOrNull() ?: 1.0
        val first = attribute("startNumber")?.toLongOrNull() ?: 1
        val media = attribute("media") ?: throw UnsupportedStreamException("Unsupported manifest layout")
        fun url(pattern: String, number: Long, time: Long) = Media.resolve(base, fill(pattern, rep, number, time))
        val out = mutableListOf<Segment>()
        attribute("initialization")?.let { out += Segment(url(it, 0, 0), init = true) }
        val timeline = templates.firstNotNullOfOrNull { it.children("SegmentTimeline").firstOrNull() }
        if (timeline != null) {
            var number = first
            var time = 0L
            val entries = timeline.children("S")
            entries.forEachIndexed { index, s ->
                s.getAttribute("t").toLongOrNull()?.let { time = it }
                val d = s.getAttribute("d").toLong()
                var repeat = s.getAttribute("r").toIntOrNull() ?: 0
                if (repeat < 0) {
                    val until = entries.getOrNull(index + 1)?.getAttribute("t")?.toLongOrNull() ?: (seconds * timescale).toLong()
                    repeat = (ceil((until - time).toDouble() / d).toInt() - 1).coerceAtLeast(0)
                }
                repeat(repeat + 1) { out += Segment(url(media, number++, time)); time += d }
            }
        } else {
            val each = (attribute("duration")?.toDoubleOrNull() ?: 0.0) / timescale
            if (each <= 0 || seconds <= 0) throw UnsupportedStreamException("Unsupported manifest layout")
            repeat(ceil(seconds / each - 0.001).toInt()) { i -> out += Segment(url(media, first + i, (i * each * timescale).toLong())) }
        }
        return out
    }

    private fun fill(pattern: String, rep: Element, number: Long, time: Long): String =
        Regex("\\$(RepresentationID|Number|Time|Bandwidth)?(?:%0(\\d+)d)?\\$").replace(pattern) { m ->
            val width = m.groupValues[2].toIntOrNull() ?: 0
            when (m.groupValues[1]) {
                "RepresentationID" -> rep.getAttribute("id")
                "Number" -> number.toString().padStart(width, '0')
                "Time" -> time.toString().padStart(width, '0')
                "Bandwidth" -> rep.getAttribute("bandwidth").padStart(width, '0')
                else -> "$"
            }
        }

    private fun ranged(ref: String, range: String, base: String): Segment {
        val url = if (ref.isEmpty()) base else Media.resolve(base, ref)
        val from = range.substringBefore('-').toLongOrNull() ?: return Segment(url)
        return Segment(url, from, range.substringAfter('-').toLong() - from + 1)
    }

    private fun base(e: Element, parent: String) =
        e.children("BaseURL").firstOrNull()?.textContent?.let { Media.resolve(parent, it) } ?: parent

    private fun Element.children(name: String): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }.filter { it.tagName.substringAfter(':') == name }

    fun duration(text: String): Double {
        val m = Regex("P(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:([\\d.]+)S)?)?").matchEntire(text) ?: return 0.0
        fun n(i: Int) = m.groupValues[i].toDoubleOrNull() ?: 0.0
        return n(1) * 86400 + n(2) * 3600 + n(3) * 60 + n(4)
    }
}
