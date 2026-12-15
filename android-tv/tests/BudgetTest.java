package org.aulama.lab.hdrprobe;
import static org.aulama.lab.hdrprobe.PlaybackBudget.*;

final class BudgetTest {
    static int checked;
    static void check(boolean valid){if(!valid)throw new AssertionError(checked);checked++;}
    public static void main(String[] args) {
        for(long p:new long[]{41666666L,41708333L,33333333L,16666666L}){
            PlaybackBudget b=new PlaybackBudget(FULL);
            for(int i=0;i<90000;i++){
                long lead=i%173==0?0:2*p;
                check(b.sample(lead,p,i/173,i%9==0?1:0)==FULL);
            }
            int count=89999/173;
            for(int i=0;i<10;i++)check(b.sample(2*p,p,count,0)==FULL);
            check(b.sample(-p,p,count,0)==FULL);
            check(b.sample(-p,p,count,0)==LIGHT);
            for(int i=0;i<36;i++)check(b.sample(-p,p,count+i,0)==LIGHT);
            for(int i=0;i<30;i++)check(b.sample(p,p,count+36,0)==LIGHT);
            check(b.sample(-3*p,p,count+36,0)==SOURCE);
            check(b.sample(p,p,count+36,0)==SOURCE);
            b=new PlaybackBudget(FULL);
            check(b.sample(p,p,0,2)==LIGHT);
            for(int i=0;i<120;i++)check(b.sample(p,p,0,2)==LIGHT);
            check(b.sample(p,p,0,3)==SOURCE);
            for(int path:new int[]{INK,LUMA,DETAIL,PAN,WIDE,INK_X,PACKED,HYBRID,SOFT,RAW,STEADY,MIXED,RICH,CINEMA,INK_STRONG,PAIR,FINE,CLEAN,SLOPE,GUARDED}){
                b=new PlaybackBudget(path);
                for(int i=0;i<20;i++)check(b.sample(2*p,p,0,0)==path);
                check(b.sample(p,p,0,2)==LIGHT);
                b=new PlaybackBudget(path);
                for(int i=0;i<7;i++)check(b.sample(p,p,0,0)==path);
                check(b.sample(p,p,0,0)==FULL);
                for(int i=0;i<40;i++)check(b.sample(2*p,p,0,0)==FULL);
                for(int i=0;i<3;i++)check(b.sample(p,p,0,0)==FULL);
                check(b.sample(p,p,0,0)==LIGHT);
                for(int i=0;i<50;i++)check(b.sample(2*p,p,0,0)==LIGHT);
                check(b.sample(p,p,0,3)==SOURCE);
                b=new PlaybackBudget(path);
                for(int i=0;i<4;i++)check(b.sample(2*p,p,0,0)==path);
                check(b.sample(p/4,p,0,0)==path);
                check(b.sample(p/4,p,0,0)==LIGHT);
            }
            b=new PlaybackBudget(FINE);
            // Cold start and HDMI clock acquisition should keep the filter.
            for(int i=0;i<96;i++)check(b.sample(i%2==0?p*6/5:p*7/5,p,0,0)==FINE);
            check(b.sample(p/2,p,0,0)==FINE);
            for(int i=0;i<24;i++)check(b.sample(2*p,p,0,0)==FINE);
            // A real 23-ish fps renderer progressively runs out of lead.
            for(int i=0;i<=32;i++)b.sample(p*3/2-i*p/64,p,0,0);
            check(b.sample(p,p,0,0)==FULL);
            b=new PlaybackBudget(SINGLE);
            check(b.sample(p,p,0,2)==LIGHT);
            b=new PlaybackBudget(LIGHT);
            for(int i=0;i<12;i++)check(b.sample(0,p,0,0)==LIGHT);
            check(b.sample(p,p,1,0)==LIGHT);
            check(b.sample(p,p,2,0)==SOURCE);
        }
        System.out.println(checked+" playback budget checks passed");
    }
}
