#!/usr/bin/env bash
set -euo pipefail
proof="$GITHUB_WORKSPACE/android-proof"; mkdir -p "$proof"
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 28
adb shell pm list features | grep -F 'android.hardware.type.television'
[[ "$(adb get-serialno)" =~ ^emulator-[0-9]+$ ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
a=pro.veor.notes.discoveryqaa; b=pro.veor.notes.discoveryqab
sdk="$ANDROID_HOME/platforms/android-36/android.jar"; bt="$ANDROID_HOME/build-tools/36.0.0"
key="$RUNNER_TEMP/discovery-fixture.p12"
keytool -genkeypair -alias test -keyalg RSA -keysize 2048 -validity 2 -dname CN=DisposableLanDiscovery -keystore "$key" -storepass only-local -keypass only-local
mkdir "$RUNNER_TEMP/discovery-apks"
for version in baseline candidate; do
 work="$RUNNER_TEMP/$version"; cd "$work"
 sha="$BASE"; [[ "$version" != candidate ]] || sha="$CANDIDATE"; test "$(git rev-parse HEAD)" = "$sha"
 read -r VERSION CODE < <(python3 tests/release_identity.py manifest AndroidManifest.xml)
 tmp=$(mktemp -d)
 mkdir "$tmp/classes" "$tmp/dex" "$tmp/all"
 deps=vendor/core-3.5.3.jar
 javac --release 8 -encoding UTF-8 -proc:none -cp "$sdk:build/classes:$deps" -d "$tmp/classes" "$GITHUB_WORKSPACE/tests/discovery-fallback-qa/DiscoveryQA.java" "$GITHUB_WORKSPACE/tests/discovery-fallback-qa/NoNsdQAApplication.java"
 "$bt/d8" --min-api 28 --lib "$sdk" --classpath build/classes --classpath "$deps" --output "$tmp/dex" $(find "$tmp/classes" -name '*.class')
 shopt -s nullglob
 dex=(build/dex/classes*.dex); ((${#dex[@]}>0)); cp "${dex[@]}" "$tmp/all/"; cp "$tmp/dex/classes.dex" "$tmp/all/classes$((${#dex[@]}+1)).dex"
 for pkg in "$a" "$b"; do
 cat > "$tmp/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$pkg" android:versionCode="$CODE" android:versionName="$VERSION">
 <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="34"/>
 <uses-permission android:name="android.permission.INTERNET"/>
 <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
 <uses-permission android:name="android.permission.ACCESS_WIFI_STATE"/>
 <uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE"/>
 <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
 <uses-permission android:name="android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE"/>
 <uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>
 <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE"/>
 <queries><package android:name="$a"/><package android:name="$b"/></queries>
 <instrumentation android:name="pro.veor.notes.DiscoveryQA" android:targetPackage="$pkg"/>
 <application android:name="pro.veor.notes.NoNsdQAApplication" android:allowBackup="false" android:theme="@style/AppTheme" android:label="Discovery QA">
  <activity android:name="pro.veor.notes.SpaceActivity" android:exported="false"/>
  <activity android:name="pro.veor.notes.SpaceDevices" android:exported="false"/>
  <activity android:name="pro.veor.notes.SpacePair" android:exported="false"/>
  <service android:name="pro.veor.notes.SpaceService" android:exported="false" android:foregroundServiceType="connectedDevice"/>
 </application>
</manifest>
XML
 old="$tmp/$pkg.apk"
 "$bt/aapt2" link -I "$sdk" --manifest "$tmp/AndroidManifest.xml" -o "$old" build/res.zip
 (cd "$tmp/all" && zip -q "$old" classes*.dex)
 "$bt/zipalign" -f -P 16 4 "$old" "$tmp/$pkg.aligned.apk"
 "$bt/apksigner" sign --ks "$key" --ks-key-alias test --ks-pass pass:only-local --out "$RUNNER_TEMP/discovery-apks/$version-$pkg.apk" "$tmp/$pkg.aligned.apk"
 "$bt/apksigner" verify "$RUNNER_TEMP/discovery-apks/$version-$pkg.apk"
 done
 rm -rf "$tmp"
 printf '%s %s %s\n' "$sha" "$VERSION" "$CODE" > "$proof/$version.source"
done
cd "$GITHUB_WORKSPACE"
for p in "$a" "$b"; do adb install --no-incremental "$RUNNER_TEMP/discovery-apks/baseline-$p.apk"; done
adb shell pm grant "$a" android.permission.READ_EXTERNAL_STORAGE
dst=/sdcard/Download/NotesDiscoveryQA; adb shell mkdir -p "$dst"
ffmpeg -hide_banner -loglevel error -f lavfi -i smptebars=size=1920x1080 -frames:v 1 -threads 1 -q:v 3 "$RUNNER_TEMP/DiscoveryPhotoB.jpg"
ffmpeg -hide_banner -loglevel error -f lavfi -i testsrc2=size=4096x3072 -frames:v 1 -threads 1 -q:v 3 "$RUNNER_TEMP/DiscoveryPhotoA.jpg"
adb push "$RUNNER_TEMP/DiscoveryPhotoB.jpg" "$dst/DiscoveryPhotoB.jpg"; sleep 1
adb push "$RUNNER_TEMP/DiscoveryPhotoA.jpg" "$dst/DiscoveryPhotoA.jpg"; adb shell touch "$dst/DiscoveryPhotoA.jpg"
adb shell "sha256sum '$dst'/*" > "$proof/before-hashes.txt"
collect(){ local phase="$1" side="$2" pkg="$3" out="$4"; mkdir -p "$out/$phase-$side"; adb pull "/sdcard/Android/data/$pkg/files/discovery-proof-$phase-$side/." "$out/$phase-$side/" >/dev/null || true; }
for phase in seed old-offline discover stale; do
 if [[ "$phase" == discover ]]; then for p in "$a" "$b"; do adb install -r --no-incremental "$RUNNER_TEMP/discovery-apks/candidate-$p.apk"; done; fi
 out="$proof/$phase"; mkdir "$out"; adb logcat -c
 ticket=$(openssl rand -hex 32)
 timeout 240s adb shell am instrument -w -e phase "$phase" -e fixture_ticket "$ticket" "$a/pro.veor.notes.DiscoveryQA" > "$out/source.log" 2>&1 & first=$!
 for i in {1..70}; do grep -Eq '^INSTRUMENTATION_STATUS: port=[0-9]+' "$out/source.log" && break; kill -0 "$first" 2>/dev/null || break; sleep 1; done
 port=$(sed -nE 's/^INSTRUMENTATION_STATUS: port=([0-9]+).*/\1/p' "$out/source.log" | tail -1)
 if ! [[ "$port" =~ ^[0-9]+$ && "$port" -gt 0 && "$port" -lt 65536 ]]; then cat "$out/source.log"; exit 1; fi
 rc=0; timeout 115s adb shell am instrument -w -e phase "$phase" -e fixture_ticket "$ticket" -e fixture_port "$port" "$b/pro.veor.notes.DiscoveryQA" > "$out/receiver.log" 2>&1 || rc=$?
 collect "$phase" b "$b" "$out"
 if [[ "$phase" == discover && "$rc" == 0 ]] && grep -Fq 'PASS discovery discover' "$out/receiver.log"; then
   # Only receiver process restarts; source stays on the same live production port.
   adb shell am force-stop "$b"
   timeout 105s adb shell am instrument -w -e phase cache -e fixture_ticket "$ticket" -e fixture_port "$port" "$b/pro.veor.notes.DiscoveryQA" > "$out/cache-receiver.log" 2>&1 || rc=$?
   collect cache b "$b" "$out"
 fi
 wait "$first" || rc=1
 collect "$phase" a "$a" "$out"
 cat "$out/source.log" "$out/receiver.log"; if [[ -f "$out/cache-receiver.log" ]]; then cat "$out/cache-receiver.log"; fi
 adb logcat -b events -d | grep -E 'am_anr|am_crash' > "$out/crashes.txt" || true
 adb logcat -d -s DiscoveryQA:I > "$out/observations.txt" || true
 adb shell am force-stop "$a"; adb shell am force-stop "$b"
 test "$rc" = 0; grep -Fq "PASS discovery $phase" "$out/source.log"; grep -Fq "PASS discovery $phase" "$out/receiver.log"
 if [[ "$phase" == discover ]]; then grep -Fq 'PASS discovery cache' "$out/cache-receiver.log"; fi
 ! grep -E 'pro\.veor\.notes\.discoveryqa[ab]' "$out/crashes.txt"
 adb shell "sha256sum '$dst'/*" > "$proof/after-$phase-hashes.txt"; cmp "$proof/before-hashes.txt" "$proof/after-$phase-hashes.txt"
done
