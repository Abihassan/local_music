package com.localmusic.music

import android.content.ContentResolver
import android.content.ContentUris
import android.provider.MediaStore

private const val UNKNOWN_TITLE = "Unknown title"
private const val UNKNOWN_ARTIST = "Unknown artist"
private const val UNKNOWN_ALBUM = "Unknown album"
private val PLAYABLE_AUDIO_SELECTION = "${MediaStore.Audio.Media.DURATION} > 0"

private fun albumArtworkUri(albumId: Long): String =
    ContentUris.withAppendedId(
        MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI,
        albumId,
    ).toString()

// Android's MediaStore album content URI represents the album row. It is useful
// as a stable artwork identifier and can be resolved by the UI/native layer.
private fun legacyAlbumArtworkUri(albumId: Long): String =
    "content://media/external/audio/albumart/$albumId"

data class LocalSong(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val duration: Long,
    val uri: String,
    val albumId: Long,
    val artworkUri: String,
    val year: Int,
    val trackNumber: Int,
    val discNumber: Int,
    val dateAdded: Long,
    val size: Long,
    val folder: String,
)

data class LocalAlbum(
    val id: Long,
    val title: String,
    val artist: String,
    val songCount: Int,
    val artworkUri: String,
)

data class LocalArtist(
    val id: Long,
    val name: String,
    val songCount: Int,
    val albumCount: Int,
)

class MusicScanner(
    private val contentResolver: ContentResolver,
) {

    fun scan(): List<LocalSong> = scanInternal(null)

    /**
     * Returns only rows MediaStore reports as modified after [sinceMs]. A small
     * safety window prevents boundary misses caused by second-level MediaStore
     * timestamps.
     */
    fun scanModifiedSince(sinceMs: Long): List<LocalSong> =
        scanInternal((sinceMs.coerceAtLeast(0L) - 3000L).coerceAtLeast(0L))

    fun scanIds(): Set<Long> {
        val ids = linkedSetOf<Long>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Audio.Media._ID)
        contentResolver.query(
            collection, projection,
            PLAYABLE_AUDIO_SELECTION, null, null,
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            while (cursor.moveToNext()) ids += cursor.getLong(idColumn)
        }
        return ids
    }

    /**
     * Fetches a bounded set of MediaStore rows by ID. This closes a subtle
     * incremental-sync gap: a newly indexed file can have an old DATE_MODIFIED
     * value, so relying only on DATE_MODIFIED can miss it.
     */
    fun scanByIds(ids: Set<Long>): List<LocalSong> {
        if (ids.isEmpty()) return emptyList()
        val result = mutableListOf<LocalSong>()
        // SQLite/ContentResolver has a practical bind-argument limit. Keep
        // batches small so large libraries remain reliable.
        ids.chunked(200).forEach { batch ->
            result += scanInternalBySelection(
                "($PLAYABLE_AUDIO_SELECTION) AND ${MediaStore.Audio.Media._ID} IN (${batch.joinToString(",") { "?" }})",
                batch.map { it.toString() }.toTypedArray(),
            )
        }
        return result
    }

    private fun scanInternal(modifiedSinceMs: Long?): List<LocalSong> {
        val selection = if (modifiedSinceMs == null) {
            PLAYABLE_AUDIO_SELECTION
        } else {
            "$PLAYABLE_AUDIO_SELECTION AND ${MediaStore.Audio.Media.DATE_MODIFIED} >= ?"
        }
        val selectionArgs = if (modifiedSinceMs == null) null else arrayOf((modifiedSinceMs / 1000L).toString())
        return scanInternalBySelection(selection, selectionArgs)
    }

    private fun scanInternalBySelection(selection: String, selectionArgs: Array<String>?): List<LocalSong> {
        val songs = mutableListOf<LocalSong>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.DISC_NUMBER,
            MediaStore.Audio.Media.IS_MUSIC,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATA,
        )

        val sortOrder = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"

        contentResolver.query(
            collection,
            projection,
            selection,
            selectionArgs,
            sortOrder,
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durationColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val albumIdColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val yearColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
            val trackColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
            val discColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISC_NUMBER)
            val dateAddedColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val dataColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                val albumId = cursor.getLong(albumIdColumn)
                val title = cursor.getString(titleColumn)?.takeIf { it.isNotBlank() } ?: UNKNOWN_TITLE
                val artist = cursor.getString(artistColumn)?.takeIf { it.isNotBlank() } ?: UNKNOWN_ARTIST
                val album = cursor.getString(albumColumn)?.takeIf { it.isNotBlank() } ?: UNKNOWN_ALBUM
                val duration = cursor.getLong(durationColumn).coerceAtLeast(0L)
                val year = cursor.getInt(yearColumn).coerceAtLeast(0)
                val trackNumber = cursor.getInt(trackColumn).and(0xFFFF)
                val discNumber = cursor.getInt(discColumn).coerceAtLeast(0)
                val uri = ContentUris.withAppendedId(collection, id).toString()
                val dateAdded = cursor.getLong(dateAddedColumn).coerceAtLeast(0L) * 1000L
                val size = cursor.getLong(sizeColumn).coerceAtLeast(0L)
                val path = cursor.getString(dataColumn).orEmpty()
                val folder = path.substringBeforeLast('/', "").takeIf { it.isNotBlank() } ?: "Unknown folder"

                songs += LocalSong(
                    id = id,
                    title = title,
                    artist = artist,
                    album = album,
                    duration = duration,
                    uri = uri,
                    albumId = albumId,
                    artworkUri = legacyAlbumArtworkUri(albumId),
                    year = year,
                    trackNumber = trackNumber,
                    discNumber = discNumber,
                    dateAdded = dateAdded,
                    size = size,
                    folder = folder,
                )
            }
        }

        return songs
    }

    fun scanAlbums(): List<LocalAlbum> {
        data class AlbumAccumulator(
            val id: Long,
            val title: String,
            val artist: String,
            var songCount: Int = 0,
        )

        val albums = linkedMapOf<Long, AlbumAccumulator>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ARTIST,
        )
        val selection = PLAYABLE_AUDIO_SELECTION

        contentResolver.query(
            collection, projection, selection, null, null,
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val albumColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val artistColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                val title = cursor.getString(albumColumn)?.takeIf { it.isNotBlank() } ?: UNKNOWN_ALBUM
                val artist = cursor.getString(artistColumn)?.takeIf { it.isNotBlank() } ?: UNKNOWN_ARTIST
                val existing = albums[id]
                if (existing == null) {
                    albums[id] = AlbumAccumulator(id, title, artist, 1)
                } else {
                    existing.songCount++
                }
            }
        }

        return albums.values
            .sortedBy { it.title.lowercase() }
            .map {
                LocalAlbum(
                    id = it.id,
                    title = it.title,
                    artist = it.artist,
                    songCount = it.songCount,
                    artworkUri = legacyAlbumArtworkUri(it.id),
                )
            }
    }

    fun scanGenres(): List<String> {
        val genres = mutableListOf<String>()
        val collection = MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Audio.Genres._ID, MediaStore.Audio.Genres.NAME)
        contentResolver.query(collection, projection, null, null, "${MediaStore.Audio.Genres.NAME} COLLATE NOCASE ASC")?.use { cursor ->
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Genres.NAME)
            while (cursor.moveToNext()) {
                cursor.getString(nameColumn)?.takeIf { it.isNotBlank() }?.let { genres += it }
            }
        }
        return genres.distinctBy { it.lowercase() }
    }

    fun scanGenreSongs(genreName: String): List<LocalSong> {
        val requested = genreName.trim()
        if (requested.isEmpty()) return emptyList()

        val genreCollection = MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI
        var genreId: Long? = null
        contentResolver.query(
            genreCollection,
            arrayOf(MediaStore.Audio.Genres._ID, MediaStore.Audio.Genres.NAME),
            "${MediaStore.Audio.Genres.NAME} = ?",
            arrayOf(requested),
            null,
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Genres._ID)
            if (cursor.moveToFirst()) genreId = cursor.getLong(idColumn)
        }

        val id = genreId ?: return emptyList()
        val membersUri = MediaStore.Audio.Genres.Members.getContentUri("external", id)
        val memberIds = mutableSetOf<Long>()
        contentResolver.query(
            membersUri,
            arrayOf(MediaStore.Audio.Media._ID),
            null,
            null,
            null,
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            while (cursor.moveToNext()) memberIds += cursor.getLong(idColumn)
        }

        if (memberIds.isEmpty()) return emptyList()
        return scan().filter { it.id in memberIds }
    }

    fun scanFolders(): List<String> {
        val folders = linkedSetOf<String>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Audio.Media.DATA)
        val selection = PLAYABLE_AUDIO_SELECTION
        contentResolver.query(collection, projection, selection, null, null)?.use { cursor ->
            val dataColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            while (cursor.moveToNext()) {
                val path = cursor.getString(dataColumn).orEmpty()
                if (path.isNotBlank()) folders += path.substringBeforeLast('/', path)
            }
        }
        return folders.toList().sortedBy { it.lowercase() }
    }

    fun scanArtists(): List<LocalArtist> {
        val artists = mutableListOf<LocalArtist>()
        val collection = MediaStore.Audio.Artists.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Artists._ID,
            MediaStore.Audio.Artists.ARTIST,
            MediaStore.Audio.Artists.NUMBER_OF_TRACKS,
            MediaStore.Audio.Artists.NUMBER_OF_ALBUMS,
        )

        contentResolver.query(
            collection,
            projection,
            null,
            null,
            "${MediaStore.Audio.Artists.ARTIST} COLLATE NOCASE ASC",
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Artists._ID)
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Artists.ARTIST)
            val tracksColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Artists.NUMBER_OF_TRACKS)
            val albumsColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Artists.NUMBER_OF_ALBUMS)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                val name = cursor.getString(nameColumn)?.takeIf { it.isNotBlank() } ?: UNKNOWN_ARTIST

                artists += LocalArtist(
                    id = id,
                    name = name,
                    songCount = cursor.getInt(tracksColumn).coerceAtLeast(0),
                    albumCount = cursor.getInt(albumsColumn).coerceAtLeast(0),
                )
            }
        }

        return artists
    }

    private fun countSongsForAlbum(albumId: Long): Int {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Audio.Media._ID)
        val selection = "${MediaStore.Audio.Media.ALBUM_ID} = ? AND $PLAYABLE_AUDIO_SELECTION"

        return contentResolver.query(
            collection,
            projection,
            selection,
            arrayOf(albumId.toString()),
            null,
        )?.use { cursor ->
            cursor.count
        } ?: 0
    }
}
