package org.aulama.lab.hdrprobe;
import java.nio.*;
import java.util.*;
public class TrimTest {
    static void require(boolean b){if(!b)throw new AssertionError();}
    static short tone(double phase,int hz){return (short)Math.rint(26000*Math.sin(phase*2*Math.PI*hz/48000));}
    public static void main(String[] args){
        ClockTrim trim=new ClockTrim();
        short[] a=new short[2048],b=new short[2050];
        for(int sign:new int[]{1,-1}){
            for(int f:new int[]{440,1000,8000,16000,20000}){
                for(int i=0;i<1024;i++){a[2*i]=tone(i,f);a[2*i+1]=(short)-a[2*i];}
                int n=trim.morph(a,1024,b,sign);
                require(n==1024+sign);
                double err=0,signal=0;
                for(int i=0;i<n;i++){
                    double t=i-sign*Math.max(0.,Math.min(1.,(i-256+.5)/512));
                    int ref=tone(t,f);double v=b[2*i]-ref;
                    require(Math.abs(b[2*i]+b[2*i+1])<=1);err+=v*v;signal+=ref*ref;
                }
                double db=10*Math.log10(signal/err);
                System.out.printf(Locale.US,"direction=%d toneHz=%d SNR_dB=%.2f\n",sign,f,db);
                require(db>(f==20000?62:75));
            }
            for(short c:new short[]{-32768,-1,0,1,32767}){
                Arrays.fill(a,c);
                int n=trim.morph(a,1024,b,sign);
                for(int i=0;i<n*2;i++)require(b[i]==c);
            }
        }
        for(double ppm:new double[]{0,10.31,-10.31,17,-17}){
            ClockTrim g=new ClockTrim();
            Random jitter=new Random(2);
            ByteBuffer buffer=ByteBuffer.allocateDirect(4096).order(ByteOrder.nativeOrder());
            long count=0,nextUs=0,max=0,samples=0,edits=0;
            while(count<48000L*3600){
                long t=count*1000/48;
                long raw=Math.round(t*ppm/1e6);
                if(t>=nextUs){
                    g.observe(t,t+81000+raw+jitter.nextInt(701)-350);nextUs+=1500000;
                }
                buffer.clear();
                ByteBuffer packet=g.process(buffer,count+24000);
                int got=packet.remaining()/4;
                require(got>=1023&&got<=1025);edits+=Math.abs(got-1024);samples+=1024;count+=got;
                if(t>60000000)max=Math.max(max,Math.abs(raw-Math.round((count-samples)*1000./48)));
            }
            System.out.printf(Locale.US,"ppm=%.2f hour_max_us=%d edits=%d %s\n",ppm,max,edits,g.stats());
            require(max<1400&&!g.stats().contains("stopped=true"));
            if(ppm==0)require(edits==0);
            g.observe(3601000000L,3601300000L);
            require(g.stats().contains("stopped=true"));
        }
    }
}
