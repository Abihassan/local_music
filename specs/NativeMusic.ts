import type {TurboModule} from 'react-native';
import {TurboModuleRegistry} from 'react-native';

export type NativeSong = {
  id: string;
  title: string;
  artist: string;
  album: string;
  duration: number;
  uri: string;
  albumId: string;
  artworkUri: string;
  year: number;
  trackNumber: number;
  discNumber: number;
  dateAdded: number;
  size: number;
  folder: string;
};

export type NativeAlbum = {
  id: string;
  title: string;
  artist: string;
  songCount: number;
  artworkUri: string;
};

export type NativeArtist = {
  id: string;
  name: string;
  songCount: number;
  albumCount: number;
};

export type RepeatMode = 'OFF' | 'ONE' | 'ALL';

export type NativePlaylist = {
  id: string;
  name: string;
  songCount: number;
};

export type NativeRankedSong = {
  id: string;
  title: string;
  artist: string;
  album: string;
  uri: string;
  artworkUri: string;
  playCount: number;
};

export type NativeLyricsLine = {
  timeMs: number;
  text: string;
};

export type NativeLyrics = {
  source: 'LRC' | 'TEXT';
  title: string;
  artist: string;
  album: string;
  offsetMs: number;
  lines: NativeLyricsLine[];
};

export type NativeHistoryItem = {
  id: string;
  title: string;
  artist: string;
  album: string;
  uri: string;
  artworkUri: string;
  playedAt: number;
};

export interface Spec extends TurboModule {
  scanMusic(): Promise<NativeSong[]>;
  scanLibrary(): Promise<{
    songs: NativeSong[];
    albums: NativeAlbum[];
    artists: NativeArtist[];
    genres: string[];
    folders: string[];
    updatedAt: number;
  }>;
  cancelLibraryScan(): Promise<boolean>;
  getLibrarySyncState(): Promise<{
    state: 'NEVER' | 'RUNNING' | 'SUCCESS' | 'ERROR' | 'CANCELLED';
    startedAt: number;
    completedAt: number;
    lastError: string;
    generation: number;
    stage: string;
    processed: number;
    total: number;
    progress: number;
    pendingChanges: boolean;
    syncMode: 'FULL' | 'INCREMENTAL';
    addedCount: number;
    updatedCount: number;
    removedCount: number;
    durationMs: number;
  }>;
  getCachedLibrary(): Promise<{
    songs: NativeSong[];
    albums: NativeAlbum[];
    artists: NativeArtist[];
    genres: string[];
    folders: string[];
    updatedAt: number;
  } | null>;
  scanAlbums(): Promise<NativeAlbum[]>;
  scanArtists(): Promise<NativeArtist[]>;
  scanGenres(): Promise<string[]>;
  scanFolders(): Promise<string[]>;
  scanGenreSongs(genre: string): Promise<NativeSong[]>;
  getLyrics(uri: string): Promise<NativeLyrics | null>;
  getMostPlayed(limit: number): Promise<NativeRankedSong[]>;
  getPlayedSongIds(): Promise<string[]>;

  setQueue(songs: NativeSong[]): Promise<void>;
  addToQueue(song: NativeSong): Promise<void>;
  playNext(song: NativeSong): Promise<void>;
  clearUpcomingQueue(): Promise<void>;
  getQueue(): Promise<NativeSong[]>;
  moveQueueItem(fromIndex: number, toIndex: number): Promise<void>;
  removeQueueItem(index: number): Promise<void>;
  clearQueue(): Promise<void>;

  playSong(
    uri: string,
    title: string,
    artist: string,
    album: string,
  ): Promise<void>;

  pause(): void;
  resume(): void;
  togglePlayPause(): void;
  skipNext(): void;
  skipPrevious(): void;
  seekTo(positionMs: number): void;
  setShuffleEnabled(enabled: boolean): void;
  setRepeatMode(mode: RepeatMode): void;

  isPlaying(): Promise<boolean>;
  getCurrentPosition(): Promise<number>;
  getDuration(): Promise<number>;
  getCurrentIndex(): Promise<number>;
  isShuffleEnabled(): Promise<boolean>;
  getRepeatMode(): Promise<string>;
  setGaplessEnabled(enabled: boolean): void;
  getGaplessEnabled(): Promise<boolean>;

  isFavorite(songId: string): Promise<boolean>;
  setFavorite(
    songId: string,
    title: string,
    artist: string,
    album: string,
    uri: string,
    artworkUri: string,
    favorite: boolean,
  ): Promise<void>;
  getFavoriteIds(): Promise<string[]>;

  getHistory(limit: number): Promise<NativeHistoryItem[]>;
  clearHistory(): Promise<void>;
  clearPlayStatistics(): Promise<void>;
  getDataSummary(): Promise<{favorites: number; history: number; playStats: number; playlists: number; playlistSongs: number; queue: number}>;
  exportUserData(): Promise<string>;
  saveUserDataToFile(): Promise<boolean>;
  importUserData(json: string): Promise<{favorites: number; history: number; playStats: number; playlists: number; playlistSongs: number; queue: number}>;
  restoreUserDataFromFile(): Promise<{favorites: number; history: number; playStats: number; playlists: number; playlistSongs: number; queue: number}>;

  createPlaylist(name: string): Promise<string>;
  renamePlaylist(playlistId: string, name: string): Promise<void>;
  getPlaylists(): Promise<NativePlaylist[]>;
  addSongToPlaylist(playlistId: string, songId: string): Promise<boolean>;
  addSongsToPlaylist(playlistId: string, songIds: string[]): Promise<number>;
  clonePlaylist(playlistId: string, newName: string): Promise<string>;
  removeSongsFromPlaylist(playlistId: string, songIds: string[]): Promise<number>;
  removeSongFromPlaylist(playlistId: string, songId: string): Promise<void>;
  movePlaylistSong(playlistId: string, fromIndex: number, toIndex: number): Promise<void>;
  getPlaylistSongIds(playlistId: string): Promise<string[]>;
  deletePlaylist(playlistId: string): Promise<void>;

  setPlaybackSpeed(speed: number): void;
  getPlaybackSpeed(): Promise<number>;
  setSleepTimer(minutes: number): void;
  cancelSleepTimer(): void;
  getSleepTimerRemaining(): Promise<number>;
  getEqualizerInfo(): Promise<string>;
  setEqualizerEnabled(enabled: boolean): void;
  setEqualizerBand(band: number, level: number): void;
  useEqualizerPreset(preset: number): void;
  setBassBoost(strength: number): void;
  setVirtualizer(strength: number): void;
  resetAudioEffects(): void;
  getAudioOutputInfo(): Promise<string>;
  getSpatializerInfo(): Promise<string>;
  getUiSettings(): Promise<{appearance: string; accent: string}>;
  setUiSettings(appearance: string, accent: string): void;
}

export default TurboModuleRegistry.getEnforcing<Spec>('NativeMusic');
