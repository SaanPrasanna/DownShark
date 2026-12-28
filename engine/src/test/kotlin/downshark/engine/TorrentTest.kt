package downshark.engine

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.libtorrent4j.Entry
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentBuilder
import org.libtorrent4j.TorrentInfo
import java.io.File
import java.net.ServerSocket
import kotlin.random.Random

class TorrentTest : ServerTest() {
    private val seeder = SessionManager(false)
    private lateinit var root: File
    private lateinit var data: ByteArray
    private val port = ServerSocket(0).use { it.localPort }
    private val outs = HashMap<String, List<Pair<String, ByteArray>>>()

    @Before fun share() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        root = File(temp.newFolder(), "Album").apply { File(this, "extra").mkdirs() }
        File(root, "a.bin").writeBytes(Random(1).nextBytes(5_000_000)); File(root, "extra/b.bin").writeBytes(Random(2).nextBytes(3_000_000)); File(root, "c.txt").writeText("small")
        data = TorrentBuilder().path(root).pieceSize(64 * 1024).generate().entry().bencode()
        seeder.start(SessionParams(SettingsPack().listenInterfaces("127.0.0.1:$port").apply { setEnableDht(false); setEnableLsd(false) }))
        seeder.download(TorrentInfo(data), root.parentFile)
    }

    @After fun unshare() = seeder.stop()

    private fun torrentManager(folder: File = temp.newFolder()) = DownloadManager(folder, Http(), { rec, files ->
        outs[rec.id] = rec.paths.zip(files.map { it.readBytes() }); rec.outputs = rec.paths; rec.paths.first()
    }).also { it.torrentSettings = TorrentSettings(port = 0, discovery = false, portMapping = false); managers += it }

    private fun magnet() = "magnet:?xt=urn:btih:${TorrentInfo(data).infoHash().toHex()}&dn=Album&x.pe=127.0.0.1:$port"
    private fun file() = temp.newFile().apply { writeBytes(data) }.path

    @Test fun `magnet, chosen files and sharing`() {
        val m = torrentManager()
        val meta = runBlocking { m.torrents.metadata(magnet()) }
        assertEquals(listOf("Album/a.bin", "Album/c.txt", "Album/extra/b.bin").sorted(), meta.files.map { it.path }.sorted())
        val pick = meta.files.filter { !it.path.endsWith("a.bin") }.map { it.index }
        val id = m.add(NewDownload(magnet(), "x", Kind.TORRENT, autoName = true, torrentFiles = pick, options = Options(seedPercent = 100)))
        val s = m.await(id, 40) { it.status == Status.SEEDING || it.status == Status.FAILED }
        assertEquals(s.error, Status.SEEDING, s.status); assertEquals("Album", s.fileName); assertEquals(3_000_005L, s.size)
        val got = outs[id]!!.toMap()
        assertEquals(2, got.size); assertArrayEquals(File(root, "extra/b.bin").readBytes(), got["Album/extra/b.bin"])
        m.pause(id); m.await(id) { it.status == Status.COMPLETED }
    }

    @Test fun `continues after a restart without starting over`() {
        val folder = temp.newFolder()
        var m = torrentManager(folder)
        val id = m.add(NewDownload(magnet(), "x", Kind.TORRENT, options = Options(speedLimit = 1_500_000)))
        m.await(id, 40) { it.downloaded > 2_000_000 }
        runBlocking { m.shutdown() }; managers -= m
        fun sent() = seeder.find(TorrentInfo(data).infoHash()).status(true).totalPayloadUpload()
        val before = sent()
        m = torrentManager(folder)
        m.setOptions(id, Options())
        val s = m.await(id, 40) { it.status == Status.COMPLETED || it.status == Status.FAILED }
        assertEquals(s.error, Status.COMPLETED, s.status)
        val again = sent() - before
        println("sent again after restart: $again of 8000005")
        assertTrue("sent again: $again", again < 6_300_000)
        assertArrayEquals(File(root, "a.bin").readBytes(), outs[id]!!.toMap()["Album/a.bin"])
        assertFalse(File(folder, "work/$id").exists())
    }

    @Test fun `a cancelled lookup does not block the next one`() {
        val m = torrentManager()
        runBlocking {
            repeat(3) { kotlinx.coroutines.withTimeoutOrNull(60L * (it + 1)) { m.lookUp(magnet()) } }
            assertEquals(3, m.lookUp(magnet()).files.size)
        }
    }

    @Test fun `bad torrent files are refused`() {
        val m = torrentManager()
        hook = { text("<html>") }
        assertTrue("not a valid" in m.await(m.add(NewDownload(url("/x.torrent"), "x", Kind.TORRENT))) { it.status == Status.FAILED }.error)
    }
}
