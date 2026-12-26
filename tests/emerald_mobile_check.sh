#!/usr/bin/env bash
set -euo pipefail
out=android-proof/emerald-install
mkdir -p "$out"
diag() {
  set +e
  adb shell df -h /data >"$out/data.txt" 2>&1
  adb shell getprop ro.build.version.sdk >"$out/sdk.txt" 2>&1
  adb logcat -d -b crash -t 110 >"$out/emulator-crashes.txt" 2>&1
  adb logcat -d -t 900 -s ActivityManager PackageManager PackageInstaller vold lmkd >"$out/install-log.txt" 2>&1
}
trap diag EXIT
adb shell df -h /data
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 37
ready() {
  for i in $(seq 1 36); do
    if adb shell pm path android | grep -q '^package:' && adb shell cmd user is-user-unlocked 0 | grep -q true; then return; fi
    sleep 2
  done
  return 1
}
ready
# The emulator image can mark boot complete before PackageManager and user storage are ready.
# Stage once on this disposable AVD instead of opening a fragile streaming session.
adb push "$QA_APK" /data/local/tmp/notes-emerald-qa.apk
if ! adb shell pm install -g -r /data/local/tmp/notes-emerald-qa.apk | grep -q '^Success'; then
  sleep 4; ready
  if ! adb shell pm path pro.veor.notes | grep -q '^package:'; then
    adb shell pm install -g -r /data/local/tmp/notes-emerald-qa.apk | tee "$out/retry.txt" | grep -q '^Success'
  fi
fi
adb shell pm path pro.veor.notes
python3 -u tests/test_space_visual.py --manual-columns --html
python3 -u tests/test_emerald_layout.py
