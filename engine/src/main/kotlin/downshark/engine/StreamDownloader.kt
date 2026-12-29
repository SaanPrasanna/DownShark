package downshark.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class StreamDownloader(private val http: Http, private val probe: Probe, private val global: RateLimiter) {

    suspend fun manifest(url: String, headers: Map<String, String>): Manifest {
        val (finalUrl, text) = http.text(url, headers, url)
        val body = text.trimStart('\uFEFF', ' ', '\r', '\n')
        if (!body.startsWith("#EXTM3U")) return Dash.parse(body, finalUrl)
        if (Hls.isMaster(body)) return Hls.parseMaster(body, finalUrl)
        val (segments, seconds) = Hls.parseMedia(body, finalUrl)
        return Manifest(listOf(Track(finalUrl, true, segments = segments)), emptyList(), seconds)
    }

    suspend fun measure(manifest: Manifest, url: String, headers: Map<String, String>): Manifest = coroutineScope {
        val slots = Semaphore(4)
        suspend fun sized(track: Track): Track {
            val size = try { slots.withPermit { size(track, url, headers, manifest.seconds) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { 0L }
            return track.copy(bytes = size)
        }
        val videos = manifest.videos.map { async { sized(it) } }
        val audios = manifest.audios.map { async { sized(it) } }
        manifest.copy(videos = videos.awaitAll(), audios = audios.awaitAll())
    }

    private suspend fun size(track: Track, url: String, headers: Map<String, String>, length: Double): Long {
        val (segments, seconds) = track.playlist?.let { val (final, text) = http.text(it, headers, url); Hls.parseMedia(text, final) } ?: (track.segments to length)
        if (segments.isEmpty()) return 0
        if (segments.all { it.length >= 0 }) return segments.sumOf { it.length }
        val media = segments.filter { !it.init && it.length < 0 }
        val asked = if (media.size <= SAMPLES) media else (0 until SAMPLES).map { media[it * (media.size - 1) / SAMPLES] }
        val sizes = asked.map { s ->
            http.execute(http.request(s.url, headers, url, "bytes=0-0")) { r ->
                r.requireSuccess()
                (if (r.code == 206) r.header("Content-Range")?.substringAfterLast('/') else r.header("Content-Length"))?.toLongOrNull()
            }
        }.filterNotNull()
        if (sizes.isEmpty()) return (track.bandwidth / 8 * seconds).toLong()
        return segments.sumOf { it.length.coerceAtLeast(0) } + (sizes.average() * media.size).toLong()
    }

    suspend fun run(rec: Record, work: File, limiter: RateLimiter): List<File> {
        val tracks = if (rec.kind == Kind.PAIR) listOf(side(rec, rec.url, true), side(rec, rec.audioTrack, false))
            else manifest(rec.url, rec.headers).chosen(rec.videoTrack, rec.audioTrack, rec.options.audioOnly)
        if (tracks.isEmpty()) throw UnsupportedStreamException("No playable tracks found")
        val plans = tracks.map { it to expand(load(it, rec), rec) }

        rec.segmentsTotal = plans.sumOf { it.second.size }
        val keys = KeyCache(rec)
        val jobs = ArrayDeque<Pair<Segment, File>>()
        var ready = 0
        val bytes = AtomicLong()
        val folders = plans.map { (track, segments) ->
            val stamp = (track.height.toString() + segments.size + segments.joinToString { "${it.url.substringBefore('?').substringAfterLast('/')}:${it.offset}:${it.length}" }).hashCode()
            File(work, (if (track.video) "v" else "a") + Integer.toHexString(stamp)).apply { mkdirs() }.also { dir ->
                segments.forEachIndexed { i, s ->
                    val file = File(dir, "%06d".format(i))
                    if (file.exists()) { ready++; bytes.addAndGet(file.length()) } else jobs += s to file
                }
            }
        }
        rec.segmentsDone = ready
        rec.streamBytes = bytes.get()
        val done = AtomicInteger(ready)
        coroutineScope {
            repeat(rec.options.connections.coerceIn(1, FileDownloader.MAX_CONNECTIONS)) {
                launch {
                    while (true) {
                        val (segment, file) = synchronized(jobs) { jobs.removeFirstOrNull() } ?: break
                        fetch(segment, file, rec, limiter, keys, bytes)
                        rec.segmentsDone = done.incrementAndGet()
                    }
                }
            }
        }
        return plans.zip(folders).map { (plan, dir) -> join(plan.second, dir, File(work, if (plan.first.video) "video" else "audio")) }
    }

    private suspend fun side(rec: Record, url: String, video: Boolean): Track {
        val headers = headersFor(url, rec)
        val track = when (probe.run(url, headers).kind) {
            null -> throw DownloadException(if (video) "The video link opens a web page, not a file" else "The sound link opens a web page, not a file")
            Kind.HLS, Kind.DASH -> manifest(url, headers).let { m -> if (video) m.pickVideo("") else m.pickAudio("", null) ?: m.pickVideo("") } ?: throw UnsupportedStreamException("No playable tracks found")
            else -> Track(url, video, segments = listOf(Segment(url)))
        }
        return track.copy(video = video)
    }

    private fun headersFor(url: String, rec: Record) = if (Media.host(url) == Media.host(rec.url)) rec.headers else rec.headers.filterKeys { it.lowercase() !in setOf("cookie", "authorization") }

    private suspend fun load(track: Track, rec: Record): List<Segment> {
        val playlist = track.playlist ?: return track.segments
        val (url, text) = http.text(playlist, rec.headers, rec.url)
        return Hls.parseMedia(text, url).first
    }

    private suspend fun expand(segments: List<Segment>, rec: Record): List<Segment> {
        val only = segments.singleOrNull()?.takeIf { it.length < 0 && it.key == null } ?: return segments
        val info = probe.run(only.url, headersFor(only.url, rec))
        if (!info.ranges || info.size <= CHUNK) return segments
        return (0 until info.size step CHUNK).map { Segment(only.url, it, minOf(CHUNK, info.size - it)) }
    }

    private suspend fun fetch(s: Segment, file: File, rec: Record, limiter: RateLimiter, keys: KeyCache, bytes: AtomicLong) {
        var failures = 0
        while (true) {
            val temp = File(file.path + ".part")
            var received = 0L
            try {
                val cipher = s.key?.let { key ->
                    Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
                        init(Cipher.DECRYPT_MODE, SecretKeySpec(keys.get(key.uri), "AES"), IvParameterSpec(key.iv ?: sequenceIv(s.sequence)))
                    }
                }
                val range = if (s.length >= 0) "bytes=${s.offset}-${s.offset + s.length - 1}" else null
                http.transfer(http.request(s.url, rec.headers, rec.url, range)) { r ->
                    r.requireSuccess()
                    if (range != null && r.code != 206) throw UnsupportedStreamException("The server does not support partial segments")
                    val expected = r.header("Content-Length")?.toLongOrNull()
                    val input = r.body!!.byteStream()
                    val buffer = ByteArray(32 * 1024)
                    temp.outputStream().use { out ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (cipher == null) out.write(buffer, 0, read) else cipher.update(buffer, 0, read)?.let(out::write)
                            received += read
                            rec.streamBytes = bytes.addAndGet(read.toLong())
                            limiter.acquire(read)
                            global.acquire(read)
                        }
                        if (expected != null && expected != received) throw IOException("Connection closed early")
                        cipher?.doFinal()?.let(out::write)
                    }
                }
                if (!temp.renameTo(file)) throw IOException("Cannot store segment")
                return
            } catch (e: CancellationException) {
                temp.delete()
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                temp.delete()
                rec.streamBytes = bytes.addAndGet(-received)
                if (e is java.security.GeneralSecurityException) throw DownloadException("Could not decrypt a segment")
                if (e !is IOException && e !is HttpStatusException) throw e
                if (e is HttpStatusException && e.linkExpired || ++failures > rec.options.maxRetries) throw e
                delay((e as? HttpStatusException)?.retryAfterMs?.coerceAtMost(60_000) ?: FileDownloader.backoff(failures))
            }
        }
    }

    private suspend fun join(segments: List<Segment>, dir: File, target: File): File {
        target.outputStream().buffered(1 shl 16).use { out ->
            val joiner = TsJoiner(out)
            segments.indices.forEach { i ->
                currentCoroutineContext().ensureActive()
                File(dir, "%06d".format(i)).inputStream().use(joiner::append)
            }
        }
        return target
    }

    private inner class KeyCache(private val rec: Record) {
        private val lock = Mutex()
        private val keys = HashMap<String, ByteArray>()

        suspend fun get(uri: String): ByteArray = lock.withLock {
            keys[uri] ?: http.execute(http.request(uri, rec.headers, rec.url)) { r ->
                r.requireSuccess()
                r.body!!.bytes()
            }.also {
                if (it.size != 16) throw UnsupportedStreamException("The server returned an invalid decryption key")
                keys[uri] = it
            }
        }
    }

    private companion object {
        const val CHUNK = 4L shl 20
        private const val SAMPLES = 6
        fun sequenceIv(sequence: Long): ByteArray = ByteBuffer.allocate(16).putLong(8, sequence).array()
    }
}
