"""Check 4K Main10 SDR fragment boundaries and seeks on a Mac loopback URL.
This uses the fractional frame-rate fixture and never listens on a LAN interface.
"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import json, math, re, ssl, subprocess as sp, tempfile, threading
from segments import package, inspect, check, root

den, length = 1001, 42

def seek(folder, chain):
    paths = []
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            if not re.fullmatch(r'/(test\.m3u8|init\.mp4|part[0-9]+\.m4s)', self.path):
                return self.send_error(404)
            file = folder / self.path[1:]
            if not file.is_file():
                return self.send_error(404)
            paths.append(self.path)
            self.send_response(200)
            self.send_header('Content-Type', 'application/vnd.apple.mpegurl' if file.suffix == '.m3u8' else 'video/mp4')
            self.send_header('Content-Length', str(file.stat().st_size))
            self.end_headers()
            try:
                self.wfile.write(file.read_bytes())
            except OSError:
                pass  # FFmpeg cancels reads from adjacent segments after the target.

    cert, key = chain/'trial.crt', chain/'trial.key'
    sp.run(['openssl', 'req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1',
            '-nodes', '-days', '1', '-keyout', key, '-out', cert,
            '-subj', '/CN=localhost', '-addext', 'subjectAltName=IP:127.0.0.1,DNS:localhost'],
           check=True, stderr=sp.DEVNULL)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(cert,key)
    result = []
    with ThreadingHTTPServer(('127.0.0.1',0), Handler) as server:
        server.socket = ctx.wrap_socket(server.socket, server_side=True)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            url = f'https://127.0.0.1:{server.server_port}/test.m3u8'
            for point in (0.098,32.123,1.35,41.86,15.4,31.97):
                paths.clear()
                args = ['ffmpeg','-nostdin','-hide_banner','-ss',str(point),'-copyts',
                        '-tls_verify','1','-ca_file',str(cert),'-i',url,'-map','0:v:0','-an',
                        '-frames:v','1','-vf','showinfo','-f','null','-']
                proc = sp.run(args, capture_output=True, text=True, timeout=15)
                if proc.returncode:
                    raise RuntimeError(proc.stderr[-500:])
                match = re.search(r'n:\s*0 pts:\s*\d+ pts_time:(\S+)',proc.stderr)
                frame = math.ceil(point * 24000 / den)
                check(f'/part{frame//24}.m4s' in paths, 'expected segment not requested')
                check(match and abs(float(match[1])-frame*den/24000)<1e-5,'first frame at or after seek')
                result.append(dict(requested_s=point, first_frame=frame, pts_s=float(match[1])))
        finally:
            server.shutdown()
            thread.join()
    return result

if __name__=='__main__':
    with tempfile.TemporaryDirectory(dir=root/'deps') as tmp:
        folder = Path(tmp)
        with (folder/'test.hevc').open('wb') as f:
            sp.run(['deps/RenderPQ',str(24*length),'1','40','0','0','sdr-quality',str(den)],
                   stdout=f,cwd=root,check=True)
        media = package(folder,den,length)
        report = dict(method='42 prerecorded fMP4 segments, SDR 4K HEVC Main10 and AAC. FFmpeg seeks over loopback HTTPS on macOS. Tests decoded video timestamps, not live render latency, LAN streaming, Android playback or speakers.',
                      timing=inspect(media,den,length,True), seeks=seek(media,folder))
    (root/'tests/assist-seek.json').write_text(json.dumps(report,indent=2)+'\n')
    print(report)
