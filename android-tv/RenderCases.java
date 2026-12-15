package org.aulama.lab.hdrprobe;
import android.app.Instrumentation;
import android.app.Activity;
import android.content.Context;
import android.os.*;
import java.nio.*;
import java.io.*;
public final class RenderCases extends Instrumentation {
    Probe p;
    Activity backdrop;
    int frames,encode,save;
    public void onCreate(Bundle args){
        Bundle b=new Bundle();
        for(String k:new String[]{"direct","planar","external","gpu","aan","av","pqgpu","hybrid"})b.putInt(k,1);
        b.putInt("threads",2);b.putInt("clip",4);b.putInt("model",9);b.putInt("gain",0);
        for(String key:new String[]{"cube","period","twotap","qp","workers"})if(args.containsKey(key))b.putInt(key,Integer.parseInt(args.getString(key)));
        frames=Math.max(2,Math.min(1200,Integer.parseInt(args.getString("frames","120"))));
        encode=Integer.parseInt(args.getString("encode","0"));save=Integer.parseInt(args.getString("save","0"));
        p=new Probe();p.setupFixtures(getTargetContext(),b);p.mode="colorbench";
        start();
    }
    @Override public void onStart(){
        Bundle out=new Bundle();
        int code=Activity.RESULT_CANCELED;
        try{
            Context c=getTargetContext();
            Probe.journal=new PrintWriter(new OutputStreamWriter(c.openFileOutput("render.txt",0),"UTF-8"),true);
            android.content.Intent intent=new android.content.Intent(c,Probe.class);
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.putExtra("test","hold");
            backdrop=startActivitySync(intent);
            waitForIdleSync();
            SystemClock.sleep(800);
            Probe.log("start individual test frames="+frames+" encode="+encode+" cube="+p.setting("cube",17)+" twotap="+p.setting("twotap",0));
            PowerManager pm=c.getSystemService(PowerManager.class);
            long start=System.nanoTime();
            try(Upscale g=new Upscale(p);TenBit hevc=encode!=0?new TenBit(c,p.setting("qp",25),p.setting("workers",3)):null){
                g.open();
                int depth=Math.min(encode!=0?2:3,frames);
                int[] names=new int[depth];for(int i=0;i<depth;i++)names[i]=g.allocate(true);
                long begin=System.nanoTime(),cpu=android.os.Process.getElapsedCpuTime();
                long encNS=0L,steady=0L;
                for(int i=0;i<frames+depth-1;i++){
                    if(((Probe)backdrop).stop||!pm.isInteractive()||pm.getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_SEVERE||
                       System.nanoTime()-start>300000000000L)throw new IOException("power, thermal or time stop");
                    if(i<frames){g.next();g.dispatch(names[i%depth],true);}
                    int seq=i-depth+1;
                    if(seq<0)continue;
                    int name=names[seq%depth];
                    ByteBuffer data=g.read(name);
                    try {
                        if(save==1&&seq==0){
                            try(FileOutputStream f=c.openFileOutput("gpu10.yuv",0)){
                                data.clear();while(data.hasRemaining())f.getChannel().write(data);data.clear();
                            }
                        }
                        if(hevc!=null){long t=System.nanoTime();hevc.push(data);encNS+=System.nanoTime()-t;}
                    } finally {g.release(name);}
                    if(seq==7)steady=System.nanoTime();
                    if(seq%48==0)Probe.log("processed="+(seq+1)+" elapsedMs="+(System.nanoTime()-begin)/1000000);
                }
                if(hevc!=null)hevc.seal();
                long now=System.nanoTime(),elapsed=now-begin;
                Probe.log("frames="+frames+" totalMs="+elapsed/1000000+" fps="+Encoder.div(frames*1000000000L,elapsed)+" warmFPS="+(frames>8?Encoder.div((frames-8)*1000000000L,now-steady):0)+" encoderMs="+Encoder.div(encNS,1000000L*frames)+" CPU%="+Encoder.div((android.os.Process.getElapsedCpuTime()-cpu)*100000000L,elapsed));
                g.stats();
                out.putInt("checked",frames);code=Activity.RESULT_OK;
            }
        }catch(Throwable e){out.putString("failure",e.toString());Probe.fail("render",e);}
        finally{p.stop=true;if(backdrop!=null){((Probe)backdrop).stop=true;runOnMainSync(backdrop::finish);}Probe.finishLog();finish(code,out);}
    }
}
