/* Compare only real aligned 4K luma. In each 2 x 2 cell, remove its own
 * average to score fine contrast independently from coarse brightness.
 * Reporting edge strength alone would reward halos and compression noise. */
#include <stdio.h>
#include <stdint.h>
#include <math.h>
#include <stdlib.h>
#define WIDTH 3840
#define HEIGHT 2160
#define BYTES (WIDTH*HEIGHT*3/2)
static uint8_t a[BYTES],b[BYTES];
int main(int argc,char**argv) {
    if(argc!=3)return 1;
    FILE *in=fopen(argv[1],"rb");
    int want=atoi(argv[2]);
    if(!in || want<1)return 1;
    double err=0,aa=0,bb=0,ab=0;
    long long cells=0,nonflat=0;
    for(int frame=0;frame<want;frame++){
        if(fread(a,1,BYTES,in)!=BYTES||fread(b,1,BYTES,stdin)!=BYTES)return 2;
        for(int y=0;y<HEIGHT;y+=2)for(int x=0;x<WIDTH;x+=2){
            int i=y*WIDTH+x;
            int sumA=a[i]+a[i+1]+a[i+WIDTH]+a[i+WIDTH+1];
            int sumB=b[i]+b[i+1]+b[i+WIDTH]+b[i+WIDTH+1];
            int contrast=0;
            for(int j=0;j<4;j++){
                int t=i+(j&1)+(j>>1)*WIDTH;
                int u=a[t]*4-sumA,v=b[t]*4-sumB;
                aa+=u*u;bb+=v*v;ab+=u*v;err+=(u-v)*(u-v);
                contrast+=v*v;
            }
            cells++;nonflat+=contrast!=0;
        }
    }
    printf("frames=%d within_cell_rmse=%.5f corr=%.5f contrast_ratio=%.5f nonflat_percent=%.3f\n",want,sqrt(err/(cells*64.)),aa*bb>0?ab/sqrt(aa*bb):0,sqrt(bb/aa),nonflat*100./cells);
    fclose(in);return 0;
}
