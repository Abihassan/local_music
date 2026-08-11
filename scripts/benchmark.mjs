import {performance} from 'node:perf_hooks';

const sizes = [1000, 5000, 10000, 25000];
const makeSongs = size => Array.from({length: size}, (_, i) => ({
  id: String(i),
  title: i % 37 === 0 ? `Rock Song ${i}` : `Song ${i}`,
  artist: i % 101 === 0 ? 'Rock Artist' : `Artist ${i % 500}`,
  album: `Album ${i % 300}`,
  folder: `/Music/${i % 50}`,
}));

function rank(songs, query) {
  const q = query.toLowerCase();
  return songs.map(song => {
    const score = value => {
      const text = value.toLowerCase();
      if (text === q) return 100;
      if (text.startsWith(q)) return 90;
      if (text.includes(q)) return 70;
      return 0;
    };
    return {song, score: Math.max(score(song.title), score(song.artist), score(song.album), score(song.folder))};
  }).filter(x => x.score > 0).sort((a, b) => b.score - a.score);
}

console.log('LocalMusic Phase 22 synthetic search benchmark');
for (const size of sizes) {
  const songs = makeSongs(size);
  const start = performance.now();
  const result = rank(songs, 'rock');
  const elapsed = performance.now() - start;
  console.log(`${String(size).padStart(6)} songs: ${elapsed.toFixed(2).padStart(8)} ms, ${result.length} matches`);
}
console.log('\nThis benchmark measures the algorithmic search path only. Real MediaStore scan, startup, UI frame timing, memory, and playback performance must be measured on physical Android devices.');
