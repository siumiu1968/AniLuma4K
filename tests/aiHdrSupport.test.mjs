import test from "node:test";
import assert from "node:assert/strict";
import { aiHdrDisplayAvailable, classifyAiHdrInput, normalizeAiHdrStrength, pqToNits, prepareAiHdrLut } from "../src/aiHdrSupport.js";

test("HDR strength preserves slider endpoints and defaults to the existing HDR output", () => {
  assert.equal(normalizeAiHdrStrength(undefined), 1);
  assert.equal(normalizeAiHdrStrength(NaN), 1);
  assert.equal(normalizeAiHdrStrength(-5), 0);
  assert.equal(normalizeAiHdrStrength(0), 0);
  assert.equal(normalizeAiHdrStrength(37.5), 0.375);
  assert.equal(normalizeAiHdrStrength(100), 1);
  assert.equal(normalizeAiHdrStrength(140), 1);
});

test("native HDR and unverified sources do not enter the SDR model", () => {
  const sdr = { transfer: "bt709", primaries: "bt709" };
  assert.equal(classifyAiHdrInput(sdr, "SDR"), "sdr");
  assert.equal(classifyAiHdrInput(sdr, "PQ"), "native-hdr");
  assert.equal(classifyAiHdrInput({ ...sdr, transfer: "hlg" }), "native-hdr");
  assert.equal(classifyAiHdrInput({ transfer: null, primaries: null }), "unknown-range");
  assert.equal(classifyAiHdrInput({ ...sdr, primaries: "bt2020" }), "unknown-range");
});

test("HDR requires both display headroom and extended canvas APIs", () => {
  class Canvas { getConfiguration() {} }
  const platform = { navigator: { gpu: {} }, VideoFrame: class {}, GPUCanvasContext: Canvas, matchMedia: () => ({ matches: true }) };
  assert.equal(aiHdrDisplayAvailable(platform), true);
  assert.equal(aiHdrDisplayAvailable({ ...platform, matchMedia: () => ({ matches: false }) }), false);
  assert.equal(aiHdrDisplayAvailable({ ...platform, GPUCanvasContext: undefined }), false);
});

const nitsToPq = (nits) => {
  const x = (nits / 10000) ** (2610 / 16384);
  return ((3424 / 4096 + 2413 / 128 * x) / (1 + 2392 / 128 * x)) ** (2523 / 32);
};
const toLinear = (x) => x <= 0.04045 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4;
const SIZE = 17;
const offset = (r, g, b) => 4 * (r + SIZE * (g + SIZE * b));
const constantLut = (red, green = red, blue = red) => Float32Array.from({ length: 4 * SIZE ** 3 },
  (_, i) => [red, green, blue, 10000][i % 4]).map(nitsToPq);

test("bright model output preserves ordinary tones and reserves bounded HDR for highlights", () => {
  assert.ok(Math.abs(pqToNits(0.5080784215) - 100) < 0.01);
  const p3 = prepareAiHdrLut(constantLut(10000));
  assert.deepEqual(Array.from(p3.slice(0, 4)), [0, 0, 0, 1]);
  for (const n of [4, 8, 12]) assert.ok(Math.abs(p3[offset(n, n, n)] - n / 16) < 1e-6);
  const highlight = offset(14, 14, 14), white = offset(16, 16, 16);
  assert.ok(p3[highlight] > 14 / 16 && p3[white] > p3[highlight] && p3[white] > 1);
  assert.ok(toLinear(p3[white]) < 1.45);
  assert.ok(Math.abs(p3[white] - p3[white + 1]) < 1e-6);
});

test("luminance scaling keeps model colour ratios and fits out-of-gamut samples", () => {
  const p3 = prepareAiHdrLut(constantLut(500, 400, 300));
  const mid = offset(8, 8, 8), bright = offset(14, 14, 14);
  const ratio = (i, channel) => toLinear(p3[i + channel]) / toLinear(p3[i]);
  for (const c of [1, 2]) assert.ok(Math.abs(ratio(mid, c) - ratio(bright, c)) < 1e-6);
  const saturated = prepareAiHdrLut(constantLut(10000, 0, 0));
  assert.ok(saturated.every((x, i) => i % 4 === 3 || (x >= 0 && toLinear(x) <= 1.55 + 1e-6)));
});

test("malformed model lattices fail closed", () => {
  assert.throws(() => prepareAiHdrLut(Float32Array.of(0, 0, 0, 1)), /model-output/);
  const bad = constantLut(100);
  bad[0] = NaN;
  assert.throws(() => prepareAiHdrLut(bad), /model-output/);
});
