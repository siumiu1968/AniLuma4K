// Lightweight AGCM scene transform. Construct 17^3 cube on CPU, upload
// once per scene. No per-pixel transfers between CPU and GPU for the LUT.
#include "agcm.h"
static void *direct_bytes(JNIEnv *env,jobject x,jlong n){
    if(!x||(*env)->GetDirectBufferCapacity(env,x)<n)return NULL;
    return (*env)->GetDirectBufferAddress(env,x);
}
JNIEXPORT jint JNICALL METHOD(sceneLut)(JNIEnv *env,jclass cls,jobject w,jobject pixels,jobject lut,jint tv,jint side) {
    if(side<2||side>33)return -9;
    const uint8_t *weight=direct_bytes(env,w,ABYTES),*sample=direct_bytes(env,pixels,AW*AH*4);
    float *out=direct_bytes(env,lut,(jlong)side*side*side*16);
    float state[6];
    return agcm_lut(weight,sample,out,side,state,tv,1.f);
}
JNIEXPORT jint JNICALL METHOD(sceneSample)(JNIEnv *env,jclass cls,jlong h,jint slot,jobject pixels) {
    LocalAvc *a=(LocalAvc*)(intptr_t)h;
    uint8_t *rgba=direct_bytes(env,pixels,AW*AH*4);
    if(!a||!rgba||slot<0||slot>=3)return -1;
    AVFrame *f=a->frame[slot];
    if(!f||f->format!=AV_PIX_FMT_YUV420P||f->width!=1920||f->height!=1080)return -2;
    for(int c=0;c<3;c++)if(!f->data[c]||f->linesize[c]<(c?960:1920))return -3;
    for(int y=0;y<AH;y++)for(int x=0;x<AW;x++){
        int i=(2*x+1)*1920/(2*AW),j=(2*y+1)*1080/(2*AH);
        // Four taps in a 16x16 footprint for a stable scene estimate.
        int a0=0,u=0,v=0;
        for(int dy=-4;dy<=4;dy+=8)for(int dx=-4;dx<=4;dx+=8){
            a0+=f->data[0][(j+dy)*f->linesize[0]+(i+dx)];
            u+=f->data[1][((j+dy)>>1)*f->linesize[1]+((i+dx)>>1)];
            v+=f->data[2][((j+dy)>>1)*f->linesize[2]+((i+dx)>>1)];
        }
        float Y=(a0-64)*(255.f/(219*4)),B=(u-512)*(255.f/(224*4)),R=(v-512)*(255.f/(224*4));
        *rgba++=(uint8_t)bound(Y+1.5748f*R+.5f,0,255);
        *rgba++=(uint8_t)bound(Y-.187324f*B-.468124f*R+.5f,0,255);
        *rgba++=(uint8_t)bound(Y+1.8556f*B+.5f,0,255);*rgba++=255;
    }
    return 0;
}
JNIEXPORT void JNICALL METHOD(temporal)(JNIEnv *env,jclass cls,jobject prev,jobject now,jint side) {
    if(side<2||side>33)return;
    int n=side*side*side*4;
    const float *a=direct_bytes(env,prev,n*4);
    float *b=direct_bytes(env,now,n*4);
    if(!a||!b)return;
    for(int i=0;i<n;i++)b[i]=.6f*a[i]+.4f*b[i];
}
