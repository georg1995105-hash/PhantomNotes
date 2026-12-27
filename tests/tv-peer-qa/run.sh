#!/usr/bin/env bash
set -euo pipefail
candidate=a3b702915f76a53464727646f88dc113f8feb924
base=43758362f84d515373f5a11c594612e0825520da
proof="$GITHUB_WORKSPACE/android-proof"; mkdir -p "$proof"
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 28
adb shell pm list features | grep -F 'android.hardware.type.television'
adb shell getprop dalvik.vm.heapgrowthlimit > "$proof/emulator-heap.txt"
adb shell wm size >> "$proof/emulator-heap.txt"
dst=/sdcard/Download/NotesTvPeerQA; adb shell mkdir -p "$dst"
ffmpeg -hide_banner -loglevel error -f lavfi -i testsrc2=size=4096x3072 -frames:v 1 -q:v 3 "$RUNNER_TEMP/TvPeerZoom12MP.jpg"
ffmpeg -hide_banner -loglevel error -f lavfi -i smptebars=size=1680x1050 -frames:v 1 -q:v 3 "$RUNNER_TEMP/TvPeerZoomB.jpg"
ffmpeg -hide_banner -loglevel error -f lavfi -i testsrc2=size=640x360:rate=15 -t 25 -c:v libx264 -pix_fmt yuv420p -movflags +faststart "$RUNNER_TEMP/TvPeerClip.mp4"
for f in TvPeerClip.mp4 TvPeerZoomB.jpg TvPeerZoom12MP.jpg; do adb push "$RUNNER_TEMP/$f" "$dst/$f"; sleep 1; done
for phase in baseline candidate; do
  work="$RUNNER_TEMP/$phase"
  out="$proof/$phase"; mkdir -p "$out"; adb logcat -c
  rc=0; python3 "$GITHUB_WORKSPACE/tests/tv-peer-qa/prepare.py" "$work" "$phase" > "$out/fixture.log" 2>&1 || rc=$?
  cat "$out/fixture.log"
  adb shell dumpsys meminfo pro.veor.notes.pairqab > "$out/meminfo.txt" || true
  adb logcat -b events -d | grep -E 'am_anr|am_crash' > "$out/crashes.txt" || true
  adb logcat -d -s TvPhotoQA:I > "$out/observations.txt" || true
  adb pull "/sdcard/Android/data/pro.veor.notes.pairqab/files/tv-proof-$phase/." "$out/" || true
  adb shell am force-stop pro.veor.notes.pairqaa; adb shell am force-stop pro.veor.notes.pairqab
  echo "source_sha=$(git -C "$work" rev-parse HEAD); fixture_exit=$rc" > "$out/source.txt"
  if [[ "$phase" == candidate ]]; then
    test "$rc" = 0; test -s "$out/result.txt"; grep -Fqx 'background_foreground_focus=true' "$out/result.txt"
    grep -Fq 'complete=true' "$out/result.txt"; ! grep -E 'pro\.veor\.notes\.pairqa[ab]' "$out/crashes.txt"
  fi
done
