import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { AI_HDR_LUT_SIZE, buildAiHdrLut, encodeAiHdrCondition, readAiHdrWeights } from "../src/aiHdrModel.js";

test("official AGCM condition and colour lattice match PyTorch reference", async () => {
  const file = await readFile(new URL("../src/aiHdrAgcm.bin", import.meta.url));
  const weights = readAiHdrWeights(Uint8Array.from(file).buffer);
  const width = 96, height = 64;
  const rgba = new Uint8Array(width * height * 4);
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      rgba.set([(3 * x + 5 * y) % 256, (7 * x + 11 * y + 19) % 256, (13 * x + 17 * y + 29) % 256, 255], (y * width + x) * 4);
    }
  }
  // Direct output from the upstream eval-mode ConditionNet with AGCM.pth,
  // commit c77ad33a2d186482ef1f4d23990cbf39d8dbd727.
  const expectedFeatures = [0.0088910945, 0.0160102341, 0.0392545275, -0.0209607948, 0.0418342762, 0.0044576745];
  const expectedSamples = [
    [[0, 0, 0], [0.0009786487, 0.0007869457, 0.0019244254]],
    [[16, 0, 0], [0.6052915454, 0.2568455935, 0.1639992148]],
    [[0, 16, 0], [0.3982994556, 0.6613550186, 0.2323856354]],
    [[0, 0, 16], [0.1856293976, 0.1209840477, 0.4784336090]],
    [[16, 16, 16], [0.7583055496, 0.7560894489, 0.7570419312]],
    [[8, 8, 8], [0.4599283934, 0.4590624571, 0.4614434242]],
    [[12, 3, 15], [0.5308556557, 0.3352388740, 0.6331248283]],
    [[1, 6, 3], [0.2767686844, 0.3699473739, 0.2647927999]],
  ];
  const features = encodeAiHdrCondition(weights, rgba, width, height);
  for (const [i, expected] of expectedFeatures.entries()) {
    assert.ok(Math.abs(features[i] - expected) < 2e-6, `condition feature ${i}: ${features[i]}`);
  }
  const size = AI_HDR_LUT_SIZE;
  const lut = buildAiHdrLut(weights, features);
  assert.equal(lut.length, size ** 3 * 4);
  for (const [[r, g, b], values] of expectedSamples) {
    const scale = (size - 1) / 16;
    const offset = 4 * scale * (r + size * (g + size * b));
    for (const [channel, expected] of values.entries()) {
      assert.ok(Math.abs(lut[offset + channel] - expected) < 2e-6, `RGB lattice point ${r},${g},${b} channel ${channel}`);
    }
    assert.equal(lut[offset + 3], 1);
  }
});
