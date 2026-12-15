#include <libavcodec/avcodec.h>
#include <libavutil/mem.h>
#include <libavutil/cpu.h>

typedef struct {
    AVCodecContext *codec;
    AVFrame *frame[3];
    AVPacket *pkt;
} LocalAvc;

static void avcDelete(LocalAvc* a){
    if (!a) return;
    for(int i=0;i<3;i++)av_frame_free(&a->frame[i]); av_packet_free(&a->pkt);
    avcodec_free_context(&a->codec); free(a);
}
JNIEXPORT void JNICALL METHOD(avcClose)(JNIEnv *env,jclass cls,jlong h){
    avcDelete((LocalAvc*)(intptr_t)h);
}
JNIEXPORT jlong JNICALL METHOD(avcOpen)(JNIEnv *env,jclass cls,jobject csd,jint len,jint threads) {
    if (len<=0 || len>(*env)->GetDirectBufferCapacity(env,csd) || threads<1 || threads>4) return 0;
    const AVCodec *decoder=avcodec_find_decoder(AV_CODEC_ID_H264);
    if (!decoder || !(av_get_cpu_flags() & AV_CPU_FLAG_NEON)) return 0;
    LocalAvc *a=calloc(1,sizeof(*a)); if(!a) return 0;
    AVCodecContext *ctx=a->codec=avcodec_alloc_context3(decoder);
    for(int i=0;i<3;i++){a->frame[i]=av_frame_alloc();if(!a->frame[i])goto fail;} a->pkt=av_packet_alloc();
    if(!ctx || !a->pkt) goto fail;
    ctx->thread_count=threads;
    ctx->thread_type=FF_THREAD_FRAME|FF_THREAD_SLICE;
    ctx->max_pixels=1920*1200;
    ctx->extradata_size=len;
    ctx->extradata=av_mallocz(len+AV_INPUT_BUFFER_PADDING_SIZE);
    if(!ctx->extradata)goto fail;
    memcpy(ctx->extradata,(*env)->GetDirectBufferAddress(env,csd),len);
    if(avcodec_open2(ctx,decoder,NULL)<0)goto fail;
    return (jlong)(intptr_t)a;
fail: avcDelete(a); return 0;
}
JNIEXPORT jint JNICALL METHOD(avcSend)(JNIEnv *env,jclass cls,jlong h,jobject buf,jint size,jlong pts) {
    LocalAvc *a=(LocalAvc*)(intptr_t)h;
    if(!a||size<4||size>(*env)->GetDirectBufferCapacity(env,buf))return -1;
    int r=av_new_packet(a->pkt,size); if(r<0)return r;
    uint8_t *b=a->pkt->data;
    memcpy(b,(*env)->GetDirectBufferAddress(env,buf),size);
    a->pkt->pts=pts;
    if(!(b[0]==0&&b[1]==0&&(b[2]==1||(b[2]==0&&b[3]==1)))){
        for(int k=0;k<size;){
            if(k>size-4){r=-2;goto finish;}
            uint32_t n=((uint32_t)b[k]<<24)|(b[k+1]<<16)|(b[k+2]<<8)|b[k+3];
            if(n==0||n>(uint32_t)(size-k-4)){r=-3;goto finish;}
            b[k]=b[k+1]=b[k+2]=0;b[k+3]=1;k+=n+4;
        }
    }
    r=avcodec_send_packet(a->codec,a->pkt);
finish:
    av_packet_unref(a->pkt);
    return r;
}
JNIEXPORT jlong JNICALL METHOD(avcFrame)(JNIEnv *env,jclass cls,jlong h,jint slot) {
    LocalAvc *a=(LocalAvc*)(intptr_t)h;
    if(!a || slot<0 || slot>=3)return -1;
    AVFrame *f=a->frame[slot];
    int r=avcodec_receive_frame(a->codec,f);
    if(r==AVERROR(EAGAIN))return 0;
    if(r<0)return r;
    return f->pts;
}
JNIEXPORT jlong JNICALL METHOD(avcUpload)(JNIEnv *env,jclass cls,jlong h,jint slot){
    LocalAvc *a=(LocalAvc*)(intptr_t)h;
    if(!a || slot<0 || slot>=3)return -1;
    AVFrame *f=a->frame[slot];
    jlong pts=f->pts;
    if(f->format!=AV_PIX_FMT_YUV420P||f->width!=1920||f->height!=1080)pts=-2;
    for(int k=0;k<3&&pts>0;k++){
        int w=k?960:1920, rows=k?540:1080;
        if(!f->data[k]||f->linesize[k]<w){pts=-3;break;}
        glActiveTexture(GL_TEXTURE1+k);
        glPixelStorei(GL_UNPACK_ROW_LENGTH,f->linesize[k]);
        glTexSubImage2D(GL_TEXTURE_2D,0,0,0,w,rows,GL_RED,GL_UNSIGNED_BYTE,f->data[k]);
    }
    glPixelStorei(GL_UNPACK_ROW_LENGTH,0);glActiveTexture(GL_TEXTURE0);
    av_frame_unref(f);return pts;
}
