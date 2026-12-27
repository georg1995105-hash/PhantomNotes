#!/usr/bin/env bash
set -euo pipefail
cd "$RUNNER_TEMP/html-candidate"
test "$(git rev-parse HEAD)" = "$CANDIDATE"
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 36
[[ "$(adb get-serialno)" =~ ^emulator-[0-9]+$ ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
# Preserve the protected suite's actual input and display configuration.
bash tests/configure-ci-emulator-input.sh
VERSION=$(cat "$RUNNER_TEMP/html-version")
adb install -g "Notes-$VERSION.apk"
adb shell appops set --uid pro.veor.notes MANAGE_EXTERNAL_STORAGE allow
adb shell wm size > android-proof/device.txt; adb shell wm density >> android-proof/device.txt
rc=0
timeout 240s python3 -u tests/test_space_html_first_paint.py > android-proof/first-paint.log 2>&1 || rc=$?
cat android-proof/first-paint.log
adb exec-out screencap -p > android-proof/final.png || true
adb shell uiautomator dump /sdcard/notes-first-paint-proof.xml >/dev/null 2>&1 && adb pull /sdcard/notes-first-paint-proof.xml android-proof/final.xml >/dev/null || true
adb logcat -b crash -d -t 100 > android-proof/crashes.txt || true
printf '%s\n' "$rc" > android-proof/test-exit.txt
test "$rc" = 0
grep -Fq 'PASS first composed frame, unchanged authored white/HTML bytes, no toolbar, and one Back to same filtered list' android-proof/first-paint.log
