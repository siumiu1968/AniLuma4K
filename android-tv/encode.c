#include <stdio.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <setjmp.h>
#include <jni.h>
#include "jpeglib.h"
typedef struct { struct jpeg_error_mgr err; jmp_buf jump; } JErr;
static void escape(j_common_ptr c){longjmp(((JErr*)c->err)->jump,1);}
typedef struct {struct jpeg_destination_mgr d; size_t capacity; unsigned char* out;} Dest;
static void start(j_compress_ptr c){Dest* d=(Dest*)c->dest;d->d.next_output_byte=d->out;d->d.free_in_buffer=d->capacity;}
static boolean full(j_compress_ptr c){escape((j_common_ptr)c);return FALSE;}
static void done(j_compress_ptr c){}
#define METHOD(n) Java_org_aulama_lab_hdrprobe_Encoder_##n
#define W 3840
#define H 2160
#define SIZE (W*H*3/2)
JNIEXPORT jint JNICALL METHOD(compress)(JNIEnv *e,jclass k,jobject in,jobject out,jint q,jint dct) {
 unsigned char *p=(*e)->GetDirectBufferAddress(e,in);
 unsigned char *o=(*e)->GetDirectBufferAddress(e,out);
 if(!p||!o||(*e)->GetDirectBufferCapacity(e,in)<SIZE)return -1;
 struct jpeg_compress_struct c={0};JErr err;
 c.err=jpeg_std_error(&err.err);err.err.error_exit=escape;
 if(setjmp(err.jump)){jpeg_destroy_compress(&c);return -2;}
 jpeg_create_compress(&c);
 Dest dest={{NULL,0,start,full,done},(size_t)(*e)->GetDirectBufferCapacity(e,out),o};c.dest=&dest.d;
 c.image_width=W;c.image_height=H;c.input_components=3;c.in_color_space=JCS_YCbCr;
 jpeg_set_defaults(&c);jpeg_set_quality(&c,q,TRUE);c.raw_data_in=TRUE;c.dct_method=dct?JDCT_IFAST:JDCT_ISLOW;
 jpeg_start_compress(&c,TRUE);
 JSAMPROW y[16],u[8],v[8];JSAMPARRAY image[3]={y,u,v};
 for(int r=0;r<H;r+=16){
   for(int i=0;i<16;++i)y[i]=p+(r+i)*W;
   for(int i=0;i<8;++i){u[i]=p+W*H+(r/2+i)*W/2;v[i]=u[i]+W*H/4;}
   if(jpeg_write_raw_data(&c,image,16)!=16)escape((j_common_ptr)&c);
 }
 jpeg_finish_compress(&c);int bytes=dest.capacity-dest.d.free_in_buffer;
 jpeg_destroy_compress(&c);return bytes;
}
JNIEXPORT jint JNICALL METHOD(expand)(JNIEnv* e,jclass k,jobject src,jint len,jobject out){
 unsigned char* p=(*e)->GetDirectBufferAddress(e,out);
 unsigned char* b=(*e)->GetDirectBufferAddress(e,src);
 if(!p||!b||(*e)->GetDirectBufferCapacity(e,out)<SIZE||(*e)->GetDirectBufferCapacity(e,src)<len||len<=0)return -1;
 struct jpeg_decompress_struct c={0};JErr err;c.err=jpeg_std_error(&err.err);err.err.error_exit=escape;
 if(setjmp(err.jump)){jpeg_destroy_decompress(&c);return -2;}
 jpeg_create_decompress(&c);jpeg_mem_src(&c,b,len);jpeg_read_header(&c,TRUE);
 if(c.image_width!=W||c.image_height!=H||c.num_components!=3||c.max_h_samp_factor!=2||c.max_v_samp_factor!=2||c.comp_info[1].h_samp_factor!=1||c.comp_info[1].v_samp_factor!=1||c.comp_info[2].h_samp_factor!=1||c.comp_info[2].v_samp_factor!=1)escape((j_common_ptr)&c);
 c.raw_data_out=TRUE;jpeg_start_decompress(&c);
 JSAMPROW y[16],u[8],v[8];JSAMPARRAY image[3]={y,u,v};
 for(int r=0;r<H;r+=16){
  for(int i=0;i<16;i++)y[i]=p+(r+i)*W;
  for(int i=0;i<8;i++){u[i]=p+W*H+(r/2+i)*W/2;v[i]=u[i]+W*H/4;}
  if(jpeg_read_raw_data(&c,image,16)!=16)escape((j_common_ptr)&c);
 }
 jpeg_finish_decompress(&c);jpeg_destroy_decompress(&c);return SIZE;
}
#include "entropy.h"
#include "share.h"
#ifdef PROBE_AV
#include "avdecode.h"
#include "color.h"
#endif
