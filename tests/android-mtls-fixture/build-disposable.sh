#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
: "${JDK:?set to JDK root}" "${ANDROID_JAR:?set to Android platform jar}" "${ANDROID_TOOLS:?set to Android build-tools directory}"
umask 077
export JAVA_HOME="$JDK"
out=$(mktemp -d "$PWD/disposable.build.XXXXXX")
trap 'rm -rf -- "$out"' EXIT
mkdir -- "$out/classes" "$out/dex"
"$JDK/bin/javac" --release 8 -Xlint:all,-options -cp "$ANDROID_JAR" -d "$out/classes" AndroidMutualTlsFixture.java
"$ANDROID_TOOLS/d8" --min-api 28 --lib "$ANDROID_JAR" --output "$out/dex" \
  "$out"/classes/pro/veor/notes/prototype/AndroidMutualTlsFixture*.class
"$ANDROID_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest AndroidManifest.xml -o "$out/unsigned.apk"
(cd "$out/dex" && zip -q "$out/unsigned.apk" classes.dex)
"$ANDROID_TOOLS/zipalign" -f 4 "$out/unsigned.apk" "$out/aligned.apk"
"$JDK/bin/keytool" -genkeypair -alias fixture -keyalg RSA -keysize 2048 -validity 2 \
  -dname 'CN=Disposable Notes Android QA fixture' -storetype PKCS12 -keystore "$out/signer.p12" \
  -storepass only-disposable-qa -keypass only-disposable-qa >/dev/null 2>&1
"$ANDROID_TOOLS/apksigner" sign --ks "$out/signer.p12" --ks-key-alias fixture --ks-pass pass:only-disposable-qa \
  --v2-signing-enabled true --v3-signing-enabled true \
  --out "$out/fixture.apk" "$out/aligned.apk"
"$ANDROID_TOOLS/apksigner" verify --min-sdk-version 28 --verbose "$out/fixture.apk"
meta=$("$ANDROID_TOOLS/aapt2" dump badging "$out/fixture.apk")
grep -Eq "^package: name='pro\.veor\.notes\.mtlsfixtureqa' versionCode='1'" <<< "$meta"
grep -Fx "minSdkVersion:'28'" <<< "$meta"
test "$(grep '^uses-permission:' <<< "$meta")" = "uses-permission: name='android.permission.INTERNET'"
if unzip -Z1 "$out/fixture.apk" | grep -Eq '^assets/|\.(p12|pfx|pem|jks)$'; then
  echo 'Fixture APK must not include any bundled keys or data assets' >&2
  exit 1
fi
cp -- "$out/fixture.apk" AndroidMtlsFixture-disposable.apk
echo 'PASS offline javac/D8/APK verification. Android instrumentation not run by this script.'
