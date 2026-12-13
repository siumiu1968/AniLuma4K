// CNN intermediates are already rgba16float. Keep the same layers and weights,
// but avoid expanding every convolution to 32-bit arithmetic on capable GPUs.
export function anime4kHalfPrecisionShader(descriptor) {
  const { code, label } = descriptor;
  if (!label?.endsWith(': conv2dModule') || !code.includes('@compute') || !code.includes('mat4x4<f32>')) return descriptor;
  let shader = code.replace(/\bvec4f\b/g, 'vec4h')
    .replace(/\bf32\b/g, 'f16')
    .replace(/texture_2d<f16>/g, 'texture_2d<f32>');
  // Texture loads/stores have an f32 API even when their storage is half-float.
  shader = shader.replace(/textureLoad\(/g, 'vec4h(textureLoad(');
  let cursor = 0;
  while ((cursor = shader.indexOf('vec4h(textureLoad(', cursor)) !== -1) {
    let end = cursor + 'vec4h(textureLoad('.length, depth = 1;
    while (depth && end < shader.length) {
      if (shader[end] === '(') depth += 1;
      if (shader[end] === ')') depth -= 1;
      end += 1;
    }
    shader = shader.slice(0, end) + ')' + shader.slice(end);
    cursor = end + 1;
  }
  shader = shader.replace(/textureStore\(([^;]*),\s*(result\d*)\);/g, 'textureStore($1, vec4f($2));');
  return { ...descriptor, code: 'enable f16;\n' + shader };
}
