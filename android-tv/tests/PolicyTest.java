package org.aulama.lab.hdrprobe;
final class PolicyTest {
    static int passed;
    static void check(boolean ok){if(!ok)throw new AssertionError(passed+1);passed++;}
    public static void main(String[] args) {
        for(boolean on:new boolean[]{true,false})for(boolean locked:new boolean[]{true,false})
        for(boolean ten:new boolean[]{true,false})for(boolean matrix:new boolean[]{true,false})
        for(boolean pq:new boolean[]{true,false})for(boolean hlg:new boolean[]{true,false})
        for(boolean displayPQ:new boolean[]{true,false})for(boolean displayHLG:new boolean[]{true,false})
        for(boolean tun:new boolean[]{true,false})for(boolean avc:new boolean[]{true,false})
        for(int w:new int[]{720,1920,3840})for(double fps:new double[]{0.,Double.NaN,23.976,24,25,30,60}){
            Route.Choice plan=Route.decide(on,locked,avc,ten,matrix,pq,hlg,displayPQ,displayHLG,tun,w,1080,fps);
            Route.Choice gpu=Route.decide(on,locked,avc,ten,matrix,pq,hlg,displayPQ,displayHLG,tun,w,1080,fps,true);
            boolean eligible=!tun&&!locked&&!pq&&!hlg&&on&&avc&&!ten&&!matrix&&w==1920&&(fps==23.976||fps==24.);
            check(gpu==(eligible?Route.Choice.GPU:plan));
            if(locked||!tun)check(plan==Route.Choice.SOURCE);
            else if(pq||hlg){
                check(plan!=Route.Choice.SUPER_RESOLUTION);
                if(!matrix||!ten||pq==hlg)check(plan==Route.Choice.SOURCE);
                else if(pq&&displayPQ)check(plan==Route.Choice.HDR10);
                else if(hlg&&displayHLG)check(plan==Route.Choice.HLG);
                else check(plan==Route.Choice.SOURCE);
            }
            else {
                check((plan==Route.Choice.SUPER_RESOLUTION)==(w==1920&&on&&avc&&!ten&&!matrix&&(fps==23.976||fps==24.)));
            }
        }
        for(int den:new int[]{1000,1001})for(long i=0;i<=260000;i++){
            long ns=Route.timeNs(i,24000,den),us=Route.timeUs(i,24000,den);
            check(ns/1000==us&&Math.abs(ns-i*(1e9*den/24000.))<1.01);
        }
        System.out.println(passed+" selection and rational timestamp checks passed");
    }
}
