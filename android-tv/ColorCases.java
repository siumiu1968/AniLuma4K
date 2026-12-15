package org.aulama.lab.hdrprobe;
import android.app.Instrumentation;
import android.app.Activity;
import android.os.Bundle;
import android.os.SystemClock;
import java.nio.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
// No window or sound. Compare the exact same scene samples to the web reference.
public final class ColorCases extends Instrumentation {
    static final int W=112,H=64,SIDE=17;
    static ByteBuffer weights(android.content.Context app)throws Exception{
        byte[] file=new byte[8+35251*4];
        try(DataInputStream f=new DataInputStream(app.getAssets().open("aiHdrAgcm.bin"))){
            f.readFully(file);
            if(f.read()!=-1)throw new IOException("model length mismatch");
        }
        StringBuilder digest=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(file))digest.append(String.format(Locale.ROOT,"%02x",b&255));
        if(!"30d6a6f8cd8e0234627956255d5f983a8a83aa812dc46b7008537ee284e9f6df".equals(digest.toString()))throw new IOException("wrong AGCM model");
        ByteBuffer buf=ByteBuffer.allocateDirect(file.length);buf.put(file);buf.flip();return buf;
    }
    public void onCreate(Bundle args){start();}
    @Override public void onStart(){
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        Bundle out=new Bundle();
        int code=Activity.RESULT_CANCELED;
        try(FileInputStream src=getTargetContext().openFileInput("scenecheck.rgba");
            FileOutputStream dest=getTargetContext().openFileOutput("colorcheck.raw",0)){
            ByteBuffer wt=weights(getTargetContext()),image=ByteBuffer.allocateDirect(W*H*4);
            ByteBuffer lut=ByteBuffer.allocateDirect(SIDE*SIDE*SIDE*16);
            int[] raw=new int[12],cal=new int[12];
            for(int i=0;i<12;i++){
                image.clear();
                while(image.hasRemaining())if(src.getChannel().read(image)<0)throw new IOException("short sample");
                image.flip();
                for(int pass=0;pass<2;pass++){
                    long start=System.nanoTime();lut.clear();
                    int r=Encoder.sceneLut(wt,image,lut,pass,SIDE);
                    (pass==0?raw:cal)[i]=(int)((System.nanoTime()-start)/1000L);
                    if(r!=0)throw new IOException("AGCM rc "+r);
                    while(lut.hasRemaining())dest.getChannel().write(lut);
                }
                SystemClock.sleep(35);
            }
            out.putString("raw_us",Arrays.toString(raw));out.putString("pq_us",Arrays.toString(cal));
            code=Activity.RESULT_OK;
        }catch(Throwable e){out.putString("failure",e.toString());}
        finish(code,out);
    }
}
