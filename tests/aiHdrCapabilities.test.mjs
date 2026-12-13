import test from "node:test";
import assert from "node:assert/strict";
import { HDR_DISPLAY_QUERY, readAiHdrEnvironment,
  ensureAiHdrCapabilities, forgetAiHdrCapabilities, probeAiHdrCanvas } from "../src/aiHdrCapabilities.js";

function browser() {
  class Context { getConfiguration() {} }
  const state = { hdr: true, p3: true };
  return { state, navigator: { gpu: {} }, VideoFrame: class {},
    GPUCanvasContext: Context,
    matchMedia: query => ({ matches: query === HDR_DISPLAY_QUERY ? state.hdr : state.p3 }) };
}

test("reuse a canvas probe only for the same device, page and gamut", async () => {
  const platform = browser();
  let probes = 0;
  const check = device => ensureAiHdrCapabilities({ device, platform, probe: async () => { probes++; } });
  const a = {}, b = {};
  await check(a);
  assert.equal((await check(a)).cached, true);
  await check(b);
  platform.state.p3 = false;
  await check(b);
  forgetAiHdrCapabilities(platform);
  await check(b);
  assert.equal(probes, 4);
});

test("saved success never enables HDR on an SDR output or a browser missing APIs", async () => {
  const platform = browser(); const options = { platform, probe: async () => {} };
  await ensureAiHdrCapabilities(options);
  platform.state.hdr = false;
  assert.equal(readAiHdrEnvironment(platform).available, false);
  await assert.rejects(ensureAiHdrCapabilities(options), { code: "display" });
  platform.state.hdr = true; platform.VideoFrame = undefined;
  await assert.rejects(ensureAiHdrCapabilities(options), { code: "display" });
});

for (const p3 of [true, false]) test(`a real probe validates extended ${p3 ? "P3" : "sRGB"} and releases its canvas`, async () => {
  const calls = []; let config;
  const context = { configure: c => { config = c; }, getConfiguration: () => config,
    getCurrentTexture: () => ({ createView: () => ({}) }), unconfigure: () => calls.push("unconfigure") };
  const device = { pushErrorScope: () => calls.push("scope"), popErrorScope: async () => null,
    createCommandEncoder: () => ({ beginRenderPass: () => ({ end: () => calls.push("draw") }), finish: () => ({}) }),
    queue: { submit: () => calls.push("submit"), onSubmittedWorkDone: async () => calls.push("done") } };
  const environment = { ...browser(), matchMedia: query => ({ matches: query === HDR_DISPLAY_QUERY || p3 }) };
  await probeAiHdrCanvas(device, { ...environment, document: { createElement: () => ({ getContext: () => context }) } });
  assert.equal(config.toneMapping.mode, "extended");
  assert.equal(config.format, "rgba16float");
  assert.equal(config.colorSpace, p3 ? "display-p3" : "srgb");
  assert.ok(calls.includes("submit") && calls.includes("done") && calls.includes("unconfigure"));
  context.getConfiguration = () => ({ ...config, toneMapping: { mode: "standard" } });
  await assert.rejects(probeAiHdrCanvas(device, { document: { createElement: () => ({ getContext: () => context }) } }), { code: "display" });
});
