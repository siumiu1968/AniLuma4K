import { AI_HDR_LUT_SIZE, buildAiHdrLut, encodeAiHdrCondition, readAiHdrWeights } from "./aiHdrModel.js";
import { prepareAiHdrLut } from "./aiHdrSupport.js";

let weightsPromise, previousLut, previousRevision;
function loadWeights() {
  weightsPromise ??= fetch(new URL("./aiHdrAgcm.bin", import.meta.url)).then(async response => {
    if (!response.ok) throw new Error("AI HDR model is unavailable");
    return readAiHdrWeights(await response.arrayBuffer());
  });
  return weightsPromise;
}

function halfFloat(values) {
  if (typeof Float16Array === "function") return new Float16Array(values);
  // Positive, bounded values; round to the nearest representable half float.
  const halves = new Uint16Array(values.length);
  for (let i = 0; i < values.length; i += 1) {
    const x = values[i];
    if (x < 2 ** -14) { halves[i] = Math.round(x * 2 ** 24); continue; }
    const exp = Math.floor(Math.log2(x));
    halves[i] = ((exp + 15) << 10) + Math.round((x * 2 ** -exp - 1) * 1024);
  }
  return halves;
}

self.onmessage = async ({ data }) => {
  const { id, revision, width, height, rgba } = data || {};
  try {
    if (!(rgba instanceof ArrayBuffer)) throw new Error("Invalid AI HDR scene sample");
    const weights = await loadWeights();
    const start = performance.now();
    const features = encodeAiHdrCondition(weights, new Uint8Array(rgba), width, height);
    const pq = buildAiHdrLut(weights, features);
    // Keep temporal mixing at full precision. A seek starts a new history,
    // including when the old scene was still being processed during the seek.
    previousLut = prepareAiHdrLut(pq, previousRevision === revision ? previousLut : undefined);
    previousRevision = revision;
    const lut = halfFloat(previousLut);
    self.postMessage({ id, size: AI_HDR_LUT_SIZE, lut: lut.buffer, ms: performance.now() - start }, [lut.buffer]);
  } catch (error) {
    self.postMessage({ id, error: error?.message || "AI HDR inference failed" });
  }
};
