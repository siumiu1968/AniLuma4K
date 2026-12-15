// HDRTVNet++ AGCM port, weight order from AniLuma4K 0.1.0. See assets/notices.
// CPU work is amortized over a scene. The GPU samples one small 3D LUT.
#ifndef AULAMA_AGCM_H
#define AULAMA_AGCM_H
#include <stdint.h>
#include <stdlib.h>
#include <math.h>
#include <string.h>
#define AW 112
#define AH 64
#define ABYTES (8 + 35251*4)
#define AN 17
typedef float ag4 __attribute__((vector_size(16)));
static inline float agdot(const float* a,const float* b,int n,float z){
    for(int i=0;i<n;i++)z+=a[i]*b[i];
    return z;
}
static int make_features(const float *wt,const uint8_t *rgb,float *features) {
    const int ch[6]={3,16,32,64,128,128};
    float *ab=malloc(2*AW*AH*4*sizeof(float));
    if(!ab)return -1;
    float *src=ab,*dst=ab+AW*AH*4,*writable;
    int w=AW,h=AH;
    for(int p=0;p<w*h;p++)for(int k=0;k<3;k++)src[p*3+k]=rgb[p*4+k]/255.f;
    const float *params=wt;
    for(int j=0;j<5;j++){
        int ci=ch[j],co=ch[j+1],nw=(w+1)/2,nh=(h+1)/2;
        const float *weight=params,*bias=params+ci*co;
        params=bias+co;
        for(int y=0;y<nh;y++)for(int x=0;x<nw;x++){
            float a[128]={0};int live=0;
            for(int ry=y?2*y-1:0;ry<=2*y+1&&ry<h;ry++)for(int rx=x?2*x-1:0;rx<=2*x+1&&rx<w;rx++){
                const float *in=src+(ry*w+rx)*ci;
                for(int c=0;c<ci;c++)a[c]+=in[c];
                live++;
            }
            for(int c=0;c<ci;c++)a[c]*=1.f/9;
            for(int c=0;c<co;c++){
                float v=agdot(a,weight+c*ci,ci,bias[c]*(live/9.f));
                dst[(y*nw+x)*co+c]=v>=0?v:.2f*v;
            }
        }
        int n=nw*nh;
        if(j<4){
            const float *gamma=params,*beta=params+co;params+=2*co;
            for(int c=0;c<co;c++){
                double mean=0,var=0;
                for(int p=0;p<n;p++)mean+=dst[p*co+c];
                mean/=n;
                for(int p=0;p<n;p++){double d=dst[p*co+c]-mean;var+=d*d;}
                double scale=gamma[c]/sqrt(var/n+1.e-5);
                for(int p=0;p<n;p++)dst[p*co+c]=(float)((dst[p*co+c]-mean)*scale+beta[c]);
            }
        }
        w=nw;h=nh;writable=dst;dst=src;src=writable;
    }
    float pooled[128]={0};
    for(int c=0;c<128;c++){
        double sum=0;for(int i=0;i<w*h;i++)sum+=src[i*128+c];
        pooled[c]=(float)(sum/(w*h));
    }
    for(int i=0;i<6;i++)features[i]=agdot(pooled,params+128*i,128,params[128*6+i]);
    free(ab);
    return (int)(params-wt)+128*6+6;
}
static inline float code2nits(float v){
    float x=powf(fminf(fmaxf(v,0),1),32.f/2523);
    return 10000.f*powf(fmaxf(0,x-3424.f/4096)/(2413.f/128-2392.f/128*x),16384.f/2610);
}
static inline float nits2code(float n){
    float p=powf(fminf(fmaxf(n*.0001f,0),1),2610.f/16384);
    return powf((3424.f/4096+2413.f/128*p)/(1+2392.f/128*p),2523.f/32);
}
static inline float invsrgb(float v){return v<.04045f?v/12.92f:powf((v+.055f)/1.055f,2.4f);}
static inline float bound(float x,float a,float b){return fminf(b,fmaxf(a,x));}
// Calibrate the model's BT.2020 PQ output for an Android TV. Diffuse
// white = 203 cd/m2. Keep the source hue, constrain excursions and keep black black.
static void tv_look(float r,float g,float b,float *q,float mix){
    float lr=invsrgb(r),lg=invsrgb(g),lb=invsrgb(b);
    float prim[3]={.627404f*lr+.329283f*lg+.043313f*lb,.069097f*lr+.91954f*lg+.011363f*lb,
        .016391f*lr+.088013f*lg+.895596f*lb};
    float source=.2627f*prim[0]+.678f*prim[1]+.0593f*prim[2];
    const float mr=code2nits(q[0]),mg=code2nits(q[1]),mb=code2nits(q[2]);
    float model=(.2627f*mr+.678f*mg+.0593f*mb)*.01f;
    float t=bound((source-.55f)/.43f,0,1),ex=fmaxf(0,model-source);
    float corrected=source-.10f*fmaxf(0,source-model)+t*t*(3-2*t)*.45f*ex/(.45f+ex);
    float gain=203.f*(1+mix*(corrected/fmaxf(1.e-7f,source)-1));
    for(int c=0;c<3;c++)q[c]=nits2code(bound(prim[c]*gain,0.f,315.f));
}
// First & middle layers share four-output SIMD rows. Only the 6 scene
// descriptors vary, so scale and bias are fused into the row once per scene.
static int agcm_points(const uint8_t *bytes,const uint8_t *rgba,float *out,int side,float *features,int tv,float mix,const float *points,int count){
    if(!bytes||!rgba||!out||!features||side<2||side>33||memcmp(bytes,"AGCM01\0\0",8)!=0)return -1;
    const float *w=(const float*)(bytes+8);
    int start=make_features(w,rgba,features);
    if(start<0)return -2;
    const int ins[3]={3,64,64},outs[3]={64,64,3};
    const float *cond=w+start,*layer=cond+14*(64+64+3);
    ag4 rows[(3+64)*16],bias[32];float last[3][64],off[3];
    for(int j=0;j<3;j++){
        int ci=ins[j],co=outs[j];
        for(int c=0;c<co;c++){
            float sc=1+agdot(features,cond+c*6,6,cond[6*co+c]);
            float sh=agdot(features,cond+7*co+c*6,6,cond[13*co+c]);
            float b=layer[ci*co+c]*sc+sh;
            if(j==2)off[c]=b;else bias[j*16+c/4][c%4]=b;
            for(int k=0;k<ci;k++){
                float v=layer[ci*c+k]*sc;
                if(j==2)last[c][k]=v;else rows[((j?3:0)+k)*16+c/4][c%4]=v;
            }
        }
        cond+=14*co;layer+=ci*co+co;
    }
    if(layer!=w+35251)return -3;
    float step=1.f/(side-1);
    if(!points)count=side*side*side;
    for(int i=0;i<count;i++){
        int x=i%side,y=(i/side)%side,z=i/(side*side);
        float r=points?points[i*3]:x*step,g=points?points[i*3+1]:y*step,b=points?points[i*3+2]:z*step;
        // Sampling coordinates use sqrt(rgb) for the TV curve. Squared
        // knots resolve near black where PQ changes much faster.
        if(tv==2&&!points){r*=r;g*=g;b*=b;}
        float h1[64],h2[64];ag4 res[16];
        for(int j=0;j<16;j++){
            ag4 a=bias[j]+r*rows[j]+g*rows[j+16]+b*rows[j+32];
            for(int i=0;i<4;i++)h1[4*j+i]=a[i]>0?a[i]:0;
            res[j]=bias[16+j];
        }
        for(int k=0;k<64;k++){
            if(h1[k]<=0)continue;
            const ag4 *wt=&rows[(3+k)*16];
            for(int j=0;j<16;j++)res[j]+=wt[j]*h1[k];
        }
        for(int j=0;j<16;j++)for(int i=0;i<4;i++)h2[4*j+i]=res[j][i]>0?res[j][i]:0;
        for(int c=0;c<3;c++){
            out[c]=agdot(h2,last[c],64,off[c]);
            if(!isfinite(out[c]))return -4;
        }
        out[3]=1;
        if(tv)tv_look(r,g,b,out,mix);
        out+=4;
    }
    return 0;
}
static int agcm_lut(const uint8_t *bytes,const uint8_t *rgba,float *out,int side,float *features,int tv,float mix){
    return agcm_points(bytes,rgba,out,side,features,tv,mix,NULL,0);
}
#endif
