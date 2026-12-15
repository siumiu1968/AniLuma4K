#include "agcm.h"
#include <stdio.h>
static uint8_t w[ABYTES] __attribute__((aligned(16))),small[AW*AH*4];
int main(int argc,char** argv){
    if(argc!=2)return 1;
    int n=atoi(argv[1]);if(n<1||n>500000)return 2;
    FILE *f=fopen("assets/aiHdrAgcm.bin","rb");
    if(!f||fread(w,1,ABYTES,f)!=ABYTES||fgetc(f)!=EOF)return 3;
    fclose(f);
    float *x=malloc(n*12),*out=malloc(n*16),feat[6]={0};
    if(!x||!out)return 4;
    while(fread(small,1,sizeof(small),stdin)==sizeof(small)){
        if(fread(x,12,n,stdin)!=n)return 5;
        if(agcm_points(w,small,out,2,feat,1,1,x,n))return 6;
        if(fwrite(out,16,n,stdout)!=n)return 7;
    }
    free(x);free(out);
    return 0;
}
