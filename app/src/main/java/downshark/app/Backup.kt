package downshark.app

import android.net.Uri
import downshark.engine.NewDownload
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

object Backup {
    private val json = Json { ignoreUnknownKeys = true }
    private val LOCAL = setOf("proxyPassword", "lastClip", "currentTab", "lockPasswords")

    suspend fun create(app: App): String = JSONObject().apply {
        put("downshark", 1)
        put("settings", JSONObject().apply { app.settings.prefs.all.filterKeys { it !in LOCAL }.forEach { (k, v) -> put(k, v) } })
        put("bookmarks", JSONArray(app.library.bookmarks().map { JSONArray(listOf(it.title, it.url, it.folder)) }))
        put("history", JSONArray(app.library.history(limit = 5000).map { JSONArray(listOf(it.url, it.title, it.time)) }))
        put("sites", JSONArray(app.library.sites().map { JSONArray(it.toList()) }))
        put("downloads", JSONArray(json.encodeToString(ListSerializer(NewDownload.serializer()), app.downloads.unfinished())))
    }.toString(1)

    fun restore(app: App, text: String): String {
        val root = JSONObject(text)
        require(root.optInt("downshark", root.optInt("fetchdeck")) == 1)
        fun rows(name: String) = root.optJSONArray(name)?.let { a -> (0 until a.length()).map(a::getJSONArray) }.orEmpty()
        val bookmarks = rows("bookmarks").map { Bookmark(0, it.getString(0), it.getString(1), it.getString(2)) }
        val history = rows("history").map { Visit(it.getString(0), it.getString(1), it.getLong(2)) }
        val sites = rows("sites").map { Triple(it.getString(0), it.getString(1), it.getString(2)) }
        val known = app.downloads.downloads.value.map { it.url }.toSet()
        val links = root.optJSONArray("downloads")?.let { json.decodeFromString(ListSerializer(NewDownload.serializer()), it.toString()) }.orEmpty().filter { it.url !in known }
        val settings = root.optJSONObject("settings") ?: JSONObject()
        val usable = app.contentResolver.persistedUriPermissions.map { it.uri }

        app.settings.prefs.edit().apply {
            for (key in settings.keys()) {
                if (key in LOCAL) continue
                val value = settings.get(key)
                if (key == "folder" && value != "" && Uri.parse(value.toString()) !in usable) continue
                if (app.settings.kinds[key] != value::class) continue
                when (value) { is Boolean -> putBoolean(key, value); is Int -> putInt(key, value); is String -> putString(key, value) }
            }
        }.commit()
        app.library.addBookmarks(bookmarks); app.library.addHistory(history)
        sites.forEach { (host, name, value) -> app.library.setSite("https://$host/", name, value) }
        app.downloads.addAll(links.map { it.copy(torrent = "", folder = "", file = "") }, paused = true)
        app.applySettings(); app.applyProxy(); Language.load(app)
        return "Restored ${bookmarks.size} bookmarks and ${links.size} links"
    }
}
