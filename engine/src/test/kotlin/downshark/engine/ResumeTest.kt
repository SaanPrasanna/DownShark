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

class ResumeTest : ServerTest() {
    @Test fun `resume after restart keeps progress`() {
        kbPerSecond = 400
        val folder = temp.newFolder()
        val first = manager(folder)
        val id = first.add(NewDownload(url(), "a.mp4", options = Options(connections = 4)))
        first.await(id) { it.downloaded > 2_000_000 }
        runBlocking { first.shutdown() }
        val saved = first.downloads.value.single().downloaded
        kbPerSecond = 0
        val second = manager(folder)
        runBlocking { second.loaded.join() }
        var lowest = Long.MAX_VALUE
        second.await(id) { lowest = minOf(lowest, it.downloaded); it.status == Status.COMPLETED }
        assertTrue("fell from $saved to $lowest", lowest >= saved)
        check(second.finish(id))
    }

    @Test fun `settings applied during startup do not erase the saved list`() {
        val folder = temp.newFolder()
        val padding = "x".repeat(2000)
        File(folder, "downloads.json").writeText((1..20_000).joinToString(",", "[", "]") {
            """{"id":"$it","url":"http://localhost/$padding","fileName":"$it.mp4","status":"PAUSED"}"""
        })
        repeat(3) {
            val next = manager(folder).apply { maxActive = 2; setNetwork(online = true, unmetered = true) }
            runBlocking { next.loaded.join(); next.shutdown() }
            assertEquals(20_000, next.downloads.value.size)
        }
    }

    @Test fun `data without a list entry is cleaned up`() {
        val folder = temp.newFolder()
        runBlocking { manager(folder).run { await(add(NewDownload(url(), "a"))) { it.status == Status.COMPLETED }; shutdown() } }
        val stray = File(folder, "work/stray").apply { mkdirs(); resolve("file").writeText("x") }
        runBlocking { manager(folder).loaded.join() }
        assertFalse(stray.exists())
    }

    @Test fun `changed file of the same size is not mixed`() {
        kbPerSecond = 400
        val m = manager()
        val id = m.add(NewDownload(url(), "a.mp4", options = Options(connections = 4)))
        m.await(id) { it.downloaded > 1_500_000 }
        m.pause(id); m.await(id) { it.status == Status.PAUSED }
        content = Random(2).nextBytes(content.size); etag = "\"two\""; kbPerSecond = 0
        m.resume(id)
        check(m.finish(id))
    }

    @Test fun `expired link can be replaced without losing progress`() {
        kbPerSecond = 400
        val m = manager()
        val id = m.add(NewDownload(url("/old.mp4"), "a.mp4", options = Options(connections = 4)))
        m.await(id) { it.downloaded > 1_500_000 }
        hook = { r -> if (r.path == "/old.mp4") MockResponse().setResponseCode(403) else null }
        m.pause(id); m.await(id) { it.status == Status.PAUSED }; m.resume(id)
        assertTrue(m.await(id) { it.status == Status.FAILED }.needsNewLink)
        kbPerSecond = 0
        m.replaceLink(id, url("/new.mp4"))
        assertTrue(m.await(id) { it.status == Status.RUNNING }.downloaded > 1_000_000)
        check(m.finish(id))
    }
}
