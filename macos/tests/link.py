"""Loopback only. No Aulama session, Bonjour, device or display required."""
import hmac, hashlib, os, socket, ssl, subprocess, sys, tempfile, select
from pathlib import Path
from video import fixture, verify

def digest(data):
    return hashlib.sha256(data).digest()

def line():
    assert select.select([server.stdout],[],[],10)[0], 'server timeout'
    result = server.stdout.readline().strip()
    assert result
    return result

def connect():
    ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.minimum_version=ssl.TLSVersion.TLSv1_3
    ctx.check_hostname=False
    ctx.verify_mode=ssl.CERT_NONE
    sock=ctx.wrap_socket(socket.create_connection(('127.0.0.1',int(port)),timeout=8))
    fingerprint=digest(sock.getpeercert(True))
    assert name == 'AniLuma4K-'+fingerprint.hex()[:48]
    return sock,fingerprint

def identity(folder, name):
    key=Path(folder)/name
    subprocess.run(['openssl','ecparam','-name','prime256v1','-genkey','-noout','-out',key],check=True)
    public=subprocess.check_output(['openssl','pkey','-in',key,'-pubout','-outform','der'])
    return key,public

def authenticate(sock,fp,tv,op,correct=True,invalid=False):
    reader=sock.makefile('rb',buffering=0)
    client=os.urandom(32)
    sock.sendall(bytes([op])+client)
    nonce=reader.read(32)
    challenge=digest(bytes([op])+fp+nonce+client)
    secret=challenge.hex().encode() if correct else os.urandom(64)
    sock.sendall(hmac.digest(secret,bytes([1])+challenge,'sha256'))
    proof=reader.read(32)
    if not correct:
        assert not proof
        return reader,None,None
    assert proof==hmac.digest(secret,bytes([2])+challenge,'sha256')
    key,public=tv
    message=os.urandom(32) if invalid else challenge
    signature=subprocess.check_output(['openssl','dgst','-sha256','-sign',key],input=message)
    sock.sendall(public+bytes([len(signature)])+signature)
    return reader, secret, challenge+public

def pair(tv,mode,correct=True):
    sock,fp=connect()
    with sock:
        auto=mode in ('unknown','known')
        reader,secret,binding=authenticate(sock,fp,tv,4 if auto else 3,correct,mode=='invalid')
        if not correct: return
        if mode in ('invalid','unknown'):
            assert not reader.read(1)
            return
        if not auto:
            assert reader.read(1)==bytes([1])
            for attempt in (3,2,1):
                assert line()=='pin '+str(attempt)
                if mode=='cancel': return
                ok=mode=='first' and attempt==2
                code='014289' if ok else '014288'
                print(code,file=server.stdin,flush=True)
                assert reader.read(32)==hmac.digest(secret,bytes([3])+binding+code.encode(),'sha256')
                sock.sendall(bytes([int(ok)]))
                if ok: break
        ticket=reader.read(32)
        assert len(ticket)==(0 if mode=='reject' else 32)
        return ticket

def launch(owner):
    global port,name,server
    server=subprocess.Popen([check,bundle,'--manual'],stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True,
        env=dict(os.environ,TEST_PAIR_STORE=str(Path(folder)/'test-store'),TEST_OWNER=owner))
    port,name=line().split()

def stop():
    server.terminate()
    server.wait()

if __name__=='__main__':
    bundle=Path(sys.argv[1]).resolve()/'Contents'
    with tempfile.TemporaryDirectory() as folder:
        check=Path(folder)/'check'
        root=Path(__file__).resolve().parent
        subprocess.run(['swiftc','-DBRIDGE_TEST',root.parent/'Bridge.swift',root/'LinkCheck.swift','-o',check],check=True)
        tv=identity(folder,'tv.key')
        new=identity(folder,'new.key')
        launch('first')
        try:
            pair(tv,'first',correct=False)
            pair(tv,'invalid')
            pair(tv,'unknown')
            pair(tv,'reject')
            pair(tv,'unknown')
            pair(tv,'cancel')
            previous=pair(tv,'first')
            pair(tv,'known',correct=False)
            pair(new,'unknown')
            pair(new,'reject')
            pair(tv,'known')
            saved=name
            stop()
            launch('different')
            assert name==saved
            pair(tv,'unknown')
            stop()
            launch('first')
            assert name==saved
            ticket=pair(tv,'known')
            assert ticket!=previous
            print('Wrong account, new TV, bad signature, cancellation, retries, lockout and restart OK')
            sock,fp=connect()
            with sock:
                reader,_,_=authenticate(sock,fp,tv,2)
                sock.sendall(previous)
                assert not reader.read(1)
            sock,fp=connect()
            with sock:
                reader,_,_=authenticate(sock,fp,new,2)
                assert not reader.read(1)
            for den in [1000,1001]:
                source,times=fixture(folder,den)
                sock,fp=connect()
                with sock:
                    reader,_,_=authenticate(sock,fp,tv,2)
                    sock.sendall(ticket)
                    assert reader.read(1)==bytes([1])
                    renew,fp=connect()
                    with renew:
                        checkin,_,_=authenticate(renew,fp,tv,5)
                        renew.sendall(ticket)
                        assert checkin.read(1)==bytes([1])
                    import threading
                    tx=threading.Thread(target=sock.sendall,args=(source,))
                    tx.start()
                    data=sock.makefile('rb').read()
                    tx.join()
                    verify(folder,data,times)
            if '--expiry' in sys.argv:
                sock,fp=connect()
                with sock:
                    reader,_,_=authenticate(sock,fp,tv,2)
                    sock.sendall(ticket)
                    assert reader.read(1)==bytes([1])
                    sock.settimeout(100)
                    import time
                    started=time.monotonic()
                    assert not reader.read(1)
                    assert 89 <= time.monotonic()-started < 100
                    print("Missed renewal closed the video channel after 90 seconds")
        finally:
            stop()
