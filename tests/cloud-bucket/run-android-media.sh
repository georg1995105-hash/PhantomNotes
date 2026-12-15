#!/usr/bin/env bash
# An unrelated fixture package, no live objects, no account, no Internet permission.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_JAR:?}" "${ANDROID_TOOLS:?}"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
pkg=pro.veor.notes.cloudmediafixture
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1 || test "$(adb shell getprop ro.boot.qemu | tr -d '\r')" = 1
! adb shell pm path "$pkg" | grep -q '^package:'
cat > "$out/AndroidManifest.xml" <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="pro.veor.notes.cloudmediafixture">
 <uses-sdk android:minSdkVersion="30" android:targetSdkVersion="34"/>
 <instrumentation android:name="pro.veor.notes.SpaceCloudMediaAndroidTest" android:targetPackage="pro.veor.notes.cloudmediafixture"/>
 <application android:allowBackup="false" android:largeHeap="true" android:label="Notes Cloud Media Fixture">
  <provider android:name="pro.veor.notes.SpaceCloudMediaAndroidTest$Destination"
    android:authorities="pro.veor.notes.cloudmediafixture.output" android:exported="false"/>
 </application>
</manifest>
XML
mkdir -p "$out"/{classes,dex,assets}
bash tests/cloud-bucket/make-tail-mp4.sh "$out/assets/SpaceFixtureTail.mp4"
deps=(vendor/core-3.5.3.jar vendor/okhttp-3.14.9.jar vendor/okio-1.17.2.jar build/tesseract.jar)
javac --release 8 -encoding UTF-8 -proc:none -cp "$ANDROID_JAR:$(IFS=:; echo "${deps[*]}")" -d "$out/classes" \
  $(find src -name '*.java' ! -name LocalSpeech.java) tests/SpaceCloudMediaAndroidTest.java
"$ANDROID_TOOLS/d8" --min-api 30 --lib "$ANDROID_JAR" --output "$out/dex" "${deps[@]}" $(find "$out/classes" -name '*.class')
"$ANDROID_TOOLS/aapt2" compile --dir res -o "$out/res.zip"
"$ANDROID_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest "$out/AndroidManifest.xml" -A "$out/assets" -0 mp4 \
  -o "$out/unsigned.apk" "$out/res.zip"
(cd "$out/dex" && zip -q ../unsigned.apk classes*.dex)
keytool -genkeypair -alias fixture -keyalg RSA -keysize 2048 -validity 2 -dname CN=DisposableCloudMediaTest \
  -storetype PKCS12 -keystore "$out/key.p12" -storepass only-local -keypass only-local >/dev/null 2>&1
"$ANDROID_TOOLS/zipalign" -f -P 16 4 "$out/unsigned.apk" "$out/aligned.apk"
"$ANDROID_TOOLS/apksigner" sign --ks "$out/key.p12" --ks-key-alias fixture --ks-pass pass:only-local \
  --out "$out/fixture.apk" "$out/aligned.apk"
adb install --no-incremental "$out/fixture.apk"
mkdir -p android-proof
adb shell am instrument -w "$pkg/pro.veor.notes.SpaceCloudMediaAndroidTest" | tee android-proof/cloud-media-fixture.txt
grep -Fq 'PASS Android MediaExtractor' android-proof/cloud-media-fixture.txt
