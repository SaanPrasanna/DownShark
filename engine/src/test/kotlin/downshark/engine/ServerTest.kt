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

abstract class ServerTest {
    @get:Rule val temp = TemporaryFolder()
    protected val server = MockWebServer()
    protected val other = MockWebServer()
    protected val requests = CopyOnWriteArrayList<RecordedRequest>()
    protected val managers = mutableListOf<DownloadManager>()
    @Volatile protected var content = Random(1).nextBytes(12_000_000)
    @Volatile protected var etag = "\"one\""
    @Volatile protected var ranges = true
    @Volatile protected var kbPerSecond = 0L
    @Volatile protected var hook: (RecordedRequest) -> MockResponse? = { null }

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse { requests += request; return hook(request) ?: serve(request) }
        }
        server.start()
    }

    @After fun stop() { runBlocking { managers.forEach { it.shutdown() } }; server.shutdown(); runCatching { other.shutdown() } }

    protected fun serve(request: RecordedRequest, data: ByteArray = content): MockResponse {
        val range = request.getHeader("Range")?.removePrefix("bytes=")
        val matches = request.getHeader("If-Range").let { it == null || it == etag }
        val response = MockResponse().setHeader("ETag", etag).setHeader("Content-Type", "video/mp4")
        if (kbPerSecond > 0) response.throttleBody(kbPerSecond * 100, 100, TimeUnit.MILLISECONDS)
        if (!ranges || range == null || !matches) return response.setBody(Buffer().write(data))
        val from = range.substringBefore('-').toInt()
        val to = range.substringAfter('-').toIntOrNull() ?: (data.size - 1)
        return response.setResponseCode(206).setHeader("Content-Range", "bytes $from-$to/${data.size}").setBody(Buffer().write(data, from, to - from + 1))
    }

    protected fun manager(folder: File = temp.newFolder(), out: File = temp.newFolder()) = DownloadManager(folder, Http(), { rec, files ->
        File(out, rec.id).also { target -> target.outputStream().use { o -> files.forEach { f -> f.inputStream().use { it.copyTo(o) } } } }.path
    }).also { managers += it }

    protected fun url(path: String = "/movie.mp4") = server.url(path).toString()

    protected fun DownloadManager.await(id: String, seconds: Long = 30, test: (Snapshot) -> Boolean): Snapshot = runBlocking {
        try { withTimeout(seconds * 1000) { downloads.first { l -> l.any { it.id == id && test(it) } }.first { it.id == id } } }
        catch (e: Exception) { throw AssertionError("Timed out; state is ${downloads.value}", e) }
    }

    protected fun DownloadManager.finish(id: String): File {
        val end = await(id) { it.status == Status.COMPLETED || it.status == Status.FAILED }
        assertEquals(end.error, Status.COMPLETED, end.status)
        return File(end.output)
    }

    protected fun check(file: File, expected: ByteArray = content) = assertTrue("content differs", file.readBytes().contentEquals(expected))

    protected fun text(body: String) = MockResponse().setHeader("Content-Type", "text/plain").setBody(body)
}
