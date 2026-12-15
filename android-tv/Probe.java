package org.aulama.lab.hdrprobe;

import android.app.*;
import android.content.*;
import android.content.res.*;
import android.media.*;
import android.view.*;
import android.os.*;
import android.util.*;
import java.util.*;
import java.util.concurrent.*;
import java.io.*;
import java.nio.*;
import static android.media.MediaCodecInfo.CodecCapabilities.FEATURE_TunneledPlayback;

public final class Probe extends Activity implements SurfaceHolder.Callback {
    static final String TAG="HdrTrial";
    static PrintWriter journal;
    static synchronized void log(String s){Log.i(TAG,s);if(journal!=null)journal.println(s);}
    static synchronized void finishLog(){if(journal!=null)journal.close();journal=null;}
    final HdrLab meter=new HdrLab(this);
    static void fail(String where,Throwable e){log("failure "+where+" "+e);Log.e(TAG,where+" "+e+(e instanceof MediaCodec.CodecException?" "+((MediaCodec.CodecException)e).getDiagnosticInfo():""),e);}
    volatile boolean stop=false;
    volatile long head,first,last,firstPts,lastPts;
    final CountDownLatch readyAudio=new CountDownLatch(1),goAudio=new CountDownLatch(1);
    ClockTrim trim;
    volatile AudioTrack sound;
    final AudioTimestamp stamp=new AudioTimestamp();
    final int[] av=new int[10001],lags=new int[2001];
    int avSamples,lagSamples,avLast,avMin=999999,avMax=-999999;
    int windowSync,windowN;
    long initialVideo,initialSystem,initialAudio,relativeVideo,relativeAudio,firstMedia,latestMedia;
    int sampleEvery=12;
    synchronized void checkAudio(long pts,long n){
        long report=System.nanoTime();
        int lag=(int)((report-n)/1000000L);
        lags[Math.min(2000,Math.max(0,lag))]++;lagSamples++;
        AudioTrack t=sound;
        if(t==null||stop||!t.getTimestamp(stamp))return;
        long ptsSamples=stamp.framePosition*1000L/48+(n-stamp.nanoTime)/1000L;
        if(trim!=null)trim.observe(pts-pts0,ptsSamples);
        int delta=(int)((pts-pts0-ptsSamples)/1000L);
        if(initialSystem==0){initialSystem=n;initialVideo=pts;initialAudio=ptsSamples;firstMedia=pts;}
        latestMedia=pts;
        relativeVideo=pts-initialVideo-(n-initialSystem)/1000L;
        relativeAudio=ptsSamples-initialAudio-(n-initialSystem)/1000L;
        avLast=delta;avMin=Math.min(avMin,delta);avMax=Math.max(avMax,delta);
        windowSync+=delta;windowN++;
        av[Math.max(0,Math.min(10000,delta+5000))]++;avSamples++;
    }
    synchronized void clockWindow(){
        if(windowN>0)log("clock blockMs="+Encoder.div(windowSync,windowN)+" lastMs="+avLast+" minMs="+avMin+" maxMs="+avMax+" n="+windowN);
        if(windowN>0)log("elapsedUs="+(latestMedia-firstMedia)+" videoRelativeUs="+relativeVideo+" audioRelativeUs="+relativeAudio);
        if(trim!=null&&windowN>0)log(trim.stats());
        windowN=windowSync=0;
    }
    static int quantile(int[] data,int count,int p){
        if(count<=0)return -1;
        int want=(count*p+99)/100,acc=0;
        for(int i=0;i<data.length;i++){acc+=data[i];if(acc>=want)return i;}
        return -1;
    }
    volatile int rendered,inputs,missing,late,backwards;
    long steadyStart,steadyLast,steadyFirstPts,maxGap;
    int steadyFrames;
    int[] intervals=new int[501];
    int nonmono,wholeGaps;
    long lastTime,wholeMax;
    int percentile(int percent) {
        int wanted=(Math.max(0,steadyFrames-1)*percent+99)/100,acc=0;
        for(int i=0;i<intervals.length;i++){acc+=intervals[i];if(acc>=wanted)return i;}return -1;
    }
    Pipeline pipe;
    HostInput host;
    SurfaceView view;
    int width,height,fps,seconds,timeDen=1000;
    String chosenDecoder;
    long us(long frame){return Route.timeUs(frame,fps*1000,timeDen);}
    long ns(long frame){return Route.timeNs(frame,fps*1000,timeDen);}
    long audioSamplesPerCycle;
    String mode;
    Thread run;
    boolean tunnel;
    int setting(String s,int fallback){return getIntent().getIntExtra(s,fallback);}
    void setupFixtures(android.content.Context target,Bundle options){
        attachBaseContext(target);
        setIntent(new android.content.Intent().putExtras(options));mode="fixtures";fps=24;
    }
    @Override protected void onCreate(Bundle st){
        super.onCreate(st);
        mode=getIntent().getStringExtra("test");
        if(setting("align",0)==1&&setting("aac",0)==1)trim=new ClockTrim();
        sampleEvery=Math.min(240,Math.max(12,setting("interval",12)));
        if(mode==null)mode="motion";
        if(mode.equals("hold")){
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            new Handler(Looper.getMainLooper()).postDelayed(()->{stop=true;finish();},310000L);
            return;
        }
        width=setting("w",3840)==1920?1920:3840;
        height=width*9/16;
        fps=Math.min(60,Math.max(1,setting("fps",24)));
        try{journal=new PrintWriter(new OutputStreamWriter(openFileOutput("trial.txt",0),"UTF-8"),true);}
        catch(IOException ex){throw new IllegalStateException(ex);}
        seconds=Math.min(10800,Math.max(3,setting("seconds",25)));
        tunnel=setting("tunnel",1)==1;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if((mode.equals("direct")&&setting("window",1)==1)||
            (mode.equals("window")&&HdrLab.code(this)==1&&setting("window",0)==1))getWindow().setColorMode(android.content.pm.ActivityInfo.COLOR_MODE_HDR);
        getWindow().setDecorFitsSystemWindows(false);
        view=new SurfaceView(this);
        // The scene is opaque even though a 10:10:10:2 buffer has alpha.
        // In this test EGL owns the 10-bit format, the layer stays opaque.
        if(mode.equals("window")&&HdrLab.code(this)==1&&setting("opaque",0)==0){
            view.getHolder().setFormat(android.graphics.PixelFormat.RGBA_1010102);
        }
        setContentView(view);
        getWindow().getInsetsController().hide(WindowInsets.Type.systemBars());
        if(mode.equals("window")||setting("gles",0)==1||setting("fixed",1)==1)view.getHolder().setFixedSize(width,height);
        view.getHolder().addCallback(this);
        log("begin mode="+mode+" tunnel="+tunnel+" resolution="+width+"x"+height+" rate="+fps+" run="+seconds+" hdr="+HdrLab.code(this));
    }
    public void surfaceCreated(SurfaceHolder h){}
    public void surfaceDestroyed(SurfaceHolder h){if(!stop)log("exit cause=surface_destroyed");stop=true;}
    protected void onPause(){if(!stop)log("exit cause=activity_paused");stop=true;super.onPause();}
    public void surfaceChanged(SurfaceHolder h,int fmt,int w,int v){
        if(run!=null)return;
        log("surface="+w+"x"+v+" view="+view.getWidth()+"x"+view.getHeight());
        run=new Thread(()->{
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
            try{if(setting("caps",0)==1)HdrLab.describe(this); if(mode.equals("caps"))return; if(mode.equals("direct"))Direct.test(this,h.getSurface());else if(mode.equals("window"))WindowTrial.run(this,h.getSurface());else if(mode.equals("bench"))Encoder.bench(this);else if(mode.equals("pipeline")){try(Pipeline pipe=new Pipeline(this)){pipe.measure();}}else test(h.getSurface());}catch(Throwable er){fail("failure",er);}
            finally {stop=true; log("exit mode="+mode); finishLog(); runOnUiThread(this::finish); }
        },"Trial");
        run.start();
    }
    AudioTrack audio() throws Exception {
        AudioAttributes attrs=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).setFlags(mode.equals("window")?0:AudioAttributes.FLAG_HW_AV_SYNC).build();
        AudioFormat fmt=new AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
        // Stereo, 16-bit, 48 kHz. The producer can stall briefly during a
        // reclaim. Keep some PCM ahead, without moving the media timestamps.
        int ms=Math.min(750,Math.max(100,setting("pcmms",500)));
        int min=AudioTrack.getMinBufferSize(48000,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack a=new AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(fmt)
            .setBufferSizeInBytes(Math.max(ms*192,min)).build();
        log("Audio state="+a.getState()+" flags="+a.getAudioAttributes().getFlags()+" session="+a.getAudioSessionId()
            +" bufferFrames="+a.getBufferSizeInFrames()+" capacityFrames="+a.getBufferCapacityInFrames());
        return a;
    }
    long pts0=1000000;
    void playClock(AudioTrack a){
        try {
            if(setting("audioPriority",1)==1){
                try{android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);}
                catch(SecurityException ignored){log("Audio priority unavailable");}
            }
            log("audioThread priority="+android.os.Process.getThreadPriority(android.os.Process.myTid()));
            if(setting("aac",0)==1){Track.feed(this,a);return;}
            ByteBuffer silence=ByteBuffer.allocateDirect(1920*4);
            long samples=0;
            a.play();
            while(!stop) {
                silence.clear();
                while(silence.hasRemaining() && !stop) {
                    int written=a.write(silence,silence.remaining(),AudioTrack.WRITE_BLOCKING,pts0*1000L+samples*1000000000L/48000L);
                    if(written<0)throw new IllegalStateException("audio rc="+written);
                    if(written==0)SystemClock.sleep(2);
                    samples+=written/4;
                    head=a.getPlaybackHeadPosition()&0xffffffffL;
                }
            }
        }catch(Throwable e){if(!stop){fail("audio",e);stop=true;}}
    }
    byte[][] jpeg() throws IOException {
        byte[][] frames=new byte[12][];
        for(int i=0;i<frames.length;i++){
            try(InputStream is=getAssets().open(String.format(Locale.US,"%s-%02d.jpg",HdrLab.file(this),i))){
                frames[i]=new byte[is.available()];new DataInputStream(is).readFully(frames[i]);
            }
        }
        log("JPEG bytes="+frames[0].length);
        return frames;
    }
    void frame(MediaCodec c,long pts,long n){
        if(pts==Long.MAX_VALUE)return;
        if(rendered==0){first=n;firstPts=pts;log("first display pts="+pts+" ns="+n);}
        if(rendered>0){
            long interval=us(1);
            if(pts<=lastPts)backwards++;
            if(pts-lastPts>interval*3/2)missing+=(pts-lastPts+interval/2)/interval-1;
            if(n<=last)nonmono++;
            wholeMax=Math.max(wholeMax,n-last);if(n-last>interval*1900)wholeGaps++;
            if(n-first>=2000000000L){
                if(steadyFrames==0){steadyStart=n;steadyFirstPts=pts;}
                else {intervals[(int)Math.max(0,Math.min(500,(n-steadyLast+500000L)/1000000L))]++;maxGap=Math.max(maxGap,n-steadyLast);if(n-steadyLast>interval*1900)late++;}
                steadyLast=n;steadyFrames++;
                if(steadyFrames%sampleEvery==1)checkAudio(pts,n);
            }
        }
        lastPts=pts;last=n;rendered++;
    }
    double rate(){return last<=first?0:Math.round((rendered-1)*1e12/(last-first))/1000.;}
    void test(Surface surface)throws Exception {
        MediaCodec codec=null;
        AudioTrack a=null;
        Thread clock=null;
        MediaExtractor ex=null;
        try {
            if(mode.equals("smart"))Input.choose(this);
            if(mode.equals("window")){WindowTrial.run(this,surface);return;}
            if(mode.equals("link")){
                if(!tunnel)throw new IOException("relay requires tunnel");
                chosenDecoder=Input.decoder("video/hevc",3840,2160,24,true);
                if(chosenDecoder==null)throw new IOException("no 4K Main10 tunneled decoder");
                host=new HostInput(this);
            }
            boolean video=mode.equals("hevc")||host!=null;
            String mime=video?"video/hevc":mode.equals("image")?"image/jpeg":"video/x-motion-jpeg";
            String name=video?"c2.realtek.video.hevc.decoder":mode.equals("image")?"c2.realtek.image.jpeg.decoder":"c2.realtek.video.mjpeg.decoder";
            if(chosenDecoder!=null)name=chosenDecoder;
            if(mode.equals("live"))pipe=new Pipeline(this);
            byte[][] frames=video||pipe!=null?null:jpeg();
            MediaFormat format=MediaFormat.createVideoFormat(mime,width,height);
            if(host!=null){format=host.open();}
            else if(video) {
                ex=new MediaExtractor();
                format=Input.open(this,ex);
                if(!mime.equals(format.getString(MediaFormat.KEY_MIME)))throw new IOException("wrong codec");
                int pictures=format.getInteger("frame-count",0);
                audioSamplesPerCycle=Math.round(ns(pictures)*.000048);
                if(setting("clip",0)==5&&pictures<=0)throw new IOException("unknown cycle");
                log("clock periodUs="+us(pictures)+" pictures="+pictures+" samples="+audioSamplesPerCycle+" cadence="+(fps*1000)+"/"+timeDen);
            }
            if(!video&&pipe==null)HdrLab.signal(this,format);
            if(pipe!=null&&HdrLab.code(this)!=0)throw new IOException("do not tag SDR super-resolution as HDR");
            log("input "+format.toString().split("csd-")[0]);
            if(tunnel) {
                a=audio();format.setFeatureEnabled(FEATURE_TunneledPlayback,true);
                format.setInteger(MediaFormat.KEY_AUDIO_SESSION_ID,a.getAudioSessionId());
            }
            if(timeDen==1000)format.setInteger(MediaFormat.KEY_FRAME_RATE,fps);
            else format.setFloat(MediaFormat.KEY_FRAME_RATE,(float)fps*1000/timeDen);
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,setting("max",2<<20));
            if(setting("colors",0)==1){format.setInteger(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.COLOR_STANDARD_BT709);
                format.setInteger(MediaFormat.KEY_COLOR_TRANSFER,MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                format.setInteger(MediaFormat.KEY_COLOR_RANGE,MediaFormat.COLOR_RANGE_FULL);}
            log("select "+name+" found="+new MediaCodecList(MediaCodecList.ALL_CODECS).findDecoderForFormat(format));
            if(pipe!=null&&setting("order",0)==1)pipe.open();
            codec=MediaCodec.createByCodecName(name);
            log("created "+codec.getName());
            codec.configure(format,surface,null,0);
            codec.setOnFrameRenderedListener(this::frame,new Handler(Looper.getMainLooper()));
            if(tunnel)codec.setOnFirstTunnelFrameReadyListener(new Handler(Looper.getMainLooper()),c->log("tunnel first ready"));
            codec.start();log("started codec "+codec.getInputFormat());
            if(tunnel&&setting("peek",1)==0){
                Bundle params=new Bundle();params.putInt(MediaCodec.PARAMETER_KEY_TUNNEL_PEEK,0);codec.setParameters(params);
            }
            if(a!=null){
                sound=a;
                final AudioTrack cl=a;
                clock=new Thread(()->playClock(cl),"Clock");
                if(setting("aac",0)==1)clock.start();
            }
            if(pipe!=null&&setting("order",0)==0)pipe.open();
            BufferPump p=new BufferPump(codec,surface,ex,frames,clock);
            if(pipe!=null&&setting("async",0)==1)p.buffered();else p.loop();
        }finally{
            stop=true;
            goAudio.countDown();sound=null;
            if(clock!=null && clock.isAlive())clock.join(750);
            if(host!=null)host.close();
            if(codec!=null)try{codec.release();}catch(Exception e){fail("close codec",e);}
            if(ex!=null)ex.release();if(a!=null)a.release();if(pipe!=null)pipe.close();
        }
    }
    final class BufferPump {
        final MediaCodec codec;
        final Surface surface;
        final MediaExtractor ex;
        final byte[][] frames;
        final Thread clock;
        final MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        int output;
        long start;
        BufferPump(MediaCodec c,Surface s,MediaExtractor e,byte[][] f,Thread a){codec=c;surface=s;ex=e;frames=f;clock=a;}
        void drain(){
            for(int i=0;i<32;i++){
                int j=codec.dequeueOutputBuffer(info,0);
                if(j==MediaCodec.INFO_TRY_AGAIN_LATER)return;
                if(j==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                    log("format="+codec.getOutputFormat().toString().split("csd-")[0]);continue;
                }
                if(j>=0){
                    output++;
                    codec.releaseOutputBuffer(j,start+100000000L+(info.presentationTimeUs-pts0)*1000L);
                }
            }
        }
        boolean gotFormat;
        void report(long now) {
            if(!gotFormat&&rendered>0){
                try{
                    MediaFormat spec=codec.getOutputFormat();
                    log("decoded width="+spec.getInteger(MediaFormat.KEY_WIDTH,-1)+
                        " height="+spec.getInteger(MediaFormat.KEY_HEIGHT,-1)+
                        " primaries="+spec.getInteger(MediaFormat.KEY_COLOR_STANDARD,-1)+
                        " transfer="+spec.getInteger(MediaFormat.KEY_COLOR_TRANSFER,-1)+
                        " range="+spec.getInteger(MediaFormat.KEY_COLOR_RANGE,-1)+
                        " staticInfo="+spec.containsKey(MediaFormat.KEY_HDR_STATIC_INFO));
                    gotFormat=true;
                }catch(IllegalStateException ignore){/* Drivers may not expose tunnel metadata. */}
            }
            meter.sample(now,now-start>=(long)seconds*1000000000L);
            clockWindow();if(pipe!=null)pipe.stats();
            if(avSamples>0)log("A/V samples="+avSamples+" p05,50,95 ms="+(quantile(av,avSamples,5)-5000)+","+(quantile(av,avSamples,50)-5000)+","+(quantile(av,avSamples,95)-5000)+" callbackDelayMs="+quantile(lags,lagSamples,50)+" clkRawMs="+((lastPts-pts0)/1000L-head/48));
            log("timing median="+percentile(50)+" p99="+percentile(99)+" allMax="+Encoder.div(wholeMax,1000000L)+" stallCount="+wholeGaps+" sameOrEarlier="+nonmono+" queued="+(inputs-rendered));
            log("steady="+steadyFrames+" fps="+Encoder.div(Math.max(0,steadyFrames-1)*1000000000L,steadyLast-steadyStart)+" gaps="+late+" maxGapMs="+Encoder.div(maxGap,1000000L)+" ptsMiss="+missing+" reorder="+backwards);
            log("measure ms="+((now-start)/1000000L)+" in="+inputs+" buffers="+output+" rendered="+rendered+" displayedFPS="+rate()+" framePTS="+lastPts+" audio="+head);
        }
        // The GL thread owns the producer. The output thread returns *only*
        // encoded packet storage, never a mapped buffer or a GL handle.
        volatile Throwable transferError;
        volatile boolean done;
        final int capacity=Math.min(32,Math.max(3,setting("pre",21)));
        final ArrayBlockingQueue<ByteBuffer> full=new ArrayBlockingQueue<>(capacity),free=new ArrayBlockingQueue<>(capacity);
        volatile int low=capacity,empty=0;
        boolean produce() throws Exception {
            ByteBuffer swap=free.poll(25,TimeUnit.MILLISECONDS);
            if(swap==null)return false;
            int n=pipe.pull(null);
            Pipeline.Frame frame=pipe.idle.peekLast();
            frame.packet.position(0);frame.packet.limit(n);full.add(frame.packet);
            swap.clear();frame.packet=swap;
            pipe.push();return true;
        }
        void checkProgress(long elapsed)throws IOException {
            if(rendered==0&&elapsed>3500000000L)throw new IOException("no first frame");
            if(last>0 && System.nanoTime()-last>3500000000L)throw new IOException("stalled display callbacks");
        }
        void transfer() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
            try{
                int leadMs=setting("lead",390);
                long underflowSince=0;
                final long stopLag=300000000L;
                while(!stop&&surface.isValid()&&System.nanoTime()-start<seconds*1000000000L){
                    long elapsed=System.nanoTime()-start;
                    // Watch the timestamps of submitted frames instead of callback
                    // arrival times, which the platform may batch. Stop the lab
                    // if playback is falling behind for an extended period.
                    if(elapsed>1000000000L && elapsed-ns(inputs)>stopLag){
                        if(underflowSince==0)underflowSince=elapsed;
                        if(elapsed-underflowSince>=250000000L){
                            log("overload stop lagMs="+(elapsed-ns(inputs))/1000000);
                            break;
                        }
                    }else underflowSince=0;
                    checkProgress(elapsed);
                    if(ns(inputs)>elapsed+leadMs*1000000L){SystemClock.sleep(3);continue;}
                    if(full.isEmpty())empty++;
                    ByteBuffer packet=full.poll(50,TimeUnit.MILLISECONDS);
                    if(packet==null)continue;
                    low=Math.min(low,full.size());
                    int i;
                    do{i=codec.dequeueInputBuffer(12000);}while(i<0&&!stop&&System.nanoTime()-start<seconds*1000000000L);
                    if(i<0||stop)break;
                    ByteBuffer b=codec.getInputBuffer(i);b.clear();
                    int n=packet.remaining();
                    if(n>b.remaining())throw new IOException("packet too large");
                    b.put(packet);free.add(packet);
                    codec.queueInputBuffer(i,0,n,pts0+us(inputs),MediaCodec.BUFFER_FLAG_KEY_FRAME);
                    inputs++;
                    if(setting("aac",0)==0){if(inputs==1)clock.start();}
                    else if(inputs==Math.min(3,Math.max(1,setting("start",2))))goAudio.countDown();
                }
            }catch(Throwable t){if(!stop)transferError=t;}
            finally{done=true;}
        }
        void buffered()throws Exception{
            if(clock==null||pipe==null||!tunnel)throw new IOException("buffered requires live tunnel");
            long before=System.nanoTime();
            for(int n=0;n<capacity;n++)free.add(ByteBuffer.allocateDirect(pipe.packetBytes));
            while(!stop&&full.size()<capacity)produce();
            if(stop)return;
            if(setting("aac",0)==1&&!readyAudio.await(1200,TimeUnit.MILLISECONDS))throw new IOException("no AAC");
            log("buffered="+capacity+" lead="+setting("lead",390)+" preloadMs="+(System.nanoTime()-before)/1000000);
            Thread out=new Thread(this::transfer,"VideoOutput");
            start=System.nanoTime();long at=start;
            out.start();
            try{
                while(!stop&&!done){
                    produce();
                    long now=System.nanoTime();
                    if(now-at>(seconds>180?15000000000L:5000000000L)){report(now);log("ready="+full.size()+" low="+low+" empty="+empty);at=now;}
                }
            }finally{
                stop=true;out.join();
            }
            if(transferError!=null)throw new IOException("video transfer",transferError);
            log("ready="+full.size()+" low="+low+" empty="+empty);report(System.nanoTime());
        }
        void loop() throws Exception {
            int pre=pipe==null?0:Math.min(40,Math.max(0,setting("pre",0)));
            long load=System.nanoTime();
            ByteBuffer[] prefetched=new ByteBuffer[pre];
            for(int n=0;n<pre&&!stop;n++){
                int size=pipe.pull(null);
                prefetched[n]=ByteBuffer.allocateDirect(size);
                ByteBuffer packet=pipe.idle.peekLast().packet;
                packet.position(0);prefetched[n].put(packet);prefetched[n].flip();pipe.push();
            }
            if(clock!=null&&setting("aac",0)==1&&!readyAudio.await(1200,TimeUnit.MILLISECONDS))throw new IOException("no audio");
            log("lead frames="+pre+" preloadMs="+(System.nanoTime()-load)/1000000);
            long origin=ex==null?0:ex.getSampleTime(),cycle=0;
            int frameCount=ex==null?0:ex.getTrackFormat(ex.getSampleTrackIndex()).getInteger("frame-count",0);
            start=System.nanoTime();long at=start;
            while(!stop && surface.isValid()) {
                long now=System.nanoTime();
                if(now-start>seconds*1000000000L)break;
                checkProgress(now-start);
                if(now-at>(seconds>180?15000000000L:4000000000L)){report(now);at=now;}
                if(!tunnel)drain();
                if(ns(inputs) > now-start+ (tunnel?setting("lead",360)*1000000L:120000000L)) {SystemClock.sleep(2);continue;}
                int i=codec.dequeueInputBuffer(12000);
                if(i<0)continue;
                ByteBuffer b=codec.getInputBuffer(i);b.clear();
                if(inputs==0)log("capacity="+b.capacity());
                int size,flags=MediaCodec.BUFFER_FLAG_KEY_FRAME;
                long pts=pts0+us(inputs);
                if(host!=null){size=host.video(b);flags=host.flags;}
                else if(ex!=null){
                    if(ex.getSampleTrackIndex()<0){
                        long count=inputs-cycle;
                        if(frameCount>0&&count!=frameCount)throw new IOException("truncated HEVC loop "+count+" of "+frameCount);
                        cycle=inputs; ex.seekTo(0,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                        if(ex.getSampleTrackIndex()<0||ex.getSampleTime()!=origin)throw new IOException("unstable loop origin");
                        if(count>=240)log("video loopFrames="+count+" nextFrame="+cycle+" startUs="+origin);
                    }
                    // Demux order is decode order. Preserve the presentation timestamps of B pictures.
                    pts=pts0+us(cycle)+ex.getSampleTime()-origin;
                    if(ex.getSampleSize()<=0||ex.getSampleSize()>b.remaining())throw new IOException("invalid access unit size");
                    size=ex.readSampleData(b,0);
                    flags=(ex.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC)!=0?MediaCodec.BUFFER_FLAG_KEY_FRAME:0;
                    ex.advance();
                }else if(inputs<pre){size=prefetched[inputs].remaining();b.put(prefetched[inputs]);prefetched[inputs]=null;}
                else if(pipe!=null){size=pipe.pull(b);}
                else{
                    byte[] data=frames[inputs%frames.length];b.put(data);size=data.length;
                }
                codec.queueInputBuffer(i,0,size,pts,flags);
                inputs++;
                if(clock!=null){
                   if(setting("aac",0)==0){if(inputs==1)clock.start();}
                   else if(inputs==Math.min(3,Math.max(1,setting("start",1))))goAudio.countDown();
                }
                if(pipe!=null&&inputs>pre)pipe.push();
            }
            report(System.nanoTime());
        }
    }
}
