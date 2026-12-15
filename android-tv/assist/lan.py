"""Single peer, finite test of 4K Main10 over a local TLS socket on macOS.

ADB transfers only the test configuration, ephemeral public keys and diagnostics.
The receiver never lights up its display or plays sound. No listening service is
left behind. This harness does not implement consumer device pairing.
"""
from pathlib import Path
import ipaddress,json,os,re,secrets,socket,ssl,struct,subprocess as sp,sys,tempfile,time

os.chdir(Path(__file__).resolve().parent.parent)
def run(*args,data=None):
    return sp.run(args,input=data,stdout=sp.PIPE,stderr=sp.PIPE,check=True).stdout

def local_pair(serial):
    target=ipaddress.IPv4Address(serial.split(':',1)[0])
    route=run('route','-n','get',str(target)).decode()
    m=re.search(r'interface:\s*(en\d+)\s',route)
    if not m or 'GATEWAY' in route:raise ValueError('A directly connected LAN route is required')
    nic=m[1]
    source=ipaddress.IPv4Address(run('ipconfig','getifaddr',nic).decode().strip())
    mask=run('ipconfig','getoption',nic,'subnet_mask').decode().strip()
    subnet=ipaddress.IPv4Network((str(source),mask),strict=False)
    ranges=[ipaddress.IPv4Network(s) for s in ('10.0.0.0/8','172.16.0.0/12','192.168.0.0/16')]
    if target==source or target not in subnet or not any(subnet.subnet_of(x) for x in ranges):
        raise ValueError('Same private subnet required')
    return source,target

def exact(conn,n):
    b=bytearray()
    while len(b)<n:
        part=conn.recv(n-len(b))
        if not part:raise EOFError('short response')
        b+=part
    return bytes(b)

def authenticate(conn,tv,folder):
    challenge=secrets.token_bytes(32)
    conn.sendall(challenge)
    n=struct.unpack('!H',exact(conn,2))[0]
    if n<64 or n>80:raise ValueError('invalid signature')
    proof=exact(conn,n)
    peer_key=run(*tv,'exec-out','run-as','org.aulama.lab.hdrprobe','cat','files/trial-pub.der')
    pub=folder/'receiver.pub';sig=folder/'proof'
    sig.write_bytes(proof)
    pub.write_bytes(run('openssl','pkey','-pubin','-inform','DER',data=peer_key))
    run('openssl','dgst','-sha256','-verify',str(pub),'-signature',str(sig),data=challenge)
    conn.sendall(b'\x01')

def send(conn,name,seconds,mbps,mode,den):
    started=time.monotonic()
    sizes={}
    total=0
    log=Path('tests',name+'-sender.log')
    frames=(seconds*24000+den//2)//den
    args=['deps/RenderPQ',str(frames),'1',str(mbps),'1','0',mode,str(den)]
    with log.open('xb') as err,sp.Popen(args,stdout=sp.PIPE,stderr=err) as sender:
        try:
            while True:
                data=sender.stdout.read1(65536)
                if not data:break
                conn.sendall(data)
                bucket=int(time.monotonic()-started)
                sizes[bucket]=sizes.get(bucket,0)+len(data)
                total+=len(data)
            if sender.wait(timeout=12)!=0:raise RuntimeError('Mac encoder failed')
        finally:
            if sender.poll() is None:sender.kill()
    text=log.read_text()
    if f'sent={frames} AAC packets={frames*2*den//1024}\n' not in text or 'encoder hardware=1' not in text:
        raise RuntimeError('incomplete sender')
    return dict(mode=mode,protocol=conn.version(),frames=frames,clock_den=den,requested_mbps=mbps,seconds=seconds,
        sent_seconds=round(time.monotonic()-started,3),bytes=total,mean_mbps=round(total*8e-6/seconds,3),
        peak_send_mbps_1s=round(max(sizes.values())*8e-6,3),gpu_ms=float(re.search(r'gpuMS=([\d.]+)',text)[1]))

def main(name,seconds,mbps,mode='light',time_den='1000'):
    if mode not in ('light','quality','sdr-quality'):raise ValueError('model')
    den=int(time_den)
    if den not in (1000,1001):raise ValueError('clock')
    if not re.fullmatch('[a-z][a-z0-9_]+',name) or not (6<=seconds<=4000 and 5<=mbps<=60):raise ValueError('run settings')
    if any(Path('tests',name+s).exists() for s in ('.log','.args','-sender.log','-lan.json')):raise FileExistsError('use a fresh name')
    if not Path('deps/RenderPQ').is_file():raise FileNotFoundError('run bash assist/compile.sh')
    source,out=('film2398','film2398') if den==1001 else ('episodeclock','assist')
    audio=Path('deps',out+'.aac')
    src=Path('deps',source+'.m4a')
    if not audio.exists() or src.stat().st_mtime>audio.stat().st_mtime:
        run('ffmpeg','-nostdin','-y','-v','error','-i',str(src),'-c:a','copy','-map','0:a:0','-f','adts',str(audio))
    serial=os.environ['ANDROID_SERIAL']
    tv=['adb','-s',serial]
    host,receiver=local_pair(serial)
    with tempfile.TemporaryDirectory(prefix='aniluma-') as tmp, socket.socket(socket.AF_INET,socket.SOCK_STREAM) as server:
        folder=Path(tmp);cert=folder/'sender.crt';key=folder/'sender.key'
        run('openssl','req','-x509','-newkey','ec','-pkeyopt','ec_paramgen_curve:prime256v1','-nodes','-days','1',
            '-keyout',str(key),'-out',str(cert),'-subj','/CN=Local Media Trial','-addext',f'subjectAltName=IP:{host}')
        context=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.minimum_version=ssl.TLSVersion.TLSv1_3
        context.load_cert_chain(cert,key)
        server.bind((str(host),0));server.listen(1);server.settimeout(15)
        config=host.packed+struct.pack('!H',server.getsockname()[1])+ssl.PEM_cert_to_DER_cert(cert.read_text())
        run(*tv,'shell','-T','run-as org.aulama.lab.hdrprobe tee files/sender.bin >/dev/null',data=config)
        watcher=sp.Popen(['bash','silent.sh',name,str(seconds),'lan=1','clip=9' if den==1001 else 'clip=4'],stdout=sp.PIPE,stderr=sp.STDOUT)
        try:
            with server.accept()[0] as sock:
                server.close()
                sock.settimeout(8)
                if sock.getpeername()[0]!=str(receiver):raise PermissionError('unexpected peer')
                with context.wrap_socket(sock,server_side=True) as conn:
                    authenticate(conn,tv,folder)
                    print('Ephemeral receiver proof and TLS verified',flush=True)
                    info=send(conn,name,seconds,mbps,mode,den)
                    conn.settimeout(15)
                    if conn.recv(1):raise RuntimeError('unexpected response')
        finally:
            try:out=watcher.communicate(timeout=18)[0]
            except sp.TimeoutExpired:
                watcher.terminate();out=watcher.communicate(timeout=4)[0]
            run(*tv,'shell','run-as org.aulama.lab.hdrprobe rm -f files/sender.bin files/trial-pub.der')
            if watcher.returncode!=0:print('receiver exited',watcher.returncode,flush=True)
        if watcher.returncode!=0:raise RuntimeError('receiver did not validate playback')
        Path('tests',name+'-lan.json').write_text(json.dumps(info,indent=2)+'\n')
        print(info)

if __name__=='__main__':
    if len(sys.argv) not in (4,5,6):raise SystemExit('usage: python3 assist/lan.py runname seconds mbps [light|quality|sdr-quality] [1000|1001]')
    main(sys.argv[1],int(sys.argv[2]),int(sys.argv[3]),*sys.argv[4:])
