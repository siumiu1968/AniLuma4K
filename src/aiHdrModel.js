// HDRTVNet++ AGCM inference, using the original MIT-licensed pretrained weights.
// Source architecture and provenance: ../NOTICE.md.
const CONDITION_CHANNELS = [3, 16, 32, 64, 128, 128];
const CONDITION_LAYERS = [0, 4, 8, 12, 16];
const FEATURE_COUNT = 6;
const MAGIC = [65, 71, 67, 77, 48, 49, 0, 0]; // AGCM01, little-endian float32

export const AI_HDR_LUT_SIZE = 33;
export const AI_HDR_WEIGHTS_LAYOUT = Object.freeze([
  ...CONDITION_LAYERS.flatMap((index, stage) => {
    const input = CONDITION_CHANNELS[stage];
    const output = CONDITION_CHANNELS[stage + 1];
    return [
      [`classifier.model.${index}.weight`, input * output],
      [`classifier.model.${index}.bias`, output],
      ...(stage === 4 ? [] : [
        [`classifier.model.${index + 3}.weight`, output],
        [`classifier.model.${index + 3}.bias`, output],
      ]),
    ];
  }),
  ["classifier.model.20.weight", 128 * FEATURE_COUNT],
  ["classifier.model.20.bias", FEATURE_COUNT],
  ...["first", "HR", "last"].flatMap((name, stage) => {
    const output = stage === 2 ? 3 : 64;
    return [
      [`cond_scale_${name}.weight`, FEATURE_COUNT * output],
      [`cond_scale_${name}.bias`, output],
      [`cond_shift_${name}.weight`, FEATURE_COUNT * output],
      [`cond_shift_${name}.bias`, output],
    ];
  }),
  ["conv_first.weight", 3 * 64], ["conv_first.bias", 64],
  ["HRconv.weight", 64 * 64], ["HRconv.bias", 64],
  ["conv_last.weight", 64 * 3], ["conv_last.bias", 3],
]);

export function readAiHdrWeights(buffer) {
  const view = new DataView(buffer);
  const size = MAGIC.length + 4 * AI_HDR_WEIGHTS_LAYOUT.reduce((total, [, length]) => total + length, 0);
  if (view.byteLength !== size || MAGIC.some((byte, index) => view.getUint8(index) !== byte)) {
    throw new Error("Invalid AI HDR model weights");
  }
  const weights = Object.create(null);
  let offset = MAGIC.length;
  for (const [key, length] of AI_HDR_WEIGHTS_LAYOUT) {
    const values = new Float32Array(length);
    for (let i = 0; i < length; i++, offset += 4) {
      const value = view.getFloat32(offset, true);
      if (!Number.isFinite(value)) throw new Error("Invalid AI HDR model value");
      values[i] = value;
    }
    weights[key] = values;
  }
  return weights;
}

function poolCondition(input, width, height, channels) {
  const nextWidth = Math.ceil(width / 2), nextHeight = Math.ceil(height / 2);
  const pooled = new Float32Array(nextWidth * nextHeight * channels);
  const biasFraction = new Float32Array(nextWidth * nextHeight);
  for (let y = 0; y < nextHeight; y++) {
    for (let x = 0; x < nextWidth; x++) {
      const pixel = y * nextWidth + x, offset = pixel * channels;
      const left = Math.max(0, 2 * x - 1), right = Math.min(width, 2 * x + 2);
      const top = Math.max(0, 2 * y - 1), bottom = Math.min(height, 2 * y + 2);
      for (let c = 0; c < channels; c++) {
        let sum = 0;
        for (let sy = top; sy < bottom; sy++) {
          for (let sx = left; sx < right; sx++) sum += input[(sy * width + sx) * channels + c];
        }
        pooled[offset + c] = sum / 9;
      }
      biasFraction[pixel] = (right - left) * (bottom - top) / 9;
    }
  }
  return { pooled, biasFraction, width: nextWidth, height: nextHeight };
}

function instanceNorm(data, pixels, channels, gamma, beta) {
  for (let c = 0; c < channels; c++) {
    let mean = 0;
    for (let p = 0; p < pixels; p++) mean += data[p * channels + c];
    mean /= pixels;
    let variance = 0;
    for (let p = 0; p < pixels; p++) {
      const delta = data[p * channels + c] - mean;
      variance += delta * delta;
    }
    const scale = gamma[c] / Math.sqrt(variance / pixels + 1e-5);
    for (let p = 0; p < pixels; p++) {
      const offset = p * channels + c;
      data[offset] = (data[offset] - mean) * scale + beta[c];
    }
  }
}

function dot(input, weight, start, length, bias, inputStart = 0) {
  let sum = bias;
  for (let c = 0; c < length; c++) sum += input[inputStart + c] * weight[start + c];
  return sum;
}

/** Return the original condition encoder's six scene features. Input pixels are packed SDR RGB(A), 0–255. */
export function encodeAiHdrCondition(weights, rgba, width, height) {
  if (!Number.isInteger(width) || !Number.isInteger(height) || width < 64 || height < 64 ||
      width > 256 || height > 256 || rgba.length !== width * height * 4) {
    throw new Error("Invalid AI HDR scene sample");
  }
  let data = new Float32Array(width * height * 3);
  for (let i = 0; i < width * height; i++) {
    data[i * 3] = rgba[i * 4] / 255;
    data[i * 3 + 1] = rgba[i * 4 + 1] / 255;
    data[i * 3 + 2] = rgba[i * 4 + 2] / 255;
  }
  for (let stage = 0; stage < CONDITION_LAYERS.length; stage++) {
    const index = CONDITION_LAYERS[stage];
    const cin = CONDITION_CHANNELS[stage], cout = CONDITION_CHANNELS[stage + 1];
    // A 1×1 convolution commutes with spatial averaging. The bias is averaged
    // only over real pixels because PyTorch pads the convolution's output with zero.
    const pooled = poolCondition(data, width, height, cin);
    width = pooled.width;
    height = pooled.height;
    const pixels = width * height;
    const values = new Float32Array(pixels * cout);
    const weight = weights[`classifier.model.${index}.weight`];
    const bias = weights[`classifier.model.${index}.bias`];
    for (let p = 0; p < pixels; p++) {
      for (let c = 0; c < cout; c++) {
        const value = dot(pooled.pooled, weight, c * cin, cin, bias[c] * pooled.biasFraction[p], p * cin);
        values[p * cout + c] = value >= 0 ? value : 0.2 * value;
      }
    }
    if (stage < 4) instanceNorm(values, pixels, cout, weights[`classifier.model.${index + 3}.weight`], weights[`classifier.model.${index + 3}.bias`]);
    data = values;
  }
  const pooled = new Float32Array(128);
  for (let c = 0; c < 128; c++) {
    let sum = 0;
    for (let p = 0; p < width * height; p++) sum += data[p * 128 + c];
    pooled[c] = sum / (width * height);
  }
  const output = new Float32Array(FEATURE_COUNT);
  for (let c = 0; c < FEATURE_COUNT; c++) {
    output[c] = dot(pooled, weights["classifier.model.20.weight"], c * 128, 128, weights["classifier.model.20.bias"][c]);
  }
  return output;
}

function conditionedLayer(weights, features, conditionName, convName, cin, cout) {
  const weight = new Float32Array(cin * cout), bias = new Float32Array(cout);
  const sourceWeight = weights[`${convName}.weight`], sourceBias = weights[`${convName}.bias`];
  const scaleKey = `cond_scale_${conditionName}`, shiftKey = `cond_shift_${conditionName}`;
  for (let c = 0; c < cout; c++) {
    const scale = 1 + dot(features, weights[`${scaleKey}.weight`], c * FEATURE_COUNT, FEATURE_COUNT, weights[`${scaleKey}.bias`][c]);
    const shift = dot(features, weights[`${shiftKey}.weight`], c * FEATURE_COUNT, FEATURE_COUNT, weights[`${shiftKey}.bias`][c]);
    bias[c] = sourceBias[c] * scale + shift;
    for (let k = 0; k < cin; k++) weight[c * cin + k] = sourceWeight[c * cin + k] * scale;
  }
  return { weight, bias };
}

/** Red varies fastest; stored values are the model's PQ/BT.2020 RGB before display conversion. */
export function buildAiHdrLut(weights, features, size = AI_HDR_LUT_SIZE) {
  if (features.length !== FEATURE_COUNT || !features.every(Number.isFinite) ||
      !Number.isInteger(size) || size < 2 || size > 33) throw new Error("Invalid AI HDR condition");
  const first = conditionedLayer(weights, features, "first", "conv_first", 3, 64);
  const middle = conditionedLayer(weights, features, "HR", "HRconv", 64, 64);
  const last = conditionedLayer(weights, features, "last", "conv_last", 64, 3);
  const output = new Float32Array(size ** 3 * 4);
  const layer1 = new Float32Array(64), layer2 = new Float32Array(64);
  const maxIndex = size - 1;
  let index = 0;
  for (let b = 0; b < size; b++) {
    for (let g = 0; g < size; g++) {
      for (let r = 0; r < size; r++) {
        for (let c = 0; c < 64; c++) {
          const j = c * 3;
          layer1[c] = Math.max(0, first.bias[c] +
            (r * first.weight[j] + g * first.weight[j + 1] + b * first.weight[j + 2]) / maxIndex);
        }
        // Share each non-zero activation across eight independent dot products.
        // Preserve the original accumulation order and round only on layer output.
        const { weight, bias } = middle;
        for (let c = 0; c < 64; c += 8) {
          let a0 = bias[c], a1 = bias[c + 1], a2 = bias[c + 2], a3 = bias[c + 3];
          let a4 = bias[c + 4], a5 = bias[c + 5], a6 = bias[c + 6], a7 = bias[c + 7];
          for (let i = 0; i < 64; i++) {
            const x = layer1[i];
            if (x === 0) continue;
            const j = c * 64 + i;
            a0 += x * weight[j];       a1 += x * weight[j + 64];
            a2 += x * weight[j + 128]; a3 += x * weight[j + 192];
            a4 += x * weight[j + 256]; a5 += x * weight[j + 320];
            a6 += x * weight[j + 384]; a7 += x * weight[j + 448];
          }
          layer2[c] = Math.max(0, a0);     layer2[c + 1] = Math.max(0, a1);
          layer2[c + 2] = Math.max(0, a2); layer2[c + 3] = Math.max(0, a3);
          layer2[c + 4] = Math.max(0, a4); layer2[c + 5] = Math.max(0, a5);
          layer2[c + 6] = Math.max(0, a6); layer2[c + 7] = Math.max(0, a7);
        }
        for (let c = 0; c < 3; c++) output[index++] = dot(layer2, last.weight, c * 64, 64, last.bias[c]);
        output[index++] = 1;
      }
    }
  }
  return output;
}
