package downshark.engine

import org.junit.Assert.*
import org.junit.Test

class ParserTest {
    @Test fun `master playlist lists qualities and separate audio`() {
        val m = Hls.parseMaster("""
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English, main",DEFAULT=YES,URI="audio/en.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.4d401e,mp4a.40.2",AUDIO="a"
            low.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,AUDIO="a"
            /hd/index.m3u8?x=1
        """.trimIndent(), "https://cdn.test/v/master.m3u8")
        assert(m.videos.map { it.height } == listOf(360, 720))
        val best = m.pickVideo("")!!
        assertEquals("https://cdn.test/hd/index.m3u8?x=1", best.id)
        assertEquals("https://cdn.test/v/audio/en.m3u8", m.pickAudio("", best)!!.id)
        assertEquals("English, main", m.audios.single().label)
    }

    @Test fun `muxed audio group does not request a second track`() {
        val m = Hls.parseMaster("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"en\"\n#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"a\"\nv.m3u8", "https://t/")
        assertNull(m.pickAudio("", m.pickVideo("")))
    }

    @Test fun `media playlist keeps keys ranges and init segments`() {
        val (s, seconds) = Hls.parseMedia("""
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:7
            #EXT-X-KEY:METHOD=AES-128,URI="k.bin",IV=0x0000000000000000000000000000000A
            #EXTINF:4.0,
            #EXT-X-BYTERANGE:100@0
            all.ts
            #EXTINF:3.5,
            #EXT-X-BYTERANGE:50
            all.ts
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:1,
            last.ts
            #EXT-X-ENDLIST
        """.trimIndent(), "https://t/a/i.m3u8")
        assertEquals(8.5, seconds, 0.001)
        assertEquals(listOf(7L, 8L, 9L), s.map { it.sequence })
        assertEquals(100L, s[1].offset); assertEquals(50L, s[1].length)
        assertEquals(10, s[0].key!!.iv!![15].toInt())
        assertNull(s[2].key)
    }

    @Test fun `live and protected playlists are refused`() {
        assertThrows(UnsupportedStreamException::class.java) { Hls.parseMedia("#EXTM3U\n#EXTINF:1,\na.ts", "https://t/") }
        for (key in listOf("METHOD=SAMPLE-AES,URI=\"skd://x\"", "METHOD=AES-128,URI=\"k\",KEYFORMAT=\"com.apple.streamingkeydelivery\""))
            assertThrows(UnsupportedStreamException::class.java) { Hls.parseMedia("#EXTM3U\n#EXT-X-KEY:$key\n#EXTINF:1,\na.ts\n#EXT-X-ENDLIST", "https://t/") }
    }

    @Test fun `dash timeline and numbered templates`() {
        val m = Dash.parse("""<?xml version="1.0"?><MPD mediaPresentationDuration="PT10S"><Period>
            <AdaptationSet mimeType="video/mp4"><SegmentTemplate timescale="10" initialization="${'$'}RepresentationID${'$'}/i.mp4" media="${'$'}RepresentationID${'$'}/${'$'}Time${'$'}.m4s">
            <SegmentTimeline><S t="0" d="40" r="1"/><S d="20"/></SegmentTimeline></SegmentTemplate><Representation id="v1" height="720" bandwidth="9"/></AdaptationSet>
            <AdaptationSet mimeType="audio/mp4"><SegmentTemplate duration="4" startNumber="3" media="a-${'$'}Number%03d${'$'}.m4s"/><Representation id="a1" bandwidth="1"/></AdaptationSet>
            </Period></MPD>""", "https://t/d/m.mpd")
        assertEquals(listOf("i.mp4", "0.m4s", "40.m4s", "80.m4s").map { "https://t/d/v1/$it" }, m.videos[0].segments.map { it.url })
        assertEquals(listOf("a-003.m4s", "a-004.m4s", "a-005.m4s").map { "https://t/d/$it" }, m.audios[0].segments.map { it.url })
    }

    @Test fun `dash drm is refused and entities are rejected`() {
        val drm = "<MPD><Period><AdaptationSet mimeType=\"video/mp4\"><ContentProtection/><Representation id=\"1\"/></AdaptationSet></Period></MPD>"
        assertTrue(assertThrows(UnsupportedStreamException::class.java) { Dash.parse(drm, "https://t/") }.message!!.contains("DRM"))
        assertThrows(UnsupportedStreamException::class.java) { Dash.parse("<!DOCTYPE x [<!ENTITY a SYSTEM 'file:///etc/passwd'>]><MPD/>", "https://t/") }
    }

    @Test fun `media rules`() {
        assertTrue(Media.worthProbing("https://t/a/movie.MP4?token=1"))
        assertTrue(Media.worthProbing("https://t/play", "application/x-mpegURL; charset=utf-8"))
        for (u in listOf("https://t/a.js", "https://t/seg-12.ts", "https://t/seg-12-v1.mp4", "blob:https://t/1", "https://t/api")) assertFalse(u, Media.worthProbing(u))
        assertTrue(Media.worthProbing("https://t/segway-ride.mp4"))
        assertEquals("https://t/v?id=2", Media.cleanUrl("https://t/v?bytestart=0&id=2&byteend=9#x"))
        assertEquals(Kind.HLS, Media.kindOf("https://t/x", "text/html", "\n#EXTM3U"))
        assertNull(Media.kindOf("https://t/x", "text/html", "<!DOCTYPE html>"))
    }

    @Test fun `file names cannot escape the folder`() {
        assertEquals("_.._evil.mp4", Media.fileName("https://t/x", "attachment; filename=\"../../evil.mp4\"", "").removePrefix(".."))
        assertFalse(Media.fileName("https://t/x", "attachment; filename*=UTF-8''..%2F..%2Fevil.mp4", "").contains('/'))
        assertEquals("a b.mp4", Media.fileName("https://t/a%20b.mp4?x=1", "", "video/mp4"))
    }
}
