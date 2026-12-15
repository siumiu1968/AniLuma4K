#include "agcm.h"
static const int cubeSide=33;
static float cubeData[33*33*33*4],prevCube[33*33*33*4];
static uint8_t rgba[AH*AW*4];
static NSData *model;
static int lutCount;
static double lutSeconds;
static void relight(CVPixelBufferRef pixel,id<MTLTexture> cube) {
    double start=now();
    OK(CVPixelBufferLockBaseAddress(pixel,kCVPixelBufferLock_ReadOnly));
    const uint8_t *l=CVPixelBufferGetBaseAddressOfPlane(pixel,0), *uv=CVPixelBufferGetBaseAddressOfPlane(pixel,1);
    size_t stride=CVPixelBufferGetBytesPerRowOfPlane(pixel,0),cs=CVPixelBufferGetBytesPerRowOfPlane(pixel,1);
    uint8_t *dst=rgba;
    for(int y=0;y<AH;y++)for(int x=0;x<AW;x++){
        int i=(2*x+1)*1920/(2*AW),j=(2*y+1)*1080/(2*AH);
        int a0=0,u=0,v=0;
        for(int dy=-4;dy<=4;dy+=8)for(int dx=-4;dx<=4;dx+=8){
            a0+=l[(j+dy)*stride+i+dx];
            const uint8_t *p=uv+((j+dy)>>1)*cs+((i+dx)&~1);
            u+=p[0];v+=p[1];
        }
        float Y=(a0-64)*(255.f/(219*4)),B=(u-512)*(255.f/(224*4)),R=(v-512)*(255.f/(224*4));
        *dst++=(uint8_t)bound(Y+1.5748f*R+.5f,0,255);
        *dst++=(uint8_t)bound(Y-.187324f*B-.468124f*R+.5f,0,255);
        *dst++=(uint8_t)bound(Y+1.8556f*B+.5f,0,255);
        *dst++=255;
    }
    OK(CVPixelBufferUnlockBaseAddress(pixel,kCVPixelBufferLock_ReadOnly));
    float features[6];
    if(agcm_lut(model.bytes,rgba,cubeData,cubeSide,features,2,1.f)!=0)exit(12);
    if(lutCount>0)for(int i=0;i<33*33*33*4;i++)cubeData[i]=.6f*prevCube[i]+.4f*cubeData[i];
    memcpy(prevCube,cubeData,sizeof(cubeData));
    [cube replaceRegion:MTLRegionMake3D(0,0,0,cubeSide,cubeSide,cubeSide) mipmapLevel:0 slice:0 withBytes:cubeData bytesPerRow:cubeSide*16 bytesPerImage:cubeSide*cubeSide*16];
    lutSeconds+=now()-start;lutCount++;
}
static void saveLuma(CVPixelBufferRef image,int crop,bool rec709) {
    OK(CVPixelBufferLockBaseAddress(image,kCVPixelBufferLock_ReadOnly));
    FILE *out=fopen("deps/assist-reference.y16",crop?"ab":"wb");
    if(!out)exit(8);
    const uint16_t *src=CVPixelBufferGetBaseAddressOfPlane(image,0);
    size_t stride=CVPixelBufferGetBytesPerRowOfPlane(image,0)/2;
    int x0=216+(791*crop)%2560,y0=rec709?120+(433*crop)%1424:360+(433*crop)%996;
    uint16_t row[768];
    for(int y=y0;y<y0+432;y++){
        for(int x=0;x<768;x++)row[x]=src[y*stride+x0+x]>>6;
        if(fwrite(row,2,768,out)!=768)exit(8);
    }
    if(fclose(out))exit(8);
    OK(CVPixelBufferUnlockBaseAddress(image,kCVPixelBufferLock_ReadOnly));
}
static void savePlanes(CVPixelBufferRef pixel) {
    OK(CVPixelBufferLockBaseAddress(pixel,kCVPixelBufferLock_ReadOnly));
    FILE *f=fopen("deps/metalpq.yuv","wb");
    if(!f)exit(8);
    const uint16_t *l=CVPixelBufferGetBaseAddressOfPlane(pixel,0), *uv=CVPixelBufferGetBaseAddressOfPlane(pixel,1);
    size_t stride=CVPixelBufferGetBytesPerRowOfPlane(pixel,0)/2,cs=CVPixelBufferGetBytesPerRowOfPlane(pixel,1)/2;
    uint16_t row[3840];
    for(int i=0;i<3;i++){
        int h=i?1080:2160,w=i?1920:3840;
        for(int y=0;y<h;y++){
            for(int x=0;x<w;x++)row[x]=(i?uv[y*cs+x*2+i-1]:l[y*stride+x])>>6;
            if(fwrite(row,2,w,f)!=w)exit(8);
        }
    }
    fclose(f);
    OK(CVPixelBufferUnlockBaseAddress(pixel,kCVPixelBufferLock_ReadOnly));
}
