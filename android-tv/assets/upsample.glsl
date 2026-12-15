#version 310 es
precision mediump float;
precision highp int;
layout(local_size_x=16,local_size_y=4) in;
layout(std430,binding=0) writeonly buffer OutPlanes {uint planes[];};
uniform sampler2D src;
uniform float gain;
//MODEL
vec4 fine(vec3 lhs,vec3 m,vec3 rhs){
   float c=m.y;
   vec4 a=vec4(lhs.x,m.x,rhs.x,lhs.y)-c;
   vec4 b=vec4(rhs.y,lhs.z,m.z,rhs.z)-c;
   vec4 lo=min(a,b),hi=max(a,b);
   vec2 ll=min(lo.xy,lo.zw), hh=max(hi.xy,hi.zw);
   float l=min(min(ll.x,ll.y),0.),h=max(max(hh.x,hh.y),0.);
   vec4 hv=vec4(a.yy,b.zz)+vec4(a.w,b.x,a.w,b.x);
   vec4 base=hv*0.1875+vec4(a.x,a.z,b.y,b.w)*0.0625;
#ifdef SIMPLE
   return c+base;
#else
   float lap=-dot(vec4(a.y,a.w,b.x,b.z),vec4(.25));
   float range=h-l;
   vec4 diff=predict(a,b,range+.075);
   #ifdef HYBRID
   // Quarter-phase kernel, fitted to band-limited spatial frequencies. Use it
   // on textures; reserve the learned contour residual for coherent edges.
   vec4 d=vec4(a.x,a.z,b.y,b.w);
   vec4 band=hv*.215928-hv.wzyx*.119466+d*.001512+d.wzyx*.052192-(d.yxwz+d.zwxy)*.035779;
   vec2 g=abs(vec2(b.x-a.w,b.z-a.y)*2.+vec2(d.y+d.w-d.x-d.z,d.z+d.w-d.x-d.y));
   float w=smoothstep(.14,.48,range)*mix(.27,1.,smoothstep(.7*range+.001,3.25*range+.004,max(g.x,g.y)));
   #if HYBRID == 2
   w=0.;
   #endif
   return c+clamp(mix(band,base+diff,w),vec4(l),vec4(h));
   #else
   return c+clamp(base+smoothstep(.025,.13,range)*(diff+clamp(lap*gain,-.065,.065)),vec4(l),vec4(h));
   #endif
#endif
}
vec3 column(int x,ivec3 y){
    vec3 result=vec3(texelFetch(src,ivec2(x,y.x),0).r,texelFetch(src,ivec2(x,y.y),0).r,texelFetch(src,ivec2(x,y.z),0).r);
#ifdef DIRECT
   return (result*255.-16.)/219.;
#else
   return result;
#endif
}
void main(){
   int i=int(gl_GlobalInvocationID.x),j=int(gl_GlobalInvocationID.y);
   int x=i*4;
   ivec3 rows=ivec3(max(j-1,0),j,min(j+1,1079));
   vec3 a=column(max(x-1,0),rows);
   vec3 b=column(x,rows),c=column(x+1,rows);
   vec3 d=column(x+2,rows),e=column(x+3,rows);
   vec3 f=column(min(x+4,1919),rows);
   vec4 s=fine(a,b,c),t=fine(b,c,d),u=fine(c,d,e),v=fine(d,e,f);
   int off=j*1920+i*2;
   planes[off]=packUnorm4x8(vec4(s.xy,t.xy));
   planes[off+960]=packUnorm4x8(vec4(s.zw,t.zw));
   planes[off+1]=packUnorm4x8(vec4(u.xy,v.xy));
   planes[off+961]=packUnorm4x8(vec4(u.zw,v.zw));
   vec2 k0=texelFetch(src,ivec2(x,j),0).gb,k1=texelFetch(src,ivec2(x+1,j),0).gb;
   vec2 k2=texelFetch(src,ivec2(x+2,j),0).gb,k3=texelFetch(src,ivec2(x+3,j),0).gb;
   int chroma=2073600+j*480+i;
   planes[chroma]=packUnorm4x8(vec4(k0.x,k1.x,k2.x,k3.x));
   planes[chroma+518400]=packUnorm4x8(vec4(k0.y,k1.y,k2.y,k3.y));
}
