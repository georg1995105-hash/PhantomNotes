#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_JAR:?Android platform jar}"
: "${ANDROID_TOOLS:?Android build tools directory}"
: "${SIGNING_KEY:?Signing key}"
: "${KEY_PASS:?Signing password}"
rm -rf build; mkdir -p build/classes build/dex
KOTLIN_STDLIB="${KOTLIN_STDLIB:?Kotlin standard library}"
: "${SHERPA_JAR:?Sherpa classes.jar}"
javac --release 8 -classpath "$ANDROID_JAR:$SHERPA_JAR:$KOTLIN_STDLIB" -d build/classes $(find src -name '*.java')
"$ANDROID_TOOLS/d8" --lib "$ANDROID_JAR" --min-api 30 --output build/dex $(find build/classes -name '*.class') "$SHERPA_JAR" "$KOTLIN_STDLIB"
"$ANDROID_TOOLS/aapt2" compile --dir res -o build/res.zip
"$ANDROID_TOOLS/aapt2" link -o build/base.apk -I "$ANDROID_JAR" --manifest AndroidManifest.xml -A assets build/res.zip
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes*.dex)
mkdir -p build/native/lib
for abi in arm64-v8a armeabi-v7a x86_64; do mkdir -p "build/native/lib/$abi"; cp "vendor/native/$abi/libsherpa-onnx-jni.so" "build/native/lib/$abi/"; done
(cd build/native && zip -q -0 -r ../unsigned.apk lib)
"$ANDROID_TOOLS/zipalign" -f -P 16 4 build/unsigned.apk build/aligned.apk
"$ANDROID_TOOLS/apksigner" sign --ks "$SIGNING_KEY" --ks-key-alias notes --ks-pass env:KEY_PASS --key-pass env:KEY_PASS --out Notes-1.1.0.apk build/aligned.apk
"$ANDROID_TOOLS/apksigner" verify --verbose --print-certs Notes-1.1.0.apk
