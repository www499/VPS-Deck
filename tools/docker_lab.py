#!/usr/bin/env python3
"""Optional test of CLI compatibility on a throwaway, network-disabled Docker container."""
import os
from pathlib import Path
import secrets
import subprocess as sp
import tempfile
from lab_host import image, docker, ENV

if __name__ == '__main__':
    os.chdir(Path(__file__).resolve().parents[1])
    if Path('/run/user/'+str(os.getuid())+'/docker.sock').is_socket():
        raise SystemExit('Skip: a separate per-user Docker socket exists.')
    sp.check_call(['./gradlew',':core:labClasspath','--console=plain'])
    cp = Path('core/build/lab.classpath').read_text()
    name = 'vpsdeck-qa-'+secrets.token_hex(10)
    with tempfile.TemporaryDirectory(dir='core/build') as d:
        img = image(Path(d))
        cid = None
        try:
            cid = docker('run','-d','--name',name,'--network','none','--pids-limit','32',
                         '--memory','96m','--stop-timeout','3',img,'/bin/bash','-c',
                         "trap 'exit 0' TERM; echo deck-lab-start; while :; do sleep .3; done").decode().strip()
            sp.check_call(['java','-Xmx128m','-cp',cp,'dev.vpsdeck.core.DockerLab',cid,name],
                          env=ENV,timeout=150)
        finally:
            if cid:
                docker("stop","--time","3",cid)
                docker("rm",cid)
            docker("image","rm",img)
