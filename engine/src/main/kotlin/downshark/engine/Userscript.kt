package downshark.engine

class Rule(val pattern: String, val flags: String = "") {
    private val regex by lazy { runCatching { Regex(pattern, if ('i' in flags) setOf(RegexOption.IGNORE_CASE) else emptySet()) }.getOrNull() }
    fun hits(url: String) = regex?.containsMatchIn(url) == true
}

class Userscript private constructor(private val header: List<Pair<String, String>>) {
    private fun all(key: String) = header.filter { it.first == key && it.second.isNotEmpty() }.map { it.second }
    private fun one(vararg keys: String) = keys.firstNotNullOfOrNull { all(it).firstOrNull() }.orEmpty()

    val name = one("name").ifEmpty { "Script" }
    val namespace = one("namespace")
    val version = one("version")
    val description = one("description")
    val runAt = one("run-at").ifEmpty { "document-idle" }
    val noFrames = header.any { it.first == "noframes" }
    val update = one("updateURL", "downloadURL")
    val download = one("downloadURL", "updateURL")
    val grants = all("grant").filter { it != "none" }.map { it.replace("GM.", "GM_").let { g -> if (g.equals("GM_xmlHttpRequest", true)) "GM_xmlhttpRequest" else g } }.toSet()
    val requires = all("require")
    val resources = all("resource").mapNotNull { r -> r.split(Regex("\\s+"), 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }
    val connects = all("connect").map { it.lowercase() }.toSet()
    val sites = all("match") + all("include")
    val on: List<Rule> = all("match").mapNotNull(::match) + all("include").map(::glob)
    val off: List<Rule> = all("exclude-match").mapNotNull(::match) + all("exclude").map(::glob)

    fun runsOn(url: String) = url.substringBefore('#').let { u -> on.any { it.hits(u) } && off.none { it.hits(u) } }

    fun origins(): Set<String> {
        if (all("include").isNotEmpty()) return ANYWHERE
        return all("match").flatMap { m ->
            val (scheme, host) = MATCH.matchEntire(m)?.destructured ?: return ANYWHERE
            val name = host.removePrefix("*.").lowercase()
            if (!Regex("[a-z0-9-]+(\\.[a-z0-9-]+)+").matches(name)) return ANYWHERE
            (if (scheme == "*") listOf("http", "https") else listOf(scheme)).flatMap { s -> listOfNotNull("$s://$name", if (host.startsWith("*.")) "$s://*.$name" else null) }
        }.toSet()
    }

    fun mayConnect(host: String) = "*" in connects || connects.any { host == it || host.endsWith(".$it") }

    companion object {
        val ANYWHERE = setOf("*")
        private val MATCH = Regex("(\\*|https?|http\\*)://([^/]+)(/.*)")
        private val BLOCK = Regex("(?s)//\\s*==UserScript==(.*?)//\\s*==/UserScript==")
        private val LINE = Regex("//\\s*@(\\S+)(?:[ \\t]+(.*))?")

        fun parse(text: String): Userscript? {
            val block = BLOCK.find(text)?.groupValues?.get(1) ?: return null
            return Userscript(block.lineSequence().mapNotNull { l -> LINE.matchEntire(l.trim())?.let { it.groupValues[1] to it.groupValues[2].trim() } }.toList())
        }

        fun isLink(url: String) = url.startsWith("http") && url.substringBefore('#').substringBefore('?').endsWith(".user.js", true)

        fun newer(offered: String, installed: String): Boolean {
            fun parts(v: String) = Regex("\\d+").findAll(v).map { it.value.take(15).toLong() }.toList()
            val a = parts(offered); val b = parts(installed)
            for (i in 0 until maxOf(a.size, b.size)) { val d = (a.getOrNull(i) ?: 0).compareTo(b.getOrNull(i) ?: 0); if (d != 0) return d > 0 }
            return false
        }

        private fun escape(text: String) = text.map { c -> if (c.isLetterOrDigit() || c == '_') "$c" else if (c == '*') ".*" else if (c == '/') "\\/" else "\\$c" }.joinToString("")

        private fun match(pattern: String): Rule? {
            if (pattern == "<all_urls>" || pattern == "*") return Rule("^https?:\\/\\/")
            val (scheme, host, path) = MATCH.matchEntire(pattern)?.destructured ?: return null
            val start = if (scheme == "*" || scheme == "http*") "https?" else scheme
            val place = when { host == "*" -> "[^\\/?#]+"; host.startsWith("*.") -> "(?:[^\\/?#]+\\.)?" + escape(host.drop(2)); else -> escape(host) }
            return Rule("^$start:\\/\\/$place(?::\\d+)?${escape(path)}$", "i")
        }

        private fun glob(pattern: String): Rule {
            if (pattern.length > 2 && pattern.startsWith("/") && pattern.endsWith("/")) return Rule(pattern.substring(1, pattern.length - 1), "i")
            return Rule("^" + escape(pattern).replace("\\.tld", "\\.[a-z.]{2,20}") + "$", "i")
        }
    }
}
