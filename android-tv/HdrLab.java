package org.aulama.lab.hdrprobe;
import android.app.ActivityManager;
import android.media.*;
import android.os.*;
import android.view.Display;
import android.hardware.HardwareBuffer;
import java.util.Locale;
import java.nio.*;
import java.io.*;
import java.util.Arrays;

final class HdrLab {
    static int code(Probe p){return p.setting("hdr",0);}
    static String file(Probe p){return code(p)==1?"pq":code(p)==2?"hlg":"ref"+p.width;}
    static void describe(Probe p) {
        Display d=p.view.getDisplay();
        if (d!=null) {
            Display.HdrCapabilities c=d.getHdrCapabilities();
            Probe.log("panel="+d.getMode().getPhysicalWidth()+"x"+d.getMode().getPhysicalHeight()+" hdrTypes="+Arrays.toString(c.getSupportedHdrTypes())+" white="+c.getDesiredMaxLuminance()+" wide="+d.isWideColorGamut());
        }
        for(MediaCodecInfo co:new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos()){
            if(co.isAlias())continue;
            for(String m:co.getSupportedTypes()){
                if(!m.startsWith("video/")||(!co.isEncoder()&& !m.matches("video/(hevc|raw|x-motion-jpeg|avc|av01|x-vnd.on2.vp9)")))continue;
                try{
                    MediaCodecInfo.CodecCapabilities cap=co.getCapabilitiesForType(m);
                    boolean uhd=cap.getVideoCapabilities().areSizeAndRateSupported(3840,2160,24);
                    boolean p10=false;for(int f:cap.colorFormats)if(f==MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010)p10=true;
                    String prof="";for(MediaCodecInfo.CodecProfileLevel l:cap.profileLevels)prof+=l.profile+",";
                    Probe.log("codec "+co.getName()+" "+m+" encoder="+co.isEncoder()+" hw="+co.isHardwareAccelerated()+" 2160p24="+uhd+" P010="+p10+" profiles="+prof);
                }catch(Exception skip){Probe.log("info unavailable "+m);}
            }
        }
        for(int f:new int[]{1,43,22,54,35,842094169}){
            long sample=HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE, draw=HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,overlay=HardwareBuffer.USAGE_COMPOSER_OVERLAY;
            String txt="";for(long mask:new long[]{sample|draw|overlay,sample|overlay|HardwareBuffer.USAGE_CPU_WRITE_OFTEN,overlay|HardwareBuffer.USAGE_CPU_WRITE_OFTEN,sample|draw}) {
                try{txt+=" "+HardwareBuffer.isSupported(3840,2160,f,1,mask);}catch(Exception e){txt+=" err";}
            }
            Probe.log("buffer "+f+" draw-overlay/cpu-sample-overlay/cpu-overlay/draw "+txt);
        }
    }
    // Test whether the codec propagates a properly encoded 8-bit transfer signal.
    // A tagged MJPEG frame alone is never accepted as a 10-bit result.
    static void signal(Probe p,MediaFormat f){
        int kind=code(p);if(kind==0)return;
        f.setInteger(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.COLOR_STANDARD_BT2020);
        f.setInteger(MediaFormat.KEY_COLOR_RANGE,p.setting("range",MediaFormat.COLOR_RANGE_FULL));
        f.setInteger(MediaFormat.KEY_COLOR_TRANSFER,kind==1?MediaFormat.COLOR_TRANSFER_ST2084:MediaFormat.COLOR_TRANSFER_HLG);
        if(kind==1){
            ByteBuffer b=ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN);
            b.put((byte)0);for(int v:new int[]{35400,14600,8500,39850,6550,2300,15635,16450,400,50,400,30}) b.putShort((short)v);
            b.flip();f.setByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO,b);
        }
    }
    private final Probe probe;
    long last;
    int thermal;
    HdrLab(Probe p){probe=p;}
    void sample(long now,boolean force){
        PowerManager power=probe.getSystemService(PowerManager.class);
        thermal=power.getCurrentThermalStatus();
        if(thermal>=PowerManager.THERMAL_STATUS_SEVERE){Probe.log("stop thermal="+thermal);probe.stop=true;}
        if(!force && now-last<60000000000L)return;
        last=now;
        ActivityManager.MemoryInfo mem=new ActivityManager.MemoryInfo();
        probe.getSystemService(ActivityManager.class).getMemoryInfo(mem);
        long rss=-1;
        try(BufferedReader in=new BufferedReader(new FileReader("/proc/self/status"))){
            String s;while((s=in.readLine())!=null)if(s.startsWith("VmRSS:")){rss=Long.parseLong(s.replaceAll("[^0-9]",""));break;}
        }catch(Exception ignore){}
        AudioTrack a=probe.sound;
        int underruns=a==null?-1:a.getUnderrunCount();
        Probe.log("health timeMs="+SystemClock.elapsedRealtime()+" thermal="+thermal+" rssKiB="+rss+" nativeKiB="+(Debug.getNativeHeapAllocatedSize()/1024)+" javaKiB="+((Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())/1024)+" availMiB="+(mem.availMem>>20)+" low="+mem.lowMemory+" underruns="+underruns);
    }
}
