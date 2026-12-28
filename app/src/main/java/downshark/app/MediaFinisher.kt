package downshark.app

import android.os.ParcelFileDescriptor
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.MediaExtractorCompat
import downshark.engine.AnnexB
import downshark.engine.DownloadException
import downshark.engine.Finisher
import downshark.engine.Kind
import downshark.engine.Media
import downshark.engine.Record
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

@OptIn(UnstableApi::class)
class MediaFinisher(private val context: Context, private val storage: Storage) : Finisher {

    override suspend fun finish(record: Record, files: List<File>): String {
        val output = finishMedia(record, files)
        val name = record.fileName.substringBeforeLast('.', record.fileName)
        record.subtitleFiles.forEach { (label, file) -> storage.saveBeside(file, Media.safeName("$name.$label") + ".srt", record.fileName, record.folder) }
        return output
    }

    private suspend fun finishMedia(record: Record, files: List<File>): String {
        if (record.kind == Kind.TORRENT) {
            val only = files.singleOrNull()
            if (only != null && '/' !in record.paths.single()) return save(record, only, record.fileName)
            val saved = files.zip(record.paths).map { (file, path) -> currentCoroutineContext().ensureActive(); storage.saveInFolders(file, path, record.folder) to file.length() }
            record.outputs = saved.map { it.first }
            return saved.maxBy { it.second }.first
        }
        val audioOnly = record.options.audioOnly
        if (record.kind == Kind.FILE && !audioOnly) return save(record, files.single(), record.fileName)
        val base = record.fileName.substringBeforeLast('.', record.fileName)
        val target = File(files.first().parentFile, "muxed")
        val extension = try {
            mux(files.map { it.path }, target, audioOnly)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("DownShark", "Conversion failed", e)
            if (audioOnly) throw DownloadException("The sound could not be separated from this video (${e.message})")
            val only = files.singleOrNull() ?: throw DownloadException("This phone cannot combine the audio and video formats (${e.message})")
            return save(record, only, "$base.${record.options.extension.ifEmpty { rawExtension(only) }}")
        }
        return save(record, target, "$base.${record.options.extension.ifEmpty { extension }}")
    }

    private fun save(record: Record, file: File, wanted: String): String {
        val name = Media.safeName(wanted)
        val output = storage.save(file, name, record.folder)
        record.savedSize = file.length()
        record.fileName = storage.nameOf(output) ?: name
        return output
    }

    suspend fun extractAudio(output: String, fileName: String, folder: String): String {
        val target = File.createTempFile("audio", null, context.cacheDir)
        try {
            val extension = mux(listOf(output), target, audioOnly = true)
            return storage.save(target, "${fileName.substringBeforeLast('.', fileName)}.$extension", folder)
        } finally { target.delete() }
    }

    private fun MediaExtractorCompat.open(source: String, opened: MutableList<ParcelFileDescriptor>) {
        if (!source.startsWith("content:")) return setDataSource(source)
        val file = context.contentResolver.openFileDescriptor(android.net.Uri.parse(source), "r") ?: throw IOException("the file could not be opened")
        opened += file
        setDataSource(file.fileDescriptor)
    }

    private suspend fun mux(files: List<String>, target: File, audioOnly: Boolean): String {
        val extractors = ArrayList<MediaExtractorCompat>()
        val opened = ArrayList<ParcelFileDescriptor>()
        try {
            class Source(val extractor: MediaExtractorCompat, val track: Int, val format: MediaFormat)
            val sources = files.flatMap { file ->
                val scan = MediaExtractorCompat(context).also { extractors += it; it.open(file, opened) }
                (0 until scan.trackCount).map { it to scan.getTrackFormat(it) }
                    .filter { (_, f) -> f.mime.startsWith("video/") || f.mime.startsWith("audio/") }
                    .map { (index, format) ->
                        val e = MediaExtractorCompat(context).also { extractors += it; it.open(file, opened); it.selectTrack(index) }
                        Source(e, index, format)
                    }
            }.let { all -> listOfNotNull(all.firstOrNull { !audioOnly && it.format.mime.startsWith("video/") }, all.lastOrNull { it.format.mime.startsWith("audio/") }) }
            if (sources.isEmpty()) throw IOException("no playable tracks")
            val webm = sources.all { it.format.mime in WEBM }
            val muxer = MediaMuxer(target.path, if (webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val outputs = sources.map { muxer.addTrack(it.format.withLongStartCodes()) }
                sources.firstOrNull { it.format.containsKey(MediaFormat.KEY_ROTATION) }?.let { muxer.setOrientationHint(it.format.getInteger(MediaFormat.KEY_ROTATION)) }
                muxer.start()
                fun open() = sources.indices.filter { sources[it].extractor.sampleTrackIndex >= 0 }
                val zero = open().minOfOrNull { sources[it].extractor.sampleTime } ?: throw IOException("no samples")
                val written = IntArray(sources.size)
                val latest = LongArray(sources.size)
                var buffer = ByteBuffer.allocateDirect(1 shl 20)
                val info = MediaCodec.BufferInfo()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val i = open().minByOrNull { sources[it].extractor.sampleTime } ?: break
                    val e = sources[i].extractor
                    val size = e.sampleSize.toInt()
                    if (size > buffer.capacity()) buffer = ByteBuffer.allocateDirect(size * 2)
                    buffer.clear()
                    val read = e.readSampleData(buffer, 0)
                    if (read < 0) break
                    val flags = if (e.sampleFlags and android.media.MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    val sample = if (sources[i].format.usesStartCodes) {
                        val bytes = ByteArray(read)
                        buffer.position(0); buffer.get(bytes)
                        ByteBuffer.wrap(AnnexB.longStartCodes(bytes))
                    } else buffer
                    info.set(0, if (sample === buffer) read else sample.capacity(), (e.sampleTime - zero).coerceAtLeast(0), flags)
                    muxer.writeSampleData(outputs[i], sample, info)
                    written[i]++
                    latest[i] = maxOf(latest[i], info.presentationTimeUs)
                    e.advance()
                }
                if (written.any { it == 0 }) throw IOException("a track has no samples")
                sources.indices.forEach { i ->
                    info.set(0, 0, latest[i] + latest[i] / maxOf(1, written[i] - 1), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    muxer.writeSampleData(outputs[i], ByteBuffer.allocateDirect(0), info)
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
            val video = sources.any { it.format.mime.startsWith("video/") }
            return if (webm) "webm" else if (video) "mp4" else "m4a"
        } finally {
            extractors.forEach { it.release() }
            opened.forEach { it.close() }
        }
    }

    private fun rawExtension(file: File): String {
        val head = file.inputStream().use { s -> ByteArray(8).also { s.read(it) } }
        return when {
            head[0] == 0x47.toByte() -> "ts"
            head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() -> "webm"
            String(head, 4, 4, Charsets.ISO_8859_1) in setOf("ftyp", "styp", "moof") -> "mp4"
            else -> "bin"
        }
    }

    private val MediaFormat.usesStartCodes get() = mime == MediaFormat.MIMETYPE_VIDEO_AVC || mime == MediaFormat.MIMETYPE_VIDEO_HEVC

    private fun MediaFormat.withLongStartCodes(): MediaFormat = apply {
        if (!usesStartCodes) return@apply
        for (key in listOf("csd-0", "csd-1", "csd-2")) {
            val source = getByteBuffer(key)?.duplicate() ?: continue
            val bytes = ByteArray(source.remaining()).also(source::get)
            setByteBuffer(key, ByteBuffer.wrap(AnnexB.longStartCodes(bytes)))
        }
    }

    private val MediaFormat.mime get() = getString(MediaFormat.KEY_MIME).orEmpty()
    private companion object {
        val WEBM = setOf("video/x-vnd.on2.vp8", "video/x-vnd.on2.vp9", "audio/opus", "audio/vorbis")
    }
}
