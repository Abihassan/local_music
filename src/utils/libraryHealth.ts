import type {NativeSong} from '../../specs/NativeMusic';

export type DuplicateGroup = {
  key: string;
  songs: NativeSong[];
  reason: 'TITLE_ARTIST_DURATION' | 'URI';
};

const normalize = (value: string) => value.trim().toLocaleLowerCase().replace(/\s+/g, ' ');

export function findDuplicateGroups(songs: NativeSong[]): DuplicateGroup[] {
  const groups = new Map<string, NativeSong[]>();
  for (const song of songs) {
    const duration = Math.round(Math.max(0, song.duration) / 1000);
    const key = `${normalize(song.title)}|${normalize(song.artist)}|${duration}`;
    const bucket = groups.get(key) ?? [];
    bucket.push(song);
    groups.set(key, bucket);
  }

  return [...groups.entries()]
    .filter(([, items]) => items.length > 1)
    .map(([key, items]) => ({key, songs: items, reason: 'TITLE_ARTIST_DURATION'}));
}

export function findMissingMetadata(songs: NativeSong[]) {
  return songs.filter(song =>
    !song.title.trim() ||
    !song.artist.trim() ||
    !song.album.trim() ||
    song.title === 'Unknown title' ||
    song.artist === 'Unknown artist' ||
    song.album === 'Unknown album',
  );
}

export function findMissingArtwork(songs: NativeSong[]) {
  return songs.filter(song => !song.artworkUri.trim());
}

export function getLibraryHealth(songs: NativeSong[]) {
  const duplicates = findDuplicateGroups(songs);
  const duplicateSongs = new Set(duplicates.flatMap(group => group.songs.map(song => song.id)));
  return {
    totalSongs: songs.length,
    totalDuration: songs.reduce((sum, song) => sum + Math.max(0, song.duration), 0),
    totalBytes: songs.reduce((sum, song) => sum + Math.max(0, song.size), 0),
    duplicateGroups: duplicates.length,
    duplicateSongs: duplicateSongs.size,
    missingMetadata: findMissingMetadata(songs).length,
    missingArtwork: findMissingArtwork(songs).length,
  };
}
