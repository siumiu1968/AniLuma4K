package org.aulama.lab.hdrprobe;
import android.media.*;
import java.io.*;
import java.nio.*;
import static android.media.MediaFormat.*;

// Offline reference, never intercepts live playback. Accepts legal-range
// 10-bit Rec.2020 PQ only. MediaMuxer consumes Annex-B HEVC access units.
final class TenBit implements AutoCloseable {
    static {System.loadLibrary("kvprobe");}
    static native long begin(int uhd,int qp,int threads);
    static native int send(long handle,ByteBuffer pixels,ByteBuffer buffer,int command);
    static native void end(long handle);
    private long state;
    private final ByteBuffer code=ByteBuffer.allocateDirect(4<<20),au=ByteBuffer.allocateDirect((4<<20)+256);
    private final MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
    private final File temp,finished;
    private MediaMuxer mux;
    private int track,offered,written;
    private boolean running;
    private static byte[] prefix(){
        ByteBuffer rbsp=ByteBuffer.allocate(48).order(ByteOrder.BIG_ENDIAN);
        // HEVC mastering metadata orders the Rec.2020 primaries as G, B, R.
        rbsp.put((byte)137).put((byte)24);
        for(int v:new int[]{8500,39850,6550,2300,35400,14600,15635,16450})rbsp.putShort((short)v);
        rbsp.putInt(4000000).putInt(50);
        // The colour transform is bounded by 315 nits. Frame average is unknown.
        rbsp.put((byte)144).put((byte)4).putShort((short)315).putShort((short)0).put((byte)0x80);
        rbsp.flip();
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        for(int v:new int[]{0,0,0,1,78,1})out.write(v);
        int zeros=0;
        while(rbsp.hasRemaining()){
            int v=rbsp.get()&255;
            if(zeros>=2&&v<=3){out.write(3);zeros=0;}
            out.write(v);zeros=v==0?zeros+1:0;
        }
        return out.toByteArray();
    }
    private final byte[] metadata=prefix();
    TenBit(android.content.Context ctx,int qp,int threads) throws IOException {
        temp=new File(ctx.getFilesDir(),"encode-only.part");
        finished=new File(ctx.getFilesDir(),"hdrscene.mp4");
        boolean good=false;
        try{
            state=begin(1,qp,threads);
            if(state==0)throw new IOException("HEVC Main10 init");
            int n=send(state,null,code,1);
            if(n<7)throw new IOException("parameter sets rc="+n);
            code.position(0);code.limit(n);
            MediaFormat f=MediaFormat.createVideoFormat(MIMETYPE_VIDEO_HEVC,3840,2160);
            f.setInteger(KEY_COLOR_STANDARD,COLOR_STANDARD_BT2020);
            f.setInteger(KEY_COLOR_RANGE,COLOR_RANGE_LIMITED);
            f.setInteger(KEY_COLOR_TRANSFER,COLOR_TRANSFER_ST2084);
            f.setInteger(KEY_FRAME_RATE,24);
            f.setInteger(KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10);
            f.setByteBuffer("csd-0",code);
            mux=new MediaMuxer(temp.getPath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            track=mux.addTrack(f);
            mux.start();running=true;good=true;
            Probe.log("Main10 init QP="+qp+" threads="+threads+" headers="+n);
        }finally{if(!good)close();}
    }
    private boolean write(ByteBuffer pixels)throws IOException{
        code.clear();int n=send(state,pixels,code,pixels==null?2:0);
        if(n<0)throw new IOException("HEVC rc="+n);
        if(n==0)return false;
        boolean idr=written%24==0;
        au.clear();if(idr)au.put(metadata);code.limit(n);au.put(code);au.flip();
        info.set(0,au.remaining(),written*1000000L/24,idr?MediaCodec.BUFFER_FLAG_KEY_FRAME:0);
        mux.writeSampleData(track,au,info);written++;
        return true;
    }
    void push(ByteBuffer pixels)throws IOException{
        if(pixels==null||pixels.capacity()!=3840*2160*3)throw new IOException("needs planar 4K 10-bit input");
        offered++;write(pixels);
    }
    void seal()throws IOException{
        for(int i=0;i<=offered&&written<offered;i++)if(!write(null))break;
        if(written!=offered||written<2)throw new IOException("incomplete Main10 file");
        running=false;mux.stop();mux.release();mux=null;
        if(!temp.renameTo(finished))throw new IOException("media rename failed");
        Probe.log("HEVC output count="+written+" bytes="+finished.length());
    }
    public void close(){
        try{if(mux!=null){if(running)try{mux.stop();}catch(RuntimeException ignored){}mux.release();}}
        finally{if(state!=0)end(state);state=0;}
    }
}
