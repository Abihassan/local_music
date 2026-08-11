import type {NativeAlbum, NativeArtist, NativePlaylist, NativeSong} from '../../../specs/NativeMusic';
import {getNeverPlayedSongs, getRecentlyAddedSongs, rankAlbums, rankArtists, rankNamedCollections, rankPlaylists, rankSongs, textScore} from '../librarySearch';

const song = (id: string, title: string, artist = 'Artist', album = 'Album', dateAdded = 1): NativeSong => ({
  id, title, artist, album, duration: 100, uri: `content://${id}`, artworkUri: '', folder: '/Music', dateAdded,
});

const album = (title: string, artist: string): NativeAlbum => ({title, artist, artworkUri: '', songCount: 1});
const artist = (name: string): NativeArtist => ({name, songCount: 1, albumCount: 1});
const playlist = (id: number, name: string): NativePlaylist => ({id, name, songCount: 1});

describe('library search utilities', () => {
  test('exact match outranks prefix and contains', () => {
    expect(textScore('Rock', 'rock')).toBeGreaterThan(textScore('Rockstar', 'rock'));
    expect(textScore('Rockstar', 'rock')).toBeGreaterThan(textScore('Hard Rock', 'rock'));
  });

  test('song ranking prioritizes title matches over weaker folder matches', () => {
    const result = rankSongs([
      song('1', 'The Rock Song'),
      song('2', 'Unrelated', 'Artist', 'Album', 2),
    ], 'rock');
    expect(result[0].id).toBe('1');
  });

  test('album and artist ranking is deterministic', () => {
    expect(rankAlbums([album('Meteora', 'Linkin Park'), album('Hybrid Theory', 'Linkin Park')], 'linkin').map(x => x.title))
      .toEqual(['Hybrid Theory', 'Meteora']);
    expect(rankArtists([artist('ABBA'), artist('Adele')], 'ad').map(x => x.name)).toEqual(['Adele']);
  });

  test('named collections and playlists use the same ranking rules', () => {
    expect(rankNamedCollections(['Rock', 'Hard Rock', 'Jazz'], 'rock')).toEqual(['Rock', 'Hard Rock']);
    expect(rankPlaylists([playlist(1, 'Rock Mix'), playlist(2, 'Favorites')], 'rock').map(x => x.name)).toEqual(['Rock Mix']);
  });

  test('recent songs sort newest first', () => {
    expect(getRecentlyAddedSongs([song('1', 'A', 'A', 'A', 10), song('2', 'B', 'B', 'B', 30)]).map(x => x.id))
      .toEqual(['2', '1']);
  });

  test('never played excludes only recorded ids', () => {
    const songs = [song('1', 'A'), song('2', 'B'), song('3', 'C')];
    expect(getNeverPlayedSongs(songs, new Set(['2'])).map(x => x.id)).toEqual(['3', '1']);
  });

  test('empty query returns no search results', () => {
    expect(rankSongs([song('1', 'Song')], '')).toEqual([]);
    expect(rankNamedCollections(['Rock'], '   ')).toEqual([]);
  });
});
