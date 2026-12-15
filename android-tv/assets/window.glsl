#version 300 es
//DEFINES
#ifdef OES
#extension GL_OES_EGL_image_external_essl3 : require
#if defined(FROM_VERTEX) && FROM_VERTEX == 22
#extension GL_EXT_YUV_target : require
uniform highp __samplerExternal2DY2YEXT video;
#else
uniform highp samplerExternalOES video;
#endif
uniform highp mat4 st;
#endif
precision mediump float;
precision highp int;
uniform sampler2D yy;
uniform sampler2D cb;
uniform sampler2D cr;
#ifdef PQ_INPUT
uniform highp sampler2D enlarged;
#else
uniform sampler2D enlarged;
#endif
#ifdef FROM_VERTEX
in highp vec2 centerUV;
in highp vec4 pairX;
in highp vec4 pairY;
#else
in highp vec2 uv;
#endif
layout(location=0) out vec4 pixel;
#ifdef HDR
uniform highp sampler3D scene;
uniform highp float cubeSide;
highp vec3 colorize(highp vec3 rgb) {
    highp vec3 coords=(sqrt(clamp(rgb,0.,1.))*(cubeSide-1.)+.5)/cubeSide;
    return texture(scene,coords).rgb;
}
#else
vec3 colorize(vec3 v){return clamp(v,0.,1.);}
#endif
void main(){
#ifdef PQ_CHECK
    highp int n=int(cubeSide);
    highp int x=int(gl_FragCoord.x);
    highp vec3 at=vec3(x%n,x/n,int(gl_FragCoord.y))/(cubeSide-1.);
    pixel=vec4(colorize(at*at),1.);
#elif defined(SCENE_SAMPLE)
    // Invert the texture vertically so readback row 0 is the top.
    highp vec2 q=(st*vec4(uv.x,1.-uv.y,0.,1.)).xy;
    highp vec2 s=vec2(abs(st[0][0])*4./1920.,abs(st[1][1])*4./1080.);
    highp vec2 t=vec2(s.x,-s.y);
    vec3 rgb=(texture(video,q-s).rgb+texture(video,q+s).rgb+
              texture(video,q-t).rgb+texture(video,q+t).rgb)*.25;
    pixel=vec4(rgb,1.);
#elif defined(FROM_VERTEX) && FROM_VERTEX == 28
    // Adjacent phases sample in opposite directions. Quad differences
    // reconstruct the missing neighbour. Two fetches per axis.
#ifdef VERTICAL
    highp float phase=fract(gl_FragCoord.y*.5)*4.-2.;
    vec4 base=texture(enlarged,centerUV);
    float m=base.a, n=texture(enlarged,centerUV+vec2(0.,phase*(.95/1080.))).a;
#define PAIR_DIFF dFdy
#else
    highp float phase=fract(gl_FragCoord.x*.5)*4.-2.;
    vec3 src=texture(video,centerUV).rgb;
    const vec3 y=vec3(.2126,.7152,.0722);
    float m=dot(src,y),n=dot(texture(video,centerUV+vec2(phase*(.95/1920.),0.)).rgb,y);
    vec4 base=vec4(src,m);
#define PAIR_DIFF dFdx
#endif
    mediump float direction=phase;
    float j=direction*PAIR_DIFF(n),e=direction*PAIR_DIFF(m);
    float k=m-n+.5*j;
    float limit=.45*abs(j);
    float hi=k+.055*j;
    float room=max(0.,limit-abs(hi));
    float adjust=.09665*k-.28564*j+1.18928*e+.61499*clamp(hi,-room,room);
    pixel=base+clamp(adjust,-.092,.092);
#ifdef VERTICAL
    pixel.a=1.;
#endif
#undef PAIR_DIFF
#elif defined(VERTICAL) || (defined(FROM_VERTEX) && FROM_VERTEX >= 12)
    // Symmetric kernel evaluated horizontally at 3840x1080, vertically at UHD.
#ifdef VERTICAL
    vec4 cc=texture(enlarged,centerUV);
    vec4 aa=texture(enlarged,pairY.xy);
    vec4 bb=texture(enlarged,pairY.zw);
    vec3 c=cc.rgb,a=aa.rgb,b=bb.rgb;
#else
    vec3 c=texture(video,centerUV).rgb;
    vec3 a=texture(video,pairX.xy).rgb;
    vec3 b=texture(video,pairX.zw).rgb;
#endif
#if FROM_VERTEX >= 18
    // The intermediate RGBA8 image already has a fourth channel. Carry
    // BT.709 luma there and reuse hardware interpolation on both axes.
#if FROM_VERTEX == 18 && defined(VERTICAL)
    pixel=vec4(c+clamp((2.*c-a-b)*.1175429,-.049,.049),1.);
#else
#ifdef VERTICAL
    float yc=cc.a,ya=aa.a,yb=bb.a;
#elif FROM_VERTEX == 22
    // Direct YUV reads are optional. Only the centre needs RGB conversion.
    float yc=c.r,ya=a.r,yb=b.r;
#else
    const vec3 y=vec3(.2126,.7152,.0722);
    float yc=dot(c,y),ya=dot(a,y),yb=dot(b,y);
#endif
    float d=(yc+yc)-(ya+yb);
#if FROM_VERTEX == 31 || FROM_VERTEX == 32
    // Suppress the strongest correction for transitions within about four
    // code levels of a plateau. Keep the existing three samples per axis.
    float room=max(0.,abs(yb-ya)-abs(d)-.016);
#else
    float room=max(0.,abs(yb-ya)-abs(d));
#endif
#if FROM_VERTEX == 21 || (defined(VERTICAL) && FROM_VERTEX == 20)
    float correction=.068*d+clamp(.246*d,-.192*room,.192*room);
    const float cap=.087;
#else
#ifdef VERTICAL
    highp float phase=fract(gl_FragCoord.y*.5)*4.-2.;
#define LUMA_DIFF dFdy
#else
    highp float phase=fract(gl_FragCoord.x*.5)*4.-2.;
#define LUMA_DIFF dFdx
#endif
    mediump float direction=phase;
    float k=clamp(d,-room,room);
#if FROM_VERTEX == 25 || (FROM_VERTEX == 24 && !defined(VERTICAL))
    float h=LUMA_DIFF(yb-ya);
    float correction=.07229*d-.00823*h+.09880*k+.14771*clamp(h,-room,room)+
                     direction*LUMA_DIFF(.04694*d+.12055*k-.09645*yc);
#elif FROM_VERTEX == 30
    // A coherent edge has a slope across the two quarter phases of
    // the same source pixel. Attenuate the correction on flat regions.
    float slope=LUMA_DIFF(yc);
    float confidence=min(1.,.15+26.*abs(slope));
    float correction=confidence*(.04912*d+.23905*k+
                     direction*(.10521*LUMA_DIFF(d)-.17834*slope));
#elif FROM_VERTEX == 31
    // Combine the gradient and curvature before taking a single quad
    // derivative. The sum of the outer samples is reused from d.
    float bend=.75454545*yc-(ya+yb);
    float correction=.041*d+.088*direction*LUMA_DIFF(bend)+.265*k;
#elif FROM_VERTEX == 29 || FROM_VERTEX == 32
    float correction=.04214*d+.05459*direction*LUMA_DIFF(d)+.25146*k;
#elif FROM_VERTEX == 27
    float correction=.05680*d+.04973*direction*LUMA_DIFF(d)+.24191*k;
#elif FROM_VERTEX == 26
    float correction=.04876*d+.05130*direction*LUMA_DIFF(d)+.24444*k;
#elif FROM_VERTEX == 23 || FROM_VERTEX == 24
    float correction=.04213*d+.04612*direction*LUMA_DIFF(d)+.23163*k;
#else
    float correction=.05341*d+.04325*direction*LUMA_DIFF(d)+.22852*k;
#endif
#if FROM_VERTEX == 22 && !defined(VERTICAL)
    correction*=255./219.;
#endif
#undef LUMA_DIFF
    const float cap=.092;
#endif
    float adjust=clamp(correction,-cap,cap);
#ifdef VERTICAL
    pixel=vec4(c+adjust,1.);
#elif FROM_VERTEX == 22
    pixel=vec4(yuv_2_rgb(c,itu_709),(yc*255.-16.)/219.)+adjust;
#else
    pixel=vec4(c,yc)+adjust;
#endif
#endif
#elif FROM_VERTEX >= 15
    // Adjacent fragments reconstruct opposite quarter phases of the same
    // source pixel. Recover extra neighbours from the interpolated taps.
    // Derivatives stay outside divergent control flow. See tests/ink-fit.py.
    vec3 d=2.*c-a-b;
    vec3 room=max(abs(b-a)-abs(d),vec3(0.));
    vec3 limited=clamp(d,-room,room);
#ifdef VERTICAL
    highp float phase=fract(gl_FragCoord.y*.5)*4.-2.;
#define AXIS_DIFF dFdy
#else
    highp float phase=fract(gl_FragCoord.x*.5)*4.-2.;
#define AXIS_DIFF dFdx
#endif
    mediump float direction=phase;
#if FROM_VERTEX == 17
    // Move the common linear combination inside the derivative. Each
    // phase uses the same three interpolated samples and two differences.
    vec3 farTerm=AXIS_DIFF(b-a);
    vec3 slope=AXIS_DIFF(.04694*d+.12055*limited-.09645*c);
    vec3 adjust=.07229*d-.00823*farTerm+direction*slope+.09880*limited+
                .14771*clamp(farTerm,-room,room);
#elif FROM_VERTEX == 15
    vec3 adjust=.07094*d+.03627*AXIS_DIFF(b-a)+.03035*direction*AXIS_DIFF(d)+.21382*limited;
#else
    vec3 adjust=.05341*d+.04325*direction*AXIS_DIFF(d)+.22852*limited;
#endif
#undef AXIS_DIFF
    pixel=vec4(c+clamp(adjust,-.092,.092),1.);
#elif FROM_VERTEX == 13
    // Strong recovery inside a transition, soft correction in flat regions.
    vec3 d=2.*c-a-b;
    vec3 room=max(abs(b-a)-abs(d),vec3(0.))*.192;
    vec3 adjust=d*.068+clamp(d*.246,-room,room);
    pixel=vec4(c+clamp(adjust,-.087,.087),1.);
#elif FROM_VERTEX == 14
    // A shared luma correction avoids amplifying chroma noise independently.
    const vec3 y=vec3(.2126,.7152,.0722);
    float d=dot(2.*c-a-b,y);
    float room=max(abs(dot(b-a,y))-abs(d),0.)*.192;
    float adjust=.068*d+clamp(d*.246,-room,room);
    pixel=vec4(c+clamp(adjust,-.087,.087),1.);
#else
    vec3 d=(2.*c-a-b)*.1175429;
    vec3 corrected=c+clamp(d,-.049,.049);
#ifdef HDR
    pixel=vec4(colorize(corrected),1.);
#else
    pixel=vec4(corrected,1.);
#endif
#endif
#elif defined(FROM_VERTEX)
    vec3 c=texture(video,centerUV).rgb;
    vec3 east=texture(video,pairX.xy).rgb;
    vec3 west=texture(video,pairX.zw).rgb;
    vec3 north=texture(video,pairY.xy).rgb;
    vec3 south=texture(video,pairY.zw).rgb;
    vec3 d=(4.*c-east-west-north-south)*.1278898;
#if FROM_VERTEX == 11
    d=clamp(d,-.077,.077);
#elif FROM_VERTEX == 10
    // Roll off the overshoot at isolated high contrast transitions.
    d*=clamp(1.24-abs(d)*6.,0.,1.);
    d=clamp(d,-.058,.058);
#else
    d=clamp(d,-.063,.063);
#endif
#ifdef HDR
    pixel=vec4(colorize(c+d),1.);
#else
    pixel=vec4(c+d,1.);
#endif
#else
    highp vec2 xy=vec2(uv.x,1.-uv.y);
#ifdef OES
    highp vec2 q=(st*vec4(uv,0.,1.)).xy;
#ifdef FIXED
    // At 2x, all sample coordinates are at +/- one quarter texel.
    // Mode 7 matches the Catmull-Rom coefficients on each axis. Mode 6
    // uses the least-squares phase fit from tests/phase-fit.py.
#if FIXED == 7
    const highp float offset=1.;
    const float k=.09375;
#else
    const highp float offset=1.25;
    const float k=.1278898;
#endif
    const highp vec2 dx=vec2(offset/1920.,0.);
    const highp vec2 dy=vec2(0.,offset/1080.);
    vec3 rgb=texture(video,q).rgb;
    vec3 left=texture(video,q-dx).rgb;
    vec3 right=texture(video,q+dx).rgb;
    vec3 up=texture(video,q-dy).rgb;
    vec3 down=texture(video,q+dy).rgb;
    vec3 detail=k*((rgb*2.-left-right)+(rgb*2.-up-down));
#if FIXED == 8
    // Reduce large overshoots near very dark ink and bright lettering.
    vec3 room=min(rgb,1.-rgb);
    vec3 limits=min(vec3(.079),.007+max(room,vec3(0.))*.55);
    rgb+=clamp(detail,-limits,limits);
#else
    rgb+=clamp(detail,-.063,.063);
#endif
#elif defined(PHASE)
    // The two quarter-pixel phases have different tap positions. Fold
    // adjacent weights into the bilinear sampler before adding side lobes.
    highp vec2 signXY=vec2((ivec2(gl_FragCoord.xy)&ivec2(1))*2-1);
    highp vec2 stepUV=(st*vec4(signXY/vec2(1920.,1080.),0.,0.)).xy;
#if PHASE == 5
    const highp float t=.2535;
    const float nearW=.1292239;
    const float farW=.0947507;
#else
    const highp float t=.156;
    const float nearW=.0813149;
#endif
    highp vec2 tc=q+(t-.25)*stepUV;
    vec3 rgb=texture(video,tc).rgb;
    vec3 n1=texture(video,tc-vec2((1.+t)*stepUV.x,0)).rgb;
    vec3 n2=texture(video,tc-vec2(0,(1.+t)*stepUV.y)).rgb;
    vec3 correction=nearW*((rgb-n1)+(rgb-n2));
#if PHASE == 5
    vec3 f1=texture(video,tc+vec2((2.-t)*stepUV.x,0)).rgb;
    vec3 f2=texture(video,tc+vec2(0,(2.-t)*stepUV.y)).rgb;
    correction+=farW*((rgb-f1)+(rgb-f2));
#endif
    rgb+=clamp(correction,-.063,.063);
#else
    vec3 rgb=texture(video,q).rgb;
#endif
#ifdef EDGE
    highp vec2 px=vec2(1./1920.,1./1080.);
    vec3 bl=texture(video,q-px).rgb;
    vec3 tr=texture(video,q+px).rgb;
    vec3 tl=texture(video,q+vec2(-px.x,px.y)).rgb;
    vec3 br=texture(video,q+vec2(px.x,-px.y)).rgb;
    vec3 blur=(bl+tr+tl+br)*.25;
    float delta=dot(rgb-blur,vec3(.2126,.7152,.0722));
    rgb+=clamp(delta*.33,-.035,.035);
#endif
    pixel=vec4(colorize(rgb),1.);
#elif defined(BLIT)
    pixel=texture(enlarged,uv);
#else
#ifdef RECONSTRUCT
    ivec2 pos=ivec2(gl_FragCoord.xy);
    pos.y=2159-pos.y;
    vec4 quad=texelFetch(enlarged,pos/2,0);
    float y=quad[(pos.x&1)+2*(pos.y&1)];
#else
    float lum=texture(yy,xy).r;
#ifdef EDGE
    float a=textureOffset(yy,xy,ivec2(-1,0)).r;
    float b=textureOffset(yy,xy,ivec2(1,0)).r;
    float c=textureOffset(yy,xy,ivec2(0,-1)).r;
    float d=textureOffset(yy,xy,ivec2(0,1)).r;
    float residual=lum-(a+b+c+d)*.25;
    float low=min(min(a,b),min(c,d)),high=max(max(a,b),max(c,d));
    lum=clamp(lum+clamp(residual*.46,-.045,.045),min(low,lum),max(high,lum));
#endif
    float y=(lum*255.-16.)/219.;
#endif
    vec2 chroma=(vec2(texture(cb,xy).r,texture(cr,xy).r)*255.-128.)/224.;
    vec3 rgb=y+vec3(1.5748*chroma.y,-.187324*chroma.x-.468124*chroma.y,1.8556*chroma.x);
    pixel=vec4(colorize(rgb),1.);
#endif
#endif
}
