import {DeviceEventEmitter} from 'react-native';
import NativeMusic from '../../specs/NativeMusic';

export type PlaybackSnapshot = {
  isPlaying: boolean;
  playbackState: number;
  currentIndex: number;
  position: number;
  duration: number;
  bufferedPosition: number;
  shuffleEnabled: boolean;
  repeatMode: 'OFF' | 'ONE' | 'ALL';
  queueCount: number;
  currentMediaId: string;
  currentTitle: string;
  currentArtist: string;
  currentAlbum: string;
  currentArtworkUri: string;
};

export const PLAYBACK_STATE_EVENT = 'NativeMusicPlaybackStateChanged';
export const LIBRARY_CHANGED_EVENT = 'NativeMusicLibraryChanged';
export const LIBRARY_SYNC_EVENT = 'NativeMusicLibrarySyncStateChanged';

export type LibrarySyncSnapshot = {
  state: 'NEVER' | 'RUNNING' | 'SUCCESS' | 'ERROR' | 'CANCELLED';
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
  lastError: string;
};

export function subscribeToLibraryChanges(listener: () => void) {
  return DeviceEventEmitter.addListener(LIBRARY_CHANGED_EVENT, listener);
}

export function subscribeToLibrarySyncState(listener: () => void) {
  return DeviceEventEmitter.addListener(LIBRARY_SYNC_EVENT, listener);
}

export function subscribeToPlaybackState(
  listener: (state: PlaybackSnapshot) => void,
) {
  return DeviceEventEmitter.addListener(
    PLAYBACK_STATE_EVENT,
    listener,
  );
}

export async function toggleFavorite(song: {
  id: string;
  title: string;
  artist: string;
  album: string;
  uri: string;
  artworkUri: string;
}) {
  const favorite = !(await NativeMusic.isFavorite(song.id));
  await NativeMusic.setFavorite(
    song.id,
    song.title,
    song.artist,
    song.album,
    song.uri,
    song.artworkUri,
    favorite,
  );
  return favorite;
}

export default NativeMusic;
