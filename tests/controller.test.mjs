import test from 'node:test';
import assert from 'node:assert/strict';
import { getEventListeners } from 'node:events';
import { createEnhancer, getCapabilities } from '../src/index.js';

function fixture() {
  const video = Object.assign(new EventTarget(), {
    localName: 'video', parentElement: {}, readyState: 0, videoWidth: 1920, videoHeight: 1080,
    currentTime: 64, paused: false, seeking: false,
  });
  return video;
}
const flush = () => new Promise(resolve => queueMicrotask(resolve));
const listened = ['emptied', 'loadstart', 'error', 'loadeddata', 'canplay', 'playing', 'seeked'];

test('importing the module without a browser does not touch a device', () => {
  assert.deepEqual(getCapabilities(), { upscale: false, hdr: false });
});

test('validation rejects malformed options before reserving the element', () => {
  const video = fixture();
  assert.throws(() => createEnhancer(null), TypeError);
  assert.throws(() => createEnhancer({ localName: 'video' }), TypeError);
  for (const mode of ['auto', 'constructor', ['fast'], null]) {
    assert.throws(() => createEnhancer(video, { mode }), RangeError);
  }
  for (const hdrStrength of [NaN, Infinity, '1', -1, 101]) {
    assert.throws(() => createEnhancer(video, { hdrStrength }), RangeError);
  }
  for (const key of ['onError', 'onChange', 'getStreamRange']) {
    assert.throws(() => createEnhancer(video, { [key]: 1 }), TypeError);
  }
  const player = createEnhancer(video, { mode: 'off' });
  assert.throws(() => player.setMode('low'), RangeError);
  assert.throws(() => player.setHdrStrength(null), RangeError);
  assert.ok(Object.isFrozen(player.status));
  player.destroy();
});

test('only one controller owns a video and destroy removes every listener', () => {
  const video = fixture();
  const a = createEnhancer(video);
  assert.throws(() => createEnhancer(video), /already/);
  for (const name of listened) assert.equal(getEventListeners(video, name).length, 1);
  a.destroy();
  const b = createEnhancer(video);
  a.destroy();
  assert.throws(() => createEnhancer(video), /already/);
  b.destroy();
  for (const name of listened) assert.equal(getEventListeners(video, name).length, 0);
});

test('unsupported playback remains visible and is retried only when requested or replaced', async () => {
  const video = fixture(), failures = [];
  const player = createEnhancer(video, { onError: (e, part) => failures.push([e.message, part]) });
  video.readyState = 3;
  video.seeking = true;
  video.dispatchEvent(new Event('loadeddata'));
  await flush();
  assert.equal(failures.length, 0);
  video.seeking = false;
  for (const name of ['seeked', 'playing', 'canplay']) video.dispatchEvent(new Event(name));
  await flush();
  assert.equal(failures.length, 1);
  assert.match(failures[0][0], /WebGPU/);
  assert.equal(failures[0][1], 'upscale');
  assert.deepEqual(player.status, { mode: 'off', hdr: false });
  player.retry();
  await flush();
  video.dispatchEvent(new Event('emptied'));
  video.dispatchEvent(new Event('loadeddata'));
  await flush();
  assert.equal(failures.length, 3);
  assert.equal(video.currentTime, 64);
  assert.equal(video.paused, false);
  player.retry();
  player.destroy();
  await flush();
  assert.equal(failures.length, 3);
});

test('off with zero strength does no work, while HDR can run independently', async () => {
  const video = fixture(), failures = [];
  video.readyState = 4;
  const player = createEnhancer(video, { mode: 'off', onError: (_, feature) => failures.push(feature) });
  await flush();
  assert.deepEqual(failures, []);
  player.setHdrStrength(100);
  await flush();
  assert.deepEqual(failures, ['hdr']);
  player.setHdrStrength(0);
  player.destroy();
});

test('declared PQ and HLG streams never allocate an SDR upscaler', async () => {
  for (const range of ['PQ', 'HLG']) {
    const video = fixture(), errors = [];
    video.readyState = 4;
    const player = createEnhancer(video, { hdrStrength: 70, getStreamRange: () => range, onError: e => errors.push(e.code) });
    await flush();
    assert.deepEqual(errors, ['native-hdr']);
    assert.deepEqual(player.status, { mode: 'off', hdr: false });
    player.destroy();
  }
});
