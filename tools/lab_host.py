"""Disposable OpenSSH account inside rootless Docker with networking disabled.

No image pulls. Assemble a minimal Debian root from installed programs and ldd.
The image contains no secrets. Keys exist only in the test workspace and the
ephemeral container's tmpfs. The host's SSH service and users are untouched.
"""
import contextlib
import io
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess as sp
import tarfile
import time

ENV = {k: v for k, v in os.environ.items() if k not in
       ('DOCKER_HOST','DOCKER_CONTEXT','DOCKER_TLS','DOCKER_TLS_VERIFY','DOCKER_CERT_PATH')}
DOCKER = ['docker', '--host=unix:///var/run/docker.sock']


def docker(*args, **kwargs):
    return sp.check_output(DOCKER + list(args), env=ENV, **kwargs)


def add_bytes(t, path, content, mode=0o644):
    item = tarfile.TarInfo(path)
    item.mode = mode
    item.size = len(content)
    t.addfile(item, io.BytesIO(content))


def image(base):
    archive = base / 'root.tar'
    with tarfile.open(archive, 'w', dereference=True) as t:
        paths = set()
        for exe in ('sshd','bash','sh','cat','stty','ls','df','uname','who','id','sleep','grep',
                    'head','tail','awk','date','mkdir','mv','rm','cp','chmod','stat','touch','sort',
                    'readlink','printf','tr','wc','cut','sed','uptime','du','top','less','vim.tiny','nano',
                    'htop','journalctl','systemctl','clear','tput','timeout','env','dd','find','mktemp'):
            binary = shutil.which(exe)
            if binary:
                paths.add(binary)
        paths.update(map(str, Path('/usr/lib/openssh').glob('sshd-*')))
        for p in list(paths):
            libs = sp.check_output(['ldd', p], text=True)
            paths.update(re.findall(r'(/[^ \t\n]+) \(0x', libs))
        paths.update(['/etc/os-release','/usr/lib/locale/C.utf8','/usr/share/terminfo/x/xterm-256color'])
        if shutil.which("tmux"):
            for item in ("/usr/share/terminfo/t/tmux","/usr/share/terminfo/t/tmux-256color","/usr/share/terminfo/s/screen"):
                if Path(item).exists(): paths.add(item)
            libs = sp.check_output(['ldd',shutil.which("tmux")],text=True)
            paths.update(re.findall(r'(/[^ \t\n]+) \(0x',libs))
        for path in sorted(paths):
            t.add(path, arcname=path.lstrip('/'))
        for dest, src in [('bin/sh','sh'), ('bin/bash','bash'), ('usr/bin/vim','vim.tiny'),('usr/bin/tmux','tmux')]:
            if shutil.which(src):
                t.add(shutil.which(src), arcname=dest)
        for d in ('run/sshd','home/deck','var/empty','var/log','etc/ssh','tmp'):
            entry = tarfile.TarInfo(d)
            entry.type = tarfile.DIRTYPE
            entry.mode = 0o1777 if d == 'tmp' else 0o755
            if d == 'home/deck':
                entry.uid = entry.gid = 1000
            t.addfile(entry)
        add_bytes(t,'etc/passwd',b'root:x:0:0:root:/root:/bin/bash\nsshd:!:101:101::/run/sshd:/bin/sh\ndeck:x:1000:1000::/home/deck:/bin/bash\n')
        add_bytes(t,'etc/group',b'root:x:0:\nsshd:x:101:\ndeck:x:1000:\ntty:x:5:\n')
        add_bytes(t,'etc/nsswitch.conf',b'passwd: files\ngroup: files\nshadow: files\nhosts: files\n')
        add_bytes(t,'etc/ssh/sshd_config',b'''Port 2222
ListenAddress 127.0.0.1
ListenAddress ::1
UsePAM no
HostKey /run/keys/host
AuthorizedKeysFile /run/keys/authorized_keys
PermitRootLogin no
AllowUsers deck
DisableForwarding yes
PasswordAuthentication yes
PubkeyAuthentication yes
KbdInteractiveAuthentication no
UseDNS no
PrintMotd no
PrintLastLog no
SetEnv LANG=C.UTF-8
Subsystem sftp internal-sftp
''')
    with archive.open('rb') as f:
        value = docker('import', '-', stdin=f).decode().strip()
    archive.unlink()
    return value


@contextlib.contextmanager
def host(base):
    tag = 'deck-lab-' + secrets.token_hex(5)
    for name in ('pw','phrase','auth'):
        (base/name).write_text(secrets.token_hex(14))
    for name, typ in [('ed','ed25519'),('rsa','rsa'),('host','ed25519'),('other','ed25519')]:
        phrase = (base/'phrase').read_text() if name == 'ed' else ''
        sp.check_call(['ssh-keygen','-q','-t',typ,'-f',str(base/name),'-N',phrase,'-C','lab'])
    (base/'pin').write_text(sp.check_output(['ssh-keygen','-lf',str(base/'host.pub')],text=True).split()[1])
    (base/'otherpin').write_text(sp.check_output(['ssh-keygen','-lf',str(base/'other.pub')],text=True).split()[1])
    hashed = sp.check_output(['openssl','passwd','-6','-stdin'],input=(base/'pw').read_bytes()).strip()
    img = image(base)
    try:
        docker('run','--name',tag,'--network','none','--pids-limit','128','--memory','256m',
               '--tmpfs','/run/keys:rw,noexec,nosuid,nodev,mode=0755','-d',img,
               '/bin/bash','-c','while [ ! -f /run/keys/ready ]; do sleep 0.1; done; exec /usr/sbin/sshd -D -e')
        # Never copy the client private keys into the container.
        for path,data,mode in [('etc/shadow',b'root:!:19000:0:99999:7:::\ndeck:'+hashed+b':19000:0:99999:7:::\n','600'),
            ('run/keys/host',(base/'host').read_bytes(),'600'),
            ('run/keys/other',(base/'other').read_bytes(),'600'),
            ('run/keys/authorized_keys',(base/'ed.pub').read_bytes()+(base/'rsa.pub').read_bytes(),'644')]:
            docker('exec','-i',tag,'/bin/bash','-c',f'cat >/{path} && chmod {mode} /{path}',input=data)
        docker('exec',tag,'touch','/run/keys/ready')
        time.sleep(.45)
        if docker('inspect','-f','{{.State.Running}}',tag).strip()!=b'true':
            raise RuntimeError("Isolated sshd did not start")
        yield tag
    except BaseException:
        docker('logs','--tail','10',tag)
        raise
    finally:
        sp.run(DOCKER+['rm','-f',tag],env=ENV,stdout=sp.DEVNULL)
        sp.run(DOCKER+['image','rm',img],env=ENV,stdout=sp.DEVNULL)


def transport(tag, ipv6=False):
    # Two fixed loopback destinations inside the disposable container.
    address = '::1' if ipv6 else '127.0.0.1'
    cmd = 'exec 3<>/dev/tcp/'+address+'/2222 || exit 1; cat <&3 & reader=$!; cat >&3; kill $reader 2>/dev/null'
    return sp.Popen(DOCKER+['exec','-i',tag,'/bin/bash','-c',cmd],env=ENV,
                    stdin=sp.PIPE,stdout=sp.PIPE,bufsize=0)


if __name__ == '__main__':
    import tempfile
    with tempfile.TemporaryDirectory(dir='core/build') as d, host(Path(d)) as h:
        for family in (False,True):
            p = transport(h,family)
            print('IPv6' if family else 'IPv4',p.stdout.readline())
            p.stdin.close()
            p.wait(timeout=5)
