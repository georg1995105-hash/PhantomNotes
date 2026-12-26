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
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 36
ready() {
  local ok pkg
  for i in $(seq 1 36); do
    pkg=$(adb shell pm path android | tr -d '\r' || true)
    ok=$(adb shell "mkdir -p /sdcard/Download/NotesEmeraldQA && echo ready >/sdcard/Download/NotesEmeraldQA/.avd-ready && cat /sdcard/Download/NotesEmeraldQA/.avd-ready" | tr -d '\r' || true)
    if [[ "$pkg" == package:* && "$ok" == ready ]]; then echo "PackageManager and disposable emulated storage ready"; return; fi
    if [[ $i == 1 || $i == 36 ]]; then echo "PM=$pkg storage=$ok; state=$(adb shell am get-started-user-state 0)"; fi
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
set +e
python3 -u tests/test_space_visual.py --manual-columns --html
legacy_rc=$?
python3 - <<'PYQA'
import sys,tempfile
from pathlib import Path
sys.path.insert(0,"tests")
from test_space_visual import adb,fixture,FIXTURES
adb("shell","mkdir","-p",FIXTURES)
with tempfile.TemporaryDirectory() as td:
 f=Path(td)/"QA-11.png";f.write_bytes(fixture(11));adb("push",str(f),FIXTURES+"/")
PYQA
python3 -u tests/test_emerald_layout.py
layout_rc=$?
set -e
echo "Independent UI checks: file/HTML pixels=$legacy_rc adaptive-layout=$layout_rc"
test "$legacy_rc" = 0 && test "$layout_rc" = 0
