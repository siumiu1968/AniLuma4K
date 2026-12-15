package org.aulama.lab.hdrprobe;
import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.HardwareBuffer;
import android.hardware.SyncFence;
import android.media.*;
import android.os.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import javax.net.ssl.SSLSocket;
import static android.media.MediaFormat.*;

// HEVC decode into an app-private queue, with the display asleep. Test A/V
// packet continuity on the LAN without ever starting AudioTrack or a tunnel.
final class SilentHevc {
    private static void requireIdle(PowerManager power)throws IOException{
        if(power.isInteractive()||power.getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_MODERATE)
            throw new IOException("no longer idle");
    }
    static int test(Probe p,Context context,PowerManager power)throws Exception{
        requireIdle(power);
        boolean remote=p.setting("lan",0)==1;
        if(remote&&(p.seconds>4000||p.setting("clip",4)!=(p.timeDen==1001?9:4)))throw new IOException("relay options");
        int frames=(int)Math.round(p.seconds*24000./p.timeDen);
        long before=System.nanoTime();
        MediaExtractor ex=new MediaExtractor();
        try(SSLSocket peer=remote?LanSocket.open(context):null;
            HostInput host=remote?new HostInput(p):null;
            ImageReader out=ImageReader.newInstance(3840,2160,ImageFormat.PRIVATE,3,HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)){
            MediaFormat f=remote?host.openLan(peer.getInputStream(),frames):Input.open(p,ex);
            boolean sdr=remote&&f.getInteger(KEY_COLOR_TRANSFER)==COLOR_TRANSFER_SDR_VIDEO;
            int expectedTransfer=sdr?COLOR_TRANSFER_SDR_VIDEO:COLOR_TRANSFER_ST2084;
            int expectedColor=sdr?COLOR_STANDARD_BT709:COLOR_STANDARD_BT2020;
            if(!MIMETYPE_VIDEO_HEVC.equals(f.getString(KEY_MIME))||f.getInteger(KEY_WIDTH)!=3840||
              f.getInteger(KEY_HEIGHT)!=2160||f.getInteger(KEY_COLOR_TRANSFER)!=expectedTransfer||
              f.getInteger(KEY_COLOR_STANDARD)!=expectedColor)throw new IOException("wrong HEVC source colour");
            MediaCodec decoder=MediaCodec.createDecoderByType(MIMETYPE_VIDEO_HEVC);
            try{
                if(!decoder.getCodecInfo().isHardwareAccelerated())throw new IOException("requires HEVC hardware");
                decoder.configure(f,out.getSurface(),null,0);
                decoder.start();
                int submitted=0,rendered=0,packets=0,loop=0,over=0,ptsMismatch=0,unknown=0;
                int ds=0,changes=0;
                long base=remote?0:ex.getSampleTime();
                ByteBuffer aac=ByteBuffer.allocate(4096);
                MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
                long start=0,mark=0,last=0,steady=0,maximum=0,maxDelay=0,previous=System.nanoTime();
                long period=p.ns(1);
                boolean checked=false,eos=false;
                while(rendered<frames&&!p.stop){
                    if((rendered&15)==0)requireIdle(power);
                    if(System.nanoTime()-previous>6000000000L)throw new IOException("HEVC stalled");
                    while(submitted-rendered<18&&!eos){
                        int index=decoder.dequeueInputBuffer(0);if(index<0)break;
                        if(submitted==frames){
                            decoder.queueInputBuffer(index,0,0,p.pts0+p.us(submitted),MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            eos=true;break;
                        }
                        ByteBuffer input=decoder.getInputBuffer(index);input.clear();
                        int flags,n;long pts;
                        if(remote){
                            n=host.video(input);flags=host.flags;pts=p.pts0+p.us(submitted);
                            while(packets<((submitted+1L)*2*p.timeDen)/1024){aac.clear();host.audio(aac);packets++;}
                        }else{
                            if(ex.getSampleTime()<0){
                                if(submitted-loop!=2360)throw new IOException("incomplete clip");
                                loop=submitted;ex.seekTo(0,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                            }
                            n=ex.readSampleData(input,0);
                            long position=Math.round((ex.getSampleTime()-base)*24000./(1000000.*p.timeDen));
                            pts=p.pts0+p.us(loop+position);
                            flags=(ex.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC)!=0?MediaCodec.BUFFER_FLAG_KEY_FRAME:0;
                            ex.advance();
                        }
                        if(n<=0)throw new IOException("empty packet");
                        decoder.queueInputBuffer(index,0,n,pts,flags);submitted++;
                    }
                    int idx=decoder.dequeueOutputBuffer(info,3000);
                    if(idx==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                        MediaFormat fmt=decoder.getOutputFormat();
                        int paddedW=fmt.getInteger(KEY_WIDTH),paddedH=fmt.getInteger(KEY_HEIGHT);
                        int w=fmt.getInteger(KEY_CROP_RIGHT,paddedW-1)-fmt.getInteger(KEY_CROP_LEFT,0)+1,
                            h=fmt.getInteger(KEY_CROP_BOTTOM,paddedH-1)-fmt.getInteger(KEY_CROP_TOP,0)+1,
                            color=fmt.getInteger(KEY_COLOR_STANDARD,-1),transfer=fmt.getInteger(KEY_COLOR_TRANSFER,-1),
                            range=fmt.getInteger(KEY_COLOR_RANGE,-1);
                        ByteBuffer desc=fmt.getByteBuffer(KEY_HDR_STATIC_INFO);
                        int descSize=desc==null?0:desc.remaining(),nonzero=0;
                        if(desc!=null)for(int i=desc.position();i<desc.limit();i++)if(desc.get(i)!=0)nonzero++;
                        Probe.log("privateDecoder paddedWidth="+paddedW+" paddedHeight="+paddedH+" codec="+decoder.getName()+" width="+w+" height="+h+" primaries="+color+
                            " transfer="+transfer+" range="+range+" staticInfo="+fmt.containsKey(KEY_HDR_STATIC_INFO)+
                            " descriptorSize="+descSize+" nonzeroBytes="+nonzero);
                        if(w!=3840||h!=2160||color!=expectedColor||transfer!=expectedTransfer||range!=COLOR_RANGE_LIMITED)
                            throw new IOException("unexpected HEVC output");
                        checked=true;continue;
                    }
                    if(idx<0)continue;
                    if(!checked||info.size<=0)throw new IOException("unexpected HEVC frame");
                    if(info.presentationTimeUs!=p.pts0+p.us(rendered))ptsMismatch++;
                    if(rendered==0)start=mark=System.nanoTime();
                    long target=start+p.ns(rendered),delay=target-System.nanoTime();
                    if(delay>0)SystemClock.sleep(delay/1000000L);
                    decoder.releaseOutputBuffer(idx,true);
                    Image acquired=out.acquireNextImage();
                    for(int k=0;k<900&&acquired==null;k++){SystemClock.sleep(1);acquired=out.acquireNextImage();}
                    if(acquired==null)throw new IOException("private decode output timeout");
                    try(Image frame=acquired;SyncFence sync=frame.getFence()){
                        if(rendered==0)Probe.log("privateImage w="+frame.getWidth()+" h="+frame.getHeight()+" crop="+frame.getCropRect());
                        if(frame.getCropRect().width()!=3840||frame.getCropRect().height()!=2160)throw new IOException("non UHD image");
                        if(sync.isValid()&&!sync.await(Duration.ofSeconds(1)))throw new IOException("decoder fence");
                        if(!sync.isValid())unknown++;
                        if(rendered==0)ds=frame.getDataSpace();else if(ds!=frame.getDataSpace())changes++;
                    }
                    long now=previous=System.nanoTime();
                    if(rendered==0)Probe.log("privateQueue width=3840 height=2160 format=34 interactive=false dataSpace="+ds+" readyMs="+(now-before)/1000000L);
                    if(rendered==48)steady=now;
                    if(rendered>48){
                        maximum=Math.max(maximum,now-last);maxDelay=Math.max(maxDelay,now-target);
                        if(now-target>period)over++;
                    }
                    rendered++;last=now;
                    if(now-mark>=15000000000L){
                        mark=now;
                        Probe.log("privateProgress frames="+rendered+" ptsMismatch="+ptsMismatch+" missed="+over+" interactive="+power.isInteractive());
                        p.meter.sample(now,true);
                    }
                }
                requireIdle(power);
                p.meter.sample(System.nanoTime(),true);
                Probe.log("privateStats elapsedMs="+((last-start)/1000000L)+" consumed="+rendered+" measured="+(rendered-48)+
                    " completeFps="+Encoder.div(Math.max(0,rendered-49)*1000000000L,last-steady)+
                    " maxGapMs="+Encoder.div(maximum,1000000L)+" missedDeadline="+over+" maxDelayUs="+maxDelay/1000L+
                    " ptsMismatch="+ptsMismatch+" aacPackets="+packets+" noFence="+unknown+" dataSpaceChanges="+changes+" interactive=false");
                if(rendered!=frames||ptsMismatch!=0||changes>0)throw new IOException("frame validation");
                return rendered;
            }finally{decoder.release();}
        }finally{ex.release();context.deleteFile("trial-pub.der");}
    }
}
