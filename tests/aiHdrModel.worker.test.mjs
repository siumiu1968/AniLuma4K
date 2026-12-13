import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { AI_HDR_LUT_SIZE, buildAiHdrLut, encodeAiHdrCondition, readAiHdrWeights } from "../src/aiHdrModel.js";
import { prepareAiHdrLut } from "../src/aiHdrSupport.js";

test("HDR worker blends in full precision, transfers only half floats and forgets the old scene on seek", async t => {
  const file = await readFile(new URL("../src/aiHdrAgcm.bin", import.meta.url));
  t.mock.method(globalThis, "fetch", async () => new Response(file));
  const saved = Object.getOwnPropertyDescriptor(globalThis, "self");
  let result;
  globalThis.self = { postMessage(data, transfers) { result = structuredClone(data, { transfer: transfers }); } };
  t.after(() => {
    if (saved) Object.defineProperty(globalThis, "self", saved);
    else delete globalThis.self;
  });
  await import("../src/aiHdrModel.worker.js");
  const weights = readAiHdrWeights(Uint8Array.from(file).buffer);
  const width = 128, height = 72;
  let first, mixed, previous;
  for (const [id, revision] of [0, 0, 1].entries()) {
    const rgba = Uint8Array.from({ length: width * height * 4 }, (_, i) => i % 4 === 3 ? 255 : id === 1 ? 0 : (i * 37) % 256);
    await self.onmessage({ data: { id, revision, width, height, rgba: rgba.buffer } });
    assert.equal(result.id, id);
    assert.equal(result.error, undefined);
    assert.equal(result.size, AI_HDR_LUT_SIZE);
    assert.equal(result.lut.byteLength, AI_HDR_LUT_SIZE ** 3 * 8);
    if (typeof Float16Array === "function") {
      const raw = buildAiHdrLut(weights, encodeAiHdrCondition(weights, rgba, width, height));
      previous = prepareAiHdrLut(raw, revision ? undefined : previous);
      assert.deepEqual(new Uint16Array(result.lut), new Uint16Array(new Float16Array(previous).buffer));
    }
    if (id === 0) first = result.lut;
    if (id === 1) mixed = result.lut;
  }
  assert.notDeepEqual(mixed, first);
  assert.deepEqual(result.lut, first);
  assert.equal(fetch.mock.callCount(), 1);
});
