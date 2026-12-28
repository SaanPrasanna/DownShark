package downshark.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import downshark.engine.Category
import downshark.engine.DownloadException
import downshark.engine.Media
import java.io.File
import java.io.IOException
import java.io.InputStream

class Storage(private val context: Context, private val settings: Settings) {
    private val resolver get() = context.contentResolver

    fun save(file: File, name: String, folder: String): String = save(name, folder.ifEmpty { settings.folder }) { file.inputStream() }

    fun saveInFolders(file: File, path: String, folder: String): String {
        val parts = path.split('/').map { Media.safeName(it).ifEmpty { "_" } }
        return save(parts.last(), folder.ifEmpty { settings.folder }, folders = parts.dropLast(1).joinToString("/")) { file.inputStream() }
    }

    fun saveBeside(file: File, name: String, main: String, folder: String): String = save(name, folder.ifEmpty { settings.folder }, main) { file.inputStream() }

    private fun save(name: String, folder: String, main: String = name, folders: String? = null, source: () -> InputStream): String {
        val sub = folders ?: if (settings.categories) Category.of(main).folder else ""
        val mode = runCatching { Duplicates.valueOf(settings.duplicates) }.getOrDefault(Duplicates.NUMBER)
        return if (folder.isEmpty()) toDownloads(name, sub, mode, source) else toTree(Uri.parse(folder), name, sub, mode, source)
    }

    private fun toDownloads(name: String, sub: String, mode: Duplicates, source: () -> InputStream): String {
        val path = Environment.DIRECTORY_DOWNLOADS + "/DownShark" + if (sub.isEmpty()) "" else "/$sub"
        val old = resolver.query(DOWNLOADS, arrayOf(MediaStore.Downloads._ID), "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH}=?", arrayOf(name, "$path/"), null)
            ?.use { c -> buildList { while (c.moveToNext()) add(Uri.withAppendedPath(DOWNLOADS, c.getLong(0).toString())) } }.orEmpty()
        if (old.isNotEmpty() && mode == Duplicates.SKIP) throw taken(name)
        val uri = resolver.insert(DOWNLOADS, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime(name))
            put(MediaStore.Downloads.RELATIVE_PATH, path)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }) ?: throw IOException("Cannot create the file in Downloads")
        try {
            write(uri, source)
            if (mode == Duplicates.OVERWRITE) old.forEach { resolver.delete(it, null, null) }
            resolver.update(uri, ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
                if (mode == Duplicates.OVERWRITE) put(MediaStore.Downloads.DISPLAY_NAME, name)
            }, null, null)
        } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
        return uri.toString()
    }

    private fun toTree(tree: Uri, name: String, sub: String, mode: Duplicates, source: () -> InputStream): String {
        val (created, old) = synchronized(this) {
            var dir = DocumentFile.fromTreeUri(context, tree)?.takeIf { it.canWrite() }
                ?: throw DownloadException("The download folder is not available. Choose it again in Settings, or insert the SD card")
            for (part in sub.split('/').filter { it.isNotEmpty() }) dir = dir.findFile(part)?.takeIf { it.isDirectory } ?: dir.createDirectory(part) ?: throw IOException("Cannot create the folder $part")
            val old = dir.findFile(name)
            if (old != null && mode == Duplicates.SKIP) throw taken(name)
            var target = name
            if (old != null) {
                val used = dir.listFiles().mapNotNull { it.name }.toSet()
                target = generateSequence(1) { it + 1 }.map { numbered(name, it) }.first { it !in used }
            }
            (dir.createFile(mime(name), target) ?: throw IOException("Cannot create the file")) to old
        }
        try { write(created.uri, source) } catch (e: Exception) { created.delete(); throw e }
        if (old != null && mode == Duplicates.OVERWRITE) { old.delete(); return rename(created.uri.toString(), name) ?: created.uri.toString() }
        return created.uri.toString()
    }

    private fun write(uri: Uri, source: () -> InputStream) =
        (resolver.openOutputStream(uri) ?: throw IOException("Cannot write to the folder")).use { out -> source().use { it.copyTo(out, 1 shl 18) } }

    fun rename(output: String, name: String): String? = runCatching {
        val uri = Uri.parse(output)
        if (DocumentsContract.isDocumentUri(context, uri)) DocumentsContract.renameDocument(resolver, uri, name)?.toString()
        else if (resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, name) }, null, null) > 0) output else null
    }.getOrNull()

    fun move(output: String, name: String, folder: String): String {
        val old = Uri.parse(output)
        val size = size(output)
        val new = save(name, folder) { resolver.openInputStream(old) ?: throw IOException("The file no longer exists") }
        if (size >= 0 && size(new) != size) { delete(new); throw IOException("The copy is incomplete; the original was kept") }
        delete(output)
        return new
    }

    fun delete(output: String): Boolean = runCatching {
        val uri = Uri.parse(output)
        if (DocumentsContract.isDocumentUri(context, uri)) DocumentsContract.deleteDocument(resolver, uri) else resolver.delete(uri, null, null) > 0
    }.getOrDefault(false)

    fun size(output: String): Long = runCatching { resolver.openAssetFileDescriptor(Uri.parse(output), "r")!!.use { it.length } }.getOrDefault(-1)
    fun exists(output: String) = output.isNotEmpty() && size(output) >= 0
    fun nameOf(output: String): String? = runCatching {
        resolver.query(Uri.parse(output), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    fun label(folder: String): String = if (folder.isEmpty()) "Downloads/DownShark"
        else runCatching { DocumentFile.fromTreeUri(context, Uri.parse(folder))?.takeIf { it.canWrite() }?.name }.getOrNull() ?: "Unavailable folder"

    private fun taken(name: String) = DownloadException("A file named $name already exists")
    private fun numbered(name: String, n: Int): String { val dot = name.lastIndexOf('.'); return if (dot <= 0) "$name ($n)" else name.substring(0, dot) + " ($n)" + name.substring(dot) }

    companion object {
        private val DOWNLOADS = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        fun mime(name: String): String = MimeTypeMap.getSingleton().getMimeTypeFromExtension(Media.extension(Uri.encode(name))) ?: "application/octet-stream"
    }
}
