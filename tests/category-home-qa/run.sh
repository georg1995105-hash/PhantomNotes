#!/usr/bin/env bash
set -euo pipefail
pkg=pro.veor.notes.categoryhomeqa
proof="$GITHUB_WORKSPACE/android-proof"; mkdir -p "$proof"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
api=$(adb shell getprop ro.build.version.sdk | tr -d '\r'); test "$api" = "$QA_API"
adb shell wm size > "$proof/device.txt"; adb shell wm density >> "$proof/device.txt"
if [[ "$QA_API" == 28 ]]; then adb shell pm list features | grep -F 'android.hardware.type.television'; else ! adb shell pm list features | grep -F 'android.hardware.type.television'; fi
(cd qa-apks && sha256sum -c sha256.txt)
grep -Fq "$BASE " qa-apks/baseline.source; grep -Fq "$CANDIDATE " qa-apks/candidate.source
cp qa-apks/{baseline,candidate}.source "$proof/"
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
adb install -g --no-incremental qa-apks/baseline.apk
if [[ "$QA_API" == 28 ]]; then adb shell pm grant "$pkg" android.permission.READ_EXTERNAL_STORAGE; else adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow; fi
dst=/sdcard/Download/NotesCategoryQA; adb shell mkdir -p "$dst"
ffmpeg -hide_banner -loglevel error -f lavfi -i testsrc2=size=1280x720 -frames:v 1 -q:v 3 "$tmp/CategoryQA-Photo.jpg"
ffmpeg -hide_banner -loglevel error -f lavfi -i smptebars=size=720x480 -frames:v 1 -q:v 3 "$tmp/CategoryQA-PhotoB.jpg"
ffmpeg -hide_banner -loglevel error -f lavfi -i testsrc2=size=640x360:rate=15 -t 2 -c:v libx264 -pix_fmt yuv420p -movflags +faststart "$tmp/CategoryQA-Video.mp4"
ffmpeg -hide_banner -loglevel error -f lavfi -i sine=frequency=440:sample_rate=16000 -t 1 "$tmp/CategoryQA-Audio.wav"
printf 'synthetic category document\n' > "$tmp/CategoryQA-Document.txt"
printf '# Synthetic markdown\n' > "$tmp/CategoryQA-Markdown.md"
printf '<!doctype html><p>Synthetic HTML</p>\n' > "$tmp/CategoryQA-HTML.html"
printf 'synthetic package-classifier fixture, never installed\n' > "$tmp/CategoryQA-Package.apk"
printf '%%PDF-1.1\n%% synthetic classifier only\n%%%%EOF\n' > "$tmp/CategoryQA-PDF.pdf"
(cd "$tmp" && zip -q CategoryQA-Archive.zip CategoryQA-Document.txt)
printf 'synthetic recent other item\n' > "$tmp/CategoryQA-Recent.bin"
stage_file(){ local f="$1" name="$(basename "$1")" src="/data/local/tmp/category-seed-$(basename "$1")"; adb push "$f" "$src"; adb shell "cp '$src' '$dst/$name'"; local remote; remote=$(adb shell "sha256sum '$dst/$name'" | tr -d '\r' | awk '{print $1}'); test "$remote" = "$(sha256sum "$f" | awk '{print $1}')"; adb shell rm -f "$src"; }
for f in "$tmp"/CategoryQA-*; do [[ "$f" == *CategoryQA-Recent.bin ]] && continue; stage_file "$f"; done
sleep 1; stage_file "$tmp/CategoryQA-Recent.bin"; adb shell touch "$dst/CategoryQA-Recent.bin"
adb shell "sha256sum '$dst'/*" > "$proof/before-hashes.txt"
for phase in base collapse resume; do
 if [[ "$phase" == collapse ]]; then adb install -r --no-incremental qa-apks/candidate.apk; fi
 rc=0; mkdir "$proof/$phase"; adb logcat -c
 timeout 165s adb shell am instrument -w -e qa_phase "$phase" "$pkg/pro.veor.notes.CategoryHomeQA" > "$proof/$phase/fixture.log" 2>&1 || rc=$?
 cat "$proof/$phase/fixture.log"
 adb logcat -b events -d | grep -E 'am_anr|am_crash' > "$proof/$phase/crashes.txt" || true
 adb logcat -d -s CategoryHomeQA:I > "$proof/$phase/observations.txt" || true
 adb pull "/sdcard/Android/data/$pkg/files/category-proof-$phase/." "$proof/$phase/" || true
 adb shell am force-stop "$pkg"
 adb shell "sha256sum '$dst'/*" > "$proof/after-$phase-hashes.txt"; cmp "$proof/before-hashes.txt" "$proof/after-$phase-hashes.txt"
 test "$rc" = 0; grep -Fq "PASS category home $phase" "$proof/$phase/fixture.log"; ! grep -Fq "$pkg" "$proof/$phase/crashes.txt"
 case "$phase" in
 base) grep -Fq 'baseline_no_main_category_block=true' "$proof/$phase/result.txt";;
 collapse) grep -Fqx 'category_default_or_migrated_state_then_collapsed=true' "$proof/$phase/result.txt";;
 resume) grep -Fqx 'category_home_complete=true' "$proof/$phase/result.txt";;
 esac
done
