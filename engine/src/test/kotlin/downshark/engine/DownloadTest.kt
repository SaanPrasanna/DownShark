package downshark.engine

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

class DownloadTest : ServerTest() {
    @Test fun `parallel download is byte exact`() {
        val m = manager()
        check(m.finish(m.add(NewDownload(url(), "a.mp4"))))
        assertTrue(requests.count { it.getHeader("Range") != null } >= 8)
    }

    @Test fun `works without range support or known size`() {
        ranges = false
        val m = manager()
        check(m.finish(m.add(NewDownload(url(), "a.mp4"))))
        hook = { MockResponse().setHeader("Content-Type", "video/mp4").setChunkedBody(Buffer().write(content), 8192) }
        check(m.finish(m.add(NewDownload(url(), "b.mp4"))))
    }

    @Test fun `survives dropped connections`() {
        val n = AtomicInteger()
        hook = { r -> if (n.incrementAndGet() in listOf(3, 5, 6)) serve(r).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) else null }
        val m = manager()
        check(m.finish(m.add(NewDownload(url(), "a.mp4"))))
    }

    @Test fun `throttled server still completes with fewer connections`() {
        val live = AtomicInteger()
        hook = { r -> if (r.getHeader("If-Range") != null && live.incrementAndGet() in 3..8) MockResponse().setResponseCode(429) else null }
        val m = manager()
        check(m.finish(m.add(NewDownload(url(), "a.mp4"))))
    }

    @Test fun `cookies do not leak to another host`() {
        val seen = CopyOnWriteArrayList<String?>()
        other.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse { seen += request.getHeader("Cookie"); return serve(request) }
        }
        other.start()
        val target = "http://127.0.0.1:${other.port}/movie.mp4"
        hook = { MockResponse().setResponseCode(302).setHeader("Location", target) }
        val m = manager()
        val from = "http://localhost:${server.port}/movie.mp4"
        check(m.finish(m.add(NewDownload(from, "a.mp4", headers = mapOf("Cookie" to "session=1", "Referer" to "https://page/")))))
        assertTrue(requests.all { it.getHeader("Cookie") == "session=1" && it.getHeader("Referer") == "https://page/" })
        assertTrue(seen.isNotEmpty() && seen.all { it == null })
    }

    @Test fun `encrypted hls is decrypted and joined in order`() {
        val key = Random(4).nextBytes(16)
        val plain = (0 until 12).map { Random(it).nextBytes(50_000 + it) }
        hook = { r ->
            val path = r.path!!
            when {
                path == "/master.m3u8" -> text("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=640x360\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2,RESOLUTION=1280x720\nhd.m3u8")
                path == "/hd.m3u8" -> text("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:5\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n" + plain.indices.joinToString("") { "#EXTINF:2,\nseg$it.ts\n" } + "#EXT-X-ENDLIST")
                path == "/key" -> MockResponse().setBody(Buffer().write(key))
                path.startsWith("/seg") -> {
                    val i = path.removePrefix("/seg").removeSuffix(".ts").toInt()
                    val iv = ByteArray(16).also { it[15] = (5 + i).toByte() }
                    val c = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }
                    MockResponse().setBody(Buffer().write(c.doFinal(plain[i])))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        val m = manager()
        check(m.finish(m.add(NewDownload(url("/master.m3u8"), "v.mp4"))), plain.reduce { a, b -> a + b })
        assertFalse(requests.any { it.path == "/low.m3u8" })
    }
}
