#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ -f "$HOME/android-env.sh" && -z "${ANDROID_HOME:-}" ]]; then source "$HOME/android-env.sh"; fi
: "${ANDROID_HOME:?Set ANDROID_HOME or run bash setup.sh}"
export PATH="$ANDROID_HOME/build-tools/36.0.0:$PATH"
mkdir -p build/evidence
python3 tools/policy_check.py
./gradlew --console=plain "$@" :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug 2>&1 | tee build/evidence/build.log
apk=app/build/outputs/apk/debug/app-debug.apk
{
    apksigner verify --verbose --print-certs "$apk"
    apksigner verify --min-sdk-version 36 --max-sdk-version 36 "$apk"
    echo 'API 36 signature OK'
    unzip -tq "$apk"
    zipalign -c -P 16 4 "$apk"
    echo 'ZIP alignment OK'
    aapt2 dump badging "$apk" > build/evidence/badging.txt
    grep -E '^(package|minSdkVersion|targetSdkVersion|launchable-activity|native-code|uses-permission)' build/evidence/badging.txt
    grep -q "compileSdkVersion='36'" build/evidence/badging.txt
    grep -q "targetSdkVersion:'36'" build/evidence/badging.txt
    grep -q "minSdkVersion:'29'" build/evidence/badging.txt
    grep -q "launchable-activity: name='dev.vpsdeck.MainActivity'" build/evidence/badging.txt
    python3 - "$apk" <<'PY'
import sys, tempfile, subprocess, zipfile
from pathlib import Path
import xml.etree.ElementTree as ET
with zipfile.ZipFile(sys.argv[1]) as z:
    files=z.namelist()
    assert {'classes.dex','resources.arsc','AndroidManifest.xml','assets/term/xterm.js','assets/term/bridge.js'}<=set(files)
    assert not any(x.endswith(('.jks','.pem','.key','.keystore')) for x in files)
    assert any(x.startswith('lib/arm64-v8a/') for x in files)
    for f in files:
        if not f.endswith('.so'): continue
        with tempfile.NamedTemporaryFile(dir='build') as tmp:
            tmp.write(z.read(f))
            tmp.flush()
            hdr=subprocess.check_output(['readelf','-lW',tmp.name],text=True)
        loads=[x.split() for x in hdr.splitlines() if x.strip().startswith('LOAD ')]
        assert loads and all(int(h[-1],16)>=16384 and (int(h[1],16)-int(h[2],16))%16384==0 for h in loads)
        print(f,'ELF align OK')
tests=0
for module,task in [('core','test'),('app','testDebugUnitTest')]:
    for report in Path(module+'/build/test-results/'+task).glob('TEST-*.xml'):
        t=ET.parse(report).getroot()
        assert t.get('failures')=='0' and t.get('errors')=='0' and t.get('skipped')=='0'
        tests+=int(t.get('tests'))
        print(t.get('name'),t.get('tests'),'passed')
assert tests>=11
print(tests,'total JVM tests passed')
PY
    tail -1 app/build/reports/lint-results-debug.txt
    sha256sum "$apk"
} 2>&1 | tee build/evidence/verify.log
