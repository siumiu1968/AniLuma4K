// 48 kHz stereo AAC-LC. Match a whole packet sequence to each group of
// 24 fps video pictures using sample indices, with no floating-point clock.
static NSData *audioADTS;
static size_t audioOffset;
static unsigned int audioPackets;
static void writeAudio(uint32_t pictures) {
    uint32_t target=(uint32_t)((uint64_t)pictures*2*timeDen/1024);
    const uint8_t *p=(const uint8_t*)audioADTS.bytes;
    for(;audioPackets<target;audioPackets++){
        if(audioPackets && audioPackets%(timeDen==1001?2002:21000)==0){
            if(audioOffset!=audioADTS.length)exit(17);
            audioOffset=0;
        }
        if(audioOffset+7>audioADTS.length)exit(17);
        const uint8_t *h=p+audioOffset;
        uint32_t len=((h[3]&3)<<11)|(h[4]<<3)|(h[5]>>5);
        if(h[0]!=255||(h[1]&0xf7)!=0xf1||(h[2]>>6)!=1||((h[2]>>2)&15)!=3||
           ((h[2]&1)*4+(h[3]>>6))!=2||(h[6]&3)||len<=7||len>4096||audioOffset+len>audioADTS.length)exit(18);
        putUint(len-7);
        if(fwrite(h+7,1,len-7,stdout)!=len-7)exit(4);
        audioOffset+=len;
    }
}
