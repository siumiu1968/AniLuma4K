// AniLuma4K. The media element owns decode, playback, audio and seeking.
// This controller only attaches presentation layers to its parent.
import { anime4kModes, startAnime4K } from "./anime4k.js";
import { startAiHdr } from "./aiHdrRenderer.js";
import { readAiHdrEnvironment } from "./aiHdrCapabilities.js";
import { recoverPlaybackGpu } from "./playbackGpu.js";

const owners = new WeakSet();

export function getCapabilities() {
  const webgpu = Boolean(globalThis.isSecureContext && globalThis.navigator?.gpu);
  const callbacks = typeof globalThis.HTMLVideoElement?.prototype.requestVideoFrameCallback === "function";
  return {
    upscale: webgpu && callbacks,
    hdr: webgpu && callbacks && typeof globalThis.Worker === "function" && readAiHdrEnvironment().available,
  };
}

function validateMode(mode) {
  if (typeof mode !== "string" || (mode !== "off" && !Object.hasOwn(anime4kModes, mode))) {
    throw new RangeError("Expected off, fast, balanced or quality");
  }
}

function validateStrength(percent) {
  if (!Number.isFinite(percent) || percent < 0 || percent > 100) {
    throw new RangeError("HDR strength must be a number between 0 and 100");
  }
}

function layer(container) {
  const canvas = container.ownerDocument.createElement("canvas");
  canvas.setAttribute("aria-hidden", "true");
  Object.assign(canvas.style, {
    position: "absolute", inset: "0", width: "100%", height: "100%",
    objectFit: "contain", pointerEvents: "none", opacity: "0",
  });
  container.append(canvas);
  return canvas;
}

export function createEnhancer(video, {
  mode = "quality", hdrStrength = 0, getStreamRange, onChange, onError,
} = {}) {
  validateMode(mode);
  validateStrength(hdrStrength);
  for (const [name, callback] of Object.entries({ getStreamRange, onChange, onError })) {
    if (callback !== undefined && typeof callback !== "function") throw new TypeError(name + " must be a function");
  }
  const container = video?.parentElement;
  if (video?.localName !== "video" || !container) throw new TypeError("Mount a video element in a positioned container first");
  if (owners.has(video)) throw new Error("This video already has an active AniLuma4K controller");
  owners.add(video);

  let current, cancelRecovery, destroyed = false;
  let status = Object.freeze({ mode: "off", hdr: false });
  function notify(callback, ...args) {
    if (callback) queueMicrotask(() => { if (!destroyed) callback(...args); });
  }
  function publish() {
    const activeMode = current?.mode ?? "off";
    const hdr = Boolean(current?.hdr?.ready);
    if (current?.sdrLayer) current.sdrLayer.style.opacity = activeMode !== "off" && !hdr ? "1" : "0";
    if (current?.hdr?.canvas) current.hdr.canvas.style.opacity = hdr ? "1" : "0";
    if (activeMode === status.mode && hdr === status.hdr) return;
    status = Object.freeze({ mode: activeMode, hdr });
    notify(onChange, status);
  }

  function stopHdr(run) {
    const hdr = run?.hdr;
    if (!hdr) return;
    run.hdr = null;
    hdr.abort.abort();
    hdr.canvas.remove();
  }

  function clear() {
    cancelRecovery?.();
    cancelRecovery = undefined;
    const run = current;
    current = null;
    stopHdr(run);
    run?.startup?.abort();
    run?.upscaler?.stop();
    run?.sdrLayer?.remove();
    publish();
  }

  function failed(run, reason, feature) {
    if (run !== current) return;
    if (feature === "hdr") {
      stopHdr(run);
      run.upscaler?.refreshPresentation();
    } else {
      stopHdr(run);
      run.upscaler?.stop();
      run.sdrLayer?.remove();
      run.mode = "off";
      run.failed = true;
    }
    publish();
    notify(onError, reason, feature);
    // Retry a lost device at most once per 30 seconds. Never reload or seek
    // an embedder's video, even if a decoder error also needs attention.
    cancelRecovery ??= recoverPlaybackGpu(video, reason, restart, restart);
  }

  async function attachHdr(run) {
    if (run !== current || run.failed || !hdrStrength || run.hdr || (mode !== "off" && !run.upscaler)) return;
    const hdr = { abort: new AbortController(), canvas: layer(container), ready: false };
    run.hdr = hdr;
    const handleError = reason => { if (run.hdr === hdr) failed(run, reason, "hdr"); };
    try {
      hdr.renderer = await startAiHdr({
        video, canvas: hdr.canvas, signal: hdr.abort.signal, anime4k: run.upscaler,
        getStreamRange, getStrength: () => hdrStrength, onError: handleError,
        onReady() {
          if (run === current && run.hdr === hdr) {
            hdr.ready = true;
            publish();
          }
        },
      });
      if (run !== current || run.hdr !== hdr) hdr.renderer.stop();
    } catch (reason) { handleError(reason); }
  }

  async function start() {
    if (destroyed || current || video.error || video.seeking || video.readyState < 2
        || !video.videoWidth || (mode === "off" && hdrStrength === 0)) return;
    const run = { mode: "off" };
    current = run;
    try {
      if (/^(PQ|HLG)$/i.test(getStreamRange?.() || "")) {
        throw Object.assign(new Error("The stream already carries HDR"), { code: "native-hdr" });
      }
      if (!getCapabilities().upscale) throw new Error("WebGPU and video frame callbacks are required in a secure context");
      if (mode !== "off") {
        run.startup = new AbortController();
        run.sdrLayer = layer(container);
        const upscaler = await startAnime4K({
          video, container, canvas: run.sdrLayer, mode, signal: run.startup.signal,
          isHdrActive: () => Boolean(run.hdr?.ready),
          onError: reason => failed(run, reason, "upscale"),
          onOutputChange(output) {
            if (run !== current || run.failed) return;
            run.mode = output.mode;
            publish();
          },
        });
        if (run !== current || run.failed) { upscaler.stop(); return; }
        run.upscaler = upscaler;
      }
      await attachHdr(run);
    } catch (reason) { failed(run, reason, mode === "off" ? "hdr" : "upscale"); }
  }

  function restart() {
    clear();
    void start();
  }
  const events = { emptied: clear, loadstart: clear, error: clear, loadeddata: start, canplay: start, playing: start, seeked: start };
  for (const [name, handler] of Object.entries(events)) video.addEventListener(name, handler);
  void start();

  return {
    get status() { return status; },
    setMode(next) {
      validateMode(next);
      if (destroyed || next === mode) return;
      mode = next;
      restart();
    },
    setHdrStrength(next) {
      validateStrength(next);
      if (destroyed || next === hdrStrength) return;
      hdrStrength = next;
      if (!current) { void start(); return; }
      if (!next) {
        stopHdr(current);
        publish();
      } else if (!current.hdr) void attachHdr(current);
      else current.hdr.renderer?.refresh();
    },
    retry() { if (!destroyed) restart(); },
    destroy() {
      if (destroyed) return;
      destroyed = true;
      for (const [name, handler] of Object.entries(events)) video.removeEventListener(name, handler);
      clear();
      owners.delete(video);
    },
  };
}
