#include <metal_stdlib>
using namespace metal;
#define HYBRID 1
#include "sr-student.h"

float3 yuv(texture3d<float,access::sample> cube, float3 rgb) {
    constexpr sampler linear(coord::normalized,address::clamp_to_edge,filter::linear);
    float n=cube.get_width();
    float3 c=cube.sample(linear,(sqrt(saturate(rgb))*(n-1)+.5f)/n,level(0)).rgb;
    float y=dot(c,float3(.2627f,.6780f,.0593f));
    return float3(y,(c.b-y)/1.8814f,(c.r-y)/1.4746f);
}
float4 q10(float y) {return float4(round(64.0f+876.f*y)*(64.0f/65535.0f));}
kernel void toPQ(texture2d<float,access::sample> src [[texture(0)]],
                 texture2d<float,access::write> dst [[texture(1)]],
                 texture2d<float,access::sample> uv  [[texture(2)]],
                 texture2d<float,access::write> chroma [[texture(3)]],
                 texture3d<float,access::sample> cube [[texture(4)]],
                 texture2d_array<half,access::read> residual [[texture(5)]],
                 constant uint &mode [[buffer(0)]],
                 uint2 pos [[thread_position_in_grid]]) {
    if(pos.x>=1920||pos.y>=1080)return;
    constexpr sampler line(coord::pixel,address::clamp_to_edge,filter::nearest);
    constexpr sampler linear(coord::pixel,address::clamp_to_edge,filter::linear);
    float2 p=float2(pos)+.5f;
    float4 detail;
    if(mode&2u){
        float4 q=float4(src.sample(linear,p+float2(-.25f,-.25f)).r,src.sample(linear,p+float2(.25f,-.25f)).r,
                        src.sample(linear,p+float2(-.25f,.25f)).r,src.sample(linear,p+float2(.25f,.25f)).r);
        detail=(q*255.f-16.f)/219.f+float4(residual.read(pos,0));
    }else{
        float3 col[3];
        for(int k=0;k<3;k++){
            float2 s=p+float2(k-1,0);
            float3 samples=float3(src.sample(line,s+float2(0,-1)).r,src.sample(line,s).r,src.sample(line,s+float2(0,1)).r);
            col[k]=(samples*255.f-16.f)/219.f;
        }
        detail=fine(col[0],col[1],col[2]);
    }
    float2 c=(uv.sample(linear,p*.5f).rg*255.f-128.f)/224.f;
    uint2 corner=pos*2;
    if(mode&1u){
        // Keep Rec.709 and its video range. No PQ conversion or display metadata.
        detail=saturate(detail);
        dst.write(q10(detail.x),corner);
        dst.write(q10(detail.y),corner+uint2(1,0));
        dst.write(q10(detail.z),corner+uint2(0,1));
        dst.write(q10(detail.w),corner+uint2(1,1));
        float2 cc=round(clamp(512.f+896.f*c,64.f,960.f))*(64.f/65535.f);
        chroma.write(float4(cc,0.,1.),pos);
        return;
    }
    float3 bias=float3(1.5748f*c.y,-.187324f*c.x-.468124f*c.y,1.8556f*c.x);
    float3 a=yuv(cube,bias+detail.x),b=yuv(cube,bias+detail.y);
    float3 d=yuv(cube,bias+detail.z),e=yuv(cube,bias+detail.w);
    uint2 xy=corner;
    dst.write(q10(a.x),xy);
    dst.write(q10(b.x),xy+uint2(1,0));
    dst.write(q10(d.x),xy+uint2(0,1));
    dst.write(q10(e.x),xy+uint2(1,1));
    float2 outC=round(512.f+224.f*(a.yz+b.yz+d.yz+e.yz))*(64.f/65535.f);
    chroma.write(float4(outC,0,1),pos);
}
