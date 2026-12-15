#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl31.h>
#include <GLES2/gl2ext.h>
#include <android/hardware_buffer.h>
JNIEXPORT jlong JNICALL METHOD(storage)(JNIEnv* e,jclass c,jint bytes) {
 PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC client=(PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC)eglGetProcAddress("eglGetNativeClientBufferANDROID");
 PFNGLBUFFERSTORAGEEXTERNALEXTPROC storage=(PFNGLBUFFERSTORAGEEXTERNALEXTPROC)eglGetProcAddress("glBufferStorageExternalEXT");
 if(!storage||!client)return 0;
 AHardwareBuffer_Desc d={.width=bytes,.height=1,.layers=1,.format=AHARDWAREBUFFER_FORMAT_BLOB,
    .usage=AHARDWAREBUFFER_USAGE_GPU_DATA_BUFFER|AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN};
 AHardwareBuffer *b=0;
 if(AHardwareBuffer_allocate(&d,&b)||!b)return 0;
 EGLClientBuffer cb=client(b);if(!cb){AHardwareBuffer_release(b);return 0;}
 storage(GL_SHADER_STORAGE_BUFFER,0,bytes,cb,GL_MAP_READ_BIT);
 return (jlong)(uintptr_t)b;
}
JNIEXPORT jobject JNICALL METHOD(lock)(JNIEnv* e,jclass c,jlong handle,jint bytes) {
 AHardwareBuffer* b=(AHardwareBuffer*)(uintptr_t)handle;
 void* ptr=0;
 int err=AHardwareBuffer_lock(b,AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN,-1,NULL,&ptr);
 if(err||!ptr)return NULL;
 return (*e)->NewDirectByteBuffer(e,ptr,bytes);
}
JNIEXPORT void JNICALL METHOD(unlock)(JNIEnv* e,jclass c,jlong handle){AHardwareBuffer_unlock((AHardwareBuffer*)(uintptr_t)handle,NULL);}
JNIEXPORT void JNICALL METHOD(freeBuffer)(JNIEnv* e,jclass c,jlong handle){AHardwareBuffer_release((AHardwareBuffer*)(uintptr_t)handle);}
