#!/usr/bin/env python3
"""Connect a headless browser containing the packaged terminal assets to a real lab PTY."""
from pathlib import Path
import base64
import os
import re
import selectors
import shutil
import subprocess as sp
import tempfile
import threading
import time
from playwright.sync_api import sync_playwright
from lab_host import host
from lab import Server, Proxy, check_trace, requests

root=Path(__file__).resolve().parents[1]


def interact(proc, page):
    errors=[]
    page.on('pageerror',lambda _:errors.append('js error'))
    page.on('request',lambda _:errors.append('network request'))
    page.route('**/*',lambda route: route.abort())
    source = (root/'app/src/main/java/dev/vpsdeck/terminal/TerminalView.kt').read_text()
    doc = re.search(r'"""(<!DOCTYPE html>.*?</html>)"""',source,re.S).group(1)
    for asset in ('xterm.css','xterm.js','bridge.js'):
        doc=doc.replace('${asset("'+asset+'")}',(root/'app/src/main/assets/term'/asset).read_text())
    page.set_content(doc)
    page.evaluate("""()=>{
        const pair = new MessageChannel();
        window.sent=[]; window.link=pair.port1;
        link.onmessage=e=>sent.push(JSON.parse(e.data));
        window.postMessage('attach','*',[pair.port2]);
    }""")
    page.wait_for_function("sent.some(e=>e.kind==='ready')",timeout=8000)
    queue=[]

    def rpc(msg):
        proc.stdin.write(msg+'\n')
        proc.stdin.flush()
        with selectors.DefaultSelector() as sel:
            sel.register(proc.stdout,selectors.EVENT_READ)
            assert sel.select(18), 'Timeout in PTY transport'
        result=proc.stdout.readline()
        if not result: raise RuntimeError("SSH exited before completing browser checks")
        if result.strip(): queue.append(result.strip())

    def post(kind,data,expected):
        page.evaluate('(m)=>link.postMessage(JSON.stringify(m))',dict(kind=kind,data=data))
        page.wait_for_function('(k)=>sent.some(e=>e.kind===k)',arg=expected,timeout=8000)
        result=None
        for event in page.evaluate('sent.splice(0)'):
            what=event["kind"]
            if what==expected: result=event["data"]
            if what=='size': rpc('size %d %d'%tuple(event['data']))
            if what=='send': rpc('input '+base64.b64encode(event['data'].encode()).decode())
            if what=='binary': rpc('input '+event['data'])
        return result

    def wait_text(value):
        end=time.monotonic()+16
        while time.monotonic() < end:
            if not queue: rpc("read")
            if queue:
                post('bytes',queue.pop(0),'ack')
                if value in post('snapshot','','text'): return
            else: page.wait_for_timeout(70)
        raise RuntimeError('Lab screen assertion failed at '+value)

    def send(value): post('key',value,'send')

    page.evaluate("sent.splice(0)")
    cols,rows=post('font',14,'size')
    send("PS1='deck@lab:~$ '; printf '\\033[2J\\033[H'; printf 'shell=%s\\n' \"$TERM\"\r")
    wait_text("shell=xterm-256color")
    send("printf 'size='; stty size\r")
    wait_text("size=%d %d"%(rows,cols))
    post("paste", "printf '\\033[36m渲染-%s\\033[0m\\n' 中文", "send")
    send('\r')
    wait_text("渲染-中文")
    print("PASS actual Chromium + xterm.js + authenticated SOCKS5 + SSH PTY, resize, Chinese paste and ANSI")
    send("vim -Nu NONE -n /etc/os-release\r")
    wait_text('PRETTY_NAME')
    (root/'build/qa').mkdir(parents=True,exist_ok=True)
    page.screenshot(path=str(root/'build/qa/xterm-vim.png'))
    send('\x1b:q!\r')
    wait_text("deck@lab:~$")
    page.set_viewport_size({"width":750,"height":335})
    page.wait_for_timeout(360)
    cols2,rows2=post('font',14,'size')
    assert cols2>cols and rows2<rows
    send("printf 'new='; stty size\r")
    wait_text("new=%d %d"%(rows2,cols2))
    send("nano -I /etc/os-release\r")
    wait_text("GNU nano")
    send("\x18")
    wait_text("deck@lab:~$")
    send("printf '\\033[32m%s\\033[0m\\n' done\r")
    wait_text("\ndone")
    page.screenshot(path=str(root/'build/qa/xterm-shell.png'))
    assert not errors
    print('PASS live vim, nano, alternate-screen restoration and landscape PTY resize, no browser requests')


if __name__=='__main__':
    os.chdir(root)
    os.umask(0o077)
    sp.check_call(['./gradlew',':core:labClasspath','--console=plain'])
    with tempfile.TemporaryDirectory(dir='core/build') as d,host(Path(d)) as tag:
        base=Path(d)
        srv=Server(('127.0.0.1',0),Proxy)
        srv.tag=tag
        srv.kind='auth'
        srv.token=(base/'auth').read_bytes()
        port=srv.server_address[1]
        (base/'port').write_text(str(port))
        threading.Thread(target=srv.serve_forever,daemon=True).start()
        trace=Path('core/build/renderer.connect')
        cp=Path('core/build/lab.classpath').read_text()
        cmd=['strace','-f','-qq','-s','0','-e','signal=none','-e','trace=connect,sendto,sendmsg,sendmmsg',
             '-o',str(trace),'java','-Xmx200m','-cp',cp,'dev.vpsdeck.core.RendererLab',str(base)]
        proc=sp.Popen(cmd,stdin=sp.PIPE,stdout=sp.PIPE,text=True)
        try:
            with sync_playwright() as pw:
                browser=pw.chromium.launch(executable_path=shutil.which('chromium'),headless=True)
                page=browser.new_page(viewport={'width':410,'height':640})
                interact(proc,page)
                browser.close()
        finally:
            proc.stdin.close()
            proc.wait(timeout=12)
            srv.shutdown()
            srv.server_close()
        assert proc.returncode==0 and requests==[('auth','deck.invalid',2222)]
        check_trace(trace,{port})
        print('PASS browser-to-PTY lab')
