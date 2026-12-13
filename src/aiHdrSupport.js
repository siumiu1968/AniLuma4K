import { readAiHdrEnvironment } from "./aiHdrCapabilities.js";
export { HDR_DISPLAY_QUERY } from "./aiHdrCapabilities.js";

export function normalizeAiHdrStrength(percent) {
  return Number.isFinite(percent) ? Math.min(100, Math.max(0, percent)) / 100 : 1;
}

export function aiHdrDisplayAvailable(platform = globalThis) {
  return readAiHdrEnvironment(platform).available;
}

export function classifyAiHdrInput(colorSpace, declaredRange) {
  const range = String(declaredRange || "").toUpperCase();
  const { transfer, primaries } = colorSpace || {};
  if (range === "PQ" || range === "HLG" || transfer === "pq" || transfer === "hlg") return "native-hdr";
  if (range && range !== "SDR") return "unknown-range";
  if (!["bt709", "smpte170m", "iec61966-2-1"].includes(transfer)
      || !["bt709", "smpte170m", "bt470bg"].includes(primaries)) return "unknown-range";
  return "sdr";
}

export function pqToNits(code) {
  const p = Math.pow(Math.min(1, Math.max(0, code)), 32 / 2523);
  return 10000 * Math.pow(Math.max(0, p - 3424 / 4096) / (2413 / 128 - 2392 / 128 * p), 16384 / 2610);
}

function encodeP3(value) {
  return value <= 0.0031308 ? 12.92 * value : 1.055 * Math.pow(value, 1 / 2.4) - 0.055;
}

function decodeSrgb(value) {
  return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
}

const SDR_WHITE_NITS = 100;
const HIGHLIGHT_HEADROOM = 0.45;
const CHANNEL_HEADROOM = 1.55;

// The decoded source is sampled in sRGB. Its lattice coordinates provide the
// original luminance even when the model predicts very bright output. Anchor
// ordinary tones to that luminance and smoothly reserve headroom for highlights.
function displayLuminance(source, model) {
  const anchor = source - 0.1 * Math.max(0, source - model);
  const t = Math.min(1, Math.max(0, (source - 0.55) / 0.43));
  const excess = Math.max(0, model - source);
  return anchor + t * t * (3 - 2 * t) * HIGHLIGHT_HEADROOM * excess / (HIGHLIGHT_HEADROOM + excess);
}

// WebGPU's extended Display P3 canvas takes display-encoded P3. Decode the
// model's absolute Rec.2020 PQ first, then apply one luminance scale to all
// channels. Only colours outside the display gamut need chroma compression.
export function prepareAiHdrLut(pq, previous) {
  const size = Math.round(Math.cbrt(pq.length / 4));
  if (size < 2 || pq.length !== 4 * size ** 3 || (previous && previous.length !== pq.length)) throw new Error("model-output");
  const linearSdr = Float64Array.from({ length: size }, (_, i) => decodeSrgb(i / (size - 1)));
  const out = new Float32Array(pq.length);
  for (let i = 0; i < pq.length; i += 4) {
    if (![pq[i], pq[i + 1], pq[i + 2]].every(Number.isFinite)) throw new Error("model-output");
    const lattice = i / 4;
    const sr = linearSdr[lattice % size], sg = linearSdr[Math.floor(lattice / size) % size];
    const sb = linearSdr[Math.floor(lattice / (size * size))];
    const source = 0.21263901 * sr + 0.71516868 * sg + 0.07219231 * sb;
    const r = pqToNits(pq[i]) / SDR_WHITE_NITS, g = pqToNits(pq[i + 1]) / SDR_WHITE_NITS, b = pqToNits(pq[i + 2]) / SDR_WHITE_NITS;
    const model = 0.26270021 * r + 0.67799807 * g + 0.05930172 * b;
    const target = displayLuminance(source, model);
    let x, y, z;
    if (model > 1e-6) {
      const scale = target / model;
      x = (1.34357825 * r - 0.28217967 * g - 0.06139858 * b) * scale;
      y = (-0.06529745 * r + 1.07578792 * g - 0.01049046 * b) * scale;
      z = (0.00282179 * r - 0.01959849 * g + 1.01677671 * b) * scale;
      const lo = Math.min(x, y, z), hi = Math.max(x, y, z);
      const chroma = Math.min(1, lo < 0 ? target / (target - lo) : 1,
        hi > CHANNEL_HEADROOM ? (CHANNEL_HEADROOM - target) / (hi - target) : 1);
      x = target + (x - target) * chroma;
      y = target + (y - target) * chroma;
      z = target + (z - target) * chroma;
    } else {
      // A near-black prediction has no meaningful hue. Retain the source colour.
      const scale = source ? target / source : 0;
      x = (0.82246197 * sr + 0.17753803 * sg) * scale;
      y = (0.03319420 * sr + 0.96680580 * sg) * scale;
      z = (0.01708263 * sr + 0.07239744 * sg + 0.91051993 * sb) * scale;
    }
    out[i] = encodeP3(Math.max(0, x));
    out[i + 1] = encodeP3(Math.max(0, y));
    out[i + 2] = encodeP3(Math.max(0, z));
    out[i + 3] = 1;
    if (previous) for (let c = 0; c < 3; c += 1) out[i + c] = previous[i + c] * 0.6 + out[i + c] * 0.4;
  }
  return out;
}
