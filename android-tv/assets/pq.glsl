// Fused 1080p luma super-resolution and an adaptive Rec.2020 PQ 10-bit
// output. Two source pixels per work item, writing planar yuv420p10le.
uniform sampler2D cb;
uniform sampler2D cr;
uniform highp sampler3D scene;
uniform highp float cubeSide;
highp vec3 look(highp vec3 rgb) {
    highp vec3 coords=(sqrt(clamp(rgb,0.,1.))*(cubeSide-1.)+.5)/cubeSide;
    return textureLod(scene,coords,0.).rgb;
}
highp vec3 to2020(highp vec3 rgb) {
    highp vec3 v=look(rgb);
    highp float y=dot(v,vec3(.2627,.6780,.0593));
    return vec3(y,(v.b-y)/1.8814,(v.r-y)/1.4746);
}
uint pair10(highp vec2 levels) {
    uvec2 q=uvec2(clamp(floor(levels+.5),0.,1023.));
    return q.x|(q.y<<16u);
}
highp vec2 blockOut(int x,int j,vec4 px,int outY) {
    highp vec2 ij=vec2(x,j);
    ij=(ij+.5)/vec2(1920.,1080.);
    highp vec2 uv=(vec2(textureLod(cb,ij,0.).r,textureLod(cr,ij,0.).r)*255.-128.)/224.;
    highp vec3 chrom=vec3(1.5748*uv.y,-.187324*uv.x-.468124*uv.y,1.8556*uv.x);
#ifdef ESTIMATE_DERIVATIVE
    // Two LUT queries sample the ends of the tiny block. A flat block
    // has an exact result. Use four queries at a high-contrast edge.
    highp float lo=min(min(px.x,px.y),min(px.z,px.w));
    highp float hi=max(max(px.x,px.y),max(px.z,px.w));
    highp vec3 a,b,c,d;
    if(hi-lo<.12){
        highp vec3 v0=to2020(chrom+lo),v1=to2020(chrom+hi);
        highp vec4 w=(px-lo)/max(hi-lo,.00001);
        a=mix(v0,v1,w.x);b=mix(v0,v1,w.y);c=mix(v0,v1,w.z);d=mix(v0,v1,w.w);
    }else{
        a=to2020(chrom+px.x); b=to2020(chrom+px.y);
        c=to2020(chrom+px.z); d=to2020(chrom+px.w);
    }
#else
    highp vec3 a=to2020(chrom+px.x),b=to2020(chrom+px.y);
    highp vec3 c=to2020(chrom+px.z),d=to2020(chrom+px.w);
#endif
    planes[outY]=pair10(64.+876.*vec2(a.x,b.x));
    planes[outY+1920]=pair10(64.+876.*vec2(c.x,d.x));
    return 512.+224.*(a.yz+b.yz+c.yz+d.yz);
}
void main(){
    int i=int(gl_GlobalInvocationID.x)*2,j=int(gl_GlobalInvocationID.y);
    ivec3 rows=ivec3(max(j-1,0),j,min(j+1,1079));
    vec3 a=column(max(i-1,0),rows),b=column(i,rows);
    vec3 c=column(i+1,rows),d=column(min(i+2,1919),rows);
    int outY=j*3840+i;
    highp vec2 p=blockOut(i,j,fine(a,b,c),outY);
    highp vec2 q=blockOut(i+1,j,fine(b,c,d),outY+1);
    int uv=j*960+(i>>1);
    planes[4147200+uv]=pair10(vec2(p.x,q.x));
    planes[5184000+uv]=pair10(vec2(p.y,q.y));
}
