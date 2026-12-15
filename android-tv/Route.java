package org.aulama.lab.hdrprobe;

// No decoder name or global system settings required to make this choice.
// Choose GPU only for a supported clear SDR stream on a UHD target.
// Unsupported inputs stay with the player's normal decoder negotiation.
final class Route {
    enum Choice { SOURCE, HDR10, HLG, SUPER_RESOLUTION, GPU }
    static Choice decide(boolean selected, boolean encrypted, boolean avc,
                         boolean tenBit, boolean bt2020, boolean pq, boolean hlg,
                         boolean displayPQ, boolean displayHLG, boolean canTunnel,
                         int w, int h, double fps) {
        return decide(selected,encrypted,avc,tenBit,bt2020,pq,hlg,displayPQ,displayHLG,canTunnel,w,h,fps,false);
    }
    static Choice decide(boolean selected, boolean encrypted, boolean avc,
                         boolean tenBit, boolean bt2020, boolean pq, boolean hlg,
                         boolean displayPQ, boolean displayHLG, boolean canTunnel,
                         int w, int h, double fps, boolean gpuAllowed) {
        if (encrypted || (!canTunnel && (!gpuAllowed || pq || hlg))) return Choice.SOURCE;
        if (pq || hlg) {
            if (!tenBit || !bt2020 || pq==hlg) return Choice.SOURCE;
            if (pq && displayPQ) return Choice.HDR10;
            if (hlg && displayHLG) return Choice.HLG;
            return Choice.SOURCE;
        }
        if (!selected || tenBit || bt2020 || !avc || w!=1920 || h!=1080 ||
            !(Math.abs(fps-24)<.002 || Math.abs(fps-24000./1001)<.002))
            return Choice.SOURCE;
        return canTunnel?Choice.SUPER_RESOLUTION:Choice.GPU;
    }
    // Integer timestamps for an unlimited sequence of pictures. For the
    // 24000/1001 cadence, rounding the rate to 24 drifts by 3.6s per hour.
    static long timeUs(long frame,int num,int den){return frame*(1000000L*den)/num;}
    static long timeNs(long frame,int num,int den){
        long q=frame/num,r=frame%num;
        return q*1000000000L*den + r*1000000000L*den/num;
    }
}
