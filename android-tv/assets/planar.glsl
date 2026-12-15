#version 300 es
precision highp float;
in highp vec2 uv;
layout(location=0) out vec4 pixel;
uniform sampler2D yy;
uniform sampler2D cb;
uniform sampler2D cr;
void main(){
    float y=(texture(yy,uv).r*255.-16.)/219.;
    float u=(texture(cb,uv).r*255.-128.)/224.;
    float v=(texture(cr,uv).r*255.-128.)/224.;
    vec3 rgb=clamp(vec3(y+1.5748*v,y-.187324*u-.468124*v,y+1.8556*u),0.,1.);
    float l=dot(rgb,vec3(.299,.587,.114));
#ifdef REFERENCE
    pixel=vec4(rgb,1.);
#else
    pixel=vec4(l,(rgb.b-l)*.564334+.501960784,(rgb.r-l)*.713267+.501960784,1.);
#endif
}
