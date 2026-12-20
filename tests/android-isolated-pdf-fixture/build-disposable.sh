#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
: "${JDK:?}" "${ANDROID_JAR:?}" "${ANDROID_TOOLS:?}"
out="${1:?pass an unused absolute path for the disposable test APK}"
[[ "$out" == /* && ! -e "$out" && ! -L "$out" ]]
umask 077
export JAVA_HOME="$JDK"
staging="$(mktemp -d)"
trap 'rm -rf -- "$staging"' EXIT
mkdir "$staging/classes" "$staging/dex" "$staging/jvm"
"$JDK/bin/javac" --release 8 -proc:none -d "$staging/jvm" PdfReadLease.java PdfReadLeaseCheck.java
"$JDK/bin/java" -cp "$staging/jvm" pro.veor.notes.prototype.PdfReadLeaseCheck
"$JDK/bin/javac" --release 8 -proc:none -cp "$ANDROID_JAR" -d "$staging/classes" \
    PdfReadLease.java PdfIsolatedProtocol.java PdfIsolatedQaClient.java PdfIsolatedQaService.java PdfIsolatedSyntheticSmoke.java
mapfile -t classes < <(find "$staging/classes" -name '*.class' -print)
"$ANDROID_TOOLS/d8" --min-api 30 --lib "$ANDROID_JAR" --output "$staging/dex" "${classes[@]}"
"$ANDROID_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest AndroidManifest.xml -o "$staging/unsigned.apk"
(cd "$staging/dex" && zip -q "$staging/unsigned.apk" classes.dex)
"$ANDROID_TOOLS/zipalign" -f -P 16 4 "$staging/unsigned.apk" "$staging/aligned.apk"
"$JDK/bin/keytool" -genkeypair -alias fixture -keyalg RSA -keysize 2048 -validity 2 \
  -dname 'CN=Disposable isolated PDF fixture' -storetype PKCS12 -keystore "$staging/signer.p12" \
  -storepass only-disposable-pdf -keypass only-disposable-pdf >/dev/null 2>&1
"$ANDROID_TOOLS/apksigner" sign --ks "$staging/signer.p12" --ks-key-alias fixture --ks-pass pass:only-disposable-pdf \
    --v2-signing-enabled true --v3-signing-enabled true --out "$staging/fixture.apk" "$staging/aligned.apk"
"$ANDROID_TOOLS/apksigner" verify --min-sdk-version 30 --verbose "$staging/fixture.apk"
meta=$("$ANDROID_TOOLS/aapt2" dump badging "$staging/fixture.apk")
grep -Eq "^package: name='pro\.veor\.notes\.isolatedpdfqa' versionCode='1'" <<< "$meta"
grep -Fx "minSdkVersion:'30'" <<< "$meta"
if grep -Eq '^uses-permission:' <<< "$meta"; then echo 'The disposable renderer must have no permissions.' >&2; exit 1; fi
tree=$("$ANDROID_TOOLS/aapt2" dump xmltree "$staging/fixture.apk" --file AndroidManifest.xml)
grep -E 'exported\(.*\)=false' <<< "$tree"
grep -E 'isolatedProcess\(.*\)=true' <<< "$tree"
if unzip -Z1 "$staging/fixture.apk" | grep -Eq '^assets/|\.(p12|pfx|pem|jks)$'; then
    echo 'Fixture APK must not include bundled keys or data assets.' >&2; exit 1
fi
# Do not overwrite any existing file, even if another local task changed the output path.
( set -C; cat -- "$staging/fixture.apk" > "$out" )
echo 'PASS offline JVM/javac/D8/APK verification. Android instrumentation not run.'
