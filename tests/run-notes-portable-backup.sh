#!/usr/bin/env bash
# One booted disposable Android emulator, two separate fixture package UIDs.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?}"
sdk="${ANDROID_JAR:-$ANDROID_HOME/platforms/android-36/android.jar}"
bt="${ANDROID_TOOLS:-$ANDROID_HOME/build-tools/36.0.0}"
mapfile -t serials < <(adb devices | awk 'NR>1 && $2=="device" {print $1}')
[[ "${#serials[@]}" == 1 && "${serials[0]}" =~ ^emulator-[0-9]+$ ]]
export ANDROID_SERIAL="${serials[0]}"
[[ $(adb shell getprop ro.kernel.qemu | tr -d '\r') == 1 || $(adb shell getprop ro.boot.qemu | tr -d '\r') == 1 ]]
a=pro.veor.notes.backupqaa;b=pro.veor.notes.backupqab
tmp=$(mktemp -d)
ok=()
cleanup(){ code=$?;set +e; for p in "${ok[@]}";do adb uninstall "$p" >/dev/null;done; rm -rf -- "$tmp";exit "$code"; }
trap cleanup EXIT
for p in "$a" "$b";do [[ -z "$(adb shell pm path "$p" | tr -d '\r')" ]];done
mkdir "$tmp/classes" "$tmp/dex"
deps="vendor/core-3.5.3.jar"
javac --release 8 -encoding UTF-8 -proc:none -cp "$sdk:build/classes:$deps" -d "$tmp/classes" tests/PortableBackupProof.java
"$bt/d8" --min-api 28 --lib "$sdk" --classpath build/classes --classpath "$deps" --output "$tmp/dex" $(find "$tmp/classes" -name '*.class')
shopt -s nullglob
dex=(build/dex/classes*.dex)
(( ${#dex[@]} > 0 ))
mkdir "$tmp/all"; cp "${dex[@]}" "$tmp/all/"
cp "$tmp/dex/classes.dex" "$tmp/all/classes$((${#dex[@]}+1)).dex"
keytool -genkeypair -alias test -keyalg RSA -keysize 2048 -validity 2 -dname CN=DisposableBackupQA -keystore "$tmp/fixture.p12" -storepass only-local -keypass only-local >/dev/null 2>&1
for p in "$a" "$b"; do
cat > "$tmp/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$p">
 <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="34"/>
 <instrumentation android:name="pro.veor.notes.PortableBackupProof" android:targetPackage="$p"/>
 <application android:allowBackup="false" android:debuggable="true" android:theme="@style/AppTheme" android:label="Portable backup fixture">
 <activity android:name="pro.veor.notes.MainActivity" android:exported="true"/>
 </application>
</manifest>
XML
"$bt/aapt2" link -I "$sdk" --manifest "$tmp/AndroidManifest.xml" -o "$tmp/$p.apk" build/res.zip
(cd "$tmp/all" && zip -q "$tmp/$p.apk" classes*.dex)
"$bt/zipalign" -f -P 16 4 "$tmp/$p.apk" "$tmp/$p.aligned.apk"
"$bt/apksigner" sign --ks "$tmp/fixture.p12" --ks-key-alias test --ks-pass pass:only-local --out "$tmp/$p.signed.apk" "$tmp/$p.aligned.apk"
adb install --no-incremental -g "$tmp/$p.signed.apk"; ok+=("$p")
done
adb shell am instrument -w -e step export "$a/pro.veor.notes.PortableBackupProof" | tee "$tmp/a.out"
grep -Fq 'assertions=PASS export' "$tmp/a.out"
adb exec-out run-as "$a" cat files/fixture.pnbackup > "$tmp/synthetic.pnbackup"
test -s "$tmp/synthetic.pnbackup"
adb shell run-as "$b" mkdir -p files
adb shell -T "run-as $b sh -c 'cat >files/fixture.pnbackup'" < "$tmp/synthetic.pnbackup"
adb exec-out run-as "$a" cat files/second.pnbackup > "$tmp/second.pnbackup"
adb shell -T "run-as $b sh -c 'cat >files/second.pnbackup'" < "$tmp/second.pnbackup"
adb shell am instrument -w -e step import "$b/pro.veor.notes.PortableBackupProof" | tee "$tmp/b.out"
grep -Fq 'assertions=PASS import' "$tmp/b.out"
echo TWO_INSTALLS_TEST_PASS
