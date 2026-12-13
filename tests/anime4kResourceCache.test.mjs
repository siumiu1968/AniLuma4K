import test from 'node:test';
import assert from 'node:assert/strict';
import { createAnime4KResourceCache } from '../src/anime4kResourceCache.js';
import { anime4kHalfPrecisionShader } from '../src/anime4kPrecision.js';

function device() { return Object.fromEntries(['createShaderModule','createBindGroupLayout','createPipelineLayout','createComputePipeline','createTexture'].map(method=>[method,descriptor=>({method,descriptor})])); }
test('size rebuilds reuse compiled kernels and layouts while keeping graph textures separate',()=>{
 const d=device(),cache=createAnime4KResourceCache(d);let first;
 for(let i=0;i<2;i++){
  const module=cache.create('createShaderModule',{label:`graph ${i}`,code:'same shader'});
  const bindings=cache.create('createBindGroupLayout',{entries:[{binding:0,visibility:4,texture:{}}]});
  const layout=cache.create('createPipelineLayout',{bindGroupLayouts:[bindings]});
  const pipeline=cache.create('createComputePipeline',{layout,compute:{module,entryPoint:'main'}});
  const texture=cache.create('createTexture',{size:[i+1,i+1]});
  if(first){assert.equal(pipeline,first.pipeline);assert.notEqual(texture,first.texture)}else first={pipeline,texture};
 }
 cache.clear();assert.notEqual(cache.create('createShaderModule',{code:'same shader'}),first.pipeline.descriptor.compute.module);
});
test('different shader weights, constants and devices never alias',()=>{
 const a=createAnime4KResourceCache(device()),b=createAnime4KResourceCache(device());
 const one=a.create('createShaderModule',{label:'same name',code:'weights 1'}),two=a.create('createShaderModule',{label:'same name',code:'weights 2'});
 assert.notEqual(one,two);assert.notEqual(one,b.create('createShaderModule',{code:'weights 1'}));
 const get=n=>a.create('createComputePipeline',{layout:'auto',compute:{module:one,entryPoint:'main',constants:{n}}});
 assert.notEqual(get(1),get(2));assert.equal(get(1),get(1));
});
test('precision transform only touches convolution math, preserving float texture APIs',()=>{
 const descriptor={label:'layer: conv2dModule',code:'@group(0) @binding(0) var input: texture_2d<f32>; @compute fn main() { var result: vec4f = mat4x4<f32>() * textureLoad(input, vec2i(1, 2), 0); textureStore(output, pixel.xy, result); }'};
 const shader=anime4kHalfPrecisionShader(descriptor).code;
 assert(shader.includes('enable f16;'));assert(shader.includes('texture_2d<f32>'));
 assert(shader.includes('mat4x4<f16>() * vec4h(textureLoad(input, vec2i(1, 2), 0))'));
 assert(shader.includes('textureStore(output, pixel.xy, vec4f(result))'));
 assert.equal(anime4kHalfPrecisionShader({...descriptor,label:'presentation'}).code,descriptor.code);
});
