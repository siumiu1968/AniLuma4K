import assert from "node:assert/strict";
import test from "node:test";
import { createAnime4KBudget, createAnime4KFrameLoop } from "../src/anime4kFrameLoop.js";

const flush = async () => { for (let i = 0; i < 10; i += 1) await Promise.resolve(); };

function fixture() {
  let time = 0;
  let nextId = 0;
  const timers = new Map();
  const frames = new Map();
  const video = Object.assign(new EventTarget(), {
    currentTime: 0, paused: false, seeking: false, readyState: 4, playbackRate: 1,
    requestVideoFrameCallback(callback) { const id = ++nextId; frames.set(id, callback); return id; },
    cancelVideoFrameCallback(id) { frames.delete(id); },
  });
  const ownerDocument = Object.assign(new EventTarget(), { hidden: false });
  const clock = {
    performance: { now: () => time },
    setTimeout(callback, delay) { const id = ++nextId; timers.set(id, { callback, due: time + delay }); return id; },
    clearTimeout(id) { timers.delete(id); },
  };
  const advance = (ms) => {
    time += ms;
    for (const [id, timer] of timers) if (timer.due <= time) { timers.delete(id); timer.callback(); }
  };
  const present = (mediaTime, presentedFrames) => {
    video.currentTime = mediaTime;
    const pending = [...frames];
    frames.clear();
    pending.forEach(([, callback]) => callback(time, { mediaTime, presentedFrames, expectedDisplayTime: time }));
  };
  return { video, ownerDocument, clock, advance, present, timers, frames };
}

test("a paused seek retries a missing frame without a video callback and cancels on stop", async () => {
  const f = fixture();
  f.video.paused = true;
  let attempts = 0;
  const loop = createAnime4KFrameLoop({ ...f, renderFrame: () => ({ waitForFrame: ++attempts !== 2 }) });
  await flush();
  assert.equal(f.frames.size, 0);
  f.advance(79); await flush();
  assert.equal(attempts, 1);
  f.advance(1); await flush();
  assert.equal(await loop.firstFrame, true);
  assert.equal(attempts, 2);
  loop.refresh(); await flush();
  assert.equal(f.timers.size, 1);
  loop.stop();
  f.advance(100); await flush();
  assert.equal(attempts, 3);
  assert.equal(f.timers.size, 0);
});

test("Safari defers enhancement during a rebuffer and resumes with the next playable frame", async () => {
  const f = fixture();
  const rendered = [];
  const loop = createAnime4KFrameLoop({ ...f, reserveCompositor: true, renderFrame() {
    rendered.push(f.video.currentTime);
  } });
  await flush();
  assert.deepEqual(rendered, [0]);
  f.video.readyState = 2;
  f.advance(40);
  f.present(0.04, 1);
  loop.refresh();
  await flush();
  assert.deepEqual(rendered, [0]);
  f.video.readyState = 4;
  f.advance(40);
  f.present(0.08, 2);
  await flush();
  assert.deepEqual(rendered, [0, 0.08]);
  f.video.paused = true;
  f.video.readyState = 2;
  loop.refresh();
  await flush();
  assert.deepEqual(rendered, [0, 0.08, 0.08], "a paused video can still be repainted");
  loop.stop();
});

test("Safari releases the renderer under sustained overload at its lowest budget", async () => {
  const f = fixture();
  let budget;
  const errors = [];
  const loop = createAnime4KFrameLoop({
    ...f, reserveCompositor: true, overloadMessage: "Fall back to playback",
    onError: error => errors.push(error.message),
    renderFrame(scale) { budget = scale; f.advance(95); },
  });
  await flush();
  for (let frame = 1; frame <= 40 && !errors.length; frame += 1) {
    f.advance(200);
    f.present(frame / 30, frame);
    await flush();
    if (frame === 9) assert.deepEqual(errors, [], "allow the lower filter presets to take effect first");
  }
  assert.equal(budget, 0.5);
  assert.deepEqual(errors, ["Fall back to playback"]);
  assert.equal(f.frames.size, 0);
  assert.equal(f.timers.size, 0);
  loop.stop();
});

test("maximum processing budget stays selected while filters fit the frame budget", () => {
  const budget = createAnime4KBudget();
  for (let i = 0; i < 1000; i += 1) budget.record(12, 1000 / 24);
  assert.equal(budget.scale, 1);
  budget.record(300, 1000 / 24);
  assert.equal(budget.scale, 1, "one stalled frame does not lower the processing budget");
});

test("decoder stalls and short bursts do not throttle a healthy 24 fps stream", () => {
  const frameMs = 1000 / 24;
  const budget = createAnime4KBudget();
  for (let i = 0; i < 100; i++) budget.record(25, frameMs);
  budget.record(3000, frameMs);
  assert.ok(budget.averageMs < frameMs, "one delayed callback must not distort pacing for many frames");
  for (let i = 0; i < 14; i++) budget.record(46, frameMs);
  for (let i = 0; i < 90; i++) budget.record(23, frameMs);
  assert.equal(budget.scale, 1);
  for (let i = 0; i < 50; i++) budget.record(55, frameMs);
  assert.ok(budget.scale < 1);
});

test("sustained pressure lowers the processing budget with bounded fallback and gradual recovery", () => {
  const budget = createAnime4KBudget();
  for (let i = 0; i < 44; i += 1) budget.record(55 * budget.scale ** 2, 1000 / 24);
  assert.ok(budget.scale > 0.7 && budget.scale < 0.85, 'settles near the measured processing budget without cascading below it');
  for (let i = 0; i < 500; i += 1) budget.record(55, 1000 / 24);
  assert.equal(budget.scale, 0.5);
  for (let i = 0; i < 1000; i += 1) budget.record(5, 1000 / 24);
  assert.equal(budget.scale, 1);
});

test("GPU backpressure keeps one active frame and coalesces queued frames to the latest", async () => {
  const f = fixture();
  const renders = [];
  const completions = [];
  const originalRequest = f.video.requestVideoFrameCallback;
  const loop = createAnime4KFrameLoop({ ...f, renderFrame: () => {
    renders.push(f.video.currentTime);
    return new Promise((resolve) => completions.push(resolve));
  } });
  await flush();
  assert.equal(renders.length, 1);
  f.advance(40); f.present(0.04, 1);
  f.advance(40); f.present(0.08, 2);
  await flush();
  assert.equal(renders.length, 1);
  completions.shift()();
  await flush();
  assert.deepEqual(renders, [0, 0.08]);
  assert.equal(await loop.firstFrame, true);
  assert.equal(f.video.requestVideoFrameCallback, originalRequest, "other video frame consumers keep their own callback method");
  assert.equal(f.frames.size, 1);
  loop.stop();
  completions.shift()();
  await flush();
  assert.equal(f.frames.size, 0);
  assert.equal(f.timers.size, 0);
  assert.equal(renders.length, 2);
});

test("heavy GPU frames count their real elapsed cost when adapting", () => {
  const budget = createAnime4KBudget();
  for (let i = 0; i < 8; i += 1) budget.record(140, 1000 / 24);
  assert.equal(budget.scale, 0.5, "sustained severe pressure should settle in one step, not several seconds");
  assert.equal(budget.averageMs, 0, 'old pipeline timings must not immediately reduce the budget again');
});

test("duplicate callbacks do not rerun filters; paused seeks and resize refresh once", async () => {
  const f = fixture();
  let renders = 0;
  const loop = createAnime4KFrameLoop({ ...f, renderFrame: async () => { renders += 1; } });
  await flush();
  f.present(0, 1);
  await flush();
  assert.equal(renders, 1);
  f.video.paused = true;
  f.video.dispatchEvent(new Event("pause"));
  await flush();
  assert.equal(renders, 1);
  f.video.seeking = true;
  f.video.dispatchEvent(new Event("seeking"));
  f.video.currentTime = 5;
  f.video.seeking = false;
  f.video.dispatchEvent(new Event("seeked"));
  await flush();
  assert.equal(renders, 2);
  assert.equal(f.frames.size, 0);
  loop.refresh();
  await flush();
  assert.equal(renders, 3);
  loop.stop();
});

test("hidden tabs stop filtering and becoming visible draws the latest frame", async () => {
  const f = fixture();
  let renders = 0;
  const loop = createAnime4KFrameLoop({ ...f, renderFrame: async () => { renders += 1; } });
  await flush();
  f.ownerDocument.hidden = true;
  f.ownerDocument.dispatchEvent(new Event("visibilitychange"));
  assert.equal(f.frames.size, 0);
  f.video.currentTime = 8;
  loop.refresh();
  await flush();
  assert.equal(renders, 1);
  f.ownerDocument.hidden = false;
  f.ownerDocument.dispatchEvent(new Event("visibilitychange"));
  await flush();
  assert.equal(renders, 2);
  assert.equal(f.frames.size, 1);
  loop.stop();
});

test("the advancing media clock cannot re-filter the same decoded frame", async () => {
  const f = fixture();
  const completions = [];
  let renders = 0;
  const loop = createAnime4KFrameLoop({ ...f, renderFrame: () => {
    renders += 1;
    return new Promise((resolve) => completions.push(resolve));
  } });
  await flush();
  completions.shift()();
  await flush();
  f.advance(40); f.present(0.04, 1);
  await flush();
  f.video.currentTime = 0.06;
  f.present(0.04, 1);
  f.video.currentTime = 0.075;
  completions.shift()();
  await flush();
  assert.equal(renders, 2, "one initial image and one newly presented image");
  f.advance(40); f.present(0.08, 2);
  await flush();
  assert.equal(renders, 3);
  loop.stop();
  completions.shift()();
  await flush();
});

test("hiding or seeking before a queued render starts cannot reveal an unrendered canvas", async () => {
  const f = fixture();
  let renders = 0;
  let painted = false;
  const loop = createAnime4KFrameLoop({ ...f, renderFrame: async () => { renders += 1; } });
  loop.firstFrame.then((value) => { painted = value; });
  f.video.seeking = true;
  f.video.dispatchEvent(new Event("seeking"));
  await flush();
  assert.equal(renders, 0);
  assert.equal(painted, false);
  f.video.currentTime = 5;
  f.video.seeking = false;
  f.video.dispatchEvent(new Event("seeked"));
  await flush();
  assert.equal(renders, 1);
  assert.equal(painted, true);
  loop.stop();
});

test("source frame timing respects playback speed and does not call every just-presented frame late", async () => {
  const f = fixture();
  f.video.playbackRate = 2;
  const loop = createAnime4KFrameLoop({ ...f, renderFrame: async () => {} });
  await flush();
  f.advance(1000 / 48); f.present(1 / 24, 1); await flush();
  f.advance(1000 / 48); f.present(2 / 24, 2); await flush();
  const snapshot = loop.getPerformanceSnapshot();
  assert.equal(snapshot.sourceFrameMs, 1000 / 48);
  assert.equal(snapshot.missedFrameRatio, 0);
  assert.equal(snapshot.lateFrameRatio, undefined);
  loop.stop();
});

test("failure or cancellation settles initial frame and removes callbacks", async () => {
  const f = fixture();
  const failure = new Error("device lost");
  let reported;
  const loop = createAnime4KFrameLoop({ ...f, renderFrame: async () => { throw failure; }, onError: (error) => { reported = error; } });
  await flush();
  assert.equal(await loop.firstFrame, false);
  assert.equal(reported, failure);
  assert.equal(f.frames.size, 0);
  const second = createAnime4KFrameLoop({ ...f, renderFrame: async () => assert.fail("stopped before first microtask") });
  second.stop();
  await flush();
  assert.equal(await second.firstFrame, false);
});

test("Safari gives the compositor a gap after a filtered frame completes", async () => {
  const f = fixture();
  const renders = [];
  const completions = [];
  const loop = createAnime4KFrameLoop({
    ...f, reserveCompositor: true,
    renderFrame: () => {
      renders.push(f.video.currentTime);
      return new Promise(resolve => completions.push(resolve));
    },
  });

  await flush();
  f.advance(42);
  f.present(0.042, 1);
  completions.shift()();
  await flush();
  assert.deepEqual(renders, [0]);
  f.advance(7);
  await flush();
  assert.deepEqual(renders, [0]);
  f.advance(1);
  await flush();
  assert.deepEqual(renders, [0, 0.042]);
  loop.stop();
  completions.shift()();
  await flush();
});

test("Safari steps down filters under load that still fits the default GPU budget", () => {
  const standard = createAnime4KBudget();
  const safari = createAnime4KBudget({ reserveCompositor: true });
  for (let frame = 0; frame < 16; frame += 1) {
    standard.record(28, 42);
    safari.record(28, 42);
  }
  assert.equal(standard.scale, 1);
  assert.ok(safari.scale < 1);
});

test("unsustainable promotions back off, while constant overload does not oscillate", () => {
  const budget = createAnime4KBudget();
  const promotions = [];
  for (let frame = 0; frame < 2000; frame++) {
    const previous = budget.scale;
    budget.record(previous === 1 ? 55 : 8, 40);
    if (budget.scale > previous) promotions.push(frame * 40);
  }
  assert.equal(promotions.length, 2);
  assert.ok(promotions[1] - promotions[0] >= 32000);
  assert.ok(budget.scale < 1);
  for (let i = 0; i < 2000; i++) budget.record(80, 40);
  assert.equal(budget.scale, 0.5);
});
