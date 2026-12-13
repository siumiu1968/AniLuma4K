import { isSafariBrowser } from "./browser.js";
import { createAnime4KFrameLoop } from "./anime4kFrameLoop.js";
import { anime4kHalfPrecisionShader } from "./anime4kPrecision.js";
import { createAppleModeA } from "./anime4kApple.js";
import { createAnime4KResourceCache } from "./anime4kResourceCache.js";
import { acquirePlaybackGpu } from "./playbackGpu.js";

export const anime4kModes = {
  fast: { pipeline: "fast", maxScale: 2, maxWidth: 1920, maxHeight: 1080, pixelRatio: 1 },
  balanced: { pipeline: "balanced", maxScale: 2, maxWidth: 2560, maxHeight: 1440, pixelRatio: 1.5 },
  quality: { pipeline: "quality", maxScale: 2, maxWidth: 3840, maxHeight: 2160, pixelRatio: 2 },
};

export function detectAnime4KSupport() {
  const mobile = window.matchMedia?.("(max-width: 767px), (pointer: coarse)").matches;
  return {
    available: Boolean(window.isSecureContext && navigator.gpu && HTMLVideoElement.prototype.requestVideoFrameCallback),
    secure: window.isSecureContext,
    webgpu: Boolean(navigator.gpu),
    frameCallback: Boolean(HTMLVideoElement.prototype.requestVideoFrameCallback),
    mobile,
  };
}

function even(value) {
  return Math.max(2, Math.round(value / 2) * 2);
}

// Sustained overload chooses fewer CNN passes, never fewer source pixels.
// The budget already accounts for sustained headroom and failed promotions.
// Capping it at the previous graph would prevent recovery for the whole episode.
export function selectAnime4KPipeline(requested, budget) {
  if (requested === "fast" || budget < 0.7) return "fast";
  if (requested === "balanced" || budget < 0.999) return "balanced";
  return "quality";
}

export function calculateAnime4KTargetSize(video, container, config) {
  const nativeWidth = Math.max(1, video.videoWidth);
  const nativeHeight = Math.max(1, video.videoHeight);
  const aspectRatio = nativeWidth / nativeHeight;
  const bounds = container?.getBoundingClientRect?.() || video.getBoundingClientRect();
  const pixelRatio = Math.min(window.devicePixelRatio || 1, config.pixelRatio);
  const boxWidth = Math.max(2, (bounds.width || window.innerWidth) * pixelRatio);
  const boxHeight = Math.max(2, (bounds.height || window.innerHeight) * pixelRatio);
  let fittedWidth = boxWidth;
  let fittedHeight = fittedWidth / aspectRatio;
  if (fittedHeight > boxHeight) {
    fittedHeight = boxHeight;
    fittedWidth = fittedHeight * aspectRatio;
  }

  const displayScale = Math.min(fittedWidth / nativeWidth, fittedHeight / nativeHeight);
  const widthLimitScale = Math.max(1, config.maxWidth / nativeWidth);
  const heightLimitScale = Math.max(1, config.maxHeight / nativeHeight);
  const scale = Math.max(1, Math.min(displayScale, config.maxScale, widthLimitScale, heightLimitScale));
  return {
    width: even(nativeWidth * scale),
    height: even(nativeHeight * scale),
  };
}

const presentationShader = `
struct VertexOutput {
  @builtin(position) position: vec4f,
  @location(0) uv: vec2f,
};
@vertex fn vertexMain(@builtin(vertex_index) index: u32) -> VertexOutput {
  let positions = array<vec2f, 3>(vec2f(-1, -1), vec2f(3, -1), vec2f(-1, 3));
  let position = positions[index];
  var output: VertexOutput;
  output.position = vec4f(position, 0, 1);
  output.uv = vec2f((position.x + 1) * 0.5, (1 - position.y) * 0.5);
  return output;
}
@group(0) @binding(0) var imageSampler: sampler;
@group(0) @binding(1) var imageTexture: texture_2d<f32>;
@fragment fn fragmentMain(input: VertexOutput) -> @location(0) vec4f {
  return textureSample(imageTexture, imageSampler, input.uv);
}`;

const compiledAnime4KResources = new WeakMap();

// The library stores each compute pipeline as an opaque handle and passes it
// to setPipeline. Resolve asynchronous handles there without modifying its
// layer objects. Render passes use the regular encoder directly.
function anime4kEncoder(encoder, compiled) {
  if (!compiled.size) return encoder;
  return {
    beginRenderPass: descriptor => encoder.beginRenderPass(descriptor),
    beginComputePass(descriptor) {
      const pass = encoder.beginComputePass(descriptor);
      return {
        setPipeline: handle => pass.setPipeline(compiled.get(handle) ?? handle),
        setBindGroup: (...args) => pass.setBindGroup(...args),
        dispatchWorkgroups: (...args) => pass.dispatchWorkgroups(...args),
        end: () => pass.end(),
      };
    },
  };
}

export async function startAnime4K({ video, canvas, container, mode, onError, onOutputChange, signal, isHdrActive = () => false }) {
  signal?.throwIfAborted();
  const support = detectAnime4KSupport();
  if (!support.available) throw new Error("WebGPU and video frame callbacks are required");
  if (!video.videoWidth || !video.videoHeight) throw new Error("The video is not ready");

  const config = anime4kModes[mode] || anime4kModes.balanced;
  const reserveCompositor = isSafariBrowser();
  const imported = await import("anime4k-webgpu");
  signal?.throwIfAborted();
  const module = imported.default?.ModeA ? imported.default : imported;
  let setupLoss;
  let loop;
  const gpu = await acquirePlaybackGpu(video, reason => {
    if (loop) fail(reason);
    else setupLoss = reason;
  });
  if (signal?.aborted) {
    gpu.release();
    signal.throwIfAborted();
  }
  const { device, halfPrecision } = gpu;
  function resourcesFor(useHalf) {
    const cache = createAnime4KResourceCache(device, useHalf ? anime4kHalfPrecisionShader : undefined);
    const resources = { cache, useHalf, apple: useHalf && device.adapterInfo?.vendor === "apple" };
    compiledAnime4KResources.set(device, resources);
    return resources;
  }
  let gpuResources = compiledAnime4KResources.get(device) ?? resourcesFor(halfPrecision);
  let context;
  const target = calculateAnime4KTargetSize(video, container, config);
  let active = true;
  let graph;
  let unavailableFrames = 0;
  let resizeTimer;
  let resizeObserver;
  let requestedTarget = { ...target };
  let presentationPipeline;
  let sampler;
  let extraPresenter;
  let lastHdrFrameTime;
  let isShowingOriginal = false;

  function checkHdrFrame() {
    if (lastHdrFrameTime === undefined || video.seeking || video.readyState < 2) return;
    const tolerance = 0.25 * Math.max(1, video.playbackRate);
    const stale = Math.abs(video.currentTime - lastHdrFrameTime) > tolerance;
    if (stale === isShowingOriginal) return;
    isShowingOriginal = stale;
    extraPresenter?.onPlaybackFallback?.(stale);
  }

  const stop = (discard = false) => {
    if (!active) return;
    active = false;
    video.removeEventListener("timeupdate", checkHdrFrame);
    extraPresenter = undefined;
    loop?.stop();
    clearTimeout(resizeTimer);
    resizeObserver?.disconnect();
    video.removeEventListener("resize", scheduleResize);
    window.removeEventListener("resize", scheduleResize);
    device.removeEventListener("uncapturederror", handleGPUError);
    graph?.resources.forEach((resource) => resource.destroy());
    context?.unconfigure();
    gpu.release(discard);
    canvas.width = 1;
    canvas.height = 1;
  };
  const fail = (reason) => {
    if (!active) return;
    stop(true);
    onError?.(reason);
  };
  function handleGPUError(event) { fail(event.error || new Error("WebGPU pipeline error")); }
  function scheduleResize() {
    clearTimeout(resizeTimer);
    resizeTimer = setTimeout(() => {
      if (!active) return;
      const next = calculateAnime4KTargetSize(video, container, config);
      if (next.width === requestedTarget.width && next.height === requestedTarget.height &&
          video.videoWidth === graph?.native.width && video.videoHeight === graph?.native.height) return;
      requestedTarget = next;
      loop?.refresh();
    }, 120);
  }

  function buildGraph(scale) {
    const native = { width: video.videoWidth, height: video.videoHeight };
    const pipeline = selectAnime4KPipeline(config.pipeline, scale);
    // The uploaded frame and every CNN input retain their original detail.
    // Keep the chosen display resolution even when using a lighter model.
    const output = {
      width: Math.max(native.width, requestedTarget.width),
      height: Math.max(native.height, requestedTarget.height),
    };
    const key = `${native.width}:${native.height}:${output.width}:${output.height}:${pipeline}`;
    if (graph?.key === key) return;
    graph?.resources.forEach((resource) => resource.destroy());
    const resources = [];
    const compiled = new Map();
    // The library does not expose disposal, including intermediate CNN textures.
    const trackedDevice = new Proxy(device, {
      get(object, property) {
        if (gpuResources.cache.supports(property)) return descriptor => {
          const resource = gpuResources.cache.create(property, descriptor);
          if (resource instanceof Promise) compiled.set(resource, null);
          return resource;
        };
        if (property === "createTexture" || property === "createBuffer") return (...args) => {
          const resource = object[property](...args);
          resources.push(resource);
          return resource;
        };
        const value = Reflect.get(object, property, object);
        return typeof value === "function" ? value.bind(object) : value;
      },
    });
    graph = { key, resources, native, pipeline, pipelines: [], compiled, presented: false };
    graph.input = trackedDevice.createTexture({
      size: [native.width, native.height], format: "rgba16float",
      usage: GPUTextureUsage.TEXTURE_BINDING | GPUTextureUsage.COPY_DST | GPUTextureUsage.RENDER_ATTACHMENT,
    });
    let currentTexture = graph.input;
    const add = (Pipeline, options = {}) => {
      const pipeline = new Pipeline({ device: trackedDevice, inputTexture: currentTexture, ...options });
      graph.pipelines.push(pipeline);
      currentTexture = pipeline.getOutputTexture();
    };
    let validation;
    if (pipeline === "quality") {
      if (gpuResources.apple) {
        device.pushErrorScope("validation");
        let setupError;
        try {
          const optimized = createAppleModeA(module.ModeA, trackedDevice, currentTexture, native, output);
          if (optimized) {
            graph.apple = true;
            graph.pipelines.push(optimized);
            currentTexture = optimized.getOutputTexture();
          }
        } catch (reason) {
          // Some implementations reject an unsupported descriptor immediately.
          // Settle any earlier pipeline jobs before discarding this graph.
          graph.apple = true;
          setupError = reason;
        } finally {
          validation = device.popErrorScope().then(error => {
            if (setupError || error) throw setupError || error;
          });
        }
      }
      if (!graph.apple) add(module.ModeA, { nativeDimensions: native, targetDimensions: output });
    } else {
      const shouldUpscale = output.width > native.width * 1.2 && output.height > native.height * 1.2;
      add(module.ClampHighlights);
      if (pipeline === "balanced" || !shouldUpscale) add(module.CNNM);
      if (shouldUpscale) add(module.CNNx2M);
    }
    graph.outputTexture = currentTexture;
    graph.bindGroup = device.createBindGroup({
      layout: presentationPipeline.getBindGroupLayout(0),
      entries: [{ binding: 0, resource: sampler }, { binding: 1, resource: currentTexture.createView() }],
    });
    Object.assign(target, output);
    canvas.width = output.width;
    canvas.height = output.height;
    const pending = Array.from(compiled.keys(), async handle => {
      compiled.set(handle, await handle);
    });
    if (validation) pending.push(validation);
    if (pending.length) return Promise.all(pending);
  }

  try {
    context = canvas.getContext("webgpu");
    if (!context) throw new Error("Cannot create a WebGPU canvas");
    sampler = device.createSampler({ magFilter: "linear", minFilter: "linear" });
    const format = navigator.gpu.getPreferredCanvasFormat();
    context.configure({ device, format, alphaMode: "opaque" });
    const shader = device.createShaderModule({ code: presentationShader });
    presentationPipeline = await device.createRenderPipelineAsync({
      layout: "auto",
      vertex: { module: shader, entryPoint: "vertexMain" },
      fragment: { module: shader, entryPoint: "fragmentMain", targets: [{ format }] },
      primitive: { topology: "triangle-list" },
    });
    if (setupLoss) throw setupLoss;
    signal?.throwIfAborted();
    device.addEventListener("uncapturederror", handleGPUError);
    loop = createAnime4KFrameLoop({
      video, onError: fail, reserveCompositor,
      overloadMessage: reserveCompositor ? "Safari is overloaded. Anime4K has stopped." : undefined,
      async renderFrame(scale) {
        let compiling = buildGraph(scale);
        if (compiling) {
          while (compiling) {
            try {
              await compiling;
              break;
            } catch (reason) {
              if (!active || !gpuResources.useHalf) throw reason;
              // Retry stock ModeA first. Only drop f16 if the driver's stock
              // kernel also fails. Keep the chosen model and source dimensions.
              if (graph.apple) gpuResources.apple = false;
              else if (reason?.name === "GPUPipelineError") gpuResources = resourcesFor(false);
              else throw reason;
              graph.key = "";
              compiling = buildGraph(scale);
            }
          }
          if (!active || video.seeking || video.readyState < 2 || video.videoWidth !== graph.native.width
              || video.videoHeight !== graph.native.height) return { skipped: true };
        }
        const frameTime = video.currentTime;
        try {
          device.queue.copyExternalImageToTexture({ source: video }, { texture: graph.input }, [graph.native.width, graph.native.height]);
        } catch (error) {
          // Chromium can report HAVE_ENOUGH_DATA while the newly selected
          // episode still has no decoded texture. Never retry CORS/device errors.
          if (error?.name !== "OperationError" || !/video element .*back(?:ing)? resource/i.test(error.message)) throw error;
          if (++unavailableFrames > 12) throw new Error("Cannot read decoded video frames", { cause: error });
          return { waitForFrame: true };
        }
        unavailableFrames = 0;
        const encoder = device.createCommandEncoder();
        const layerEncoder = anime4kEncoder(encoder, graph.compiled);
        graph.pipelines.forEach((pipeline) => pipeline.pass(layerEncoder));
        const presenter = extraPresenter;
        const onSubmitted = presenter?.record({ encoder, texture: graph.outputTexture,
          width: target.width, height: target.height });
        // Omit the extra full-resolution swap when HDR owns the screen.
        // Keep SDR available during startup and when HDR cannot record a frame.
        if (!onSubmitted || !isHdrActive()) {
          const pass = encoder.beginRenderPass({ colorAttachments: [{
            view: context.getCurrentTexture().createView(),
            clearValue: { r: 0, g: 0, b: 0, a: 1 }, loadOp: "clear", storeOp: "store",
          }] });
          pass.setPipeline(presentationPipeline);
          pass.setBindGroup(0, graph.bindGroup);
          pass.draw(3);
          pass.end();
        }
        device.queue.submit([encoder.finish()]);
        await device.queue.onSubmittedWorkDone();
        const rebuilt = !graph.presented;
        graph.presented = true;
        if (active && rebuilt) {
          onOutputChange?.({ requested: config.pipeline, mode: graph.pipeline, width: target.width, height: target.height });
        }
        if (active && onSubmitted && extraPresenter === presenter) {
          lastHdrFrameTime = frameTime;
          checkHdrFrame();
          onSubmitted();
        }
        return { rebuilt };
      },
    });
    if (globalThis.ResizeObserver && container) {
      resizeObserver = new ResizeObserver(scheduleResize);
      resizeObserver.observe(container);
    }
    video.addEventListener("resize", scheduleResize);
    window.addEventListener("resize", scheduleResize);
  } catch (reason) {
    stop(!signal?.aborted);
    throw setupLoss || reason;
  }

  return {
    target,
    firstFrame: loop.firstFrame,
    presentationMode: mode,
    getPresentationDevice: () => active ? device : null,
    refreshPresentation: () => loop.refresh(),
    setExtraPresenter(record, onPlaybackFallback) {
      if (!active) throw new Error("Anime4K presentation has stopped");
      const presenter = { record, onPlaybackFallback };
      lastHdrFrameTime = undefined;
      isShowingOriginal = false;
      extraPresenter = presenter;
      // The media clock can advance even when the GPU or video-frame callbacks stall.
      video.addEventListener("timeupdate", checkHdrFrame);
      loop.refresh();
      return () => {
        if (extraPresenter !== presenter) return;
        extraPresenter = undefined;
        video.removeEventListener("timeupdate", checkHdrFrame);
        if (video.paused || video.ended) loop.refresh();
      };
    },
    getPerformanceSnapshot() {
      const { renderScale: processingBudget, ...snapshot } = loop.getPerformanceSnapshot();
      return { ...snapshot, processingBudget, renderScale: 1,
        effectiveMode: graph?.pipeline || config.pipeline,
        sourceWidth: graph?.native.width, sourceHeight: graph?.native.height };
    },
    stop,
  };
}
