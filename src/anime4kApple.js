// Collect the installed ModeA graph without allocating any GPU resources. Keep
// the library's weights, intermediate formats, overlay shaders and resize rules.
function recordModeA(ModeA, nativeDimensions, targetDimensions) {
  const stages = [];
  const descriptor = value => value;
  function createTexture(desc) {
    if (desc.format && (desc.format !== "rgba16float" || desc.size[2] !== 1)) throw new Error("Unexpected ModeA texture");
    return { desc, width: desc.size[0], height: desc.size[1], createView() { return this; } };
  }
  const input = createTexture({ size: [nativeDimensions.width, nativeDimensions.height] });
  const device = {
    createTexture, createSampler: desc => ({ sampler: desc }),
    createShaderModule: descriptor, createBindGroupLayout: descriptor, createPipelineLayout: descriptor,
    createBindGroup: descriptor, createComputePipeline: descriptor, createRenderPipeline: descriptor,
  };
  const model = new ModeA({ device, inputTexture: input, nativeDimensions, targetDimensions });
  function begin(render) {
    const stage = { render };
    return {
      setPipeline(pipeline) { stage.pipeline = pipeline; },
      setBindGroup(index, group) { if (index !== 0) throw new Error("Unexpected bind group"); stage.group = group; },
      dispatchWorkgroups(...args) { stage.dispatch = args; },
      draw(vertices) { stage.vertices = vertices; },
      end() {
        if (!stage.group || !stage.pipeline || (!stage.dispatch && !stage.vertices)) throw new Error("Incomplete ModeA pass");
        stages.push(stage);
      },
    };
  }
  model.pass({ beginComputePass: () => begin(), beginRenderPass: begin });
  return { input, stages, output: model.getOutputTexture() };
}

// Each input texel contains four subpixels. Read its three colour planes
// once and unpack the 2x2 block, including the library's blue alpha channel.
const unpackSubpixels = `
@group(0) @binding(0) var red: texture_2d<f32>;
@group(0) @binding(1) var green: texture_2d<f32>;
@group(0) @binding(2) var blue: texture_2d<f32>;
@group(0) @binding(3) var outputTex: texture_storage_2d<rgba16float, write>;
@compute @workgroup_size(8, 8)
fn computeMain(@builtin(global_invocation_id) pixel: vec3u) {
  if (any(pixel.xy >= textureDimensions(red))) { return; }
  let r = textureLoad(red, pixel.xy, 0);
  let g = textureLoad(green, pixel.xy, 0);
  let b = textureLoad(blue, pixel.xy, 0);
  let p = pixel.xy * 2u;
  textureStore(outputTex, p, vec4f(r.x, g.x, b.x, b.x));
  textureStore(outputTex, p + vec2u(1, 0), vec4f(r.y, g.y, b.y, b.y));
  textureStore(outputTex, p + vec2u(0, 1), vec4f(r.z, g.z, b.z, b.z));
  textureStore(outputTex, p + vec2u(1, 1), vec4f(r.w, g.w, b.w, b.w));
}`;

// Merge only sibling convolutions that share input textures and sampling code.
// Interleave independent accumulators so Metal can reuse sample loads without
// altering the weights or order of operations for any output channel.
function fuseConvolutions(stages) {
  const groups = [];
  for (const stage of stages) {
    const shader = stage.pipeline.compute?.module;
    if (shader?.label === "DepthToSpace: depthToSpace Module") {
      const planes = stage.group.entries.map(entry => entry.resource);
      const { width, height } = planes[0];
      if (planes.length !== 4 || planes[3].width !== 2 * width || planes[3].height !== 2 * height ||
          planes.slice(1, 3).some(p => p.width !== width || p.height !== height)) return null;
      shader.code = unpackSubpixels;
      stage.dispatch = [Math.ceil(width / 8), Math.ceil(height / 8)];
    }
    if (!shader?.label?.endsWith(": conv2dModule")) { groups.push(stage); continue; }
    const { entries } = stage.group;
    const sampleCount = entries.length - 1;
    const marker = shader.code.match(/@group\(0\) @binding\((\d+)\) var (\w+): texture_storage_2d<rgba16float, write>;/);
    if (!marker || Number(marker[1]) !== sampleCount) return null;
    const source = shader.code.slice(shader.code.indexOf("@group")).replaceAll(marker[2], "bank0");
    const split = source.indexOf("var result:");
    if (split < 0 || !source.trimEnd().endsWith("}")) return null;
    const header = source.slice(0, split);
    const rows = source.slice(split, source.lastIndexOf("}")).trim().split(/\r?\n/).map(line => line.trim());
    if (!rows.at(-1).startsWith("textureStore(bank0,")) return null;
    const previous = groups.at(-1);
    if (previous?.header === header && previous.banks.length < 3 &&
        previous.banks[0].length === rows.length && previous.sampleCount === sampleCount &&
        previous.dispatch.every((n, i) => n === stage.dispatch[i]) &&
        entries.slice(0, -1).every((e, i) => previous.group.entries[i].resource === e.resource)) {
      const binding = previous.group.entries.length;
      previous.group.entries.push({ ...entries.at(-1), binding });
      previous.group.layout.entries.push({ ...stage.group.layout.entries.at(-1), binding });
      previous.banks.push(rows);
    } else {
      groups.push({ ...stage, header, sampleCount, banks: [rows] });
    }
  }
  for (const { banks, header, sampleCount, pipeline } of groups) {
    if (!banks || banks.length === 1) continue;
    const declarations = banks.slice(1).map((_, i) =>
      `@group(0) @binding(${sampleCount + i + 1}) var bank${i + 1}: texture_storage_2d<rgba16float, write>;`);
    const body = banks[0].flatMap((_, line) => banks.map((rows, i) =>
      rows[line].replaceAll("bank0", "bank" + i).replaceAll(/\bresult\b/g, "result" + i)));
    pipeline.compute.module.code = [...declarations, header, ...body, "}"].join("\n");
  }
  return groups;
}

export function createAppleModeA(ModeA, device, inputTexture, native, target) {
  let plan, stages;
  try {
    plan = recordModeA(ModeA, native, target);
    stages = fuseConvolutions(plan.stages);
  } catch {
    // An unfamiliar library graph must still work through the original ModeA.
    return null;
  }
  if (!stages || stages.length >= plan.stages.length ||
      stages.at(-1).render?.colorAttachments[0].view !== plan.output) return null;
  const lastUse = new Map();
  for (const stage of stages) {
    for (const { resource } of stage.group.entries) lastUse.set(resource, stage);
  }
  // Retire each scratch texture only after its last consumer, including the
  // long skip connections. Never alias the input, final frame or same dispatch.
  const pool = new Map();
  const views = new Map([[plan.input, inputTexture.createView()]]);
  let output;
  function view(resource) {
    if (views.has(resource)) return views.get(resource);
    if (resource.sampler) return device.createSampler(resource.sampler);
    const { desc } = resource;
    const key = JSON.stringify([desc.size, desc.format, desc.usage]);
    if (!pool.has(key)) pool.set(key, []);
    const texture = pool.get(key).pop() ?? device.createTexture(desc);
    if (resource === plan.output) output = texture;
    resource.release = () => pool.get(key).push(texture);
    const value = texture.createView();
    views.set(resource, value);
    return value;
  }
  const commands = stages.map(stage => {
    const { pipeline, group, dispatch, render, vertices } = stage;
    const groupLayout = device.createBindGroupLayout(group.layout);
    const layout = device.createPipelineLayout({ bindGroupLayouts: [groupLayout] });
    const bindings = device.createBindGroup({ layout: groupLayout,
      entries: group.entries.map(({ binding, resource }) => ({ binding, resource: view(resource) })) });
    const shader = spec => ({ ...spec, module: device.createShaderModule(spec.module) });
    const handle = dispatch
      ? device.createComputePipeline({ ...pipeline, layout, compute: shader(pipeline.compute) })
      : device.createRenderPipeline({ ...pipeline, layout, vertex: shader(pipeline.vertex), fragment: shader(pipeline.fragment) });
    if (render) {
      const attachment = render.colorAttachments[0];
      attachment.view = view(attachment.view);
    }
    for (const { resource } of group.entries) {
      if (lastUse.get(resource) === stage && resource !== plan.output) {
        resource.release?.();
        lastUse.delete(resource);
      }
    }
    return { handle, bindings, dispatch, render, vertices };
  });
  // Each dispatch has its own WebGPU usage scope. Keep adjacent CNN work
  // together and open a new pass only at an intervening render operation.
  return {
    getOutputTexture: () => output,
    pass(encoder) {
      let pass;
      for (const { handle, bindings, dispatch, render, vertices } of commands) {
        if (render) { pass?.end(); pass = encoder.beginRenderPass(render); }
        else pass ??= encoder.beginComputePass();
        pass.setPipeline(handle);
        pass.setBindGroup(0, bindings);
        if (dispatch) pass.dispatchWorkgroups(...dispatch);
        else { pass.draw(vertices); pass.end(); pass = null; }
      }
      pass?.end();
    },
  };
}
