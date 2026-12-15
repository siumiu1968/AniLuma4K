package org.aulama.lab.hdrprobe;

/** One-way load shedding per clip. Reset on the next start, never toggle
 * filters from frame to frame. Caller owns the normal decoder fallback. */
final class PlaybackBudget {
    static final int FULL=12, INK=13, LUMA=14, DETAIL=15, PAN=16, WIDE=17, INK_X=18, PACKED=19, HYBRID=20, SOFT=21, RAW=22, STEADY=23, MIXED=24, RICH=25, CINEMA=26, INK_STRONG=27, PAIR=28, FINE=29, CLEAN=30, SLOPE=31, GUARDED=32, SINGLE=9, LIGHT=11, SOURCE=-1;
    static boolean separable(int path){return path>=FULL&&path<=GUARDED;}
    private int path;
    private int pressure, grace, disruptions;
    private boolean hot;
    PlaybackBudget(int initial){
        if(!separable(initial)&&initial!=SINGLE&&initial!=LIGHT)throw new IllegalArgumentException("path");
        path=initial;
        grace=initial==LIGHT?12:4;
    }
    int sample(long leadNs,long periodNs,int missingOrLate,int thermal) {
        if(thermal>=3||path==SOURCE)return path=SOURCE;
        boolean warming=thermal>=2&&!hot;
        hot=thermal>=2;
        boolean disruption=missingOrLate>disruptions;
        disruptions=missingOrLate;
        if(warming&&path!=LIGHT)return lower(true);
        if(grace>0){grace--;return path;}
        // A 24p clip may start with ~58 ms queued on the Streamer even
        // when the render fence is on time. Keep one source frame plus
        // 1/8 for submission jitter. Allow isolated late samples.
        if(disruption)pressure+=5;
        else if(leadNs<periodNs+periodNs/8&&path!=LIGHT)pressure+=leadNs<periodNs?5:2;
        else if(leadNs<periodNs/4)pressure+=2;
        else pressure=Math.max(0,pressure-1);
        if(pressure>=8||leadNs < -periodNs*2)return lower(hot||disruption||leadNs<periodNs/2);
        return path;
    }
    private int lower(boolean urgent){
        // The queue still contains frames submitted with the previous shader.
        // Give the faster path time to drain them before testing it again.
        pressure=0;grace=36;
        // Keep true two-axis reconstruction for small overruns. Skip it
        // on thermal warnings, missed frames or a nearly empty queue.
        if(!urgent&&separable(path)&&path!=FULL)return path=FULL;
        return path=path==LIGHT?SOURCE:LIGHT;
    }
}
