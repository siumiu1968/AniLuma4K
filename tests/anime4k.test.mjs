import assert from "node:assert/strict";
import test from "node:test";
import { startAnime4K, calculateAnime4KTargetSize, anime4kModes, selectAnime4KPipeline } from "../src/anime4k.js";

const flush = async () => { for (let i = 0; i < 12; i += 1) await Promise.resolve(); };

class Video extends EventTarget {
  constructor() {
    super();
    Object.assign(this, { videoWidth: 1920, videoHeight: 1080, currentTime: 3, readyState: 4, paused: true, seeking: false, playbackRate: 1 });
    this.callbacks = new Map();
    this.nextId = 0;
  }
  requestVideoFrameCallback(callback) { const id = ++this.nextId; this.callbacks.set(id, callback); return id; }
  cancelVideoFrameCallback(id) { this.callbacks.delete(id); }
  getBoundingClientRect() { return { width: 1920, height: 1080 }; }
}

function fakeDevice() {
  const resources = [];
  const passes = [];
  const completions = [];
  const device = Object.assign(new EventTarget(), {
    resources, passes, completions, destroyed: 0, copies: 0, submissions: 0, shaders: [], computeBuilds: 0,
    lost: new Promise(() => {}),
    createTexture({ size, label }) {
      const resource = { width: size[0], height: size[1], label, destroyed: 0, createView() { return this; }, destroy() { this.destroyed += 1; } };
      resources.push(resource);
      return resource;
    },
    createShaderModule(descriptor) { this.shaders.push(descriptor); return descriptor; },
    createSampler: (descriptor) => descriptor,
    createBindGroup: (descriptor) => descriptor,
    createBindGroupLayout: (descriptor) => descriptor,
    createPipelineLayout: (descriptor) => descriptor,
    createComputePipeline(descriptor) { this.computeBuilds += 1; return descriptor; },
    createRenderPipeline: (descriptor) => ({ ...descriptor, getBindGroupLayout: () => ({}) }),
    async createRenderPipelineAsync(descriptor) { return this.createRenderPipeline(descriptor); },
    createCommandEncoder() {
      const begin = (type) => ({
        setPipeline(pipeline) { passes.push({ type, label: pipeline.label, entryPoint: pipeline.compute?.entryPoint || pipeline.fragment?.entryPoint }); },
        setBindGroup() {}, dispatchWorkgroups() {}, draw() {}, end() {},
      });
      return { beginComputePass: () => begin("compute"), beginRenderPass: () => begin("render"), finish: () => ({}) };
    },
    destroy() { this.destroyed += 1; },
  });
  device.queue = {
    copyExternalImageToTexture({ source }) { assert.ok(source instanceof Video); device.copies += 1; },
    submit() { device.submissions += 1; },
    onSubmittedWorkDone() { return new Promise((resolve) => completions.push(resolve)); },
  };
  return device;
}

function environment(t, halfPrecision = false, userAgent = "") {
  const cleanups = [];
  t.after(() => cleanups.forEach((cleanup) => cleanup()));
  const device = fakeDevice();
  const video = new Video();
  const window = Object.assign(new EventTarget(), { isSecureContext: true, devicePixelRatio: 2, innerWidth: 1920, innerHeight: 1080, matchMedia: () => ({ matches: false }) });
  const document = Object.assign(new EventTarget(), { hidden: false });
  const context = { configurations: 0, unconfigurations: 0, configure() { this.configurations += 1; }, unconfigure() { this.unconfigurations += 1; }, getCurrentTexture: () => ({ createView: () => ({}) }) };
  const canvas = { width: 1, height: 1, getContext: () => context };
  const bounds = { width: 1920, height: 1080 };
  const container = { getBoundingClientRect: () => bounds };
  let adapterOptions, deviceOptions;
  const globals = {
    window, document, HTMLVideoElement: Video,
    navigator: { userAgent, gpu: { requestAdapter: async (options) => { adapterOptions = options; return { features: new Set(halfPrecision ? ["shader-f16"] : []), requestDevice: async (options) => { deviceOptions = options; return device; } }; }, getPreferredCanvasFormat: () => "bgra8unorm" } },
    GPUTextureUsage: { TEXTURE_BINDING: 1, STORAGE_BINDING: 2, COPY_DST: 4, RENDER_ATTACHMENT: 8 },
    GPUShaderStage: { COMPUTE: 1, FRAGMENT: 2 },
  };
  for (const [name, value] of Object.entries(globals)) {
    const previous = Object.getOwnPropertyDescriptor(globalThis, name);
    Object.defineProperty(globalThis, name, { configurable: true, value });
    t.after(() => { if (previous) Object.defineProperty(globalThis, name, previous); else delete globalThis[name]; });
  }
  return { cleanups, device, video, window, document, context, canvas, container, bounds, get adapterOptions() { return adapterOptions; }, get deviceOptions() { return deviceOptions; } };
}

test("quality renders the existing ModeA filters and dimensions, including the initial paused frame", async (t) => {
  const f = environment(t);
  const enhancer = await startAnime4K({ ...f, mode: "quality" });
  f.cleanups.push(enhancer.stop);
  await flush();
  assert.deepEqual(f.adapterOptions, { powerPreference: "high-performance" });
  assert.deepEqual(enhancer.target, { width: 3840, height: 2160 });
  assert.equal(f.device.submissions, 1);
  assert.equal(f.device.copies, 1, "paused frames must still be uploaded");
  assert.equal(f.video.callbacks.size, 0);
  assert.equal(Object.hasOwn(f.video, "requestVideoFrameCallback"), false);

  const imported = await import("anime4k-webgpu");
  const library = imported.default?.ModeA ? imported.default : imported;
  const reference = fakeDevice();
  const original = new library.ModeA({ device: reference, inputTexture: reference.createTexture({ size: [1920, 1080] }), nativeDimensions: { width: 1920, height: 1080 }, targetDimensions: { width: 3840, height: 2160 } });
  original.pass(reference.createCommandEncoder());
  assert.deepEqual(f.device.passes.slice(0, -1), reference.passes, "all original high-quality compute and render passes remain in order");
  assert.equal(f.device.passes.at(-1).entryPoint, "fragmentMain");
  let firstFrame = false;
  enhancer.firstFrame.then(() => { firstFrame = true; });
  await flush();
  assert.equal(firstFrame, false, "canvas cannot be revealed before GPU completion");
  f.device.completions.shift()();
  await flush();
  assert.equal(await enhancer.firstFrame, true);
  t.mock.timers.enable({ apis: ["setTimeout"] });
  enhancer.stop();
  enhancer.stop();
  assert.equal(f.device.destroyed, 0);
  t.mock.timers.tick(2500);
  assert.equal(f.device.destroyed, 1);
  assert.ok(f.device.resources.length > 20, "test covers hidden intermediate CNN textures");
  assert.ok(f.device.resources.every((resource) => resource.destroyed === 1));
  assert.equal(f.context.unconfigurations, 1);
  assert.equal(f.canvas.width, 1);
});

test("switching quality reuses compiled CNN kernels without retaining any frame textures", async t => {
  const f = environment(t, true);
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const first = await startAnime4K({ ...f, mode: "quality" });
  await flush();
  f.device.completions.shift()();
  await first.firstFrame;
  const compiled = f.device.computeBuilds;
  const previous = [...f.device.resources];
  first.stop();
  assert.ok(previous.every(texture => texture.destroyed === 1));
  const next = await startAnime4K({ ...f, mode: "quality" });
  await flush();
  t.mock.timers.tick(4000);
  assert.equal(f.device.destroyed, 0);
  assert.equal(f.device.computeBuilds, compiled);
  assert.equal(f.device.submissions, 2);
  f.device.completions.shift()();
  assert.equal(await next.firstFrame, true);
  next.stop();
  t.mock.timers.tick(2500);
  assert.equal(f.device.destroyed, 1);
});

test("a driver rejecting half-precision kernels keeps ModeA by recompiling with ordinary floats", async t => {
  const f = environment(t, true);
  let attempts = 0;
  const errors = [];
  f.device.createComputePipelineAsync = async descriptor => {
    if (descriptor.compute.module.code.startsWith("enable f16;")) {
      attempts++;
      throw Object.assign(new Error("bad kernel"), { name: "GPUPipelineError" });
    }
    return f.device.createComputePipeline(descriptor);
  };
  const renderer = await startAnime4K({ ...f, mode: "quality", onError: error => errors.push(error) });
  f.cleanups.push(renderer.stop);
  await new Promise(resolve => setImmediate(resolve));
  assert.ok(attempts > 0);
  assert.deepEqual(errors, []);
  assert.equal(f.device.submissions, 1);
  assert.equal(renderer.getPerformanceSnapshot().effectiveMode, "quality");
  assert.ok(f.device.passes.filter(x => x.entryPoint === "computeMain").length > 30);
  assert.deepEqual(renderer.target, { width: 3840, height: 2160 });
  f.device.completions.shift()();
  assert.equal(await renderer.firstFrame, true);
});

test("stopping while shaders compile never submits a frame to the old canvas", async t => {
  const f = environment(t);
  const gate = Promise.withResolvers();
  f.device.createComputePipelineAsync = async descriptor => {
    await gate.promise;
    return f.device.createComputePipeline(descriptor);
  };
  const renderer = await startAnime4K({ ...f, mode: "quality" });
  await flush();
  assert.equal(f.device.submissions, 0);
  renderer.stop();
  gate.resolve();
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(await renderer.firstFrame, false);
  assert.equal(f.device.submissions, 0);
  assert.ok(f.device.resources.every(texture => texture.destroyed === 1));
});

test("viewport resize while paused rebuilds once and releases old textures without another device", async (t) => {
  const f = environment(t);
  const enhancer = await startAnime4K({ ...f, mode: "quality" });
  f.cleanups.push(enhancer.stop);
  await flush();
  f.device.completions.shift()();
  await flush();
  const oldResources = [...f.device.resources];
  const compiled = f.device.computeBuilds;
  f.bounds.width = 960;
  f.bounds.height = 540;
  f.window.dispatchEvent(new Event("resize"));
  await new Promise((resolve) => setTimeout(resolve, 150));
  await flush();
  assert.deepEqual(enhancer.target, { width: 1920, height: 1080 });
  assert.equal(f.device.submissions, 2);
  assert.equal(f.device.copies, 2);
  assert.ok(oldResources.every((resource) => resource.destroyed === 1));
  assert.equal(f.device.destroyed, 0);
  assert.equal(f.context.configurations, 1);
  assert.equal(f.device.computeBuilds, compiled, "resizing reuses the compiled CNN pipelines");
  f.device.completions.shift()();
  await flush();
});

test("runtime GPU failure stops the renderer and reports a recoverable player error", async (t) => {
  const f = environment(t);
  let reported;
  const enhancer = await startAnime4K({ ...f, mode: "balanced", onError: (error) => { reported = error; } });
  await flush();
  const error = new Error("invalid GPU operation");
  f.device.dispatchEvent(Object.assign(new Event("uncapturederror"), { error }));
  assert.equal(reported, error);
  assert.equal(await enhancer.firstFrame, false);
  assert.equal(f.device.destroyed, 1);
  f.device.completions.shift()();
  await flush();
  assert.equal(f.device.submissions, 1);
});

test("target respects display size and selected quality caps", (t) => {
  const f = environment(t);
  assert.deepEqual(calculateAnime4KTargetSize(f.video, f.container, anime4kModes.fast), { width: 1920, height: 1080 });
  assert.deepEqual(calculateAnime4KTargetSize(f.video, f.container, anime4kModes.balanced), { width: 2560, height: 1440 });
  f.bounds.width = 720;
  f.bounds.height = 405;
  assert.deepEqual(calculateAnime4KTargetSize(f.video, f.container, anime4kModes.quality), { width: 1920, height: 1080 });
});

test("failed canvas setup releases the newly acquired GPU device", async (t) => {
  const f = environment(t);
  f.canvas.getContext = () => { throw new Error("canvas already configured for a different context"); };
  await assert.rejects(startAnime4K({ ...f, mode: "quality" }), /different context/);
  assert.equal(f.device.destroyed, 1);
});

test("supported adapters use half math; unsupported adapters keep full precision", async t => {
 for (const supported of [false, true]) {
  const f = environment(t, supported);
  const enhancer = await startAnime4K({ ...f, mode: "quality" });
  await flush();
  assert.deepEqual(f.deviceOptions.requiredFeatures, supported ? ["shader-f16"] : []);
  const cnn=f.device.shaders.filter(s=>s.label?.endsWith(": conv2dModule")&&s.code.includes("mat4x4"));
  assert(cnn.length>20);
  assert(cnn.every(s=>s.code.startsWith("enable f16;")===supported));
  enhancer.stop();
 }
});

test("sustained overload switches to lighter filters without reducing source detail or output pixels", async (t) => {
  const f = environment(t);
  let time = 0;
  const previous = Object.getOwnPropertyDescriptor(globalThis, 'performance');
  Object.defineProperty(globalThis, 'performance', { configurable: true, value: { now: () => time } });
  t.after(() => Object.defineProperty(globalThis, 'performance', previous));
  f.video.paused = false;
  const enhancer = await startAnime4K({ ...f, mode: 'quality' });
  f.cleanups.push(enhancer.stop);
  await flush();
  for (let i = 0; i < 24; i++) {
    assert.equal(f.device.completions.length, 1);
    time += 180;
    f.device.completions.shift()();
    await flush();
    time += 1000;
    f.video.currentTime = (i + 1) / 24;
    const callbacks = [...f.video.callbacks.values()];
    f.video.callbacks.clear();
    callbacks.forEach(callback => callback(time, { mediaTime: f.video.currentTime, presentedFrames: i + 1 }));
    await flush();
    assert.deepEqual(enhancer.target, { width: 3840, height: 2160 });
  }
  assert.equal(enhancer.getPerformanceSnapshot().effectiveMode, 'fast');
  const textures = f.device.resources.filter(resource => resource.destroyed === 0);
  assert.ok(textures.length > 0);
  assert.ok(textures.every(texture => texture.width >= 1920 && texture.height >= 1080), 'no surviving CNN texture can contain a downsampled source');
  enhancer.stop();
  assert.ok(f.device.resources.every(resource => resource.destroyed === 1), 'all replaced pipelines are disposed once');
});

test("small displays and lower quality presets never shrink a high resolution source", (t) => {
  const f = environment(t);
  for (const [width, height] of [[1280,720], [1920,1080], [3840,2160], [1921,1081]]) {
    Object.assign(f.video, { videoWidth: width, videoHeight: height });
    Object.assign(f.bounds, { width: 480, height: 270 });
    for (const mode of Object.values(anime4kModes)) {
      const output = calculateAnime4KTargetSize(f.video, f.container, mode);
      assert.ok(output.width >= width && output.height >= height);
    }
  }
});

for (const browser of ["Safari", "Chrome"]) {
  test(`${browser} presents the expected canvas before, during and after HDR`, async (t) => {
    const userAgent = browser === "Safari" ? "Version/26.1 Safari/605.1.15" : "Chrome/142.0 Safari/537.36";
    const f = environment(t, false, userAgent);
    let hdrVisible = false;
    let hdrCanDraw = true;
    let hdrFrames = 0;
    let sdrFrames = 0;
    f.isHdrActive = () => hdrVisible;
    f.context.getCurrentTexture = () => {
      sdrFrames += 1;
      return { createView: () => ({}) };
    };
    const enhancer = await startAnime4K({ ...f, mode: "fast" });
    f.cleanups.push(enhancer.stop);
    const completeFrame = async () => {
      await flush();
      assert.equal(f.device.completions.length, 1);
      f.device.completions.shift()();
      await flush();
    };
    await completeFrame();
    const detach = enhancer.setExtraPresenter(() => hdrCanDraw ? () => { hdrFrames += 1; } : undefined);
    await completeFrame();
    assert.equal(sdrFrames, 2, "the SDR canvas stays ready until HDR is visible");
    hdrVisible = true;
    enhancer.refreshPresentation();
    await completeFrame();
    assert.equal(hdrFrames, 2);
    const visibleSdrFrames = 2;
    assert.equal(sdrFrames, visibleSdrFrames);
    hdrCanDraw = false;
    enhancer.refreshPresentation();
    await completeFrame();
    assert.equal(sdrFrames, visibleSdrFrames + 1, "an unavailable HDR frame still paints SDR");
    detach();
    await completeFrame();
    assert.equal(sdrFrames, visibleSdrFrames + 2, "detaching HDR paints a paused SDR frame again");
  });
}

test("combined HDR falls back when its frame stalls and returns on a fresh GPU frame", async (t) => {
  const f = environment(t, false, "Chrome/142.0 Safari/537.36");
  f.isHdrActive = () => true;
  const fallback = [];
  const enhancer = await startAnime4K({ ...f, mode: "fast" });
  f.cleanups.push(enhancer.stop);
  await flush();
  f.device.completions.shift()();
  await flush();

  const detach = enhancer.setExtraPresenter(() => () => {}, (showOriginal) => fallback.push(showOriginal));
  await flush();
  f.device.completions.shift()();
  await flush();
  f.video.paused = false;
  enhancer.refreshPresentation();
  await flush();
  f.video.currentTime += 0.5;
  f.video.dispatchEvent(new Event("timeupdate"));
  assert.deepEqual(fallback, [true], "the original picture is revealed while the GPU has not completed");

  f.device.completions.shift()();
  await flush();
  assert.deepEqual(fallback, [true], "completion of a stale GPU submission does not cover the original");
  enhancer.refreshPresentation();
  await flush();
  f.device.completions.shift()();
  await flush();
  assert.deepEqual(fallback, [true, false], "a current enhanced frame restores HDR");

  detach();
  f.video.currentTime += 0.5;
  f.video.dispatchEvent(new Event("timeupdate"));
  assert.deepEqual(fallback, [true, false], "detaching HDR removes the playback fallback listener");
});

test("quality recovers after a short overload, without changing the output size or repeating notifications", async (t) => {
  const f = environment(t);
  const previous = Object.getOwnPropertyDescriptor(globalThis, "performance");
  let time = 0;
  Object.defineProperty(globalThis, "performance", { configurable: true, value: { now: () => time } });
  t.after(() => Object.defineProperty(globalThis, "performance", previous));
  const outputs = [];
  f.video.paused = false;
  const enhancer = await startAnime4K({ ...f, mode: "quality", onOutputChange: output => outputs.push(output) });
  f.cleanups.push(enhancer.stop);
  await flush();
  assert.equal(outputs.length, 0, "a pending first frame is not yet displayed");
  let frame = 0;
  async function completeFrames(count, costMs) {
    for (let i = 0; i < count; i++) {
      assert.equal(f.device.completions.length, 1);
      time += costMs;
      f.device.completions.shift()();
      await flush();
      time += 125;
      frame++;
      f.video.currentTime = frame / 25;
      const callbacks = [...f.video.callbacks.values()];
      f.video.callbacks.clear();
      for (const cb of callbacks) cb(time, { mediaTime: f.video.currentTime, presentedFrames: frame });
      await flush();
    }
  }
  await completeFrames(25, 90);
  assert.equal(outputs.at(-1).mode, "fast");
  await completeFrames(145, 6);
  assert.equal(outputs.at(-1).mode, "fast", "brief low load must not immediately promote the model");
  await completeFrames(310, 6);
  assert.deepEqual(outputs.map(o => o.mode), ["quality", "fast", "balanced", "quality"]);
  assert.ok(outputs.every(o => o.requested === "quality" && o.width === 3840 && o.height === 2160));
  assert.equal(enhancer.getPerformanceSnapshot().effectiveMode, "quality");
});

test("a late completed frame cannot mark an old episode active", async t => {
  const f = environment(t);
  const output = [];
  const enhancer = await startAnime4K({ ...f, mode: "quality", onOutputChange: value => output.push(value) });
  await flush();
  enhancer.stop();
  f.device.completions.shift()();
  await flush();
  assert.deepEqual(output, []);
  assert.equal(await enhancer.firstFrame, false);
});

function missingVideoFrame() {
  return new DOMException("Failed to import texture from video element that doesn't have back resource.", "OperationError");
}

async function presentFrame(video, frame) {
  const callbacks = [...video.callbacks.values()];
  video.callbacks.clear();
  video.currentTime += 0.04;
  for (const callback of callbacks) callback(40 * frame, { mediaTime: video.currentTime, presentedFrames: frame });
  await flush();
}

test("a new episode can be playable before Chromium exposes its first texture", async t => {
  const f = environment(t);
  f.video.paused = false;
  const errors = [], outputs = [];
  let attempts = 0;
  f.device.queue.copyExternalImageToTexture = () => { if (++attempts === 1) throw missingVideoFrame(); };
  const enhancer = await startAnime4K({ ...f, mode: "quality", onError: e => errors.push(e), onOutputChange: o => outputs.push(o) });
  f.cleanups.push(enhancer.stop);
  await flush();
  assert.equal(attempts, 1, "no busy loop while waiting for a decoded frame");
  assert.equal(f.device.submissions, 0);
  assert.equal(enhancer.getPerformanceSnapshot().renderedFrames, 0);
  await presentFrame(f.video, 1);
  assert.equal(f.device.submissions, 1);
  assert.deepEqual(outputs, []);
  f.device.completions.shift()();
  await flush();
  assert.equal(await enhancer.firstFrame, true);
  assert.deepEqual(outputs, [{ requested: "quality", mode: "quality", width: 3840, height: 2160 }]);
  assert.deepEqual(errors, []);
});

test("persistent missing textures fall back to normal playback after bounded retries", async t => {
  const f = environment(t);
  f.video.paused = false;
  const errors = [];
  f.device.queue.copyExternalImageToTexture = () => { throw missingVideoFrame(); };
  const enhancer = await startAnime4K({ ...f, mode: "quality", onError: e => errors.push(e) });
  await flush();
  for (let i = 1; i <= 12; i++) await presentFrame(f.video, i);
  assert.equal(await enhancer.firstFrame, false);
  assert.equal(errors.length, 1);
  assert.match(errors[0].message, /Cannot read decoded video frames/);
  assert.equal(f.device.destroyed, 1);
  assert.equal(f.video.callbacks.size, 0);
});

for (const name of ["SecurityError", "OperationError"]) {
  test(`unrelated ${name} is never retried on the next frame`, async t => {
    const f = environment(t);
    f.video.paused = false;
    const errors = [];
    const error = new DOMException("invalid texture source", name);
    f.device.queue.copyExternalImageToTexture = () => { throw error; };
    const enhancer = await startAnime4K({ ...f, mode: "quality", onError: e => errors.push(e) });
    await flush();
    assert.equal(await enhancer.firstFrame, false);
    assert.deepEqual(errors, [error]);
    assert.equal(f.video.callbacks.size, 0);
  });
}

function appleEnvironment(t) {
  const f = environment(t, true);
  Object.assign(f.device, {
    adapterInfo: { vendor: "apple" },
    pushErrorScope(type) { assert.equal(type, "validation"); },
    async popErrorScope() { return null; },
  });
  return f;
}

test("Apple quality reuses intermediate textures without reducing the output size or mixing inputs and outputs", async t => {
  const f = appleEnvironment(t);
  const groups = [];
  f.device.createBindGroup = desc => { groups.push(desc.entries); return desc; };
  const enhancer = await startAnime4K({ ...f, mode: "quality" });
  f.cleanups.push(enhancer.stop);
  await new Promise(setImmediate);
  assert.deepEqual(enhancer.target, { width: 3840, height: 2160 });
  assert.equal(f.device.submissions, 1);
  assert.equal(f.device.passes.filter(p => p.type === "compute").length, 21);
  assert.ok(f.device.shaders.some(s => s.code.includes("enable f16;") && s.code.includes("vec4f(result1)")));
  assert.ok(f.device.resources.length < 31);
  for (const entries of groups) {
    const textures = entries.map(e => e.resource).filter(resource => resource.destroy);
    assert.equal(new Set(textures).size, textures.length, "no texture alias within a dispatch");
  }
  f.device.completions.shift()();
  assert.equal(await enhancer.firstFrame, true);
  enhancer.stop();
  assert.ok(f.device.resources.every(texture => texture.destroyed === 1));
});

for (const failure of ["compile", "validation", "descriptor"]) {
  test("rejecting an Apple " + failure + " keeps the stock half-precision quality pipeline", async t => {
    const f = appleEnvironment(t);
    let rejected = 0;
    if (failure === "validation") f.device.popErrorScope = async () => { rejected++; return new Error("validation"); };
    else f.device.createComputePipelineAsync = function(desc) {
      if (desc.compute.module.code.includes("bank1")) {
        rejected++;
        if (failure === "descriptor") throw new TypeError("unsupported descriptor");
        return Promise.reject(Object.assign(new Error("unsupported kernel"), { name: "GPUPipelineError" }));
      }
      return Promise.resolve(this.createComputePipeline(desc));
    };
    const enhancer = await startAnime4K({ ...f, mode: "quality" });
    f.cleanups.push(enhancer.stop);
    await new Promise(setImmediate);
    assert.ok(rejected > 0);
    assert.equal(f.device.submissions, 1);
    assert.equal(f.device.passes.filter(p => p.type === "compute").length, 38);
    assert.ok(f.device.shaders.filter(s => s.label?.endsWith(": conv2dModule")).every(s => s.code.includes("enable f16;")));
    f.device.completions.shift()();
    assert.equal(await enhancer.firstFrame, true);
    enhancer.stop();
    assert.ok(f.device.resources.every(texture => texture.destroyed === 1));
  });
}

test("a superseded startup does not allocate or submit a graph", async t => {
  const f = environment(t);
  const abort = new AbortController();
  const pending = startAnime4K({ ...f, mode: "quality", signal: abort.signal });
  abort.abort();
  await assert.rejects(pending, { name: "AbortError" });
  assert.equal(f.device.resources.length, 0);
  assert.equal(f.device.submissions, 0);
  assert.equal(f.video.callbacks.size, 0);
});
