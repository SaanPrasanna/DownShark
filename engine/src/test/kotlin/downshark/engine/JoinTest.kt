package downshark.engine

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.random.Random

class JoinTest : ServerTest() {
    private val sound = Random(2).nextBytes(5_000_000)

    @Test fun `a video link and a sound link become one download`() {
        hook = { r -> if (r.path!!.startsWith("/sound")) serve(r, sound) else null }
        val m = manager()
        val id = m.add(NewDownload(url("/movie.mp4"), "a.mp4", Kind.PAIR, audioTrack = url("/sound.m4a")))
        val done = m.await(id) { it.status == Status.COMPLETED || it.status == Status.FAILED }
        assertEquals("", done.error)
        assertArrayEquals(content + sound, File(done.output).readBytes())
    }

    @Test fun `a web page instead of a sound file is explained`() {
        hook = { r -> if (r.path!!.startsWith("/sound")) okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "text/html").setBody("<html></html>") else null }
        val m = manager()
        val id = m.add(NewDownload(url("/movie.mp4"), "a.mp4", Kind.PAIR, audioTrack = url("/sound")))
        assertEquals("The sound link opens a web page, not a file", m.await(id) { it.status == Status.FAILED }.error)
    }

    @Test fun `a file made by a page is saved without a connection`() {
        val file = temp.newFile().apply { writeBytes(sound) }
        val m = manager()
        m.setNetwork(online = false, unmetered = false); m.setHold("Waiting")
        val id = m.add(NewDownload("blob:https://a.com/1", "a.zip", file = file.path))
        val done = m.await(id) { it.status == Status.COMPLETED || it.status == Status.FAILED }
        assertEquals("", done.error)
        assertArrayEquals(sound, File(done.output).readBytes())
        assertFalse(file.exists()); assertTrue(requests.isEmpty())
        val empty = m.add(NewDownload("blob:https://a.com/2", "b.zip", file = temp.newFile().path))
        assertEquals("The page gave an empty file", m.await(empty) { it.status == Status.FAILED }.error)
    }
}
