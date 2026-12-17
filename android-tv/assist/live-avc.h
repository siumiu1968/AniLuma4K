// Clear AVC access units from Media3 in decode order. Keep original presentation
// timestamps, including gaps. Audio and the playback clock never leave the TV.
static BOOL fromTV;
static VTDecompressionSessionRef decoder;
static CMVideoFormatDescriptionRef avc;
static NSMutableArray *pictures;
static NSData *sps, *pps;
static BOOL drained;
static int64_t lastTime = INT64_MIN;

static uint32_t readInt(void) {
    uint32_t n;
    if (fread(&n, 4, 1, stdin) != 1) exit(20);
    return ntohl(n);
}

static NSData *readBlock(size_t n, size_t limit) {
    if (!n || n > limit) exit(20);
    NSMutableData *d = [NSMutableData dataWithLength:n];
    if (fread(d.mutableBytes, 1, n, stdin) != n) exit(20);
    return d;
}

// Both TS and MP4 extractors deliver Annex B. VideoToolbox expects AVCC.
static NSData *annexB(NSData *source, BOOL config) {
    const uint8_t *b = source.bytes;
    size_t size = source.length, start = 0, zeros = 0;
    NSMutableData *out = [NSMutableData data];
    for (size_t i = 0; i <= size; i++) {
        if (i < size && b[i] == 0) { zeros++; continue; }
        if (i == size || (b[i] == 1 && zeros >= 2)) {
            if (start && i > start + zeros) {
                uint32_t n = (uint32_t)(i - start - zeros);
                int type = b[start] & 31;
                if (type == 7 || type == 8) {
                    NSData *parameter = [NSData dataWithBytes:b+start length:n];
                    NSData *old = type == 7 ? sps : pps;
                    if ((!config || old) && ![parameter isEqual:old]) exit(21);
                    if (type == 7) sps = parameter; else pps = parameter;
                } else if (!config && (type == 1 || type == 5 || type == 6)) {
                    uint32_t be = htonl(n);
                    [out appendBytes:&be length:4];
                    [out appendBytes:b+start length:n];
                }
            }
            start = i + 1;
        }
        zeros = 0;
    }
    return out;
}

static void startTV(NSDictionary *attrs) {
    annexB(readBlock(readInt(), 65536), YES);
    if (!sps || !pps) exit(21);
    const uint8_t *sets[] = {sps.bytes, pps.bytes};
    const size_t lengths[] = {sps.length, pps.length};
    OK(CMVideoFormatDescriptionCreateFromH264ParameterSets(NULL, 2, sets, lengths, 4, &avc));
    CMVideoDimensions size = CMVideoFormatDescriptionGetDimensions(avc);
    if (size.width != 1920 || size.height != 1080) exit(21);
    for (id name in @[(__bridge NSString*)kCMFormatDescriptionExtension_ColorPrimaries,
                      (__bridge NSString*)kCMFormatDescriptionExtension_TransferFunction,
                      (__bridge NSString*)kCMFormatDescriptionExtension_YCbCrMatrix]) {
        id value = (__bridge id)CMFormatDescriptionGetExtension(avc, (__bridge CFStringRef)name);
        if (value && ![value isEqual:@"ITU_R_709_2"]) exit(21);
    }
    if (CMFormatDescriptionGetExtension(avc, kCMFormatDescriptionExtension_FullRangeVideo) == kCFBooleanTrue) exit(21);
    OK(VTDecompressionSessionCreate(NULL, avc, NULL, (__bridge CFDictionaryRef)attrs, NULL, &decoder));
    pictures = [NSMutableArray array];
}

static void decodeTV(void) {
    uint64_t high = readInt();
    int64_t us = (int64_t)((high << 32) | readInt());
    uint32_t length = readInt();
    if (!length) { drained = YES; return; }
    NSData *d = annexB(readBlock(length, 2 << 20), NO);
    if (!d.length || us == INT64_MIN) exit(22);
    CMBlockBufferRef block = NULL;
    OK(CMBlockBufferCreateWithMemoryBlock(NULL, NULL, d.length, NULL, NULL, 0, d.length, 0, &block));
    OK(CMBlockBufferReplaceDataBytes(d.bytes, block, 0, d.length));
    CMSampleTimingInfo timing = {CMTimeMake(timeDen, 24000), CMTimeMake(us, 1000000), kCMTimeInvalid};
    size_t n = d.length;
    CMSampleBufferRef sample = NULL;
    OK(CMSampleBufferCreateReady(NULL, block, avc, 1, 1, &timing, 1, &n, &sample));
    CFRelease(block);
    // Synchronous decode without temporal processing. Reorder the decoded
    // frames here, bounded by H.264's maximum decoded picture buffer.
    __block BOOL emitted = NO;
    OK(VTDecompressionSessionDecodeFrameWithOutputHandler(decoder, sample, 0, NULL,
        ^(OSStatus status, VTDecodeInfoFlags flags, CVImageBufferRef image, CMTime pts, CMTime duration) {
            if (status || !image || emitted || CVPixelBufferGetWidth(image) != 1920 ||
                CVPixelBufferGetHeight(image) != 1080) exit(22);
            NSUInteger index = 0;
            while (index < pictures.count && [pictures[index][0] longLongValue] < us) index++;
            [pictures insertObject:@[@(us), (__bridge id)image] atIndex:index];
            emitted = YES;
        }));
    CFRelease(sample);
    if (!emitted) exit(22);
}

static CVPixelBufferRef nextTV(CMTime *pts) {
    while (!drained && pictures.count <= 16) @autoreleasepool { decodeTV(); }
    if (!pictures.count) return NULL;
    NSArray *first = pictures[0];
    int64_t us = [first[0] longLongValue];
    if (us <= lastTime) exit(23);
    lastTime = us;
    *pts = CMTimeMake(us, 1000000);
    CVPixelBufferRef pixel = CVPixelBufferRetain((__bridge CVPixelBufferRef)first[1]);
    [pictures removeObjectAtIndex:0];
    return pixel;
}
