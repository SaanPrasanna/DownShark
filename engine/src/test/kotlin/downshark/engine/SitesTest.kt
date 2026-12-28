package downshark.engine

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

class SitesTest : ServerTest() {
    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    private fun aes(key: ByteArray, data: ByteArray) = Cipher.getInstance("AES/ECB/NoPadding").run { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")); doFinal(data) }
    private fun attributes(key: ByteArray, name: String): String {
        val text = """MEGA{"n":"$name"}""".toByteArray()
        return b64(Cipher.getInstance("AES/CBC/NoPadding").run { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16))); doFinal(text.copyOf((text.size + 15) / 16 * 16)) })
    }

    private fun mac(key: ByteArray, nonce: ByteArray, data: ByteArray): ByteArray {
        var total = ByteArray(16); var at = 0; var size = 0x20000
        while (at < data.size) {
            var block = nonce + nonce; val end = minOf(at + size, data.size)
            for (i in at until end step 16) { val x = ByteArray(16) { if (i + it < end) data[i + it] else 0 }; block = aes(key, ByteArray(16) { (x[it].toInt() xor block[it].toInt()).toByte() }) }
            total = aes(key, ByteArray(16) { (total[it].toInt() xor block[it].toInt()).toByte() })
            at = end; if (size < 0x100000) size += 0x20000
        }
        return ByteArray(8) { i -> if (i < 4) (total[i].toInt() xor total[i + 4].toInt()).toByte() else (total[i + 4].toInt() xor total[i + 8].toInt()).toByte() }
    }

    @Test fun `mega file in a folder is decrypted and checked`() {
        content = Random(5).nextBytes(3_000_001)
        val key = Random(2).nextBytes(16); val nonce = Random(3).nextBytes(8); val tail = nonce + mac(key, nonce, content)
        val full = ByteArray(16) { (key[it].toInt() xor tail[it].toInt()).toByte() } + tail
        val master = Random(4).nextBytes(16); val sub = Random(6).nextBytes(16)
        val encrypted = Cipher.getInstance("AES/CTR/NoPadding").run { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(nonce + ByteArray(8))); doFinal(content) }
        var damaged = false
        hook = { r ->
            when {
                r.path!!.startsWith("/cs") && "\"a\":\"f\"" in r.body.clone().readUtf8() -> text("""[{"f":[
                    {"h":"ROOT","p":"X","t":1,"a":"${attributes(master, "Top")}","k":"ROOT:${b64(aes(master, master))}"},
                    {"h":"SUB","p":"ROOT","t":1,"a":"${attributes(sub, "Inner")}","k":"ROOT:${b64(aes(master, sub))}"},
                    {"h":"FILE","p":"SUB","t":0,"s":${content.size},"a":"${attributes(key, "clip.mp4")}","k":"ROOT:${b64(aes(master, full))}"}]}]""")
                r.path!!.startsWith("/cs") -> text("""[{"s":${content.size},"at":"${attributes(key, "clip.mp4")}","g":"${url("/data")}"}]""")
                else -> serve(r, if (damaged) encrypted.copyOf().also { it[2_000_000] = (it[2_000_000] + 1).toByte() } else encrypted)
            }
        }
        val link = "https://mega.nz/folder/AbCdEfGh#${b64(master)}"
        val list = runBlocking { Mega(Http(), url("/cs")).list(link) }
        assertEquals(listOf(MegaFile("$link/file/FILE", "clip.mp4", content.size.toLong(), "Inner")), list)
        val m = DownloadManager(temp.newFolder(), Http(), { rec, files -> assertEquals("clip.mp4", rec.fileName); temp.newFile().also { files.single().copyTo(it, true) }.path }, megaApi = url("/cs")).also { managers += it }
        check(m.finish(m.add(NewDownload(list[0].link, "x", autoName = true))))
        damaged = true
        val id = m.add(NewDownload(list[0].link, "x", autoName = true))
        assertTrue("Checksum" in m.await(id) { it.status == Status.FAILED }.error)
    }

    @Test fun `subtitles are joined, shifted and converted`() {
        hook = { r -> when (r.path) {
            "/s.m3u8" -> text("#EXTM3U\n#EXTINF:6,\na.vtt\n#EXTINF:6,\nb.vtt\n#EXT-X-ENDLIST")
            "/a.vtt" -> text("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:900000,LOCAL:00:00:00.000\n\n1\n00:01.000 --> 00:02.500 line:1\n<c.x>Hi &amp; <i>you</i></c>\n\n00:05.000 --> 00:06.000\nsplit\n")
            "/b.vtt" -> text("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:900000,LOCAL:00:00:00.000\n\n00:06.000 --> 00:07.000\nsplit\n")
            else -> null } }
        val srt = runBlocking { Subtitles.download(Http(), url("/s.m3u8"), emptyMap(), url(), 10.0) }
        assertEquals("1\n00:00:01,000 --> 00:00:02,500\nHi & <i>you</i>\n\n2\n00:00:05,000 --> 00:00:07,000\nsplit\n", srt)
    }

    @Test fun `site formats`() {
        val v = Sites.parseVimeo(Json.parseToJsonElement("""{"request":{"files":{"hls":{"default_cdn":"b","cdns":{"a":{"url":"https://a/"},"b":{"avc_url":"https://b/x.m3u8"}}},"progressive":[{"height":360,"url":"https://p/360"},{"height":720,"url":"https://p/720"}]},"text_tracks":[{"lang":"en","label":"English","url":"/t.vtt"}]},"video":{"title":"A / B"}}"""))
        assertEquals(listOf("https://b/x.m3u8", "https://p/720"), v.map { it.url }); assertEquals("https://player.vimeo.com/t.vtt", v[0].subtitles[0].url)
        assertEquals("https://v.redd.it/x/HLS.m3u8?a=1", Sites.parseReddit(Json.parseToJsonElement("""[{"data":{"children":[{"data":{"title":"T","secure_media":null,"crosspost_parent_list":[{"secure_media":{"reddit_video":{"hls_url":"https://v.redd.it/x/HLS.m3u8?a=1"}}}]}}]}}]""")).single().url)
        val (files, folders) = Sites.parseDriveFolder("""<div class="flip-entry" id="e"><a href="https://drive.google.com/file/d/1234567890ab/view"><div class="flip-entry-title">a &amp; b.mp4</div></a></div><div class="flip-entry"><a href="https://drive.google.com/drive/folders/abcdefghijkl"><div class="flip-entry-title">Sub</div></a></div>""")
        assertEquals("a & b.mp4", files.single().name); assertEquals(listOf("abcdefghijkl" to "Sub"), folders)
        val page = Sites.parsePage("""<meta property="og:title" content="It&#39;s"><script>{"playAddr":"https:\u002F\u002Fv.t.com\u002Fa.mp4?x=1\u0026y=2"}</script>""", "https://t.com/")
        assertEquals("https://v.t.com/a.mp4?x=1&y=2", page.single().url); assertEquals("It's.mp4", page.single().name)
        val s = Sites(Http())
        assertTrue(s.handles("https://vimeo.com/76979871")); assertFalse(s.handles("https://vimeo.com/watch")); assertFalse(s.handles("https://nottiktok.com/a")); assertTrue(s.handles("https://vm.tiktok.com/abc"))
    }
}
