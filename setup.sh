#!/usr/bin/env bash
# Verified on Debian 13 x86_64: Corretto 17.0.21.1, CLI 19.0, Platform Tools 37.0.3, API 36 r2, Build Tools 36.0.0.
# Wrapper 8.13, AGP 8.11.1, Kotlin + Compose plugin 2.1.21, BOM 2025.05.01 (Foundation 1.8.2).
# The Gradle files next to this script pin the build dependencies. Run ./verify.sh to warm their cache.
set -euo pipefail
cd "$(dirname "$0")"
[[ $(uname -sm) == 'Linux x86_64' ]] || exit 2
for tool in curl python3 tar unzip sha256sum; do command -v "$tool" >/dev/null; done
export JAVA_HOME="$HOME/.local/jdk17" ANDROID_HOME="$HOME/Android/Sdk" GRADLE_USER_HOME="$HOME/.gradle"
cache="$HOME/.cache/android-bootstrap"
mkdir -p "$cache" "$HOME/.local" "$GRADLE_USER_HOME" "$ANDROID_HOME/cmdline-tools"
fetch() {
    local file="$cache/$1"
    if ! echo "$2  $file" | sha256sum -c --status; then
        curl -fLsS --retry 3 "$3" -o "$file.part"
        echo "$2  $file.part" | sha256sum -c -
        mv "$file.part" "$file"
    fi
}
if ! "$JAVA_HOME/bin/javac" -version 2>/dev/null | grep -q '^javac 17\.'; then
    fetch jdk.tar.gz d8a350b5988f58e6186ddc1db584af170e9d56862816d4a578e9570d85307e2c https://corretto.aws/downloads/resources/17.0.21.1.2/amazon-corretto-17.0.21.1.2-linux-x64.tar.gz
    mkdir -p "$JAVA_HOME"
    tar xzf "$cache/jdk.tar.gz" --strip-components=1 -C "$JAVA_HOME"
fi
cli="$ANDROID_HOME/cmdline-tools/latest"
if [[ ! -x "$cli/bin/sdkmanager" ]]; then
    fetch cli.zip 7ec965280a073311c339e571cd5de778b9975026cfcbe79f2b1cdcb1e15317ee https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip
    staging=$(mktemp -d "$ANDROID_HOME/cmdline-tools/stage.XXXXXX")
    unzip -q "$cache/cli.zip" -d "$staging"
    mkdir -p "$cli"
    cp -a "$staging/cmdline-tools/." "$cli/"
    rm -rf "$staging"
fi
cat > "$HOME/android-env.sh" <<'ENV'
export JAVA_HOME="$HOME/.local/jdk17"
export ANDROID_HOME="$HOME/Android/Sdk"
export GRADLE_USER_HOME="$HOME/.gradle"
case ":$PATH:" in
    *":$ANDROID_HOME/build-tools/36.0.0:"*) ;;
    *) export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/build-tools/36.0.0:$PATH" ;;
esac
ENV
# Refresh the cloud CA on machine changes without disabling certificate checks.
if [[ -f ${CODEX_PROXY_CERT:-} ]]; then
    trust="$HOME/.local/android-trust"
    fingerprint=$(sha256sum "$CODEX_PROXY_CERT" /etc/ssl/certs/java/cacerts)
    if [[ ! -s $trust || $(cat "$trust.sha" 2>/dev/null || :) != "$fingerprint" ]]; then
        cp /etc/ssl/certs/java/cacerts "$trust.new"
        "$JAVA_HOME/bin/keytool" -importcert -noprompt -alias cloud-proxy -file "$CODEX_PROXY_CERT" -keystore "$trust.new" -storepass changeit
        mv "$trust.new" "$trust"
        echo "$fingerprint" > "$trust.sha"
    fi
fi
python3 - <<'PY'
from pathlib import Path
import os, re, shlex, urllib.parse
home=Path.home()
props=home/'.gradle/gradle.properties'
old=props.read_text() if props.exists() else ''
old=re.sub(r'(?ms)^# BEGIN AndroidCheck\n.*?^# END AndroidCheck\n?', '', old)
opts={}
if os.getenv('CODEX_PROXY_CERT') and Path(os.environ['CODEX_PROXY_CERT']).is_file():
    opts['javax.net.ssl.trustStore']=str(home/'.local/android-trust')
for scheme in ['https','http']:
    proxy=urllib.parse.urlsplit(os.getenv(scheme.upper()+'_PROXY',''))
    if proxy.hostname:
        opts[scheme+'.proxyHost']=proxy.hostname
        opts[scheme+'.proxyPort']=str(proxy.port or 80)
block=''.join(f'systemProp.{k}={v}\n' for k,v in opts.items())
props.write_text((old.rstrip()+'\n' if old.strip() else '')+'# BEGIN AndroidCheck\n'+block+'# END AndroidCheck\n')
with (home/'android-env.sh').open('a') as f:
    f.write('export SDKMANAGER_OPTS='+shlex.quote(' '.join(f'-D{k}={v}' for k,v in opts.items()))+'\n')
PY
for f in "$HOME/.profile" "$HOME/.bashrc"; do
    line='. "$HOME/android-env.sh"'
    grep -qxF "$line" "$f" 2>/dev/null || echo "$line" >> "$f"
done
source "$HOME/android-env.sh"
packages=()
[[ -s $ANDROID_HOME/platforms/android-36/android.jar ]] || packages+=('platforms;android-36')
[[ -x $ANDROID_HOME/build-tools/36.0.0/apksigner ]] || packages+=('build-tools;36.0.0')
[[ -x $ANDROID_HOME/platform-tools/adb ]] || packages+=(platform-tools)
if (( ${#packages[@]} )); then
    # Accept only the licenses requested by the selected SDK packages.
    (yes || :) | sdkmanager --sdk_root="$ANDROID_HOME" "${packages[@]}"
fi
javac -version
sdkmanager --list_installed
./gradlew --version
