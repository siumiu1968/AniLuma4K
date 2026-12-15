package org.aulama.lab.hdrprobe;
import android.content.res.AssetFileDescriptor;
import android.graphics.SurfaceTexture;
import android.media.*;
import android.opengl.*;
import android.view.Surface;
import java.io.*;
import java.nio.*;
import java.util.concurrent.*;
import static android.opengl.GLES31.*;
import static android.opengl.EGL14.*;

final class Upscale implements AutoCloseable {
    static final int OES=GLES11Ext.GL_TEXTURE_EXTERNAL_OES,B=GL_SHADER_STORAGE_BUFFER;
    final Probe p;
    final float[] st=new float[16];
    final Semaphore textureReady=new Semaphore(0);
    final MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
    MediaCodec input;
    MediaExtractor ex;
    SurfaceTexture tex;
    Surface surface;
    EGLDisplay display;
    EGLSurface stub;
    EGLContext ctx;
    final int[] cnnPass=new int[4],features=new int[2];
    boolean reference;
    void openCnn()throws Exception{
        glActiveTexture(GL_TEXTURE4);
        for(int i=0;i<2;i++){
            features[i]=makeTex(GL_TEXTURE_2D);
            glTexStorage2D(GL_TEXTURE_2D,1,GL_RGBA16F,1920,1080);
        }
        for(int i=0;i<4;i++){
            cnnPass[i]=link(compile(GL_COMPUTE_SHADER,shader("cnn"+i+".glsl")));
            glUseProgram(cnnPass[i]);
            glUniform1i(glGetUniformLocation(cnnPass[i],"inputTexture"),4);
        }
        glActiveTexture(GL_TEXTURE0);
        check("CNN setup");
    }
    void predict(){
        glUseProgram(decode);
        glDrawArrays(GL_TRIANGLES,0,3);
        glActiveTexture(GL_TEXTURE4);
        int target=color;
        for(int i=0;i<4;i++){
            glBindTexture(GL_TEXTURE_2D,target);
            target=features[i%2];
            glBindImageTexture(0,target,0,false,0,GL_WRITE_ONLY,GL_RGBA16F);
            glUseProgram(cnnPass[i]);
            glDispatchCompute(120,135,1);
            glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT|GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
        }
        glBindTexture(GL_TEXTURE_2D,target);
        glActiveTexture(GL_TEXTURE0);
    }
    int cycle;
    int decode,scale,raw,external,color,fbo,stLoc,submitted,received;
    long waitNs,dispatchNs,mapNs,frameStamp;
    final boolean transform,mixed,aan,planar,direct;
    final int[] channels=new int[3];
    final int bytes;
    long tables,avc;
    ByteBuffer avBuffer;
    FileInputStream fixtures;
    final ArrayBlockingQueue<Integer> spare=new ArrayBlockingQueue<>(3),ready=new ArrayBlockingQueue<>(3);
    Thread reader;
    volatile Throwable failure;
    volatile boolean closing;
    void decodeAvc(){
        try{
            while(!p.stop&&!closing){
                int index=spare.take();
                for(int n=0;n<48&&!p.stop&&!closing;n++){
                    long stamp=Encoder.avcFrame(avc,index);
                    if(stamp<0)throw new IOException("AVC receive "+stamp);
                    if(stamp>0){ready.put(index);break;}
                    if(n==47)throw new IOException("no decoded AVC data");
                    if(ex.getSampleTime()<0){
                        long frames=submitted-cycle;
                        ex.seekTo(0,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);cycle=submitted;
                        Probe.log("video loopFrames="+frames+" nextFrame="+cycle+" startUs="+ex.getSampleTime());
                        if((p.setting("clip",0)==10&&frames!=48)||(p.setting("clip",0)==4&&frames!=10752)||(p.setting("clip",0)==9&&frames!=1024))throw new IOException("wrong frame count");
                    }
                    avBuffer.clear();int bytes=ex.readSampleData(avBuffer,0);
                    if(bytes<=0)throw new IOException("no sample");
                    long pos=cycle+(ex.getSampleTime()*p.fps+p.timeDen*500L)/(1000L*p.timeDen);
                    int r=Encoder.avcSend(avc,avBuffer,bytes,1000000L+p.us(pos));
                    if(r<0)throw new IOException("decode AVC "+r);
                    submitted++;ex.advance();
                }
            }
        }catch(Throwable t){if(!p.stop&&!closing)failure=t;}
    }
    final android.util.SparseLongArray storage=new android.util.SparseLongArray(),fences=new android.util.SparseLongArray();
    final android.util.SparseBooleanArray locked=new android.util.SparseBooleanArray();
    Upscale(Probe a){p=a;planar=a.setting("av",0)==1||a.setting("planar",0)==1;aan=p.setting("aan",0)==1;transform=p.setting("gpu",0)>=1;mixed=p.setting("gpu",0)==2;direct=p.setting("direct",0)==1&&planar&&aan&&!mixed&&transform;bytes=transform?194400*35*4:Encoder.YUV;}
    String shader(String n)throws Exception{
        try(InputStream a=p.getAssets().open(n)){
            byte[] b=new byte[a.available()];new DataInputStream(a).readFully(b);return new String(b,"UTF-8");
        }
    }
    static void check(String name){
        int e=glGetError();if(e!=GL_NO_ERROR)throw new IllegalStateException(name+" err="+Integer.toHexString(e));
    }
    static int compile(int type,String source) {
        int s=glCreateShader(type);glShaderSource(s,source);glCompileShader(s);
        int[] ok={0};glGetShaderiv(s,GL_COMPILE_STATUS,ok,0);
        if(ok[0]==0)throw new IllegalStateException("shader "+glGetShaderInfoLog(s));
        return s;
    }
    static int link(int... shaders){
        int c=glCreateProgram();for(int s:shaders)glAttachShader(c,s);
        glLinkProgram(c);
        int[] ok={0};glGetProgramiv(c,GL_LINK_STATUS,ok,0);
        if(ok[0]==0)throw new IllegalStateException("link "+glGetProgramInfoLog(c));
        for(int s:shaders)glDeleteShader(s);return c;
    }
    static int makeTex(int type){
        int[] a={0};glGenTextures(1,a,0);glBindTexture(type,a[0]);
        glTexParameteri(type,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(type,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glTexParameteri(type,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(type,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);return a[0];
    }
    SceneMap sceneMap;
    void open()throws Exception {open(null);}
    void open(Surface target)throws Exception {
        display=eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if(!eglInitialize(display,null,0,null,0))throw new IllegalStateException("EGL init");
        android.opengl.EGLConfig[] cc=new android.opengl.EGLConfig[1];
        int[] num={0};
        boolean pqOutput=target!=null&&HdrLab.code(p)==1;
        int bits=pqOutput?10:8;
        if(!eglChooseConfig(display,new int[]{EGL_RENDERABLE_TYPE,64,EGL_SURFACE_TYPE,target==null?EGL_PBUFFER_BIT:EGL_WINDOW_BIT,
            EGL_RED_SIZE,bits,EGL_GREEN_SIZE,bits,EGL_BLUE_SIZE,bits,EGL_NONE},0,cc,0,1,num,0)||num[0]!=1)
            throw new IllegalStateException("EGL config "+bits);
        ctx=eglCreateContext(display,cc[0],EGL_NO_CONTEXT,new int[]{EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE},0);
        if(target==null)stub=eglCreatePbufferSurface(display,cc[0],new int[]{EGL_WIDTH,1,EGL_HEIGHT,1,EGL_NONE},0);
        else stub=WindowTrial.window(display,cc[0],target,pqOutput,p);
        if(!eglMakeCurrent(display,stub,stub,ctx))throw new IllegalStateException("EGL make current");
        int m=p.setting("model",8);String ext=glGetString(GL_EXTENSIONS);
        Probe.log("GPU="+glGetString(GL_RENDERER)+" model="+m+" planar="+planar+" direct="+direct+" shared="+p.setting("external",0)+" compute="+p.setting("gpu",0)+" aan="+aan+" split="+p.setting("split",-1)+" clip="+p.setting("clip",0));
        reference=m==4;
        if(reference){
            if(!direct)throw new IllegalStateException("CNN needs direct I420");
            openCnn();
            Probe.log("reference=Anime4K Upscale CNN x2 S, four RGBA16F passes");
        }
        String vertex="#version 300 es\nout highp vec2 uv; void main(){uv=vec2(float((gl_VertexID<<1)&2),float(gl_VertexID&2));gl_Position=vec4(uv*2.-1.,0.,1.);}";
        String video=shader(planar?"planar.glsl":"video.glsl");
        if(reference)video=video.replace("#version 300 es","#version 300 es\n#define REFERENCE");
        decode=link(compile(GL_VERTEX_SHADER,vertex),compile(GL_FRAGMENT_SHADER,video));
        if(target==null){
        String src=shader("upsample.glsl").replace("//MODEL",m==0||reference?"#define SIMPLE":shader("model"+m+".glsl"));
        boolean pq=p.setting("pqgpu",0)==1;
        if(pq){
            if(!direct||!transform||!aan||reference||p.setting("av",0)!=1)throw new IOException("PQ path requires direct NEON YUV");
            src=src.substring(0,src.indexOf("void main()")).replace("local_size_x=16,local_size_y=4","local_size_x=8,local_size_y=8")+shader("pq.glsl");
            if(p.setting("twotap",0)==1)src=src.replace("#version 310 es","#version 310 es\n#define ESTIMATE_DERIVATIVE");
        }else if(transform){
            if(mixed){
                raw=link(compile(GL_COMPUTE_SHADER,src));glUseProgram(raw);glUniform1i(glGetUniformLocation(raw,"src"),0);
                glUniform1f(glGetUniformLocation(raw,"gain"),p.setting("gain",18)*.01f);
            }
            src=src.substring(0,src.indexOf("void main()")).replace("local_size_x=16,local_size_y=4",aan?"local_size_x=4,local_size_y=8":"local_size_x=8,local_size_y=8")+shader(aan?"aan.glsl":"dct.glsl");
        }
        if(transform&&aan&&p.setting("packed",0)==1)src=src.replace("#version 310 es","#version 310 es\n#define PACKED");
        int hybrid=p.setting("hybrid",0);
        if(hybrid>0&&!reference){
            src=src.replace("#version 310 es","#version 310 es\n#define HYBRID "+hybrid);
            Probe.log("texture blend="+hybrid);
        }
        if(direct)src=src.replace("#version 310 es","#version 310 es\n#define DIRECT");
        if(reference)src=src.replace("#version 310 es","#version 310 es\n#define REFERENCE");
        scale=link(compile(GL_COMPUTE_SHADER,src));
        glUseProgram(scale);
        if(pq)sceneMap=new SceneMap(p,scale);
        else if(transform){
            float[] scaleQ=new float[128],dct=new float[64];tables=Encoder.make(p.setting("q",87),scaleQ);
            if(tables==0)throw new IOException("no tables");
            for(int k=0;k<8;k++)for(int j=0;j<8;j++)dct[k*8+j]=(float)((k==0?Math.sqrt(.125):.5)*Math.cos((2*j+1)*k*Math.PI/16.));
            if(aan)for(int k=0;k<128;k++){
                int x=k%8,y=(k/8)%8;
                double a=x==0?1:Math.sqrt(2.)*Math.cos(x*Math.PI/16.);
                double b=y==0?1:Math.sqrt(2.)*Math.cos(y*Math.PI/16.);
                scaleQ[k]/=(float)(8*a*b);
            }
            glUniform1fv(glGetUniformLocation(scale,"Q[0]"),128,scaleQ,0);glUniform1fv(glGetUniformLocation(scale,"coef[0]"),64,dct,0);
        }
        glUniform1i(glGetUniformLocation(scale,"src"),direct?1:0);glUniform1f(glGetUniformLocation(scale,"gain"),p.setting("gain",18)*.01f);
        if(reference)glUniform1i(glGetUniformLocation(scale,"residual"),4);
        if(direct){
            glUniform1i(glGetUniformLocation(scale,"cb"),2);
            glUniform1i(glGetUniformLocation(scale,"cr"),3);
        }
        }
        glUseProgram(decode);
        if(planar){
            String[] names={"yy","cb","cr"};
            for(int k=0;k<3;k++){
                glActiveTexture(GL_TEXTURE1+k);
                glUniform1i(glGetUniformLocation(decode,names[k]),1+k);
                channels[k]=makeTex(GL_TEXTURE_2D);
                if(k!=0){
                   glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
                   glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
                }
                glTexStorage2D(GL_TEXTURE_2D,1,GL_R8,k==0?1920:960,k==0?1080:540);
            }
            glActiveTexture(GL_TEXTURE0);
        }else{
            glUniform1i(glGetUniformLocation(decode,"video"),0);stLoc=glGetUniformLocation(decode,"st");
            external=makeTex(OES);
        }
        color=makeTex(GL_TEXTURE_2D);
        glTexStorage2D(GL_TEXTURE_2D,1,pqOutput&&!planar?GL_RGB10_A2:GL_RGBA8,target!=null&&PlaybackBudget.separable(p.setting("path",0))?3840:1920,1080);
        glGenFramebuffers(1,num,0);fbo=num[0];glBindFramebuffer(GL_FRAMEBUFFER,fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,color,0);
        if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw new IllegalStateException("incomplete FBO");
        glViewport(0,0,1920,1080);glDisable(GL_DITHER);
        check("FBO");
        if(!planar){
        tex=new SurfaceTexture(external);tex.setDefaultBufferSize(1920,1080);
        tex.setOnFrameAvailableListener(t->textureReady.release(),new android.os.Handler(android.os.Looper.getMainLooper()));
        surface=new Surface(tex);
        }
        if(p.setting("clip",0)==3){
            if(!direct||!p.mode.equals("fixtures"))throw new IOException("QA input only");
            fixtures=p.openFileInput("small.yuv");
            if(fixtures.getChannel().size()!=12L*1920*1080*3/2)throw new IOException("bad QA size");
            avBuffer=ByteBuffer.allocateDirect(1920*1080*3/2);
            return;
        }
        ex=new MediaExtractor();
        if(p.setting("clip",0)==10){try(FileInputStream fs=p.openFileInput("ink.mp4")){ex.setDataSource(fs.getFD());}}
        else if(p.setting("clip",0)>=1){try(FileInputStream fs=p.openFileInput(p.setting("clip",0)==9?"film2398.mp4":p.setting("clip",0)==4?"sr709.mp4":p.setting("clip",0)==2?"dense.mp4":"active.mp4")){ex.setDataSource(fs.getFD());}}else try(AssetFileDescriptor fd=p.getAssets().openFd("scene.mp4")){ex.setDataSource(fd);}
        ex.selectTrack(0);MediaFormat fmt=ex.getTrackFormat(0);
        if(fmt.getInteger("width")!=1920||fmt.getInteger("height")!=1080)throw new IllegalArgumentException("need 1080p");
        if(p.setting("av",0)==1){
            ByteBuffer csd=ByteBuffer.allocateDirect(131072);
            for(int k=0;k<2;k++)if(fmt.containsKey("csd-"+k))csd.put(fmt.getByteBuffer("csd-"+k).duplicate());
            int threads=p.setting("threads",2);
            avc=Encoder.avcOpen(csd,csd.position(),threads);
            if(avc==0)throw new IOException("no H.264 NEON");
            avBuffer=ByteBuffer.allocateDirect(Encoder.CAP);
            for(int k=0;k<3;k++)spare.add(k);
            reader=new Thread(this::decodeAvc,"AVC-reader");reader.start();
            Probe.log("source=avcodec NEON 1920x1080 frame threads="+threads);
            return;
        }
        input=p.setting("sw",0)==1?MediaCodec.createByCodecName("c2.android.avc.decoder"):MediaCodec.createDecoderByType(fmt.getString("mime"));
        if(p.setting("adaptive",0)==1&&!input.getCodecInfo().isHardwareAccelerated())throw new IOException("expected hardware AVC");
        Probe.log("source="+input.getName()+" 1920x1080 fps="+fmt.getInteger("frame-rate"));
        fmt.setInteger(MediaFormat.KEY_PRIORITY,p.setting("pri",0));
        if(planar)fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        input.configure(fmt,surface,null,0);input.start();
    }
    final android.util.SparseIntArray sizes=new android.util.SparseIntArray();
    int allocate(boolean wide){
        int bytes=sceneMap!=null?2*Encoder.YUV:wide?this.bytes:Encoder.YUV;
        int[] a={0};glGenBuffers(1,a,0);glBindBuffer(B,a[0]);if(p.setting("external",0)==1){
            long b=Encoder.storage(bytes);if(b==0)throw new IllegalStateException("AHB allocation");storage.put(a[0],b);
        }else glBufferData(B,bytes,null,GL_STREAM_READ);
        sizes.put(a[0],bytes);check("alloc");return a[0];
    }
    void upload(int j)throws Exception{
        try(Image im=input.getOutputImage(j)){
            if(im==null||im.getFormat()!=android.graphics.ImageFormat.YUV_420_888)throw new IOException("no YUV420 image");
            Image.Plane[] planes=im.getPlanes();
            android.graphics.Rect box=im.getCropRect();
            if(box.width()!=1920||box.height()!=1080)throw new IOException("crop "+box.toShortString());
            for(int k=0;k<3;k++){
                int down=k==0?1:2;
                Image.Plane ch=planes[k];ByteBuffer buf=ch.getBuffer();
                if(ch.getPixelStride()!=1)throw new IOException("need I420, stride "+ch.getPixelStride());
                int row=ch.getRowStride(),w=1920/down,h=1080/down;
                buf.position(buf.position()+row*(box.top/down)+box.left/down);
                if(buf.remaining()<(h-1)*row+w)throw new IOException("plane too small");
                glActiveTexture(GL_TEXTURE1+k);
                glPixelStorei(GL_UNPACK_ROW_LENGTH,row);
                glTexSubImage2D(GL_TEXTURE_2D,0,0,0,w,h,GL_RED,GL_UNSIGNED_BYTE,buf);
            }
            glPixelStorei(GL_UNPACK_ROW_LENGTH,0);
            glActiveTexture(GL_TEXTURE0);check("upload");
        }finally{input.releaseOutputBuffer(j,false);}
    }
    void next()throws Exception{
        long t=System.nanoTime();
        if(fixtures!=null){
            if(received%12==0)fixtures.getChannel().position(0);
            avBuffer.clear();
            while(avBuffer.hasRemaining())if(fixtures.getChannel().read(avBuffer)<0)throw new IOException("short sample");
            avBuffer.flip();
            for(int k=0;k<3;k++){
                int w=k==0?1920:960,h=k==0?1080:540;
                glActiveTexture(GL_TEXTURE1+k);
                glTexSubImage2D(GL_TEXTURE_2D,0,0,0,w,h,GL_RED,GL_UNSIGNED_BYTE,avBuffer);
                avBuffer.position(avBuffer.position()+w*h);
            }
            glActiveTexture(GL_TEXTURE0);check("upload test frames");
            frameStamp=1000000L+p.us(received);
            received++;return;
        }
        if(avc!=0){
            while(!p.stop){
                if(failure!=null)throw new IOException("reading AVC",failure);
                Integer slot=ready.poll(50,TimeUnit.MILLISECONDS);
                if(slot==null){
                    if(System.nanoTime()-t>3000000000L)throw new IOException("AVC timeout");
                    continue;
                }
                if(sceneMap!=null)sceneMap.sample(avc,slot,received);
                frameStamp=Encoder.avcUpload(avc,slot);
                spare.add(slot);
                if(frameStamp<=0)throw new IOException("AVC upload "+frameStamp);
                check("NEON upload");received++;waitNs+=System.nanoTime()-t;return;
            }
            return;
        }
        while(!p.stop){
            for(int count=0;count<4&&submitted-received<16;count++){
                int i=input.dequeueInputBuffer(0);if(i<0)break;
                if(ex.getSampleTime()<0){
                        long frames=submitted-cycle;
                        ex.seekTo(0,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);cycle=submitted;
                        Probe.log("video loopFrames="+frames+" nextFrame="+cycle+" startUs="+ex.getSampleTime());
                        if((p.setting("clip",0)==10&&frames!=48)||(p.setting("clip",0)==4&&frames!=10752)||(p.setting("clip",0)==9&&frames!=1024))throw new IOException("wrong frame count");
                    }
                ByteBuffer b=input.getInputBuffer(i);b.clear();int size=ex.readSampleData(b,0);
                if(size<0)throw new IOException("AVC sample");
                long index=cycle+(ex.getSampleTime()*p.fps+p.timeDen*500L)/(p.timeDen*1000L);
                input.queueInputBuffer(i,0,size,1000000L+p.us(index),(ex.getSampleFlags()&1)!=0?MediaCodec.BUFFER_FLAG_KEY_FRAME:0);
                submitted++;ex.advance();
            }
            int j=input.dequeueOutputBuffer(info,2000);
            if(j==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED)Probe.log("source format "+input.getOutputFormat().getInteger("width")+"x"+input.getOutputFormat().getInteger("height"));
            if(j>=0){
                frameStamp=info.presentationTimeUs;
                if(planar){upload(j);received++;waitNs+=System.nanoTime()-t;return;}
                input.releaseOutputBuffer(j,true);
                if(!textureReady.tryAcquire(2,TimeUnit.SECONDS))throw new IOException("texture timeout");
                tex.updateTexImage();tex.getTransformMatrix(st);
                if(received==0)Probe.log("matrix "+java.util.Arrays.toString(st)+" pts="+frameStamp);
                if(p.setting("align",1)==1) {
                    if(Math.abs(Math.abs(st[5])-1078f/1088)<.0001f){
                        float delta=Math.copySign(1f/1088,st[5]);st[13]-=delta;st[5]+=2f*delta;
                    }
                    if(Math.abs(Math.abs(st[0])-1918f/1920)<.0001f){
                        float delta=Math.copySign(1f/1920,st[0]);st[12]-=delta;st[0]+=2f*delta;
                    }
                }
                received++;waitNs+=System.nanoTime()-t;return;
            }
            if(System.nanoTime()-t>3000000000L)throw new IOException("AVC no output "+submitted+" "+received);
        }
    }
    void dispatch(int name,boolean doDct){
        long t=System.nanoTime();
        if(reference)predict();
        if(!direct){
        glUseProgram(decode);
        if(!planar){glUniformMatrix4fv(stLoc,1,false,st,0);glBindTexture(OES,external);}
        glDrawArrays(GL_TRIANGLES,0,3);
        }
        glUseProgram(doDct?scale:(mixed?raw:scale));glBindTexture(GL_TEXTURE_2D,color);
        glBindBufferBase(B,0,name);
        if(doDct&&p.setting("packed",0)==1)glBindBufferBase(B,1,name);
        if(doDct)glDispatchCompute(aan?120:240,135,1);else glDispatchCompute(30,270,1);
        glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
        if(storage.get(name)!=0)fences.put(name,glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0));
        glFlush();check("dispatch");
        dispatchNs+=System.nanoTime()-t;
    }
    ByteBuffer read(int name){
        int bytes=sizes.get(name);
        long t=System.nanoTime();glBindBuffer(B,name);ByteBuffer b;
        if(storage.get(name)!=0){
            long sync=fences.get(name);int r=glClientWaitSync(sync,0,2000000000L);
            if(r!=GL_ALREADY_SIGNALED&&r!=GL_CONDITION_SATISFIED)throw new IllegalStateException("sync="+r);
            glDeleteSync(sync);fences.delete(name);
            b=Encoder.lock(storage.get(name),bytes);if(b!=null)locked.put(name,true);
        }else b=(ByteBuffer)glMapBufferRange(B,0,bytes,GL_MAP_READ_BIT);
        check("read");
        if(b==null||!b.isDirect()||b.capacity()!=bytes)throw new IllegalStateException("map "+b);
        mapNs+=System.nanoTime()-t;return b;
    }
    void release(int name){if(storage.get(name)!=0){Encoder.unlock(storage.get(name));locked.delete(name);return;}glBindBuffer(B,name);if(!glUnmapBuffer(B))throw new IllegalStateException("unmap failed");}
    void stats(){Probe.log("source="+received+" meanMs AVC="+Encoder.div(waitNs,received*1000000L)+" submit="+Encoder.div(dispatchNs,received*1000000L)+" map="+Encoder.div(mapNs,received*1000000L));}
    public void close(){
        if(fixtures!=null)try{fixtures.close();}catch(IOException ignored){}
        if(reader!=null){
            closing=true;reader.interrupt();
            boolean interrupted=false;
            while(reader.isAlive())try{reader.join();}catch(InterruptedException e){interrupted=true;}
            if(interrupted)Thread.currentThread().interrupt();
        }
        if(sceneMap!=null)sceneMap.close();
        if(avc!=0)Encoder.avcClose(avc);
        if(tables!=0)Encoder.drop(tables);
        if(input!=null)input.release();if(ex!=null)ex.release();if(surface!=null)surface.release();if(tex!=null)tex.release();
        if(display!=null&&display!=EGL_NO_DISPLAY){
           if(storage.size()>0)glFinish();
           for(int i=0;i<storage.size();i++){
               int key=storage.keyAt(i);long handle=storage.valueAt(i);
               if(locked.get(key))Encoder.unlock(handle);if(fences.get(key)!=0)glDeleteSync(fences.get(key));
               glDeleteBuffers(1,new int[]{key},0);Encoder.freeBuffer(handle);
           }
           eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
           if(stub!=null)eglDestroySurface(display,stub);
           if(ctx!=null)eglDestroyContext(display,ctx);eglTerminate(display);eglReleaseThread();
        }
    }
}
