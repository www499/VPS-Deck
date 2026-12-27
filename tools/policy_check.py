"""Additional guardrails; syscall tests are still required for dynamic verification."""
from pathlib import Path
import re

sources=[p for module in ['app','core'] for p in (Path(module)/'src/main').rglob('*') if p.suffix in ('.kt','.java')]
assert len(sources)>=10
for p in sources:
    text=p.read_text()
    if p.name!='ProxyGate.kt':
        assert not re.search(r'\b(Socket|DatagramSocket|OkHttpClient|URL|HttpClient)\s*\(|\b(openConnection|createSocket|openStream)\s*\(',text.replace('override fun createSocket(','')),p
    if p.name!='Ssh.kt':
        assert 'JSch(' not in text and 'getSession(' not in text,p
    assert not re.search(r'InetAddress\.get(All)?ByName|addJavascriptInterface|\.bindProcessToNetwork|\.setPortForwarding',text),p
    assert not re.search(r'\b(Log\.[deiwv]|println|printStackTrace)\(',text),p
gate=Path('core/src/main/kotlin/dev/vpsdeck/core/ProxyGate.kt').read_text()
assert gate.count('Socket(java.net.Proxy.NO_PROXY)')==1
assert gate.count('s.connect(')==1 and 's.connect(InetSocketAddress(proxy, route.port)' in gate
ssh=Path('core/src/main/kotlin/dev/vpsdeck/core/Ssh.kt').read_text()
assert 'setSocketFactory(TunnelOnly(' in ssh
assert 'setConfig("StrictHostKeyChecking", "yes")' in ssh
assert 'server.fingerprint' in ssh
assert 'jsch.getSession(server.user, CHANNEL_LABEL, CHANNEL_PORT)' in ssh
assert 'server.host' not in ssh
manifest=Path('app/src/main/AndroidManifest.xml').read_text()
assert 'android:allowBackup="false"' in manifest
permissions=set(re.findall('android.permission.([A-Z_]+)',manifest))
assert permissions=={'INTERNET','ACCESS_NETWORK_STATE','USE_BIOMETRIC'}
print('PASS source policy:',len(sources),'files; single socket owner, strict host validation, no business logging')
