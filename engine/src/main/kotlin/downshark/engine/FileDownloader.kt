package downshark.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

class FileDownloader(private val http: Http, private val probe: Probe, private val global: RateLimiter) {

    suspend fun run(rec: Record, file: File, limiter: RateLimiter) {
        var restarts = 0
        while (true) {
            try {
                if (rec.ranges && rec.size > 0) parallel(rec, file, limiter) else single(rec, file, limiter)
                return
            } catch (e: FileChangedException) {
                currentCoroutineContext().ensureActive()
                if (++restarts > 2) throw e
                val fresh = probe.run(rec.sourceUrl, rec.headers)
                synchronized(rec) {
                    rec.size = fresh.size
                    rec.ranges = fresh.ranges && restarts < 2
                    rec.etag = fresh.etag
                    rec.lastModified = fresh.lastModified
                    rec.parts = emptyList()
                }
            }
        }
    }

    private suspend fun parallel(rec: Record, file: File, limiter: RateLimiter) {
        val connections = rec.options.connections.coerceIn(1, MAX_CONNECTIONS)
        if (!coversFile(rec) || file.length() != rec.size) synchronized(rec) { rec.parts = split(rec.size, connections) }
        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength(rec.size)
            val pool = PartPool(rec, connections)
            coroutineScope {
                repeat(connections) { index ->
                    launch {
                        delay(index * 15L)
                        while (true) {
                            val part = pool.next() ?: break
                            if (!fetch(rec, part, raf.channel, limiter, pool, index)) break
                        }
                    }
                }
            }
            raf.channel.force(false)
        }
        if (rec.downloaded != rec.size) throw DownloadException("Download ended early")
    }

    private suspend fun fetch(rec: Record, part: Part, out: FileChannel, limiter: RateLimiter, pool: PartPool, worker: Int): Boolean {
        val urls = listOf(rec.sourceUrl) + rec.options.mirrors
        var failures = 0
        while (part.remaining > 0) {
            val before = part.done
            val url = urls[(worker + failures) % urls.size]
            try {
                download(rec, part, out, limiter, url)
                if (part.remaining > 0) throw IOException("Connection closed early")
            } catch (e: CancellationException) {
                throw e
            } catch (e: FileChangedException) {
                currentCoroutineContext().ensureActive()
                if (url == rec.sourceUrl) throw e
                failures = nextFailure(failures, false, rec, e)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (e is HttpStatusException) {
                    if (e.throttled && pool.retire(part)) return false
                    if (e.linkExpired && urls.size == 1) throw e
                } else if (e !is IOException) throw e
                failures = nextFailure(failures, part.done > before, rec, e)
                delay((e as? HttpStatusException)?.retryAfterMs?.coerceAtMost(60_000) ?: backoff(failures))
            }
        }
        pool.finished(part)
        return true
    }

    private fun nextFailure(failures: Int, progressed: Boolean, rec: Record, e: Exception): Int {
        val count = if (progressed) 1 else failures + 1
        if (count > rec.options.maxRetries) throw e
        return count
    }

    private suspend fun download(rec: Record, part: Part, out: FileChannel, limiter: RateLimiter, url: String) {
        val from = part.next
        val primary = url == rec.sourceUrl
        val validator = if (!primary) null else rec.etag.takeIf { it.isNotEmpty() && !it.startsWith("W/") } ?: rec.lastModified.ifEmpty { null }
        http.transfer(http.request(url, rec.headers, rec.url, "bytes=$from-${part.end}", validator)) { r ->
            if (r.code == 200 || r.code == 416) throw FileChangedException()
            r.requireSuccess()
            val range = r.header("Content-Range").orEmpty()
            val start = range.substringAfter("bytes ", "").substringBefore('-').trim().toLongOrNull()
            val total = range.substringAfterLast('/').toLongOrNull()
            if (start != from || (total != null && total != rec.size)) throw FileChangedException()
            val input = r.body!!.byteStream()
            val buffer = ByteArray(BUFFER)
            val cipher = rec.direct?.key?.at(from)
            while (part.remaining > 0) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                val count = minOf(read.toLong(), part.remaining).toInt()
                if (count <= 0) break
                cipher?.update(buffer, 0, count, buffer, 0)
                val bytes = ByteBuffer.wrap(buffer, 0, count)
                var position = part.next
                while (bytes.hasRemaining()) position += out.write(bytes, position)
                part.done += count
                limiter.acquire(count)
                global.acquire(count)
            }
        }
    }

    private suspend fun single(rec: Record, file: File, limiter: RateLimiter) {
        var failures = 0
        while (true) {
            synchronized(rec) { rec.parts = emptyList() }
            rec.streamBytes = 0
            try {
                http.transfer(http.request(rec.sourceUrl, rec.headers, rec.url)) { r ->
                    r.requireSuccess()
                    val expected = r.header("Content-Length")?.toLongOrNull()
                    file.outputStream().use { out ->
                        val input = r.body!!.byteStream()
                        val buffer = ByteArray(BUFFER)
                        val cipher = rec.direct?.key?.at(0)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            cipher?.update(buffer, 0, read, buffer, 0)
                            out.write(buffer, 0, read)
                            rec.streamBytes += read
                            limiter.acquire(read)
                            global.acquire(read)
                        }
                    }
                    if (expected != null && expected != rec.streamBytes) throw IOException("Connection closed early")
                }
                rec.size = rec.streamBytes
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (e is HttpStatusException && e.linkExpired || e !is IOException && e !is HttpStatusException) throw e
                failures = nextFailure(failures, false, rec, e)
                delay((e as? HttpStatusException)?.retryAfterMs?.coerceAtMost(60_000) ?: backoff(failures))
            }
        }
    }

    private class PartPool(private val rec: Record, private var active: Int) {
        private val claimed = HashSet<Part>()

        fun next(): Part? = synchronized(rec) {
            val waiting = rec.parts.firstOrNull { it !in claimed && it.remaining > 0 }
            val part = waiting ?: steal()
            if (part == null) active-- else claimed += part
            part
        }

        fun finished(part: Part) = synchronized(rec) { claimed -= part; Unit }

        fun retire(part: Part): Boolean = synchronized(rec) {
            if (active <= 1) return false
            active--
            claimed -= part
            true
        }

        private fun steal(): Part? {
            val victim = claimed.maxByOrNull { it.remaining } ?: return null
            if (victim.remaining < 2 * MIN_STEAL) return null
            val middle = victim.next + victim.remaining / 2
            val tail = Part(middle, victim.end)
            victim.end = middle - 1
            rec.parts = (rec.parts + tail).sortedBy { it.start }
            return tail
        }
    }

    companion object {
        const val MAX_CONNECTIONS = 32
        const val MIN_PART = 1L shl 20
        private const val MIN_STEAL = 256L shl 10
        private const val BUFFER = 64 * 1024

        fun backoff(failures: Int) = minOf(1000L shl (failures - 1).coerceIn(0, 5), 30_000L)

        fun split(size: Long, connections: Int): List<Part> {
            val count = minOf(connections.toLong(), (size + MIN_PART - 1) / MIN_PART).coerceAtLeast(1)
            val each = size / count
            return (0 until count).map { Part(it * each, if (it == count - 1) size - 1 else (it + 1) * each - 1) }
        }

        fun coversFile(rec: Record): Boolean {
            var expected = 0L
            for (p in rec.parts.sortedBy { it.start }) {
                if (p.start != expected || p.done < 0 || p.remaining < 0) return false
                expected = p.end + 1
            }
            return rec.parts.isNotEmpty() && expected == rec.size
        }
    }
}
