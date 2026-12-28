package downshark.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.nio.ByteBuffer
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class StreamKey(private val key: ByteArray, private val nonce: ByteArray, private val mac: ByteArray) {
    fun at(offset: Long): Cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
        init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteBuffer.allocate(16).put(nonce).putLong(offset / 16).array()))
        val skip = (offset % 16).toInt()
        if (skip > 0) update(ByteArray(skip))
    }

    fun matches(file: File): Boolean {
        val total = ByteArray(16)
        val whole = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")) }
        file.inputStream().buffered(1 shl 20).use { input ->
            var size = 128 * 1024
            while (true) {
                val chunk = ByteArray(size); var n = 0
                while (n < size) { val r = input.read(chunk, n, size - n); if (r < 0) break; n += r }
                if (n == 0) break
                val padded = chunk.copyOf((n + 15) / 16 * 16).also { if (n < it.size) it.fill(0, n) }
                val cbc = Cipher.getInstance("AES/CBC/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(nonce + nonce)) }
                val last = cbc.doFinal(padded).let { it.copyOfRange(it.size - 16, it.size) }
                for (i in 0 until 16) total[i] = (total[i].toInt() xor last[i].toInt()).toByte()
                whole.doFinal(total).copyInto(total)
                if (size < 1024 * 1024) size += 128 * 1024
            }
        }
        return (0 until 4).all { (total[it].toInt() xor total[it + 4].toInt()).toByte() == mac[it] } && (0 until 4).all { (total[it + 8].toInt() xor total[it + 12].toInt()).toByte() == mac[it + 4] }
    }
}

data class MegaFile(val link: String, val name: String, val size: Long, val path: String = "")

class Mega(private val http: Http, private val api: String = API) {
    class Direct(val url: String, val size: Long, val name: String, val key: StreamKey)
    private class Link(val folder: String?, val folderKey: ByteArray?, val file: String?, val fileKey: ByteArray?, val inside: String?)

    suspend fun list(url: String): List<MegaFile> {
        val link = parse(url) ?: throw DownloadException("This Mega link is incomplete; the key after # is missing")
        if (link.folder == null || link.file != null) return resolve(url).let { listOf(MegaFile(url, it.name, it.size)) }
        val nodes = nodes(link)
        val top = link.inside ?: nodes.values.firstOrNull { it.parent !in nodes }?.handle
        fun path(n: Node): String? { val parts = ArrayDeque<String>(); var at = n.parent; while (at != top) { val p = nodes[at] ?: return null; parts.addFirst(p.name); at = p.parent }; return parts.joinToString("/") }
        val key = url.substringAfter('#').substringBefore('/').substringAfterLast('!')
        return nodes.values.filter { !it.isFolder }.mapNotNull { n -> path(n)?.let { MegaFile("https://mega.nz/folder/${link.folder}#$key/file/${n.handle}", n.name, n.size, it) } }
    }

    suspend fun resolve(url: String): Direct {
        val link = parse(url) ?: throw DownloadException("This Mega link is incomplete; the key after # is missing")
        val handle = link.file ?: throw DownloadException("This is a Mega folder, not a file")
        val key = link.fileKey ?: nodes(link)[handle]?.key ?: throw DownloadException("The file is no longer in this Mega folder")
        var tries = 0
        while (true) try { return resolve(link, handle, key) } catch (e: MegaBusyException) { if (++tries > 4) throw e; kotlinx.coroutines.delay(1000L shl tries) }
    }

    private suspend fun resolve(link: Link, handle: String, key: ByteArray): Direct {
        val answer = call(link.folder, buildJsonObject { put("a", "g"); put("g", 1); put("ssl", 2); put(if (link.folder == null) "p" else "n", handle) })
        val direct = answer.text("g") ?: throw DownloadException("Mega does not offer this file right now")
        if (key.size != 32) throw DownloadException("The key in this Mega link is not valid")
        return Direct(direct, answer["s"]?.jsonPrimitive?.longOrNull ?: -1, name(answer.text("at").orEmpty(), fold(key)) ?: throw DownloadException("The key in this Mega link is wrong"), StreamKey(fold(key), key.copyOfRange(16, 24), key.copyOfRange(24, 32)))
    }

    private class Node(val handle: String, val parent: String, val isFolder: Boolean, val key: ByteArray, val name: String, val size: Long)

    private suspend fun nodes(link: Link): Map<String, Node> {
        val list = call(link.folder, buildJsonObject { put("a", "f"); put("c", 1); put("ca", 1); put("r", 1) })["f"]?.jsonArray ?: return emptyMap()
        val cipher = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(link.folderKey, "AES")) }
        return list.mapNotNull { e ->
            val o = e.jsonObject
            val key = o.text("k")?.split('/')?.firstOrNull()?.substringAfter(':')?.let { runCatching { cipher.doFinal(decode(it)) }.getOrNull() } ?: return@mapNotNull null
            val folder = o["t"]?.jsonPrimitive?.longOrNull == 1L
            if (key.size != (if (folder) 16 else 32)) return@mapNotNull null
            Node(o.text("h")!!, o.text("p").orEmpty(), folder, key, name(o.text("a").orEmpty(), if (folder) key else fold(key)) ?: return@mapNotNull null, o["s"]?.jsonPrimitive?.longOrNull ?: 0)
        }.associateBy { it.handle }
    }

    private suspend fun call(folder: String?, command: JsonObject): JsonObject {
        val address = "$api?id=${ids.incrementAndGet()}" + if (folder != null) "&n=$folder" else ""
        val request = http.request(address, emptyMap(), address).newBuilder().post(buildJsonArray { add(command) }.toString().toRequestBody()).build()
        val body = http.execute(request) { r -> r.requireSuccess(); r.body!!.string() }
        val answer = Json.parseToJsonElement(body).let { if (it is JsonArray) it.first() else it }
        if (answer is JsonObject) { answer["e"]?.jsonPrimitive?.longOrNull?.let { throw error(it) }; return answer }
        throw error((answer as JsonPrimitive).longOrNull ?: -1)
    }

    private fun error(code: Long) = when (code) {
        -9L, -16L -> DownloadException("The Mega file does not exist or was removed")
        -17L -> DownloadException("The Mega transfer limit for this connection is used up; try again later")
        -3L, -4L, -18L -> MegaBusyException()
        else -> DownloadException("Mega refused the request (code $code)")
    }

    private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull

    companion object {
        const val API = "https://g.api.mega.co.nz/cs"
        private val ids = AtomicLong(System.currentTimeMillis() % 1_000_000_000)
        private val FILE = Regex("mega(?:\\.co)?\\.nz/(?:file/([\\w-]+)#([\\w-]+)|#!([\\w-]+)!([\\w-]+))")
        private val FOLDER = Regex("mega(?:\\.co)?\\.nz/(?:folder/([\\w-]+)#([\\w-]+)|#F!([\\w-]+)!([\\w-]+))(?:/file/([\\w-]+)|/folder/([\\w-]+))?")

        fun isLink(url: String) = Media.host(url).let { it == "mega.nz" || it == "mega.co.nz" } && parse(url) != null

        private fun parse(url: String): Link? {
            FOLDER.find(url)?.groupValues?.let { g -> val key = decode(g[2] + g[4]); return if (key.size == 16) Link(g[1] + g[3], key, g[5].ifEmpty { null }, null, g[6].ifEmpty { null }) else null }
            FILE.find(url)?.groupValues?.let { g -> val key = decode(g[2] + g[4]); return if (key.size == 32) Link(null, null, g[1] + g[3], key, null) else null }
            return null
        }

        fun decode(s: String): ByteArray = runCatching { Base64.getUrlDecoder().decode(s.trim().trimEnd('=').replace('+', '-').replace('/', '_')) }.getOrDefault(ByteArray(0))
        fun fold(key: ByteArray) = ByteArray(16) { (key[it].toInt() xor key[it + 16].toInt()).toByte() }

        private fun name(attributes: String, key: ByteArray): String? {
            val data = decode(attributes)
            if (data.isEmpty() || data.size % 16 != 0) return null
            val text = String(Cipher.getInstance("AES/CBC/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16))) }.doFinal(data)).trimEnd('\u0000')
            if (!text.startsWith("MEGA{")) return null
            return runCatching { Json.parseToJsonElement(text.substring(4)).jsonObject["n"]?.jsonPrimitive?.contentOrNull }.getOrNull()?.let(Media::safeName)
        }
    }
}

class MegaBusyException : java.io.IOException("Mega is busy")
