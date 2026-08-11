package com.localmusic.music

import android.content.ComponentName
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.provider.MediaStore
import java.io.File
import java.util.Locale
import kotlin.math.roundToLong

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken

import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.WritableArray
import com.facebook.react.bridge.WritableMap
import com.facebook.react.modules.core.DeviceEventManagerModule
import com.google.common.util.concurrent.ListenableFuture

class NativeMusicModule(
    reactContext: ReactApplicationContext
) : NativeMusicSpec(reactContext) {

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private val database = MusicDatabase(reactContext)
    private val eventHandler = Handler(Looper.getMainLooper())
    private var positionUpdatesStarted = false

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
    }

    init {
        connectToPlaybackService()
    }

    override fun getName(): String = NAME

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
            database.addToPlaylist(playlistId.toLong(), songId)
            promise.resolve(null)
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

    private fun sendPlayerCommandString(command: String, args: android.os.Bundle, promise: Promise) {
        val context = getReactApplicationContext()
        context.mainExecutor.execute {
            val controller = mediaController
            if (controller == null) {
                promise.reject("PLAYER_NOT_READY", "The music player is not ready yet.")
                return@execute
            }
            try {
                val future = controller.sendCustomCommand(
                    androidx.media3.session.SessionCommand(
                        command,
                        args
                    ),
                    args,
                )
                future.addListener({
                    try {
                        val result = future.get()
                        if (result.resultCode == androidx.media3.session.SessionResult.RESULT_SUCCESS) {
                            promise.resolve(result.extras.getString(PlaybackService.EXTRA_EQUALIZER_INFO_JSON, "{\"available\":false}"))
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
                    androidx.media3.session.SessionCommand(
                        command,
                        args
                    ),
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

    companion object {
        private const val UI_PREFERENCES_NAME = "localmusic_ui_settings"
        private const val UI_APPEARANCE = "appearance"
        private const val UI_ACCENT = "accent"
        const val NAME = "NativeMusic"
        const val EVENT_PLAYBACK_STATE_CHANGED = "NativeMusicPlaybackStateChanged"
        private const val TAG = "NativeMusic"
        private const val POSITION_UPDATE_INTERVAL_MS = 250L
        private const val PREVIOUS_RESTART_THRESHOLD_MS = 3_000L
    }
}
