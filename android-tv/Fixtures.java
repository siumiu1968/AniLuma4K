package org.aulama.lab.hdrprobe;

import android.os.Bundle;
import android.app.Instrumentation;
import android.app.Activity;

// Exercises the same compute and JPEG path on selected decoded input frames
// without creating a window, playing audio, or borrowing a hardware decoder.
public final class Fixtures extends Instrumentation {
    Probe config;
    public void onCreate(Bundle args) {
        Bundle b=new Bundle();
        for(String key:new String[]{"direct","planar","external","gpu","aan"})b.putInt(key,1);
        b.putInt("workers",2);b.putInt("depth",2);b.putInt("clip",3);
        b.putInt("model",Integer.parseInt(args.getString("model","9")));
        b.putInt("hybrid",Integer.parseInt(args.getString("hybrid","1")));
        b.putInt("q",Integer.parseInt(args.getString("q","90")));
        b.putInt("gain",Integer.parseInt(args.getString("gain","0")));
        config=new Probe();config.setupFixtures(getTargetContext(),b);
        start();
    }
    public void onStart(){
        Bundle r=new Bundle();
        int code=Activity.RESULT_CANCELED;
        try(Pipeline pipe=new Pipeline(config)){
            pipe.open();
            for(int i=0;i<12;i++){pipe.pull(null);if(i!=11)pipe.push();}
            r.putInt("scored",pipe.consumed);
            code=Activity.RESULT_OK;
        }catch(Throwable e){r.putString("failure",e.toString());Probe.fail("fixture",e);}
        finish(code,r);
    }
}
