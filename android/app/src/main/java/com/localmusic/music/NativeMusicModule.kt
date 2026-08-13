package com.localmusic.music

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.provider.MediaStore
import java.io.File
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToLong

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken

import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ActivityEventListener
import com.facebook.react.bridge.WritableArray
import com.facebook.react.bridge.WritableMap
import com.facebook.react.modules.core.DeviceEventManagerModule
import com.google.common.util.concurrent.ListenableFuture

class NativeMusicModule(
    reactContext: ReactApplicationContext
) : NativeMusicSpec(reactContext), ActivityEventListener {

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private val database = MusicDatabase(reactContext)
    private val eventHandler = Handler(Looper.getMainLooper())
    private var positionUpdatesStarted = false
    private val libraryScanLock = Any()
    @Volatile private var libraryScanRunning = false
    @Volatile private var libraryScanGeneration = 0L
    @Volatile private var libraryScanCancelRequested = false
    private var pendingBackupFileOperation: PendingBackupFileOperation? = null

    private val libraryObserver = object : ContentObserver(eventHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            super.onChange(selfChange, uri)
            if (libraryScanRunning) database.markLibraryChangesPending()
            scheduleLibraryChangedEvent()
        }

        override fun onChange(selfChange: Boolean, uris: Collection<Uri>, flags: Int) {
            super.onChange(selfChange, uris, flags)
            if (libraryScanRunning) database.markLibraryChangesPending()
            scheduleLibraryChangedEvent()
        }
    }

    private val positionUpdater = object : Runnable {
        override fun run() {
            emitPlaybackState()
            if (mediaController?.isPlaying == true) {
                eventHandler.postDelayed(this, POSITION_UPDATE_INTERVAL_MS)
            } else {
                positionUpdatesStarted = false
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            emitPlaybackState()
            if (isPlaying) startPositionUpdates() else stopPositionUpdates()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            emitPlaybackState()
        }

        override fun onMediaItemTransition(
            mediaItem: MediaItem?,
            reason: Int,
        ) {
            mediaController?.let { controller ->
                database.savePlaybackState(controller.currentMediaItemIndex, controller.currentPosition, controller.shuffleModeEnabled, controller.repeatMode)
            }
            emitPlaybackState()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            emitPlaybackState()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            emitPlaybackState()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            emitPlaybackState()
        }

        override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
            emitPlaybackState()
        }
    }

    init {
        reactContext.addActivityEventListener(this)
        registerLibraryObserver()
        connectToPlaybackService()
    }

    override fun getName(): String = NAME

    override fun onNewIntent(intent: Intent) {
        // Document-provider results are delivered through onActivityResult.
    }

    override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
        val pending = pendingBackupFileOperation ?: return
        if (requestCode != REQUEST_SAVE_BACKUP && requestCode != REQUEST_RESTORE_BACKUP) return
        pendingBackupFileOperation = null
        if (resultCode != Activity.RESULT_OK || data?.data == null) {
            if (requestCode == REQUEST_SAVE_BACKUP) pending.promise.resolve(false)
            else pending.promise.reject("BACKUP_CANCELLED", "Backup restore was cancelled")
            return
        }

        val uri = data.data!!
        try {
            val resolver = getReactApplicationContext().contentResolver
            if (requestCode == REQUEST_SAVE_BACKUP) {
                resolver.openOutputStream(uri, "wt")?.use { output ->
                    output.write(pending.json.orEmpty().toByteArray(Charsets.UTF_8))
                } ?: throw IllegalStateException("Unable to open selected backup destination")
                pending.promise.resolve(true)
            } else {
                val json = resolver.openInputStream(uri)?.use { input ->
                    InputStreamReader(input, Charsets.UTF_8).use { it.readText() }
                } ?: throw IllegalStateException("Unable to open selected backup file")
                val summary = database.importUserData(json)
                pending.promise.resolve(Arguments.createMap().apply {
                    summary.forEach { (key, value) -> putInt(key, value) }
                })
            }
        } catch (error: Exception) {
            pending.promise.reject("BACKUP_FILE_ERROR", error.message, error)
        }
    }

    private fun registerLibraryObserver() {
        try {
            getReactApplicationContext().contentResolver.registerContentObserver(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                true,
                libraryObserver,
            )
        } catch (error: Exception) {
            Log.w(TAG, "Unable to register MediaStore library observer", error)
        }
    }

    private fun unregisterLibraryObserver() {
        try {
            getReactApplicationContext().contentResolver.unregisterContentObserver(libraryObserver)
        } catch (error: Exception) {
            Log.w(TAG, "Unable to unregister MediaStore library observer", error)
        }
    }

    private fun scheduleLibraryChangedEvent() {
        eventHandler.removeCallbacks(libraryChangedEmitter)
        eventHandler.postDelayed(libraryChangedEmitter, LIBRARY_CHANGE_DEBOUNCE_MS)
    }

    private fun emitLibrarySyncStateChanged() {
        try {
            getReactApplicationContext()
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit(EVENT_LIBRARY_SYNC_STATE_CHANGED, null)
        } catch (error: Exception) {
            Log.w(TAG, "Unable to emit library sync state event", error)
        }
    }

    private val libraryChangedEmitter = Runnable {
        try {
            getReactApplicationContext()
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit(EVENT_LIBRARY_CHANGED, null)
        } catch (error: Exception) {
            Log.w(TAG, "Unable to emit library change event", error)
        }
    }

    private fun connectToPlaybackService() {
        val context = getReactApplicationContext()

        val sessionToken = SessionToken(
            context,
            ComponentName(context, PlaybackService::class.java),
        )

        controllerFuture = MediaController.Builder(context, sessionToken)
            .setApplicationLooper(Looper.getMainLooper())
            .buildAsync()

        controllerFuture?.addListener(
            {
                try {
                    val controller = controllerFuture?.get() ?: return@addListener
                    mediaController = controller
                    controller.addListener(playerListener)
                    emitPlaybackState()
                    Log.d(TAG, "MediaController connected")
                } catch (error: Exception) {
                    Log.e(TAG, "Failed to connect MediaController", error)
                }
            },
            context.mainExecutor,
        )
    }

    override fun scanMusic(promise: Promise) {
        val context = getReactApplicationContext()

        Thread {
            try {
                val scanner = MusicScanner(context.contentResolver)
                val songs = scanner.scan()
                val result: WritableArray = Arguments.createArray()

                for (song in songs) {
                    result.pushMap(song.toWritableMap())
                }

                context.mainExecutor.execute {
                    promise.resolve(result)
                }
            } catch (error: Exception) {
                context.mainExecutor.execute {
                    promise.reject(
                        "MUSIC_SCAN_ERROR",
                        error.message,
                        error,
                    )
                }
            }
        }.start()
    }

    override fun scanLibrary(promise: Promise) {
        val context = getReactApplicationContext()
        val generation: Long
        synchronized(libraryScanLock) {
            if (libraryScanRunning) {
                promise.reject("MUSIC_LIBRARY_SCAN_BUSY", "A library scan is already running.")
                return
            }
            libraryScanRunning = true
            generation = ++libraryScanGeneration
        }

        val startedAt = System.currentTimeMillis()
        var syncModeForState = "DETECTING"
        libraryScanCancelRequested = false
        try {
            database.saveLibrarySyncState("RUNNING", startedAt, 0L, "", generation, "STARTING", 0, 5, 0, false, "DETECTING", 0, 0, 0, 0L)
        } catch (error: Exception) {
            synchronized(libraryScanLock) { libraryScanRunning = false }
            Log.e(TAG, "Failed to initialize library sync state", error)
            promise.reject("MUSIC_LIBRARY_SCAN_ERROR", error.message, error)
            return
        }
        emitLibrarySyncStateChanged()

        Thread {
            try {
                val scanner = MusicScanner(context.contentResolver)
                val cached = database.getLibraryCache(LIBRARY_CACHE_KEY)
                val cachedRoot = cached?.let { runCatching { JSONObject(it.first) }.getOrNull() }
                val previousUpdatedAt = cached?.second ?: 0L
                val incremental = cachedRoot?.has("songs") == true && cachedRoot.has("albums") && cachedRoot.has("artists") && previousUpdatedAt > 0L
                syncModeForState = if (incremental) "INCREMENTAL" else "FULL"
                var addedCount = 0
                var updatedCount = 0
                var removedCount = 0

                fun checkpoint(stage: String, processed: Int, total: Int = 5) {
                    if (libraryScanCancelRequested) throw CancellationException("Library scan cancelled")
                    val progress = ((processed * 100f) / total.toFloat()).roundToLong().toInt().coerceIn(0, 100)
                    database.updateLibrarySyncProgress("RUNNING", startedAt, generation, stage, processed, total, progress)
                    context.mainExecutor.execute { emitLibrarySyncStateChanged() }
                }

                checkpoint(if (incremental) "DETECTING_CHANGES" else "SONGS", 0)

                val songs: List<LocalSong>
                val albums: List<LocalAlbum>
                val artists: List<LocalArtist>
                val genres: List<String>
                val folders: List<String>

                if (incremental) {
                    val cachedSongs = cachedRoot!!.getJSONArray("songs").toLocalSongs()
                    val currentIds = scanner.scanIds()
                    val byId = cachedSongs.associateBy { it.id }.toMutableMap()
                    val removedIds = byId.keys.filter { it !in currentIds }
                    removedCount = removedIds.size
                    removedIds.forEach(byId::remove)

                    // Detect both timestamp-based edits and newly indexed rows.
                    // A copied file may retain an old DATE_MODIFIED timestamp, so
                    // ID-difference detection is required for a reliable rescan.
                    val newIds = currentIds - cachedSongs.mapTo(mutableSetOf()) { it.id }
                    val changed = linkedMapOf<Long, LocalSong>()
                    scanner.scanModifiedSince(previousUpdatedAt).forEach { changed[it.id] = it }
                    scanner.scanByIds(newIds).forEach { changed[it.id] = it }
                    for (song in changed.values) {
                        val old = byId[song.id]
                        if (old == null) addedCount++ else if (songJson(old).toString() != songJson(song).toString()) updatedCount++
                        byId[song.id] = song
                    }
                    songs = byId.values.sortedBy { it.title.lowercase(Locale.ROOT) }
                    checkpoint("SONGS", 1)

                    // Songs are the canonical source of truth. Always rebuild
                    // derived collections from the current song set so a stale
                    // album/artist/folder cache can never survive a successful scan.
                    checkpoint("ALBUMS", 2)
                    albums = buildAlbumsFromSongs(songs)
                    checkpoint("ARTISTS", 3)
                    artists = buildArtistsFromSongs(songs)
                    checkpoint("GENRES", 4)
                    genres = scanner.scanGenres()
                    checkpoint("FOLDERS", 5)
                    folders = buildFoldersFromSongs(songs)
                } else {
                    songs = scanner.scan()
                    checkpoint("SONGS", 1)
                    albums = buildAlbumsFromSongs(songs)
                    checkpoint("ALBUMS", 2)
                    artists = buildArtistsFromSongs(songs)
                    checkpoint("ARTISTS", 3)
                    genres = scanner.scanGenres()
                    checkpoint("GENRES", 4)
                    folders = buildFoldersFromSongs(songs)
                    checkpoint("FOLDERS", 5)
                    addedCount = songs.size
                }

                checkpoint("SAVING", 5)
                val updatedAt = System.currentTimeMillis()
                database.saveLibraryCache(
                    LIBRARY_CACHE_KEY,
                    libraryCacheJson(songs, albums, artists, genres, folders, updatedAt),
                    updatedAt,
                )
                val pendingChanges = database.getLibrarySyncState().pendingChanges
                val durationMs = updatedAt - startedAt
                val syncMode = if (incremental) "INCREMENTAL" else "FULL"
                syncModeForState = syncMode
                database.saveLibrarySyncState("SUCCESS", startedAt, updatedAt, "", generation, "COMPLETE", 5, 5, 100, pendingChanges, syncMode, addedCount, updatedCount, removedCount, durationMs)
                val result = libraryCacheMap(songs, albums, artists, genres, folders, updatedAt)
                context.mainExecutor.execute { promise.resolve(result) }
            } catch (error: CancellationException) {
                val completedAt = System.currentTimeMillis()
                database.saveLibrarySyncState("CANCELLED", startedAt, completedAt, "Library scan cancelled", generation, "CANCELLED", 0, 5, 0, database.getLibrarySyncState().pendingChanges, syncModeForState, 0, 0, 0, completedAt - startedAt)
                context.mainExecutor.execute {
                    promise.reject("MUSIC_LIBRARY_SCAN_CANCELLED", "Library scan cancelled")
                }
            } catch (error: Exception) {
                val completedAt = System.currentTimeMillis()
                database.saveLibrarySyncState("ERROR", startedAt, completedAt, error.message ?: error.javaClass.simpleName, generation, "ERROR", 0, 5, 0, database.getLibrarySyncState().pendingChanges, syncModeForState, 0, 0, 0, completedAt - startedAt)
                context.mainExecutor.execute {
                    promise.reject("MUSIC_LIBRARY_SCAN_ERROR", error.message, error)
                }
            } finally {
                libraryScanCancelRequested = false
                synchronized(libraryScanLock) { libraryScanRunning = false }
                context.mainExecutor.execute { emitLibrarySyncStateChanged() }
            }
        }.start()
    }

    override fun cancelLibraryScan(promise: Promise) {
        if (!libraryScanRunning) {
            promise.resolve(false)
            return
        }
        libraryScanCancelRequested = true
        promise.resolve(true)
    }

    override fun getLibrarySyncState(promise: Promise) {
        try {
            val state = database.getLibrarySyncState()
            promise.resolve(Arguments.createMap().apply {
                putString("state", state.state)
                putDouble("startedAt", state.startedAt.toDouble())
                putDouble("completedAt", state.completedAt.toDouble())
                putString("lastError", state.lastError)
                putDouble("generation", state.generation.toDouble())
                putString("stage", state.stage)
                putInt("processed", state.processed)
                putInt("total", state.total)
                putInt("progress", state.progress)
                putBoolean("pendingChanges", state.pendingChanges)
                putString("syncMode", state.syncMode)
                putInt("addedCount", state.addedCount)
                putInt("updatedCount", state.updatedCount)
                putInt("removedCount", state.removedCount)
                putDouble("durationMs", state.durationMs.toDouble())
            })
        } catch (error: Exception) {
            promise.reject("MUSIC_LIBRARY_SYNC_STATE_ERROR", error.message, error)
        }
    }

    override fun getCachedLibrary(promise: Promise) {
        try {
            val cached = database.getLibraryCache(LIBRARY_CACHE_KEY)
            if (cached == null) {
                promise.resolve(null)
                return
            }
            val root = JSONObject(cached.first)
            val songs = root.optJSONArray("songs")?.toLocalSongs() ?: emptyList()
            val albums = buildAlbumsFromSongs(songs)
            val artists = buildArtistsFromSongs(songs)
            val genres = root.optJSONArray("genres")?.toStringList() ?: emptyList()
            val folders = buildFoldersFromSongs(songs)
            val updatedAt = root.optLong("updatedAt", cached.second)
            promise.resolve(libraryCacheMap(songs, albums, artists, genres, folders, updatedAt))
        } catch (error: Exception) {
            promise.reject("MUSIC_LIBRARY_CACHE_ERROR", error.message, error)
        }
    }

    private fun buildAlbumsFromSongs(songs: List<LocalSong>): List<LocalAlbum> {
        data class Acc(val id: Long, val title: String, val artist: String, var count: Int)
        val map = linkedMapOf<Long, Acc>()
        songs.forEach { song ->
            val key = song.albumId
            val existing = map[key]
            if (existing == null) {
                map[key] = Acc(key, song.album.ifBlank { "Unknown album" }, song.artist.ifBlank { "Unknown artist" }, 1)
            } else {
                existing.count++
            }
        }
        return map.values.sortedBy { it.title.lowercase(Locale.ROOT) }.map {
            LocalAlbum(it.id, it.title, it.artist, it.count, if (it.id > 0L) "content://media/external/audio/albumart/${it.id}" else "")
        }
    }

    private fun buildArtistsFromSongs(songs: List<LocalSong>): List<LocalArtist> {
        data class Acc(val name: String, var songs: Int, val albums: MutableSet<Long>)
        val map = linkedMapOf<String, Acc>()
        songs.forEach { song ->
            val name = song.artist.ifBlank { "Unknown artist" }
            val existing = map[name]
            if (existing == null) map[name] = Acc(name, 1, linkedSetOf(song.albumId))
            else { existing.songs++; existing.albums += song.albumId }
        }
        return map.values.sortedBy { it.name.lowercase(Locale.ROOT) }.mapIndexed { index, it ->
            LocalArtist(index.toLong() + 1L, it.name, it.songs, it.albums.size)
        }
    }

    private fun buildFoldersFromSongs(songs: List<LocalSong>): List<String> =
        songs.asSequence().map { it.folder }.filter { it.isNotBlank() }.distinct().sortedBy { it.lowercase(Locale.ROOT) }.toList()

    override fun scanAlbums(promise: Promise) {
        scanInBackground(
            promise = promise,
            transform = { scanner -> scanner.scanAlbums() },
            map = { album -> album.toWritableMap() },
        )
    }

    override fun scanArtists(promise: Promise) {
        scanInBackground(
            promise = promise,
            transform = { scanner -> scanner.scanArtists() },
            map = { artist -> artist.toWritableMap() },
        )
    }

    private fun <T> scanInBackground(
        promise: Promise,
        transform: (MusicScanner) -> List<T>,
        map: (T) -> WritableMap,
    ) {
        val context = getReactApplicationContext()
        Thread {
            try {
                val scanner = MusicScanner(context.contentResolver)
                val result = Arguments.createArray()
                transform(scanner).forEach { result.pushMap(map(it)) }
                context.mainExecutor.execute { promise.resolve(result) }
            } catch (error: Exception) {
                context.mainExecutor.execute {
                    promise.reject(
                        "MUSIC_LIBRARY_ERROR",
                        error.message,
                        error,
                    )
                }
            }
        }.start()
    }

    override fun setQueue(
        songs: ReadableArray,
        promise: Promise,
    ) {
        runOnMainController(promise) { controller ->
            val mediaItems = mutableListOf<MediaItem>()

            for (index in 0 until songs.size()) {
                val song = songs.getMap(index) ?: continue
                val uri = song.getString("uri") ?: continue
                val title = song.getString("title") ?: "Unknown title"
                val artist = song.getString("artist") ?: "Unknown artist"
                val album = song.getString("album") ?: "Unknown album"
                val id = song.getString("id") ?: uri
                val artworkUri = song.getString("artworkUri") ?: ""

                mediaItems += buildMediaItem(
                    id = id,
                    uri = uri,
                    title = title,
                    artist = artist,
                    album = album,
                    artworkUri = artworkUri,
                )
            }

            controller.setMediaItems(mediaItems, false)
            controller.prepare()
            database.saveQueue(mediaItems.map { item ->
                val metadata = item.mediaMetadata
                MusicDatabase.StoredQueueItem(
                    id = item.mediaId,
                    title = metadata.title?.toString() ?: "Unknown title",
                    artist = metadata.artist?.toString() ?: "Unknown artist",
                    album = metadata.albumTitle?.toString() ?: "Unknown album",
                    uri = item.localConfiguration?.uri?.toString() ?: "",
                    artworkUri = metadata.artworkUri?.toString() ?: "",
                )
            })
            database.savePlaybackState(
                currentIndex = controller.currentMediaItemIndex,
                positionMs = 0L,
                shuffleEnabled = controller.shuffleModeEnabled,
                repeatMode = controller.repeatMode,
            )
            promise.resolve(null)
        }
    }

    override fun addToQueue(song: ReadableMap, promise: Promise) {
        runOnMainController(promise) { controller ->
            val mediaItem = mediaItemFromReadableMap(song)
            controller.addMediaItem(mediaItem)
            persistQueueFromController(controller)
        }
    }

    override fun playNext(song: ReadableMap, promise: Promise) {
        runOnMainController(promise) { controller ->
            val mediaItem = mediaItemFromReadableMap(song)
            val insertAt = if (controller.mediaItemCount == 0 || controller.currentMediaItemIndex < 0) {
                controller.mediaItemCount
            } else {
                (controller.currentMediaItemIndex + 1).coerceAtMost(controller.mediaItemCount)
            }
            controller.addMediaItem(insertAt, mediaItem)
            persistQueueFromController(controller)
        }
    }

    override fun clearUpcomingQueue(promise: Promise) {
        runOnMainController(promise) { controller ->
            val currentIndex = controller.currentMediaItemIndex
            if (currentIndex < 0) {
                controller.clearMediaItems()
            } else {
                for (index in controller.mediaItemCount - 1 downTo currentIndex + 1) {
                    controller.removeMediaItem(index)
                }
            }
            persistQueueFromController(controller)
        }
    }

    private fun mediaItemFromReadableMap(song: ReadableMap): MediaItem {
        val uri = song.getString("uri") ?: throw IllegalArgumentException("Song URI is required.")
        return buildMediaItem(
            id = song.getString("id") ?: uri,
            uri = uri,
            title = song.getString("title") ?: "Unknown title",
            artist = song.getString("artist") ?: "Unknown artist",
            album = song.getString("album") ?: "Unknown album",
            artworkUri = song.getString("artworkUri") ?: "",
        )
    }

    override fun getQueue(promise: Promise) {
        try {
            val result = Arguments.createArray()
            database.loadQueue().forEach { item ->
                result.pushMap(Arguments.createMap().apply {
                    putString("id", item.id)
                    putString("title", item.title)
                    putString("artist", item.artist)
                    putString("album", item.album)
                    putDouble("duration", 0.0)
                    putString("uri", item.uri)
                    putString("albumId", "")
                    putString("artworkUri", item.artworkUri)
                    putInt("year", 0)
                    putInt("trackNumber", 0)
                    putInt("discNumber", 0)
                    putDouble("dateAdded", 0.0)
                    putDouble("size", 0.0)
                    putString("folder", "")
                })
            }
            promise.resolve(result)
        } catch (error: Exception) {
            promise.reject("QUEUE_ERROR", error.message, error)
        }
    }

    override fun moveQueueItem(fromIndex: Double, toIndex: Double, promise: Promise) {
        runOnMainController(promise) { controller ->
            val from = fromIndex.toInt()
            val to = toIndex.toInt()
            require(from in 0 until controller.mediaItemCount) { "Invalid source queue index." }
            require(to in 0 until controller.mediaItemCount) { "Invalid destination queue index." }
            if (from != to) {
                controller.moveMediaItem(from, to)
                database.saveQueue((0 until controller.mediaItemCount).map { index ->
                    val item = controller.getMediaItemAt(index)
                    MusicDatabase.StoredQueueItem(
                        id = item.mediaId,
                        title = item.mediaMetadata.title?.toString() ?: "Unknown title",
                        artist = item.mediaMetadata.artist?.toString() ?: "Unknown artist",
                        album = item.mediaMetadata.albumTitle?.toString() ?: "Unknown album",
                        uri = item.localConfiguration?.uri?.toString() ?: "",
                        artworkUri = item.mediaMetadata.artworkUri?.toString() ?: "",
                    )
                })
                database.savePlaybackState(controller.currentMediaItemIndex, controller.currentPosition, controller.shuffleModeEnabled, controller.repeatMode)
            }
        }
    }

    override fun removeQueueItem(index: Double, promise: Promise) {
        runOnMainController(promise) { controller ->
            val queueIndex = index.toInt()
            require(queueIndex in 0 until controller.mediaItemCount) { "Invalid queue index." }
            controller.removeMediaItem(queueIndex)
            persistQueueFromController(controller)
        }
    }

    override fun clearQueue(promise: Promise) {
        runOnMainController(promise) { controller ->
            controller.clearMediaItems()
            database.saveQueue(emptyList())
            database.savePlaybackState(0, 0L, controller.shuffleModeEnabled, controller.repeatMode)
        }
    }

    private fun persistQueueFromController(controller: MediaController) {
        database.saveQueue((0 until controller.mediaItemCount).map { index ->
            val item = controller.getMediaItemAt(index)
            MusicDatabase.StoredQueueItem(
                id = item.mediaId,
                title = item.mediaMetadata.title?.toString() ?: "Unknown title",
                artist = item.mediaMetadata.artist?.toString() ?: "Unknown artist",
                album = item.mediaMetadata.albumTitle?.toString() ?: "Unknown album",
                uri = item.localConfiguration?.uri?.toString() ?: "",
                artworkUri = item.mediaMetadata.artworkUri?.toString() ?: "",
            )
        })
        database.savePlaybackState(controller.currentMediaItemIndex, controller.currentPosition, controller.shuffleModeEnabled, controller.repeatMode)
    }

    override fun playSong(
        uri: String,
        title: String,
        artist: String,
        album: String,
        promise: Promise,
    ) {
        runOnMainController(promise) { controller ->
            val existingIndex = (0 until controller.mediaItemCount).firstOrNull { index ->
                controller.getMediaItemAt(index).mediaId == uri ||
                    controller.getMediaItemAt(index).localConfiguration?.uri.toString() == uri
            }

            if (existingIndex != null) {
                controller.seekToDefaultPosition(existingIndex)
            } else {
                val mediaItem = buildMediaItem(
                    id = uri,
                    uri = uri,
                    title = title,
                    artist = artist,
                    album = album,
                )
                controller.setMediaItem(mediaItem)
                controller.prepare()
                database.saveQueue(listOf(
                    MusicDatabase.StoredQueueItem(
                        id = mediaItem.mediaId,
                        title = title,
                        artist = artist,
                        album = album,
                        uri = uri,
                        artworkUri = mediaItem.mediaMetadata.artworkUri?.toString() ?: "",
                    ),
                ))
            }

            controller.play()
            database.savePlaybackState(controller.currentMediaItemIndex, controller.currentPosition, controller.shuffleModeEnabled, controller.repeatMode)

            database.recordPlay(
                songId = uri,
                title = title,
                artist = artist,
                album = album,
                uri = uri,
                artworkUri = controller.currentMediaItem?.mediaMetadata?.artworkUri?.toString() ?: "",
            )
            promise.resolve(null)
        }
    }

    override fun pause() {
        postToController { controller ->
            controller.pause()
            database.savePlaybackState(controller.currentMediaItemIndex, controller.currentPosition, controller.shuffleModeEnabled, controller.repeatMode)
        }
    }

    override fun resume() {
        postToController { controller ->
            controller.play()
            database.savePlaybackState(controller.currentMediaItemIndex, controller.currentPosition, controller.shuffleModeEnabled, controller.repeatMode)
        }
    }

    override fun togglePlayPause() {
        postToController { controller ->
            if (controller.isPlaying) controller.pause() else controller.play()
        }
    }

    override fun skipNext() {
        postToController { it.seekToNextMediaItem() }
    }

    override fun skipPrevious() {
        postToController {
            if (it.currentPosition > PREVIOUS_RESTART_THRESHOLD_MS) {
                it.seekTo(0)
            } else {
                it.seekToPreviousMediaItem()
            }
        }
    }

    override fun seekTo(positionMs: Double) {
        postToController { controller ->
            controller.seekTo(positionMs.toLong().coerceAtLeast(0L))
            database.savePlaybackState(controller.currentMediaItemIndex, controller.currentPosition, controller.shuffleModeEnabled, controller.repeatMode)
        }
    }

    override fun setShuffleEnabled(enabled: Boolean) {
        postToController { controller ->
            controller.shuffleModeEnabled = enabled
            database.savePlaybackState(controller.currentMediaItemIndex, controller.currentPosition, enabled, controller.repeatMode)
        }
    }

    override fun setRepeatMode(mode: String) {
        val repeatMode = when (mode.uppercase()) {
            "ONE" -> Player.REPEAT_MODE_ONE
            "ALL" -> Player.REPEAT_MODE_ALL
            else -> Player.REPEAT_MODE_OFF
        }
        postToController { controller ->
            controller.repeatMode = repeatMode
            database.savePlaybackState(controller.currentMediaItemIndex, controller.currentPosition, controller.shuffleModeEnabled, repeatMode)
        }
    }


    override fun scanGenres(promise: Promise) {
        scanSimpleStringList(promise, "MUSIC_GENRE_SCAN_ERROR") { MusicScanner(getReactApplicationContext().contentResolver).scanGenres() }
    }

    override fun getLyrics(uri: String, promise: Promise) {
        try {
            val path = resolveAudioPath(Uri.parse(uri))
            val lyrics = path?.let { loadSidecarLyrics(File(it)) }
            promise.resolve(lyrics?.toWritableMap())
        } catch (error: Exception) {
            promise.reject("LYRICS_ERROR", error.message, error)
        }
    }

    private fun resolveAudioPath(uri: Uri): String? {
        val id = uri.lastPathSegment?.toLongOrNull() ?: return null
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Audio.Media.DATA)
        getReactApplicationContext().contentResolver.query(
            collection, projection, "${MediaStore.Audio.Media._ID} = ?", arrayOf(id.toString()), null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getString(0)
        }
        return null
    }

    private fun loadSidecarLyrics(audioFile: File): ParsedLyrics? {
        if (!audioFile.exists()) return null
        val base = audioFile.nameWithoutExtension
        val parent = audioFile.parentFile ?: return null
        val candidates = listOf(
            File(parent, "$base.lrc"),
            File(parent, "$base.LRC"),
            File(parent, "$base.txt"),
            File(parent, "$base.TXT"),
        ).distinctBy { it.absolutePath.lowercase(Locale.ROOT) }
        val file = candidates.firstOrNull { it.isFile && it.canRead() } ?: return null
        val text = file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
        if (file.extension.equals("txt", ignoreCase = true)) {
            val lines = text.lines().mapIndexedNotNull { index, raw ->
                val value = raw.trim()
                if (value.isEmpty()) null else ParsedLyricsLine(0L, value)
            }
            return ParsedLyrics("TEXT", "", "", "", 0L, lines)
        }

        val timestamp = Regex("\\[(\\d{1,3}):(\\d{2})(?:\\.(\\d{1,3}))?]", RegexOption.MULTILINE)
        var title = ""
        var artist = ""
        var album = ""
        var offset = 0L
        val lines = mutableListOf<ParsedLyricsLine>()
        text.lines().forEach { raw ->
            val line = raw.trim()
            when {
                line.startsWith("[ti:", true) && line.endsWith("]") -> title = line.substring(4, line.length - 1).trim()
                line.startsWith("[ar:", true) && line.endsWith("]") -> artist = line.substring(4, line.length - 1).trim()
                line.startsWith("[al:", true) && line.endsWith("]") -> album = line.substring(4, line.length - 1).trim()
                line.startsWith("[offset:", true) && line.endsWith("]") -> offset = line.substring(8, line.length - 1).trim().toLongOrNull() ?: 0L
            }
            val matches = timestamp.findAll(line).toList()
            if (matches.isNotEmpty()) {
                val lyricText = line.replace(timestamp, "").trim()
                if (lyricText.isNotEmpty()) {
                    matches.forEach { match ->
                        val minute = match.groupValues[1].toLong()
                        val second = match.groupValues[2].toLong()
                        val fraction = match.groupValues[3]
                        val fractionMs = when (fraction.length) {
                            1 -> fraction.toLong() * 100L
                            2 -> fraction.toLong() * 10L
                            3 -> fraction.toLong()
                            else -> 0L
                        }
                        lines += ParsedLyricsLine(minute * 60_000L + second * 1_000L + fractionMs + offset, lyricText)
                    }
                }
            }
        }
        val sorted = lines.filter { it.timeMs >= 0L }.sortedWith(compareBy<ParsedLyricsLine> { it.timeMs }.thenBy { it.text })
        if (sorted.isEmpty()) return null
        return ParsedLyrics("LRC", title, artist, album, offset, sorted)
    }

    private data class ParsedLyricsLine(val timeMs: Long, val text: String)
    private data class ParsedLyrics(val source: String, val title: String, val artist: String, val album: String, val offsetMs: Long, val lines: List<ParsedLyricsLine>)

    private fun ParsedLyrics.toWritableMap(): WritableMap = Arguments.createMap().apply {
        putString("source", source)
        putString("title", title)
        putString("artist", artist)
        putString("album", album)
        putDouble("offsetMs", offsetMs.toDouble())
        val array = Arguments.createArray()
        lines.forEach { line ->
            array.pushMap(Arguments.createMap().apply {
                putDouble("timeMs", line.timeMs.toDouble())
                putString("text", line.text)
            })
        }
        putArray("lines", array)
    }

    override fun scanGenreSongs(genre: String, promise: Promise) {
        scanInBackground(
            promise = promise,
            transform = { scanner -> scanner.scanGenreSongs(genre) },
            map = { song -> song.toWritableMap() },
        )
    }

    override fun scanFolders(promise: Promise) {
        scanSimpleStringList(promise, "MUSIC_FOLDER_SCAN_ERROR") { MusicScanner(getReactApplicationContext().contentResolver).scanFolders() }
    }

    private fun libraryCacheJson(
        songs: List<LocalSong>,
        albums: List<LocalAlbum>,
        artists: List<LocalArtist>,
        genres: List<String>,
        folders: List<String>,
        updatedAt: Long,
    ): String = JSONObject().apply {
        put("updatedAt", updatedAt)
        put("songs", JSONArray().apply { songs.forEach { put(songJson(it)) } })
        put("albums", JSONArray().apply { albums.forEach { put(albumJson(it)) } })
        put("artists", JSONArray().apply { artists.forEach { put(artistJson(it)) } })
        put("genres", JSONArray(genres))
        put("folders", JSONArray(folders))
    }.toString()

    private fun songJson(song: LocalSong): JSONObject = JSONObject().apply {
        put("id", song.id.toString())
        put("title", song.title)
        put("artist", song.artist)
        put("album", song.album)
        put("duration", song.duration)
        put("uri", song.uri)
        put("albumId", song.albumId.toString())
        put("artworkUri", song.artworkUri)
        put("year", song.year)
        put("trackNumber", song.trackNumber)
        put("discNumber", song.discNumber)
        put("dateAdded", song.dateAdded)
        put("size", song.size)
        put("folder", song.folder)
    }

    private fun albumJson(album: LocalAlbum): JSONObject = JSONObject().apply {
        put("id", album.id.toString())
        put("title", album.title)
        put("artist", album.artist)
        put("songCount", album.songCount)
        put("artworkUri", album.artworkUri)
    }

    private fun artistJson(artist: LocalArtist): JSONObject = JSONObject().apply {
        put("id", artist.id.toString())
        put("name", artist.name)
        put("songCount", artist.songCount)
        put("albumCount", artist.albumCount)
    }

    private fun libraryCacheMap(
        songs: List<LocalSong>,
        albums: List<LocalAlbum>,
        artists: List<LocalArtist>,
        genres: List<String>,
        folders: List<String>,
        updatedAt: Long,
    ): WritableMap = Arguments.createMap().apply {
        putArray("songs", Arguments.createArray().also { array -> songs.forEach { array.pushMap(it.toWritableMap()) } })
        putArray("albums", Arguments.createArray().also { array -> albums.forEach { array.pushMap(it.toWritableMap()) } })
        putArray("artists", Arguments.createArray().also { array -> artists.forEach { array.pushMap(it.toWritableMap()) } })
        putArray("genres", Arguments.createArray().also { array -> genres.forEach(array::pushString) })
        putArray("folders", Arguments.createArray().also { array -> folders.forEach(array::pushString) })
        putDouble("updatedAt", updatedAt.toDouble())
    }

    private fun libraryCacheMap(root: JSONObject): WritableMap = Arguments.createMap().apply {
        putArray("songs", root.getJSONArray("songs").toWritableSongArray())
        putArray("albums", root.getJSONArray("albums").toWritableAlbumArray())
        putArray("artists", root.getJSONArray("artists").toWritableArtistArray())
        putArray("genres", root.getJSONArray("genres").toWritableStringArray())
        putArray("folders", root.getJSONArray("folders").toWritableStringArray())
        putDouble("updatedAt", root.optLong("updatedAt", 0L).toDouble())
    }

    private fun JSONArray.toStringList(): List<String> = buildList {
        for (index in 0 until length()) add(optString(index))
    }

    private fun JSONArray.toLocalSongs(): List<LocalSong> = buildList {
        for (index in 0 until length()) {
            val item = getJSONObject(index)
            val id = item.optString("id").toLongOrNull() ?: continue
            add(LocalSong(
                id = id,
                title = item.optString("title", "Unknown title"),
                artist = item.optString("artist", "Unknown artist"),
                album = item.optString("album", "Unknown album"),
                duration = item.optLong("duration", 0L),
                uri = item.optString("uri"),
                albumId = item.optString("albumId").toLongOrNull() ?: 0L,
                artworkUri = item.optString("artworkUri"),
                year = item.optInt("year", 0),
                trackNumber = item.optInt("trackNumber", 0),
                discNumber = item.optInt("discNumber", 0),
                dateAdded = item.optLong("dateAdded", 0L),
                size = item.optLong("size", 0L),
                folder = item.optString("folder", "Unknown folder"),
            ))
        }
    }

    private fun JSONArray.toLocalAlbums(): List<LocalAlbum> = buildList {
        for (index in 0 until length()) {
            val item = getJSONObject(index)
            val id = item.optString("id").toLongOrNull() ?: continue
            add(LocalAlbum(
                id = id,
                title = item.optString("title", "Unknown album"),
                artist = item.optString("artist", "Unknown artist"),
                songCount = item.optInt("songCount", 0),
                artworkUri = item.optString("artworkUri"),
            ))
        }
    }

    private fun JSONArray.toLocalArtists(): List<LocalArtist> = buildList {
        for (index in 0 until length()) {
            val item = getJSONObject(index)
            val id = item.optString("id").toLongOrNull() ?: continue
            add(LocalArtist(
                id = id,
                name = item.optString("name", "Unknown artist"),
                songCount = item.optInt("songCount", 0),
                albumCount = item.optInt("albumCount", 0),
            ))
        }
    }

    private fun JSONArray.toWritableStringArray(): WritableArray = Arguments.createArray().also { array ->
        for (index in 0 until length()) array.pushString(optString(index))
    }

    private fun JSONArray.toWritableSongArray(): WritableArray = Arguments.createArray().also { array ->
        for (index in 0 until length()) {
            val item = getJSONObject(index)
            array.pushMap(Arguments.createMap().apply {
                putString("id", item.optString("id"))
                putString("title", item.optString("title"))
                putString("artist", item.optString("artist"))
                putString("album", item.optString("album"))
                putDouble("duration", item.optDouble("duration", 0.0))
                putString("uri", item.optString("uri"))
                putString("albumId", item.optString("albumId"))
                putString("artworkUri", item.optString("artworkUri"))
                putInt("year", item.optInt("year", 0))
                putInt("trackNumber", item.optInt("trackNumber", 0))
                putInt("discNumber", item.optInt("discNumber", 0))
                putDouble("dateAdded", item.optDouble("dateAdded", 0.0))
                putDouble("size", item.optDouble("size", 0.0))
                putString("folder", item.optString("folder"))
            })
        }
    }

    private fun JSONArray.toWritableAlbumArray(): WritableArray = Arguments.createArray().also { array ->
        for (index in 0 until length()) {
            val item = getJSONObject(index)
            array.pushMap(Arguments.createMap().apply {
                putString("id", item.optString("id"))
                putString("title", item.optString("title"))
                putString("artist", item.optString("artist"))
                putInt("songCount", item.optInt("songCount", 0))
                putString("artworkUri", item.optString("artworkUri"))
            })
        }
    }

    private fun JSONArray.toWritableArtistArray(): WritableArray = Arguments.createArray().also { array ->
        for (index in 0 until length()) {
            val item = getJSONObject(index)
            array.pushMap(Arguments.createMap().apply {
                putString("id", item.optString("id"))
                putString("name", item.optString("name"))
                putInt("songCount", item.optInt("songCount", 0))
                putInt("albumCount", item.optInt("albumCount", 0))
            })
        }
    }

    private fun scanSimpleStringList(
        promise: Promise,
        errorCode: String,
        scan: () -> List<String>,
    ) {
        val context = getReactApplicationContext()
        Thread {
            try {
                val result = Arguments.createArray()
                scan().forEach(result::pushString)
                context.mainExecutor.execute { promise.resolve(result) }
            } catch (error: Exception) {
                context.mainExecutor.execute { promise.reject(errorCode, error.message, error) }
            }
        }.start()
    }

    override fun getMostPlayed(limit: Double, promise: Promise) {
        try {
            val result = Arguments.createArray()
            database.mostPlayed(limit.toInt()).forEach { item ->
                result.pushMap(Arguments.createMap().apply {
                    putString("id", item["id"] as String)
                    putString("title", item["title"] as String)
                    putString("artist", item["artist"] as String)
                    putString("album", item["album"] as String)
                    putString("uri", item["uri"] as String)
                    putString("artworkUri", item["artworkUri"] as String)
                    putInt("playCount", item["playCount"] as Int)
                })
            }
            promise.resolve(result)
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun getPlayedSongIds(promise: Promise) {
        try {
            val result = Arguments.createArray()
            database.playedSongIds().forEach(result::pushString)
            promise.resolve(result)
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun isFavorite(songId: String, promise: Promise) {
        try {
            promise.resolve(database.isFavorite(songId))
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun setFavorite(
        songId: String,
        title: String,
        artist: String,
        album: String,
        uri: String,
        artworkUri: String,
        favorite: Boolean,
        promise: Promise,
    ) {
        try {
            database.setFavorite(songId, title, artist, album, uri, artworkUri, favorite)
            promise.resolve(null)
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun getFavoriteIds(promise: Promise) {
        try {
            val result = Arguments.createArray()
            database.favoriteIds().forEach(result::pushString)
            promise.resolve(result)
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun getHistory(limit: Double, promise: Promise) {
        try {
            val result = Arguments.createArray()
            database.history(limit.toInt()).forEach { item ->
                result.pushMap(Arguments.createMap().apply {
                    putString("id", item["id"])
                    putString("title", item["title"])
                    putString("artist", item["artist"])
                    putString("album", item["album"])
                    putString("uri", item["uri"])
                    putString("artworkUri", item["artworkUri"])
                    putDouble("playedAt", item["playedAt"]?.toDoubleOrNull() ?: 0.0)
                })
            }
            promise.resolve(result)
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun clearHistory(promise: Promise) {
        try {
            database.clearHistory()
            promise.resolve(null)
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun clearPlayStatistics(promise: Promise) {
        try {
            database.clearPlayStatistics()
            promise.resolve(null)
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun getDataSummary(promise: Promise) {
        try {
            val summary = database.dataSummary()
            promise.resolve(Arguments.createMap().apply {
                summary.forEach { (key, value) -> putInt(key, value) }
            })
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun exportUserData(promise: Promise) {
        try {
            promise.resolve(database.exportUserData())
        } catch (error: Exception) {
            promise.reject("BACKUP_EXPORT_ERROR", error.message, error)
        }
    }

    override fun saveUserDataToFile(promise: Promise) {
        if (pendingBackupFileOperation != null) {
            promise.reject("BACKUP_BUSY", "Another backup file operation is already in progress")
            return
        }
        try {
            val json = database.exportUserData()
            val activity = getReactApplicationContext().currentActivity
                ?: throw IllegalStateException("A visible Android activity is required")
            pendingBackupFileOperation = PendingBackupFileOperation(promise, json)
            activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "LocalMusic-backup.json")
            }, REQUEST_SAVE_BACKUP)
        } catch (error: Exception) {
            pendingBackupFileOperation = null
            promise.reject("BACKUP_FILE_ERROR", error.message, error)
        }
    }

    override fun importUserData(json: String, promise: Promise) {
        try {
            val summary = database.importUserData(json)
            promise.resolve(Arguments.createMap().apply {
                summary.forEach { (key, value) -> putInt(key, value) }
            })
        } catch (error: Exception) {
            promise.reject("BACKUP_IMPORT_ERROR", error.message, error)
        }
    }

    override fun restoreUserDataFromFile(promise: Promise) {
        if (pendingBackupFileOperation != null) {
            promise.reject("BACKUP_BUSY", "Another backup file operation is already in progress")
            return
        }
        try {
            val activity = getReactApplicationContext().currentActivity
                ?: throw IllegalStateException("A visible Android activity is required")
            pendingBackupFileOperation = PendingBackupFileOperation(promise, null)
            activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
            }, REQUEST_RESTORE_BACKUP)
        } catch (error: Exception) {
            pendingBackupFileOperation = null
            promise.reject("BACKUP_FILE_ERROR", error.message, error)
        }
    }

    override fun createPlaylist(name: String, promise: Promise) {
        try {
            promise.resolve(database.createPlaylist(name).toString())
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun renamePlaylist(playlistId: String, name: String, promise: Promise) {
        try {
            database.renamePlaylist(playlistId.toLong(), name)
            promise.resolve(null)
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun getPlaylists(promise: Promise) {
        try {
            val result = Arguments.createArray()
            database.playlists().forEach { playlist ->
                result.pushMap(Arguments.createMap().apply {
                    putString("id", playlist.id.toString())
                    putString("name", playlist.name)
                    putInt("songCount", playlist.songCount)
                })
            }
            promise.resolve(result)
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun addSongToPlaylist(playlistId: String, songId: String, promise: Promise) {
        try {
            promise.resolve(database.addToPlaylist(playlistId.toLong(), songId))
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun addSongsToPlaylist(playlistId: String, songIds: ReadableArray, promise: Promise) {
        try {
            val ids = buildList {
                for (index in 0 until songIds.size()) {
                    val id = songIds.getString(index)
                    if (id != null) add(id)
                }
            }
            promise.resolve(database.addSongsToPlaylist(playlistId.toLong(), ids))
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun clonePlaylist(playlistId: String, newName: String, promise: Promise) {
        try {
            promise.resolve(database.clonePlaylist(playlistId.toLong(), newName).toString())
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun removeSongsFromPlaylist(playlistId: String, songIds: ReadableArray, promise: Promise) {
        try {
            val ids = buildList {
                for (index in 0 until songIds.size()) {
                    val id = songIds.getString(index)
                    if (id != null) add(id)
                }
            }
            promise.resolve(database.removeSongsFromPlaylist(playlistId.toLong(), ids))
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun removeSongFromPlaylist(playlistId: String, songId: String, promise: Promise) {
        try {
            database.removeFromPlaylist(playlistId.toLong(), songId)
            promise.resolve(null)
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun movePlaylistSong(playlistId: String, fromIndex: Double, toIndex: Double, promise: Promise) {
        try {
            database.movePlaylistSong(playlistId.toLong(), fromIndex.toInt(), toIndex.toInt())
            promise.resolve(null)
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun getPlaylistSongIds(playlistId: String, promise: Promise) {
        try {
            val result = Arguments.createArray()
            database.playlistSongIds(playlistId.toLong()).forEach(result::pushString)
            promise.resolve(result)
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun deletePlaylist(playlistId: String, promise: Promise) {
        try {
            database.deletePlaylist(playlistId.toLong())
            promise.resolve(null)
        } catch (error: Exception) {
            promise.reject("DATABASE_ERROR", error.message, error)
        }
    }

    override fun isPlaying(promise: Promise) {
        resolveOnMain(promise) { it.isPlaying }
    }

    override fun getCurrentPosition(promise: Promise) {
        resolveOnMain(promise) { it.currentPosition.toDouble() }
    }

    override fun getDuration(promise: Promise) {
        resolveOnMain(promise) { it.duration.coerceAtLeast(0L).toDouble() }
    }

    override fun getCurrentIndex(promise: Promise) {
        resolveOnMain(promise) { it.currentMediaItemIndex.toDouble() }
    }

    override fun isShuffleEnabled(promise: Promise) {
        resolveOnMain(promise) { it.shuffleModeEnabled }
    }

    override fun getRepeatMode(promise: Promise) {
        resolveOnMain(promise) { repeatModeToString(it.repeatMode) }
    }

    override fun setGaplessEnabled(enabled: Boolean) {
        sendPlayerCommand(PlaybackService.COMMAND_SET_GAPLESS, android.os.Bundle().apply {
            putBoolean(PlaybackService.EXTRA_GAPLESS_ENABLED, enabled)
        })
    }

    override fun getGaplessEnabled(promise: Promise) {
        promise.resolve(
            getReactApplicationContext()
                .getSharedPreferences(PlaybackService.PREFERENCES_NAME, android.content.Context.MODE_PRIVATE)
                .getBoolean(PlaybackService.PREFERENCE_GAPLESS_ENABLED, true)
        )
    }

    override fun setPlaybackSpeed(speed: Double) {
        val clamped = speed.coerceIn(0.5, 2.0).toFloat()
        postToController { it.setPlaybackSpeed(clamped) }
    }

    override fun getPlaybackSpeed(promise: Promise) {
        resolveOnMain(promise) { it.playbackParameters.speed.toDouble() }
    }

    override fun setSleepTimer(minutes: Double) {
        val safeMinutes = minutes.coerceIn(0.0, 24.0 * 60.0)
        sendPlayerCommand(PlaybackService.COMMAND_SET_SLEEP_TIMER, android.os.Bundle().apply {
            putLong(PlaybackService.EXTRA_SLEEP_TIMER_MS, (safeMinutes * 60_000.0).toLong())
        })
    }

    override fun cancelSleepTimer() {
        sendPlayerCommand(PlaybackService.COMMAND_CANCEL_SLEEP_TIMER, android.os.Bundle())
    }

    override fun getSleepTimerRemaining(promise: Promise) {
        sendPlayerCommand(PlaybackService.COMMAND_GET_SLEEP_TIMER, android.os.Bundle(), promise)
    }

    override fun getEqualizerInfo(promise: Promise) {
        sendPlayerCommandString(PlaybackService.COMMAND_GET_EQUALIZER_INFO, android.os.Bundle(), promise)
    }

    override fun setEqualizerEnabled(enabled: Boolean) {
        sendPlayerCommand(PlaybackService.COMMAND_SET_EQUALIZER, android.os.Bundle().apply {
            putBoolean(PlaybackService.EXTRA_EQUALIZER_ENABLED, enabled)
        })
    }

    override fun setEqualizerBand(band: Double, level: Double) {
        sendPlayerCommand(PlaybackService.COMMAND_SET_EQUALIZER_BAND, android.os.Bundle().apply {
            putInt(PlaybackService.EXTRA_EQUALIZER_BAND, band.toInt())
            putInt(PlaybackService.EXTRA_EQUALIZER_LEVEL, level.toInt())
        })
    }

    override fun useEqualizerPreset(preset: Double) {
        sendPlayerCommand(PlaybackService.COMMAND_USE_EQUALIZER_PRESET, android.os.Bundle().apply {
            putInt(PlaybackService.EXTRA_EQUALIZER_PRESET, preset.toInt())
        })
    }

    override fun setBassBoost(strength: Double) {
        sendPlayerCommand(PlaybackService.COMMAND_SET_BASS, android.os.Bundle().apply {
            putInt(PlaybackService.EXTRA_EFFECT_STRENGTH, strength.coerceIn(0.0, 1000.0).toInt())
        })
    }

    override fun setVirtualizer(strength: Double) {
        sendPlayerCommand(PlaybackService.COMMAND_SET_VIRTUALIZER, android.os.Bundle().apply {
            putInt(PlaybackService.EXTRA_EFFECT_STRENGTH, strength.coerceIn(0.0, 1000.0).toInt())
        })
    }

    override fun resetAudioEffects() {
        sendPlayerCommand(PlaybackService.COMMAND_RESET_AUDIO_EFFECTS, android.os.Bundle())
    }

    override fun getAudioOutputInfo(promise: Promise) {
        sendPlayerCommandString(PlaybackService.COMMAND_GET_AUDIO_OUTPUT_INFO, android.os.Bundle(), promise, PlaybackService.EXTRA_AUDIO_OUTPUT_INFO_JSON)
    }

    override fun getSpatializerInfo(promise: Promise) {
        sendPlayerCommandString(PlaybackService.COMMAND_GET_SPATIALIZER_INFO, android.os.Bundle(), promise, PlaybackService.EXTRA_SPATIALIZER_INFO_JSON)
    }

    override fun getUiSettings(promise: Promise) {
        val prefs = getReactApplicationContext().getSharedPreferences(UI_PREFERENCES_NAME, android.content.Context.MODE_PRIVATE)
        promise.resolve(Arguments.createMap().apply {
            putString("appearance", prefs.getString(UI_APPEARANCE, "system") ?: "system")
            putString("accent", prefs.getString(UI_ACCENT, "default") ?: "default")
        })
    }

    override fun setUiSettings(appearance: String, accent: String) {
        val safeAppearance = if (appearance in setOf("system", "light", "dark", "amoled")) appearance else "system"
        val safeAccent = if (accent in setOf("default", "blue", "purple", "green", "orange", "pink")) accent else "default"
        getReactApplicationContext().getSharedPreferences(UI_PREFERENCES_NAME, android.content.Context.MODE_PRIVATE)
            .edit().putString(UI_APPEARANCE, safeAppearance).putString(UI_ACCENT, safeAccent).apply()
    }

    private fun sendPlayerCommandString(
        command: String,
        args: android.os.Bundle,
        promise: Promise,
        responseKey: String = PlaybackService.EXTRA_EQUALIZER_INFO_JSON,
    ) {
        val context = getReactApplicationContext()
        context.mainExecutor.execute {
            val controller = mediaController
            if (controller == null) {
                promise.reject("PLAYER_NOT_READY", "The music player is not ready yet.")
                return@execute
            }
            try {
                val future = controller.sendCustomCommand(
                    androidx.media3.session.SessionCommand(command, android.os.Bundle()),
                    args,
                )
                future.addListener({
                    try {
                        val result = future.get()
                        if (result.resultCode == androidx.media3.session.SessionResult.RESULT_SUCCESS) {
                            promise.resolve(result.extras.getString(responseKey, "{\"available\":false}"))
                        } else {
                            promise.reject("PLAYER_COMMAND_ERROR", "Playback command failed.")
                        }
                    } catch (error: Exception) {
                        promise.reject("PLAYER_COMMAND_ERROR", error.message, error)
                    }
                }, context.mainExecutor)
            } catch (error: Exception) {
                promise.reject("PLAYER_COMMAND_ERROR", error.message, error)
            }
        }
    }

    private fun sendPlayerCommand(command: String, args: android.os.Bundle, promise: Promise? = null) {
        val context = getReactApplicationContext()
        context.mainExecutor.execute {
            val controller = mediaController
            if (controller == null) {
                promise?.reject("PLAYER_NOT_READY", "The music player is not ready yet.")
                return@execute
            }
            try {
                val future = controller.sendCustomCommand(
                    androidx.media3.session.SessionCommand(command, android.os.Bundle()),
                    args,
                )
                if (promise != null) {
                    future.addListener({
                        try {
                            val result = future.get()
                            if (result.resultCode == androidx.media3.session.SessionResult.RESULT_SUCCESS) {
                                promise.resolve(result.extras.getLong(PlaybackService.EXTRA_SLEEP_TIMER_REMAINING_MS, 0L).toDouble())
                            } else {
                                promise.reject("PLAYER_COMMAND_ERROR", "Playback command failed.")
                            }
                        } catch (error: Exception) {
                            promise.reject("PLAYER_COMMAND_ERROR", error.message, error)
                        }
                    }, context.mainExecutor)
                }
            } catch (error: Exception) {
                promise?.reject("PLAYER_COMMAND_ERROR", error.message, error)
            }
        }
    }

    private fun buildMediaItem(
        id: String,
        uri: String,
        title: String,
        artist: String,
        album: String,
        artworkUri: String = "",
    ): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .apply {
                    if (artworkUri.isNotBlank()) {
                        setArtworkUri(Uri.parse(artworkUri))
                    }
                }
                .build(),
        )
        .build()

    private fun runOnMainController(
        promise: Promise,
        action: (MediaController) -> Unit,
    ) {
        val context = getReactApplicationContext()
        context.mainExecutor.execute {
            val controller = mediaController
            if (controller == null) {
                promise.reject(
                    "PLAYER_NOT_READY",
                    "The music player is not ready yet.",
                )
                return@execute
            }

            try {
                action(controller)
                promise.resolve(null)
            } catch (error: Exception) {
                Log.e(TAG, "Player operation failed", error)
                promise.reject(
                    "PLAYBACK_ERROR",
                    error.message,
                    error,
                )
            }
        }
    }

    private fun postToController(action: (MediaController) -> Unit) {
        val context = getReactApplicationContext()
        context.mainExecutor.execute {
            try {
                mediaController?.let(action)
            } catch (error: Exception) {
                Log.e(TAG, "Player operation failed", error)
            }
        }
    }

    private fun resolveOnMain(
        promise: Promise,
        value: (MediaController) -> Any,
    ) {
        val context = getReactApplicationContext()
        context.mainExecutor.execute {
            val controller = mediaController
            if (controller == null) {
                promise.reject(
                    "PLAYER_NOT_READY",
                    "The music player is not ready yet.",
                )
                return@execute
            }

            try {
                promise.resolve(value(controller))
            } catch (error: Exception) {
                promise.reject(
                    "PLAYBACK_STATE_ERROR",
                    error.message,
                    error,
                )
            }
        }
    }

    private fun emitPlaybackState() {
        val context = getReactApplicationContext()
        val controller = mediaController ?: return

        val event: WritableMap = Arguments.createMap().apply {
            putBoolean("isPlaying", controller.isPlaying)
            putInt("playbackState", controller.playbackState)
            putInt("currentIndex", controller.currentMediaItemIndex)
            putDouble("position", controller.currentPosition.toDouble())
            putDouble("duration", controller.duration.coerceAtLeast(0L).toDouble())
            putDouble("bufferedPosition", controller.bufferedPosition.toDouble())
            putBoolean("shuffleEnabled", controller.shuffleModeEnabled)
            putString("repeatMode", repeatModeToString(controller.repeatMode))
            putInt("queueCount", controller.mediaItemCount)
            val current = controller.currentMediaItem
            putString("currentMediaId", current?.mediaId ?: "")
            putString("currentTitle", current?.mediaMetadata?.title?.toString() ?: "")
            putString("currentArtist", current?.mediaMetadata?.artist?.toString() ?: "")
            putString("currentAlbum", current?.mediaMetadata?.albumTitle?.toString() ?: "")
            putString("currentArtworkUri", current?.mediaMetadata?.artworkUri?.toString() ?: "")
        }

        try {
            context
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit(EVENT_PLAYBACK_STATE_CHANGED, event)
        } catch (error: Exception) {
            Log.w(TAG, "Unable to emit playback state", error)
        }
    }

    private fun startPositionUpdates() {
        if (positionUpdatesStarted) return
        positionUpdatesStarted = true
        eventHandler.removeCallbacks(positionUpdater)
        eventHandler.post(positionUpdater)
    }

    private fun stopPositionUpdates() {
        eventHandler.removeCallbacks(positionUpdater)
        positionUpdatesStarted = false
        emitPlaybackState()
    }

    private fun repeatModeToString(mode: Int): String = when (mode) {
        Player.REPEAT_MODE_ONE -> "ONE"
        Player.REPEAT_MODE_ALL -> "ALL"
        else -> "OFF"
    }

    override fun invalidate() {
        stopPositionUpdates()
        eventHandler.removeCallbacks(libraryChangedEmitter)
        unregisterLibraryObserver()

        mediaController?.let { controller ->
            try {
                controller.removeListener(playerListener)
                controller.release()
            } catch (error: Exception) {
                Log.w(TAG, "Failed to release MediaController", error)
            }
        }

        mediaController = null
        controllerFuture = null
        super.invalidate()
    }

    private fun LocalSong.toWritableMap(): WritableMap = Arguments.createMap().apply {
        putString("id", id.toString())
        putString("title", title)
        putString("artist", artist)
        putString("album", album)
        putDouble("duration", duration.toDouble())
        putString("uri", uri)
        putString("albumId", albumId.toString())
        putString("artworkUri", artworkUri)
        putInt("year", year)
        putInt("trackNumber", trackNumber)
        putInt("discNumber", discNumber)
        putDouble("dateAdded", dateAdded.toDouble())
        putDouble("size", size.toDouble())
        putString("folder", folder)
    }

    private fun LocalAlbum.toWritableMap(): WritableMap = Arguments.createMap().apply {
        putString("id", id.toString())
        putString("title", title)
        putString("artist", artist)
        putInt("songCount", songCount)
        putString("artworkUri", artworkUri)
    }

    private fun LocalArtist.toWritableMap(): WritableMap = Arguments.createMap().apply {
        putString("id", id.toString())
        putString("name", name)
        putInt("songCount", songCount)
        putInt("albumCount", albumCount)
    }

    private data class PendingBackupFileOperation(val promise: Promise, val json: String?)

    companion object {
        private const val REQUEST_SAVE_BACKUP = 4101
        private const val REQUEST_RESTORE_BACKUP = 4102
        private const val UI_PREFERENCES_NAME = "localmusic_ui_settings"
        private const val UI_APPEARANCE = "appearance"
        private const val UI_ACCENT = "accent"
        const val NAME = "NativeMusic"
        const val EVENT_PLAYBACK_STATE_CHANGED = "NativeMusicPlaybackStateChanged"
        private const val EVENT_LIBRARY_CHANGED = "NativeMusicLibraryChanged"
        private const val EVENT_LIBRARY_SYNC_STATE_CHANGED = "NativeMusicLibrarySyncStateChanged"
        private const val LIBRARY_CACHE_KEY = "library_v1"
        private const val LIBRARY_CHANGE_DEBOUNCE_MS = 750L
        private const val TAG = "NativeMusic"
        private const val POSITION_UPDATE_INTERVAL_MS = 250L
        private const val PREVIOUS_RESTART_THRESHOLD_MS = 3_000L
    }
}
