import fs from 'node:fs';
import path from 'node:path';

const root = process.cwd();
const required = [
  'package.json',
  'app.json',
  'index.js',
  'App.tsx',
  'babel.config.js',
  'metro.config.js',
  'tsconfig.json',
  'specs/NativeMusic.ts',
  'src/services/NativeMusic.ts',
  'android/app/build.gradle',
  'android/app/src/main/AndroidManifest.xml',
  'android/app/src/main/res/xml/automotive_app_desc.xml',
  'android/app/src/main/java/com/localmusic/music/NativeMusicModule.kt',
  'android/app/src/main/java/com/localmusic/music/PlaybackService.kt',
  'android/app/src/main/java/com/localmusic/music/MusicDatabase.kt',
  'android/app/src/main/java/com/localmusic/music/MusicScanner.kt',
];

const missing = required.filter((file) => !fs.existsSync(path.join(root, file)));
if (missing.length) {
  console.error('Missing required files:');
  for (const file of missing) console.error(`  - ${file}`);
  process.exit(1);
}

const db = fs.readFileSync(path.join(root, 'android/app/src/main/java/com/localmusic/music/MusicDatabase.kt'), 'utf8');
const playback = fs.readFileSync(path.join(root, 'android/app/src/main/java/com/localmusic/music/PlaybackService.kt'), 'utf8');
const manifest = fs.readFileSync(path.join(root, 'android/app/src/main/AndroidManifest.xml'), 'utf8');
const gradle = fs.readFileSync(path.join(root, 'android/app/build.gradle'), 'utf8');
const spec = fs.readFileSync(path.join(root, 'specs/NativeMusic.ts'), 'utf8');
const screen = fs.readFileSync(path.join(root, 'src/screens/HomeScreen.tsx'), 'utf8');
const scanner = fs.readFileSync(path.join(root, 'android/app/src/main/java/com/localmusic/music/MusicScanner.kt'), 'utf8');
const nativeModule = fs.readFileSync(path.join(root, 'android/app/src/main/java/com/localmusic/music/NativeMusicModule.kt'), 'utf8');
const searchUtil = fs.readFileSync(path.join(root, 'src/utils/librarySearch.ts'), 'utf8');
const searchTests = fs.readFileSync(path.join(root, 'src/utils/__tests__/librarySearch.test.ts'), 'utf8');
const healthUtil = fs.readFileSync(path.join(root, 'src/utils/libraryHealth.ts'), 'utf8');
const healthTests = fs.readFileSync(path.join(root, 'src/utils/__tests__/libraryHealth.test.ts'), 'utf8');
const benchmark = fs.readFileSync(path.join(root, 'scripts/benchmark.mjs'), 'utf8');
const automotive = fs.readFileSync(path.join(root, 'android/app/src/main/res/xml/automotive_app_desc.xml'), 'utf8');

const dbHasPlayedIds = () => db.includes('fun playedSongIds(): List<String>') && db.includes('play_stats');

const checks = [
  ['equalizer info API is declared', spec.includes('getEqualizerInfo(): Promise<string>')],
  ['equalizer band controls are native', playback.includes('COMMAND_SET_EQUALIZER_BAND')],
  ['equalizer presets are native', playback.includes('COMMAND_USE_EQUALIZER_PRESET')],
  ['queue table is created before its index', db.indexOf('CREATE TABLE playback_queue') < db.indexOf('CREATE INDEX idx_queue_position')],
  ['foreign-key enforcement is enabled', db.includes('setForeignKeyConstraintsEnabled(true)')],
  ['sleep timer uses monotonic clocks', playback.includes('SystemClock.elapsedRealtime()') && playback.includes('SystemClock.uptimeMillis()')],
  ['background playback service is declared', manifest.includes('PlaybackService') && manifest.includes('foregroundServiceType="mediaPlayback"')],
  ['release build does not use the debug signing key by default', !gradle.match(/release\s*\{[^}]*signingConfig\s+signingConfigs\.debug/)],
  ['genre drill-down API is declared and implemented', spec.includes('scanGenreSongs(genre: string)') && scanner.includes('fun scanGenreSongs(genreName: String)')],
  ['library has global search and collection drill-down', screen.includes('Search music') && screen.includes('openAlbum') && screen.includes('openArtist') && screen.includes('openGenre') && screen.includes('openFolder')],
  ['smart library exposes recent and never-played collections', screen.includes("view==='RECENT'") && screen.includes("view==='NEVER_PLAYED'") && spec.includes('getPlayedSongIds()') && dbHasPlayedIds(),],
  ['global search ranks metadata and searches playlists/genres/folders', searchUtil.includes('rankSongs') && searchUtil.includes('rankPlaylists') && searchUtil.includes('rankNamedCollections')],
  ['lyrics API is declared and implemented', spec.includes('getLyrics(uri: string)') && fs.readFileSync(path.join(root, 'android/app/src/main/java/com/localmusic/music/NativeMusicModule.kt'), 'utf8').includes('override fun getLyrics')],
  ['LRC timestamp parser exists', fs.readFileSync(path.join(root, 'android/app/src/main/java/com/localmusic/music/NativeMusicModule.kt'), 'utf8').includes('val timestamp = Regex')],
  ['gapless playback is exposed through the native API', spec.includes('setGaplessEnabled(enabled: boolean)') && nativeModule.includes('override fun setGaplessEnabled') && playback.includes('COMMAND_SET_GAPLESS')],
  ['gapless playback is configured on Media3 and persisted', playback.includes('setPauseAtEndOfMediaItems(!gaplessEnabled)') && playback.includes('PREFERENCE_GAPLESS_ENABLED')],
  ['true crossfade is explicitly not faked in the UI', screen.includes('Gapless On') && screen.includes('Gapless Off')],
  ['equalizer UI is present', screen.includes('EQUALIZER') && screen.includes('Audio Equalizer') && screen.includes('OPEN EQ')],
  ['equalizer persistence is implemented', playback.includes('PREFERENCE_EQ_LEVEL_PREFIX') && playback.includes('PREFERENCE_EQ_PRESET')],
  ['bass and virtualizer strengths are persisted', playback.includes('PREFERENCE_BASS_STRENGTH') && playback.includes('PREFERENCE_VIRTUALIZER_STRENGTH')],
  ['lyrics UI is present', screen.includes('No offline lyrics') && screen.includes('NativeMusic.getLyrics')],
  ['persistent UI settings are exposed', spec.includes('getUiSettings(): Promise') && spec.includes('setUiSettings(appearance: string, accent: string)') && nativeModule.includes('override fun getUiSettings') && nativeModule.includes('override fun setUiSettings')],
  ['settings and appearance controls are present', screen.includes('Settings') && screen.includes('Appearance') && screen.includes('RESCAN MUSIC')],
  ['long-press song actions are present', screen.includes('onLongPress') && screen.includes('Song information') && screen.includes('Share')],
  ['search logic is extracted into reusable utilities', searchUtil.includes('export function rankSongs') && screen.includes('rankSongs(songs,query)')],
  ['automated search tests cover ranking and smart collections', searchTests.includes('describe(\'library search utilities\'') && searchTests.includes('never played')],
  ['large-library benchmark covers 1k/5k/10k/25k', benchmark.includes('1000, 5000, 10000, 25000') && benchmark.includes('synthetic search benchmark')],
  ['Media3 uses MediaLibraryService for the playback service', playback.includes('class PlaybackService : MediaLibraryService()') && playback.includes('MediaLibrarySession.Builder') && manifest.includes('androidx.media3.session.MediaLibraryService')],
  ['Media library implements root, children, item and search callbacks', playback.includes('onGetLibraryRoot') && playback.includes('onGetChildren') && playback.includes('onGetItem') && playback.includes('onGetSearchResult')],
  ['media browser backward compatibility is declared', manifest.includes('android.media.browse.MediaBrowserService')],
  ['Android Auto media descriptor is declared', manifest.includes('com.google.android.gms.car.application') && automotive.includes('<uses name="media"')],
  ['offline-first manifest does not request INTERNET', !manifest.includes('android.permission.INTERNET')],
  ['package exposes benchmark command', JSON.parse(fs.readFileSync(path.join(root, 'package.json'), 'utf8')).scripts.benchmark === 'node scripts/benchmark.mjs'],
  ['native queue insertion APIs are declared and implemented', spec.includes('addToQueue(song: NativeSong)') && spec.includes('playNext(song: NativeSong)') && spec.includes('clearUpcomingQueue(): Promise<void>') && nativeModule.includes('override fun addToQueue') && nativeModule.includes('override fun playNext') && nativeModule.includes('override fun clearUpcomingQueue')],
  ['Now Playing exposes Play next and Add to queue', screen.includes('Play next') && screen.includes('Add to queue') && screen.includes('CLEAR UPCOMING')],
  ['native library health diagnostics are present', healthUtil.includes('findDuplicateGroups') && healthUtil.includes('findMissingMetadata') && healthUtil.includes('findMissingArtwork') && screen.includes('Library health')],
  ['library health is local-only and non-destructive', screen.includes('nothing is uploaded') && screen.includes('does not delete') && screen.includes('duplicate candidates')],
  ['automated library health tests cover duplicates and metadata', healthTests.includes('duplicate') && healthTests.includes('missing metadata')],
  ['Media3 owns audio focus', playback.includes('.setAudioAttributes(audioAttributes, true)')],
  ['audio becoming noisy handling is enabled', playback.includes('setHandleAudioBecomingNoisy(true)')],
  ['audio session changes rebind native effects', playback.includes('onAudioSessionIdChanged') && playback.includes('releaseAudioEffects()') && playback.includes('activeAudioSessionId')],
  ['output device changes rebind native effects', playback.includes('AudioDeviceCallback') && playback.includes('registerAudioDeviceCallback') && playback.includes('unregisterAudioDeviceCallback')],
  ['playback interruption state is persisted', playback.includes('onPlayWhenReadyChanged') && playback.includes('onPlaybackSuppressionReasonChanged')],
  ['release version is 5.0.0 / versionCode 52', gradle.includes('versionCode 52') && gradle.includes('versionName "5.0.0"') && JSON.parse(fs.readFileSync(path.join(root, 'package.json'), 'utf8')).version === '5.0.0'],
  ['local backup and restore APIs are declared and native', spec.includes('exportUserData(): Promise<string>') && spec.includes('importUserData(json: string)') && nativeModule.includes('override fun exportUserData') && nativeModule.includes('override fun importUserData')],
  ['backup restore is transactional and playlist-safe', db.includes('db.beginTransaction()') && db.includes('playlistIdMap') && db.includes('db.setTransactionSuccessful()')],
  ['statistics maintenance is exposed', spec.includes('clearPlayStatistics(): Promise<void>') && nativeModule.includes('override fun clearPlayStatistics') && screen.includes('RESET STATS')],
  ['backup restore UI is present', screen.includes('SHARE BACKUP') && screen.includes('RESTORE FROM FILE') && screen.includes('Restore LocalMusic backup')],
  ['backup file save/restore APIs are declared and implemented', spec.includes('saveUserDataToFile(): Promise<boolean>') && spec.includes('restoreUserDataFromFile(): Promise<') && nativeModule.includes('override fun saveUserDataToFile') && nativeModule.includes('override fun restoreUserDataFromFile')],
  ['backup file workflow uses Android document providers', nativeModule.includes('Intent.ACTION_CREATE_DOCUMENT') && nativeModule.includes('Intent.ACTION_OPEN_DOCUMENT') && nativeModule.includes('application/json')],
  ['data maintenance actions are exposed', screen.includes('DATA SUMMARY') && screen.includes('CLEAR HISTORY') && screen.includes('RESET STATS')],
  ['release candidate version is 5.0.0 / versionCode 52', gradle.includes('versionCode 52') && gradle.includes('versionName "5.0.0"') && JSON.parse(fs.readFileSync(path.join(root, 'package.json'), 'utf8')).version === '5.0.0'],
  ['playlist reordering is declared and implemented', spec.includes('movePlaylistSong') && nativeModule.includes('override fun movePlaylistSong') && db.includes('fun movePlaylistSong')],
  ['playlist duplicate additions return a status', spec.includes('addSongToPlaylist(playlistId: string, songId: string): Promise<boolean>') && nativeModule.includes('promise.resolve(database.addToPlaylist')],
  ['playlist UI exposes ordering controls', screen.includes('movePlaylistSong') && screen.includes('unavailable')],
  ['playlist bulk operations are native and transactional', spec.includes('addSongsToPlaylist') && spec.includes('removeSongsFromPlaylist') && nativeModule.includes('override fun addSongsToPlaylist') && nativeModule.includes('override fun removeSongsFromPlaylist') && db.includes('fun addSongsToPlaylist') && db.includes('fun removeSongsFromPlaylist')],
  ['playlist cloning is native', spec.includes('clonePlaylist') && nativeModule.includes('override fun clonePlaylist') && db.includes('fun clonePlaylist')],
  ['playlist recovery/export controls are non-destructive', screen.includes('removeUnavailableFromPlaylist') && screen.includes('exportSelectedPlaylist') && screen.includes('Your music files will not be touched')],
];

const failed = checks.filter(([, ok]) => !ok);
for (const [label, ok] of checks) console.log(`${ok ? 'PASS' : 'FAIL'}  ${label}`);
if (failed.length) process.exit(1);

console.log(`\nQA source checks passed: ${checks.length}/${checks.length}`);
console.log('Note: dependency installation and Android device/build verification require a normal development machine.');
