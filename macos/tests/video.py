"""Exercise the exact Media3 framing, with reordered H.264 and a non-zero timeline."""
import io, json, struct, subprocess, sys, tempfile
from pathlib import Path

def fixture(folder, den, frames=96):
    def run(*cmd):
        return subprocess.check_output(cmd, cwd=folder)
    run('ffmpeg','-loglevel','error','-y','-f','lavfi','-i',f'testsrc2=size=1920x1080:rate=24000/{den}',
        '-frames:v',str(frames),'-c:v','libx264','-preset','veryfast','-bf','3','-g','48',
        '-color_primaries','bt709','-color_trc','bt709','-colorspace','bt709','-color_range','tv',
        '-x264-params','repeat-headers=1','src.mp4')
    packets = json.loads(run('ffprobe','-loglevel','error','-show_packets','-of','json','src.mp4'))['packets']
    data = (Path(folder)/'src.mp4').read_bytes()
    output, config, times = bytearray(), bytearray(), []
    for i, packet in enumerate(packets):
        pos = int(packet['pos'])
        end = pos + int(packet['size'])
        au = bytearray()
        while pos < end:
            length, = struct.unpack_from('>I', data, pos)
            pos += 4
            nal = data[pos:pos+length]
            if i == 0 and nal[0]&31 in (7,8): config += b'\0\0\0\1' + nal
            au += b'\0\0\0\1' + nal
            pos += length
        t = round(float(packet['pts_time'])*1e6) + 9123456
        times.append(t)
        output += struct.pack('>qI',t,len(au)) + au
    assert config and times != sorted(times)
    return struct.pack('>II',den,len(config))+config+output+bytes(12),sorted(times)

def verify(folder, encoded, times):
    stream=io.BytesIO(encoded)
    size,=struct.unpack('>I',stream.read(4))
    assert 0<size<=65536 and stream.read(size).startswith(b'\0\0\0\1\x40')
    target=Path(folder)/'out.hevc'
    with target.open('wb') as f:
        for i,t in enumerate(times):
            pts,key,size=struct.unpack('>qII',stream.read(16))
            assert pts == t and size>0 and (key==1 or i>0), (i,pts,t,size)
            f.write(stream.read(size))
        assert stream.read()==bytes(16)
    info=json.loads(subprocess.check_output(['ffprobe','-loglevel','error','-count_frames','-show_streams',
        '-of','json',target]))['streams'][0]
    assert (info['width'],info['height'],info['profile'],info['color_primaries'],info['color_transfer'],
            info['color_space'],int(info['nb_read_frames']))==(3840,2160,'Main 10','bt2020','smpte2084','bt2020nc',len(times)),info
    print('4K PQ Main10, timestamps and decoded frames OK:',len(times))

if __name__ == '__main__':
    bundle=Path(sys.argv[1]).resolve()/'Contents'
    with tempfile.TemporaryDirectory() as folder:
        for den in [1000,1001]:
            source,times=fixture(folder,den)
            encoded=subprocess.check_output([bundle/'MacOS/RenderPQ','--tv'],input=source,cwd=bundle/'Resources')
            verify(folder,encoded,times)
