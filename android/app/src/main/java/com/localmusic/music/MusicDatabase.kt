package com.localmusic.music

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

data class LocalPlaylist(
    val id: Long,
    val name: String,
    val songCount: Int,
)

class MusicDatabase(context: Context) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE favorites (
                song_id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                album TEXT NOT NULL,
                uri TEXT NOT NULL,
                artwork_uri TEXT NOT NULL DEFAULT '',
                added_at INTEGER NOT NULL
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE play_history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                song_id TEXT NOT NULL,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                album TEXT NOT NULL,
                uri TEXT NOT NULL,
                artwork_uri TEXT NOT NULL DEFAULT '',
                played_at INTEGER NOT NULL
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE playlists (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL UNIQUE,
                created_at INTEGER NOT NULL
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE playlist_songs (
                playlist_id INTEGER NOT NULL,
                song_id TEXT NOT NULL,
                position INTEGER NOT NULL,
                PRIMARY KEY (playlist_id, song_id),
                FOREIGN KEY (playlist_id) REFERENCES playlists(id) ON DELETE CASCADE
            )
        """.trimIndent())

        db.execSQL("CREATE INDEX idx_history_played_at ON play_history(played_at DESC)")
        db.execSQL("CREATE INDEX idx_favorites_added_at ON favorites(added_at DESC)")
        db.execSQL("CREATE INDEX idx_playlist_songs_playlist ON playlist_songs(playlist_id, position)")
        db.execSQL("CREATE INDEX idx_playlist_songs_song ON playlist_songs(song_id)")

        db.execSQL("""
            CREATE TABLE play_stats (
                song_id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                album TEXT NOT NULL,
                uri TEXT NOT NULL,
                artwork_uri TEXT NOT NULL DEFAULT '',
                play_count INTEGER NOT NULL DEFAULT 0,
                last_played INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX idx_play_stats_count ON play_stats(play_count DESC, last_played DESC)")

        db.execSQL("""
            CREATE TABLE playback_queue (
                position INTEGER PRIMARY KEY,
                song_id TEXT NOT NULL,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                album TEXT NOT NULL,
                uri TEXT NOT NULL,
                artwork_uri TEXT NOT NULL DEFAULT ''
            )
        """.trimIndent())

        db.execSQL("CREATE INDEX idx_queue_position ON playback_queue(position ASC)")

        db.execSQL("""
            CREATE TABLE playback_state (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                current_index INTEGER NOT NULL DEFAULT 0,
                position_ms INTEGER NOT NULL DEFAULT 0,
                shuffle_enabled INTEGER NOT NULL DEFAULT 0,
                repeat_mode INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
        db.execSQL("INSERT INTO playback_state(id) VALUES(1)")

        db.execSQL("""CREATE TABLE library_cache (
            cache_key TEXT PRIMARY KEY,
            payload TEXT NOT NULL,
            updated_at INTEGER NOT NULL
        )""")
        db.execSQL("CREATE INDEX idx_library_cache_updated_at ON library_cache(updated_at DESC)")

        db.execSQL("""CREATE TABLE library_sync_state (
            id INTEGER PRIMARY KEY CHECK (id = 1),
            state TEXT NOT NULL DEFAULT 'NEVER',
            started_at INTEGER NOT NULL DEFAULT 0,
            completed_at INTEGER NOT NULL DEFAULT 0,
            last_error TEXT NOT NULL DEFAULT '',
            generation INTEGER NOT NULL DEFAULT 0,
            stage TEXT NOT NULL DEFAULT 'IDLE',
            processed INTEGER NOT NULL DEFAULT 0,
            total INTEGER NOT NULL DEFAULT 0,
            progress INTEGER NOT NULL DEFAULT 0,
            pending_changes INTEGER NOT NULL DEFAULT 0,
            sync_mode TEXT NOT NULL DEFAULT 'FULL',
            added_count INTEGER NOT NULL DEFAULT 0,
            updated_count INTEGER NOT NULL DEFAULT 0,
            removed_count INTEGER NOT NULL DEFAULT 0,
            duration_ms INTEGER NOT NULL DEFAULT 0
        )""")
        db.execSQL("INSERT INTO library_sync_state(id) VALUES(1)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE favorites ADD COLUMN artwork_uri TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE play_history ADD COLUMN artwork_uri TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 4) {
            db.execSQL("""CREATE TABLE play_stats (
                song_id TEXT PRIMARY KEY, title TEXT NOT NULL, artist TEXT NOT NULL,
                album TEXT NOT NULL, uri TEXT NOT NULL, artwork_uri TEXT NOT NULL DEFAULT '',
                play_count INTEGER NOT NULL DEFAULT 0, last_played INTEGER NOT NULL DEFAULT 0
            )""".trimIndent())
            db.execSQL("CREATE INDEX idx_play_stats_count ON play_stats(play_count DESC, last_played DESC)")
        }
        if (oldVersion < 5) {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_favorites_added_at ON favorites(added_at DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_queue_position ON playback_queue(position ASC)")
        }
        if (oldVersion < 6) {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_playlist_songs_song ON playlist_songs(song_id)")
        }
        if (oldVersion < 7) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS library_cache (
                cache_key TEXT PRIMARY KEY,
                payload TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )""")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_library_cache_updated_at ON library_cache(updated_at DESC)")
        }
        if (oldVersion < 8) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS library_sync_state (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                state TEXT NOT NULL DEFAULT 'NEVER',
                started_at INTEGER NOT NULL DEFAULT 0,
                completed_at INTEGER NOT NULL DEFAULT 0,
                last_error TEXT NOT NULL DEFAULT '',
                generation INTEGER NOT NULL DEFAULT 0
            )""")
            db.execSQL("INSERT OR IGNORE INTO library_sync_state(id) VALUES(1)")
        }
        if (oldVersion < 9) {
            db.execSQL("ALTER TABLE library_sync_state ADD COLUMN stage TEXT NOT NULL DEFAULT 'IDLE'")
            db.execSQL("ALTER TABLE library_sync_state ADD COLUMN processed INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE library_sync_state ADD COLUMN total INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE library_sync_state ADD COLUMN progress INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE library_sync_state ADD COLUMN pending_changes INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 10) {
            db.execSQL("ALTER TABLE library_sync_state ADD COLUMN sync_mode TEXT NOT NULL DEFAULT 'FULL'")
            db.execSQL("ALTER TABLE library_sync_state ADD COLUMN added_count INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE library_sync_state ADD COLUMN updated_count INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE library_sync_state ADD COLUMN removed_count INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE library_sync_state ADD COLUMN duration_ms INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 3) {
            db.execSQL("""CREATE TABLE playback_queue (
                position INTEGER PRIMARY KEY, song_id TEXT NOT NULL, title TEXT NOT NULL,
                artist TEXT NOT NULL, album TEXT NOT NULL, uri TEXT NOT NULL,
                artwork_uri TEXT NOT NULL DEFAULT ''
            )""".trimIndent())
            db.execSQL("""CREATE TABLE playback_state (
                id INTEGER PRIMARY KEY CHECK (id = 1), current_index INTEGER NOT NULL DEFAULT 0,
                position_ms INTEGER NOT NULL DEFAULT 0, shuffle_enabled INTEGER NOT NULL DEFAULT 0,
                repeat_mode INTEGER NOT NULL DEFAULT 0
            )""".trimIndent())
            db.execSQL("INSERT INTO playback_state(id) VALUES(1)")
        }
    }

    fun setFavorite(
        songId: String,
        title: String,
        artist: String,
        album: String,
        uri: String,
        artworkUri: String,
        favorite: Boolean,
    ) {
        if (!favorite) {
            writableDatabase.delete("favorites", "song_id = ?", arrayOf(songId))
            return
        }

        val values = ContentValues().apply {
            put("song_id", songId)
            put("title", title)
            put("artist", artist)
            put("album", album)
            put("uri", uri)
            put("artwork_uri", artworkUri)
            put("added_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict(
            "favorites",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun isFavorite(songId: String): Boolean =
        readableDatabase.query(
            "favorites",
            arrayOf("song_id"),
            "song_id = ?",
            arrayOf(songId),
            null,
            null,
            null,
            "1",
        ).use { it.moveToFirst() }

    fun favoriteIds(): List<String> {
        val result = mutableListOf<String>()
        readableDatabase.query(
            "favorites",
            arrayOf("song_id"),
            null,
            null,
            null,
            null,
            "added_at DESC",
        ).use { cursor ->
            while (cursor.moveToNext()) result += cursor.getString(0)
        }
        return result
    }

    fun recordPlay(
        songId: String,
        title: String,
        artist: String,
        album: String,
        uri: String,
        artworkUri: String,
    ) {
        val values = ContentValues().apply {
            put("song_id", songId)
            put("title", title)
            put("artist", artist)
            put("album", album)
            put("uri", uri)
            put("artwork_uri", artworkUri)
            put("played_at", System.currentTimeMillis())
        }
        writableDatabase.insert("play_history", null, values)

        val stats = ContentValues().apply {
            put("song_id", songId)
            put("title", title)
            put("artist", artist)
            put("album", album)
            put("uri", uri)
            put("artwork_uri", artworkUri)
            put("play_count", 1)
            put("last_played", System.currentTimeMillis())
        }
        val existing = readableDatabase.query(
            "play_stats", arrayOf("play_count"), "song_id = ?", arrayOf(songId), null, null, null, "1"
        ).use { if (it.moveToFirst()) it.getInt(0) else null }
        if (existing == null) {
            writableDatabase.insert("play_stats", null, stats)
        } else {
            stats.put("play_count", existing + 1)
            writableDatabase.update("play_stats", stats, "song_id = ?", arrayOf(songId))
        }

        // Keep history bounded so it cannot grow without limit.
        writableDatabase.execSQL("""
            DELETE FROM play_history
            WHERE id NOT IN (
                SELECT id FROM play_history
                ORDER BY played_at DESC
                LIMIT 500
            )
        """.trimIndent())
    }

    fun history(limit: Int): List<Map<String, String>> {
        val result = mutableListOf<Map<String, String>>()
        readableDatabase.query(
            "play_history",
            arrayOf("song_id", "title", "artist", "album", "uri", "artwork_uri", "played_at"),
            null,
            null,
            null,
            null,
            "played_at DESC",
            limit.coerceIn(1, 500).toString(),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += mapOf(
                    "id" to cursor.getString(0),
                    "title" to cursor.getString(1),
                    "artist" to cursor.getString(2),
                    "album" to cursor.getString(3),
                    "uri" to cursor.getString(4),
                    "artworkUri" to cursor.getString(5),
                    "playedAt" to cursor.getLong(6).toString(),
                )
            }
        }
        return result
    }

    fun mostPlayed(limit: Int): List<Map<String, Any>> {
        val result = mutableListOf<Map<String, Any>>()
        readableDatabase.query(
            "play_stats",
            arrayOf("song_id", "title", "artist", "album", "uri", "artwork_uri", "play_count"),
            "play_count > 0", null, null, null,
            "play_count DESC, last_played DESC",
            limit.coerceIn(1, 100).toString(),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += mapOf(
                    "id" to cursor.getString(0),
                    "title" to cursor.getString(1),
                    "artist" to cursor.getString(2),
                    "album" to cursor.getString(3),
                    "uri" to cursor.getString(4),
                    "artworkUri" to cursor.getString(5),
                    "playCount" to cursor.getInt(6),
                )
            }
        }
        return result
    }

    fun playedSongIds(): List<String> {
        val result = mutableListOf<String>()
        readableDatabase.query(
            "play_stats",
            arrayOf("song_id"),
            "play_count > 0",
            null,
            null,
            null,
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) result += cursor.getString(0)
        }
        return result
    }

    fun createPlaylist(name: String): Long {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "Playlist name cannot be empty." }
        val values = ContentValues().apply {
            put("name", clean)
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insertOrThrow("playlists", null, values)
    }

    fun renamePlaylist(playlistId: Long, name: String) {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "Playlist name cannot be empty." }
        val values = ContentValues().apply { put("name", clean) }
        writableDatabase.update(
            "playlists",
            values,
            "id = ?",
            arrayOf(playlistId.toString()),
        )
    }

    fun playlists(): List<LocalPlaylist> {
        val result = mutableListOf<LocalPlaylist>()
        readableDatabase.rawQuery(
            """
            SELECT p.id, p.name, COUNT(ps.song_id)
            FROM playlists p
            LEFT JOIN playlist_songs ps ON ps.playlist_id = p.id
            GROUP BY p.id
            ORDER BY p.name COLLATE NOCASE ASC
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += LocalPlaylist(
                    id = cursor.getLong(0),
                    name = cursor.getString(1),
                    songCount = cursor.getInt(2),
                )
            }
        }
        return result
    }

    fun addToPlaylist(playlistId: Long, songId: String): Boolean {
        val nextPosition = readableDatabase.rawQuery(
            "SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_songs WHERE playlist_id = ?",
            arrayOf(playlistId.toString()),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

        val values = ContentValues().apply {
            put("playlist_id", playlistId)
            put("song_id", songId)
            put("position", nextPosition)
        }
        val result = writableDatabase.insertWithOnConflict(
            "playlist_songs",
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE,
        )
        return result != -1L
    }

    fun movePlaylistSong(playlistId: Long, fromIndex: Int, toIndex: Int) {
        val ids = playlistSongIds(playlistId).toMutableList()
        if (fromIndex !in ids.indices || toIndex !in ids.indices || fromIndex == toIndex) return
        val moved = ids.removeAt(fromIndex)
        ids.add(toIndex, moved)
        writableDatabase.beginTransaction()
        try {
            ids.forEachIndexed { index, songId ->
                writableDatabase.update(
                    "playlist_songs",
                    ContentValues().apply { put("position", index) },
                    "playlist_id = ? AND song_id = ?",
                    arrayOf(playlistId.toString(), songId),
                )
            }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }

    fun addSongsToPlaylist(playlistId: Long, songIds: List<String>): Int {
        if (songIds.isEmpty()) return 0
        var inserted = 0
        writableDatabase.beginTransaction()
        try {
            var nextPosition = readableDatabase.rawQuery(
                "SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_songs WHERE playlist_id = ?",
                arrayOf(playlistId.toString()),
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
            songIds.distinct().forEach { songId ->
                val result = writableDatabase.insertWithOnConflict(
                    "playlist_songs", null,
                    ContentValues().apply {
                        put("playlist_id", playlistId)
                        put("song_id", songId)
                        put("position", nextPosition)
                    },
                    SQLiteDatabase.CONFLICT_IGNORE,
                )
                if (result != -1L) {
                    inserted++
                    nextPosition++
                }
            }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
        return inserted
    }

    fun clonePlaylist(sourcePlaylistId: Long, newName: String): Long {
        val clean = newName.trim()
        require(clean.isNotEmpty()) { "Playlist name cannot be empty." }
        writableDatabase.beginTransaction()
        try {
            val newId = writableDatabase.insertOrThrow("playlists", null, ContentValues().apply {
                put("name", clean)
                put("created_at", System.currentTimeMillis())
            })
            readableDatabase.query(
                "playlist_songs", arrayOf("song_id", "position"),
                "playlist_id = ?", arrayOf(sourcePlaylistId.toString()), null, null, "position ASC"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    writableDatabase.insertOrThrow("playlist_songs", null, ContentValues().apply {
                        put("playlist_id", newId)
                        put("song_id", cursor.getString(0))
                        put("position", cursor.getInt(1))
                    })
                }
            }
            writableDatabase.setTransactionSuccessful()
            return newId
        } finally {
            writableDatabase.endTransaction()
        }
    }

    fun removeSongsFromPlaylist(playlistId: Long, songIds: List<String>): Int {
        if (songIds.isEmpty()) return 0
        var removed = 0
        writableDatabase.beginTransaction()
        try {
            songIds.distinct().forEach { songId ->
                removed += writableDatabase.delete(
                    "playlist_songs", "playlist_id = ? AND song_id = ?",
                    arrayOf(playlistId.toString(), songId)
                )
            }
            val ids = playlistSongIds(playlistId)
            ids.forEachIndexed { index, songId ->
                writableDatabase.update("playlist_songs", ContentValues().apply { put("position", index) },
                    "playlist_id = ? AND song_id = ?", arrayOf(playlistId.toString(), songId))
            }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
        return removed
    }

    fun removeFromPlaylist(playlistId: Long, songId: String) {
        writableDatabase.delete(
            "playlist_songs",
            "playlist_id = ? AND song_id = ?",
            arrayOf(playlistId.toString(), songId),
        )
    }

    fun playlistSongIds(playlistId: Long): List<String> {
        val result = mutableListOf<String>()
        readableDatabase.query(
            "playlist_songs",
            arrayOf("song_id"),
            "playlist_id = ?",
            arrayOf(playlistId.toString()),
            null,
            null,
            "position ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) result += cursor.getString(0)
        }
        return result
    }

    fun deletePlaylist(playlistId: Long) {
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete("playlist_songs", "playlist_id = ?", arrayOf(playlistId.toString()))
            writableDatabase.delete("playlists", "id = ?", arrayOf(playlistId.toString()))
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }

    fun clearHistory() {
        writableDatabase.delete("play_history", null, null)
    }

    fun clearPlayStatistics() {
        writableDatabase.delete("play_stats", null, null)
    }

    fun dataSummary(): Map<String, Int> {
        fun count(table: String): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM $table", null).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }
        return mapOf(
            "favorites" to count("favorites"),
            "history" to count("play_history"),
            "playStats" to count("play_stats"),
            "playlists" to count("playlists"),
            "playlistSongs" to count("playlist_songs"),
            "queue" to count("playback_queue"),
        )
    }

    fun exportUserData(): String {
        val root = JSONObject()
        root.put("format", "LocalMusic Backup")
        root.put("version", 1)
        root.put("exportedAt", System.currentTimeMillis())

        fun queryRows(table: String, columns: Array<String>): JSONArray {
            val array = JSONArray()
            readableDatabase.query(table, columns, null, null, null, null, null).use { c ->
                while (c.moveToNext()) {
                    val row = JSONObject()
                    columns.forEachIndexed { i, column ->
                        when (c.getType(i)) {
                            android.database.Cursor.FIELD_TYPE_INTEGER -> row.put(column, c.getLong(i))
                            android.database.Cursor.FIELD_TYPE_FLOAT -> row.put(column, c.getDouble(i))
                            android.database.Cursor.FIELD_TYPE_NULL -> row.put(column, JSONObject.NULL)
                            else -> row.put(column, c.getString(i))
                        }
                    }
                    array.put(row)
                }
            }
            return array
        }

        root.put("favorites", queryRows("favorites", arrayOf("song_id", "title", "artist", "album", "uri", "artwork_uri", "added_at")))
        root.put("history", queryRows("play_history", arrayOf("song_id", "title", "artist", "album", "uri", "artwork_uri", "played_at")))
        root.put("playStats", queryRows("play_stats", arrayOf("song_id", "title", "artist", "album", "uri", "artwork_uri", "play_count", "last_played")))
        root.put("playlists", queryRows("playlists", arrayOf("id", "name", "created_at")))
        root.put("playlistSongs", queryRows("playlist_songs", arrayOf("playlist_id", "song_id", "position")))
        root.put("queue", queryRows("playback_queue", arrayOf("position", "song_id", "title", "artist", "album", "uri", "artwork_uri")))
        root.put("playbackState", queryRows("playback_state", arrayOf("id", "current_index", "position_ms", "shuffle_enabled", "repeat_mode")))
        return root.toString()
    }

    fun importUserData(json: String): Map<String, Int> {
        val root = JSONObject(json)
        require(root.optString("format") == "LocalMusic Backup") { "Unsupported backup format." }
        require(root.optInt("version", -1) == 1) { "Unsupported backup version." }

        fun text(row: JSONObject, key: String, default: String = "") = row.optString(key, default)
        fun long(row: JSONObject, key: String, default: Long = 0L) = row.optLong(key, default)
        fun int(row: JSONObject, key: String, default: Int = 0) = row.optInt(key, default)

        val db = writableDatabase
        var favoriteCount = 0
        var historyCount = 0
        var statsCount = 0
        var playlistCount = 0
        var playlistSongCount = 0
        var queueCount = 0

        db.beginTransaction()
        try {
            db.delete("favorites", null, null)
            db.delete("play_history", null, null)
            db.delete("play_stats", null, null)
            db.delete("playlist_songs", null, null)
            db.delete("playlists", null, null)
            db.delete("playback_queue", null, null)

            val favorites = root.optJSONArray("favorites") ?: JSONArray()
            for (i in 0 until favorites.length()) {
                val r = favorites.getJSONObject(i)
                val v = ContentValues().apply {
                    put("song_id", text(r, "song_id")); put("title", text(r, "title")); put("artist", text(r, "artist")); put("album", text(r, "album")); put("uri", text(r, "uri")); put("artwork_uri", text(r, "artwork_uri")); put("added_at", long(r, "added_at"))
                }
                db.insertOrThrow("favorites", null, v); favoriteCount++
            }

            val history = root.optJSONArray("history") ?: JSONArray()
            for (i in 0 until history.length()) {
                val r = history.getJSONObject(i)
                val v = ContentValues().apply {
                    put("song_id", text(r, "song_id")); put("title", text(r, "title")); put("artist", text(r, "artist")); put("album", text(r, "album")); put("uri", text(r, "uri")); put("artwork_uri", text(r, "artwork_uri")); put("played_at", long(r, "played_at"))
                }
                db.insert("play_history", null, v); historyCount++
            }

            val stats = root.optJSONArray("playStats") ?: JSONArray()
            for (i in 0 until stats.length()) {
                val r = stats.getJSONObject(i)
                val v = ContentValues().apply {
                    put("song_id", text(r, "song_id")); put("title", text(r, "title")); put("artist", text(r, "artist")); put("album", text(r, "album")); put("uri", text(r, "uri")); put("artwork_uri", text(r, "artwork_uri")); put("play_count", int(r, "play_count")); put("last_played", long(r, "last_played"))
                }
                db.insertOrThrow("play_stats", null, v); statsCount++
            }

            val playlistIdMap = mutableMapOf<Long, Long>()
            val playlists = root.optJSONArray("playlists") ?: JSONArray()
            for (i in 0 until playlists.length()) {
                val r = playlists.getJSONObject(i)
                val oldId = long(r, "id")
                val name = text(r, "name").trim().ifEmpty { "Imported Playlist ${i + 1}" }
                var candidate = name
                var suffix = 2
                var newId: Long
                while (true) {
                    val v = ContentValues().apply { put("name", candidate); put("created_at", long(r, "created_at", System.currentTimeMillis())) }
                    newId = db.insert("playlists", null, v)
                    if (newId != -1L) break
                    candidate = "$name ($suffix)"; suffix++
                }
                playlistIdMap[oldId] = newId; playlistCount++
            }

            val playlistSongs = root.optJSONArray("playlistSongs") ?: JSONArray()
            for (i in 0 until playlistSongs.length()) {
                val r = playlistSongs.getJSONObject(i)
                val newPlaylistId = playlistIdMap[long(r, "playlist_id")] ?: continue
                val v = ContentValues().apply { put("playlist_id", newPlaylistId); put("song_id", text(r, "song_id")); put("position", long(r, "position")) }
                if (db.insertWithOnConflict("playlist_songs", null, v, SQLiteDatabase.CONFLICT_IGNORE) != -1L) playlistSongCount++
            }

            val queue = root.optJSONArray("queue") ?: JSONArray()
            for (i in 0 until queue.length()) {
                val r = queue.getJSONObject(i)
                val v = ContentValues().apply {
                    put("position", long(r, "position")); put("song_id", text(r, "song_id")); put("title", text(r, "title")); put("artist", text(r, "artist")); put("album", text(r, "album")); put("uri", text(r, "uri")); put("artwork_uri", text(r, "artwork_uri"))
                }
                if (db.insertWithOnConflict("playback_queue", null, v, SQLiteDatabase.CONFLICT_REPLACE) != -1L) queueCount++
            }

            root.optJSONArray("playbackState")?.optJSONObject(0)?.let { r ->
                val v = ContentValues().apply { put("id", 1); put("current_index", int(r, "current_index")); put("position_ms", long(r, "position_ms")); put("shuffle_enabled", int(r, "shuffle_enabled")); put("repeat_mode", int(r, "repeat_mode")) }
                db.insertWithOnConflict("playback_state", null, v, SQLiteDatabase.CONFLICT_REPLACE)
            }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        return mapOf("favorites" to favoriteCount, "history" to historyCount, "playStats" to statsCount, "playlists" to playlistCount, "playlistSongs" to playlistSongCount, "queue" to queueCount)
    }

    data class StoredQueueItem(
        val id: String,
        val title: String,
        val artist: String,
        val album: String,
        val uri: String,
        val artworkUri: String,
    )

    data class StoredPlaybackState(
        val currentIndex: Int,
        val positionMs: Long,
        val shuffleEnabled: Boolean,
        val repeatMode: Int,
    )

    fun saveQueue(items: List<StoredQueueItem>) {
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete("playback_queue", null, null)
            items.forEachIndexed { index, item ->
                writableDatabase.insert("playback_queue", null, ContentValues().apply {
                    put("position", index)
                    put("song_id", item.id)
                    put("title", item.title)
                    put("artist", item.artist)
                    put("album", item.album)
                    put("uri", item.uri)
                    put("artwork_uri", item.artworkUri)
                })
            }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }

    fun loadQueue(): List<StoredQueueItem> {
        val result = mutableListOf<StoredQueueItem>()
        readableDatabase.query(
            "playback_queue",
            arrayOf("song_id", "title", "artist", "album", "uri", "artwork_uri"),
            null, null, null, null, "position ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += StoredQueueItem(
                    cursor.getString(0), cursor.getString(1), cursor.getString(2),
                    cursor.getString(3), cursor.getString(4), cursor.getString(5),
                )
            }
        }
        return result
    }

    fun savePlaybackState(currentIndex: Int, positionMs: Long, shuffleEnabled: Boolean, repeatMode: Int) {
        writableDatabase.update(
            "playback_state",
            ContentValues().apply {
                put("current_index", currentIndex.coerceAtLeast(-1))
                put("position_ms", positionMs.coerceAtLeast(0L))
                put("shuffle_enabled", if (shuffleEnabled) 1 else 0)
                put("repeat_mode", repeatMode)
            },
            "id = 1", null,
        )
    }

    fun loadPlaybackState(): StoredPlaybackState {
        readableDatabase.query(
            "playback_state",
            arrayOf("current_index", "position_ms", "shuffle_enabled", "repeat_mode"),
            "id = 1", null, null, null, null, "1",
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                return StoredPlaybackState(
                    cursor.getInt(0), cursor.getLong(1), cursor.getInt(2) != 0, cursor.getInt(3),
                )
            }
        }
        return StoredPlaybackState(-1, 0L, false, 0)
    }

    fun saveLibraryCache(cacheKey: String, payload: String, updatedAt: Long = System.currentTimeMillis()) {
        val values = ContentValues().apply {
            put("cache_key", cacheKey)
            put("payload", payload)
            put("updated_at", updatedAt)
        }
        writableDatabase.insertWithOnConflict(
            "library_cache",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    data class LibrarySyncState(
        val state: String,
        val startedAt: Long,
        val completedAt: Long,
        val lastError: String,
        val generation: Long,
        val stage: String = "IDLE",
        val processed: Int = 0,
        val total: Int = 0,
        val progress: Int = 0,
        val pendingChanges: Boolean = false,
        val syncMode: String = "FULL",
        val addedCount: Int = 0,
        val updatedCount: Int = 0,
        val removedCount: Int = 0,
        val durationMs: Long = 0L,
    )

    fun saveLibrarySyncState(
        state: String,
        startedAt: Long,
        completedAt: Long,
        lastError: String,
        generation: Long,
        stage: String = "IDLE",
        processed: Int = 0,
        total: Int = 0,
        progress: Int = 0,
        pendingChanges: Boolean = false,
        syncMode: String = "FULL",
        addedCount: Int = 0,
        updatedCount: Int = 0,
        removedCount: Int = 0,
        durationMs: Long = 0L,
    ) {
        val values = ContentValues().apply {
            put("id", 1)
            put("state", state)
            put("started_at", startedAt)
            put("completed_at", completedAt)
            put("last_error", lastError)
            put("generation", generation)
            put("stage", stage)
            put("processed", processed)
            put("total", total)
            put("progress", progress.coerceIn(0, 100))
            put("pending_changes", if (pendingChanges) 1 else 0)
            put("sync_mode", syncMode)
            put("added_count", addedCount)
            put("updated_count", updatedCount)
            put("removed_count", removedCount)
            put("duration_ms", durationMs)
        }
        writableDatabase.insertWithOnConflict(
            "library_sync_state", null, values, SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun markLibraryChangesPending() {
        writableDatabase.execSQL("UPDATE library_sync_state SET pending_changes = 1 WHERE id = 1")
    }

    fun updateLibrarySyncProgress(
        state: String,
        startedAt: Long,
        generation: Long,
        stage: String,
        processed: Int,
        total: Int,
        progress: Int,
    ) {
        writableDatabase.execSQL(
            "UPDATE library_sync_state SET state = ?, started_at = ?, generation = ?, stage = ?, processed = ?, total = ?, progress = ? WHERE id = 1",
            arrayOf(state, startedAt, generation, stage, processed, total, progress.coerceIn(0, 100)),
        )
    }

    fun getLibrarySyncState(): LibrarySyncState {
        readableDatabase.query(
            "library_sync_state",
            arrayOf("state", "started_at", "completed_at", "last_error", "generation", "stage", "processed", "total", "progress", "pending_changes", "sync_mode", "added_count", "updated_count", "removed_count", "duration_ms"),
            "id = 1", null, null, null, null, "1",
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                return LibrarySyncState(
                    cursor.getString(0), cursor.getLong(1), cursor.getLong(2),
                    cursor.getString(3), cursor.getLong(4), cursor.getString(5),
                    cursor.getInt(6), cursor.getInt(7), cursor.getInt(8), cursor.getInt(9) != 0,
                    cursor.getString(10), cursor.getInt(11), cursor.getInt(12), cursor.getInt(13), cursor.getLong(14),
                )
            }
        }
        return LibrarySyncState("NEVER", 0L, 0L, "", 0L, "IDLE", 0, 0, 0, false, "FULL", 0, 0, 0, 0L)
    }

    fun getLibraryCache(cacheKey: String): Pair<String, Long>? =
        readableDatabase.query(
            "library_cache",
            arrayOf("payload", "updated_at"),
            "cache_key = ?",
            arrayOf(cacheKey),
            null,
            null,
            null,
            "1",
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            cursor.getString(0) to cursor.getLong(1)
        }

    companion object {
        private const val DATABASE_NAME = "local_music.db"
        private const val DATABASE_VERSION = 10
    }
}
