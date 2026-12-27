#!/usr/bin/env python3
"""Run :core on the JVM under strace. Fail if ANY IP connect is outside the local lab proxy set."""
import argparse
import base64
import contextlib
from pathlib import Path
import os
import re
import selectors
import shutil
import socket
import socketserver
import struct
import subprocess as sp
import tempfile
import threading
import time
from lab_host import host, transport, docker


class Server(socketserver.ThreadingTCPServer):
    daemon_threads = True


class IPv6(Server):
    address_family = socket.AF_INET6


def recv(sock, n):
    data = b''
    while len(data) < n:
        b = sock.recv(n - len(data))
        if not b:
            raise EOFError()
        data += b
    return data


def short(sock):
    return recv(sock, recv(sock, 1)[0])


connections = []
requests = []
sockets = set()
guard = threading.Lock()


class Proxy(socketserver.BaseRequestHandler):
    def handle(self):
        s = self.request
        s.settimeout(10)
        kind = self.server.kind
        connections.append(kind)
        with guard:
            sockets.add(s)
        try:
            if kind == 'socks' and (self.server.root / 'deny').exists():
                (self.server.root / 'refused').touch()
                return
            if kind == 'timeout':
                time.sleep(1.6)
                return
            if kind == 'slow':
                for b in b'HTTP/1.1 200 OK\r\n\r\n':
                    s.sendall(bytes([b]))
                    time.sleep(.09)
                return
            if kind.startswith('http'):
                req = b''
                while not req.endswith(b'\r\n\r\n') and len(req) < 4096:
                    req += recv(s, 1)
                dest = req.split(b' ')[1].decode()
                auth = b'Proxy-Authorization: Basic '+base64.b64encode(b'deck:'+self.server.token)
                if auth not in req or kind=='http-deny':
                    s.sendall(b'HTTP/1.1 407 Required\r\n\r\n')
                    return
                hostname, port = dest.rsplit(':', 1)
                hostname, port = hostname.strip('[]'), int(port)
                if kind == 'http-redirect':
                    s.sendall(b'HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:2222/\r\n\r\n')
                    return
                s.sendall(b'HTTP/1.1 200 Connection established\r\n\r\n')
            else:
                methods = recv(s,3)
                if kind == 'downgrade':
                    s.sendall(b'\x05\x00')
                    return
                if kind == 'badversion':
                    s.sendall(b'\x04\x00')
                    return
                if kind == 'auth':
                    assert methods == b'\x05\x01\x02'
                    s.sendall(b'\x05\x02')
                    assert recv(s,1)==b'\x01'
                    ok = (short(s),short(s)) == (b'deck',self.server.token)
                    s.sendall(b'\x01\x00' if ok else b'\x01\x01')
                    if not ok: return
                else:
                    assert methods == b'\x05\x01\x00'
                    s.sendall(b'\x05\x00')
                pre = recv(s,4)
                assert pre[0:3]==b'\x05\x01\x00'
                if pre[3] == 1: hostname = socket.inet_ntop(socket.AF_INET,recv(s,4))
                elif pre[3] == 4: hostname = socket.inet_ntop(socket.AF_INET6,recv(s,16))
                else:
                    assert pre[3] == 3
                    hostname = short(s).decode('ascii')
                port = struct.unpack('!H',recv(s,2))[0]
                if kind == 'unreachable':
                    s.sendall(b'\x05\x04\x00\x01'+bytes(6))
                    return
                s.sendall(b'\x05\x00\x00\x01'+bytes(6))
            requests.append((kind, hostname, port))
            assert hostname in ('deck.invalid','127.0.0.1','::1') and port == 2222
            self.pipe(s,hostname=='::1')
        except (OSError, EOFError):
            pass
        finally:
            with guard:
                sockets.discard(s)

    def pipe(self,s,v6):
        proc = transport(self.server.tag,v6)
        try:
            with selectors.DefaultSelector() as sel:
                sel.register(proc.stdout,selectors.EVENT_READ)
                sel.register(s,selectors.EVENT_READ)
                while True:
                    for item,_ in sel.select(timeout=10):
                        if item.fileobj is s:
                            b=s.recv(32768)
                            if not b: return
                            view=memoryview(b)
                            while len(view): view=view[proc.stdin.write(view):]
                        else:
                            b=proc.stdout.read(32768)
                            if not b: return
                            s.sendall(b)
        finally:
            proc.stdin.close()
            proc.stdout.close()
            try: proc.wait(timeout=3)
            except sp.TimeoutExpired: proc.kill(); proc.wait()


def watch(base,tag,finish):
    while not finish.wait(.02):
        if (base/'cut').exists():
            with guard:
                for s in list(sockets):
                    with contextlib.suppress(OSError):
                        s.shutdown(socket.SHUT_RDWR)
            (base/'cut').unlink()
        if (base/'rotate').exists():
            docker('exec',tag,'/bin/bash','-c','cp /run/keys/other /run/keys/host && kill -HUP 1')
            time.sleep(.45)
            (base/'rotate').unlink()


def check_trace(path,ports):
    calls = [line for line in path.read_text().splitlines() if 'sa_family=AF_INET' in line]
    assert calls, "Missing syscall evidence"
    seen = set()
    for line in calls:
        port = re.search(r'port=htons\((\d+)\)',line)
        addr = re.search(r'(?:inet_addr\(|inet_pton\(AF_INET6, )"([^"]+)"',line)
        if not (port and addr and addr[1] in ('127.0.0.1','::1','::ffff:127.0.0.1') and int(port[1]) in ports):
            raise RuntimeError('Non-proxy connect: '+line)
        seen.add(int(port[1]))
    print('SYSCALL CHECK: %d IP-addressed calls; %d distinct approved loopback endpoints; 0 direct, 0 DNS.'%(len(calls),len(seen)))
    assert len(seen) == len(ports), 'Some negative cases did not run'


def run(base,tag,duration,trace):
    servers = []
    ports = {}
    token = (base/'auth').read_bytes()
    for kind in ['socks','v6','auth','http','timeout','slow','unreachable','badversion','downgrade','http-deny','http-redirect','closed']:
        srv = IPv6(('::1',0), Proxy) if kind=='v6' else Server(('127.0.0.1',0), Proxy)
        ports[kind]=srv.server_address[1]
        if kind == 'closed':
            srv.server_close()
            continue
        srv.tag=tag
        srv.token=token
        srv.kind=kind
        srv.root=base
        servers.append(srv)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
    (base/'ports').write_text('\n'.join(k+'='+str(v) for k,v in ports.items()))
    finish=threading.Event()
    threading.Thread(target=watch,args=(base,tag,finish),daemon=True).start()
    try:
        entries=Path('core/build/lab.classpath').read_text().split(os.pathsep)
        for idx,entry in enumerate(entries):
            if Path(entry).is_dir():
                frozen=base/f'classes-{idx}'
                shutil.copytree(entry,frozen)
                entries[idx]=str(frozen)
        cp=os.pathsep.join(entries)
        trace.with_suffix('.endpoints').write_text((base/'ports').read_text()+'\n')
        command=['strace','-f','-qq','-s','0','-e','signal=none','-e','trace=connect,sendto,sendmsg,sendmmsg','-o',str(trace),'java','-Xmx256m','-cp',cp,
                 'dev.vpsdeck.core.LabKt', str(base), str(duration)]
        result=sp.run(command,timeout=duration+180)
        result.check_returncode()
        check_trace(trace,set(ports.values()))
        assert any(x[1]=='deck.invalid' for x in requests)
        assert any(x[1]=='::1' for x in requests)
        print('PROXY CHECK: %d proxy TCP accepts; %d CONNECT/SOCKS requests including unresolved names and IPv6.'%(len(connections),len(requests)))
        print('PASS isolated OpenSSH lab')
    finally:
        finish.set()
        for s in servers:
            s.server_close()


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--seconds', type=int, default=5)
    parser.add_argument('--record', type=str, choices=['lab','soak','regression'], default='lab')
    opts=parser.parse_args()
    os.chdir(Path(__file__).resolve().parents[1])
    os.umask(0o077)
    sp.check_call(['./gradlew',':core:labClasspath','--console=plain'])
    with tempfile.TemporaryDirectory(dir='core/build') as d, host(Path(d)) as tag:
        run(Path(d),tag,opts.seconds,Path('core/build')/(opts.record+'.connect'))
