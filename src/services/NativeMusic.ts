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
};

export const PLAYBACK_STATE_EVENT = 'NativeMusicPlaybackStateChanged';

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
