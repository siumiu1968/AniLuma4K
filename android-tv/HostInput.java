package org.aulama.lab.hdrprobe;
import java.io.*;
import java.nio.*;
import java.util.concurrent.*;
import android.media.*;
import android.os.SystemClock;
import android.system.*;
import static android.system.OsConstants.*;

// The visible test uses an app-private FIFO. The optional offscreen
// test can read the same bounded records from a paired TLS connection.
// Neither path opens a listening socket on the TV.
final class HostInput implements AutoCloseable {
    private static final int VCOUNT=40, ACOUNT=128;
    private static final class Packet {
        final ByteBuffer bytes;
        int key,seq;
        Packet(int size){bytes=ByteBuffer.allocateDirect(size);}
    }
    private final ArrayBlockingQueue<Packet> emptyVideo=new ArrayBlockingQueue<>(VCOUNT),video=new ArrayBlockingQueue<>(VCOUNT);
    private final ArrayBlockingQueue<Packet> emptyAudio=new ArrayBlockingQueue<>(ACOUNT),audio=new ArrayBlockingQueue<>(ACOUNT);
    private final Probe p;
    private final File fifo;
    private FileDescriptor fd;
    private InputStream stream;
    private int limit=Integer.MAX_VALUE;
    private byte[] chunk;
    private final StructPollfd watch=new StructPollfd();
    private final StructPollfd[] watches={watch};
    private final ByteBuffer header=ByteBuffer.allocateDirect(12);
    private volatile boolean quit=false;
    private volatile Throwable error;
    private Thread pump;
    private int pictures,packets,presented,consumed,worstQueue=VCOUNT,starved;
    private long bytes;
    private ByteBuffer config;
    int flags;
    HostInput(Probe p){this.p=p;fifo=new File(p.getFilesDir(),"live.hevc.fifo");}
    private void read(ByteBuffer dst,int size,int ms)throws Exception{
        if(size<=0||size>dst.capacity())throw new IOException("invalid record size="+size);
        dst.clear();dst.limit(size);
        long deadline=SystemClock.elapsedRealtime()+ms;
        while(dst.hasRemaining()){
            if(p.stop||quit)throw new InterruptedException();
            if(SystemClock.elapsedRealtime()>deadline)throw new IOException("debug stream timeout");
            if(stream!=null){
                int n=stream.read(chunk,0,Math.min(dst.remaining(),chunk.length));
                if(n<0)throw new EOFException("short TLS frame");
                dst.put(chunk,0,n);
                continue;
            }
            if(Os.poll(watches,125)<=0)continue;
            int pos=dst.position();
            int n=Os.read(fd,dst);
            if(n<=0||dst.position()!=pos+n)throw new IOException("stream byte count "+n);
        }
        dst.flip();
    }
    private void produce() {
        try{
            for(int i=0;i<limit&&!quit&&!p.stop;i++){
                Packet v=emptyVideo.take();
                read(header,12,4500);
                int seq=header.getInt(),key=header.getInt(),n=header.getInt();
                if(seq!=i||key<0||key>1||(i==0&&key!=1))throw new IOException("sequence "+seq);
                v.key=key;v.seq=seq;read(v.bytes,n,4500);
                if(n<7||v.bytes.getInt(0)!=1)throw new IOException("invalid access unit");
                bytes+=n;
                int end=(int)((i+1L)*2*p.timeDen/1024);
                while(packets<end){
                    Packet a=emptyAudio.take();
                    read(header,4,3000);int len=header.getInt();
                    read(a.bytes,len,3000);a.seq=packets++;audio.put(a);
                }
                pictures++;
                video.put(v);
            }
        }catch(Throwable e){if(!quit&&!p.stop)error=e;}
    }
    private void check()throws IOException {
        if(error!=null)throw new IOException("receive "+error,error);
        if(quit||p.stop)throw new IOException("closed");
    }
    MediaFormat open()throws Exception{
        if(!p.tunnel||p.setting("aac",0)!=1||p.fps!=24||p.width!=3840||p.seconds>440)throw new IOException("requires 4K/24 AAC tunnel");
        if(fifo.exists()&&!fifo.delete())throw new IOException("old pipe");
        Os.mkfifo(fifo.getPath(),0600);
        fd=Os.open(fifo.getPath(),O_RDWR|O_NONBLOCK|O_CLOEXEC|O_NOFOLLOW,0);
        if(!S_ISFIFO(Os.fstat(fd).st_mode))throw new IOException("private pipe");
        watch.fd=fd;watch.events=(short)POLLIN;
        Probe.log("relay ready");
        return prefill();
    }
    MediaFormat openLan(InputStream source,int frames)throws Exception{
        if(!"silent".equals(p.mode)||frames<48||frames>4000*24)throw new IOException("private trial only");
        stream=source;limit=frames;chunk=new byte[32768];
        return prefill();
    }
    private MediaFormat prefill()throws Exception{
        read(header,8,14000);
        int tag=header.getInt();
        // Only the private LAN receiver accepts optional colour and clock flags.
        if((tag&~3)!=0x41344b50 || (stream==null&&(tag&3)!=0) ||
            ((tag&1)!=0)!=(p.timeDen==1001))throw new IOException("invalid preamble or clock");
        boolean sdr=(tag&2)!=0;
        int n=header.getInt();
        if(n<24||n>65536)throw new IOException("invalid HEVC setup size");
        config=ByteBuffer.allocateDirect(n);read(config,n,4000);
        if(config.getInt(0)!=1||((config.get(4)>>1)&63)!=32)throw new IOException("missing VPS");
        for(int i=0;i<VCOUNT;i++)emptyVideo.add(new Packet(2<<20));
        for(int i=0;i<ACOUNT;i++)emptyAudio.add(new Packet(4096));
        pump=new Thread(this::produce,"LiveHEVC");pump.start();
        long initial=SystemClock.elapsedRealtime();
        while(video.size()<26) {
            check();
            if(SystemClock.elapsedRealtime()-initial>7500)throw new IOException("low bandwidth during prefill");
            SystemClock.sleep(6);
        }
        Probe.log("relay config="+n+" video="+video.size()+" aac="+audio.size()+" loadMs="+(SystemClock.elapsedRealtime()-initial));
        MediaFormat f=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC,3840,2160);
        // Signal the encoder colour space without attaching HDR metadata to SDR.
        // Some tunneled codecs keep the SDR defaults if only VUI/SEI is set.
        // Signal the same mastering display as the sender in Android's RGB order.
        f.setByteBuffer("csd-0",config);
        if(sdr){
            f.setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10);
            f.setInteger(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.COLOR_STANDARD_BT709);
            f.setInteger(MediaFormat.KEY_COLOR_TRANSFER,MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
            f.setInteger(MediaFormat.KEY_COLOR_RANGE,MediaFormat.COLOR_RANGE_LIMITED);
        }else if(p.setting("signal",1)!=0){
            f.setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10);
            f.setInteger(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.COLOR_STANDARD_BT2020);
            f.setInteger(MediaFormat.KEY_COLOR_TRANSFER,MediaFormat.COLOR_TRANSFER_ST2084);
            f.setInteger(MediaFormat.KEY_COLOR_RANGE,MediaFormat.COLOR_RANGE_LIMITED);
            ByteBuffer b=ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN);
            b.put((byte)0);
            for(int v:new int[]{35400,14600,8500,39850,6550,2300,15635,16450,400,50,315,0})b.putShort((short)v);
            b.flip();f.setByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO,b);
        }
        return f;
    }
    MediaFormat audioFormat(){
        MediaFormat f=MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,48000,2);
        f.setByteBuffer("csd-0",ByteBuffer.wrap(new byte[]{0x11,(byte)0x90}));
        return f;
    }
    private int get(boolean sound,ByteBuffer dst)throws Exception {
        ArrayBlockingQueue<Packet> queue=sound?audio:video;
        int offset=sound?consumed:presented;
        long deadline=SystemClock.elapsedRealtime()+2200;
        if(!sound&&video.size()==0)starved++;
        Packet packet;
        while((packet=queue.poll(60,TimeUnit.MILLISECONDS))==null){
            check();if(SystemClock.elapsedRealtime()>deadline)throw new IOException("relay dry");
        }
        int n=packet.bytes.remaining();
        if(offset!=packet.seq||n>dst.remaining())throw new IOException("relay sequence/size="+packet.seq+"/"+n);
        dst.put(packet.bytes);
        if(sound){consumed++;emptyAudio.add(packet);}
        else {
            presented++;worstQueue=Math.min(worstQueue,video.size());
            flags=packet.key==1?MediaCodec.BUFFER_FLAG_KEY_FRAME:0;emptyVideo.add(packet);
        }
        return n;
    }
    int video(ByteBuffer dst)throws Exception{return get(false,dst);}
    int audio(ByteBuffer dst)throws Exception{return get(true,dst);}
    @Override public void close(){
        quit=true;
        try{if(stream!=null)stream.close();}catch(IOException ignored){}
        if(pump!=null){
            pump.interrupt();
            try{pump.join(1100);}catch(InterruptedException e){Thread.currentThread().interrupt();}
        }
        try{if(fd!=null)Os.close(fd);}catch(ErrnoException e){Probe.fail("fifo",e);}
        if(stream==null&&fifo.exists()&&!fifo.delete())Probe.log("fifo cleanup failed");
        Probe.log("relay received="+pictures+" consumed="+presented+" AAC="+packets+" fed="+consumed+" videoBytes="+bytes+" low="+worstQueue+" dry="+starved);
    }
}
