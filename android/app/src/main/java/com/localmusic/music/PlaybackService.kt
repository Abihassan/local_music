package com.localmusic.music

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures

/**
 * Owns the long-lived Media3 player. Playback can continue when the React
 * Native activity is backgrounded or removed from recents.
 */
class PlaybackService : MediaLibraryService() {

    private lateinit var database: MusicDatabase
    private var player: ExoPlayer? = null
    private var mediaSession: MediaLibrarySession? = null
    private var restoring = false

    private val handler = Handler(Looper.getMainLooper())
    private val persistenceRunnable = object : Runnable {
        override fun run() {
            persistState()
            if (player?.isPlaying == true) {
                handler.postDelayed(this, POSITION_PERSIST_INTERVAL_MS)
            }
        }
    }
    private var sleepTimerEndsAtElapsed = 0L
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var activeAudioSessionId = 0

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            refreshAudioEffectsForRouteChange()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            refreshAudioEffectsForRouteChange()
        }
    }
    private val preferences by lazy { getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE) }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            persistState()
            if (isPlaying) startPeriodicPersistence() else stopPeriodicPersistence()
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = persistState()
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) = persistState()
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = persistState()
        override fun onRepeatModeChanged(repeatMode: Int) = persistState()
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) persistState()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Media3 owns audio-focus transitions. Persist the desired playback state so
            // an interruption (call, navigation prompt, another music app, etc.) does
            // not lose the user's queue position.
            persistState()
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            persistState()
        }

        @OptIn(UnstableApi::class)
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (activeAudioSessionId == audioSessionId) return
            activeAudioSessionId = audioSessionId
            releaseAudioEffects()
            if (player?.isPlaying == true) {
                ensureAudioEffects()
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            // Keep the persisted state current. Do not blindly retry: a bad local file
            // should not cause an infinite playback-error loop.
            persistState()
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        database = MusicDatabase(this)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val gaplessEnabled = preferences.getBoolean(PREFERENCE_GAPLESS_ENABLED, true)
        val exoPlayer = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, true)
            .setPauseAtEndOfMediaItems(!gaplessEnabled)
            .build()
            .apply {
                setHandleAudioBecomingNoisy(true)
                addListener(playerListener)
            }

        player = exoPlayer
        activeAudioSessionId = exoPlayer.audioSessionId
        (getSystemService(AUDIO_SERVICE) as AudioManager).registerAudioDeviceCallback(
            audioDeviceCallback,
            handler,
        )
        mediaSession = MediaLibrarySession.Builder(this, exoPlayer, PlaybackLibraryCallback())
            .build()
        restorePlayback()
        if (exoPlayer.isPlaying) startPeriodicPersistence()
    }

    private inner class PlaybackLibraryCallback : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: MediaLibraryService.LibraryParams?,
        ): com.google.common.util.concurrent.ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(browseItem(ROOT_ID, "LocalMusic", "Your local music library"), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: MediaLibraryService.LibraryParams?,
        ): com.google.common.util.concurrent.ListenableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>> {
            val scanner = MusicScanner(contentResolver)
            val items = try {
                when {
                    parentId == ROOT_ID -> listOf(
                        browseItem(SONGS_ID, "Songs", "All songs"),
                        browseItem(ALBUMS_ID, "Albums", "Albums"),
                        browseItem(ARTISTS_ID, "Artists", "Artists"),
                        browseItem(GENRES_ID, "Genres", "Genres"),
                        browseItem(PLAYLISTS_ID, "Playlists", "Playlists"),
                        browseItem(FAVORITES_ID, "Favorites", "Favorites"),
                        browseItem(RECENT_ID, "Recently Added", "Recently added songs"),
                    )
                    parentId == SONGS_ID -> scanner.scan().map(::songToMediaItem)
                    parentId == ALBUMS_ID -> scanner.scanAlbums().map { browseItem("$ALBUM_PREFIX${it.id}", it.title, it.artist, MediaMetadata.MEDIA_TYPE_ALBUM) }
                    parentId == ARTISTS_ID -> scanner.scanArtists().map { browseItem("$ARTIST_PREFIX${it.id}", it.name, "${it.songCount} songs", MediaMetadata.MEDIA_TYPE_ARTIST) }
                    parentId == GENRES_ID -> scanner.scanGenres().map { browseItem("$GENRE_PREFIX${it}", it, "Genre", MediaMetadata.MEDIA_TYPE_GENRE) }
                    parentId == PLAYLISTS_ID -> database.playlists().map { browseItem("$PLAYLIST_PREFIX${it.id}", it.name, "${it.songCount} songs", MediaMetadata.MEDIA_TYPE_PLAYLIST) }
                    parentId == FAVORITES_ID -> {
                        val ids = database.favoriteIds().mapNotNull { it.toLongOrNull() }.toSet()
                        scanner.scan().filter { it.id in ids }.map(::songToMediaItem)
                    }
                    parentId == RECENT_ID -> scanner.scan().sortedByDescending { it.dateAdded }.map(::songToMediaItem)
                    parentId.startsWith(ALBUM_PREFIX) -> {
                        val id = parentId.removePrefix(ALBUM_PREFIX).toLongOrNull()
                        scanner.scan().filter { it.albumId == id }.sortedWith(compareBy<LocalSong> { it.discNumber }.thenBy { it.trackNumber }.thenBy { it.title.lowercase() }).map(::songToMediaItem)
                    }
                    parentId.startsWith(ARTIST_PREFIX) -> {
                        val id = parentId.removePrefix(ARTIST_PREFIX).toLongOrNull()
                        val artist = scanner.scanArtists().firstOrNull { it.id == id }?.name
                        scanner.scan().filter { artist != null && it.artist.equals(artist, ignoreCase = true) }.map(::songToMediaItem)
                    }
                    parentId.startsWith(GENRE_PREFIX) -> scanner.scanGenreSongs(parentId.removePrefix(GENRE_PREFIX)).map(::songToMediaItem)
                    parentId.startsWith(PLAYLIST_PREFIX) -> {
                        val ids = database.playlistSongIds(parentId.removePrefix(PLAYLIST_PREFIX).toLongOrNull() ?: -1L).toSet()
                        scanner.scan().filter { it.id.toString() in ids }.map(::songToMediaItem)
                    }
                    else -> emptyList()
                }
            } catch (_: Throwable) { emptyList() }
            return Futures.immediateFuture(LibraryResult.ofItemList(pageSlice(items, page, pageSize), params))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): com.google.common.util.concurrent.ListenableFuture<LibraryResult<MediaItem>> {
            if (mediaId == ROOT_ID) return Futures.immediateFuture(LibraryResult.ofItem(browseItem(ROOT_ID, "LocalMusic", "Your local music library"), null))
            val browseItem = when {
                mediaId == SONGS_ID -> browseItem(SONGS_ID, "Songs", "All songs")
                mediaId == ALBUMS_ID -> browseItem(ALBUMS_ID, "Albums", "Albums")
                mediaId == ARTISTS_ID -> browseItem(ARTISTS_ID, "Artists", "Artists")
                mediaId == GENRES_ID -> browseItem(GENRES_ID, "Genres", "Genres")
                mediaId == PLAYLISTS_ID -> browseItem(PLAYLISTS_ID, "Playlists", "Playlists")
                mediaId == FAVORITES_ID -> browseItem(FAVORITES_ID, "Favorites", "Favorites")
                mediaId == RECENT_ID -> browseItem(RECENT_ID, "Recently Added", "Recently added songs")
                else -> null
            }
            if (browseItem != null) return Futures.immediateFuture(LibraryResult.ofItem(browseItem, null))
            val songId = mediaId.removePrefix(SONG_PREFIX).toLongOrNull()
            if (mediaId.startsWith(SONG_PREFIX) && songId != null) {
                val song = MusicScanner(contentResolver).scan().firstOrNull { it.id == songId }
                if (song != null) return Futures.immediateFuture(LibraryResult.ofItem(songToMediaItem(song), null))
            }
            return Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE))
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: MediaLibraryService.LibraryParams?,
        ): com.google.common.util.concurrent.ListenableFuture<LibraryResult<Void>> {
            // Search is local and synchronous over MediaStore. Notify the controller
            // immediately so Android Auto / external MediaBrowser clients can request
            // the paged results through onGetSearchResult.
            session.notifySearchResultChanged(browser, query, 0, params)
            return Futures.immediateFuture(LibraryResult.ofVoid(params))
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: MediaLibraryService.LibraryParams?,
        ): com.google.common.util.concurrent.ListenableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>> {
            val q = query.trim().lowercase()
            val items = if (q.isEmpty()) emptyList() else MusicScanner(contentResolver).scan().filter {
                it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) || it.album.lowercase().contains(q)
            }.map(::songToMediaItem)
            return Futures.immediateFuture(LibraryResult.ofItemList(pageSlice(items, page, pageSize), params))
        }

        private fun pageSlice(items: List<MediaItem>, page: Int, pageSize: Int): List<MediaItem> {
            if (page < 0) return emptyList()
            if (pageSize <= 0) return if (page == 0) items else emptyList()
            val from = (page * pageSize).coerceAtMost(items.size)
            val to = (from + pageSize).coerceAtMost(items.size)
            return items.subList(from, to)
        }

        private fun browseItem(id: String, title: String, subtitle: String, mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED): MediaItem =
            MediaItem.Builder().setMediaId(id).setMediaMetadata(
                MediaMetadata.Builder().setTitle(title).setArtist(subtitle).setIsBrowsable(true).setIsPlayable(false).setMediaType(mediaType).build()
            ).build()

        private fun songToMediaItem(song: LocalSong): MediaItem =
            MediaItem.Builder().setMediaId("$SONG_PREFIX${song.id}").setUri(song.uri).setMediaMetadata(
                MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist).setAlbumTitle(song.album).setDurationMs(song.duration).setIsBrowsable(false).setIsPlayable(true).apply {
                    if (song.artworkUri.isNotBlank()) setArtworkUri(Uri.parse(song.artworkUri))
                }.build()
            ).build()

        @OptIn(UnstableApi::class)
        override fun onCustomCommand(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): com.google.common.util.concurrent.ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                COMMAND_SET_SLEEP_TIMER -> {
                    val durationMs = args.getLong(EXTRA_SLEEP_TIMER_MS, 0L).coerceAtLeast(0L)
                    handler.removeCallbacksAndMessages(SLEEP_TIMER_TOKEN)
                    if (durationMs == 0L) {
                        sleepTimerEndsAtElapsed = 0L
                    } else {
                        sleepTimerEndsAtElapsed = SystemClock.elapsedRealtime() + durationMs
                        handler.postAtTime({
                            player?.pause()
                            persistState()
                            sleepTimerEndsAtElapsed = 0L
                        }, SLEEP_TIMER_TOKEN, SystemClock.uptimeMillis() + durationMs)
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                COMMAND_CANCEL_SLEEP_TIMER -> {
                    handler.removeCallbacksAndMessages(SLEEP_TIMER_TOKEN)
                    sleepTimerEndsAtElapsed = 0L
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                COMMAND_GET_SLEEP_TIMER -> {
                    return Futures.immediateFuture(
                        SessionResult(
                            SessionResult.RESULT_SUCCESS,
                            Bundle().apply {
                                putLong(
                                    EXTRA_SLEEP_TIMER_REMAINING_MS,
                                    (sleepTimerEndsAtElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0L),
                                )
                            },
                        ),
                    )
                }

                COMMAND_SET_GAPLESS -> {
                    @OptIn(UnstableApi::class)
                    player?.setPauseAtEndOfMediaItems(!args.getBoolean(EXTRA_GAPLESS_ENABLED, true))
                    preferences.edit().putBoolean(
                        PREFERENCE_GAPLESS_ENABLED,
                        args.getBoolean(EXTRA_GAPLESS_ENABLED, true),
                    ).apply()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                COMMAND_GET_SPATIALIZER_INFO -> {
                    return Futures.immediateFuture(
                        SessionResult(SessionResult.RESULT_SUCCESS, Bundle().apply {
                            putString(EXTRA_SPATIALIZER_INFO_JSON, buildSpatializerInfoJson())
                        })
                    )
                }

                COMMAND_GET_EQUALIZER_INFO -> {
                    return Futures.immediateFuture(
                        SessionResult(SessionResult.RESULT_SUCCESS, Bundle().apply {
                            putString(EXTRA_EQUALIZER_INFO_JSON, buildEqualizerInfoJson())
                        })
                    )
                }

                COMMAND_SET_EQUALIZER -> {
                    val enabled = args.getBoolean(EXTRA_EQUALIZER_ENABLED, false)
                    ensureAudioEffects()?.first?.let { it.enabled = enabled }
                    preferences.edit().putBoolean(PREFERENCE_EQUALIZER_ENABLED, enabled).apply()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                COMMAND_SET_EQUALIZER_BAND -> {
                    val band = args.getInt(EXTRA_EQUALIZER_BAND, -1)
                    val level = args.getInt(EXTRA_EQUALIZER_LEVEL, 0)
                    setEqualizerBand(band, level)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                COMMAND_USE_EQUALIZER_PRESET -> {
                    val preset = args.getInt(EXTRA_EQUALIZER_PRESET, -1)
                    useEqualizerPreset(preset)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                COMMAND_SET_BASS -> {
                    val strength = args.getInt(EXTRA_EFFECT_STRENGTH, 0).coerceIn(0, 1000)
                    ensureAudioEffects()?.second?.let {
                        if (it.strengthSupported) { it.setStrength(strength.toShort()); it.enabled = strength > 0 }
                    }
                    preferences.edit().putInt(PREFERENCE_BASS_STRENGTH, strength).apply()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                COMMAND_RESET_AUDIO_EFFECTS -> {
                    val resetEditor = preferences.edit()
                        .putBoolean(PREFERENCE_EQUALIZER_ENABLED, false)
                        .putInt(PREFERENCE_BASS_STRENGTH, 0)
                        .putInt(PREFERENCE_VIRTUALIZER_STRENGTH, 0)
                        .putInt(PREFERENCE_EQ_PRESET, -1)
                    preferences.all.keys
                        .filter { it.startsWith(PREFERENCE_EQ_LEVEL_PREFIX) }
                        .forEach(resetEditor::remove)
                    resetEditor.apply()
                    releaseAudioEffects()
                    ensureAudioEffects()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                COMMAND_GET_AUDIO_OUTPUT_INFO -> {
                    return Futures.immediateFuture(
                        SessionResult(SessionResult.RESULT_SUCCESS, Bundle().apply {
                            putString(EXTRA_AUDIO_OUTPUT_INFO_JSON, buildAudioOutputInfoJson())
                        })
                    )
                }

                COMMAND_SET_VIRTUALIZER -> {
                    val strength = args.getInt(EXTRA_EFFECT_STRENGTH, 0).coerceIn(0, 1000)
                    ensureAudioEffects()?.third?.let {
                        if (it.strengthSupported) { it.setStrength(strength.toShort()); it.enabled = strength > 0 }
                    }
                    preferences.edit().putInt(PREFERENCE_VIRTUALIZER_STRENGTH, strength).apply()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }

            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
        }

        @OptIn(UnstableApi::class)
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): com.google.common.util.concurrent.ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val queue = database.loadQueue()
            if (queue.isEmpty()) {
                return Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(
                        mutableListOf(),
                        C.INDEX_UNSET,
                        C.TIME_UNSET,
                    ),
                )
            }

            val state = database.loadPlaybackState()
            val items = queue.map(::storedQueueItemToMediaItem).toMutableList()
            val index = state.currentIndex.coerceIn(0, items.lastIndex)

            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(
                    items,
                    index,
                    state.positionMs.coerceAtLeast(0L),
                ),
            )
        }
    }

    private fun refreshAudioEffectsForRouteChange() {
        val wasEnabled = preferences.getBoolean(PREFERENCE_EQUALIZER_ENABLED, false)
        val bassStrength = preferences.getInt(PREFERENCE_BASS_STRENGTH, 0)
        val virtualizerStrength = preferences.getInt(PREFERENCE_VIRTUALIZER_STRENGTH, 0)
        releaseAudioEffects()
        if (player?.audioSessionId != activeAudioSessionId) {
            activeAudioSessionId = player?.audioSessionId ?: 0
        }
        if (wasEnabled || bassStrength > 0 || virtualizerStrength > 0) {
            ensureAudioEffects()
        }
    }

    private fun releaseAudioEffects() {
        try { equalizer?.release() } catch (_: Throwable) {}
        try { bassBoost?.release() } catch (_: Throwable) {}
        try { virtualizer?.release() } catch (_: Throwable) {}
        equalizer = null
        bassBoost = null
        virtualizer = null
    }

    private fun ensureAudioEffects(): Triple<Equalizer?, BassBoost?, Virtualizer?>? {
        val audioSessionId = player?.audioSessionId ?: 0
        if (audioSessionId == 0) return null

        return try {
            if (equalizer == null) {
                equalizer = Equalizer(0, audioSessionId).apply {
                    enabled = preferences.getBoolean(PREFERENCE_EQUALIZER_ENABLED, false)
                }
                restoreEqualizerLevels(equalizer!!)
            }
            if (bassBoost == null) {
                bassBoost = BassBoost(0, audioSessionId).apply {
                    if (strengthSupported) { val strength = preferences.getInt(PREFERENCE_BASS_STRENGTH, 0).coerceIn(0, 1000); setStrength(strength.toShort()); enabled = strength > 0 }
                }
            }
            if (virtualizer == null) {
                virtualizer = Virtualizer(0, audioSessionId).apply {
                    if (strengthSupported) { val strength = preferences.getInt(PREFERENCE_VIRTUALIZER_STRENGTH, 0).coerceIn(0, 1000); setStrength(strength.toShort()); enabled = strength > 0 }
                }
            }
            Triple(equalizer, bassBoost, virtualizer)
        } catch (_: Throwable) {
            releaseAudioEffects()
            null
        }
    }

    private fun setEqualizerBand(band: Int, level: Int) {
        val eq = ensureAudioEffects()?.first ?: return
        if (band !in 0 until eq.numberOfBands) return
        val range = eq.bandLevelRange
        val safeLevel = level.coerceIn(range[0].toInt(), range[1].toInt()).toShort()
        eq.setBandLevel(band.toShort(), safeLevel)
        preferences.edit().putInt(PREFERENCE_EQ_LEVEL_PREFIX + band, safeLevel.toInt()).putInt(PREFERENCE_EQ_PRESET, -1).apply()
    }

    private fun useEqualizerPreset(preset: Int) {
        val eq = ensureAudioEffects()?.first ?: return
        if (preset !in 0 until eq.numberOfPresets) return
        eq.usePreset(preset.toShort())
        preferences.edit().putInt(PREFERENCE_EQ_PRESET, preset).apply()
        for (band in 0 until eq.numberOfBands) {
            preferences.edit().putInt(PREFERENCE_EQ_LEVEL_PREFIX + band, eq.getBandLevel(band.toShort()).toInt()).apply()
        }
    }

    private fun restoreEqualizerLevels(eq: Equalizer) {
        val preset = preferences.getInt(PREFERENCE_EQ_PRESET, -1)
        if (preset in 0 until eq.numberOfPresets) {
            try { eq.usePreset(preset.toShort()) } catch (_: Throwable) {}
        }
        for (band in 0 until eq.numberOfBands) {
            if (preferences.contains(PREFERENCE_EQ_LEVEL_PREFIX + band)) {
                val range = eq.bandLevelRange
                val level = preferences.getInt(PREFERENCE_EQ_LEVEL_PREFIX + band, 0).coerceIn(range[0].toInt(), range[1].toInt())
                try { eq.setBandLevel(band.toShort(), level.toShort()) } catch (_: Throwable) {}
            }
        }
    }

    private fun buildAudioOutputInfoJson(): String {
        val json = JSONObject()
        val audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        val devices = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        } else emptyList()
        val names = JSONArray()
        devices.forEach { device ->
            names.put(JSONObject().apply {
                put("type", device.type)
                put("productName", device.productName?.toString() ?: "")
                put("address", device.address ?: "")
            })
        }
        json.put("devices", names)
        json.put("activeCount", devices.size)
        return json.toString()
    }

    private fun buildSpatializerInfoJson(): String {
        val json = JSONObject()
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) {
            json.put("available", false)
            json.put("enabled", false)
            json.put("supported", false)
            json.put("reason", "Spatializer requires Android 12 (API 31) or newer.")
            return json.toString()
        }
        return try {
            val spatializer = (getSystemService(AUDIO_SERVICE) as AudioManager).spatializer
            json.put("available", spatializer.isAvailable)
            json.put("enabled", spatializer.isEnabled)
            json.put("supported", spatializer.isAvailable)
            json.put("immersiveAudioLevel", spatializer.immersiveAudioLevel)
            json.put("canBeSpatialized", spatializer.isAvailable && spatializer.isEnabled)
            json.toString()
        } catch (error: Throwable) {
            json.put("available", false)
            json.put("enabled", false)
            json.put("supported", false)
            json.put("reason", error.message ?: "Spatializer unavailable")
            json.toString()
        }
    }

    private fun buildEqualizerInfoJson(): String {
        val result = JSONObject()
        try {
            val effects = ensureAudioEffects()
            val eq = effects?.first
            val bass = effects?.second
            val virtual = effects?.third
            if (eq == null) {
                result.put("available", false)
                return result.toString()
            }
            result.put("available", true)
            result.put("enabled", eq.enabled)
            result.put("minLevel", eq.bandLevelRange[0].toInt())
            result.put("maxLevel", eq.bandLevelRange[1].toInt())
            result.put("preset", preferences.getInt(PREFERENCE_EQ_PRESET, eq.currentPreset.toInt()))
            val bands = JSONArray()
            for (i in 0 until eq.numberOfBands) {
                bands.put(JSONObject().apply {
                    put("index", i)
                    put("centerHz", eq.getCenterFreq(i.toShort()) / 1000)
                    put("level", eq.getBandLevel(i.toShort()).toInt())
                })
            }
            result.put("bands", bands)
            val presets = JSONArray()
            for (i in 0 until eq.numberOfPresets) {
                presets.put(JSONObject().apply { put("index", i); put("name", eq.getPresetName(i.toShort())) })
            }
            result.put("presets", presets)
            result.put("bassSupported", bass?.strengthSupported == true)
            result.put("bassStrength", bass?.roundedStrength?.toInt() ?: 0)
            result.put("virtualizerSupported", virtual?.strengthSupported == true)
            result.put("virtualizerStrength", virtual?.roundedStrength?.toInt() ?: 0)
        } catch (_: Throwable) {
            result.put("available", false)
        }
        return result.toString()
    }

    private fun storedQueueItemToMediaItem(item: MusicDatabase.StoredQueueItem): MediaItem =
        MediaItem.Builder()
            .setMediaId(item.id)
            .setUri(item.uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(item.title)
                    .setArtist(item.artist)
                    .setAlbumTitle(item.album)
                    .apply {
                        if (item.artworkUri.isNotBlank()) {
                            setArtworkUri(Uri.parse(item.artworkUri))
                        }
                    }
                    .build(),
            )
            .build()

    @OptIn(UnstableApi::class)
    private fun restorePlayback() {
        val exoPlayer = player ?: return
        val queue = database.loadQueue()
        if (queue.isEmpty()) return

        restoring = true
        val items = queue.map(::storedQueueItemToMediaItem)
        val state = database.loadPlaybackState()
        val index = state.currentIndex.coerceIn(0, items.lastIndex)
        exoPlayer.setMediaItems(items, index, state.positionMs.coerceAtLeast(0L))
        exoPlayer.shuffleModeEnabled = state.shuffleEnabled
        exoPlayer.repeatMode = state.repeatMode
        exoPlayer.setPauseAtEndOfMediaItems(!preferences.getBoolean(PREFERENCE_GAPLESS_ENABLED, true))
        exoPlayer.prepare()
        restoring = false
    }

    private fun startPeriodicPersistence() {
        handler.removeCallbacks(persistenceRunnable)
        handler.post(persistenceRunnable)
    }

    private fun stopPeriodicPersistence() {
        handler.removeCallbacks(persistenceRunnable)
    }

    private fun persistState() {
        if (restoring) return
        val exoPlayer = player ?: return
        database.savePlaybackState(
            currentIndex = exoPlayer.currentMediaItemIndex,
            positionMs = exoPlayer.currentPosition,
            shuffleEnabled = exoPlayer.shuffleModeEnabled,
            repeatMode = exoPlayer.repeatMode,
        )
    }

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        if (player?.isPlaying != true) persistState()
        super.onTaskRemoved(rootIntent)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaSession

    override fun onDestroy() {
        persistState()
        handler.removeCallbacksAndMessages(SLEEP_TIMER_TOKEN)
        (getSystemService(AUDIO_SERVICE) as AudioManager).unregisterAudioDeviceCallback(audioDeviceCallback)
        releaseAudioEffects()
        player?.removeListener(playerListener)
        mediaSession?.release()
        mediaSession = null
        player?.release()
        player = null
        database.close()
        super.onDestroy()
    }

    companion object {
        const val ROOT_ID = "root"
        const val SONGS_ID = "songs"
        const val ALBUMS_ID = "albums"
        const val ARTISTS_ID = "artists"
        const val GENRES_ID = "genres"
        const val PLAYLISTS_ID = "playlists"
        const val FAVORITES_ID = "favorites"
        const val RECENT_ID = "recent"
        const val SONG_PREFIX = "song:"
        const val ALBUM_PREFIX = "album:"
        const val ARTIST_PREFIX = "artist:"
        const val GENRE_PREFIX = "genre:"
        const val PLAYLIST_PREFIX = "playlist:"
        const val COMMAND_SET_SLEEP_TIMER = "localmusic.SET_SLEEP_TIMER"
        const val COMMAND_CANCEL_SLEEP_TIMER = "localmusic.CANCEL_SLEEP_TIMER"
        const val COMMAND_GET_SLEEP_TIMER = "localmusic.GET_SLEEP_TIMER"
        const val COMMAND_SET_GAPLESS = "localmusic.SET_GAPLESS"
        const val COMMAND_GET_SPATIALIZER_INFO = "localmusic.GET_SPATIALIZER_INFO"
        const val COMMAND_GET_EQUALIZER_INFO = "localmusic.GET_EQUALIZER_INFO"
        const val COMMAND_SET_EQUALIZER = "localmusic.SET_EQUALIZER"
        const val COMMAND_SET_EQUALIZER_BAND = "localmusic.SET_EQUALIZER_BAND"
        const val COMMAND_USE_EQUALIZER_PRESET = "localmusic.USE_EQUALIZER_PRESET"
        const val COMMAND_SET_BASS = "localmusic.SET_BASS"
        const val COMMAND_SET_VIRTUALIZER = "localmusic.SET_VIRTUALIZER"
        const val COMMAND_RESET_AUDIO_EFFECTS = "localmusic.RESET_AUDIO_EFFECTS"
        const val COMMAND_GET_AUDIO_OUTPUT_INFO = "localmusic.GET_AUDIO_OUTPUT_INFO"
        const val EXTRA_SLEEP_TIMER_MS = "sleep_timer_ms"
        const val EXTRA_SLEEP_TIMER_REMAINING_MS = "sleep_timer_remaining_ms"
        const val EXTRA_GAPLESS_ENABLED = "gapless_enabled"
        const val EXTRA_EQUALIZER_ENABLED = "equalizer_enabled"
        const val EXTRA_SPATIALIZER_INFO_JSON = "spatializer_info_json"
        const val EXTRA_EQUALIZER_INFO_JSON = "equalizer_info_json"
        const val EXTRA_EQUALIZER_BAND = "equalizer_band"
        const val EXTRA_EQUALIZER_LEVEL = "equalizer_level"
        const val EXTRA_EQUALIZER_PRESET = "equalizer_preset"
        const val EXTRA_EFFECT_STRENGTH = "effect_strength"
        const val EXTRA_AUDIO_OUTPUT_INFO_JSON = "audio_output_info_json"
        const val PREFERENCES_NAME = "localmusic_playback_settings"
        const val PREFERENCE_GAPLESS_ENABLED = "gapless_enabled"
        const val PREFERENCE_EQUALIZER_ENABLED = "equalizer_enabled"
        const val PREFERENCE_BASS_STRENGTH = "bass_strength"
        const val PREFERENCE_VIRTUALIZER_STRENGTH = "virtualizer_strength"
        const val PREFERENCE_EQ_PRESET = "equalizer_preset"
        const val PREFERENCE_EQ_LEVEL_PREFIX = "equalizer_band_level_"
        private const val POSITION_PERSIST_INTERVAL_MS = 5_000L
        private val SLEEP_TIMER_TOKEN = Any()
    }
}
