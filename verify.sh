#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ -f "$HOME/android-env.sh" && -z "${ANDROID_HOME:-}" ]]; then source "$HOME/android-env.sh"; fi
: "${ANDROID_HOME:?Set ANDROID_HOME or run bash setup.sh}"
export PATH="$ANDROID_HOME/build-tools/36.0.0:$PATH"
mkdir -p build/evidence
python3 tools/policy_check.py | tee build/evidence/policy.log
./gradlew --console=plain "$@" :core:test :app:testDebugUnitTest :app:lintDebug :app:lintTrial :app:assembleDebug :app:assembleTrial :app:dependencyInventory 2>&1 | tee build/evidence/build.log
{
for variant in debug trial; do
    apk=app/build/outputs/apk/$variant/app-$variant.apk
    echo "Checking $variant"
    test -s "$apk"
    apksigner verify --verbose --print-certs "$apk"
    apksigner verify --min-sdk-version 36 --max-sdk-version 36 "$apk"
    echo 'API 36 signature OK'
    unzip -tq "$apk"
    zipalign -c -P 16 4 "$apk"
    echo 'ZIP alignment OK'
    badging="build/evidence/badging-$variant.txt"
    aapt2 dump badging "$apk" > "$badging"
    if [[ "$variant" == trial ]] && grep -q 'application-debuggable' "$badging"; then
        echo 'Trial must not be debuggable.' >&2
        exit 1
    fi
    if [[ "$variant" == trial ]]; then echo "Trial debugging off"; fi
    grep -q "package: name='dev.vpsdeck'" "$badging"
    grep -E '^(package|minSdkVersion|targetSdkVersion|launchable-activity|native-code|uses-permission)' "$badging"
    grep -q "compileSdkVersion='36'" "$badging"
    grep -q "targetSdkVersion:'36'" "$badging"
    grep -q "minSdkVersion:'29'" "$badging"
    grep -q "launchable-activity: name='dev.vpsdeck.MainActivity'" "$badging"
    python3 - "$apk" <<'PY'
import sys, tempfile, subprocess, zipfile
from pathlib import Path
with zipfile.ZipFile(sys.argv[1]) as z:
    files=z.namelist()
    assert {'classes.dex','resources.arsc','AndroidManifest.xml','assets/term/xterm.js','assets/term/bridge.js'}<=set(files)
    assert not any(x.endswith(('.jks','.pem','.key','.keystore')) for x in files)
    assert any(x.startswith('lib/arm64-v8a/') for x in files)
    for name in ('xterm.js', 'xterm.css', 'bridge.js'):
        assert z.read('assets/term/'+name) == Path('app/src/main/assets/term',name).read_bytes()
    for name in Path('licenses').glob('*.txt'):
        assert z.read('assets/'+name.name)==name.read_bytes()
    for dex in (x for x in files if x.startswith("classes") and x.endswith(".dex")):
        content=z.read(dex)
        for marker in (b'dev/vpsdeck/DeckLiveTest;',b'org/robolectric/',b'dev/vpsdeck/core/LabKt;'):
            assert marker not in content
    print("Offline terminal and license assets checked, no lab test classes")
    for f in files:
        if not f.endswith('.so'): continue
        with tempfile.NamedTemporaryFile(dir='build') as tmp:
            tmp.write(z.read(f))
            tmp.flush()
            hdr=subprocess.check_output(['readelf','-lW',tmp.name],text=True)
        loads=[x.split() for x in hdr.splitlines() if x.strip().startswith('LOAD ')]
        assert loads and all(int(h[-1],16)>=16384 and (int(h[1],16)-int(h[2],16))%16384==0 for h in loads)
        print(f,'ELF align OK')
PY
    sha256sum "$apk"
done
python3 - <<'PY'
from pathlib import Path
import xml.etree.ElementTree as ET
tests=0
for module,task in [('core','test'),('app','testDebugUnitTest')]:
    for report in Path(module+'/build/test-results/'+task).glob('TEST-*.xml'):
        t=ET.parse(report).getroot()
        assert t.get('failures')=='0' and t.get('errors')=='0' and t.get('skipped')=='0'
        tests+=int(t.get('tests'))
        print(t.get('name'),t.get('tests'),'passed')
assert tests>=21
print(tests,'total JVM tests passed')
PY
    for report in app/build/reports/lint-results-{debug,trial}.txt; do
        cp "$report" build/evidence/
        tail -1 "$report"
    done
} 2>&1 | tee build/evidence/verify.log
