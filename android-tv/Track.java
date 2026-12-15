package org.aulama.lab.hdrprobe;
import android.media.*;
import android.os.SystemClock;
import java.io.*;
import java.nio.*;

// Play decoded stereo samples through the tunneled audio clock. Test level is
// zero to leave the room quiet. System audio settings are never changed.
final class Track {
   static void feed(Probe p,AudioTrack sink)throws Exception{
       MediaExtractor demux=new MediaExtractor();MediaCodec dec=null;
       long samples=0,loops=0,bytes=0,packets=0,lastPackets=0;boolean ready=false;
       try(FileInputStream file=p.host==null?p.openFileInput(p.setting("clip",0)==9?"film2398.m4a":(p.setting("clip",0)==5||p.setting("clip",0)==7)?"hdrfilm.m4a":p.setting("clip",0)==6?"hdrscene.m4a":p.setting("clip",0)==4?"episodeclock.m4a":p.setting("clip",0)==2?"dense.m4a":"real.m4a"):null){
          if(file!=null){demux.setDataSource(file.getFD());demux.selectTrack(0);}
          MediaFormat fmt=p.host!=null?p.host.audioFormat():demux.getTrackFormat(0);
          long declared=fmt.getInteger("frame-count",0);
          long keep=p.audioSamplesPerCycle;
          // Some MP4 parsers omit the AAC frame count. Verify the real
          // packet count on every wrap before accepting a second cycle.
          if(keep>0 && declared==0)declared=(keep+1023)/1024;
          long cycle=declared*1024L,decoded=0;
          if(keep>0){
              if(cycle<keep||cycle-keep>=1024)throw new IOException("AAC cycle="+cycle+" expected="+keep);
              Probe.log("audio trimSamples="+(cycle-keep)+" packets="+declared+" keep="+keep);
          }
          dec=MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
          dec.configure(fmt,null,null,0);dec.start();
          Probe.log("AAC "+dec.getName()+" input="+fmt.getInteger("sample-rate")+" channels="+fmt.getInteger("channel-count"));
          final boolean window=p.mode.equals("window");
          sink.setVolume(0f);
          final MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
          long lastWrite=0,largest=0;
          int under=0,writes=0;
          while(!p.stop){
             int i=dec.dequeueInputBuffer(0);
             if(i>=0&&p.host!=null){
                ByteBuffer src=dec.getInputBuffer(i);src.clear();
                int n=p.host.audio(src);
                dec.queueInputBuffer(i,0,n,packets++*1024*1000000L/48000,0);
             }else if(i>=0){
                if(demux.getSampleTime()<0){
                    long frames=packets-lastPackets;
                    demux.seekTo(0,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);loops++;
                    Probe.log("audio loop="+loops+" packets="+frames+" inputPts="+demux.getSampleTime()+" submittedFrames="+samples);
                    if((p.setting("clip",0)==4&&frames!=21000)||(p.setting("clip",0)==9&&frames!=2002)||(keep>0&&frames!=declared))throw new IOException("wrong clock cycle "+frames);
                    lastPackets=packets;
                }
                ByteBuffer src=dec.getInputBuffer(i);src.clear();int n=demux.readSampleData(src,0);
                if(n<0)throw new IOException("empty AAC");
                dec.queueInputBuffer(i,0,n,loops*fmt.getLong(MediaFormat.KEY_DURATION)+demux.getSampleTime(),0);
                demux.advance();packets++;
             }
             int j=dec.dequeueOutputBuffer(info,3000);
             if(j==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                MediaFormat m=dec.getOutputFormat();
                ready=m.getInteger("channel-count")==2&&m.getInteger("sample-rate")==48000&&m.getInteger(MediaFormat.KEY_PCM_ENCODING,2)==2;
                if(!ready)throw new IOException("unexpected PCM");
                Probe.log("PCM48 ready");
             }
             if(j<0)continue;
             ByteBuffer pcm=dec.getOutputBuffer(j);
             pcm.position(info.offset);pcm.limit(info.offset+info.size);
             if(keep>0 && info.size>0){
                 if((info.size&3)!=0)throw new IOException("misaligned PCM");
                 long off=decoded%cycle,chunk=info.size/4;
                 if(off+chunk>cycle)throw new IOException("unexpected cross-cycle decoder buffer");
                 int retain=(int)Math.min(chunk,Math.max(0L,keep-off));
                 pcm.limit(info.offset+4*retain);
                 decoded+=chunk;
             }
             if(samples==0&&pcm.hasRemaining()){
                p.readyAudio.countDown();
                if(!p.goAudio.await(6,java.util.concurrent.TimeUnit.SECONDS))throw new IOException("audio timeout");
                if(!p.stop)sink.play();
             }
             if(p.trim!=null)pcm=p.trim.process(pcm,samples);
             while(!p.stop&&pcm.hasRemaining()){
                int n=window?sink.write(pcm,pcm.remaining(),AudioTrack.WRITE_BLOCKING):sink.write(pcm,pcm.remaining(),AudioTrack.WRITE_BLOCKING,p.pts0*1000L+samples*1000000000L/48000L);
                if(n<0)throw new IOException("audio rc "+n);
                if(n==0)SystemClock.sleep(1);
                if(n>0){
                    long now=SystemClock.elapsedRealtimeNanos();
                    if(lastWrite>0)largest=Math.max(largest,now-lastWrite);
                    lastWrite=now;
                    if((++writes&7)==0){
                        int count=sink.getUnderrunCount();
                        if(count!=under){
                            Probe.log("audioRisk count="+count+" mediaMs="+samples/48+" maxWriteGapUs="+largest/1000);
                            under=count;
                        }
                    }
                }
                samples+=n/4;bytes+=n;p.head=sink.getPlaybackHeadPosition()&0xffffffffL;
             }
             dec.releaseOutputBuffer(j,false);
          }
          Probe.log("audioSink maxWriteGapUs="+largest/1000+" underflows="+sink.getUnderrunCount());
       }finally{if(dec!=null)dec.release();demux.release();Probe.log("PCM submitted="+samples+" playing="+p.head+" bytes="+bytes);}
   }
}
