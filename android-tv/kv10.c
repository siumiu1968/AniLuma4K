// Stand-alone throughput control. Android does not guarantee any UHD encoder.
// Encode actual 10-bit YUV, then play the resulting stream via MediaCodec.
#include <stdint.h>
#include <string.h>
#include <stdlib.h>
#include <jni.h>
#include "kvazaar.h"
#define KVMETHOD(name) Java_org_aulama_lab_hdrprobe_TenBit_##name
typedef struct KRun{
    const kvz_api *api;
    kvz_encoder *enc;
    int w,h,index;
} KRun;
static void done(KRun *k){
    if(k){if(k->enc)k->api->encoder_close(k->enc);free(k);}
}
JNIEXPORT jlong JNICALL KVMETHOD(begin)(JNIEnv *env,jclass cls,jint wide,jint qp,jint threads){
    const kvz_api *api=kvz_api_get(10);
    if(!api||sizeof(kvz_pixel)!=2||threads<1||threads>4||qp<12||qp>42)return 0;
    kvz_config *cfg=api->config_alloc();if(!cfg)return 0;
    KRun *k=calloc(1,sizeof(KRun));
    if(!k){api->config_destroy(cfg);return 0;}
    k->api=api;
    if(!api->config_init(cfg)||!api->config_parse(cfg,"preset","ultrafast")||!api->config_parse(cfg,"gop","0"))goto fail;
    cfg->width=k->w=wide?3840:1920; cfg->height=k->h=wide?2160:1080;
    cfg->input_bitdepth=10;cfg->framerate_num=24;cfg->framerate_denom=1;cfg->framerate=24;
    cfg->qp=qp;cfg->level=wide?51:41;cfg->high_tier=1;cfg->threads=threads;cfg->owf=0;cfg->wpp=1;
    cfg->hash=KVZ_HASH_NONE;cfg->aud_enable=0;
    cfg->vps_period=-1;cfg->intra_period=24;cfg->open_gop=0;cfg->add_encoder_info=0;
    cfg->vui.colorprim=9;cfg->vui.transfer=16;cfg->vui.colormatrix=9;cfg->vui.fullrange=0;
    cfg->vui.sar_width=cfg->vui.sar_height=1;
    k->enc=api->encoder_open(cfg);if(!k->enc)goto fail;
    api->config_destroy(cfg);return (jlong)(uintptr_t)k;
fail:
    api->config_destroy(cfg);done(k);return 0;
}
JNIEXPORT jint JNICALL KVMETHOD(send)(JNIEnv *env,jclass cls,jlong handle,jobject pixels,jobject dest,jint command){
    KRun *k=(KRun*)(uintptr_t)handle;
    if(!k||!dest||command<0||command>2)return -1;
    uint8_t *dst=(*env)->GetDirectBufferAddress(env,dest);
    jlong space=(*env)->GetDirectBufferCapacity(env,dest);
    if(!dst||space<=0)return -2;
    kvz_data_chunk *chunks=NULL;
    uint32_t bytes=0;
    int ok=0;
    if(command==1)ok=k->api->encoder_headers(k->enc,&chunks,&bytes);
    else{
        kvz_picture *pic=NULL;
        if(command==0){
            if(!pixels||(*env)->GetDirectBufferCapacity(env,pixels)<k->w*k->h*3)return -3;
            uint16_t *src=(*env)->GetDirectBufferAddress(env,pixels);
            if(!src)return -4;
            pic=k->api->picture_alloc(k->w,k->h);
            if(!pic)return -5;
            pic->pts=k->index++;
            for(int i=0;i<3;i++){
                int w=i?k->w/2:k->w,h=i?k->h/2:k->h,stride=i?pic->stride/2:pic->stride;
                kvz_pixel *row=i==0?pic->y:i==1?pic->u:pic->v;
                for(int j=0;j<h;j++){memcpy(row,src,w*2);row+=stride;src+=w;}
            }
        }
        ok=k->api->encoder_encode(k->enc,pic,&chunks,&bytes,NULL,NULL,NULL);
        if(pic)k->api->picture_free(pic);
    }
    int n=0;
    if(!ok||bytes>space)n=-6;
    else for(kvz_data_chunk *c=chunks;c;c=c->next){
        if(c->len>KVZ_DATA_CHUNK_SIZE||c->len+n>bytes){n=-7;break;}
        memcpy(dst+n,c->data,c->len);n+=c->len;
    }
    if(chunks)k->api->chunk_free(chunks);
    if(n>=0&&n!=bytes)return -8;
    return n;
}
JNIEXPORT void JNICALL KVMETHOD(end)(JNIEnv *env,jclass cls,jlong h){done((KRun*)(uintptr_t)h);}
