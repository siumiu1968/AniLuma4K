package org.aulama.lab.hdrprobe;
import android.os.SystemClock;
import java.util.concurrent.*;
import java.nio.*;
import java.io.*;

final class Encoder {
    static {System.loadLibrary("frame");}
    static final int YUV=3840*2160*3/2, CAP=4<<20;
    static native void temporal(ByteBuffer before,ByteBuffer next,int side);
    static native int sceneSample(long handle,int slot,ByteBuffer scene);
    static native int sceneLut(ByteBuffer weights,ByteBuffer scene,ByteBuffer cube,int tv,int side);
    static native long avcOpen(ByteBuffer csd,int size,int threads);
    static native int avcSend(long h,ByteBuffer buf,int bytes,long pts);
    static native long avcFrame(long h,int slot);
    static native long avcUpload(long h,int slot);
    static native void avcClose(long h);
    static native long storage(int bytes);
    static native void freeBuffer(long handle);
    static native ByteBuffer lock(long handle,int bytes);
    static native void unlock(long handle);
    static native long make(int q,float[] scale);
    static native void drop(long table);
    static native int entropy(long table,ByteBuffer data,ByteBuffer output);
    static native int compress(ByteBuffer data,ByteBuffer out,int quality,int dct);
    static native int expand(ByteBuffer src,int bytes,ByteBuffer data);
    static ByteBuffer sample(Probe p) throws Exception {
        String file=p.setting("grid",0)==1?"ref3840-00.jpg":"bench.jpg";
        try(InputStream a=p.getAssets().open(file)){
            byte[] data=new byte[a.available()];new DataInputStream(a).readFully(data);
            ByteBuffer src=ByteBuffer.allocateDirect(data.length);src.put(data);
            ByteBuffer yuv=ByteBuffer.allocateDirect(YUV);
            if(expand(src,data.length,yuv)!=YUV)throw new IllegalStateException("decode "+file);
            return yuv;
        }
    }
    static double div(long x,long y){return Math.round(100.*x/Math.max(1,y))/100.;}
    static void bench(Probe p)throws Exception{
        ByteBuffer data=sample(p);
        int q=p.setting("q",87),dct=p.setting("dct",0),n=Math.max(1,Math.min(4,p.setting("workers",3)));
        int[] count=new int[n];
        Thread[] threads=new Thread[n];
        CountDownLatch ready=new CountDownLatch(n),go=new CountDownLatch(1);
        for(int i=0;i<n;i++){
            final int id=i;
            threads[i]=new Thread(()->{
              try{
                ByteBuffer out=ByteBuffer.allocateDirect(CAP);
                int b=compress(data,out,q,dct);if(b<=0)throw new IOException("encode "+b);
                if(id==0)Probe.log("warm-up q="+q+" dct="+dct+" bytes="+b+" workers="+n+" Y00="+(data.get(0)&255));
                ready.countDown();go.await();
                while(!p.stop){if(compress(data,out,q,dct)<=0)throw new IOException("compression failed");count[id]++;}
              }catch(Throwable t){p.stop=true;ready.countDown();Probe.fail("worker",t);}
            },"Encode"+i);threads[i].start();
        }
        ready.await(3,TimeUnit.SECONDS);
        long cpu=android.os.Process.getElapsedCpuTime(),start=System.nanoTime();
        go.countDown();
        for(int j=0;j<p.seconds&&!p.stop;j++){
            SystemClock.sleep(1000);
            int done=0;for(int v:count)done+=v;
            long elapsed=System.nanoTime()-start;
            Probe.log("CPU enc q="+q+" workers="+n+" count="+done+" fps="+div(done*1000000000L,elapsed)+" CPU%="+div((android.os.Process.getElapsedCpuTime()-cpu)*100000000L,elapsed));
        }
        p.stop=true;for(Thread t:threads)t.join(500);
    }
}
