#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
in highp vec2 uv;
layout(location = 0) out vec4 pixel;
uniform samplerExternalOES video;
uniform highp mat4 st;
void main() {
    vec3 rgb=texture(video,(st*vec4(uv.x,1.-uv.y,0.,1.)).xy).rgb;
    float y=dot(rgb,vec3(0.299,0.587,0.114));
    pixel=vec4(y,(rgb.b-y)*.564334+.5,(rgb.r-y)*.713267+.5,1.);
}
