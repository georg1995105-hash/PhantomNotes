#!/usr/bin/env bash
# Real grid measurement only. No network permission, no personal Notes package.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_JAR:?}" "${ANDROID_TOOLS:?}" "${ANDROID_SERIAL:?Select a booted disposable AVD}"
[[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]] || { echo 'Refusing a physical device'; exit 1; }
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1 ||
 test "$(adb shell getprop ro.boot.qemu | tr -d '\r')" = 1
test "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1
pkg=pro.veor.notes.gridfixture
! adb shell pm list packages "$pkg" | tr -d '\r' | grep -Fxq "package:$pkg"
work=$(mktemp -d)
installed=false
trap '$installed && adb uninstall "$pkg" >/dev/null || :; rm -rf "$work"' EXIT
mkdir -p "$work"/{classes,dex}
cat >"$work/AndroidManifest.xml" <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="pro.veor.notes.gridfixture">
 <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="34"/>
 <instrumentation android:name="pro.veor.notes.SpaceGridLayoutAndroidTest" android:targetPackage="pro.veor.notes.gridfixture"/>
 <application android:allowBackup="false" android:label="Notes Grid Fixture">
  <activity android:name="pro.veor.notes.SpaceGridLayoutAndroidTest$Screen" android:exported="false"/>
 </application>
</manifest>
XML
javac --release 8 -encoding UTF-8 -classpath "$ANDROID_JAR" -d "$work/classes" \
 src/pro/veor/notes/SpaceGridLayout.java tests/SpaceGridLayoutAndroidTest.java
"$ANDROID_TOOLS/d8" --min-api 28 --lib "$ANDROID_JAR" --output "$work/dex" $(find "$work/classes" -name '*.class')
"$ANDROID_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest "$work/AndroidManifest.xml" -o "$work/unsigned.apk"
(cd "$work/dex" && zip -q ../unsigned.apk classes*.dex)
"$ANDROID_TOOLS/zipalign" -f 4 "$work/unsigned.apk" "$work/aligned.apk"
keytool -genkeypair -alias fixture -keyalg RSA -keysize 2048 -validity 2 -dname CN=GridFixture \
 -storetype PKCS12 -keystore "$work/key.p12" -storepass only-local -keypass only-local >/dev/null 2>&1
"$ANDROID_TOOLS/apksigner" sign --ks "$work/key.p12" --ks-key-alias fixture --ks-pass pass:only-local \
 --out "$work/fixture.apk" "$work/aligned.apk"
adb install --no-incremental "$work/fixture.apk"; installed=true
out=$(adb shell am instrument -w "$pkg/pro.veor.notes.SpaceGridLayoutAndroidTest" | tr -d '\r'); printf '%s\n' "$out"
grep -Fq 'PASS real Android GridView' <<<"$out"
