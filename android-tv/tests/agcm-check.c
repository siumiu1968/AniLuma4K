#include "agcm.h"
#include <stdio.h>
#include <time.h>
static uint8_t binary[ABYTES] __attribute__((aligned(16)));
static uint8_t rgb[AW*AH*4];
static float lut[33*33*33*4];
int main(int argc, char** argv){
    int side=argc>1?atoi(argv[1]):17, tv=argc>2?atoi(argv[2]):0;
    FILE *f=fopen("assets/aiHdrAgcm.bin","rb");
    if(!f||fread(binary,1,sizeof(binary),f)!=sizeof(binary)||fgetc(f)!=EOF)return 2;
    fclose(f);
    while(fread(rgb,1,sizeof(rgb),stdin)==sizeof(rgb)){
        float features[6]={0};
        int ok=agcm_lut(binary,rgb,lut,side,features,tv,1);
        if(ok){fprintf(stderr,"model status %d\n",ok);return 3;}
        fwrite(features,4,6,stdout);fwrite(lut,4,4*side*side*side,stdout);
    }
    return 0;
}
