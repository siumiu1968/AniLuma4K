package org.aulama.lab.hdrprobe;

import java.nio.*;
import java.util.concurrent.*;
import java.io.IOException;
import static android.opengl.GLES31.*;
final class SceneMap implements AutoCloseable {
    final int side,period;
    final ByteBuffer pixels,wts;
    final ByteBuffer current,stage;
    final ExecutorService queue=Executors.newSingleThreadExecutor();
    int updates,submitted;
    long totalMs,maxMs;
    private Future<Long> job;
    SceneMap(Probe p,int program)throws Exception{
        side=p.setting("cube",17)==33?33:17;
        period=Math.max(12,Math.min(240,p.setting("period",48)));
        pixels=ByteBuffer.allocateDirect(ColorCases.W*ColorCases.H*4);
        wts=ColorCases.weights(p);
        current=ByteBuffer.allocateDirect(side*side*side*16).order(ByteOrder.nativeOrder());
        stage=ByteBuffer.allocateDirect(current.capacity()).order(ByteOrder.nativeOrder());
        glActiveTexture(GL_TEXTURE5);
        int[] tex=new int[1];glGenTextures(1,tex,0);glBindTexture(GL_TEXTURE_3D,tex[0]);
        glTexStorage3D(GL_TEXTURE_3D,1,GL_RGBA16F,side,side,side);
        glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
        glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
        glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_WRAP_R,GL_CLAMP_TO_EDGE);
        glActiveTexture(GL_TEXTURE0);
        glUniform1i(glGetUniformLocation(program,"scene"),5);
        glUniform1f(glGetUniformLocation(program,"cubeSide"),side);
        Upscale.check("scene allocation");
    }
    void sample(long handle,int slot,int seq)throws Exception{
        boolean submit=job==null && (seq==0||seq%period==0);
        if(submit){
            int value=Encoder.sceneSample(handle,slot,pixels);
            if(value!=0)throw new IOException("scene estimate "+value);
        }
        update(submit);
    }
    private int thumbnail,matrix,buffer,pack;
    private long pending;
    void enableExternal(Upscale g)throws Exception{
        thumbnail=WindowTrial.make(g,"#define OES\n#define SCENE_SAMPLE\n");
        matrix=glGetUniformLocation(thumbnail,"st");
        glActiveTexture(GL_TEXTURE4);
        int id=Upscale.makeTex(GL_TEXTURE_2D);
        glTexStorage2D(GL_TEXTURE_2D,1,GL_RGBA8,ColorCases.W,ColorCases.H);
        glActiveTexture(GL_TEXTURE0);
        int[] ids=new int[1];
        glGenFramebuffers(1,ids,0);buffer=ids[0];
        glBindFramebuffer(GL_FRAMEBUFFER,buffer);
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,id,0);
        if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)
            throw new IOException("thumbnail target");
        glGenBuffers(1,ids,0);pack=ids[0];
        glBindBuffer(GL_PIXEL_PACK_BUFFER,pack);
        glBufferData(GL_PIXEL_PACK_BUFFER,pixels.capacity(),null,GL_STREAM_READ);
        glBindBuffer(GL_PIXEL_PACK_BUFFER,0);
        Upscale.check("scene thumbnail");
    }
    // Sample at the LUT update rate. After startup the GPU writes 28 KiB
    // into a PBO and the CPU picks it up only when its fence has signalled.
    void sampleExternal(Upscale g,int seq)throws Exception{
        boolean submit=false;
        if(pending!=0){
            int ready=glClientWaitSync(pending,0,0);
            if(ready==GL_WAIT_FAILED)throw new IOException("scene fence");
            if(ready==GL_TIMEOUT_EXPIRED)return;
            glDeleteSync(pending);pending=0;
            glBindBuffer(GL_PIXEL_PACK_BUFFER,pack);
            ByteBuffer bytes=(ByteBuffer)glMapBufferRange(GL_PIXEL_PACK_BUFFER,0,pixels.capacity(),GL_MAP_READ_BIT);
            if(bytes==null)throw new IOException("scene mapping");
            pixels.clear();pixels.put(bytes);pixels.flip();
            if(!glUnmapBuffer(GL_PIXEL_PACK_BUFFER))throw new IOException("scene buffer lost");
            glBindBuffer(GL_PIXEL_PACK_BUFFER,0);
            submit=true;
        }else if(job==null && seq%period==0){
            glBindFramebuffer(GL_FRAMEBUFFER,buffer);
            glViewport(0,0,ColorCases.W,ColorCases.H);
            glUseProgram(thumbnail);
            glUniformMatrix4fv(matrix,1,false,g.st,0);
            glClear(GL_COLOR_BUFFER_BIT);
            glDrawArrays(GL_TRIANGLES,0,3);
            if(seq==0){
                pixels.clear();
                glReadPixels(0,0,ColorCases.W,ColorCases.H,GL_RGBA,GL_UNSIGNED_BYTE,pixels);
                submit=true;
            }else{
                glBindBuffer(GL_PIXEL_PACK_BUFFER,pack);
                glReadPixels(0,0,ColorCases.W,ColorCases.H,GL_RGBA,GL_UNSIGNED_BYTE,0);
                pending=glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0);
                glBindBuffer(GL_PIXEL_PACK_BUFFER,0);
                if(pending==0)throw new IOException("scene fence missing");
            }
            Upscale.check("sample external");
        }
        update(submit);
    }
    private void update(boolean submit)throws Exception{
        if(submit){
            submitted++;
            job=queue.submit(()->{
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT+3);
                long started=System.nanoTime();
                int r=Encoder.sceneLut(wts,pixels,stage,2,side);
                if(r!=0)throw new IOException("scene cube "+r);
                if(updates>0)Encoder.temporal(current,stage,side);
                return (System.nanoTime()-started)/1000000L;
            });
        }
        if(job!=null&&(updates==0||job.isDone())){
            long ms=job.get(2800,TimeUnit.MILLISECONDS);job=null;
            totalMs+=ms;maxMs=Math.max(maxMs,ms);
            stage.clear();current.clear();current.put(stage);current.flip();
            glActiveTexture(GL_TEXTURE5);
            glTexSubImage3D(GL_TEXTURE_3D,0,0,0,0,side,side,side,GL_RGBA,GL_FLOAT,current);
            glActiveTexture(GL_TEXTURE0);
            Upscale.check("scene upload");
            if(updates++==0)Probe.log("AGCM firstMs="+ms+" side="+side+" period="+period);
        }
    }
    // Optional calibration. The first video frame fully replaces this
    // pattern before swap. Never call this from a timed playback run.
    void checkWindow(Upscale g)throws Exception{
        if(updates==0)throw new IOException("no scene cube");
        int program=WindowTrial.make(g,"#define HDR\n#define PQ_CHECK\n");
        glUseProgram(program);
        glUniform1i(glGetUniformLocation(program,"scene"),5);
        glUniform1f(glGetUniformLocation(program,"cubeSide"),side);
        glBindFramebuffer(GL_FRAMEBUFFER,0);
        glViewport(0,0,side*side,side);
        glDrawArrays(GL_TRIANGLES,0,3);
        int size=side*side*side;
        ByteBuffer data=ByteBuffer.allocateDirect(size*4).order(ByteOrder.nativeOrder());
        glReadPixels(0,0,side*side,side,GL_RGBA,GL_UNSIGNED_INT_2_10_10_10_REV,data);
        Upscale.check("PQ window readback");
        glDeleteProgram(program);
        FloatBuffer expected=current.asFloatBuffer();
        boolean[] codes=new boolean[1024];
        int levels=0,worst=0,count=0;
        long sum=0;
        for(int i=0;i<size;i++){
            int value=data.getInt(i*4);
            for(int c=0;c<3;c++){
                int code=(value>>>(10*c))&1023;
                int goal=Math.round(1023*Math.max(0f,Math.min(1f,expected.get(i*4+c))));
                int error=Math.abs(code-goal);
                if(!codes[code]){codes[code]=true;levels++;}
                sum+=error;worst=Math.max(worst,error);count++;
            }
        }
        Probe.log("pqCheck values="+count+" levels="+levels+" meanCodeError="+Encoder.div(sum,count)+" maxCodeError="+worst);
        if(worst>3)throw new IOException("PQ color mismatch");
    }
    public void close(){
        if(pending!=0)glDeleteSync(pending);
        queue.shutdown();
        try{queue.awaitTermination(5,TimeUnit.SECONDS);}catch(InterruptedException ignored){Thread.currentThread().interrupt();}
        Probe.log("AGCM scheduled="+submitted+" applied="+updates+" averageMs="+Encoder.div(totalMs,updates)+" peakMs="+maxMs);
    }
}
