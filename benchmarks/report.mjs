// Recalculate the published figures from recorded counters. No hardware probing.
import { readFile } from 'node:fs/promises';
import assert from 'node:assert/strict';

const results = JSON.parse(await readFile(new URL('./m5-max.json', import.meta.url), 'utf8'));
function summarize(runs) {
  const sum = key => runs.reduce((n, run) => {
    assert.ok(Number.isSafeInteger(run[key]) && run[key] >= 0, 'Invalid ' + key);
    return n + run[key];
  }, 0);
  const frames = sum('frames');
  const energy = sum('processEnergyNanojoules') / 1e6 / frames;
  assert.ok(frames > 0 && energy > 0 && Number.isFinite(energy));
  return {
    frames, dropped: sum('dropped'),
    'mJ/frame': energy, 'frames/J': 1000 / energy,
    'GPU ms/frame': sum('gpuTimeNs') / 1e6 / frames,
    'textures MiB': sum('trackedTextureBytes') / runs.length / 2 ** 20,
  };
}

console.log('Recorded Chrome process estimates on ' + results.hardware + ' · ' + results.browser);
for (const { width, height, runs } of results.scenarios) {
  const rows = ['previous', 'optimized'].map(name => summarize(runs.filter(run => run.variant === name)));
  console.log('\n' + width + ' × ' + height);
  console.log('Metric            Previous   Optimized    Change');
  for (const name of Object.keys(rows[0])) {
    const [a, b] = rows.map(row => row[name]);
    const percent = a && !['frames', 'dropped'].includes(name) ? ((b / a - 1) * 100).toFixed(1) + '%' : '';
    const digits = ['frames', 'dropped'].includes(name) ? 0 : 3;
    console.log(name.padEnd(16) + a.toFixed(digits).padStart(10) + b.toFixed(digits).padStart(12) + percent.padStart(10));
  }
}
