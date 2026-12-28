package downshark.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class PageLink(val url: String, val text: String, val page: String)

class Grabber(private val http: Http) {
    data class Progress(val pages: Int, val queued: Int, val links: Int)

    suspend fun run(start: String, headers: Map<String, String>, depth: Int, maxPages: Int = 200, onProgress: (Progress) -> Unit = {}): List<PageLink> {
        val found = LinkedHashMap<String, PageLink>()
        val visited = hashSetOf(key(start))
        var level = listOf(start)
        var pages = 0
        val slots = Semaphore(4)
        for (d in 0..depth) {
            val next = LinkedHashSet<String>()
            coroutineScope {
                level.map { url ->
                    async {
                        slots.withPermit {
                            val result = try { page(url, headers, start) } catch (e: CancellationException) { throw e } catch (e: Exception) { if (url == start) throw e else null }
                            synchronized(found) {
                                pages++
                                result?.forEach { l ->
                                    found.putIfAbsent(l.url, l)
                                    if (Media.host(l.url) == Media.host(start) && isPage(l.url)) next += l.url
                                }
                                onProgress(Progress(pages, next.size, found.size))
                            }
                        }
                    }
                }.awaitAll()
            }
            level = next.filter { visited.add(key(it)) }.take(maxPages - pages)
            if (level.isEmpty()) break
        }
        return found.values.toList()
    }

    private suspend fun page(url: String, headers: Map<String, String>, start: String): List<PageLink>? =
        http.execute(http.request(url, headers + ("Referer" to start), start)) { r ->
            r.requireSuccess()
            val type = r.header("Content-Type").orEmpty()
            if (type.isNotEmpty() && "html" !in type) return@execute null
            val source = r.body!!.source(); source.request(MAX_PAGE)
            parse(source.buffer.readUtf8(minOf(source.buffer.size, MAX_PAGE)), r.request.url.toString())
        }

    companion object {
        private const val MAX_PAGE = 4L shl 20
        private val TAG = Regex("<(a|img|video|audio|source|link|iframe|embed|area|track|base)\\b([^>]*)>", RegexOption.IGNORE_CASE)
        private val ATTRIBUTE = Regex("([a-zA-Z-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))")
        private val PAGES = setOf("", "html", "htm", "php", "asp", "aspx", "jsp", "shtml", "cgi")
        private fun isPage(url: String) = Media.extension(url) in PAGES
        private fun key(url: String) = url.substringBefore('#').trimEnd('/')

        fun parse(html: String, pageUrl: String): List<PageLink> {
            var base = pageUrl
            val clean = html.replace(Regex("<!--.*?-->|<script\\b.*?</script>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), " ")
            val out = LinkedHashMap<String, PageLink>()
            for (m in TAG.findAll(clean)) {
                val a = ATTRIBUTE.findAll(m.groupValues[2]).associate { it.groupValues[1].lowercase() to unescape(it.groupValues.drop(2).firstOrNull(String::isNotEmpty).orEmpty()) }
                val tag = m.groupValues[1].lowercase()
                if (tag == "base") { a["href"]?.let { base = Media.resolve(pageUrl, it) }; continue }
                if (tag == "link" && a["rel"]?.lowercase() in setOf("stylesheet", "preconnect", "dns-prefetch", "canonical", "icon", "shortcut icon", "manifest")) continue
                val refs = listOfNotNull(a["href"], a["src"], a["data-src"], a["poster"]) + a["srcset"].orEmpty().split(',').map { it.trim().substringBefore(' ') }
                val text = if (tag == "a") clean.substring(m.range.last + 1, minOf(clean.length, m.range.last + 400)).substringBefore("</a", "").replace(Regex("<[^>]*>"), " ").replace(Regex("\\s+"), " ").trim() else a["alt"] ?: a["title"].orEmpty()
                for (ref in refs) {
                    if (ref.isBlank() || ref.startsWith("#")) continue
                    val url = Media.resolve(base, ref).substringBefore('#')
                    if (url.startsWith("http://", true) || url.startsWith("https://", true) || url.startsWith("magnet:")) out.putIfAbsent(url, PageLink(url, unescape(text).take(200), pageUrl))
                }
            }
            return out.values.toList()
        }

        private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&#x2F;", "/").replace("&nbsp;", " ").replace("&amp;", "&")
    }
}
