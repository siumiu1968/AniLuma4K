#import <Foundation/Foundation.h>
#import <AVFoundation/AVFoundation.h>
#import <VideoToolbox/VideoToolbox.h>
#import <Metal/Metal.h>
#import <CoreVideo/CoreVideo.h>
#include <unistd.h>
#include <time.h>
#include <arpa/inet.h>
static NSMutableData *packet;
static int pipeMode;
static uint32_t sdr;
static uint32_t timeDen=1000;
static size_t totalBytes;
static void putUint(uint32_t x) {x=htonl(x); if(fwrite(&x,4,1,stdout)!=1)exit(4);}
#define OK(x) do { OSStatus rc=(x); if(rc){fprintf(stderr,"line=%d rc=%d\n",__LINE__,(int)rc);exit(3);} } while(0)
#include "stream_audio.h"
#include "live-avc.h"
static int written=0;
static const char startCode[]={0,0,0,1};
static void nalu(const void *p,size_t n) {
    if(pipeMode) { [packet appendBytes:startCode length:4];[packet appendBytes:p length:n];return;}
    totalBytes+=n+4;
    if(fwrite(startCode,1,4,stdout)!=4 || fwrite(p,1,n,stdout)!=n) exit(4);
}
// The encoder exports mastering info via its format description even on systems
// that omit the in-band SEI from raw HEVC. Serialize only the original HDR10 pair.
static void prefixHDR(CMFormatDescriptionRef format) {
    CFDataRef master=CMFormatDescriptionGetExtension(format,kCMFormatDescriptionExtension_MasteringDisplayColorVolume);
    CFDataRef light=CMFormatDescriptionGetExtension(format,kCMFormatDescriptionExtension_ContentLightLevelInfo);
    if(!master||!light||CFDataGetLength(master)!=24||CFDataGetLength(light)!=4)return;
    uint8_t rbsp[33]={137,24},payload[72]={0x4e,1};
    memcpy(rbsp+2,CFDataGetBytePtr(master),24);
    rbsp[26]=144;rbsp[27]=4;
    memcpy(rbsp+28,CFDataGetBytePtr(light),4);rbsp[32]=128;
    int pos=2,zeros=0;
    for(int a=0;a<33;++a){
        if(zeros>=2 && rbsp[a]<=3) {payload[pos++]=3; zeros=0;}
        payload[pos++]=rbsp[a];zeros=rbsp[a]?0:zeros+1;
    }
    nalu(payload,pos);
}
static void output(void *p,void *ref,OSStatus rc, VTEncodeInfoFlags flags,CMSampleBufferRef sample) {
    if(rc || !sample || (flags&kVTEncodeInfo_FrameDropped)) {fprintf(stderr,"encoder dropped %d\n",(int)rc);exit(14);}
    @autoreleasepool {
        CMFormatDescriptionRef fmt=CMSampleBufferGetFormatDescription(sample);
        CFArrayRef arr=CMSampleBufferGetSampleAttachmentsArray(sample,false);
        bool iframe= !arr || !CFArrayGetCount(arr) || !CFDictionaryContainsKey(CFArrayGetValueAtIndex(arr,0),kCMSampleAttachmentKey_NotSync);
        if(pipeMode)[packet setLength:0];
        if(iframe) {
            size_t count=0;
            const uint8_t *data=NULL;size_t n=0;int length=0;
            OK(CMVideoFormatDescriptionGetHEVCParameterSetAtIndex(fmt,0,&data,&n,&count,&length));
            if(length!=4) exit(7);
            for(int i=0;i<count;i++){
                OK(CMVideoFormatDescriptionGetHEVCParameterSetAtIndex(fmt,i,&data,&n,NULL,NULL));nalu(data,n);
            }
        }
        if(pipeMode&&written==0){
            if(!iframe || !packet.length||packet.length>65536)exit(4);
            // Low two bits specify the colour and 24000/1001 clocks. Legacy PQ/24 remains zero.
            if(!fromTV)putUint(0x41344B50 | (sdr?2:0) | (timeDen==1001));
            putUint((uint32_t)packet.length);
            if(fwrite(packet.bytes,1,packet.length,stdout)!=packet.length)exit(4);
        }
        CMBlockBufferRef b=CMSampleBufferGetDataBuffer(sample);
        size_t size=CMBlockBufferGetDataLength(b);
        NSMutableData *data=[NSMutableData dataWithLength:size];
        uint8_t *bytes=data.mutableBytes;
        OK(CMBlockBufferCopyDataBytes(b,0,size,bytes));
        if(iframe) {
            bool includesHDR=false;
            for(size_t i=0;i+4<=size;){
                uint32_t n=(bytes[i]<<24)|(bytes[i+1]<<16)|(bytes[i+2]<<8)|bytes[i+3]; i+=4;
                if(i+n>size)exit(8);
                if(n>2&&((bytes[i]>>1)&63)==39 && (bytes[i+2]==137||bytes[i+2]==144)) includesHDR=true;
                i+=n;
            }
            if(!sdr && !includesHDR) prefixHDR(fmt);
        }
        for(size_t i=0;i+4<=size;) {
            uint32_t n=(bytes[i]<<24)|(bytes[i+1]<<16)|(bytes[i+2]<<8)|bytes[i+3]; i+=4;
            if(i+n>size)exit(8); nalu(bytes+i,n); i+=n;
        }
        if(pipeMode){
            if(packet.length>2*1024*1024)exit(7);
            if(fromTV) {
                uint64_t us=CMTimeConvertScale(CMSampleBufferGetPresentationTimeStamp(sample),1000000,kCMTimeRoundingMethod_Default).value;
                putUint((uint32_t)(us>>32));putUint((uint32_t)us);
            }else putUint(written);
            putUint(iframe);putUint((uint32_t)packet.length);
            if(fwrite(packet.bytes,1,packet.length,stdout)!=packet.length)exit(4);
            totalBytes+=packet.length;
            if(!fromTV)writeAudio(written+1);
        }
        written++;
        fflush(stdout);
    }
}
static CVMetalTextureRef plane(CVMetalTextureCacheRef cache,CVPixelBufferRef pb,unsigned int i,BOOL hdr,BOOL write) {
    MTLPixelFormat format=hdr?(i? MTLPixelFormatRG16Unorm:MTLPixelFormatR16Unorm):(i?MTLPixelFormatRG8Unorm:MTLPixelFormatR8Unorm);
    CVMetalTextureRef texture=NULL;
    NSDictionary *attrs=@{(__bridge NSString*)kCVMetalTextureUsage:@(write? MTLTextureUsageShaderWrite:MTLTextureUsageShaderRead)};
    OK(CVMetalTextureCacheCreateTextureFromImage(kCFAllocatorDefault,cache,pb,(__bridge CFDictionaryRef)attrs,
        format,CVPixelBufferGetWidthOfPlane(pb,i),CVPixelBufferGetHeightOfPlane(pb,i),i,&texture));
    return texture;
}
static double now(void) {return clock_gettime_nsec_np(CLOCK_MONOTONIC)/1e9;}
static void set(VTCompressionSessionRef encoder,CFStringRef key,id value) {
    OK(VTSessionSetProperty(encoder,key,(__bridge CFTypeRef)value));
}
#include "scene-metal.h"
#include "contour.h"
int main(int argc, char **argv) {
 @autoreleasepool {
    if(argc==2 && !strcmp(argv[1],"--tv")){
        fromTV=YES;
        timeDen=readInt();
        if(timeDen!=1000 && timeDen!=1001)return 4;
    }
    if(!fromTV && argc<5){fprintf(stderr,"RenderPQ --tv or RenderPQ frameCount realtime mbps pipe [capture] [light|sdr|quality|sdr-quality] [1000|1001]\n");return 1;}
    if(argc>8 || (argc==8 && strcmp(argv[7],"1000") && strcmp(argv[7],"1001")))return 4;
    if(argc==8)timeDen=atoi(argv[7]);
    int limit=fromTV?INT_MAX:atoi(argv[1]);
    double fps=24000./timeDen;
    BOOL live=!fromTV && atoi(argv[2])!=0;
    const int cycle=timeDen==1001?1024:10752;
    // Optional registered crops for offline compression comparisons only.
    BOOL compare=argc>5 && atoi(argv[5])==2;
    BOOL enhanced=fromTV || (argc>6 && (!strcmp(argv[6],"quality")||!strcmp(argv[6],"sdr-quality")));
    if(argc>6 && !enhanced && strcmp(argv[6],"sdr") && strcmp(argv[6],"light"))return 4;
    sdr=argc>6 && strncmp(argv[6],"sdr",3)==0;
    uint32_t mode=sdr|(enhanced?2:0);
    if(compare && (live || atoi(argv[4])!=0))return 4;
    int bitrate=fromTV?40:atoi(argv[3]);
    pipeMode=fromTV?1:atoi(argv[4]);
    packet=[NSMutableData new];
    if(limit<1||(!fromTV && limit>4000*24)||bitrate<5||bitrate>70)return 4;
    if(limit>cycle && !pipeMode)return 4;
    if(pipeMode&&!fromTV){audioADTS=[NSData dataWithContentsOfFile:(timeDen==1001?@"deps/film2398.aac":@"deps/assist.aac")];if(!audioADTS.length)return 17;}
    model=[NSData dataWithContentsOfFile:@"assets/aiHdrAgcm.bin"];
    if(!sdr && model.length!=ABYTES)return 6;
    id<MTLDevice> dev=MTLCreateSystemDefaultDevice();
    id<MTLCommandQueue> queue=[dev newCommandQueue];
    NSError *err=nil;
    id<MTLLibrary> lib=[dev newLibraryWithURL:[NSURL fileURLWithPath:@"deps/pq.metallib"] error:&err];
    if(!lib){NSLog(@"%@",err);return 2;}
    id<MTLComputePipelineState> pipe=[dev newComputePipelineStateWithFunction:[lib newFunctionWithName:@"toPQ"] error:&err];
    if(!pipe){NSLog(@"%@",err);return 2;}
    if(!setupContours(dev,lib,enhanced))return 3;
    MTLTextureDescriptor *desc=[MTLTextureDescriptor new];
    desc.textureType=MTLTextureType3D;desc.pixelFormat=MTLPixelFormatRGBA32Float;
    desc.width=desc.height=desc.depth=cubeSide;desc.usage=MTLTextureUsageShaderRead;
    desc.storageMode=MTLStorageModeShared;
    id<MTLTexture> cube=[dev newTextureWithDescriptor:desc];if(!cube)return 3;
    CVMetalTextureCacheRef cache=NULL;
    OK(CVMetalTextureCacheCreate(NULL,NULL,dev,NULL,&cache));
    AVURLAsset *asset=nil;AVAssetTrack *video=nil;AVAssetReader *reader=nil;
    if(!fromTV){
        asset=[AVURLAsset URLAssetWithURL:[NSURL fileURLWithPath:(timeDen==1001?@"deps/film2398.mp4":@"deps/sr709.mp4")] options:nil];
        video=[[asset tracksWithMediaType:AVMediaTypeVideo] firstObject];
        if(!video || video.naturalSize.width!=1920 || video.naturalSize.height!=1080) {fprintf(stderr,"requires 1080p\n");return 2;}
        if(fabs(video.nominalFrameRate-fps)>.002)return 2;
        CMFormatDescriptionRef fd=(__bridge CMFormatDescriptionRef)video.formatDescriptions.firstObject;
        if(CMFormatDescriptionGetMediaSubType(fd)!=kCMVideoCodecType_H264)return 2;
        for(id name in @[(__bridge NSString*)kCMFormatDescriptionExtension_ColorPrimaries,(__bridge NSString*)kCMFormatDescriptionExtension_TransferFunction,(__bridge NSString*)kCMFormatDescriptionExtension_YCbCrMatrix]){
            if(![(__bridge NSString*)CMFormatDescriptionGetExtension(fd,(__bridge CFStringRef)name) isEqual:@"ITU_R_709_2"]){fprintf(stderr,"SDR BT709 required\n");return 2;}
        }
    }
    OSType pix=kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange;
    const BOOL ten=YES;
    NSDictionary *attrs=@{(__bridge NSString*)kCVPixelBufferPixelFormatTypeKey:@(pix),(__bridge NSString*)kCVPixelBufferMetalCompatibilityKey:@YES,(__bridge NSString*)kCVPixelBufferIOSurfacePropertiesKey:@{}};
    AVAssetReaderTrackOutput *track=nil;
    if(fromTV)startTV(attrs);
    else if(limit>cycle && fabs(CMTimeGetSeconds(video.timeRange.duration)-cycle/fps)>.001)return 4;
    VTCompressionSessionRef encoder=NULL;
    NSDictionary *spec=@{(__bridge NSString*)kVTVideoEncoderSpecification_RequireHardwareAcceleratedVideoEncoder:@YES};
    NSMutableDictionary *outAttrs=[attrs mutableCopy];
    outAttrs[(__bridge NSString*)kCVPixelBufferPixelFormatTypeKey]=@(kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange);
    OK(VTCompressionSessionCreate(NULL,3840,2160,kCMVideoCodecType_HEVC,(__bridge CFDictionaryRef)spec,
        (__bridge CFDictionaryRef)outAttrs,NULL,output,NULL,&encoder));
    set(encoder,kVTCompressionPropertyKey_RealTime,@YES);
    set(encoder,kVTCompressionPropertyKey_AllowFrameReordering,@NO);
    set(encoder,kVTCompressionPropertyKey_ExpectedFrameRate,@(fps));
    set(encoder,kVTCompressionPropertyKey_AverageBitRate,@(bitrate*1000000));
    // Cap any one-second burst while allowing normal VBR.
    set(encoder,kVTCompressionPropertyKey_DataRateLimits,@[@(bitrate*160000), @1]);
    set(encoder,kVTCompressionPropertyKey_MaxKeyFrameInterval,@((int)round(fps)));
    set(encoder,kVTCompressionPropertyKey_ProfileLevel,(__bridge id)(ten?kVTProfileLevel_HEVC_Main10_AutoLevel:kVTProfileLevel_HEVC_Main_AutoLevel));
    set(encoder,kVTCompressionPropertyKey_ColorPrimaries,(__bridge id)(!sdr?kCVImageBufferColorPrimaries_ITU_R_2020:kCVImageBufferColorPrimaries_ITU_R_709_2));
    set(encoder,kVTCompressionPropertyKey_TransferFunction,(__bridge id)(!sdr?kCVImageBufferTransferFunction_SMPTE_ST_2084_PQ:kCVImageBufferTransferFunction_ITU_R_709_2));
    set(encoder,kVTCompressionPropertyKey_YCbCrMatrix,(__bridge id)(!sdr?kCVImageBufferYCbCrMatrix_ITU_R_2020:kCVImageBufferYCbCrMatrix_ITU_R_709_2));
    if(!sdr){
        uint16_t data[14]={8500,39850,6550,2300,35400,14600,15635,16450,4000000>>16,4000000&65535,0,50,315,0};
        for(int i=0;i<14;i++)data[i]=htons(data[i]);
        NSData *meta=[NSData dataWithBytes:data length:28];
        set(encoder,kVTCompressionPropertyKey_MasteringDisplayColorVolume,[meta subdataWithRange:NSMakeRange(0,24)]);
        set(encoder,kVTCompressionPropertyKey_ContentLightLevelInfo,[meta subdataWithRange:NSMakeRange(24,4)]);
        set(encoder,kVTCompressionPropertyKey_HDRMetadataInsertionMode,(__bridge id)kVTHDRMetadataInsertionMode_Auto);
    }
    OK(VTCompressionSessionPrepareToEncodeFrames(encoder));
    CFBooleanRef hardware=NULL;
    OK(VTSessionCopyProperty(encoder,kVTCompressionPropertyKey_UsingHardwareAcceleratedVideoEncoder,NULL,&hardware));
    fprintf(stderr,"%s encoder hardware=%d rate=%.4f ten=%d\n",dev.name.UTF8String,CFBooleanGetValue(hardware),fps,ten);
    CFRelease(hardware);

    double first=now(),gpu=0;int count=0;
    while(count<limit) @autoreleasepool {
        if(live) {
            // Limit the initial burst on shared Wi-Fi, then keep a short playback lead.
            double seconds=count/fps;
            double remaining=fmax(seconds-2.5,seconds/1.65)-(now()-first);
            if(remaining>0) usleep((unsigned int)(remaining*1e6));
        }
        // 10752 pictures at 24 Hz match 21000 AAC packets. 1024 at 24000/1001 match 2002.
        // Loop the fixture at this common boundary, never reset output PTS.
        if(!fromTV && count%cycle==0){
            [reader cancelReading];
            reader=[[AVAssetReader alloc]initWithAsset:asset error:&err];
            track=[[AVAssetReaderTrackOutput alloc]initWithTrack:video outputSettings:attrs];
            track.alwaysCopiesSampleData=NO;
            [reader addOutput:track];
            if(![reader startReading]) {NSLog(@"%@",reader.error);return 3;}
        }
        CMTime duration=CMTimeMake(timeDen,24000), pts=CMTimeMultiply(duration,count);
        CMSampleBufferRef sample=[track copyNextSampleBuffer];
        if(!fromTV && !sample) {if(reader.error)NSLog(@"%@",reader.error);break;}
        CVPixelBufferRef src=fromTV?nextTV(&pts):CMSampleBufferGetImageBuffer(sample),dst=NULL;
        if(fromTV&&!src)break;
        if(!src || CVPixelBufferGetPixelFormatType(src)!=pix) return 8;
        OK(CVPixelBufferPoolCreatePixelBuffer(NULL,VTCompressionSessionGetPixelBufferPool(encoder),&dst));
        if(!sdr && count%48==0)relight(src,cube);
        CVMetalTextureRef tex[4]={plane(cache,src,0,NO,NO),plane(cache,dst,0,ten,YES),plane(cache,src,1,NO,NO),plane(cache,dst,1,ten,YES)};
        id<MTLCommandBuffer> task=[queue commandBuffer];
        if(enhanced)encodeContours(task,CVMetalTextureGetTexture(tex[0]));
        id<MTLComputeCommandEncoder> enc=[task computeCommandEncoder];
        [enc setComputePipelineState:pipe];
        for(int i=0;i<4;++i) [enc setTexture:CVMetalTextureGetTexture(tex[i]) atIndex:i];
        [enc setTexture:cube atIndex:4];
        [enc setTexture:features[0] atIndex:5];
        [enc setBytes:&mode length:sizeof(mode) atIndex:0];
        [enc dispatchThreads:MTLSizeMake(1920,1080,1) threadsPerThreadgroup:MTLSizeMake(16,8,1)];
        [enc endEncoding];[task commit];[task waitUntilCompleted];
        if(task.error) {NSLog(@"%@",task.error);return 10;}
        gpu+=task.GPUEndTime-task.GPUStartTime;
        if(count==0 && argc>5 && atoi(argv[5])==1)savePlanes(dst);
        if(compare && count%61==(sdr?16:13))saveLuma(dst,count/61,sdr);
        OK(VTCompressionSessionEncodeFrame(encoder,dst,pts,duration,NULL,NULL,NULL));
        for(int i=0;i<4;i++)CFRelease(tex[i]);CFRelease(dst);if(fromTV)CVPixelBufferRelease(src);else CFRelease(sample);
        count++;
        if(count%240==0) fprintf(stderr,"frames=%d elapsed=%.3f GPUavg=%.3fms\n",count,now()-first,gpu*1000/count);
    }
    OK(VTCompressionSessionCompleteFrames(encoder,kCMTimeInvalid));
    fprintf(stderr,"done=%d output=%d elapsed=%.3f fps=%.3f gpuMS=%.4f\n",count,written,now()-first,count/(now()-first),count?gpu*1000/count:0);
    fprintf(stderr,"HEVC bytes=%zu mean=%.2fMbps LUTs=%d tableMS=%.2f\n",totalBytes,totalBytes*8e-6*fps/fmax(1,written),lutCount,lutSeconds*1000/fmax(lutCount,1));
    if(pipeMode)fprintf(stderr,"sent=%d AAC packets=%u\n",written,audioPackets);
    VTCompressionSessionInvalidate(encoder);CFRelease(encoder);CFRelease(cache);[reader cancelReading];
    if(fromTV){
        VTDecompressionSessionInvalidate(decoder);CFRelease(decoder);CFRelease(avc);
        if(count==0 || count!=written)return 1;
        putUint(0);putUint(0);putUint(0);putUint(0);
        return 0;
    }
    return count==limit&&count==written?0:1;
 }
}
