// Per-device immutable GPU state can survive a texture-size rebuild. Textures
// and bind groups remain owned by each graph, so no old frame can be retained.
export function createAnime4KResourceCache(device, transformShader = value => value) {
  const tables = new Map();
  const identities = new WeakMap();
  let nextId = 0;
  const id = value => {
    if (typeof value === 'string' || value == null) return value;
    if (!identities.has(value)) identities.set(value, ++nextId);
    return identities.get(value);
  };
  const keys = {
    createShaderModule: ({ code, compilationHints }) => compilationHints ? null : code,
    createBindGroupLayout: ({ entries }) => JSON.stringify(entries),
    createPipelineLayout: ({ bindGroupLayouts }) => JSON.stringify(bindGroupLayouts.map(id)),
    createComputePipeline: ({ layout, compute }) => JSON.stringify({ layout: id(layout), module: id(compute.module), entryPoint: compute.entryPoint, constants: compute.constants }),
  };
  return {
    create(method, descriptor) {
      const key = keys[method]?.(descriptor);
      if (key == null) return device[method](descriptor);
      let cache = tables.get(method);
      if (!cache) tables.set(method, cache = new Map());
      if (cache.has(key)) return cache.get(key);
      // A cold ModeA graph has dozens of CNN kernels. Compile them off the
      // playback path, sharing in-flight work when the viewer changes modes.
      const resource = method === 'createComputePipeline' && device.createComputePipelineAsync
        ? device.createComputePipelineAsync(descriptor)
        : device[method](method === 'createShaderModule' ? transformShader(descriptor) : descriptor);
      if (resource instanceof Promise) resource.then(
        pipeline => { if (cache.get(key) === resource) cache.set(key, pipeline); },
        () => { if (cache.get(key) === resource) cache.delete(key); },
      );
      // A fixed model has fewer than 100 shaders; bound unexpected variations.
      if (cache.size >= 128) cache.delete(cache.keys().next().value);
      cache.set(key, resource);
      return resource;
    },
    supports: method => Object.hasOwn(keys, method),
    clear: () => tables.clear(),
  };
}
