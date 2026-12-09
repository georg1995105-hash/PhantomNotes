#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_JAR:?}" "${ANDROID_TOOLS:?}" "${SIGNING_KEY:?}" "${KEY_PASS:?}"
read -r VERSION VERSION_CODE < <(python3 tests/release_identity.py manifest AndroidManifest.xml)
rm -rf build; mkdir -p build/classes build/dex
javac --release 8 -classpath "$ANDROID_JAR" -d build/classes $(find src -name '*.java' ! -name LocalSpeech.java)
"$ANDROID_TOOLS/d8" --lib "$ANDROID_JAR" --min-api 30 --output build/dex $(find build/classes -name '*.class')
"$ANDROID_TOOLS/aapt2" compile --dir res -o build/res.zip
"$ANDROID_TOOLS/aapt2" link -o build/base.apk -I "$ANDROID_JAR" --manifest AndroidManifest.xml build/res.zip
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes*.dex)
"$ANDROID_TOOLS/zipalign" -f -P 16 4 build/unsigned.apk build/aligned.apk
"$ANDROID_TOOLS/apksigner" sign --ks "$SIGNING_KEY" --ks-key-alias notes --ks-pass env:KEY_PASS --key-pass env:KEY_PASS --out "Notes-${VERSION}.apk" build/aligned.apk
"$ANDROID_TOOLS/apksigner" verify --verbose --print-certs "Notes-${VERSION}.apk"
