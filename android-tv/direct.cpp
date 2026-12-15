// Native 10-bit producer for SurfaceView. No changes to global display state.
// Use only NDK APIs and write only validated, linear CPU-accessible planes.
#include <jni.h>
#include <android/data_space.h>
#include <android/hdr_metadata.h>
#include <android/hardware_buffer.h>
#include <android/native_window_jni.h>
#include <android/surface_control.h>
#include <stdint.h>
#include <stdlib.h>
#include <stdio.h>
struct Layer {
    ANativeWindow *window;
    ASurfaceControl *child;
    AHardwareBuffer *buffer;
};
static void destroy(Layer *s) {
    if (!s) return;
    if (s->child) {
        ASurfaceTransaction *t=ASurfaceTransaction_create();
        ASurfaceTransaction_setVisibility(t,s->child,ASURFACE_TRANSACTION_VISIBILITY_HIDE);
        ASurfaceTransaction_reparent(t,s->child,nullptr);
        ASurfaceTransaction_apply(t);
        ASurfaceTransaction_delete(t);
        ASurfaceControl_release(s->child);
    }
    if (s->buffer) AHardwareBuffer_release(s->buffer);
    if (s->window) ANativeWindow_release(s->window);
    free(s);
}
static int sample(int x,int y,int w,int h,bool hlg) {
    static const int pq[]{64,77,90,119,167,195,268,327,431,490,551,636};
    static const int hh[]{64,73,81,97,128,149,216,287,461,580,686,816};
    int idx = y<h/10 ? (x*12/w) : 6+(x*3/w);
    return (hlg?hh:pq)[idx];
}
static bool planar(const AHardwareBuffer_Plane& p, int w,int pix){
    return p.data && p.pixelStride>=(unsigned)pix && p.pixelStride<=16 &&
           p.rowStride>=(w-1)*p.pixelStride+pix && p.rowStride<=131072 &&
           (p.pixelStride%pix)==0 && (p.rowStride%pix)==0 && (uintptr_t(p.data)%pix)==0;
}
static int fill(AHardwareBuffer *b, int w,int h, int fmt,bool hlg,jint *stats) {
    AHardwareBuffer_Planes p{};
    int ec=AHardwareBuffer_lockPlanes(b,AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN,-1,nullptr,&p);
    if (ec) {stats[3]=ec;return -3;}
    stats[4]=p.planeCount;
    bool yuv=fmt==54 || fmt==35;
    for (unsigned i=0;i<p.planeCount && i<3;i++){
        stats[5+2*i]=p.planes[i].rowStride;stats[6+2*i]=p.planes[i].pixelStride;
    }
    bool ok=false;
    if(yuv && p.planeCount==3){
        int step=fmt==54?2:1;
        ok=planar(p.planes[0],w,step)&&planar(p.planes[1],w/2,step)&&planar(p.planes[2],w/2,step);
        if(ok)for(int k=0;k<3;k++){
            auto &a=p.planes[k];
            for(int y=0;y<(k?h/2:h);y++) {
                auto row=(uint8_t*)a.data+y*a.rowStride;
                for(int x=0;x<(k?w/2:w);x++){
                    int v=k?512:sample(x,y,w,h,hlg);
                    if(step==2)*(uint16_t*)(row+x*a.pixelStride)=v<<6;
                    else row[x*a.pixelStride]=(v+2)>>2;
                }
            }
        }
    } else if(!yuv && p.planeCount==1 && planar(p.planes[0],w,4)){
        auto &a=p.planes[0];ok=true;
        for(int y=0;y<h;y++) {
            auto row=(uint8_t*)a.data+y*a.rowStride;
            for(int x=0;x<w;x++){
                unsigned v=(sample(x,y,w,h,hlg)-64)*1023/876;
                *(uint32_t*)(row+x*a.pixelStride)=fmt==43?(v|(v<<10)|(v<<20)|(3U<<30)):(0xff000000u|((v>>2)*0x010101u));
            }
        }
    }
    int u=AHardwareBuffer_unlock(b,nullptr);
    if (!ok || u) {stats[3]=u;return -4;}
    return 0;
}
static int openLayer(JNIEnv *e,jobject surface,Layer *s,int fmt,int kind,int w,int flags,jint *out) {
    if ((w!=3840&&w!=1920)||(fmt!=54&&fmt!=43&&fmt!=1&&fmt!=35))return -1;
    const int h=w*9/16;
    s->window=ANativeWindow_fromSurface(e,surface);
    if(!s->window) return -1;
    int pw=ANativeWindow_getWidth(s->window),ph=ANativeWindow_getHeight(s->window);
    if(pw<=0||ph<=0) return -1;
    out[0]=pw;out[1]=ph;
    AHardwareBuffer_Desc d{};
    d.width=w;d.height=h;d.format=fmt;d.layers=1;
    d.usage=AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN;
    if(flags&1)d.usage|=AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE;
    if(flags&2)d.usage|=AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY;
    out[2]=AHardwareBuffer_allocate(&d,&s->buffer);
    if(out[2]!=0||!s->buffer)return -2;
    int r=fill(s->buffer,w,h,fmt,kind==2,out);
    if(r<0)return r;
    s->child=ASurfaceControl_createFromWindow(s->window,"AniHDR-10bit-test");
    if(!s->child) return -5;
    ASurfaceTransaction *t=ASurfaceTransaction_create();
    ASurfaceTransaction_setZOrder(t,s->child,8);
    ASurfaceTransaction_setBuffer(t,s->child,s->buffer,-1);
    ASurfaceTransaction_setBufferTransparency(t,s->child,ASURFACE_TRANSACTION_TRANSPARENCY_OPAQUE);
    ASurfaceTransaction_setPosition(t,s->child,0,0);
    ASurfaceTransaction_setScale(t,s->child,(float)pw/w,(float)ph/h);
    bool yuv=fmt==54||fmt==35;
    ADataSpace ds=kind==2?(yuv?ADATASPACE_BT2020_ITU_HLG:ADATASPACE_BT2020_HLG):
        kind==1?(yuv?ADATASPACE_BT2020_ITU_PQ:ADATASPACE_BT2020_PQ):ADATASPACE_SRGB;
    out[11]=(int)ds;ASurfaceTransaction_setBufferDataSpace(t,s->child,ds);
    if(kind==1) {
        AHdrMetadata_smpte2086 m{{.708f,.292f},{.170f,.797f},{.131f,.046f},{.3127f,.329f},400.f,.005f};
        AHdrMetadata_cta861_3 c{400,30};
        ASurfaceTransaction_setHdrMetadata_smpte2086(t,s->child,&m);
        ASurfaceTransaction_setHdrMetadata_cta861_3(t,s->child,&c);
    }
    ASurfaceTransaction_setVisibility(t,s->child,ASURFACE_TRANSACTION_VISIBILITY_SHOW);
    ASurfaceTransaction_apply(t);
    ASurfaceTransaction_delete(t);
    return 0;
}
extern "C" JNIEXPORT jlong JNICALL Java_org_aulama_lab_hdrprobe_Direct_open(
        JNIEnv *e,jclass,jobject surface,jint fmt,jint kind,jint w,jint flags,jintArray info) {
    if (!info || e->GetArrayLength(info)<12)return -6;
    auto *s=(Layer*)calloc(1,sizeof(Layer));
    if(!s)return -7;
    jint out[12]{};
    int r=openLayer(e,surface,s,fmt,kind,w,flags,out);
    e->SetIntArrayRegion(info,0,12,out);
    if(r){destroy(s);return r;}
    return (jlong)(uintptr_t)s;
}
extern "C" JNIEXPORT void JNICALL Java_org_aulama_lab_hdrprobe_Direct_close(JNIEnv*,jclass,jlong h) {
    if(h>0)destroy((Layer*)(uintptr_t)h);
}

// Query the presentation fences for this EGL window only. A submitted buffer
// is not evidence that a display engine actually presented it.
#include <EGL/egl.h>
#include <EGL/eglext.h>
extern "C" JNIEXPORT jlong JNICALL Java_org_aulama_lab_hdrprobe_WindowTrial_timestamp(JNIEnv*,jclass,jlong id,jboolean ready) {
    EGLDisplay d=eglGetCurrentDisplay();
    EGLSurface s=eglGetCurrentSurface(EGL_DRAW);
    if(!d||!s)return -10;
    EGLint key=ready?EGL_RENDERING_COMPLETE_TIME_ANDROID:EGL_DISPLAY_PRESENT_TIME_ANDROID;
    if(id<0) {
        auto supported=(PFNEGLGETFRAMETIMESTAMPSUPPORTEDANDROIDPROC)eglGetProcAddress("eglGetFrameTimestampSupportedANDROID");
        if(!supported||(!ready&&!eglSurfaceAttrib(d,s,EGL_TIMESTAMPS_ANDROID,EGL_TRUE)))return -11;
        if(!supported(d,s,key))return -12;
        return 1;
    }
    if(!id) {
        auto next=(PFNEGLGETNEXTFRAMEIDANDROIDPROC)eglGetProcAddress("eglGetNextFrameIdANDROID");
        EGLuint64KHR seq=0;
        return next&&next(d,s,&seq)?(jlong)seq:-13;
    }
    auto query=(PFNEGLGETFRAMETIMESTAMPSANDROIDPROC)eglGetProcAddress("eglGetFrameTimestampsANDROID");
    EGLnsecsANDROID ns=EGL_TIMESTAMP_INVALID_ANDROID;
    return query&&query(d,s,(EGLuint64KHR)id,1,&key,&ns)?(jlong)ns:-14;
}
extern "C" JNIEXPORT jint JNICALL Java_org_aulama_lab_hdrprobe_WindowTrial_tag(JNIEnv* env,jclass,jobject surface) {
    ANativeWindow* w=ANativeWindow_fromSurface(env,surface);
    if(!w)return -1;
    int r=ANativeWindow_setBuffersDataSpace(w,ADATASPACE_BT2020_PQ);
    if(!r)r=ANativeWindow_getBuffersDataSpace(w);
    ANativeWindow_release(w);
    return r;
}

// Query or configure only this lab's own SurfaceView. Neither changes the
// display mode. RGB10 must be confirmed after the EGL producer attaches.
extern "C" JNIEXPORT jint JNICALL Java_org_aulama_lab_hdrprobe_WindowTrial_bufferFormat(
        JNIEnv* env,jclass,jobject view,jint visual) {
    ANativeWindow* w=ANativeWindow_fromSurface(env,view);
    if (!w)return -1;
    int ret=visual>0?ANativeWindow_setBuffersGeometry(w,0,0,visual):0;
    if(!ret)ret=ANativeWindow_getFormat(w);
    ANativeWindow_release(w);
    return ret;
}
