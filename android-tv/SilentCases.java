package org.aulama.lab.hdrprobe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.hardware.HardwareBuffer;
import android.hardware.SyncFence;
import android.media.Image;
import android.media.ImageReader;
import android.os.*;
import java.io.*;
import java.time.Duration;

// A finite, display-free test. A private GPU queue replaces the SurfaceView.
// No Activity is launched, no audio track is opened, no HDMI command is sent.
// Completion is measured at the queue fence, never reported as presentation.
public final class SilentCases extends Instrumentation {
    private Probe p;
    @Override public void onCreate(Bundle args){
        Bundle options=new Bundle();
        for(String key:new String[]{"clip","path","pace","capture","clear","hdr","checkpq","ahead","seconds","lan","depth"}){
            if(args.containsKey(key))options.putInt(key,Integer.parseInt(args.getString(key)));
        }
        options.putInt("model",9);
        p=new Probe();p.setupFixtures(getTargetContext(),options);
        p.mode="silent";p.width=3840;p.height=2160;
        p.timeDen=p.setting("clip",4)==9||p.setting("clip",4)==5?1001:1000;
        p.seconds=Math.min(4000,Math.max(1,p.setting("seconds",12)));
        start();
    }
    static final class Output implements AutoCloseable {
        final ImageReader queue;
        final PowerManager power;
        final int[] latency=new int[1001];
        final int[] margin=new int[2001];
        final Image[] pending;
        final long[] submitted,deadlines;
        int drained,count,ready,missing,late;
        long deadline,first,last,worst,start;
        Output(PowerManager pm,int format,int depth)throws IOException{
            if(depth<1||depth>3)throw new IOException("queue depth");
            pending=new Image[depth];
            submitted=new long[depth];
            deadlines=new long[depth];
            power=pm;
            requireDark();
            start=SystemClock.elapsedRealtime();
            queue=new ImageReader.Builder(3840,2160).setMaxImages(depth+2)
                .setDefaultHardwareBufferFormat(format)
                .setUsage(HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE).build();
        }
        void requireDark()throws IOException{
            if(power.isInteractive())throw new IOException("display in use");
            if(power.getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_MODERATE)
                throw new IOException("thermal pause");
        }
        void consume(int index,long enqueue,long due)throws Exception{
            if((index&15)==0)requireDark();
            if(index!=count)throw new IOException("out of order");
            if(count-drained==pending.length)releaseOne();
            int slot=count%pending.length;
            Image prior=pending[slot]=queue.acquireNextImage();
            if(prior==null||prior.getWidth()!=3840||prior.getHeight()!=2160)
                throw new IOException("missing UHD image at "+index);
            if(index==0)Probe.log("privateQueue width="+prior.getWidth()+" height="+prior.getHeight()+" format="+prior.getFormat()+" depth="+pending.length+" interactive=false");
            submitted[slot]=enqueue;deadlines[slot]=due;count++;
        }
        void drain()throws Exception{
            while(drained<count)releaseOne();
        }
        private void releaseOne()throws Exception{
            int frame=drained++,slot=frame%pending.length;
            long submit=submitted[slot];
            deadline=deadlines[slot];
            try(Image image=pending[slot];SyncFence fence=image.getFence()){
                pending[slot]=null;
                if(fence.isValid()&&!fence.await(Duration.ofSeconds(2)))throw new IOException("GPU fence timeout");
                if(frame<48)return;
                long at=fence.getSignalTime();
                if(at<=0||at==SyncFence.SIGNAL_TIME_PENDING||at<submit-100000000L||at>System.nanoTime()+1000000L){
                    missing++;return;
                }
                if(ready==0)first=at;
                else worst=Math.max(worst,at-last);
                last=at;ready++;
                latency[(int)Math.min(1000,Math.max(0,(at-submit+500000L)/1000000L))]++;
                if(deadline!=0){
                    long spare=deadline-at;
                    if(spare<0)late++;
                    margin[(int)Math.min(2000,Math.max(0,1000+Math.round(spare/1000000.)))]++;
                }
            }
        }
        void report()throws IOException{
            requireDark();
            Probe.log("privateStats elapsedMs="+(SystemClock.elapsedRealtime()-start)+" consumed="+count+" measured="+ready+
               " unknown="+missing+" completeFps="+Encoder.div(Math.max(0,ready-1)*1000000000L,last-first)+
               " maxGapMs="+Encoder.div(worst,1000000L)+" enqueueP50ms="+Probe.quantile(latency,ready,50)+
               " enqueueP95ms="+Probe.quantile(latency,ready,95)+" missedDeadline="+late+
               " spareP05ms="+(deadline==0?0:Probe.quantile(margin,ready,5)-1000)+" interactive=false");
        }
        public void close(){for(Image image:pending)if(image!=null)image.close();queue.close();}
    }
    @Override public void onStart(){
        Context c=getTargetContext();
        Bundle result=new Bundle();
        int code=Activity.RESULT_CANCELED;
        PowerManager pm=c.getSystemService(PowerManager.class);
        PowerManager.WakeLock cpu=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"AniLuma4K:privateQueue");
        try{
            Probe.journal=new PrintWriter(new OutputStreamWriter(c.openFileOutput("silent.txt",0),"UTF-8"),true);
            if(pm.isInteractive()||Build.VERSION.SDK_INT<33)throw new IOException("requires idle Android 13+ device");
            cpu.acquire((p.seconds+30)*1000L);
            Probe.log("privateStart seconds="+p.seconds+" clip="+p.setting("clip",4)+" interactive=false");
            if(p.setting("clip",4)==5||p.setting("lan",0)==1){
                int n=SilentHevc.test(p,c,pm);
                result.putInt("checked",n);
                code=Activity.RESULT_OK;
                return;
            }
            int format=HdrLab.code(p)==1?HardwareBuffer.RGBA_1010102:HardwareBuffer.RGBX_8888;
            try(Output output=new Output(pm,format,p.setting("depth",1));Upscale g=new Upscale(p)){
                android.view.Surface target=output.queue.getSurface();
                WindowTrial trial=new WindowTrial();
                trial.offscreen=output;
                g.open(target);
                trial.render(p,g,target);
                output.report();
                if(output.count==0||output.count!=trial.swaps||trial.sourceMismatch!=0)throw new IOException("incomplete input");
                result.putInt("checked",output.count);
                code=Activity.RESULT_OK;
            }
        }catch(Throwable e){result.putString("failure",e.toString());Probe.fail("privateQueue",e);}
        finally{
            p.stop=true;
            if(cpu.isHeld())cpu.release();
            Probe.finishLog();
            finish(code,result);
        }
    }
}
