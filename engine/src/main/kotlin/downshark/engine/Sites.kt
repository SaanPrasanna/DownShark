package downshark.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URLDecoder

data class SiteMedia(val url: String, val name: String, val headers: Map<String, String> = emptyMap(), val subtitles: List<Subtitle> = emptyList(), val size: Long = -1, val file: Boolean = false, val folder: String = "")

class Sites(private val http: Http) {
    private val mega = Mega(http)

    fun handles(url: String) = rule(url) != null

    suspend fun find(url: String, headers: Map<String, String>): List<SiteMedia> = rule(url)?.invoke(url, headers).orEmpty().distinctBy { it.url }

    private fun rule(url: String): (suspend (String, Map<String, String>) -> List<SiteMedia>)? {
        val host = Media.host(url).removePrefix("www.").removePrefix("m.").removePrefix("mobile.")
        return when {
            (host == "vimeo.com" || host == "player.vimeo.com") && VIMEO.containsMatchIn(url) -> ::vimeo
            (host == "dailymotion.com" || host == "dai.ly" || host == "geo.dailymotion.com") && DAILYMOTION.containsMatchIn(url) -> ::dailymotion
            (host == "reddit.com" || host.endsWith(".reddit.com")) && "/comments/" in url -> ::reddit
            host == "v.redd.it" -> { u, _ -> listOf(SiteMedia(redditVideo(u), "")) }
            (host == "drive.google.com" || host == "docs.google.com") && DRIVE.containsMatchIn(url) -> ::drive
            Mega.isLink(url) -> ::mega
            PAGES.any { host == it || host.endsWith(".$it") } -> ::page
            else -> null
        }
    }

    private suspend fun json(url: String, headers: Map<String, String>) = Json.parseToJsonElement(http.text(url, headers, url).second)

    private suspend fun vimeo(url: String, headers: Map<String, String>): List<SiteMedia> {
        val m = VIMEO.find(url)!!.groupValues
        val hash = m[2].ifEmpty { Regex("[?&]h=(\\w+)").find(url)?.groupValues?.get(1).orEmpty() }
        val sent = headers + ("Referer" to "https://vimeo.com/")
        return parseVimeo(json("https://player.vimeo.com/video/${m[1]}/config" + if (hash.isEmpty()) "" else "?h=$hash", sent)).map { it.copy(headers = sent) }
    }

    private suspend fun dailymotion(url: String, headers: Map<String, String>): List<SiteMedia> {
        val id = DAILYMOTION.find(url)!!.groupValues.drop(1).first { it.isNotEmpty() }
        val sent = headers + ("Referer" to "https://www.dailymotion.com/") + ("Origin" to "https://www.dailymotion.com")
        val (_, text, cookies) = http.page("https://www.dailymotion.com/player/metadata/video/$id", sent)
        return parseDailymotion(Json.parseToJsonElement(text)).map { it.copy(headers = sent + if (cookies.isEmpty()) emptyMap() else mapOf("Cookie" to cookies)) }
    }

    private suspend fun reddit(url: String, headers: Map<String, String>) =
        parseReddit(json(url.substringBefore('?').substringBefore('#').trimEnd('/') + ".json?raw_json=1", headers))

    private suspend fun drive(url: String, headers: Map<String, String>): List<SiteMedia> {
        val id = DRIVE.find(url)!!.groupValues.drop(1).first { it.isNotEmpty() }
        val key = Regex("[?&]resourcekey=([\\w-]+)").find(url)?.groupValues?.get(1)?.let { "&resourcekey=$it" }.orEmpty()
        if ("/folders/" !in url && "folderview" !in url) return listOf(SiteMedia(driveFile(id) + key, "", file = true))
        return driveFolder(id, headers, "", 0)
    }

    private suspend fun driveFolder(id: String, headers: Map<String, String>, path: String, depth: Int): List<SiteMedia> {
        val (files, folders) = parseDriveFolder(http.text("https://drive.google.com/embeddedfolderview?id=$id", headers, "https://drive.google.com/").second)
        return files.map { it.copy(folder = path) } + if (depth >= 5) emptyList() else folders.flatMap { (sub, name) -> driveFolder(sub, headers, if (path.isEmpty()) name else "$path/$name", depth + 1) }
    }

    private suspend fun mega(url: String, headers: Map<String, String>) = mega.list(url).map { SiteMedia(it.link, it.name, size = it.size, file = true, folder = it.path) }

    private suspend fun page(url: String, headers: Map<String, String>): List<SiteMedia> {
        val (address, html, cookies) = http.page(url, headers)
        return parsePage(html, address).map {
            val sameSite = Media.host(it.url).split('.').takeLast(2) == Media.host(address).split('.').takeLast(2)
            it.copy(headers = headers + ("Referer" to address) + if (sameSite && cookies.isNotEmpty()) mapOf("Cookie" to cookies) else emptyMap())
        }
    }

    companion object {
        private val VIMEO = Regex("vimeo\\.com/(?:video/|channels/[\\w-]+/|groups/[\\w-]+/videos/|showcase/\\d+/video/)?(\\d{5,})(?:/([0-9a-f]{6,}))?")
        private val DAILYMOTION = Regex("dailymotion\\.com/(?:embed/)?video/(\\w+)|dai\\.ly/(\\w+)|[?&]video=(\\w+)")
        private val DRIVE = Regex("/(?:file/d|folders)/([\\w-]{10,})|[?&]id=([\\w-]{10,})")
        private val PAGES = listOf("tiktok.com", "pinterest.com", "pin.it", "tumblr.com", "streamable.com", "imgur.com", "9gag.com", "ted.com", "twitch.tv", "bsky.app")

        private operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)
        private operator fun JsonElement?.get(i: Int): JsonElement? = (this as? JsonArray)?.getOrNull(i)
        private val JsonElement?.text get() = (this as? JsonPrimitive)?.contentOrNull.orEmpty()
        private fun named(title: String) = Media.safeName(title).ifEmpty { "video" } + ".mp4"

        fun parseVimeo(j: JsonElement): List<SiteMedia> {
            val files = j["request"]["files"]
            val name = named(j["video"]["title"].text)
            val subtitles = (j["request"]["text_tracks"] as? JsonArray).orEmpty().map { Subtitle(it["label"].text.ifEmpty { it["lang"].text }, Media.resolve("https://player.vimeo.com/", it["url"].text)) }
            val hls = files["hls"]
            val cdn = hls["cdns"][hls["default_cdn"].text] ?: (hls["cdns"] as? JsonObject)?.values?.firstOrNull()
            val stream = listOf("avc_url", "url", "fallback_url").map { cdn[it].text }.firstOrNull { it.isNotEmpty() }
            val direct = (files["progressive"] as? JsonArray).orEmpty().maxByOrNull { it["height"].text.toIntOrNull() ?: 0 }?.get("url").text
            return listOfNotNull(stream, direct.ifEmpty { null }).map { SiteMedia(it, name, subtitles = subtitles) }
        }

        fun parseDailymotion(j: JsonElement): List<SiteMedia> {
            val name = named(j["title"].text)
            val subtitles = (j["subtitles"]["data"] as? JsonObject)?.values.orEmpty().mapNotNull { s -> s["urls"][0].text.ifEmpty { null }?.let { Subtitle(s["label"].text, it) } }
            return (j["qualities"]["auto"] as? JsonArray).orEmpty().map { it["url"].text }.filter { it.isNotEmpty() }.map { SiteMedia(it, name, subtitles = subtitles) }
        }

        fun parseReddit(j: JsonElement): List<SiteMedia> {
            val post = j[0]["data"]["children"][0]["data"]
            val source = post["crosspost_parent_list"][0] ?: post
            val video = source["secure_media"]["reddit_video"] ?: source["media"]["reddit_video"] ?: source["preview"]["reddit_video_preview"]
            val url = listOf("hls_url", "dash_url", "fallback_url").map { video[it].text }.firstOrNull { it.isNotEmpty() } ?: return emptyList()
            return listOf(SiteMedia(url, named(post["title"].text)))
        }

        private fun redditVideo(url: String) = "https://v.redd.it/" + url.substringAfter("v.redd.it/").substringBefore('/').substringBefore('?') + "/HLSPlaylist.m3u8"
        fun driveFile(id: String) = "https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t"

        fun parseDriveFolder(html: String): Pair<List<SiteMedia>, List<Pair<String, String>>> {
            val files = mutableListOf<SiteMedia>(); val folders = mutableListOf<Pair<String, String>>()
            for (entry in html.split("class=\"flip-entry\"").drop(1)) {
                val link = Regex("href=\"([^\"]+)\"").find(entry)?.groupValues?.get(1).orEmpty()
                val title = unescape(Regex("flip-entry-title\">([^<]*)<").find(entry)?.groupValues?.get(1).orEmpty())
                val id = DRIVE.find(link)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
                    ?: Regex("/(?:document|spreadsheets|presentation)/d/([\\w-]+)").find(link)?.groupValues?.get(1) ?: continue
                when {
                    "/folders/" in link -> folders += id to Media.safeName(title)
                    "/document/" in link -> files += SiteMedia("https://docs.google.com/document/d/$id/export?format=docx", "$title.docx", file = true)
                    "/spreadsheets/" in link -> files += SiteMedia("https://docs.google.com/spreadsheets/d/$id/export?format=xlsx", "$title.xlsx", file = true)
                    "/presentation/" in link -> files += SiteMedia("https://docs.google.com/presentation/d/$id/export/pptx", "$title.pptx", file = true)
                    else -> files += SiteMedia(driveFile(id), title, file = true)
                }
            }
            return files to folders
        }

        private val DATA = Regex("\"(?:playAddr|playUrl|contentUrl|videoUrl|video_url|hlsUrl|hls_url)\"\\s*:\\s*\"(https?:[^\"]+)\"")
        private val DIRECT = Regex("https?:(?:\\\\?/|\\\\u002F){2}[^\"'\\s<>]+?\\.(?:m3u8|mp4)(?:\\?[^\"'\\s<>]*)?")
        private val META = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE)

        fun parsePage(html: String, url: String): List<SiteMedia> {
            val meta = META.findAll(html).mapNotNull { m ->
                val key = Regex("(?:property|name)=[\"']([^\"']+)").find(m.value)?.groupValues?.get(1)?.lowercase() ?: return@mapNotNull null
                key to unescape(Regex("content=\"([^\"]*)\"|content='([^']*)'").find(m.value)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }.orEmpty())
            }.toList()
            val title = meta.firstOrNull { it.first == "og:title" }?.second ?: unescape(Regex("<title[^>]*>([^<]*)").find(html)?.groupValues?.get(1).orEmpty())
            val found = LinkedHashSet<String>()
            DATA.findAll(html).forEach { found += clean(it.groupValues[1]) }
            meta.filter { it.first in setOf("og:video", "og:video:url", "og:video:secure_url", "twitter:player:stream") }.forEach { found += Media.resolve(url, it.second) }
            if (found.isEmpty()) DIRECT.findAll(html).forEach { found += clean(it.value) }
            return found.filter { it.startsWith("http") && "/embed" !in it && Media.host(it) != "" && !it.trimEnd('/').equals(url.trimEnd('/')) && (Media.extension(it) != "" || "/video" in it) }.take(20).map { SiteMedia(it, named(title)) }
        }

        private fun clean(s: String) = s.replace("\\u002F", "/").replace("\\u002f", "/").replace("\\u0026", "&").replace("\\/", "/").replace("&amp;", "&")
        private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
    }
}
