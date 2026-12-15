package org.aulama.lab.hdrprobe;

import android.view.Surface;
import android.media.AudioTrack;
import android.media.AudioTimestamp;
import android.opengl.*;
import android.os.SystemClock;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import static android.opengl.EGL14.*;
import static android.opengl.GLES31.*;

// Direct SurfaceView presentation. Sample actual fences where supported.
final class WindowTrial {
    static {System.loadLibrary("frame");}
    static native long timestamp(long id,boolean ready);
    // Presentation minus the render fence includes scheduling lead and
    // compositor latency. It is not a measure of power or raw GPU time.
    boolean renderFences;
    SilentCases.Output offscreen;
    long cpuStart;
    final int[] margin=new int[501];
    int margins;
    // Time from the CPU entering SwapBuffers to the render fence. This
    // includes any queued work and excludes work done before the swap.
    final long[] entered=new long[32];
    final int[] swapLatency=new int[501];
    int latencyCount;
    long blockMinLead=Long.MAX_VALUE;
    long initialMinLead=Long.MAX_VALUE;
    static native int bufferFormat(Surface view,int visual);
    static native int tag(Surface surface);
    static EGLSurface window(EGLDisplay display,EGLConfig cfg,Surface target,boolean pq,Probe p){
        String ext=eglQueryString(display,EGL_EXTENSIONS);
        boolean colors=ext.contains("EGL_EXT_gl_colorspace_bt2020_pq");
        boolean use=pq&&colors&&p.setting("nativepq",0)==0;
        int[] nativeId={0},r={0},a={0};
        eglGetConfigAttrib(display,cfg,EGL_NATIVE_VISUAL_ID,nativeId,0);
        eglGetConfigAttrib(display,cfg,EGL_RED_SIZE,r,0);
        eglGetConfigAttrib(display,cfg,EGL_ALPHA_SIZE,a,0);
        int before=bufferFormat(target,0);
        boolean explicit=p.setting("fmt",0)==1||(pq&&p.setting("opaque",0)==1);
        int requested=explicit?bufferFormat(target,nativeId[0]):before;
        Probe.log("config rgbBits="+r[0]+" alphaBits="+a[0]+" visual="+nativeId[0]+" previous="+before+" requested="+requested);
        int[] attrib=use?new int[]{0x309D,0x3340,EGL_NONE}:new int[]{EGL_NONE};
        EGLSurface surface=eglCreateWindowSurface(display,cfg,target,attrib,0);
        if(surface==null||surface==EGL_NO_SURFACE)throw new IllegalStateException("window "+Integer.toHexString(eglGetError()));
        int nativeTag=pq&&!use?tag(target):0;
        Probe.log("window pq="+pq+" eglPQ="+colors+" nativeTag="+nativeTag);
        if(pq&&!use&&nativeTag!=163971072)throw new IllegalStateException("PQ tag rejected");
        return surface;
    }
    static final String VERT="#version 300 es\nout highp vec2 uv; void main(){uv=vec2(float((gl_VertexID<<1)&2),float(gl_VertexID&2));gl_Position=vec4(uv*2.-1.,0.,1.);}";
    static final String OFFSET_VERT="#version 300 es\nuniform highp mat4 st; out highp vec2 centerUV; out highp vec4 pairX; out highp vec4 pairY;"+
        "void main(){vec2 uv=vec2(float((gl_VertexID<<1)&2),float(gl_VertexID&2));gl_Position=vec4(uv*2.-1.,0.,1.);"+
        "centerUV=(st*vec4(uv,0.,1.)).xy;vec2 d=vec2(1.25/1920.,1.25/1080.);"+
        "pairX=centerUV.xyxy+vec4(-d.x,0.,d.x,0.);pairY=centerUV.xyxy+vec4(0.,-d.y,0.,d.y);}";
    static int link(String fragment){
        String vertex=fragment.contains("#define FROM_VERTEX")?OFFSET_VERT:VERT;
        if(fragment.contains("#define VERTICAL"))vertex=OFFSET_VERT.replace("(st*vec4(uv,0.,1.)).xy","uv");
        int id=Upscale.link(Upscale.compile(GL_VERTEX_SHADER,vertex),Upscale.compile(GL_FRAGMENT_SHADER,fragment));
        glUseProgram(id);
        String[] samplers={"enlarged","yy","cb","cr"};
        for(int i=0;i<samplers.length;i++)glUniform1i(glGetUniformLocation(id,samplers[i]),i);
        glUniform1i(glGetUniformLocation(id,"src"),1);
        glUniform1i(glGetUniformLocation(id,"video"),0);
        return id;
    }
    static int luma(Upscale g)throws Exception{
        String lib=g.shader("upsample.glsl");
        lib=lib.substring(lib.indexOf("uniform sampler2D src;"),lib.indexOf("void main()"));
        String model=g.shader("model9.glsl");
        return link("#version 300 es\nprecision mediump float;precision highp int;\n#define HYBRID 1\n#define DIRECT\n"+
            lib.replace("//MODEL",model)+
            "layout(location=0) out vec4 pixel;void main(){ivec2 p=ivec2(gl_FragCoord.xy);"+
            "ivec3 ys=ivec3(max(p.y-1,0),p.y,min(p.y+1,1079));"+
            "pixel=fine(column(max(0,p.x-1),ys),column(p.x,ys),column(min(1919,p.x+1),ys));}");
    }
    static void linear(int type){
        glTexParameteri(type,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
        glTexParameteri(type,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
    }
    static int make(Upscale g,String flags)throws Exception{return link(g.shader("window.glsl").replace("//DEFINES",flags));}
    final long[] ids=new long[32],pts=new long[32];
    long firstPresent,lastPresent,prev,top,firstSwap,lastSwap;
    int shown,late,invalid,swaps,sourceMismatch,activePath,switches,readIndex;
    long periodNs;
    final int[] intervals=new int[501];
    int slowIntervals;
    // Read in submission order. Do not count a delayed fence as lost
    // merely because a younger frame already has a timestamp.
    boolean poll(int i,Probe p,boolean drain){
        int at=i%ids.length;if(ids[at]<=0){invalid++;return true;}
        long t=timestamp(ids[at],false);
        if(t==-2&&!drain)return false;
        long id=ids[at];ids[at]=0;
        if(t<=0||t<=prev){invalid++;return true;}
        if(pts[at]>=p.us(48)){
            if(renderFences){
                long ready=timestamp(id,true);
                if(ready>0&&ready<=t){
                    margin[(int)Math.min(margin.length-1,(t-ready+500000L)/1000000L)]++;
                    margins++;
                    long delta=ready-entered[at];
                    if(entered[at]>0&&delta>=0){
                        swapLatency[(int)Math.min(swapLatency.length-1,(delta+500000L)/1000000L)]++;
                        latencyCount++;
                    }
                }
            }
            if(firstPresent==0)firstPresent=t;
            if(lastPresent>0){
                long gap=t-lastPresent;top=Math.max(top,gap);
                intervals[(int)Math.min(500,(gap+500000L)/1000000L)]++;
                // 24p on a 60 Hz sink normally alternates 33 and 50 ms.
                // Count an unusually long hold separately from a lost frame.
                if(gap>periodNs*14/10)slowIntervals++;
                if(gap>periodNs*19/10)late++;
            }
            lastPresent=t;shown++;
        }
        if(p.sound!=null&&i%3==0)p.checkAudio(p.pts0+pts[at],t);
        prev=t;return true;
    }
    void stats(Probe p,long start){
        long now=System.nanoTime();
        Probe.log("windowStats ms="+((now-start)/1000000)+" submitted="+swaps+" submitFps="+Encoder.div(Math.max(0,swaps-1)*1000000000L,lastSwap-firstSwap)+
             " measured="+shown+" presentFps="+Encoder.div(Math.max(0,shown-1)*1000000000L,lastPresent-firstPresent)+" maxGapMs="+Encoder.div(top,1000000L)+" longGaps="+late+" unconfirmed="+invalid+" sourceMismatch="+sourceMismatch+" activePath="+activePath+" switches="+switches);
        if(shown>1)Probe.log("timing count="+(shown-1)+" p05="+Probe.quantile(intervals,shown-1,5)+
            " p50="+Probe.quantile(intervals,shown-1,50)+" p95="+Probe.quantile(intervals,shown-1,95)+
            " p99="+Probe.quantile(intervals,shown-1,99)+" over1p4="+slowIntervals);
        long cpu=android.os.Process.getElapsedCpuTime()-cpuStart;
        Probe.log("work processCpuMs="+cpu+" wallMs="+((now-start)/1000000L)+
            " completed="+margins+" marginP05ms="+Probe.quantile(margin,margins,5)+
            " marginP50ms="+Probe.quantile(margin,margins,50)+" marginP95ms="+Probe.quantile(margin,margins,95)+
            " swapSamples="+latencyCount+" swapToReadyP50ms="+Probe.quantile(swapLatency,latencyCount,50)+
            " swapToReadyP95ms="+Probe.quantile(swapLatency,latencyCount,95));
        if(blockMinLead!=Long.MAX_VALUE){
            Probe.log("lead minUs="+blockMinLead/1000+" startMinUs="+initialMinLead/1000);
            blockMinLead=Long.MAX_VALUE;
        }
        p.clockWindow();
        if(p.avSamples>0)Probe.log("sync count="+p.avSamples+" p05ms="+(Probe.quantile(p.av,p.avSamples,5)-5000)+
            " medianMs="+(Probe.quantile(p.av,p.avSamples,50)-5000)+" p95ms="+(Probe.quantile(p.av,p.avSamples,95)-5000));
        p.meter.sample(now,true);
    }
    static void run(Probe p,Surface target)throws Exception {
        try(Upscale g=new Upscale(p)){
            g.open(target);
            new WindowTrial().render(p,g,target);
        }
    }
    // The system's audio route can have a few hundred ms of latency. Use
    // its monotonic timestamps instead of assuming a constant start delay.
    final AudioTimestamp stamp=new AudioTimestamp();
    long audioOrigin(AudioTrack sink,long now){
        if(!sink.getTimestamp(stamp)||stamp.nanoTime<=0||Math.abs(now-stamp.nanoTime)>700000000L)return 0;
        return stamp.nanoTime-stamp.framePosition*1000000000L/48000L;
    }
    long startClock(Probe p,AudioTrack sink,long now){
        p.goAudio.countDown();
        if(sink==null||p.setting("syncts",1)==0)return now+110000000L;
        long fallback=now+Math.min(360,Math.max(80,p.setting("latency",248)))*1000000L;
        while(!p.stop&&System.nanoTime()<fallback-25000000L){
            long base=audioOrigin(sink,System.nanoTime());
            if(base>now&&base<now+600000000L&&stamp.framePosition>0){
                Probe.log("windowAudio initialUs="+(base-now)/1000);
                return base-8000000L;
            }
            SystemClock.sleep(4);
        }
        Probe.log("windowAudio tentativeUs="+(fallback-now)/1000);
        return fallback;
    }
    void render(Probe p,Upscale g,Surface target)throws Exception {
        int path=activePath=p.setting("path",3);
        boolean pq=HdrLab.code(p)==1, paced=p.setting("pace",1)==1;
        boolean externalPQ=pq&&!g.planar&&(path==PlaybackBudget.LIGHT||path==PlaybackBudget.FULL);
        if(path<0||path>PlaybackBudget.GUARDED||(!g.planar&&(path==2||path==3))||(pq&&g.avc==0&&!externalPQ)||(path>=3&&p.width!=3840)||(path>=4&&g.planar))throw new IOException("path/input");
        if(externalPQ&&p.setting("adaptive",0)!=0)throw new IOException("separate HDR trial only");
        if(path==PlaybackBudget.RAW&&!glGetString(GL_EXTENSIONS).contains("GL_EXT_YUV_target"))
            throw new IOException("requires direct YUV sampling");
        int[] w={0},h={0},red={0};
        eglQuerySurface(g.display,g.stub,EGL_WIDTH,w,0);
        eglQuerySurface(g.display,g.stub,EGL_HEIGHT,h,0);
        glBindFramebuffer(GL_FRAMEBUFFER,0);
        glClearColor(0,0,0,1);glClear(GL_COLOR_BUFFER_BIT);
        int[] bits={0};
        glGetIntegerv(GL_RED_BITS,red,0);
        glGetFramebufferAttachmentParameteriv(GL_FRAMEBUFFER,GL_BACK,GL_FRAMEBUFFER_ATTACHMENT_RED_SIZE,bits,0);
        Probe.log("buffer format="+bufferFormat(target,0)+" red="+red[0]+" attachment="+bits[0]);
        Upscale.check("window bit depth");
        if(w[0]!=p.width||h[0]!=p.height||pq&&red[0]<10)throw new IOException("surface size or precision "+w[0]+"/"+h[0]+"/"+red[0]);
        boolean fences=offscreen==null&&eglQueryString(g.display,EGL_EXTENSIONS).contains("EGL_ANDROID_get_frame_timestamps")&&timestamp(-1,false)==1;
        renderFences=fences&&timestamp(-1,true)==1;
        Probe.log("output width="+w[0]+" height="+h[0]+" bits="+red[0]+" path="+path+" paced="+paced+" presentFences="+fences+" renderFences="+renderFences);
        glActiveTexture(GL_TEXTURE0);
        if(!g.planar)linear(Upscale.OES);
        if(path!=3){glActiveTexture(GL_TEXTURE1);linear(GL_TEXTURE_2D);glActiveTexture(GL_TEXTURE0);}
        String hdr=pq?"#define HDR\n":"";
        String edge="#define EDGE\n";
        int pass=0,smallTarget=0;
        if(PlaybackBudget.separable(path)&&p.setting("adaptive",0)==1){
            // Prepare the fallback allocation outside the playback loop.
            smallTarget=Upscale.makeTex(GL_TEXTURE_2D);
            glTexStorage2D(GL_TEXTURE_2D,1,GL_RGBA8,1920,1080);
            linear(GL_TEXTURE_2D);
            glBindTexture(GL_TEXTURE_2D,g.color);
        }
        if(path==3)pass=luma(g);
        if(path==2){
            if(pq){
                int c=Upscale.makeTex(GL_TEXTURE_2D);
                glTexStorage2D(GL_TEXTURE_2D,1,GL_RGB10_A2,1920,1080);
                glBindFramebuffer(GL_FRAMEBUFFER,g.fbo);
                glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,c,0);
                if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw new IOException("RGB10 FBO");
            }
            linear(GL_TEXTURE_2D);pass=make(g,edge+hdr);
        }
        if(path==4||path==5)hdr+="#define PHASE "+(path==4?3:5)+"\n";
        if(path>=6&&path<=8)hdr+="#define FIXED "+path+"\n";
        if(path==11||PlaybackBudget.separable(path)){
            // 11 filters at source resolution. The separable filters double one axis at a time.
            linear(GL_TEXTURE_2D);pass=make(g,hdr+"#define OES\n#define FROM_VERTEX "+path+"\n");
        }else if(path>=9)hdr+="#define FROM_VERTEX "+path+"\n";
        String drawFlags=PlaybackBudget.separable(path)?"#define FROM_VERTEX "+path+"\n#define VERTICAL\n":
            path==2||path==11?"#define BLIT\n":
            hdr+(path==3?"#define RECONSTRUCT\n":path==1?edge:"")+(g.planar?"":"#define OES\n");
        int draw=make(g,(externalPQ?"#define PQ_INPUT\n":"")+drawFlags);
        int matrix=glGetUniformLocation(path>=11?pass:draw,"st");
        PlaybackBudget budget=paced&&p.setting("adaptive",0)==1?new PlaybackBudget(path):null;
        int lightPass=0,lightDraw=0,lightMatrix=-1;
        int basePass=0,baseDraw=0,baseMatrix=-1;
        if(budget!=null&&path!=PlaybackBudget.LIGHT){
            if(PlaybackBudget.separable(path)&&path!=PlaybackBudget.FULL){
                basePass=make(g,"#define OES\n#define FROM_VERTEX "+PlaybackBudget.FULL+"\n");
                baseDraw=make(g,"#define FROM_VERTEX "+PlaybackBudget.FULL+"\n#define VERTICAL\n");
                baseMatrix=glGetUniformLocation(basePass,"st");
            }
            linear(GL_TEXTURE_2D);
            lightPass=make(g,"#define OES\n#define FROM_VERTEX 11\n");
            lightDraw=make(g,"#define BLIT\n");
            lightMatrix=glGetUniformLocation(lightPass,"st");
        }
        if(pq){
            int colorProgram=(path==2||externalPQ)?pass:draw;glUseProgram(colorProgram);
            g.sceneMap=new SceneMap(p,colorProgram);
            if(externalPQ)g.sceneMap.enableExternal(g);
        }
        Upscale.check("window setup");
        eglSwapInterval(g.display,paced?1:0);
        boolean audio=p.setting("aac",0)==1&&paced;
        int stress=p.setting("stress",0);
        if(stress!=0){
            if(audio||stress<30||stress>60||budget==null)throw new IOException("silent stress run only");
            Probe.log("stress syntheticTargetFps="+stress);
        }
        periodNs=stress==0?p.ns(1):1000000000L/stress;
        AudioTrack track=audio?p.audio():null;
        Thread clock=null;
        // Submit ahead of the display deadline so tiling and the Android
        // compositor can finish before presentation. The EGL timestamp
        // still controls when each frame is eligible to be displayed.
        long ahead=Math.max(8,Math.min(120,p.setting("ahead",78)))*1000000L;
        int capture=p.setting("capture",0);
        // The two fullscreen draws replace the entire destination. Discard
        // previous tile contents before drawing, never between drawing the
        // intermediate and sampling it in the second pass.
        final boolean clearTiles=(PlaybackBudget.separable(path)||externalPQ)&&p.setting("clear",1)==1;
        if(clearTiles)Probe.log("tiles clear=true");
        final boolean checkClock=audio&&p.setting("syncts",1)==1;
        final boolean strict=p.setting("strict",0)==1;
        long start=0,mark=0,anchor=0;
        try {
            if(audio){
                p.sound=track;clock=new Thread(()->p.playClock(track),"AudioOut");clock.start();
                if(!p.readyAudio.await(1600,TimeUnit.MILLISECONDS))throw new IOException("AAC prefill");
            }
            while(!p.stop&&target.isValid()){
                if(start>0&&System.nanoTime()-start>=p.seconds*1000000000L)break;
                g.next();if(p.stop)break;
                long frame=p.us(swaps);
                long when=stress==0?frame*1000:swaps*1000000000L/stress;
                if(budget!=null&&start>0){
                    long slack=anchor+when-System.nanoTime();
                    blockMinLead=Math.min(blockMinLead,slack);
                    if(swaps<48)initialMinLead=Math.min(initialMinLead,slack);
                    int next=budget.sample(slack,periodNs,late+invalid,p.meter.thermal);
                    if(next!=path){
                        Probe.log("budget frame="+swaps+" previous="+path+" next="+next+" leadUs="+slack/1000+" longGaps="+late+" unconfirmed="+invalid);
                        if(next==PlaybackBudget.SOURCE)throw new IOException("retain original player: insufficient headroom");
                        if(next==PlaybackBudget.LIGHT&&smallTarget!=0){
                            glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,smallTarget);
                            glBindFramebuffer(GL_FRAMEBUFFER,g.fbo);
                            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,smallTarget,0);
                            if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw new IOException("fallback framebuffer");
                        }
                        path=activePath=next;switches++;
                        if(next==PlaybackBudget.FULL){
                            pass=basePass;draw=baseDraw;matrix=baseMatrix;
                        }else{
                            pass=lightPass;draw=lightDraw;matrix=lightMatrix;
                        }
                    }
                }
                if(!g.planar&&g.frameStamp!=1000000L+frame)sourceMismatch++;
                if(externalPQ)g.sceneMap.sampleExternal(g,swaps);
                if(swaps==0&&pq&&p.setting("checkpq",0)==1){
                    if(paced)throw new IOException("use an unpaced run for PQ readback");
                    g.sceneMap.checkWindow(g);
                }
                if(pass!=0){
                    glBindFramebuffer(GL_FRAMEBUFFER,g.fbo);glViewport(0,0,PlaybackBudget.separable(path)?3840:1920,1080);glUseProgram(pass);
                    if(clearTiles)glClear(GL_COLOR_BUFFER_BIT);
                    if(path>=11)glUniformMatrix4fv(matrix,1,false,g.st,0);
                    glDrawArrays(GL_TRIANGLES,0,3);
                }
                glBindFramebuffer(GL_FRAMEBUFFER,0);glViewport(0,0,p.width,p.height);glUseProgram(draw);
                if(clearTiles)glClear(GL_COLOR_BUFFER_BIT);
                if(!g.planar&&path<11)glUniformMatrix4fv(matrix,1,false,g.st,0);
                glDrawArrays(GL_TRIANGLES,0,3);
                if((capture==2&&swaps>=16&&swaps<=687&&(swaps-16)%61==0)||(capture==3&&swaps>=8&&swaps<32)){
                    boolean chart=capture==3;
                    if(p.setting("clip",4)!=(chart?10:4)||paced||p.width!=3840||pq||g.frameStamp!=1000000L+p.us(swaps))
                        throw new IOException("mismatched reference frame "+g.frameStamp);
                    int i=chart?swaps-8:(swaps-16)/61,w0=chart?896:768,h0=chart?512:432;
                    java.nio.ByteBuffer out=java.nio.ByteBuffer.allocateDirect(w0*h0*4);
                    glReadPixels(chart?1472:216+(i*791)%2560,chart?824:2160-h0-120-(i*433)%1424,w0,h0,GL_RGBA,GL_UNSIGNED_BYTE,out);
                    Upscale.check("video samples");
                    try(java.io.FileOutputStream file=p.openFileOutput("crops.rgba",i==0?0:android.content.Context.MODE_APPEND)){
                        while(out.hasRemaining())file.getChannel().write(out);
                    }
                    Probe.log("sample index="+i+" pts="+g.frameStamp);
                }
                if(capture==1&&swaps==0&&p.width==3840&&!pq){
                    // Test-only, outside throughput measurements. Save the
                    // mascot and fine text regions from a private lab clip.
                    if(p.setting("clip",4)!=0||paced)throw new IOException("capture scope");
                    int rw=1024,rh=576;
                    java.nio.ByteBuffer data=java.nio.ByteBuffer.allocateDirect(rw*rh*4);
                    try(java.io.FileOutputStream out=p.openFileOutput("patches.rgba",0)){
                        for(int i=0;i<3;i++){
                            data.clear();
                            glReadPixels(i==0?232:i==1?1180:2320,2160-rh-(i==0?540:i==1?1560:184),rw,rh,GL_RGBA,GL_UNSIGNED_BYTE,data);
                            Upscale.check("frame samples");
                            while(data.hasRemaining())out.getChannel().write(data);
                        }
                        Probe.log("capture regions=3 pts="+g.frameStamp);
                    }
                }
                if(start==0){glFinish();Upscale.check("first render");anchor=startClock(p,track,System.nanoTime());start=mark=System.nanoTime();cpuStart=android.os.Process.getElapsedCpuTime();}
                if(checkClock&&swaps>0&&swaps%6==0){
                    long base=audioOrigin(track,System.nanoTime());
                    if(base>0&&stamp.framePosition>0){
                        long delta=base-8000000L-anchor;
                        if(Math.abs(delta)>500000000L)throw new IOException("audio timestamp discontinuity");
                        long bound=swaps<72?4000000L:350000L;
                        anchor+=Math.max(-bound,Math.min(bound,delta/3));
                    }
                }
                long due=anchor+when;
                if(paced){
                    long delay=due-System.nanoTime()-ahead;
                    if(delay>0)SystemClock.sleep(delay/1000000);
                    if(System.nanoTime()-due>550000000L&&strict)throw new IOException("video too slow");
                    if(!EGLExt.eglPresentationTimeANDROID(g.display,g.stub,due))throw new IOException("timing rejected");
                }
                if(fences){
                    while(swaps-readIndex>=8&&poll(readIndex,p,swaps-readIndex>=ids.length))readIndex++;
                    int i=swaps%ids.length;ids[i]=timestamp(0,false);pts[i]=frame;entered[i]=System.nanoTime();
                }
                long enqueue=offscreen==null?0:System.nanoTime();
                if(!eglSwapBuffers(g.display,g.stub))throw new IOException("window swap");
                if(offscreen!=null)offscreen.consume(swaps,enqueue,paced?due:0);
                lastSwap=System.nanoTime();if(firstSwap==0)firstSwap=lastSwap;swaps++;
                // Readbacks are finite quality tests. Once the last crop
                // was saved there is no reason to render the rest of the clip.
                if((capture==3&&swaps==32)||(capture==2&&swaps==688)||(capture==1&&swaps==1))break;
                if(lastSwap-mark>=5000000000L){stats(p,start);mark=lastSwap;Upscale.check("draw");}
            }
            glFinish();
            if(fences){
                SystemClock.sleep(145);
                for(int i=readIndex;i<swaps;i++)poll(i,p,true);
            }
            if(offscreen!=null)offscreen.drain();
            if(start>0)stats(p,start);
        } finally{
            p.stop=true;p.goAudio.countDown();p.sound=null;
            if(clock!=null)clock.join(1200);
            if(track!=null)track.release();
        }
    }
}
