package org.aulama.lab.hdrprobe;
import android.content.res.AssetFileDescriptor;
import android.media.*;
import android.view.Display;
import java.io.*;
import java.util.*;
import static android.media.MediaFormat.*;
import static android.media.MediaCodecInfo.CodecCapabilities.FEATURE_TunneledPlayback;
import static android.media.MediaCodecInfo.CodecProfileLevel.*;

// Probe inputs are fixed test files, never arbitrary user-supplied paths.
final class Input {
    static String name(Probe p){
        switch(p.setting("clip",0)) {
            case 4: return "sr709.mp4";
            case 5: return "hdrfilm.mp4";
            case 6: return "hdrscene.mp4";
            case 7: return "hdr1080.mp4";
            case 8: return "hlgscene.mp4";
            case 9: return "film2398.mp4";
            default:return null;
        }
    }
    static MediaFormat open(Probe p,MediaExtractor ex)throws IOException{
        String path=name(p);
        if(path!=null){
            try(FileInputStream in=p.openFileInput(path)){ex.setDataSource(in.getFD());}
        }else try(AssetFileDescriptor fd=p.getAssets().openFd(HdrLab.file(p)+".mp4")){
            ex.setDataSource(fd);
        }
        for(int i=0;i<ex.getTrackCount();i++){
            MediaFormat f=ex.getTrackFormat(i);
            if(f.getString(KEY_MIME,"").startsWith("video/")){ex.selectTrack(i);return f;}
        }
        throw new IOException("no video track");
    }
    static boolean has(int[] v,int n){for(int k:v)if(k==n)return true;return false;}
    static String decoder(String mime,int w,int h,double fps,boolean tenBit) {
        for(MediaCodecInfo info:new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos()){
            if(info.isAlias()||info.isEncoder()||!info.isHardwareAccelerated())continue;
            if(!Arrays.asList(info.getSupportedTypes()).contains(mime))continue;
            MediaCodecInfo.CodecCapabilities cap=info.getCapabilitiesForType(mime);
            if(!cap.isFeatureSupported(FEATURE_TunneledPlayback)||cap.isFeatureRequired(MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback))continue;
            if(!cap.getVideoCapabilities().areSizeAndRateSupported(w,h,fps))continue;
            boolean profile=!tenBit;
            for(MediaCodecInfo.CodecProfileLevel pr:cap.profileLevels){
                if(pr.profile==HEVCProfileMain10||pr.profile==HEVCProfileMain10HDR10||pr.profile==HEVCProfileMain10HDR10Plus)profile=true;
            }
            if(profile)return info.getName();
        }
        return null;
    }
    static double cadence(MediaExtractor ex,double estimated){
        // Some MP4 extractors count the final sample twice in track duration.
        // Sort PTS first so display order, not B-picture decode order, sets cadence.
        long[] stamps=new long[72];
        int n=0;
        while(n<stamps.length&&ex.getSampleTrackIndex()>=0){stamps[n++]=ex.getSampleTime();ex.advance();}
        if(n<8)return estimated;
        Arrays.sort(stamps,0,n);
        for(int i=n-1;i>0;i--)stamps[i]-=stamps[i-1];
        Arrays.sort(stamps,1,n);
        long mid=stamps[n/2];
        if(mid<=0)return estimated;
        if(Math.abs(mid-1001.e6/24000)<3)return 24000./1001;
        if(Math.abs(mid-1.e6/24)<3)return 24;
        return estimated;
    }
    static boolean hardwareAvc(MediaFormat f){
        MediaCodecList list=new MediaCodecList(MediaCodecList.REGULAR_CODECS);
        String name=list.findDecoderForFormat(f);
        for(MediaCodecInfo codec:list.getCodecInfos())if(codec.getName().equals(name))return codec.isHardwareAccelerated();
        return false;
    }
    static void choose(Probe p)throws IOException{
        MediaExtractor ex=new MediaExtractor();
        try{
            MediaFormat f=open(p,ex);
            String mime=f.getString(KEY_MIME);
            int prof=f.getInteger(KEY_PROFILE,-1),color=f.getInteger(KEY_COLOR_STANDARD,0),transfer=f.getInteger(KEY_COLOR_TRANSFER,0);
            int w=f.getInteger(KEY_WIDTH),h=f.getInteger(KEY_HEIGHT);
            int count=f.getInteger("frame-count",0);
            long us=f.getLong(KEY_DURATION,0L);
            double fps=count>0&&us>0?count*1000000./us:f.getInteger(KEY_FRAME_RATE,0);
            boolean hevc=MIMETYPE_VIDEO_HEVC.equals(mime),avc=MIMETYPE_VIDEO_AVC.equals(mime);
            boolean ten=hevc&&(prof==HEVCProfileMain10||prof==HEVCProfileMain10HDR10||prof==HEVCProfileMain10HDR10Plus);
            boolean pq=transfer==COLOR_TRANSFER_ST2084, hlg=transfer==COLOR_TRANSFER_HLG;
            Display display=p.view.getDisplay();
            int[] caps=display==null?new int[0]:display.getHdrCapabilities().getSupportedHdrTypes();
            boolean displayPQ=has(caps,Display.HdrCapabilities.HDR_TYPE_HDR10),displayHLG=has(caps,Display.HdrCapabilities.HDR_TYPE_HLG);
            boolean eightBitAvc=avc&&(prof==AVCProfileBaseline||prof==AVCProfileConstrainedBaseline||
                prof==AVCProfileMain||prof==AVCProfileHigh||prof==AVCProfileConstrainedHigh);
            boolean sdr709=eightBitAvc&&color==COLOR_STANDARD_BT709&&transfer==COLOR_TRANSFER_SDR_VIDEO&&
                f.getInteger(KEY_COLOR_RANGE,0)==COLOR_RANGE_LIMITED;
            boolean protectedSource=ex.getDrmInitData()!=null||(ex.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_ENCRYPTED)!=0;
            fps=cadence(ex,fps);
            String hw=null;
            if(p.tunnel&&fps>0&&Double.isFinite(fps)){
                if(hevc)hw=decoder(mime,w,h,fps,ten);
                else if(sdr709)hw=decoder("video/x-motion-jpeg",3840,2160,fps,false);
            }
            Display.Mode current=display==null?null:display.getMode();
            boolean gpu=p.setting("gles",0)==1&&current!=null&&current.getPhysicalWidth()==3840&&current.getPhysicalHeight()==2160&&p.width==3840;
            Route.Choice route=Route.decide(p.setting("enable",1)==1,protectedSource,sdr709,ten,color==COLOR_STANDARD_BT2020,pq,hlg,displayPQ,displayHLG,hw!=null,w,h,fps,gpu);
            Probe.log("policy route="+route+" input="+mime+" w="+w+" h="+h+" rate="+fps+" frames="+count+" profile="+prof+" color="+color+" range="+f.getInteger(KEY_COLOR_RANGE,0)+" transfer="+transfer+" staticInfo="+f.containsKey(KEY_HDR_STATIC_INFO)+" displayPQ="+displayPQ+" displayHLG="+displayHLG+" decoder="+hw);
            if(route==Route.Choice.SOURCE)throw new IOException("retain original player for unsupported fixture");
            if(Math.abs(fps-24000./1001)<0.002){p.fps=24;p.timeDen=1001;}
            else if(Math.abs(fps-Math.rint(fps))<0.002&&fps<=60){p.fps=(int)Math.rint(fps);p.timeDen=1000;}
            else throw new IOException("unsupported fixture cadence");
            p.chosenDecoder=hw;
            if(route==Route.Choice.GPU) {
                if(!hardwareAvc(f))throw new IOException("retain original player: no hardware AVC");
                p.mode="window";p.tunnel=false;
                p.getIntent().putExtra("av",0).putExtra("planar",0).putExtra("sw",0).putExtra("hdr",0)
                    .putExtra("path",p.setting("path",PlaybackBudget.FINE)).putExtra("adaptive",1).putExtra("pace",1);
            }else if(route==Route.Choice.SUPER_RESOLUTION) {
                p.mode="live";p.width=3840;p.height=2160;
            }else{
                p.mode="hevc";p.width=w;p.height=h;
            }
        }finally{ex.release();}
    }
}
