package downshark.engine

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class SizeTest : ServerTest() {
    private fun measure(path: String): Manifest = runBlocking {
        val http = Http(); val streams = StreamDownloader(http, Probe(http), RateLimiter())
        val url = server.url(path).toString()
        streams.measure(streams.manifest(url, emptyMap()), url, emptyMap())
    }

    @Test fun `size of every quality is measured`() {
        val list = { name: String -> text("#EXTM3U\n" + (0 until 40).joinToString("") { "#EXTINF:2,\n$name$it.ts\n" } + "#EXT-X-ENDLIST") }
        hook = { r ->
            val p = r.path!!
            when {
                p == "/master.m3u8" -> text("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"en\",URI=\"sound.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=9,RESOLUTION=640x360,AUDIO=\"a\"\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=99,RESOLUTION=1280x720,AUDIO=\"a\"\nhd.m3u8")
                p == "/low.m3u8" -> list("low")
                p == "/hd.m3u8" -> list("hd")
                p == "/sound.m3u8" -> text("#EXTM3U\n#EXTINF:40,\n#EXT-X-BYTERANGE:5000@0\ns.ts\n#EXTINF:40,\n#EXT-X-BYTERANGE:3000\ns.ts\n#EXT-X-ENDLIST")
                p.startsWith("/low") -> serve(r, ByteArray(10_000))
                p.startsWith("/hd") -> serve(r, ByteArray(if (p == "/hd39.ts") 10 else 50_000))
                else -> null
            }
        }
        val m = measure("/master.m3u8")
        assertEquals(400_000L + 8_000, m.expected(m.videos[0].id))
        assertEquals("best quality is the default", 2_000_000L + 8_000, m.expected())
        assertEquals(8_000L, m.expected(audioOnly = true))
        assertTrue("only a few segments are asked about", requests.count { it.path!!.startsWith("/hd") } < 9)
    }

    @Test fun `unknown size stays unknown and never fails`() {
        hook = { r -> when (r.path) {
            "/v.m3u8" -> text("#EXTM3U\n#EXTINF:2,\nx.ts\n#EXT-X-ENDLIST")
            "/x.ts" -> MockResponse().setResponseCode(403)
            "/chunked.m3u8" -> text("#EXTM3U\n#EXTINF:2,\nc.ts\n#EXT-X-ENDLIST")
            "/c.ts" -> MockResponse().setChunkedBody(Buffer().write(ByteArray(100)), 10)
            else -> null
        } }
        assertEquals(0L, measure("/v.m3u8").expected())
        assertEquals(0L, measure("/chunked.m3u8").expected())
    }
}
