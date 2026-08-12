import {findDuplicateGroups, findMissingArtwork, findMissingMetadata, getLibraryHealth} from '../libraryHealth';
import type {NativeSong} from '../../../specs/NativeMusic';

const song = (overrides: Partial<NativeSong> = {}): NativeSong => ({
  id: '1', title: 'Song', artist: 'Artist', album: 'Album', duration: 180000,
  uri: 'content://1', albumId: 'a', artworkUri: 'content://art', year: 2026,
  trackNumber: 1, discNumber: 1, dateAdded: 1, size: 1024, folder: '/Music', ...overrides,
});

describe('library health utilities', () => {
  test('detects conservative duplicate candidates', () => {
    const groups = findDuplicateGroups([song(), song({id: '2', uri: 'content://2'})]);
    expect(groups).toHaveLength(1);
    expect(groups[0].songs).toHaveLength(2);
  });

  test('does not mark different duration tracks as duplicates', () => {
    expect(findDuplicateGroups([song(), song({id: '2', duration: 181000})])).toHaveLength(0);
  });

  test('detects missing metadata and artwork', () => {
    const broken = song({title: 'Unknown title', artworkUri: ''});
    expect(findMissingMetadata([broken])).toHaveLength(1);
    expect(findMissingArtwork([broken])).toHaveLength(1);
  });

  test('returns aggregate library health metrics', () => {
    const health = getLibraryHealth([song(), song({id: '2'})]);
    expect(health.totalSongs).toBe(2);
    expect(health.totalBytes).toBe(2048);
    expect(health.duplicateGroups).toBe(1);
    expect(health.duplicateSongs).toBe(2);
  });
});
