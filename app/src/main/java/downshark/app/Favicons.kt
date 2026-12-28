package downshark.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import downshark.engine.Media
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class Favicons(private val folder: File) {
    private val memory = LruCache<String, Bitmap>(200)
    private val scope = CoroutineScope(Dispatchers.IO.limitedParallelism(1))
    var version by mutableIntStateOf(0)
        private set

    private fun name(url: String) = Media.host(url).replace(Regex("[^a-z0-9.-]"), "_")
    private fun file(name: String) = File(folder, "$name.png")

    fun save(url: String, icon: Bitmap) {
        val name = name(url)
        if (name.isEmpty() || icon.width < 8) return
        scope.launch {
            val old = read(name)
            if (old != null && old.width > icon.width) return@launch
            val small = if (icon.width > 96) Bitmap.createScaledBitmap(icon, 96, 96 * icon.height / icon.width, true) else icon
            folder.mkdirs()
            val temp = File(folder, "new.tmp")
            if (runCatching { temp.outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) } && temp.renameTo(file(name)) }.getOrDefault(false)) {
                memory.put(name, small)
                withContext(Dispatchers.Main) { version++ }
            }
        }
    }

    fun cached(url: String): Bitmap? = memory.get(name(url))
    fun load(url: String): Bitmap? = read(name(url))
    private fun read(name: String): Bitmap? = memory.get(name) ?: runCatching { BitmapFactory.decodeFile(file(name).path) }.getOrNull()?.also { memory.put(name, it) }

    fun keepOnly(urls: () -> List<String>) {
        scope.launch {
            val keep = urls().mapTo(HashSet()) { name(it) + ".png" }
            folder.listFiles().orEmpty().filter { it.name !in keep }.forEach { it.delete() }
            memory.evictAll()
            withContext(Dispatchers.Main) { version++ }
        }
    }
}

@Composable
fun SiteIcon(icons: Favicons, url: String, own: Bitmap? = null) {
    val stored by produceState(icons.cached(url), url, icons.version) { value = icons.cached(url) ?: withContext(Dispatchers.IO) { icons.load(url) } }
    val icon = own ?: stored
    val shape = RoundedCornerShape(8.dp)
    if (icon != null) {
        Box(Modifier.size(32.dp).clip(shape).background(Color(0xFFF4F4F4)).padding(5.dp)) { Image(icon.asImageBitmap(), null, Modifier.fillMaxSize()) }
    } else {
        val host = Media.host(url).removePrefix("www.")
        Box(Modifier.size(32.dp).clip(shape).background(LETTERS[Math.floorMod(host.hashCode(), LETTERS.size)]), Alignment.Center) {
            Text(host.take(1).uppercase().ifEmpty { "?" }, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
    }
}

private val LETTERS = listOf(0xFF3B5BA9, 0xFF2E7D5B, 0xFF9A4A2F, 0xFF7A4B9A, 0xFF8A6100, 0xFF1F7480, 0xFFA03A5A, 0xFF55606E).map(::Color)
