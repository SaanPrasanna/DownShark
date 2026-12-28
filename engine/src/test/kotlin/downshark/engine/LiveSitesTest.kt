package downshark.engine

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class LiveSitesTest {
    @Test fun `real sites still answer`() {
        assumeTrue(System.getProperty("live") == "true")
        val ua = mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 13; Pixel 6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36")
        val http = Http(); val sites = Sites(http); val probe = Probe(http); val streams = StreamDownloader(http, probe, RateLimiter())
        val report = runBlocking {
            System.getProperty("urls").split(' ').filter { it.isNotBlank() }.map { u -> async {
                "$u\n" + runCatching {
                    sites.find(u, ua).take(6).map { m ->
                        "   ${m.name} size=${m.size} subs=${m.subtitles.size} ${m.url.take(70)}\n      -> " + if (Mega.isLink(m.url)) "mega" else runCatching {
                            val p = probe.run(m.url, m.headers)
                            if (p.kind == Kind.FILE) "${p.mime} ${p.size} ${p.fileName}" else streams.manifest(m.url, m.headers).let { x -> "${p.kind} videos=${x.videos.map { v -> v.label }} audios=${x.audios.size} subs=${x.subtitles.size}" }
                        }.getOrElse { "FAILED $it" }
                    }.joinToString("\n").ifEmpty { "   NOTHING" }
                }.getOrElse { "   FAILED $it" }
            } }.awaitAll()
        }
        val m = DownloadManager(File("build/live"), http, { rec, f -> File("build/live-${rec.fileName}").also { f.single().copyTo(it, true) }.path })
        runBlocking {
            val ids = System.getProperty("urls").split(' ').filter(Mega::isLink).map { m.add(NewDownload(it, "x", autoName = true)) }
            val t = System.currentTimeMillis()
            while (m.downloads.value.count { it.status == Status.COMPLETED || it.status == Status.FAILED } < ids.size && System.currentTimeMillis() - t < 40_000) kotlinx.coroutines.delay(200)
        }
        File("build/live.txt").writeText(report.joinToString("\n") + "\n" + m.downloads.value.joinToString("\n") { "${it.fileName} ${it.status} ${it.downloaded} ${it.error}" })
        runBlocking { m.downloads.value.forEach { m.remove(it.id) }; m.shutdown() }
    }
}
