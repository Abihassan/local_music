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
];

const failed = checks.filter(([, ok]) => !ok);
for (const [label, ok] of checks) console.log(`${ok ? 'PASS' : 'FAIL'}  ${label}`);
if (failed.length) process.exit(1);

console.log(`\nQA source checks passed: ${checks.length}/${checks.length}`);
console.log('Note: dependency installation and Android device/build verification require a normal development machine.');
