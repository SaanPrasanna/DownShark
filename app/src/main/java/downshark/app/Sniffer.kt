package downshark.app

import downshark.engine.Http
import downshark.engine.Kind
import downshark.engine.Manifest
import downshark.engine.Media
import downshark.engine.Probe
import downshark.engine.RateLimiter
import downshark.engine.SiteMedia
import downshark.engine.Sites
import downshark.engine.StreamDownloader
import downshark.engine.Subtitle
import downshark.engine.UnsupportedStreamException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

data class Found(
    val url: String,
    val kind: Kind,
    val fileName: String,
    val size: Long,
    val mime: String,
    val headers: Map<String, String>,
    val pageUrl: String,
    val manifest: Manifest? = null,
    val problem: String = "",
    val subtitles: List<Subtitle> = emptyList(),
    val exactName: Boolean = false,
)

class Sniffer(http: Http) {
    private val probe = Probe(http)
    val sites = Sites(http)
    private val texts = ConcurrentHashMap<String, Subtitle>()
    private val streams = StreamDownloader(http, probe, RateLimiter())
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val seen = ConcurrentHashMap.newKeySet<String>()
    private val slots = Semaphore(4)
    private val state = MutableStateFlow<List<Found>>(emptyList())
    val found: StateFlow<List<Found>> = state

    @Volatile var pageUrl = ""; private set
    @Volatile var title = ""
    @Volatile var userAgent = ""

    private class Page(val url: String, val title: String, val found: List<Found>, val seen: Set<String>)
    private var previous: Page? = null
    @Volatile private var generation = 0

    @Synchronized fun navigating(url: String) {
        previous = Page(pageUrl, title, state.value, seen.toSet())
        clear(); pageUrl = url; title = ""
    }

    @Synchronized fun pageShown(url: String) {
        if (previous != null) { previous = null; pageUrl = url }
        else if (url.substringBefore('#') != pageUrl.substringBefore('#')) { clear(); pageUrl = url }
        else return
        lookUpSite(url)
    }

    private fun lookUpSite(url: String) {
        if (!sites.handles(url)) return
        val started = generation
        scope.launch {
            val items = runCatching { fromSite(url) }.getOrNull().orEmpty()
            synchronized(this@Sniffer) { if (started == generation) items.forEach { seen += it.url; add(it) } }
            items.forEach { showSize(it, started) }
        }
    }

    private suspend fun showSize(item: Found, started: Int) {
        if (item.manifest == null || state.value.none { it.url == item.url }) return
        val sized = slots.withPermit { measured(item) }
        synchronized(this) { if (started == generation) state.update { list -> list.map { if (it.url == item.url) it.copy(manifest = sized.manifest) else it } } }
    }

    suspend fun measured(item: Found): Found =
        if (item.manifest == null || item.manifest.videos.any { it.bytes > 0 }) item else item.copy(manifest = streams.measure(item.manifest, item.url, item.headers))

    suspend fun fromSite(url: String): List<Found> {
        val media = sites.find(url, if (userAgent.isEmpty()) emptyMap() else mapOf("User-Agent" to userAgent))
        if (media.all { it.file } && media.size > 1 || media.any { it.size >= 0 }) return media.map { Found(it.url, Kind.FILE, it.name, it.size, "", it.headers, url, exactName = true) }
        return media.mapNotNull { m -> runCatching { inspect(m, url) }.getOrNull() }
    }

    private suspend fun inspect(m: SiteMedia, page: String): Found? =
        inspect(m.url, m.headers, page, any = true)?.let { it.copy(fileName = m.name.ifEmpty { it.fileName }, headers = it.headers + m.headers.filterKeys { k -> k == "Cookie" }, subtitles = m.subtitles + it.subtitles, exactName = m.name.isNotEmpty()) }

    @Synchronized fun navigationBecameDownload() {
        val old = previous ?: return
        previous = null
        clear(); pageUrl = old.url; title = old.title; seen += old.seen; state.value = old.found
    }

    @Synchronized fun clear() { generation++; job.cancelChildren(); seen.clear(); texts.clear(); state.value = emptyList() }

    fun offer(rawUrl: String, headers: Map<String, String> = emptyMap(), contentType: String = "") {
        if (rawUrl.length > 8192 || EXCLUDED.any { Media.host(pageUrl) == it || Media.host(pageUrl).endsWith(".$it") }) return
        val url = Media.cleanUrl(rawUrl)
        if (Media.extension(url) in setOf("vtt", "srt")) {
            val name = url.substringBefore('?').substringAfterLast('/')
            if (texts.size < 30 && listOf("thumb", "sprite", "storyboard", "preview", "segment").none { it in url.lowercase() } && !Regex("\\d+\\.vtt").matches(name)) texts[url] = Subtitle(name.substringBeforeLast('.'), url)
            return
        }
        if (!Media.worthProbing(url, contentType) || seen.size >= MAX_PER_PAGE || !seen.add(url)) return
        val page = pageUrl
        val started = generation
        scope.launch {
            val item = slots.withPermit { runCatching { inspect(url, headers, page) }.getOrNull() } ?: return@launch
            synchronized(this@Sniffer) { if (started == generation) add(item) }
            showSize(item, started)
        }
    }

    suspend fun inspect(url: String, headers: Map<String, String>, page: String, any: Boolean = false): Found? {
        val sent = buildMap {
            put("User-Agent", userAgent)
            if (page.isNotEmpty()) put("Referer", page)
            putAll(headers.filterKeys { !it.equals("Cookie", true) })
        }.filterValues { it.isNotEmpty() }
        val info = probe.run(url, sent)
        val kind = info.kind ?: return null
        if (kind == Kind.FILE && !any && !Media.isMediaFile(info.url, info.mime, info.size)) return null
        val name = if (kind == Kind.FILE) info.fileName else info.fileName.substringBeforeLast('.') + ".mp4"
        val base = Found(url, kind, name, info.size, info.mime, sent, page)
        if (kind == Kind.FILE) return base
        return try {
            streams.manifest(url, sent).let { base.copy(manifest = it, size = -1, subtitles = it.subtitles) }
        } catch (e: UnsupportedStreamException) {
            base.copy(problem = e.message.orEmpty(), size = -1)
        }
    }

    fun named(item: Found): Found =
        item.copy(subtitles = if (item.kind == Kind.FILE && !item.mime.startsWith("video")) emptyList() else (item.subtitles + texts.values).distinctBy { it.url }).let { named(it, title) }

    private fun named(item: Found, title: String) =
        if (title.isBlank() || item.exactName) item else item.copy(fileName = Media.safeName(title) + "." + item.fileName.substringAfterLast('.', "mp4"))

    private fun add(item: Found) = state.update { list ->
        fun children(f: Found) = f.manifest?.let { m -> (m.videos + m.audios).mapNotNull { it.playlist } }.orEmpty().toSet()
        if (list.any { item.url in children(it) }) list
        else (list.filter { it.url !in children(item) } + item).sortedByDescending { it.kind != Kind.FILE }
    }

    companion object {
        private const val MAX_PER_PAGE = 80
        private val EXCLUDED = listOf("youtube.com", "youtu.be")

        val SCRIPT = """
(function () {
  if (window.__fd) return; Object.defineProperty(window, '__fd', { value: 1 });
  var port = window.downshark; if (!port) return;
  var sent = new Set();
  var media = /https?:(?:\\?\/){2}[^"'\s<>\\]+(?:\\\/[^"'\s<>\\]+)*\.(?:m3u8|mpd|mp4|m4v|webm|mkv|mov|mp3|m4a)(?:\?(?:[^"'\s<>\\]|\\u0026|\\\/)*)?/gi;
  function send(url, type) {
    try {
      url = new URL(url, document.baseURI).href;
      if (!/^https?:/.test(url) || sent.has(url) || sent.size > 300) return;
      sent.add(url); port.postMessage(JSON.stringify({ u: url, t: type || '' }));
    } catch (e) {}
  }
  function scan(text) {
    if (!text || text.length > 3000000) return;
    (text.match(media) || []).slice(0, 60).forEach(function (u) { send(u.replace(/\\\//g, '/').replace(/\\u0026/gi, '&').replace(/&amp;/g, '&')); });
  }
  function body(url, type, text) {
    if (/^\s*#EXTM3U/.test(text)) send(url, 'application/vnd.apple.mpegurl');
    else if (/<MPD[\s>]/.test(text.slice(0, 2000))) send(url, 'application/dash+xml');
    else scan(text);
  }
  function readable(type) { return /json|text|xml|mpegurl/i.test(type) || !type; }
  var realFetch = window.fetch;
  if (realFetch) window.fetch = function () {
    var p = realFetch.apply(this, arguments);
    p.then(function (r) {
      var type = r.headers.get('content-type') || '', size = +(r.headers.get('content-length') || 0);
      if (/^(video|audio)\//i.test(type) || /mpegurl|dash\+xml/i.test(type)) send(r.url, type);
      else if (readable(type) && size < 3000000 && !/event-stream/i.test(type)) r.clone().text().then(function (t) { body(r.url, type, t); }).catch(function () {});
    }).catch(function () {});
    return p;
  };
  var open = XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open = function () {
    this.addEventListener('load', function () {
      try {
        var type = this.getResponseHeader('content-type') || '';
        if (/^(video|audio)\//i.test(type) || /mpegurl|dash\+xml/i.test(type)) send(this.responseURL, type);
        else if (this.responseType === '' || this.responseType === 'text') body(this.responseURL, type, this.responseText);
        else if (this.responseType === 'json' && this.response) scan(JSON.stringify(this.response));
      } catch (e) {}
    });
    return open.apply(this, arguments);
  };
  function elements() {
    document.querySelectorAll('video[src],audio[src],video source[src],audio source[src]').forEach(function (e) { send(e.src, e.type || (e.closest('audio') ? 'audio/unknown' : 'video/unknown')); });
  }
  var timer = 0;
  document.addEventListener('DOMContentLoaded', function () {
    elements(); scan(document.documentElement.outerHTML);
    new MutationObserver(function () { clearTimeout(timer); timer = setTimeout(elements, 400); }).observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['src'] });
  });
})();
""".trimIndent()
    }
}
