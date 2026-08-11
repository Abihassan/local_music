import type {NativeAlbum, NativeArtist, NativePlaylist, NativeSong} from '../../specs/NativeMusic';

const normalize = (value: string) => value.trim().toLocaleLowerCase();

export function textScore(value: string, query: string, weights: [number, number, number] = [100, 90, 70]): number {
  const text = normalize(value);
  const q = normalize(query);
  if (!q || !text) return 0;
  if (text === q) return weights[0];
  if (text.startsWith(q)) return weights[1];
  if (text.includes(q)) return weights[2];
  return 0;
}

export function rankSongs(songs: NativeSong[], query: string): NativeSong[] {
  const q = normalize(query);
  if (!q) return [];
  return songs
    .map(song => ({
      song,
      score: Math.max(
        textScore(song.title, q, [100, 90, 70]),
        textScore(song.artist, q, [80, 70, 50]),
        textScore(song.album, q, [70, 60, 40]),
        textScore(song.folder, q, [30, 25, 15]),
      ),
    }))
    .filter(item => item.score > 0)
    .sort((a, b) => b.score - a.score || a.song.title.localeCompare(b.song.title))
    .map(item => item.song);
}

export function rankAlbums(albums: NativeAlbum[], query: string): NativeAlbum[] {
  const q = normalize(query);
  if (!q) return [];
  return albums
    .map(album => ({album, score: Math.max(textScore(album.title, q), textScore(album.artist, q, [80, 70, 50]))}))
    .filter(item => item.score > 0)
    .sort((a, b) => b.score - a.score || a.album.title.localeCompare(b.album.title))
    .map(item => item.album);
}

export function rankArtists(artists: NativeArtist[], query: string): NativeArtist[] {
  const q = normalize(query);
  if (!q) return [];
  return artists
    .map(artist => ({artist, score: textScore(artist.name, q)}))
    .filter(item => item.score > 0)
    .sort((a, b) => b.score - a.score || a.artist.name.localeCompare(b.artist.name))
    .map(item => item.artist);
}

export function rankNamedCollections(values: string[], query: string): string[] {
  const q = normalize(query);
  if (!q) return [];
  return values
    .map(value => ({value, score: textScore(value, q)}))
    .filter(item => item.score > 0)
    .sort((a, b) => b.score - a.score || a.value.localeCompare(b.value))
    .map(item => item.value);
}

export function rankPlaylists(playlists: NativePlaylist[], query: string): NativePlaylist[] {
  const q = normalize(query);
  if (!q) return [];
  return playlists
    .map(playlist => ({playlist, score: textScore(playlist.name, q)}))
    .filter(item => item.score > 0)
    .sort((a, b) => b.score - a.score || a.playlist.name.localeCompare(b.playlist.name))
    .map(item => item.playlist);
}

export function getNeverPlayedSongs(songs: NativeSong[], playedIds: ReadonlySet<string>): NativeSong[] {
  return songs
    .filter(song => !playedIds.has(song.id))
    .sort((a, b) => b.dateAdded - a.dateAdded || a.title.localeCompare(b.title));
}

export function getRecentlyAddedSongs(songs: NativeSong[]): NativeSong[] {
  return [...songs].sort((a, b) => b.dateAdded - a.dateAdded || a.title.localeCompare(b.title));
}
