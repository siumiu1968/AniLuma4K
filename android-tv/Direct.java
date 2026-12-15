package org.aulama.lab.hdrprobe;
import android.os.SystemClock;
import android.view.Surface;
import java.util.Arrays;
final class Direct {
    static { System.loadLibrary("frame"); }
    static native long open(Surface view,int fmt,int kind,int width,int flags,int[] info);
    static native void close(long handle);
    static void test(Probe p,Surface s) {
        int[] info=new int[12];
        int fmt=p.setting("fmt",54),usage=p.setting("usage",3);
        long h=open(s,fmt,HdrLab.code(p),p.width,usage,info);
        Probe.log("direct fmt="+fmt+" usage="+usage+" status="+(h>0?"submitted":h)+" window-W,H,alloc,lock,planes,strides,dataspace="+Arrays.toString(info));
        if(h<=0)return;
        try {
            long until=SystemClock.elapsedRealtime()+p.seconds*1000;
            while(!p.stop&&s.isValid()&&SystemClock.elapsedRealtime()<until) {
                p.meter.sample(System.nanoTime(),false);SystemClock.sleep(100);
            }
        } finally {close(h);}
    }
}
