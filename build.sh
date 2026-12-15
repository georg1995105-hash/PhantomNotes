#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_JAR:?}" "${ANDROID_TOOLS:?}" "${SIGNING_KEY:?}" "${KEY_PASS:?}"
read -r VERSION VERSION_CODE < <(python3 tests/release_identity.py manifest AndroidManifest.xml)
rm -rf build; mkdir -p build/classes build/dex
bash fetch-deps.sh
bash fetch-ocr.sh
deps=(vendor/core-3.5.3.jar vendor/okhttp-3.14.9.jar vendor/okio-1.17.2.jar build/tesseract.jar)
javac --release 8 -proc:none -classpath "$ANDROID_JAR:$(IFS=:; echo "${deps[*]}")" -d build/classes $(find src -name '*.java' ! -name LocalSpeech.java)
"$ANDROID_TOOLS/d8" --lib "$ANDROID_JAR" --min-api 30 --output build/dex "${deps[@]}" $(find build/classes -name '*.class')
"$ANDROID_TOOLS/aapt2" compile --dir res -o build/res.zip
"$ANDROID_TOOLS/aapt2" link -o build/base.apk -I "$ANDROID_JAR" --manifest AndroidManifest.xml build/res.zip
cp build/base.apk build/unsigned.apk
zip -q build/unsigned.apk NOTICE LICENSE-APACHE-2.0
# Compressed libraries extracted by Android keep 4 ABIs below the existing OTA limit.
(cd build/ocr && zip -qr ../unsigned.apk assets lib)
(cd build/dex && zip -q ../unsigned.apk classes*.dex)
"$ANDROID_TOOLS/zipalign" -f -P 16 4 build/unsigned.apk build/aligned.apk
"$ANDROID_TOOLS/apksigner" sign --ks "$SIGNING_KEY" --ks-key-alias notes --ks-pass env:KEY_PASS --key-pass env:KEY_PASS --out "Notes-${VERSION}.apk" build/aligned.apk
"$ANDROID_TOOLS/apksigner" verify --verbose --print-certs "Notes-${VERSION}.apk"

# Previous stable clients reject larger APKs.
test "$(stat -c %s "Notes-${VERSION}.apk")" -le 33554432
