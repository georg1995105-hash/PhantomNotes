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
a=pro.veor.notes.independentqaa; b=pro.veor.notes.independentqab
tmp=$(mktemp -d)
ok=(); oldsize=$(adb shell wm size | sed -n 's/^Override size: //p' | tr -d '\r')
olddpi=$(adb shell wm density | sed -n 's/^Override density: //p' | tr -d '\r')
cleanup(){ code=$?; set +e; for p in "${ok[@]}"; do adb uninstall "$p" >/dev/null; done
  adb shell wm size "${oldsize:-reset}"; adb shell wm density "${olddpi:-reset}"; rm -rf -- "$tmp"; exit "$code"; }
trap cleanup EXIT
for p in "$a" "$b"; do ! adb shell pm list packages | tr -d '\r' | grep -Fxq "package:$p"; done
adb shell wm size 640x1280; adb shell wm density 320
mkdir "$tmp/classes" "$tmp/dex"
deps="vendor/core-3.5.3.jar"
javac --release 8 -encoding UTF-8 -proc:none -cp "$sdk:build/classes:$deps" -d "$tmp/classes" tests/NotesIndependentCopyTest.java
"$bt/d8" --min-api 28 --lib "$sdk" --classpath build/classes --classpath "$deps" --output "$tmp/dex" $(find "$tmp/classes" -name '*.class')
shopt -s nullglob
dex=(build/dex/classes*.dex)
(( ${#dex[@]} > 0 ))
mkdir "$tmp/all"; cp "${dex[@]}" "$tmp/all/"
cp "$tmp/dex/classes.dex" "$tmp/all/classes$((${#dex[@]}+1)).dex"
keytool -genkeypair -alias test -keyalg RSA -keysize 2048 -validity 2 -dname CN=DisposableIndependentCopyQA -keystore "$tmp/fixture.p12" -storepass only-local -keypass only-local >/dev/null 2>&1
packages=("$a" "$b")
if [[ "${RESUME_PROOF:-0}" == 1 ]]; then packages=("$a" "$a"); fi
index=0
for p in "${packages[@]}"; do
index=$((index+1)); fixture_code=1
if [[ "${RESUME_PROOF:-0}" == 1 ]]; then fixture_code=$((79+index)); fi
if [[ "$p" == "$b" && "${COPY_MIXED:-0}" == 1 ]] || [[ "${RESUME_PROOF:-0}" == 1 && "$index" == 1 ]]; then
  test -n "${VERIFIED_BASELINE_APK:-}"
  mkdir "$tmp/old"
  unzip -q "$VERIFIED_BASELINE_APK" 'classes*.dex' -d "$tmp/old"
  count=$(find "$tmp/old" -name 'classes*.dex' | wc -l)
  (( count > 0 ))
  cp "$tmp/dex/classes.dex" "$tmp/old/classes$((count+1)).dex"
  dexdir="$tmp/old"
else dexdir="$tmp/all"; fi
cat > "$tmp/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$p" android:versionCode="$fixture_code">
 <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="34"/>
 <uses-permission android:name="android.permission.INTERNET"/><uses-permission android:name="android.permission.CAMERA"/>
 <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/><uses-permission android:name="android.permission.ACCESS_WIFI_STATE"/>
 <uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE"/>
 <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/><uses-permission android:name="android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE"/>
 <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED"/>
 <uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>
 <queries><package android:name="$a"/><package android:name="$b"/></queries>
 <instrumentation android:name="pro.veor.notes.NotesIndependentCopyTest" android:targetPackage="$p"/>
 <application android:allowBackup="false" android:theme="@style/AppTheme" android:label="Disposable copy fixture">
  <activity android:name="pro.veor.notes.MainActivity" android:exported="true"/>
  <service android:name="pro.veor.notes.NoteSync" android:exported="true" android:permission="android.permission.BIND_JOB_SERVICE"/>
  <activity android:name="pro.veor.notes.SpaceDevices" android:exported="false"/>
  <activity android:name="pro.veor.notes.SpacePair" android:exported="false"/>
  <activity android:name="pro.veor.notes.SpaceCamera" android:exported="false"/>
  <service android:name="pro.veor.notes.SpaceService" android:exported="false" android:foregroundServiceType="connectedDevice"/>
 </application>
</manifest>
XML
"$bt/aapt2" link -I "$sdk" --manifest "$tmp/AndroidManifest.xml" -o "$tmp/$p.apk" build/res.zip
(cd "$dexdir" && zip -q "$tmp/$p.apk" classes*.dex)
"$bt/zipalign" -f -P 16 4 "$tmp/$p.apk" "$tmp/$p.aligned.apk"
"$bt/apksigner" sign --ks "$tmp/fixture.p12" --ks-key-alias test --ks-pass pass:only-local --out "$tmp/$p.signed.apk" "$tmp/$p.aligned.apk"
adb install --no-incremental -r -g "$tmp/$p.signed.apk"; test -n "${ok[0]:-}" && [[ "${RESUME_PROOF:-0}" == 1 ]] || ok+=("$p")
if [[ "${RESUME_PROOF:-0}" == 1 ]]; then
 stage=before; [[ "$index" == 1 ]] || stage=after
 function proof(){ timeout 120s adb shell am instrument -w -e regression "$1" "$p/pro.veor.notes.NotesIndependentCopyTest" > "$tmp/proof.log"; cat "$tmp/proof.log"; if ! grep -Fq "PASS foreground consent $1" "$tmp/proof.log"; then
   adb logcat -d -b crash -t 90 | grep -E 'AndroidRuntime: (FATAL|Process: pro.veor|Caused by:|[a-zA-Z.]+(Exception|Error)|[[:space:]]+at pro.veor.notes)' | sed -E 's#(/data/[^ ]+|[[:xdigit:]]{18,})#[redacted]#g' | tail -n 25 || true
   return 1
 fi; }
 proof "$stage"
 if [[ "$stage" == after ]]; then adb shell am force-stop "$p"; proof restart; fi
fi
done
if [[ "${RESUME_PROOF:-0}" == 1 ]]; then exit 0; fi
ticket=$(openssl rand -hex 32)
tag=$(openssl rand -hex 5)
variant=current; [[ "${COPY_MIXED:-0}" == 0 ]] || variant=previous
for mode in new restart; do
  for p in "$a" "$b"; do adb shell am force-stop "$p"; done
  timeout 200s adb shell am instrument -w -e role a -e mode "$mode" -e variant "$variant" -e tag "$tag" -e fixture_ticket "$ticket" "$a/pro.veor.notes.NotesIndependentCopyTest" > "$tmp/a.log" 2>&1 & first=$!
  for i in {1..60};do grep -Eq '^INSTRUMENTATION_STATUS: port=[0-9]+' "$tmp/a.log" && break; kill -0 "$first" 2>/dev/null || break;sleep 1;done
  port=$(sed -nE 's/^INSTRUMENTATION_STATUS: port=([0-9]+).*/\1/p' "$tmp/a.log" | tail -1)
  [[ "$port" =~ ^[0-9]+$ ]] || { cat "$tmp/a.log"; exit 1; }
  timeout 200s adb shell am instrument -w -e role b -e mode "$mode" -e variant "$variant" -e tag "$tag" -e fixture_ticket "$ticket" -e port "$port" "$b/pro.veor.notes.NotesIndependentCopyTest" > "$tmp/b.log" 2>&1
  wait "$first" || true
  cat "$tmp/a.log" "$tmp/b.log"
  for who in a b;do grep -Fq 'PASS signed independent copy fixture' "$tmp/$who.log";done
done
echo 'PASS: trusted existing Android pair, stored ordinary recovered copies, local hide on each side and durable restart.'
