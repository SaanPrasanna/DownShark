package downshark.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import downshark.engine.Media
import kotlinx.coroutines.flow.MutableStateFlow

data class Bookmark(val id: Long, val title: String, val url: String, val folder: String)
data class Visit(val url: String, val title: String, val time: Long)
data class SavedTab(val url: String, val title: String)

class Library(context: Context, private val icons: Favicons) : SQLiteOpenHelper(context, "library.db", null, 2) {
    val version = MutableStateFlow(0)

    override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE bookmark(id INTEGER PRIMARY KEY, title TEXT NOT NULL, url TEXT NOT NULL, folder TEXT NOT NULL, UNIQUE(url, folder))")
        db.execSQL("CREATE TABLE history(url TEXT PRIMARY KEY, title TEXT NOT NULL, time INTEGER NOT NULL, visits INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX history_time ON history(time)")
        db.execSQL("CREATE TABLE tab(position INTEGER PRIMARY KEY, url TEXT NOT NULL, title TEXT NOT NULL)")
        db.execSQL("CREATE TABLE site(host TEXT NOT NULL, name TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(host, name))")
        onUpgrade(db, 1, 2)
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) db.execSQL("CREATE TABLE login(host TEXT PRIMARY KEY, user TEXT NOT NULL, secret TEXT NOT NULL)")
    }

    private fun changed() { version.value++ }
    private fun <T> query(sql: String, vararg args: String, row: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(row(c)) } }

    fun bookmarks(search: String = ""): List<Bookmark> =
        query("SELECT id,title,url,folder FROM bookmark WHERE title LIKE ?1 ESCAPE '\\' OR url LIKE ?1 ESCAPE '\\' ORDER BY folder,title COLLATE NOCASE", like(search)) { Bookmark(it.getLong(0), it.getString(1), it.getString(2), it.getString(3)) }

    fun isBookmarked(url: String) = query("SELECT 1 FROM bookmark WHERE url=? LIMIT 1", url) { 1 }.isNotEmpty()

    fun addBookmarks(items: List<Bookmark>) {
        writableDatabase.run {
            beginTransaction()
            try {
                items.forEach { b -> insertWithOnConflict("bookmark", null, values("title" to b.title.ifBlank { b.url }, "url" to b.url, "folder" to b.folder.trim()), SQLiteDatabase.CONFLICT_IGNORE) }
                setTransactionSuccessful()
            } finally { endTransaction() }
        }
        changed()
    }

    fun updateBookmark(b: Bookmark) {
        writableDatabase.updateWithOnConflict("bookmark", values("title" to b.title, "url" to b.url, "folder" to b.folder.trim()), "id=?", arrayOf("${b.id}"), SQLiteDatabase.CONFLICT_REPLACE); changed()
    }
    fun removeBookmark(id: Long) { writableDatabase.delete("bookmark", "id=?", arrayOf("$id")); changed() }
    fun removeBookmark(url: String) { writableDatabase.delete("bookmark", "url=?", arrayOf(url)); changed() }

    fun visited(url: String, title: String) {
        if (!url.startsWith("http")) return
        writableDatabase.execSQL("INSERT OR IGNORE INTO history(url,title,time,visits) VALUES(?1,?2,0,0)", arrayOf(url, title))
        writableDatabase.execSQL("UPDATE history SET title=CASE WHEN ?2='' THEN title ELSE ?2 END, time=?3, visits=visits+1 WHERE url=?1", arrayOf<Any>(url, title, System.currentTimeMillis()))
        changed()
    }
    fun titled(url: String, title: String) { writableDatabase.update("history", values("title" to title), "url=?", arrayOf(url)); changed() }
    fun history(search: String = "", limit: Int = 500): List<Visit> =
        query("SELECT url,title,time FROM history WHERE title LIKE ?1 ESCAPE '\\' OR url LIKE ?1 ESCAPE '\\' ORDER BY time DESC LIMIT $limit", like(search)) { Visit(it.getString(0), it.getString(1), it.getLong(2)) }
    fun removeVisit(url: String) { writableDatabase.delete("history", "url=?", arrayOf(url)); changed(); tidyIcons() }
    fun clearHistory() { writableDatabase.delete("history", null, null); changed(); tidyIcons() }
    private fun tidyIcons() = icons.keepOnly { query("SELECT url FROM history UNION SELECT url FROM bookmark UNION SELECT url FROM tab") { it.getString(0) } }

    fun suggest(text: String): List<Visit> =
        query("SELECT url,title,0 AS t,1000000 AS w FROM bookmark WHERE title LIKE ?1 ESCAPE '\\' OR url LIKE ?1 ESCAPE '\\' UNION ALL SELECT url,title,time,visits FROM history WHERE title LIKE ?1 ESCAPE '\\' OR url LIKE ?1 ESCAPE '\\' ORDER BY w DESC,t DESC LIMIT 12", like(text)) { Visit(it.getString(0), it.getString(1), it.getLong(2)) }.distinctBy { it.url }.take(6)

    fun tabs(): List<SavedTab> = query("SELECT url,title FROM tab ORDER BY position") { SavedTab(it.getString(0), it.getString(1)) }
    fun saveTabs(tabs: List<SavedTab>) = writableDatabase.run {
        beginTransaction()
        try {
            delete("tab", null, null)
            tabs.forEachIndexed { i, t -> insert("tab", null, values("url" to t.url, "title" to t.title).apply { put("position", i) }) }
            setTransactionSuccessful()
        } finally { endTransaction() }
    }

    fun site(url: String, name: String): String? = query("SELECT value FROM site WHERE host=? AND name=?", Media.host(url), name) { it.getString(0) }.firstOrNull()
    fun setSite(url: String, name: String, value: String?) {
        val host = Media.host(url)
        if (host.isEmpty()) return
        if (value == null) writableDatabase.delete("site", "host=? AND name=?", arrayOf(host, name))
        else writableDatabase.insertWithOnConflict("site", null, values("host" to host, "name" to name, "value" to value), SQLiteDatabase.CONFLICT_REPLACE)
        changed()
    }
    fun hostsWith(name: String): Set<String> = query("SELECT host FROM site WHERE name=?", name) { it.getString(0) }.toSet()
    fun clearSites() { writableDatabase.delete("site", "name<>?", arrayOf(Hidden.NAME)); changed() }

    fun login(host: String): Pair<String, String>? {
        var name = host.lowercase()
        while ('.' in name || name == host.lowercase()) {
            query("SELECT user,secret FROM login WHERE host=?", name) { it.getString(0) to it.getString(1) }.firstOrNull()?.let { (user, secret) -> return Vault.open(secret)?.let { user to it } }
            name = name.substringAfter('.', "")
            if (name.isEmpty()) break
        }
        return null
    }
    fun logins(): List<Pair<String, String>> = query("SELECT host,user FROM login ORDER BY host") { it.getString(0) to it.getString(1) }
    fun saveLogin(host: String, user: String, password: String) {
        writableDatabase.insertWithOnConflict("login", null, values("host" to host.trim().lowercase(), "user" to user, "secret" to Vault.seal(password)), SQLiteDatabase.CONFLICT_REPLACE); changed()
    }
    fun removeLogin(host: String) { writableDatabase.delete("login", "host=?", arrayOf(host)); changed() }

    fun sites(): List<Triple<String, String, String>> = query("SELECT host,name,value FROM site") { Triple(it.getString(0), it.getString(1), it.getString(2)) }
    fun addHistory(items: List<Visit>) {
        writableDatabase.run {
            beginTransaction()
            try { items.forEach { insertWithOnConflict("history", null, values("url" to it.url, "title" to it.title).apply { put("time", it.time); put("visits", 1) }, SQLiteDatabase.CONFLICT_IGNORE) }; setTransactionSuccessful() } finally { endTransaction() }
        }
        changed()
    }

    private fun like(s: String) = "%" + s.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
    private fun values(vararg v: Pair<String, String>) = ContentValues().apply { v.forEach { put(it.first, it.second) } }
}
