package downshark.engine

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object Links {
    const val MAX_BATCH = 5000
    private val LINK = Regex("(?:https?://|magnet:\\?)[^\\s\"'<>\\\\^`{|}]+", RegexOption.IGNORE_CASE)
    private val RANGE = Regex("\\[(\\d+)-(\\d+)(?::(\\d+))?]|\\[([a-z])-([a-z])]|\\[([A-Z])-([A-Z])]")

    fun extract(text: String): List<String> = LINK.findAll(text).map { trim(it.value) }.filter { it.startsWith("magnet:", true) || it.toHttpUrlOrNull() != null }.distinct().toList()

    private fun trim(raw: String): String {
        var s = raw.trimEnd('.', ',', ';', ':', '!', '\'', '*')
        while ((s.endsWith(')') && s.count { it == '(' } < s.count { it == ')' }) || (s.endsWith(']') && s.count { it == '[' } < s.count { it == ']' })) s = s.dropLast(1).trimEnd('.', ',')
        return s
    }

    fun expand(pattern: String): List<String> {
        var results = listOf(pattern.trim())
        while (true) {
            val m = RANGE.find(results.first()) ?: break
            val g = m.groupValues
            val values: List<String> = if (g[1].isNotEmpty()) {
                val from = g[1].toLong(); val to = g[2].toLong(); val step = g[3].toLongOrNull() ?: 1
                require(step > 0) { "The step must be at least 1" }
                val width = if (g[1].length > 1 && g[1][0] == '0' || g[1].length == g[2].length) g[1].length else 0
                val count = kotlin.math.abs(to - from) / step + 1
                require(count * results.size <= MAX_BATCH) { "That would create more than $MAX_BATCH links" }
                (0 until count).map { (if (to >= from) from + it * step else from - it * step).toString().padStart(width, '0') }
            } else {
                val from = (g[4] + g[6])[0]; val to = (g[5] + g[7])[0]
                require(to >= from) { "Letters must be in order" }
                (from..to).map { it.toString() }
            }
            require(values.size.toLong() * results.size <= MAX_BATCH) { "That would create more than $MAX_BATCH links" }
            results = results.flatMap { r -> val at = RANGE.find(r)!!.range; values.map { r.replaceRange(at, it) } }
        }
        require(results.all { it.toHttpUrlOrNull() != null }) { "That is not a valid link" }
        return results
    }

    fun cookies(text: String): List<Pair<String, String>> = text.lineSequence().mapNotNull { raw ->
        val httpOnly = raw.startsWith("#HttpOnly_")
        val line = if (httpOnly) raw.removePrefix("#HttpOnly_") else raw
        if (line.isBlank() || line.startsWith("#")) return@mapNotNull null
        val f = line.split('\t')
        if (f.size < 7) return@mapNotNull null
        val host = f[0].trimStart('.'); val secure = f[3].equals("TRUE", true); val expires = f[4].trim().toLongOrNull() ?: 0
        val cookie = buildString {
            append(f[5]).append('=').append(f[6].trimEnd('\r')).append("; Path=").append(f[2])
            if (f[1].equals("TRUE", true)) append("; Domain=").append(host)
            if (secure) append("; Secure")
            if (httpOnly) append("; HttpOnly")
            if (expires > 0) append("; Max-Age=").append(expires - System.currentTimeMillis() / 1000)
        }
        (if (secure) "https://" else "http://") + host + f[2] to cookie
    }.toList()
}
