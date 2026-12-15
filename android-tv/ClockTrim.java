package org.aulama.lab.hdrprobe;
import java.nio.*;

// For decoded stereo PCM16 at 48 kHz only. Keep the measured initial latency.
// Changes to the two oscillator rates are slow. Never chase a seek or a stall.
final class ClockTrim {
    private static final int R=16, N=512, TAPS=2*R, MAX_BLOCK=2048;
    private final float[] weights=new float[N*TAPS];
    private final short[] src=new short[MAX_BLOCK*2];
    private final short[] dst=new short[(MAX_BLOCK+1)*2];
    private final ByteBuffer result=ByteBuffer.allocateDirect(dst.length*2).order(ByteOrder.nativeOrder());
    private final ShortBuffer pcm=result.asShortBuffer();
    private long begin=-1,previous=-1,baseUs,baseSum;
    private int seen,prior,adjusted,adds,removes;
    private double smooth;
    private boolean locked,stopped;
    private long lastBoundary=-1,nextAt;
    private volatile int aim;
    private int saved,applied;
    private long originalUs,correctedUs;
    ClockTrim(){
        // Normalize every fractional phase to preserve a constant signal.
        for(int j=0;j<N;j++){
            double f=(j+.5)/N, sum=0;
            for(int i=0;i<TAPS;i++){
                double x=i-R+1-f, v=Math.sin(Math.PI*x)/(Math.PI*x);
                v*=.42+.5*Math.cos(Math.PI*x/R)+.08*Math.cos(2*Math.PI*x/R);
                weights[j*TAPS+i]=(float)v;sum+=v;
            }
            for(int i=0;i<TAPS;i++)weights[j*TAPS+i]/=(float)sum;
        }
    }
    synchronized void observe(long videoUs,long outputUs){
        if(videoUs<6000000L||outputUs<0||videoUs<=previous)return;
        long raw=videoUs-outputUs;
        if(begin<0)begin=videoUs;
        long dt=videoUs-previous;previous=videoUs;
        if(!locked){
            baseSum+=raw;seen++;
            if(videoUs-begin<18000000L||seen<4)return;
            baseUs=Math.round((double)baseSum/seen);smooth=baseUs;locked=true;
        }
        // No more than one retimed packet per second. Playout may trail writes.
        applied=(outputUs*48/1000>=lastBoundary)?adjusted:prior;
        originalUs=raw;correctedUs=raw+Math.round(applied*1000./48);
        if(stopped||Math.abs(raw-smooth)>12000||dt>15000000){
            stopped=true;aim=adjusted;return;
        }
        smooth+=(raw-smooth)*dt/(dt+12000000.);
        int wanted=(int)Math.round((baseUs-smooth)*.048);
        aim=Math.abs(wanted-adjusted)>12?wanted:adjusted;
    }
    // One output sample more or less, cross-faded with a fractional delay over
    // 512 frames. No phase jump at packet boundaries, both channels stay aligned.
    int morph(short[] in,int length,short[] out,int change){
        int offset=(length-N)/2;
        System.arraycopy(in,0,out,0,offset*2);
        for(int j=0;j<N;j++){
            int k=(change>0?N-1-j:j)*TAPS;
            int m=(offset+j+(change>0?-1:0)-R+1)*2;
            float l=0,r=0;
            for(int i=0;i<TAPS;i++){
                float q=weights[k+i];l+=in[m++]*q;r+=in[m++]*q;
            }
            int index=(offset+j)*2;
            out[index]=clip(l);out[index+1]=clip(r);
        }
        int end=offset+N;
        System.arraycopy(in,(end-change)*2,out,end*2,(length+change-end)*2);
        return length+change;
    }
    private static short clip(float x){return (short)Math.min(32767,Math.max(-32768,Math.round(x)));}
    ByteBuffer process(ByteBuffer block,long written){
        if(written<nextAt||aim==saved)return block;
        int length=block.remaining()/4;
        if(length<N+TAPS+2||length>MAX_BLOCK||block.remaining()%4!=0)return block;
        int dir=Integer.compare(aim,saved);if(dir==0)return block;
        block.asReadOnlyBuffer().order(ByteOrder.nativeOrder()).asShortBuffer().get(src,0,length*2);
        int count=morph(src,length,dst,dir);
        pcm.clear();pcm.put(dst,0,count*2);result.clear();result.limit(count*4);
        synchronized(this){
            if(stopped||dir!=Integer.compare(aim,adjusted))return block;
            prior=adjusted;adjusted+=dir;saved=adjusted;
            if(dir>0)adds++;else removes++;
            lastBoundary=written+length/2;nextAt=written+48000;
        }
        return result;
    }
    synchronized String stats(){
        return "clockTrim locked="+locked+" stopped="+stopped+" referenceUs="+baseUs+" rawUs="+originalUs+
            " contentUs="+correctedUs+" applied="+applied+" inserted="+adds+" removed="+removes;
    }
}
