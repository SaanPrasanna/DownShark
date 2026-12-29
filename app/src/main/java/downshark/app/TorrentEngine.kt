package downshark.app

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import downshark.engine.DownloadException
import downshark.engine.Http
import downshark.engine.requireSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

class TorrentEngine(private val folder: File, private val http: Http) {
    private class Source(val abi: String, val artifact: String, val size: Long, val sha256: String)

    private val source = SOURCES.firstOrNull { it.abi == Build.SUPPORTED_64_BIT_ABIS.firstOrNull() }
    private val library = File(folder, "libtorrent4j-$VERSION.so")
    private val lock = Mutex()
    var ready by mutableStateOf(library.exists())
        private set
    var progress by mutableFloatStateOf(0f)
        private set

    suspend fun prepare() = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!library.exists()) download(source ?: throw DownloadException("Torrents are not supported on this device"))
            System.setProperty("libtorrent4j.jni.path", library.path)
            ready = true
        }
    }

    private suspend fun download(from: Source) {
        folder.deleteRecursively(); folder.mkdirs()
        val archive = File(folder, "engine.zip"); val temp = File(folder, "engine.tmp")
        try {
            val url = "https://repo1.maven.org/maven2/org/libtorrent4j/${from.artifact}/$VERSION/${from.artifact}-$VERSION.jar"
            val hash = MessageDigest.getInstance("SHA-256")
            progress = 0f
            http.execute(http.request(url, mapOf("Cookie" to "", "Authorization" to "", "User-Agent" to "DownShark"), url)) { r ->
                r.requireSuccess()
                val input = r.body!!.byteStream(); val buffer = ByteArray(1 shl 16); var total = 0L
                archive.outputStream().use { out ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > from.size) throw IOException("The file is damaged")
                        hash.update(buffer, 0, n); out.write(buffer, 0, n)
                        progress = total.toFloat() / from.size
                    }
                }
            }
            if (hash.digest().joinToString("") { "%02x".format(it) } != from.sha256) throw IOException("The file is damaged")
            ZipFile(archive).use { zip -> zip.getInputStream(zip.getEntry("lib/${from.abi}/libtorrent4j.so")).use { input -> temp.outputStream().use { input.copyTo(it) } } }
            temp.setReadOnly()
            if (!temp.renameTo(library)) throw IOException("Not enough free storage")
        } finally { archive.delete(); temp.delete() }
    }

    private companion object {
        const val VERSION = "2.1.0-39"
        val SOURCES = listOf(
            Source("arm64-v8a", "libtorrent4j-android-arm64", 6210960, "59aa4c32c0dc62c95e24c2e3fdf805624625a1f8214e2442fae492e381ecbbdc"),
            Source("x86_64", "libtorrent4j-android-x86_64", 6025969, "07ed97a0cbffbd8573a838e42549aa139b04d00ae2769eeef1a6a5402aba0cf3"),
        )
    }
}
