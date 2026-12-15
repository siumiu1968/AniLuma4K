// The command-line harness processes one stream and keeps the two buffers
// alive across frames. The last pass writes four residuals per source pixel.
#include "contour-data.h"
static id<MTLTexture> features[2];
static id<MTLComputePipelineState> stages[3];
static id<MTLBuffer> learned;

static BOOL setupContours(id<MTLDevice> device,id<MTLLibrary> lib,BOOL enabled) {
    MTLTextureDescriptor *spec=[MTLTextureDescriptor texture2DDescriptorWithPixelFormat:MTLPixelFormatRGBA16Float
        width:enabled?1920:1 height:enabled?1080:1 mipmapped:NO];
    spec.textureType=MTLTextureType2DArray;
    spec.arrayLength=enabled?4:1;
    spec.usage=MTLTextureUsageShaderRead|MTLTextureUsageShaderWrite;
    spec.storageMode=MTLStorageModePrivate;
    features[0]=[device newTextureWithDescriptor:spec];
    if(!enabled)return features[0]!=nil;
    features[1]=[device newTextureWithDescriptor:spec];
    learned=[device newBufferWithBytes:parameters length:sizeof(parameters) options:MTLResourceStorageModeShared];
    if(!learned||!features[0]||!features[1])return NO;
    NSArray *names=@[@"lift",@"edges",@"residual"];
    for(int i=0;i<3;i++){
        NSError *error=nil;
        id<MTLFunction> f=[lib newFunctionWithName:names[i]];
        if(!f)return NO;
        stages[i]=[device newComputePipelineStateWithFunction:f error:&error];
        if(!stages[i]){NSLog(@"%@",error);return NO;}
    }
    return YES;
}
static void encodeContours(id<MTLCommandBuffer> task,id<MTLTexture> source){
    for(int i=0;i<5;i++){
        id<MTLComputeCommandEncoder> enc=[task computeCommandEncoder];
        [enc setComputePipelineState:stages[i==0?0:(i==4?2:1)]];
        [enc setTexture:(i?features[(i-1)%2]:source) atIndex:0];
        [enc setTexture:features[i%2] atIndex:1];
        [enc setBuffer:learned offset:layerOffsets[i] atIndex:0];
        [enc dispatchThreads:MTLSizeMake(1920,1080,1) threadsPerThreadgroup:MTLSizeMake(16,8,1)];
        [enc endEncoding];
    }
}
