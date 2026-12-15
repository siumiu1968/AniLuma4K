package org.aulama.lab.hdrprobe;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.aulama.lab.hdrprobe.Encoder.*;

final class Pipeline implements AutoCloseable {
    final class Frame {
        int name;boolean transform;
        ByteBuffer packet=ByteBuffer.allocateDirect(packetBytes),mapped;
        Future<Integer> future;
        int sequence;
        long srcTime;
        int encode()throws Exception{
            if(p.setting("dry",0)==1&&p.mode.equals("pipeline"))return 1;
            packet.clear();
            long t=System.nanoTime();int n=transform?entropy(gpu.tables,mapped,packet):compress(mapped,packet,q,dct);
            // -2 is an explicit bounds check before advancing to the next MCU.
            // Retain all mapped coefficients until this packet fits or fails.
            if(n==-2&&transform&&packet.capacity()<CAP){
                packet=ByteBuffer.allocateDirect(CAP);
                expanded.incrementAndGet();
                n=entropy(gpu.tables,mapped,packet);
            }
            if(n<=0)throw new IOException("JPEG size="+n);
            nanos.addAndGet(System.nanoTime()-t);encoded.incrementAndGet();return n;
        }
    }
    final Probe p;
    final int q,dct,workers,depth,slots,split,packetBytes;
    final AtomicInteger expanded=new AtomicInteger();
    final java.util.zip.CRC32 checksum=new java.util.zip.CRC32();
    final int checksumPictures;
    final Upscale gpu;
    final ExecutorService pool;
    final ArrayDeque<Frame> producing=new ArrayDeque<>(), compressing=new ArrayDeque<>(), idle=new ArrayDeque<>();
    final AtomicLong nanos=new AtomicLong();
    final AtomicInteger encoded=new AtomicInteger();
    int consumed,maxBytes;
    long bytes,wait,start,cpu,check;
    Pipeline(Probe a){
        p=a;q=Math.max(1,Math.min(100,p.setting("q",87)));dct=p.setting("dct",0);
        workers=Math.min(4,Math.max(1,p.setting("workers",3)));
        depth=Math.min(4,Math.max(1,p.setting("depth",2)));
        packetBytes=p.setting("gpu",0)==1?1024*Math.max(512,Math.min(CAP/1024,p.setting("packet",CAP/1024))):CAP;
        checksumPictures=p.setting("checksum",0);
        slots=workers+depth+(p.setting("compact",0)==1?0:1);split=Math.min(slots,p.setting("split",-1));
        pool=Executors.newFixedThreadPool(workers);gpu=new Upscale(p);
    }
    void open()throws Exception{
        gpu.open();Probe.log("packetKiB="+(packetBytes/1024)+" pooled="+(slots+p.setting("pre",0)));
        Probe.log("pipeline slots="+slots+" encoders="+workers+" transform="+gpu.transform+" Q="+q+" fast="+dct);
        for(int n=0;n<slots;n++){Frame f=new Frame();f.transform=gpu.transform&&(!gpu.mixed||split<0||((n+1)*split)%slots<split);f.name=gpu.allocate(f.transform);idle.add(f);}
        cpu=android.os.Process.getElapsedCpuTime();check=start=System.nanoTime();
        for(int n=0;n<slots&&!p.stop;n++)push();
    }
    void push()throws Exception{
        Frame f=idle.removeFirst();
        if(f.mapped!=null){gpu.release(f.name);f.mapped=null;}
        gpu.next();if(p.stop)return;
        int weight=Math.max(0,Math.min(100,p.setting("mix",50)));
        if(split<0)f.transform=gpu.transform&&(!gpu.mixed||((gpu.received*weight)%100)<weight);
        gpu.dispatch(f.name,f.transform);f.sequence=gpu.received-1;f.srcTime=gpu.frameStamp;producing.add(f);
        if(producing.size()>=depth){
            Frame prev=producing.removeFirst();prev.mapped=gpu.read(prev.name);
            prev.future=pool.submit(prev::encode);compressing.add(prev);
        }
    }
    int pull(ByteBuffer dest)throws Exception{
        Frame f=compressing.removeFirst();
        long t=System.nanoTime();
        int n=f.future.get(3,TimeUnit.SECONDS);wait+=System.nanoTime()-t;
        if(f.sequence!=consumed||f.srcTime!=1000000L+p.us(consumed))throw new IOException("sequence "+consumed+" got="+f.sequence+" pts="+f.srcTime);
        f.packet.clear();f.packet.limit(n);
        if(consumed<checksumPictures) {
            checksum.update(f.packet.duplicate());
            if(consumed+1==checksumPictures)Probe.log("sameQ frames="+checksumPictures+" CRC32="+Long.toHexString(checksum.getValue()));
        }
        if(dest!=null){
            if(dest.remaining()<n)throw new IOException("input capacity="+dest.remaining()+" bytes="+n);
            dest.put(f.packet);
        }
        if(consumed==0)Probe.log("First 4K encode bytes="+n);
        if((p.setting("qa",0)==1&&consumed%61==16&&consumed/61<12)||p.mode.equals("fixtures")){
            try(FileOutputStream out=p.openFileOutput("qa"+(p.mode.equals("fixtures")?consumed:consumed/61)+".jpg",0)){
                f.packet.position(0);while(f.packet.hasRemaining())out.getChannel().write(f.packet);
            }
        }
        if(consumed==p.setting("dump",-1)){
            try(FileOutputStream out=p.openFileOutput("frame.jpg",0)){f.packet.position(0);out.getChannel().write(f.packet);}
        }
        maxBytes=Math.max(maxBytes,n);bytes+=n;consumed++;idle.add(f);
        return n;
    }
    void stats(){
        long dt=System.nanoTime()-start,usage=android.os.Process.getElapsedCpuTime()-cpu;
        Probe.log("produced="+consumed+" fps="+div(consumed*1000000000L,dt)+" CPU%="+div(usage*100000000L,dt)+" encMs="+div(nanos.get(),encoded.get()*1000000L)+" waitMs="+div(wait,consumed*1000000L)+" avgKB="+div(bytes,consumed*1024L)+" maxKB="+maxBytes/1024+" expanded="+expanded.get());
        gpu.stats();
    }
    void measure()throws Exception{
        open();
        while(!p.stop&&System.nanoTime()-start<p.seconds*1000000000L){
            pull(null);push();long now=System.nanoTime();
            if(now-check>2500000000L){stats();check=now;}
        }
        stats();
    }
    public void close(){
        pool.shutdown();
        try{while(!pool.awaitTermination(1,TimeUnit.SECONDS))Probe.log("wait for jpeg");}catch(InterruptedException e){Thread.currentThread().interrupt();}
        gpu.close();
    }
}
