import { createAnime4KFrameLoop } from "./anime4kFrameLoop.js";
import { acquirePlaybackGpu } from "./playbackGpu.js";
import { isSafariBrowser } from "./browser.js";
import { aiHdrDisplayAvailable, classifyAiHdrInput, HDR_DISPLAY_QUERY, normalizeAiHdrStrength } from "./aiHdrSupport.js";
import { ensureAiHdrCapabilities, forgetAiHdrCapabilities, HDR_GAMUT_QUERY } from "./aiHdrCapabilities.js";

const SAMPLE_MS = 1800;
const MODEL_TIMEOUT_MS = 10000;
export const aiHdrShaderSource = (shared, colourSpace = "display-p3") => /* wgsl */ `
struct Vertex { @builtin(position) position: vec4f, @location(0) uv: vec2f };
@vertex fn vs(@builtin(vertex_index) index: u32) -> Vertex {
  let pos = array<vec2f, 3>(vec2f(-1,-1), vec2f(3,-1), vec2f(-1,3))[index];
  return Vertex(vec4f(pos,0,1), vec2f((pos.x+1.0)*0.5,(1.0-pos.y)*0.5));
}
@group(0) @binding(0) var linearSampler: sampler;
@group(0) @binding(1) var frame: ${shared ? "texture_2d<f32>" : "texture_external"};
@group(0) @binding(2) var lut: texture_3d<f32>;
@group(0) @binding(3) var<uniform> strength: f32;
fn decodeTransfer(code: vec3f) -> vec3f {
  return select(pow((code + 0.055) / 1.055, vec3f(2.4)), code / 12.92, code <= vec3f(0.04045));
}
fn encodeTransfer(linear: vec3f) -> vec3f {
  return select(1.055 * pow(linear, vec3f(1.0 / 2.4)) - 0.055, 12.92 * linear, linear <= vec3f(0.0031308));
}
fn srgbToLinearP3(code: vec3f) -> vec3f {
  let rgb = decodeTransfer(code);
  return vec3f(dot(rgb, vec3f(0.82246197, 0.17753803, 0.0)),
               dot(rgb, vec3f(0.03319420, 0.96680580, 0.0)),
               dot(rgb, vec3f(0.01708263, 0.07239744, 0.91051993)));
}
fn outputLinear(p3: vec3f) -> vec3f {
  ${colourSpace === "srgb" ? `return vec3f(dot(p3, vec3f(1.224940175, -0.224940175, 0.0)),
    dot(p3, vec3f(-0.042056956, 1.042056956, 0.0)),
    dot(p3, vec3f(-0.019637553, -0.078636045, 1.098273598)));` : "return p3;"}
}
fn preserveSourceColour(base: vec3f, colourIn: vec3f) -> vec3f {
  let weights = ${colourSpace === "srgb" ? "vec3f(.21263901, .71516868, .07219231)" : "vec3f(.22897456, .69173852, .07928691)"};
  let sourceY = dot(base, weights);
  let y = dot(colourIn, weights);
  var colour = colourIn;
  if (sourceY > 1e-6 && y > 1e-6) {
    let sourceD = base / sourceY - vec3f(1.0);
    var d = colour / y - vec3f(1.0);
    let sourceC = length(sourceD);
    let c = length(d);
    if (sourceC < .02) { d = mix(sourceD, d, sourceC / .02); }
    else if (c < sourceC) {
      d = mix(sourceD, d * (sourceC / max(c, 1e-6)), clamp(c / (sourceC * .5), 0.0, 1.0));
      d *= sourceC / max(length(d), 1e-6);
    }
    colour = vec3f(y) + d * y;
  }
  // Preserve colour through temporal/interpolation/strength mixing, then fit gamut.
  let delta = colour - vec3f(y);
  var fit = 1.0;
  for (var c = 0; c < 3; c++) {
    if (delta[c] > 1e-10) { fit = min(fit, (1.55 - y) / delta[c]); }
    else if (delta[c] < -1e-10) { fit = min(fit, y / -delta[c]); }
  }
  return vec3f(y) + delta * max(0.0, fit);
}
@fragment fn fs(@location(0) uv: vec2f) -> @location(0) vec4f {
  let source = clamp(${shared ? "textureSample" : "textureSampleBaseClampToEdge"}(frame, linearSampler, uv).rgb, vec3f(0), vec3f(1));
  let n = vec3f(textureDimensions(lut));
  let coordinates = (source * (n - 1.0) + 0.5) / n;
  let hdr = textureSample(lut, linearSampler, coordinates).rgb;
  let sdr = srgbToLinearP3(source);
  let mixed = mix(sdr, decodeTransfer(hdr), clamp(strength, 0.0, 1.0));
  return vec4f(encodeTransfer(preserveSourceColour(outputLinear(sdr), outputLinear(mixed))), 1.0);
}`;

function fail(code) { return Object.assign(new Error(code), { code }); }

export async function startAiHdr({ video, canvas, signal, getStreamRange, getStrength, onReady, onError, anime4k }) {
  let gpu;
  const deviceError = () => error(fail("gpu-error"));
  let closed = false, device, context, texture, loop, worker, pending, timer, seekListener, detachPresenter, initialized = false;
  let strengthBuffer, writtenStrength, sharedFrame, lutView, redrawRequest = null;
  let outputColourSpace, pipeline, bindingLayout, colourRevision = 0;
  const strengthData = new Float32Array(1);
  let lastSampleAt = -Infinity, sequence = 0, seekRevision = 0;
  let slowSince = null;
  const display = matchMedia(HDR_DISPLAY_QUERY);
  const gamut = matchMedia(HDR_GAMUT_QUERY);
  const stop = () => {
    if (closed) return;
    closed = true;
    clearTimeout(timer);
    if (redrawRequest !== null) cancelAnimationFrame(redrawRequest);
    pending?.reject(fail("cancelled"));
    pending = null;
    signal?.removeEventListener("abort", stop);
    display.removeEventListener("change", displayChanged);
    gamut.removeEventListener("change", displayChanged);
    window.removeEventListener("focus", displayChanged);
    document.removeEventListener("visibilitychange", displayChanged);
    if (seekListener) video.removeEventListener("seeked", seekListener);
    detachPresenter?.();
    if (anime4k) canvas.style.removeProperty("visibility");
    loop?.stop();
    worker?.terminate();
    texture?.destroy();
    strengthBuffer?.destroy();
    sharedFrame = undefined;
    context?.unconfigure();
    if (gpu) {
      device.removeEventListener("uncapturederror", deviceError);
      gpu.release();
    }
  };
  const error = (reason) => {
    if (closed) return;
    if (["gpu-error", "device-lost"].includes(reason?.code)) forgetAiHdrCapabilities();
    stop();
    onError?.(reason);
  };
  const displayChanged = () => {
    const revision = ++colourRevision;
    if (!aiHdrDisplayAvailable()) { error(fail("display")); return; }
    const next = gamut.matches ? "display-p3" : "srgb";
    if (!bindingLayout || next === outputColourSpace || closed) return;
    // Compile first, then switch the shader and canvas together between frames.
    // Moving between HDR monitors must not discard the video/model or strength.
    void ensureAiHdrCapabilities({ device, signal }).then(async () => {
      const module = device.createShaderModule({ code: aiHdrShaderSource(Boolean(anime4k), next) });
      const replacement = await device.createRenderPipelineAsync({ layout: "auto",
        vertex: { module, entryPoint: "vs" }, fragment: { module, entryPoint: "fs", targets: [{ format: "rgba16float" }] } });
      if (closed || signal?.aborted || revision !== colourRevision) return;
      context.configure({ device, format: "rgba16float", colorSpace: next,
        alphaMode: "opaque", toneMapping: { mode: "extended" } });
      pipeline = replacement;
      bindingLayout = replacement.getBindGroupLayout(0);
      outputColourSpace = next;
      if (video.paused || video.ended) { if (anime4k) anime4k.refreshPresentation(); else loop?.refresh(); }
    }).catch(error);
  };
  const check = () => { if (closed || signal?.aborted) throw fail("cancelled"); };
  const checkSource = () => {
    let frame;
    try { frame = new VideoFrame(video, { timestamp: Math.round(video.currentTime * 1e6) }); }
    catch { throw fail("source-access"); }
    try {
      const kind = classifyAiHdrInput(frame.colorSpace, getStreamRange?.());
      if (kind !== "sdr") throw fail(kind);
    } finally { frame.close(); }
  };

  try {
    if (!aiHdrDisplayAvailable()) throw fail("display");
    if (!video?.videoWidth || video.readyState < 2 || !canvas) throw fail("source-access");
    check();
    checkSource();
    signal?.addEventListener("abort", stop, { once: true });
    display.addEventListener("change", displayChanged);
    gamut.addEventListener("change", displayChanged);
    window.addEventListener("focus", displayChanged);
    document.addEventListener("visibilitychange", displayChanged);
    if (anime4k) {
      device = anime4k.getPresentationDevice();
      if (!device) throw fail("device-lost");
    } else {
      gpu = await acquirePlaybackGpu(video, error);
      device = gpu.device;
      if (closed) { gpu.release(); check(); }
      device.addEventListener("uncapturederror", deviceError);
    }
    const environment = await ensureAiHdrCapabilities({ device, signal });
    const colourSpace = environment.p3 ? "display-p3" : "srgb";
    outputColourSpace = colourSpace;
    check();
    context = canvas.getContext("webgpu");
    if (!context) throw fail("display");
    let pipelineReady, configurationError;
    // Scope setup errors before the shared device continues drawing Anime4K.
    device.pushErrorScope("validation");
    try {
      context.configure({ device, format: "rgba16float", colorSpace: colourSpace, alphaMode: "opaque", toneMapping: { mode: "extended" } });
      if (context.getConfiguration()?.toneMapping?.mode !== "extended") throw fail("display");
      const shader = device.createShaderModule({ code: aiHdrShaderSource(Boolean(anime4k), colourSpace) });
      pipelineReady = device.createRenderPipelineAsync({ layout: "auto", vertex: { module: shader, entryPoint: "vs" },
        fragment: { module: shader, entryPoint: "fs", targets: [{ format: "rgba16float" }] } });
    } finally { configurationError = device.popErrorScope(); }
    const [initialPipeline, validationError] = await Promise.all([pipelineReady, configurationError]);
    pipeline = initialPipeline;
    if (validationError) throw fail("gpu-error");
    check();
    bindingLayout = pipeline.getBindGroupLayout(0);
    strengthBuffer = device.createBuffer({ size: strengthData.byteLength, usage: GPUBufferUsage.UNIFORM | GPUBufferUsage.COPY_DST });
    const sampler = device.createSampler({ minFilter: "linear", magFilter: "linear" });
    const thumbnail = document.createElement("canvas");
    thumbnail.width = 128;
    thumbnail.height = Math.min(256, Math.max(64, Math.round(128 * video.videoHeight / video.videoWidth)));
    const capture = thumbnail.getContext("2d", { willReadFrequently: true, alpha: false });
    if (!capture) throw fail("source-access");
    worker = new Worker(new URL("./aiHdrModel.worker.js", import.meta.url), { type: "module" });
    worker.onmessage = ({ data }) => {
      if (closed || !pending || pending.id !== data.id) return;
      const job = pending;
      pending = null;
      clearTimeout(timer);
      if (data.error) job.reject(fail("model-error"));
      else job.resolve(data);
    };
    worker.onerror = () => error(fail("model-error"));

    const updateLut = async () => {
      checkSource();
      lastSampleAt = performance.now();
      const revision = seekRevision;
      const { width, height } = thumbnail;
      let rgba;
      try {
        capture.drawImage(video, 0, 0, width, height);
        rgba = capture.getImageData(0, 0, width, height).data.buffer;
      } catch { throw fail("source-access"); }
      const id = ++sequence;
      const result = await new Promise((resolve, reject) => {
        pending = { id, resolve, reject };
        timer = setTimeout(() => error(fail("model-timeout")), MODEL_TIMEOUT_MS);
        worker.postMessage({ id, revision, width, height, rgba }, [rgba]);
      });
      check();
      if (seekRevision !== revision) { lastSampleAt = -Infinity; return; }
      const { size, lut } = result;
      if (![17, 33].includes(size) || !(lut instanceof ArrayBuffer) || lut.byteLength !== 8 * size ** 3) throw fail("model-error");
      if (!texture) texture = device.createTexture({ dimension: "3d", size: [size, size, size], format: "rgba16float",
        usage: GPUTextureUsage.TEXTURE_BINDING | GPUTextureUsage.COPY_DST });
      if (texture.width !== size) throw fail("model-error");
      device.queue.writeTexture({ texture }, lut, { bytesPerRow: size * 8, rowsPerImage: size }, [size, size, size]);
    };

    seekListener = () => { seekRevision += 1; lastSampleAt = -Infinity; };
    video.addEventListener("seeked", seekListener);
    await updateLut();
    check();
    const refreshLut = () => {
      // HLS can switch to a native HDR rendition while the same URL is playing.
      if (/^(PQ|HLG)$/i.test(getStreamRange?.() || "")) throw fail("native-hdr");
      // A strength change while paused can repaint the current frame without
      // running the model. A seek clears the sample time and still needs a LUT.
      if ((video.paused || video.ended) && lastSampleAt !== -Infinity) return;
      if (!pending && performance.now() - lastSampleAt >= SAMPLE_MS) void updateLut().then(() => {
        if (!closed && (video.paused || video.ended)) {
          if (anime4k) anime4k.refreshPresentation();
          else loop?.refresh();
        }
      }).catch(error);
    };
    const recordFrame = (encoder, source, width, height) => {
      if (canvas.width !== width) canvas.width = width;
      if (canvas.height !== height) canvas.height = height;
      const strength = normalizeAiHdrStrength(getStrength?.());
      if (strength !== writtenStrength) {
        strengthData[0] = strength;
        device.queue.writeBuffer(strengthBuffer, 0, strengthData);
        writtenStrength = strength;
      }
      // The shared CNN texture changes on a graph rebuild and the layout on
      // a display change. A standalone external texture expires every frame.
      lutView ??= texture.createView();
      const reuse = sharedFrame && sharedFrame.view === source && sharedFrame.layout === bindingLayout;
      const bindings = reuse ? sharedFrame.bindings : device.createBindGroup({ layout: bindingLayout, entries: [
        { binding: 0, resource: sampler }, { binding: 1, resource: source }, { binding: 2, resource: lutView },
        { binding: 3, resource: { buffer: strengthBuffer } },
      ] });
      if (sharedFrame && !reuse) {
        sharedFrame.layout = bindingLayout;
        sharedFrame.bindings = bindings;
      }
      const pass = encoder.beginRenderPass({ colorAttachments: [{ view: context.getCurrentTexture().createView(),
        clearValue: [0, 0, 0, 1], loadOp: "clear", storeOp: "store" }] });
      pass.setPipeline(pipeline); pass.setBindGroup(0, bindings); pass.draw(3); pass.end();
    };
    const finishFrame = () => {
      if (!closed && !initialized) { initialized = true; onReady?.(); }
    };
    const refresh = () => {
      // During playback the next decoded frame reads the updated strength.
      if (closed || !(video.paused || video.ended)) return;
      if (!anime4k) { loop?.refresh(); return; }
      if (!sharedFrame || redrawRequest !== null) return;
      redrawRequest = requestAnimationFrame(() => {
        redrawRequest = null;
        if (closed || document.hidden || video.seeking || !(video.paused || video.ended)
            || anime4k.getPresentationDevice() !== device || !sharedFrame) return;
        try {
          // The Anime4K pass already produced this paused frame. Reuse it
          // and repaint only HDR instead of running the CNN or model again.
          const { view, width, height } = sharedFrame;
          const encoder = device.createCommandEncoder();
          recordFrame(encoder, view, width, height);
          device.queue.submit([encoder.finish()]);
        } catch (reason) { error(reason); }
      });
    };
    if (anime4k) {
      detachPresenter = anime4k.setExtraPresenter(({ encoder, texture: source, width, height }) => {
        if (closed) return;
        try {
          refreshLut();
          if (!texture || !width || !height) return;
          // This callback must not invalidate Anime4K's own presentation pass.
          if (source.format !== "rgba16float" || source.dimension !== "2d" || source.sampleCount !== 1
              || source.depthOrArrayLayers !== 1 || !(source.usage & GPUTextureUsage.TEXTURE_BINDING)) throw fail("gpu-error");
          if (sharedFrame?.texture !== source) {
            sharedFrame = { texture: source, view: source.createView(), width, height };
          }
          recordFrame(encoder, sharedFrame.view, width, height);
          return () => { try { finishFrame(); } catch (reason) { error(reason); } };
        } catch (reason) {
          queueMicrotask(() => error(reason));
        }
      }, (showOriginal) => {
        // Keep the stale HDR frame out of the way so native playback can continue.
        canvas.style.visibility = showOriginal ? "hidden" : "";
      });
      return { stop, refresh };
    }
    loop = createAnime4KFrameLoop({ video, onError: error, reserveCompositor: isSafariBrowser(), async renderFrame() {
      refreshLut();
      const { videoWidth: width, videoHeight: height } = video;
      if (!texture || !width || !height) return { skipped: true };
      const start = performance.now();
      const external = device.importExternalTexture({ source: video, colorSpace: "srgb" });
      const encoder = device.createCommandEncoder();
      recordFrame(encoder, external, width, height);
      device.queue.submit([encoder.finish()]);
      await device.queue.onSubmittedWorkDone();
      if (closed) return { skipped: true };
      if (performance.now() - start > 55 && !video.paused) {
        slowSince ??= start;
        if (start - slowSince > 1800) throw fail("performance");
      } else slowSince = null;
      finishFrame();
    } });
    return { stop, refresh };
  } catch (reason) {
    if (["gpu-error", "device-lost"].includes(reason?.code)) forgetAiHdrCapabilities();
    stop();
    throw reason;
  }
}
