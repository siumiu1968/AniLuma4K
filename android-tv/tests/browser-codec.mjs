// Import on a secure test page. No network requests, storage or personal media.
export async function probeVideo(nFrames=48){
    if(!Number.isInteger(nFrames)||nFrames<1||nFrames>48)throw new RangeError();
    const caps={secure:globalThis.isSecureContext,webgpu:!!navigator.gpu,webcodecs:!!globalThis.VideoEncoder};
    if(!caps.webcodecs)return caps;
    const profiles=['hvc1.1.6.L150.B0','hvc1.2.4.L150.B0','hvc1.2.4.L153.B0','hvc1.2.4.L153.90','hev1.2.4.L153.90','hvc1.2.4.L153','avc1.640033'];
    const base={width:3840,height:2160,framerate:24,bitrate:22000000,latencyMode:'realtime'};
    const n=base.width*base.height;
    const bytes=new Uint8Array(n*3/2).fill(128);
    const ten=new Uint16Array(n*3/2).fill(512);
    async function encode(config,format){
        const result={packets:0};
        let session,timer;
        try{
            session=new VideoEncoder({error:e=>{result.error=e.name;},output(chunk,meta){
                if(!result.packets)result.firstKey=chunk.type==='key';
                const d=meta.decoderConfig;
                if(d&&/^(hvc1|hev1)/.test(d.codec)){
                    const record=new Uint8Array(d.description);
                    // Check the HEVC configuration record even if the API echoes the requested profile.
                    if(record.length>=23&&record[0]===1){
                        result.hvcC={profile:record[1]&31,lumaBits:8+(record[17]&7),chromaBits:8+(record[18]&7)};
                    }
                }
                result.packets++;
            }});
            session.configure(config);
            const timeout=new Promise((_,reject)=>{timer=setTimeout(()=>reject(new Error('timeout')),4500);});
            for(let i=0;i<nFrames;i++){
                const buf=format==='I420'?bytes:ten;
                buf.fill(format==='I420'?40+i*3:161+i*12,0,n);
                const frame=new VideoFrame(buf,{format,codedWidth:base.width,codedHeight:base.height,timestamp:Math.round(i*1e6/24)});
                try{session.encode(frame,{keyFrame:i%24===0});}finally{frame.close();}
                if(i%8===7||i+1===nFrames)await Promise.race([session.flush(),timeout]);
            }
        }catch(e){result.error=e.message==='timeout'?'timeout':e.name;}
        finally{
            clearTimeout(timer);
            if(session&&session.state!=='closed')session.close();
        }
        return result;
    }
    caps.profiles=[];
    for(const codec of profiles){
        const row={codec};
        for(const hardwareAcceleration of ['prefer-hardware','no-preference']){
            const cfg={...base,codec,hardwareAcceleration};
            try{
                const supported=(await VideoEncoder.isConfigSupported(cfg)).supported;
                row[hardwareAcceleration]=supported;
                if(supported&&!row.I420){
                    row.I420=await encode(cfg,'I420');
                    if(/^(hvc1|hev1)\.2/.test(codec))row.I420P10=await encode(cfg,'I420P10');
                }
            }catch(e){row[hardwareAcceleration]=e.name;}
        }
        caps.profiles.push(row);
    }
    return caps;
}
