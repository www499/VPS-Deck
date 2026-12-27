"""Headless Chromium checks the exact local xterm/bridge assets, not an Android WebView."""
from pathlib import Path
import base64
import re
import shutil
from playwright.sync_api import sync_playwright

root = Path(__file__).resolve().parents[1]
source = (root/'app/src/main/java/dev/vpsdeck/terminal/TerminalView.kt').read_text()
doc = re.search(r'"""(<!DOCTYPE html>.*?</html>)"""',source,re.S).group(1)
for asset in ('xterm.css','xterm.js','bridge.js'):
    doc = doc.replace('${asset("'+asset+'")}',(root/'app/src/main/assets/term'/asset).read_text())
with sync_playwright() as pw:
    browser = pw.chromium.launch(executable_path=shutil.which("chromium"), headless=True)
    page = browser.new_page(viewport={'width':390,'height':580})
    remote = []
    errors = []
    page.on('pageerror',lambda error: errors.append(str(error)))
    page.on('pageerror',lambda e: print(e.stack))
    page.on('console',lambda e:print(e.type,e.text[:260]))
    page.on('request',lambda r: remote.append(r.url))
    page.route('**/*',lambda r:r.abort())
    page.set_content(doc)
    page.evaluate("""() => {
        const pair = new MessageChannel();
        window.sent = [];
        window.link = pair.port1;
        link.onmessage = e=>sent.push(JSON.parse(e.data));
        window.postMessage('attach','*',[pair.port2]);
    }""")
    def wait(kind):
        for _ in range(100):
            if page.evaluate("(k)=>sent.some(x=>x.kind===k)",kind): return
            page.wait_for_timeout(25)
        raise ValueError(kind)
    wait("ready")
    def write(kind, value, expected='ack', **fields):
        page.evaluate("(m)=>{sent=[];link.postMessage(JSON.stringify(m))}",
                      dict(kind=kind,data=value,**fields))
        wait(expected)
        return page.evaluate(f"sent.filter(x=>x.kind==='{expected}').at(-1).data")
    def data(blob):
        return write('bytes',base64.b64encode(blob).decode())
    size=write('font',14,'size')
    assert size[0]>20 and size[1]>15, size
    print('PASS viewport fit',size)
    raw = '\x1b[32m中文✓\x1b[0m\r\nuser@deck'.encode()
    data(raw[:7])
    data(raw[7:])
    assert '中文✓\nuser@deck' in write('snapshot','','text')
    data(b'\x1b[?1049h\x1b[2J\x1b[Hscreen2')
    assert 'screen2' in write('snapshot','','text')
    data(b'\x1b[?1049l')
    assert 'user@deck' in write('snapshot','','text')
    print('PASS byte-split Chinese Unicode + ANSI + alternate screen')
    data(b'\x1b[?1h\x1b[?2004h')
    assert write('key','\x1b[A','send') == '\x1bOA'
    assert write('paste','中文 test','send') == '\x1b[200~中文 test\x1b[201~'
    print('PASS application cursor + bracketed paste')
    data(b'\x1b]52;c;ZGF0YQ==\x07\x1b]2;untrusted\x07\x1b]8;;https://target.invalid/\x07link\x1b]8;;\x07')
    assert not remote and 'untrusted' not in page.title()
    page.set_viewport_size({'width':760,'height':320})
    page.wait_for_timeout(400)
    landscape=write('font',14,'size')
    assert landscape[0]>size[0] and landscape[1]<size[1], landscape
    assert write('font',20,'size')[0]<landscape[0]
    assert not errors, errors
    print('PASS viewport rotation, font zoom, OSC filtering and no resource requests')
    browser.close()
