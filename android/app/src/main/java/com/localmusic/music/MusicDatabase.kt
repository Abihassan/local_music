package com.localmusic.music

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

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

    fun addToPlaylist(playlistId: Long, songId: String) {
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
        writableDatabase.insertWithOnConflict(
            "playlist_songs",
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE,
        )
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

    companion object {
        private const val DATABASE_NAME = "local_music.db"
        private const val DATABASE_VERSION = 6
    }
}
