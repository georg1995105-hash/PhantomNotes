#!/usr/bin/env bash
# The API 36 Google keyboard's first-use handwriting tutorial can own input
# while the app EditText still reports focus. This CI keyboard suite does not
# exercise a stylus. Configure only its disposable local emulator.
set -euo pipefail
serial="$(adb get-serialno)"
[[ "$serial" =~ ^emulator-[0-9]+$ ]]
[[ "$(adb -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
adb -s "$serial" shell settings put secure stylus_handwriting_enabled 0
[[ "$(adb -s "$serial" shell settings get secure stylus_handwriting_enabled | tr -d '\r')" == 0 ]]
echo "CI emulator: stylus handwriting disabled; keyboard checks unchanged."
