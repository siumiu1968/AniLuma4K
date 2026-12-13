export const HDR_DISPLAY_QUERY = "(dynamic-range: high)";
export const HDR_GAMUT_QUERY = "(color-gamut: p3)";

const memory = new WeakMap();
const failure = code => Object.assign(new Error(code), { code });
const matches = (platform, query) => {
  try { return Boolean(platform.matchMedia?.(query).matches); } catch { return false; }
};

// These are current browser/output capabilities, not a panel calibration or a
// measurement of peak nits. Never restore a cached HDR flag onto an SDR display.
export function readAiHdrEnvironment(platform = globalThis) {
  const gpu = Boolean(platform.navigator?.gpu);
  const videoFrame = typeof platform.VideoFrame === "function";
  const extendedCanvas = typeof platform.GPUCanvasContext?.prototype?.getConfiguration === "function";
  const hdrDisplay = matches(platform, HDR_DISPLAY_QUERY);
  const p3 = matches(platform, HDR_GAMUT_QUERY);
  return { available: gpu && videoFrame && extendedCanvas && hdrDisplay,
    gpu, videoFrame, extendedCanvas, hdrDisplay, p3 };
}

// Cache a successful probe only in the current page, without persisting any
// browser details in the host application's storage.
export function forgetAiHdrCapabilities(platform = globalThis) {
  memory.delete(platform);
}

export async function probeAiHdrCanvas(device, platform = globalThis) {
  const canvas = platform.document?.createElement("canvas");
  if (!canvas) throw failure("display");
  canvas.width = canvas.height = 2;
  const context = canvas.getContext("webgpu");
  if (!context) throw failure("display");
  let validation;
  const colourSpace = readAiHdrEnvironment(platform).p3 ? "display-p3" : "srgb";
  device.pushErrorScope("validation");
  try {
    context.configure({ device, format: "rgba16float", colorSpace: colourSpace,
      alphaMode: "opaque", toneMapping: { mode: "extended" } });
    const config = context.getConfiguration();
    if (config?.format !== "rgba16float" || config?.colorSpace !== colourSpace
        || config?.toneMapping?.mode !== "extended") throw failure("display");
    const encoder = device.createCommandEncoder();
    const pass = encoder.beginRenderPass({ colorAttachments: [{
      view: context.getCurrentTexture().createView(), clearValue: [1.125, 1.125, 1.125, 1],
      loadOp: "clear", storeOp: "store",
    }] });
    pass.end();
    device.queue.submit([encoder.finish()]);
  } finally {
    validation = device.popErrorScope();
    context.unconfigure();
    // Consume a rejected error scope even if configuration threw synchronously.
    void validation.catch(() => {});
  }
  if (await validation) throw failure("gpu-error");
  await device.queue.onSubmittedWorkDone();
}

// Only the small validation render is cached. A real playback surface and GPU
// device must still be created normally each time, and failures fall back to SDR.
export async function ensureAiHdrCapabilities({ device, platform = globalThis,
  signal, probe = probeAiHdrCanvas } = {}) {
  const environment = readAiHdrEnvironment(platform);
  if (!environment.available) throw failure("display");
  if (signal?.aborted) throw failure("cancelled");
  const key = device ?? platform.navigator.gpu;
  const previous = memory.get(platform);
  if (previous?.device === key && previous.p3 === environment.p3) return { ...environment, cached: true };
  await probe(device, platform);
  if (signal?.aborted) throw failure("cancelled");
  const current = readAiHdrEnvironment(platform);
  if (!current.available || current.p3 !== environment.p3) throw failure("display");
  memory.set(platform, { device: key, p3: environment.p3 });
  return { ...environment, cached: false };
}
