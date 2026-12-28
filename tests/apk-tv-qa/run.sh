#!/usr/bin/env bash
set -euo pipefail
proof="$GITHUB_WORKSPACE/android-proof"; mkdir -p "$proof"
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 28
adb shell pm list features | grep -F 'android.hardware.type.television'
adb shell getprop ro.product.cpu.abilist | tee "$proof/abi.txt"
dest=/sdcard/Download/NotesInstallQA; adb shell mkdir -p "$dest"
work="$RUNNER_TEMP/fixture-apk"; mkdir -p "$work"; cd "$work"
for item in LocalProbe RemoteProbe Unsigned TooNew AbiOnly; do
 pkg="pro.veor.fixture.${item,,}"; min=23; [[ "$item" != TooNew ]] || min=30
 cat > AndroidManifest.xml <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$pkg" android:versionCode="1" android:versionName="1"><uses-sdk android:minSdkVersion="$min" android:targetSdkVersion="28"/><application android:hasCode="false" android:label="Synthetic $item" android:allowBackup="false"/></manifest>
XML
 "$ANDROID_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest AndroidManifest.xml -o unsigned.apk
 if [[ "$item" == AbiOnly ]];then
  abi=arm64-v8a
  ! grep -Fqw "$abi" "$proof/abi.txt"
  native=$(find "$RUNNER_TEMP/candidate/build/ocr/lib/$abi" -type f -name '*.so' -print -quit);test -n "$native"
  mkdir -p "lib/$abi";cp "$native" "lib/$abi/libfixture.so";zip -q unsigned.apk "lib/$abi/libfixture.so"
 fi
 "$ANDROID_TOOLS/zipalign" -f -P 16 4 unsigned.apk aligned.apk
 if [[ "$item" == Unsigned ]]; then cp aligned.apk "$item.apk";else "$ANDROID_TOOLS/apksigner" sign --ks "$RUNNER_TEMP/fixture.p12" --ks-key-alias test --ks-pass pass:only-local --out "$item.apk" aligned.apk
 "$ANDROID_TOOLS/apksigner" verify --verbose "$item.apk";fi
 adb push "$item.apk" "$dest/$item.apk"
done
printf 'plain disposable text, not an APK\n' > Corrupt.apk; adb push Corrupt.apk "$dest/Corrupt.apk"
for pair in 'TooNew OLDER_SDK' 'AbiOnly NO_MATCHING_ABIS';do
 read -r item why <<< "$pair";out=$(adb install --no-incremental "$item.apk" 2>&1 || true)
 printf '%s: %s\n' "$item" "$out" >> "$proof/platform-declines.txt";grep -Fq "INSTALL_FAILED_$why" <<< "$out"
done
sha256sum LocalProbe.apk RemoteProbe.apk Unsigned.apk TooNew.apk Corrupt.apk > "$proof/fixture-sha256.txt"
for phase in base candidate; do
 d="$RUNNER_TEMP/$phase"; mkdir "$proof/$phase"; adb logcat -c
 rc=0; python3 "$GITHUB_WORKSPACE/tests/apk-tv-qa/prepare.py" "$d" "$phase" > "$proof/$phase/instrumentation.txt" 2>&1 || rc=$?
 cat "$proof/$phase/instrumentation.txt"
 adb logcat -d -s APKTV28:I PackageInstaller:I PackageManager:I AndroidRuntime:E > "$proof/$phase/android.txt" || true
 tail -90 "$proof/$phase/android.txt"
 adb shell dumpsys window windows | grep -E 'mCurrentFocus|mFocusedApp' > "$proof/$phase/window.txt" || true
 adb shell uiautomator dump /sdcard/installer-proof.xml >/dev/null 2>&1 && adb pull /sdcard/installer-proof.xml "$proof/$phase/screen.xml" || true
 git -C "$d" rev-parse HEAD | tee "$proof/$phase/source-sha.txt"
 test "$rc" = 0
 if [[ "$phase" == candidate ]]; then
 for pair in 'localprobe LocalProbe' 'remoteprobe RemoteProbe'; do
 read -r pkg f <<< "$pair"; basepath=$(adb shell pm path "pro.veor.fixture.$pkg" | tr -d '\r' | sed -n 's/^package://p'|head -1)
 test -n "$basepath"; adb pull "$basepath" "$work/installed-$pkg.apk"; cmp "$work/$f.apk" "$work/installed-$pkg.apk"; echo "system-installed $pkg identical to source" >> "$proof/$phase/result.txt"
 done;fi
 for side in a b; do adb shell am force-stop "pro.veor.notes.pairqa$side";done
done
