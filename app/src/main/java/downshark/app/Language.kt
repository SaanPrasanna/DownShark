package downshark.app

import android.content.Context
import android.util.LruCache
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import org.json.JSONObject
import java.util.Locale

object Language {
    val available = listOf("en" to "English", "es" to "Español", "hi" to "हिन्दी", "si" to "සිංහල", "ar" to "العربية")
    @Volatile private var exact = emptyMap<String, String>()
    @Volatile private var patterns = emptyList<Pair<Regex, String>>()
    private val cache = LruCache<String, String>(2000)
    @Volatile var rightToLeft = false; private set

    fun load(app: App) {
        val code = app.settings.language.ifEmpty { Locale.getDefault().language }
        val file = if (code == "en" || available.none { it.first == code }) null else JSONObject((app as Context).assets.open("languages/$code.json").bufferedReader().use { it.readText() })
        val all = file?.keys()?.asSequence()?.associateWith { file.getString(it) }.orEmpty()
        exact = all.filterKeys { "{}" !in it }
        patterns = all.filterKeys { "{}" in it }.map { (k, v) -> Regex(k.split("{}").joinToString("(.+?)") { Regex.escape(it) }, RegexOption.DOT_MATCHES_ALL) to v }
        rightToLeft = code == "ar"
        cache.evictAll()
    }

    fun translate(text: String): String {
        if (exact.isEmpty() || text.length > 400) return text
        cache.get(text)?.let { return it }
        val result = if (SEPARATOR in text) text.split(SEPARATOR).joinToString(SEPARATOR) { translate(it) } else exact[text] ?: pattern(text) ?: text
        cache.put(text, result)
        return result
    }

    private fun pattern(text: String): String? {
        for ((regex, target) in patterns) {
            val parts = regex.matchEntire(text)?.groupValues?.drop(1) ?: continue
            var i = 0
            return Regex("\\{(\\d?)\\}").replace(target) { m -> Regex.escapeReplacement(translate(parts[m.groupValues[1].toIntOrNull() ?: i++])).replace("\\$", "$").replace("\\\\", "\\") }
        }
        return null
    }

    private const val SEPARATOR = "  ·  "
}

fun t(text: String) = Language.translate(text)

@Composable
fun Text(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified, overflow: TextOverflow = TextOverflow.Clip, maxLines: Int = Int.MAX_VALUE, style: TextStyle = LocalTextStyle.current) =
    androidx.compose.material3.Text(t(text), modifier, color, overflow = overflow, maxLines = maxLines, style = style)
