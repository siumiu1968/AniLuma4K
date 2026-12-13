import test from "node:test";
import assert from "node:assert/strict";
import { acquirePlaybackGpu, recoverPlaybackGpu } from "../src/playbackGpu.js";

function installGpu(t, requestAdapter) {
  const original = Object.getOwnPropertyDescriptor(globalThis, "navigator");
  Object.defineProperty(globalThis, "navigator", { configurable: true, value: { gpu: { requestAdapter } } });
  t.after(() => {
    if (original) Object.defineProperty(globalThis, "navigator", original);
    else delete globalThis.navigator;
  });
}

function mockDevice() {
  const loss = Promise.withResolvers();
  return { lost: loss.promise, lose: loss.resolve, destroyed: 0, destroy() { this.destroyed++; } };
}

test("4K and HDR share an acquisition, release independently and ignore stale losses", async t => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const video = {}, devices = [], events = [];
  installGpu(t, async () => ({ requestDevice: async () => {
    const device = mockDevice();
    devices.push(device);
    return device;
  } }));
  const lease = label => acquirePlaybackGpu(video, reason => events.push([label, reason.code]));
  const [a, b] = await Promise.all([lease("4K"), lease("HDR")]);
  assert.equal(a.device, b.device);
  a.release();
  a.release();
  t.mock.timers.tick(5000);
  assert.equal(a.device.destroyed, 0);
  b.release();
  t.mock.timers.tick(2000);
  const c = await lease("new");
  t.mock.timers.tick(1000);
  assert.equal(c.device, a.device);
  assert.equal(devices.length, 1);
  c.release();
  t.mock.timers.tick(2500);
  assert.equal(c.device.destroyed, 1);
  const d = await lease("current");
  c.device.lose({ message: "late callback" });
  await Promise.resolve();
  assert.deepEqual(events, []);
  assert.equal((await lease("shared")).device, d.device);
  d.device.lose({ message: "driver reset" });
  await Promise.resolve();
  assert.deepEqual(events, [["current", "device-lost"], ["shared", "device-lost"]]);
  assert.notEqual((await lease("recovered")).device, d.device);
  assert.equal(devices.length, 3);
});

test("a missing preferred adapter falls back to the browser default without GPU brand checks", async t => {
  const options = [];
  installGpu(t, async choice => {
    options.push(choice);
    if (choice) return null;
    return { features: new Set(), async requestDevice({ requiredFeatures }) {
      assert.deepEqual(requiredFeatures, []);
      return mockDevice();
    } };
  });
  const gpu = await acquirePlaybackGpu({}, () => {});
  assert.equal(gpu.halfPrecision, false);
  assert.deepEqual(options, [{ powerPreference: "high-performance" }, undefined]);
  gpu.release(true);
});

test("optional precision rejection uses a fresh adapter and retains the full model", async t => {
  let adapters = 0;
  const requests = [];
  installGpu(t, async () => {
    adapters++;
    return { features: new Set(["shader-f16"]), async requestDevice({ requiredFeatures }) {
      requests.push(requiredFeatures);
      if (requiredFeatures.length) throw new DOMException("not supported", "NotSupportedError");
      return mockDevice();
    } };
  });
  const gpu = await acquirePlaybackGpu({}, () => {});
  assert.equal(gpu.halfPrecision, false);
  assert.equal(adapters, 2);
  assert.deepEqual(requests, [["shader-f16"], []]);
  gpu.release(true);
});

test("a disconnected GPU is not retried as a precision failure or retained in the pool", async t => {
  const video = {};
  let requests = 0;
  installGpu(t, async () => ({ features: new Set(["shader-f16"]), async requestDevice() {
    if (++requests === 1) throw new DOMException("A valid external Instance reference no longer exists.", "OperationError");
    return mockDevice();
  } }));
  await assert.rejects(acquirePlaybackGpu(video, () => {}), /external Instance/);
  assert.equal(requests, 1);
  const gpu = await acquirePlaybackGpu(video, () => {});
  assert.equal(gpu.halfPrecision, true);
  gpu.release(true);
});

test("only retry the decoder when playback actually stalls after a GPU loss", t => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let now = 0;
  const clock = { setTimeout, clearTimeout, performance: { now: () => now } };
  const video = { currentTime: 308, readyState: 4, paused: false, seeking: false };
  const calls = [];
  const attempt = (reason = { code: "device-lost" }) =>
    recoverPlaybackGpu(video, reason, () => calls.push("enhance"), () => calls.push("source"), clock);
  assert.equal(attempt(new DOMException("tainted", "SecurityError")), undefined);
  assert.equal(attempt(new DOMException("unrelated", "OperationError")), undefined);
  attempt(new DOMException("The GPU device was lost", "OperationError"));
  video.currentTime += 1;
  t.mock.timers.tick(1200);
  assert.deepEqual(calls, ["enhance"]);
  assert.equal(attempt(), undefined, "second failure within cooldown must not loop");
  now += 30000;
  video.readyState = 2;
  attempt();
  t.mock.timers.tick(1200);
  assert.deepEqual(calls, ["enhance", "source"]);
  now += 30000;
  video.paused = true;
  attempt();
  t.mock.timers.tick(1200);
  assert.deepEqual(calls, ["enhance", "source", "enhance"]);
  now += 30000;
  const cancel = attempt();
  cancel();
  t.mock.timers.tick(1500);
  assert.equal(calls.length, 3, "changing episodes cancels the old repair");
  now += 30000;
  video.error = { code: 3 };
  assert.equal(attempt(), undefined, "the regular media error handler already owns this retry");
});
