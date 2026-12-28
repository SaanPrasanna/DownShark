package downshark.engine

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.Reader
import java.net.URLDecoder
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

object Load {
    const val DOCUMENT = 1; const val POPUP = 2; const val FRAME = 4; const val SCRIPT = 8; const val IMAGE = 16; const val STYLE = 32
    const val FONT = 64; const val MEDIA = 128; const val XHR = 256; const val SOCKET = 512; const val PING = 1024; const val OBJECT = 2048; const val OTHER = 4096
    const val NORMAL = 8191 and (DOCUMENT or POPUP).inv()
}

class Site private constructor(val host: String) {
    val domain: String = "https://$host/".toHttpUrlOrNull()?.topPrivateDomain() ?: host
    val names: List<String> = buildList {
        var h = host
        while (true) { add(h); val dot = h.indexOf('.'); if (dot < 0) break; h = h.substring(dot + 1) }
        val ending = domain.substringAfter('.', "")
        if (ending.isNotEmpty()) { var n = host.removeSuffix(".$ending"); while (n.isNotEmpty()) { add("$n.*"); n = n.substringAfter('.', "") } }
    }
    companion object {
        private val cache = ConcurrentHashMap<String, Site>()
        fun of(host: String): Site { val h = host.lowercase().trimEnd('.'); return cache[h] ?: Site(h).also { if (cache.size > 2000) cache.clear(); cache[h] = it } }
        fun ofUrl(url: String): Site { val (from, to) = hostRange(url); return of(url.substring(from, to)) }
        fun hostRange(url: String): Pair<Int, Int> {
            val start = url.indexOf("://").let { if (it < 0) return 0 to 0 else it + 3 }
            var end = start; while (end < url.length && url[end] != '/' && url[end] != '?' && url[end] != '#') end++
            val at = url.lastIndexOf('@', end - 1); val from = if (at >= start) at + 1 else start
            if (from < end && url[from] == '[') return from to end
            val port = url.indexOf(':', from); return from to if (port in from until end) port else end
        }
    }
}

class FilterSource(val trusted: Boolean, val include: (String) -> Reader? = { null }, val open: () -> Reader)

class Blocked(val redirect: String?)

class PageRules(val hide: List<String>, val procedural: List<String>, val scripts: List<List<String>>, val generic: Boolean)

class FilterEngine private constructor(b: Builder) {
    private val hosts = b.hostSets(); private val important = Index(b.kept(b.important)); private val block = Index(b.kept(b.block)); private val allow = Index(b.kept(b.allow))
    private val redirects = Index(b.kept(b.redirects)); private val noRedirects = Index(b.kept(b.noRedirects)); private val skips = Index(b.kept(b.skips)); private val pages = Index(b.kept(b.pages))
    private val site = b.site; private val siteExcept = b.siteExcept; private val sitePatterns = b.sitePatterns
    private val keyed = b.keyed; private val complexProcedural = b.complex.filter { procedural(it) }; private val complex = b.complex - complexProcedural.toSet()
    val size = hosts.sumOf { it.hashes.size } + important.size + block.size + allow.size + redirects.size + skips.size + pages.size + b.cosmetic
    internal val untokened get() = block.untokened + allow.untokened

    fun check(url: String, load: Int, page: String, frame: String = page, method: String = "GET"): Blocked? {
        val r = Ask(url, load, Site.ofUrl(frame), Site.ofUrl(page), method)
        val strong = important.find(r)
        val hit = strong ?: block.find(r)
        if (hit == null && hosts.none { it.matches(r) }) return null
        if (strong == null && (allow.find(r) != null || load and Load.NORMAL == 0 && allow.find(Ask(url, Load.NORMAL, r.frame, r.page, method)) != null)) return null
        val redirect = (hit?.extra?.takeIf { it.isNotEmpty() } ?: redirects.find(r)?.extra)?.takeIf { noRedirects.find(r) == null }
        return Blocked(redirect?.substringBeforeLast(':')?.takeIf { redirect.substringAfterLast(':').toIntOrNull() != null } ?: redirect)
    }

    fun skip(url: String, page: String = url): String? {
        val r = Ask(url, Load.DOCUMENT, Site.ofUrl(page), Site.ofUrl(page), "GET")
        val steps = skips.find(r)?.extra ?: return null
        return runCatching { follow(url, steps) }.getOrNull()?.takeIf { it != url && it.toHttpUrlOrNull() != null }
    }

    private fun follow(url: String, steps: String): String? {
        var v = url
        for (step in splitSteps(steps)) v = when {
            step == "-blocked" -> v
            step == "+https" -> if (v.startsWith("http")) v.replaceFirst("http://", "https://") else "https://" + v.trimStart('/')
            step == "-base64" || step == "-safebase64" -> String(Base64.getDecoder().decode(v.trim().replace('-', '+').replace('_', '/').trimEnd('=').let { it + "=".repeat((4 - it.length % 4) % 4) }))
            step == "-uricomponent" -> URLDecoder.decode(v.replace("+", "%2B"), "UTF-8")
            step == "#" -> v.substringAfter('#', "").ifEmpty { return null }
            step.startsWith("?") -> params(v).firstOrNull { it.first == step.drop(1) }?.second ?: return null
            step.startsWith("&") -> params(v).getOrNull(step.drop(1).toInt() - 1)?.first ?: return null
            step.startsWith("/") -> Regex(step.substring(1, step.lastIndexOf('/'))).find(v)?.groupValues?.getOrNull(1) ?: return null
            else -> return null
        }
        return v
    }
    private fun splitSteps(s: String): List<String> = if (!s.startsWith("/")) s.split(' ').filter { it.isNotEmpty() } else { val end = Regex("/( |$)").findAll(s, 1).last().range.first; listOf(s.substring(0, end + 1)) + s.substring(end + 1).split(' ').filter { it.isNotEmpty() } }
    private fun params(url: String) = url.substringAfter('?', "").substringBefore('#').split('&').filter { it.isNotEmpty() }.map { decode(it.substringBefore('=')) to decode(it.substringAfter('=', "")) }
    private fun decode(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    fun page(url: String, top: String = url): PageRules {
        val s = Site.ofUrl(url)
        val r = Ask(url, Load.DOCUMENT, s, Site.ofUrl(top), "GET")
        var hidden = true; var specific = true; var generic = true
        pages.each(r) { when (it.extra) { "elemhide" -> hidden = false; "specifichide" -> specific = false; else -> generic = false } }
        val except = exceptions(s)
        val all = LinkedHashSet<String>()
        (s.names + "*").forEach { n -> site[n]?.let(all::addAll) }
        sitePatterns.forEach { (p, body) -> if (p.containsMatchIn(s.host)) all += body }
        all.removeAll(except)
        val (scripts, looks) = all.partition { it.startsWith(SCRIPT) }
        val (procedural, hide) = (if (hidden && specific) looks else emptyList()).partition { procedural(it) }
        return PageRules(hide + if (hidden && generic) complex.filter { it !in except } else emptyList(),
            procedural + if (hidden && generic) complexProcedural.filter { it !in except } else emptyList(),
            if ("$SCRIPT)" in except) emptyList() else scripts.map(::arguments).filter { it.isNotEmpty() }, hidden && generic)
    }

    fun generic(url: String, names: Collection<String>): List<String> {
        val found = names.flatMap { keyed[it].orEmpty() }
        if (found.isEmpty()) return found
        val except = exceptions(Site.ofUrl(url))
        return found.filter { it !in except }
    }

    private fun exceptions(s: Site): Set<String> { var r: HashSet<String>? = null; (s.names + "*").forEach { n -> siteExcept[n]?.let { l -> (r ?: HashSet<String>().also { r = it }).addAll(l) } }; return r ?: emptySet() }

    private class Ask(val url: String, val load: Int, val frame: Site, val page: Site, val method: String) {
        val lower = url.lowercase()
        val range = Site.hostRange(url)
        val site = Site.of(url.substring(range.first, range.second))
        val third = site.domain != frame.domain
        val tokens = tokens(lower)
    }

    private class HostSet(val load: Int, val party: Int, val hashes: LongArray) {
        fun matches(r: Ask): Boolean {
            val fits = load and r.load != 0 || load == Load.NORMAL && r.third
            return fits && partyFits(party, r) && r.site.names.any { '*' !in it && hashes.binarySearch(hash(it)) >= 0 }
        }
    }

    private class Names(text: String) {
        private val yes = HashSet<String>(); private val no = HashSet<String>(); private val yesPatterns = ArrayList<Regex>(0); private val noPatterns = ArrayList<Regex>(0)
        init {
            for (raw in splitNames(text)) {
                val not = raw.startsWith("~"); val n = raw.removePrefix("~")
                if (n.startsWith("/")) regex(n.trim('/'))?.let { (if (not) noPatterns else yesPatterns) += it } else if (n.isNotEmpty()) (if (not) no else yes) += n.lowercase()
            }
        }
        val plain: Set<String>? get() = yes.takeIf { it.isNotEmpty() && yesPatterns.isEmpty() }
        fun has(s: Site) = s.names.any { it in yes } || yesPatterns.any { it.containsMatchIn(s.host) }
        fun hasNot(s: Site) = no.isNotEmpty() && s.names.any { it in no } || noPatterns.any { it.containsMatchIn(s.host) }
        fun fits(s: Site, or: Site = s) = !hasNot(s) && (yes.isEmpty() && yesPatterns.isEmpty() || has(s) || or !== s && has(or))
        private fun splitNames(t: String): List<String> {
            if ('/' !in t) return t.split('|')
            val out = ArrayList<String>(); var i = 0
            while (i < t.length) {
                val re = t.startsWith("/", i) || t.startsWith("~/", i)
                var end = if (re) t.indexOf("/|", t.indexOf('/', i) + 1).let { if (it < 0) t.length else it + 1 } else t.indexOf('|', i).let { if (it < 0) t.length else it }
                if (end > t.length) end = t.length
                out += t.substring(i, end); i = end + 1
            }
            return out
        }
    }

    private class Rule(val pattern: String, val flags: Int, val load: Int, val party: Int, val from: Names?, val to: Names?, val deny: Names?, val methods: String?, val extra: String?, val key: Long) {
        private var compiled: Regex? = null
        fun matches(r: Ask): Boolean {
            if (load and r.load == 0 || !partyFits(party, r)) return false
            if (from != null && !from.fits(r.frame, r.page) || to != null && !to.fits(r.site) || deny != null && deny.has(r.site)) return false
            if (methods != null) { val m = r.method.lowercase(); val l = methods.split('|'); if ("~$m" in l || l.none { it.startsWith("~") } && m !in l) return false }
            val url = if (flags and CASE != 0) r.url else r.lower
            if (flags and REGEX != 0) {
                val c = compiled ?: (regex(pattern, flags and CASE == 0) ?: NEVER).also { compiled = it }
                return c.containsMatchIn(r.url)
            }
            if (pattern.isEmpty()) return true
            val end = flags and END != 0
            if (flags and START != 0) return glob(pattern, url, 0, false, end)
            if (flags and HOST == 0) return glob(pattern, url, 0, true, end)
            var at = r.range.first
            while (at < r.range.second) { if (glob(pattern, url, at, false, end)) return true; at = url.indexOf('.', at).let { if (it < 0) return false else it + 1 } }
            return false
        }
    }

    private class Index(rules: List<Rule>) {
        val size = rules.size
        private val words = HashMap<Int, ArrayList<Rule>>(); private val from = HashMap<String, ArrayList<Rule>>(); private val to = HashMap<String, ArrayList<Rule>>(); private val rest = ArrayList<Rule>()
        val untokened get() = rest.size
        init {
            val count = IntArray(1 shl 16)
            rules.forEach { r -> ruleTokens(r).forEach { count[it and 0xffff]++ } }
            for (r in rules) {
                val best = ruleTokens(r).minByOrNull { count[it and 0xffff] + if (it in COMMON) 1_000_000 else 0 }
                val f = r.from?.plain; val t = r.to?.plain
                if (best != null && (best !in COMMON || f == null && t == null)) words.getOrPut(best) { ArrayList(1) } += r
                else if (f != null) f.forEach { from.getOrPut(it) { ArrayList(1) } += r }
                else if (t != null) t.forEach { to.getOrPut(it) { ArrayList(1) } += r }
                else rest += r
            }
            words.values.forEach { it.trimToSize() }
        }
        inline fun each(r: Ask, use: (Rule) -> Unit) {
            for (t in r.tokens) words[t]?.forEach { if (it.matches(r)) use(it) }
            if (from.isNotEmpty()) { r.frame.names.forEach { n -> from[n]?.forEach { if (it.matches(r)) use(it) } }; if (r.page !== r.frame) r.page.names.forEach { n -> from[n]?.forEach { if (it.matches(r)) use(it) } } }
            if (to.isNotEmpty()) r.site.names.forEach { n -> to[n]?.forEach { if (it.matches(r)) use(it) } }
            rest.forEach { if (it.matches(r)) use(it) }
        }
        fun find(r: Ask): Rule? { each(r) { return it }; return null }

        private fun ruleTokens(r: Rule): List<Int> {
            if (r.flags and REGEX != 0) return emptyList()
            val p = r.pattern.lowercase(); val out = ArrayList<Int>(4); var i = 0
            while (i < p.length) {
                if (!word(p[i])) { i++; continue }
                val s = i; while (i < p.length && word(p[i])) i++
                val left = if (s == 0) r.flags and (HOST or START) != 0 else p[s - 1] != '*'
                val right = if (i == p.length) r.flags and END != 0 else p[i] != '*'
                if (left && right && i - s > 1) out += wordHash(p, s, i)
            }
            return out
        }
    }

    private class Builder {
        val important = ArrayList<Rule>(); val block = ArrayList<Rule>(); val allow = ArrayList<Rule>(); val redirects = ArrayList<Rule>(); val noRedirects = ArrayList<Rule>(); val skips = ArrayList<Rule>(); val pages = ArrayList<Rule>()
        val site = HashMap<String, ArrayList<String>>(); val siteExcept = HashMap<String, ArrayList<String>>(); val sitePatterns = ArrayList<Pair<Regex, String>>()
        val keyed = HashMap<String, ArrayList<String>>(); val complexSet = LinkedHashSet<String>(); val complex get() = complexSet.toList()
        var cosmetic = 0
        private val sets = HashMap<Int, LongList>(); private val cancelled = HashSet<Long>(); private val cancelledHosts = HashSet<Pair<Int, Long>>()

        fun kept(l: List<Rule>) = if (cancelled.isEmpty()) l else l.filter { it.key !in cancelled }
        fun hostSets() = sets.map { (k, v) -> HostSet(k shr 3, k and 7, cancelledHosts(k).let { gone -> v.sorted { it !in gone } }) }
        private fun cancelledHosts(k: Int) = cancelledHosts.filter { it.first == k }.map { it.second }.toSet()

        fun read(source: FilterSource, reader: Reader, depth: Int = 0) {
            val state = kotlin.collections.ArrayDeque<Boolean>()
            reader.useLines { lines -> lines.forEach { raw ->
                val line = raw.trim()
                if (line.startsWith("!#")) when {
                    line.startsWith("!#if ") -> state.addLast(condition(line.drop(5)))
                    line.startsWith("!#else") -> state.removeLastOrNull()?.let { state.addLast(!it) }
                    line.startsWith("!#endif") -> state.removeLastOrNull()
                    line.startsWith("!#include ") && depth < 3 && state.all { it } -> source.include(line.drop(10).trim())?.let { read(source, it, depth + 1) }
                } else if (line.isNotEmpty() && line[0] != '!' && !(line[0] == '[' && line.endsWith(']')) && state.all { it }) runCatching { add(line, source.trusted) }
            } }
        }

        private fun condition(text: String): Boolean = text.trim().removeSurrounding("(", ")").split("||").any { part -> part.split("&&").all { t -> t.trim().trim('(', ')').let { if (it.startsWith("!")) it.drop(1) !in PLATFORM else it in PLATFORM } } }

        private fun add(line: String, trusted: Boolean) {
            val mark = mark(line)
            if (mark != null) { cosmetic(line.substring(0, mark.first), line.substring(mark.first, mark.second), line.substring(mark.second).trim(), trusted); return }
            if (line[0] == '#') return
            val words = line.substringBefore(" #").trim()
            if (' ' in words || '\t' in words) { val l = words.split(Regex("\\s+")); if (isIp(l[0])) { l.drop(1).forEach { if (isHost(it)) host(it.lowercase(), Load.NORMAL, 0, false) }; return } }
            else if (isHost(words) && !isIp(words)) { host(words.lowercase(), Load.NORMAL, 0, false); return }
            network(line)
        }

        private fun host(h: String, load: Int, party: Int, cancel: Boolean) { val k = load shl 3 or party; if (cancel) cancelledHosts += k to hash(h) else sets.getOrPut(k) { LongList() }.add(hash(h)) }

        private fun network(raw: String) {
            var line = raw; val except = line.startsWith("@@"); if (except) line = line.drop(2)
            val at = optionsAt(line)
            var pattern = if (at < 0) line else line.substring(0, at)
            val options = if (at < 0) emptyList() else options(line, at + 1)
            var yes = 0; var no = 0; var party = 0; var flags = 0; var from: String? = null; var to: String? = null; var deny: String? = null; var methods: String? = null
            var redirect: String? = null; var redirectOnly = false; var skip: String? = null; var bad = false; var strong = false; var pageRule: String? = null; var all = false
            for (o in options) {
                val not = o.startsWith("~"); val name = o.removePrefix("~").substringBefore('='); val value = o.substringAfter('=', "")
                val bits = LOADS[name]
                when {
                    bits != null -> if (not) no = no or bits else yes = yes or bits
                    name == "all" -> all = true
                    name == "third-party" || name == "3p" -> party = if (not) 1 else 3
                    name == "first-party" || name == "1p" -> party = if (not) 3 else 1
                    name == "strict1p" -> party = 4
                    name == "strict3p" -> party = 5
                    name == "domain" || name == "from" -> from = value
                    name == "to" -> to = value
                    name == "denyallow" -> deny = value
                    name == "method" -> methods = value.lowercase()
                    name == "match-case" -> flags = flags or CASE
                    name == "important" -> strong = true
                    name == "badfilter" -> bad = true
                    name == "redirect" || name == "rewrite" -> redirect = value
                    name == "redirect-rule" -> { redirect = value; redirectOnly = true }
                    name == "empty" -> redirect = "empty"
                    name == "mp4" -> { redirect = "noop-1s.mp4"; yes = yes or Load.MEDIA }
                    name == "urlskip" -> skip = value
                    name == "elemhide" || name == "ehide" -> pageRule = "elemhide"
                    name == "generichide" || name == "ghide" -> pageRule = "generichide"
                    name == "specifichide" || name == "shide" -> pageRule = "specifichide"
                    name == "reason" || name.all { it == '_' } -> Unit
                    else -> return
                }
            }
            if (skip != null || pageRule != null) yes = Load.DOCUMENT
            val load = (if (all) 8191 else if (yes != 0) yes else Load.NORMAL) and no.inv()
            if (pattern.length > 1 && pattern.startsWith("/") && pattern.endsWith("/")) { flags = flags or REGEX; pattern = pattern.substring(1, pattern.length - 1) }
            else {
                if (pattern.startsWith("||")) { flags = flags or HOST; pattern = pattern.drop(2) } else if (pattern.startsWith("|")) { flags = flags or START; pattern = pattern.drop(1) }
                if (pattern.endsWith("|")) { flags = flags or END; pattern = pattern.dropLast(1) }
                if (pattern.startsWith("*") && flags and (HOST or START) != 0) flags = flags and (HOST or START).inv()
                pattern = pattern.trimStart('*'); if (flags and END == 0) pattern = pattern.trimEnd('*')
                if (flags and CASE == 0) pattern = pattern.lowercase()
                val bare = pattern.removeSuffix("^")
                if (flags == HOST && pattern.endsWith("^") && !except && from == null && to == null && deny == null && methods == null && redirect == null && skip == null && pageRule == null && !strong && isHost(bare)) { host(bare, load, party, bad); return }
                if (pattern.length < 2 && from == null && to == null && options.isEmpty()) return
            }
            val key = hash("$except|$pattern|$flags|$load|$party|$from|$to|$deny|$methods|$redirect|$redirectOnly|$skip|$pageRule|$strong")
            if (bad) { cancelled += key; return }
            val rule = Rule(pattern, flags, load, party, from?.let(::Names), to?.let(::Names), deny?.let(::Names), methods, skip ?: pageRule ?: redirect, key)
            when {
                pageRule != null -> if (except) pages += rule
                skip != null -> if (!except) skips += rule
                redirect != null && except -> noRedirects += rule
                redirectOnly -> redirects += rule
                except -> allow += rule
                strong -> important += rule
                else -> block += rule
            }
        }

        private fun optionsAt(line: String): Int {
            var i = if (line.startsWith("/")) line.indexOf("/$", 1).let { if (it < 0 && line.endsWith("/")) return -1 else if (it < 0) 0 else it + 1 } else 0
            while (true) { i = line.indexOf('$', i); if (i < 0) return -1; if (optionAt(line, i + 1)) return i; i++ }
        }

        private fun cosmetic(names: String, mark: String, text: String, trusted: Boolean) {
            if ('$' in mark || '%' in mark || text.isEmpty() || text[0] == '^') return
            val body = if (text.startsWith(SCRIPT)) text else text.replace(":-abp-has(", ":has(").replace(":-abp-contains(", ":has-text(").replace(":contains(", ":has-text(")
            if (":-abp-properties(" in body || ":shadow(" in body || "{" in body && ":style(" !in body && !body.startsWith(SCRIPT)) return
            if (body.startsWith(SCRIPT) && !trusted && body.startsWith(SCRIPT + "trusted-")) return
            val except = '@' in mark; val target = if (except) siteExcept else site
            cosmetic++
            if (names.startsWith("/") && names.endsWith("/")) { if (!except) regex(names.trim('/'))?.let { sitePatterns += it to body }; return }
            var positive = false
            for (raw in names.split(',')) {
                val n = raw.trim().lowercase()
                if (n.isEmpty() || '/' in n) { if (n.isNotEmpty()) positive = true; continue }
                if (n.startsWith("~")) (if (except) site else siteExcept).getOrPut(n.drop(1)) { ArrayList(1) } += body
                else if (n == "*" && !except && !body.startsWith(SCRIPT)) continue
                else { positive = true; target.getOrPut(n) { ArrayList(1) } += body }
            }
            if (positive) return
            if (except || body.startsWith(SCRIPT)) { target.getOrPut("*") { ArrayList(1) } += body; return }
            val key = KEY.find(body)
            if (key != null && !procedural(body)) keyed.getOrPut(key.value) { ArrayList(1) } += body else complexSet += body
        }
    }

    private class LongList {
        private var data = LongArray(16); private var n = 0
        fun add(v: Long) { if (n == data.size) data = data.copyOf(n * 2); data[n++] = v }
        fun sorted(keep: (Long) -> Boolean): LongArray = data.copyOf(n).also { it.sort() }.let { a -> var last = 0L; var k = 0; for (i in a.indices) if ((i == 0 || a[i] != last) && keep(a[i])) { last = a[i]; a[k++] = last }; a.copyOf(k) }
    }

    companion object {
        private const val CASE = 1; private const val HOST = 2; private const val START = 4; private const val END = 8; private const val REGEX = 16
        private const val SCRIPT = "+js("
        private val NEVER = Regex("(?!)")
        private val PLATFORM = setOf("env_chromium", "env_mobile", "ext_ublock", "true")
        private val KEY = Regex("^[.#](?:-?[A-Za-z_]|-[A-Za-z_-])[\\w-]*(?![\\w\\\\-])")
        private val PROCEDURAL = Regex(":(?:has-text|upward|remove|remove-attr|remove-class|style|matches-css(?:-before|-after)?|matches-attr|matches-path|matches-media|min-text-length|others|xpath|watch-attr|if|if-not)\\(")
        private val LOADS = mapOf("document" to Load.DOCUMENT, "doc" to Load.DOCUMENT, "popup" to Load.POPUP, "popunder" to Load.POPUP, "subdocument" to Load.FRAME, "frame" to Load.FRAME, "script" to Load.SCRIPT,
            "image" to Load.IMAGE, "stylesheet" to Load.STYLE, "css" to Load.STYLE, "font" to Load.FONT, "media" to Load.MEDIA, "xmlhttprequest" to Load.XHR, "xhr" to Load.XHR, "websocket" to Load.SOCKET,
            "ping" to Load.PING, "beacon" to Load.PING, "object" to Load.OBJECT, "object-subrequest" to Load.OBJECT, "other" to Load.OTHER)
        private val OPTIONS = "document doc popup popunder subdocument frame script image stylesheet css font media xmlhttprequest xhr websocket ping beacon object object-subrequest other all third-party 3p first-party 1p strict1p strict3p domain from to denyallow method match-case important badfilter redirect redirect-rule rewrite empty mp4 urlskip elemhide ehide generichide ghide specifichide shide reason csp permissions header ipaddress cname replace uritransform removeparam queryprune inline-script inline-font webrtc genericblock requestheader responseheader app ctag dnstype client dnsrewrite cookie jsonprune hls removeheader stealth jsinject urlblock content extension network referrerpolicy".split(' ').toSet()
        private val COMMON = "http https www com net org js css html htm php png jpg gif images img static assets cdn min api index script scripts".split(' ').map { wordHash(it, 0, it.length) }.toSet()

        val EMPTY = load(emptyList())
        fun load(sources: List<FilterSource>): FilterEngine = FilterEngine(Builder().also { b -> sources.forEach { s -> runCatching { b.read(s, s.open()) } } })

        private fun procedural(selector: String) = ':' in selector && PROCEDURAL.containsMatchIn(selector)
        private fun isIp(s: String) = ':' in s || s.isNotEmpty() && s.all { it in '0'..'9' || it == '.' }
        private fun isHost(s: String): Boolean {
            val dot = s.lastIndexOf('.')
            if (dot < 1 || s.length - dot < 3 || s[0] == '-' || s[0] == '.' || ".." in s) return false
            return s.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '-' || it == '_' }
        }
        private fun optionAt(s: String, from: Int): Boolean {
            val start = if (from < s.length && s[from] == '~') from + 1 else from
            var i = start; while (i < s.length && s[i] != '=' && s[i] != ',') { if (!(s[i] in 'a'..'z' || s[i] in '0'..'9' || s[i] == '-' || s[i] == '_')) return false; i++ }
            return i > start && s.substring(start, i).let { it in OPTIONS || it.all { c -> c == '_' } }
        }
        private fun options(s: String, from: Int): List<String> {
            val out = ArrayList<String>(3); var start = from; var i = s.indexOf(',', from)
            while (i >= 0) { if (optionAt(s, i + 1)) { out += s.substring(start, i); start = i + 1 }; i = s.indexOf(',', i + 1) }
            out += s.substring(start); return out
        }
        private fun partyFits(party: Int, r: Ask) = when (party) { 0 -> true; 1 -> !r.third; 3 -> r.third; 4 -> r.site.host == r.frame.host; else -> r.site.host != r.frame.host }
        private fun regex(p: String, ignoreCase: Boolean = true): Regex? = runCatching { if (ignoreCase) Regex(p, RegexOption.IGNORE_CASE) else Regex(p) }.getOrNull()
        private fun mark(line: String): Pair<Int, Int>? {
            var i = line.indexOf('#')
            while (i >= 0) {
                var j = i + 1; while (j < line.length && line[j] in "@?$%") j++
                val next = line.getOrElse(j + 1) { ' ' }
                if (j < line.length && line[j] == '#' && (next !in " \t#" || next == '#' && line.getOrElse(j + 2) { ' ' } !in " \t#") && (i == 0 || line[i - 1] != ' ')) return i to j + 1
                i = line.indexOf('#', i + 1)
            }
            return null
        }
        private fun hash(s: String): Long { var h = -3750763034362895579L; for (c in s) { h = h xor c.code.toLong(); h *= 1099511628211L }; return h }
        private fun word(c: Char) = c in 'a'..'z' || c in '0'..'9' || c == '%'
        private fun wordHash(s: String, from: Int, to: Int): Int { var h = 7; for (i in from until to) h = h * 31 + s[i].code; return h }
        private fun tokens(url: String): IntArray {
            val out = LinkedHashSet<Int>(); var i = 0
            while (i < url.length) { if (!word(url[i])) { i++; continue }; val s = i; while (i < url.length && word(url[i])) i++; if (i - s > 1) out += wordHash(url, s, i) }
            return out.toIntArray()
        }

        private fun glob(p: String, u: String, start: Int, floating: Boolean, end: Boolean): Boolean {
            var pi = 0; var ui = start; var star = if (floating) -1 else -2; var mark = start
            while (true) {
                if (pi == p.length) { if (!end || ui == u.length) return true }
                else if (p[pi] == '*') { star = pi++; mark = ui; continue }
                else if (ui < u.length && (p[pi] == u[ui] || p[pi] == '^' && separator(u[ui]))) { pi++; ui++; continue }
                else if (ui == u.length && p[pi] == '^' && pi == p.length - 1) return true
                if (star == -2 || mark >= u.length) return false
                ui = ++mark; pi = star + 1
            }
        }
        private fun separator(c: Char) = !(c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-' || c == '.' || c == '%')

        internal fun arguments(rule: String): List<String> {
            val s = rule.substring(SCRIPT.length, rule.lastIndexOf(')').let { if (it < SCRIPT.length) return emptyList() else it })
            val out = ArrayList<String>(); var i = 0
            while (i <= s.length) {
                while (i < s.length && s[i] == ' ') i++
                val q = s.getOrNull(i)
                if (q == '\'' || q == '"' || q == '`') {
                    var j = i + 1; while (j < s.length && !(s[j] == q && s[j - 1] != '\\')) j++
                    var k = j + 1; while (k < s.length && s[k] == ' ') k++
                    if (j < s.length && (k >= s.length || s[k] == ',')) { out += s.substring(i + 1, j).replace("\\$q", q.toString()); if (k >= s.length) break; i = k + 1; continue }
                }
                var j = i; while (j < s.length && !(s[j] == ',' && (j == 0 || s[j - 1] != '\\'))) j++
                out += s.substring(i, j).trim().replace("\\,", ","); if (j >= s.length) break; i = j + 1
            }
            return out.dropLastWhile { it.isEmpty() }
        }
    }
}
