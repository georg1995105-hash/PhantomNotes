#!/usr/bin/env bash
# Test-only OTA UX on an API 36 emulator. Never install on a real device.
set -euo pipefail
umask 077
here=$(cd "$(dirname "$0")" && pwd)
cd "${NOTES_OTA_SOURCE_ROOT:-$here/../..}"
mode=${1:-run}
case "$mode" in run|--build-only) ;; *) exit 2 ;; esac
: "${ANDROID_JAR:?}" "${ANDROID_TOOLS:?}"
pkg=pro.veor.notes.otafix
if [[ "$mode" == run ]]; then
    serial=${ANDROID_SERIAL:?Select an API 36 disposable emulator with ANDROID_SERIAL}
    [[ "$serial" =~ ^emulator-[0-9]+$ ]]
    device() { adb -s "$serial" "$@"; }
    prop() { device shell getprop "$1" | tr -d '\r'; }
    [[ "$(prop ro.kernel.qemu)" == 1 || "$(prop ro.boot.qemu)" == 1 ]]
    [[ "$(prop ro.build.version.sdk)" == 36 && "$(prop sys.boot_completed)" == 1 ]]
    before=$(device shell pm list packages "$pkg" | tr -d '\r')
    [[ -z "$before" ]] || { echo "Refusing pre-existing fixture"; exit 1; }
fi
out=$(mktemp -d)
installed=0
cleanup() {
    local rc=$?
    if (( installed )) && ! device uninstall "$pkg"; then
        echo "Failed to uninstall disposable OTA fixture" >&2
        rc=1
    fi
    rm -rf -- "$out"
    exit "$rc"
}
trap cleanup EXIT
mkdir -p "$out"/{src,classes,dex,asset}
keytool -genkeypair -alias fixture -keyalg RSA -keysize 2048 -validity 2 \
    -dname CN=DisposableNotesOtaTest -storetype PKCS12 -keystore "$out/key.p12" \
    -storepass only-local -keypass only-local >/dev/null 2>&1
cert=$(keytool -exportcert -alias fixture -keystore "$out/key.p12" -storepass only-local | sha256sum | cut -d' ' -f1)
cat > "$out/next.xml" <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="pro.veor.notes.otafix" android:versionCode="50" android:versionName="1.5.6">
 <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="34"/>
 <application android:hasCode="false" android:allowBackup="false" android:label="Notes OTA Fixture"/>
</manifest>
XML
cat > "$out/fixture.xml" <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="pro.veor.notes.otafix" android:versionCode="49" android:versionName="1.5.5">
 <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="34"/>
 <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES"/>
 <instrumentation android:name="pro.veor.notes.AndroidOtaTest" android:targetPackage="pro.veor.notes.otafix"/>
 <application android:allowBackup="false" android:usesCleartextTraffic="false" android:theme="@android:style/Theme.Material.Light.NoActionBar" android:label="Notes OTA Fixture">
  <activity android:name="pro.veor.notes.MainActivity" android:exported="false"/>
  <provider android:name="pro.veor.notes.UpdateProvider" android:authorities="pro.veor.notes.otafix.update" android:exported="false" android:grantUriPermissions="true"/>
 </application>
</manifest>
XML
"$ANDROID_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest "$out/next.xml" -o "$out/next-unsigned.apk"
python3 - "$out/next-unsigned.apk" "$out/src" "$cert" <<'PY'
# Pin all updater sources byte-for-byte to 7bf663c7 (v1.5.5), then change only
# the disposable signer digest and the content authority of this test package.
import hashlib, pathlib, random, re, sys, zipfile
apk, dst, cert = sys.argv[1:]
assert re.fullmatch('[a-f0-9]{64}', cert)
with zipfile.ZipFile(apk, 'a') as z:
    z.writestr('assets/synthetic.txt', random.Random(42).randbytes(2*1024*1024), zipfile.ZIP_STORED)
for name, sha in (
    ('NotesUpdate.java','d0989ef9cd00638f46cf058c99a5fcdd2d941c36'),
    ('UpdateProvider.java','f3417a2a44c7bfc02f58fb445d863be987c5c5ce'),
    ('UpdatePolicy.java','f340d2bf39b4efc024d1b29c4a0cf08cb8f06bc2')):
    data = (pathlib.Path('src/pro/veor/notes')/name).read_bytes()
    if hashlib.sha1(b'blob %d\0' % len(data)+data).hexdigest() != sha:
        raise SystemExit('Not stable 1.5.5 source: '+name)
    if name == 'NotesUpdate.java':
        data, n = re.subn(b'CERT="[a-f0-9]{64}"', b'CERT="'+cert.encode()+b'"', data)
        assert n == 1
    if name != 'UpdatePolicy.java':
        assert data.count(b'"pro.veor.notes.update"') == 1
        data = data.replace(b'"pro.veor.notes.update"', b'"pro.veor.notes.otafix.update"')
    (pathlib.Path(dst)/name).write_bytes(data)
PY
sign() {
    "$ANDROID_TOOLS/zipalign" -f -P 16 4 "$1" "$out/aligned.apk"
    "$ANDROID_TOOLS/apksigner" sign --ks "$out/key.p12" --ks-key-alias fixture \
        --ks-pass pass:only-local --out "$2" "$out/aligned.apk"
    "$ANDROID_TOOLS/apksigner" verify --print-certs "$2" | grep -Fx "Signer #1 certificate SHA-256 digest: $cert"
    "$ANDROID_TOOLS/aapt2" dump permissions "$2" | tee "$out/permissions"
    if grep -Fq android.permission.INTERNET "$out/permissions"; then exit 1; fi
}
sign "$out/next-unsigned.apk" "$out/asset/next.apk"
javac --release 8 -encoding UTF-8 -proc:none -cp "$ANDROID_JAR" -d "$out/classes" \
    "$out"/src/*.java "$here"/{MainActivity,AndroidOtaTest}.java
"$ANDROID_TOOLS/d8" --min-api 28 --lib "$ANDROID_JAR" --output "$out/dex" $(find "$out/classes" -name '*.class')
"$ANDROID_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest "$out/fixture.xml" -A "$out/asset" -o "$out/fixture-unsigned.apk"
(cd "$out/dex" && zip -q "$out/fixture-unsigned.apk" classes*.dex)
sign "$out/fixture-unsigned.apk" "$out/fixture.apk"
echo "PASS v1.5.5 OTA fixture build, ephemeral signatures and no INTERNET"
[[ "$mode" != --build-only ]] || exit 0
device install --no-incremental "$out/fixture.apk"
installed=1
# Test the transfer and Android's own update prompt, not Settings. Permit only
# this fresh package to REQUEST the prompt. No INSTALL_PACKAGES or auto-accept.
device shell appops set "$pkg" REQUEST_INSTALL_PACKAGES allow
proof=${NOTES_OTA_PROOF_DIR:-android-proof/ota-runtime}
mkdir -p -- "$proof"
timeout 200s adb -s "$serial" shell am instrument -w "$pkg/pro.veor.notes.AndroidOtaTest" \
    | tr -d '\r' | tee "$proof/test.log"
if grep -Eq '^FAIL OTA|^INSTRUMENTATION_FAILED:' "$proof/test.log"; then exit 1; fi
grep -Fxq 'PASS OTA 1.5.5: native cancel twice, verified retry without another GET, original installed' "$proof/test.log"
device shell dumpsys package "$pkg" | tr -d '\r' > "$out/package"
grep -Eq '^ *versionCode=49 ' "$out/package"
grep -Eq '^ *versionName=1\.5\.5$' "$out/package"
