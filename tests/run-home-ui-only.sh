#!/usr/bin/env bash
set -euo pipefail
bash tests/configure-ci-emulator-input.sh
mkdir -p android-proof/home-nav
echo 'QA only: baseline is the digest-pinned official 1.5.37 package resigned with same lab cert as candidate; no production signing or user data.'
adb install -g "$RUNNER_TEMP/notes-previous-lab.apk"
adb shell wm density 160
adb shell wm size 412x780
pkg_info() { adb shell dumpsys package pro.veor.notes | grep -m1 -E 'firstInstallTime=' | tr -d '\r'; }
before=$(pkg_info); test -n "$before"; echo "$before"
python3 -u tests/test_home_navigation.py before
python3 -u tests/test_backup_settings_row.py before
adb install -r -g "$QA_APK"
after=$(pkg_info); test "$before" = "$after"; echo "PASS same installation 1.5.37->1.5.38: $after"
python3 -u tests/test_home_navigation.py after
python3 -u tests/test_backup_settings_row.py after
