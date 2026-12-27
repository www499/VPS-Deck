#!/usr/bin/env python3
"""Opt-in JVM Android UI/Room tests using only the disposable OpenSSH lab."""
import os
from pathlib import Path
import subprocess as sp
import tempfile
import threading
from lab_host import host
from lab import Server, Proxy, connections, requests

if __name__ == '__main__':
    root=Path(__file__).resolve().parents[1]
    os.chdir(root)
    os.umask(0o077)
    (root/'build').mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=root/'build') as path,host(Path(path)) as tag:
        srv=Server(('127.0.0.1',0),Proxy)
        srv.tag=tag
        srv.token=(Path(path)/'auth').read_bytes()
        srv.kind='auth'
        (Path(path)/'port').write_text(str(srv.server_address[1]))
        thread=threading.Thread(target=srv.serve_forever,daemon=True)
        thread.start()
        try:
            sp.check_call(['./gradlew','-PuiChecks','-PuiLab='+str(path),':app:testDebugUnitTest',
                           '--console=plain','--tests','dev.vpsdeck.Deck*Test'],timeout=600)
            assert len(connections)>=8 and len(requests)==len(connections)
            assert all(req[0]=='auth' and req[1]=='deck.invalid' for req in requests)
            print('PASS UI lab,',len(connections),'authenticated loopback proxy connections')
        finally:
            srv.shutdown()
            srv.server_close()
