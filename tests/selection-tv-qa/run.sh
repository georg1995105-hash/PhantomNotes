#!/usr/bin/env bash
set -euo pipefail
work="$RUNNER_TEMP/candidate"; cd "$work"
test "$(git rev-parse HEAD)" = "$CANDIDATE"
sdk="$ANDROID_HOME/platforms/android-36/android.jar"; bt="$ANDROID_HOME/build-tools/36.0.0"
pkg=pro.veor.notes.selectiontvqa
proof="$GITHUB_WORKSPACE/android-proof"; mkdir -p "$proof"
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 28
adb shell pm list features | grep -F 'android.hardware.type.television'
adb shell wm size > "$proof/device.txt"; adb shell wm density >> "$proof/device.txt"
grep -Fxq 'Physical size: 1920x1080' "$proof/device.txt"; grep -Fxq 'Physical density: 320' "$proof/device.txt"; ! grep -Fq Override "$proof/device.txt"
dst=/sdcard/Download/NotesAdvTvQA; adb shell mkdir -p "$dst"
printf 'Disposable local report\n' > "$RUNNER_TEMP/TvAdvReport.txt"
ffmpeg -hide_banner -loglevel error -f lavfi -i smptebars=size=720x480 -frames:v 1 -q:v 3 "$RUNNER_TEMP/TvAdvPhotoB.jpg"
ffmpeg -hide_banner -loglevel error -f lavfi -i testsrc2=size=1280x720 -frames:v 1 -q:v 3 "$RUNNER_TEMP/TvAdvPhotoA.jpg"
ffmpeg -hide_banner -loglevel error -f lavfi -i testsrc2=size=640x360:rate=15 -t 3 -c:v libx264 -pix_fmt yuv420p -movflags +faststart "$RUNNER_TEMP/TvAdvClip.mp4"
for f in TvAdvPhotoB.jpg TvAdvReport.txt TvAdvClip.mp4 TvAdvPhotoA.jpg; do adb push "$RUNNER_TEMP/$f" "$dst/$f"; adb shell touch "$dst/$f"; sleep 1; done
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
mkdir "$tmp/classes" "$tmp/dex" "$tmp/all"
deps=vendor/core-3.5.3.jar
javac --release 8 -encoding UTF-8 -proc:none -cp "$sdk:build/classes:$deps" -d "$tmp/classes" "$GITHUB_WORKSPACE/tests/selection-tv-qa/SelectionTvQA.java"
"$bt/d8" --min-api 28 --lib "$sdk" --classpath build/classes --classpath "$deps" --output "$tmp/dex" $(find "$tmp/classes" -name '*.class')
shopt -s nullglob
dex=(build/dex/classes*.dex); ((${#dex[@]}>0)); cp "${dex[@]}" "$tmp/all/"; cp "$tmp/dex/classes.dex" "$tmp/all/classes$((${#dex[@]}+1)).dex"
cat > "$tmp/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$pkg">
 <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="34"/>
 <uses-permission android:name="android.permission.INTERNET"/>
 <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
 <uses-permission android:name="android.permission.ACCESS_WIFI_STATE"/>
 <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE"/>
 <instrumentation android:name="pro.veor.notes.SelectionTvQA" android:targetPackage="$pkg"/>
 <application android:allowBackup="false" android:theme="@style/AppTheme" android:label="Advanced TV QA" android:icon="@drawable/icon">
  <activity android:name="pro.veor.notes.MainActivity" android:launchMode="singleTop" android:exported="false"/>
  <activity android:name="pro.veor.notes.SpaceActivity" android:exported="false"/>
  <activity android:name="pro.veor.notes.SpaceDevices" android:exported="false"/>
  <activity android:name="pro.veor.notes.SpacePair" android:exported="false"/>
  <service android:name="pro.veor.notes.SpaceService" android:exported="false" android:foregroundServiceType="connectedDevice"/>
 </application>
</manifest>
XML
"$bt/aapt2" link -I "$sdk" --manifest "$tmp/AndroidManifest.xml" -o "$tmp/fixture.apk" build/res.zip
(cd "$tmp/all" && zip -q "$tmp/fixture.apk" classes*.dex)
"$bt/zipalign" -f -P 16 4 "$tmp/fixture.apk" "$tmp/fixture.aligned.apk"
keytool -genkeypair -alias test -keyalg RSA -keysize 2048 -validity 2 -dname CN=DisposableSelectionTvQA -keystore "$tmp/fixture.p12" -storepass only-local -keypass only-local >/dev/null 2>&1
"$bt/apksigner" sign --ks "$tmp/fixture.p12" --ks-key-alias test --ks-pass pass:only-local --out "$tmp/fixture.signed.apk" "$tmp/fixture.aligned.apk"
adb shell "sha256sum '$dst'/*" > "$proof/before-hashes.txt"
adb install --no-incremental "$tmp/fixture.signed.apk"
adb shell pm grant "$pkg" android.permission.READ_EXTERNAL_STORAGE
adb logcat -c
rc=0
timeout 220s adb shell am instrument -w "$pkg/pro.veor.notes.SelectionTvQA" > "$proof/fixture.log" 2>&1 || rc=$?
cat "$proof/fixture.log"
adb logcat -b events -d | grep -E 'am_anr|am_crash' > "$proof/crashes.txt" || true
adb logcat -d -s SelectionTvQA:I > "$proof/observations.txt" || true
adb pull "/sdcard/Android/data/$pkg/files/selection-proof/." "$proof/" || true
adb shell "sha256sum '$dst'/*" > "$proof/after-hashes.txt"; cmp "$proof/before-hashes.txt" "$proof/after-hashes.txt"
echo "source_sha=$(git rev-parse HEAD); fixture_exit=$rc" > "$proof/source.txt"
test "$rc" = 0; grep -Fq 'PASS TV longpress selection fixture' "$proof/fixture.log"; grep -Fqx 'selection_complete=true' "$proof/result.txt"; ! grep -Fq "$pkg" "$proof/crashes.txt"
