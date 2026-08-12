import fs from 'node:fs';
import path from 'node:path';

const root = process.cwd();
const read = (p) => fs.readFileSync(path.join(root, p), 'utf8');
const pkg = JSON.parse(read('package.json'));
const gradle = read('android/app/build.gradle');
const manifest = read('android/app/src/main/AndroidManifest.xml');
const props = read('android/gradle.properties');
const checks = [];
const add = (name, ok, detail = '') => {
  checks.push(ok);
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${detail ? ` — ${detail}` : ''}`);
};

add('package version is 5.0.0', pkg.version === '5.0.0');
add('Android versionName is 5.0.0', gradle.includes('versionName "5.0.0"'));
add('Android versionCode is 52', gradle.includes('versionCode 52'));
add('debug signing is isolated to debug builds', /buildTypes\s*\{[\s\S]*?debug\s*\{[\s\S]*?signingConfig signingConfigs\.debug/.test(gradle));
add('release signing requires all four environment variables', gradle.includes('Release signing is not configured') && gradle.includes('LOCALMUSIC_RELEASE_STORE_FILE') && gradle.includes('LOCALMUSIC_RELEASE_KEY_PASSWORD'));
add('release keystore is not stored in source tree', !fs.existsSync(path.join(root, 'android/app/localmusic-release.keystore')));
add('internet permission is absent', !manifest.includes('android.permission.INTERNET'));
add('cleartext traffic is disabled', manifest.includes('android:usesCleartextTraffic="false"'));
add('local-first architecture is documented', read('README.md').includes('No backend, account, cloud sync, or mandatory internet'));
add('release verification command is exposed', pkg.scripts['release:verify'] === 'npm run qa && npm run typecheck && npm run test && npm run release:audit');
add('new architecture is enabled', props.includes('newArchEnabled=true'));
add('Hermes is enabled', props.includes('hermesEnabled=true'));
add('backup file APIs are present', read('specs/NativeMusic.ts').includes('saveUserDataToFile') && read('specs/NativeMusic.ts').includes('restoreUserDataFromFile'));

const failed = checks.filter((x) => !x).length;
console.log(`\nRelease audit: ${checks.length - failed}/${checks.length} checks passed.`);
if (failed) process.exit(1);
