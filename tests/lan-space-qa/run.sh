#!/usr/bin/env bash
set -euo pipefail
proof="$GITHUB_WORKSPACE/android-proof"; mkdir -p "$proof"
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 28
adb shell pm list features | grep -F 'android.hardware.type.television'
adb shell wm size > "$proof/device.txt"; adb shell wm density >> "$proof/device.txt"
grep -Fxq 'Physical size: 1920x1080' "$proof/device.txt"; grep -Fxq 'Physical density: 320' "$proof/device.txt"; ! grep -Fq Override "$proof/device.txt"
dst=/sdcard/Download/NotesTvLanQA; adb shell mkdir -p "$dst"
printf 'Disposable report fixture\n' > "$RUNNER_TEMP/TvLanReport.txt"
ffmpeg -hide_banner -loglevel error -f lavfi -i smptebars=size=720x480 -frames:v 1 -q:v 3 "$RUNNER_TEMP/TvLanPhotoB.jpg"
ffmpeg -hide_banner -loglevel error -f lavfi -i testsrc2=size=1280x720 -frames:v 1 -q:v 3 "$RUNNER_TEMP/TvLanPhotoA.jpg"
for f in TvLanPhotoB.jpg TvLanReport.txt TvLanPhotoA.jpg; do adb push "$RUNNER_TEMP/$f" "$dst/$f"; adb shell touch "$dst/$f"; sleep 1; done
for phase in layout; do
 work="$RUNNER_TEMP/candidate"; [[ "$phase" != base ]] || work="$RUNNER_TEMP/baseline"
 out="$proof/$phase"; mkdir -p "$out"; adb logcat -c
 rc=0; python3 "$GITHUB_WORKSPACE/tests/lan-space-qa/prepare.py" "$work" "$phase" > "$out/fixture.log" 2>&1 || rc=$?
 cat "$out/fixture.log"
 adb logcat -b events -d | grep -E 'am_anr|am_crash' > "$out/crashes.txt" || true
 adb logcat -d -s LanSpaceQA:I > "$out/observations.txt" || true
 for side in a b; do role=source; [[ "$side" == a ]] || role=receiver
   mkdir "$out/$role"
   adb pull "/sdcard/Android/data/pro.veor.notes.pairqa$side/files/lan-proof-$phase-$role/." "$out/$role/" || true
   adb shell am force-stop "pro.veor.notes.pairqa$side"
 done
 echo "source_sha=$(git -C "$work" rev-parse HEAD); fixture_exit=$rc" > "$out/source.txt"
 test "$rc" = 0
 ! grep -E 'pro\.veor\.notes\.pairqa[ab]' "$out/crashes.txt"
 case "$phase" in
  layout) grep -Fqx 'layout_complete=true' "$out/receiver/result.txt"; grep -Fqx 'source_layout_pair=true' "$out/source/result.txt";;
  base) grep -Fqx 'baseline_pair_rows_complete=true' "$out/receiver/result.txt";;
  online) grep -Fqx 'receiver_online_durable_before_process_restart=true' "$out/receiver/result.txt"; grep -Fqx 'source_online_durable_before_process_restart=true' "$out/source/result.txt";;
  toggle) grep -Fqx 'receiver_off_ui_verified=true' "$out/receiver/result.txt"; grep -Fqx 'source_peer_offline=true' "$out/source/result.txt";;
  reopen) grep -Fqx 'persisted_off_and_same_pair_reconnect=true' "$out/receiver/result.txt"; grep -Fqx 'source_reconnect=true' "$out/source/result.txt";;
 esac
done
