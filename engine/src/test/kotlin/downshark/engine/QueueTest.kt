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

class QueueTest : ServerTest() {
    @Test fun `checksum is verified`() {
        val sha = MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
        val m = manager()
        check(m.finish(m.add(NewDownload(url(), "a.mp4", options = Options(checksum = sha)))))
        val bad = m.add(NewDownload(url(), "b.mp4", options = Options(checksum = "0".repeat(64))))
        assertTrue(m.await(bad) { it.status == Status.FAILED }.error.contains("Checksum"))
    }

    @Test fun `a list that cannot be saved does not stop downloads`() {
        val folder = temp.newFolder()
        val m = manager(folder)
        runBlocking { m.loaded.join() }
        val blocker = File(folder, "downloads.json.tmp").apply { delete(); mkdirs() }
        val errors = CopyOnWriteArrayList<Throwable>()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> errors += e }
        try { check(m.finish(m.add(NewDownload(url(), "a.mp4")))) } finally { Thread.setDefaultUncaughtExceptionHandler(before) }
        assertEquals(emptyList<Throwable>(), errors)
        blocker.delete()
        runBlocking { m.shutdown() }
        assertTrue(File(folder, "downloads.json").readText().contains("a.mp4"))
    }

    @Test fun `queue order can be changed and is kept`() {
        val folder = temp.newFolder()
        val m = manager(folder)
        val ids = m.addAll(listOf("a", "b", "c", "d").map { NewDownload(url("/$it.mp4"), it) }, paused = true)
        fun order(m: DownloadManager) = m.downloads.value.sortedBy { it.position }.joinToString("") { it.fileName }
        fun wait(m: DownloadManager, want: String) = runBlocking { try { withTimeout(5000) { m.downloads.first { l -> l.sortedBy { it.position }.joinToString("") { it.fileName } == want } } } catch (e: Exception) { fail("wanted $want, was ${order(m)}") } }
        wait(m, "abcd")
        m.move(setOf(ids[2], ids[3]), up = true); wait(m, "acdb")
        m.move(setOf(ids[0]), up = true); m.move(setOf(ids[0]), up = false); wait(m, "cadb")
        m.move(setOf(ids[1]), up = false); wait(m, "cadb")
        runBlocking { m.shutdown() }
        wait(manager(folder), "cadb")
    }

    @Test fun `the same download can be made again`() {
        val m = manager()
        val first = m.add(NewDownload(url(), "a.mp4")); val file = m.finish(first)
        m.again(first)
        val second = runBlocking { withTimeout(5000) { m.downloads.first { it.size == 2 } } }.first { it.id != first }.id
        check(m.finish(second)); check(file)
    }

    @Test fun `speed limit holds`() {
        content = Random(3).nextBytes(3_000_000)
        val m = manager()
        val start = System.nanoTime()
        check(m.finish(m.add(NewDownload(url(), "a.mp4", options = Options(speedLimit = 1_000_000)))))
        val seconds = (System.nanoTime() - start) / 1e9
        assertTrue("took $seconds s", seconds in 2.3..6.0)
    }

    @Test fun `priority schedule and wifi rules`() {
        val m = manager(); m.maxActive = 1
        m.setNetwork(online = true, unmetered = false)
        val wifi = m.add(NewDownload(url(), "w", options = Options(wifiOnly = true, priority = 9)))
        val later = m.add(NewDownload(url(), "l", options = Options(startAt = System.currentTimeMillis() + 3_600_000)))
        check(m.finish(m.add(NewDownload(url(), "n"))))
        assertEquals(Status.QUEUED, m.await(wifi) { true }.status)
        assertEquals(Status.QUEUED, m.await(later) { true }.status)
        m.setNetwork(online = true, unmetered = true)
        check(m.finish(wifi))
    }

    @Test fun `private session cookies are not mixed with the main browser`() {
        val folder = temp.newFolder()
        val m = DownloadManager(folder, Http(cookies = { "main=1" }), { _, files -> files.first().path }).also { managers += it }
        val normal = m.add(NewDownload(url("/n.mp4"), "n")); m.finish(normal)
        val private = m.add(NewDownload(url("/p.mp4"), "p", headers = mapOf("Cookie" to "secret=2"))); m.finish(private)
        val empty = m.add(NewDownload(url("/e.mp4"), "e", headers = mapOf("Cookie" to ""))); m.finish(empty)
        fun sent(path: String) = requests.filter { it.path == path }.map { it.getHeader("Cookie") }.distinct()
        assertEquals(listOf("main=1"), sent("/n.mp4")); assertEquals(listOf("secret=2"), sent("/p.mp4")); assertEquals(listOf(null), sent("/e.mp4"))
        runBlocking { m.shutdown() }
        assertFalse(File(folder, "downloads.json").readText().contains("secret=2"))
    }

    @Test fun `hold stops everything except downloads that ignore it`() {
        kbPerSecond = 1000
        val m = manager()
        val a = m.add(NewDownload(url(), "a")); m.await(a) { it.downloaded > 0 }
        m.setHold("Waiting for 22:00")
        assertEquals("Waiting for 22:00", m.await(a) { it.status == Status.QUEUED }.waiting)
        kbPerSecond = 0
        m.finish(m.add(NewDownload(url(), "b", options = Options(ignoreHold = true))))
        assertEquals(Status.QUEUED, m.await(a) { true }.status)
        m.setHold(""); check(m.finish(a))
    }

    @Test fun `failed downloads retry on their own`() {
        val n = AtomicInteger()
        hook = { if (n.incrementAndGet() <= 4) MockResponse().setResponseCode(500) else null }
        val m = manager(); m.autoRetries = 5; m.autoRetryDelayMs = 300
        check(m.finish(m.add(NewDownload(url(), "a", options = Options(maxRetries = 0)))))
        hook = { MockResponse().setResponseCode(404) }
        val gone = m.add(NewDownload(url("/x.mp4"), "x"))
        assertTrue(m.await(gone) { it.status == Status.FAILED }.needsNewLink)
    }

    @Test fun `guessed names are corrected by the server`() {
        hook = { r -> serve(r).setHeader("Content-Disposition", "attachment; filename=\"real name.mp4\"") }
        val m = manager()
        val id = m.add(NewDownload(url("/get?id=1"), "get", autoName = true)); m.finish(id)
        assertEquals("real name.mp4", m.await(id) { true }.fileName)
    }

    @Test fun `proxy and saved login are used`() {
        other.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.getHeader("Proxy-Authorization") == null) MockResponse().setResponseCode(407).setHeader("Proxy-Authenticate", "Basic realm=\"p\"") else { requests += request; serve(request) }
        }
        other.start()
        val http = Http(login = { if (it == "files.invalid") "me:secret" else null })
        http.proxy = ProxySettings("127.0.0.1", other.port, user = "u", password = "p")
        val m = DownloadManager(temp.newFolder(), http, { rec, f -> temp.newFile().also { f.single().copyTo(it, true) }.path }).also { managers += it }
        check(m.finish(m.add(NewDownload("http://files.invalid/a.mp4", "a"))))
        assertTrue(requests.all { it.getHeader("Authorization") == okhttp3.Credentials.basic("me", "secret") })
        assertTrue(requests.all { it.getHeader("Proxy-Authorization") == okhttp3.Credentials.basic("u", "p") })
    }
}
