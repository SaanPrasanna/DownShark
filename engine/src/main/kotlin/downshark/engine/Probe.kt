package downshark.engine

data class ProbeResult(
    val url: String,
    val kind: Kind?,
    val size: Long,
    val ranges: Boolean,
    val mime: String,
    val fileName: String,
    val etag: String,
    val lastModified: String,
)

class Probe(private val http: Http) {
    suspend fun run(url: String, headers: Map<String, String>): ProbeResult = try {
        fetch(url, headers, "bytes=0-")
    } catch (e: HttpStatusException) {
        fetch(url, headers, null)
    }

    private suspend fun fetch(url: String, headers: Map<String, String>, range: String?): ProbeResult =
        http.execute(http.request(url, headers, url, range)) { r ->
            r.requireSuccess()
            val total = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
            val size = total ?: r.header("Content-Length")?.toLongOrNull() ?: -1
            val source = r.body!!.source()
            source.request(HEAD_BYTES)
            val head = source.buffer.clone().let { it.readByteArray(minOf(it.size, HEAD_BYTES)) }.toString(Charsets.UTF_8)
            val mime = r.header("Content-Type").orEmpty()
            val finalUrl = r.request.url.toString()
            ProbeResult(
                url = finalUrl,
                kind = Media.kindOf(finalUrl, mime, head),
                size = size,
                ranges = r.code == 206 && total != null,
                mime = mime.substringBefore(';').trim(),
                fileName = Media.fileName(finalUrl, r.header("Content-Disposition").orEmpty(), mime),
                etag = r.header("ETag").orEmpty(),
                lastModified = r.header("Last-Modified").orEmpty(),
            )
        }

    private companion object { const val HEAD_BYTES = 1024L }
}
