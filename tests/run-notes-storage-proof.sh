#!/usr/bin/env bash
# Signed synthetic regression on a single, previously unused GitHub-hosted AVD.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?}"
sdk="${ANDROID_JAR:-$ANDROID_HOME/platforms/android-36/android.jar}"
bt="${ANDROID_TOOLS:-$ANDROID_HOME/build-tools/36.0.0}"
work="$RUNNER_TEMP/notes-storage-proof"
proof="$PWD/android-proof/storage"
ref=8e5fdce562cf2e0defd070600fcddda108489018
original=.storage-reference
pkg=pro.veor.notes
companion=pro.veor.notes.storagechecks

if [[ "$1" == prepare ]]; then
  : "${SIGNING_KEY:?}" "${KEY_PASS:?}"
  [[ "$(git -C "$original" rev-parse HEAD)" == "$ref" ]]
  [[ "$(git rev-parse HEAD)" == "$GITHUB_SHA" ]]
  mkdir -p "$work"/{classes,dex} "$proof"
  df -h "$RUNNER_TEMP"
  test "$(df -Pk "$RUNNER_TEMP" | awk 'END {print $4}')" -ge 8388608
  # The unchanged reference and candidate use the same runner-only test certificate.
  cp -R vendor "$original/vendor"
  bash "$original/build.sh"
  read -r previous _ < <(python3 tests/release_identity.py manifest "$original/AndroidManifest.xml")
  cp "$original/Notes-$previous.apk" "$work/before.apk"
  cp "$2" "$work/after.apk"
  for name in before after; do
    "$bt/aapt2" dump badging "$work/$name.apk" > "$work/$name.badging"
  done
  python3 tests/release_identity.py upgrade "$work/before.badging" "$work/after.badging" | tee "$proof/versions.txt"
  python3 tests/test_release_identity.py
  python3 tests/require_local_release.py "$2" "$bt/aapt2"
  python3 tests/test_local_release_guard.py
  python3 tests/test_store_prune_guard.py
  python3 tests/test_editor_flush_fault.py
  python3 tests/test_voice_finalize_fault.py
  python3 tests/space-hub/run.py

  cat > "$work/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$companion">
  <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="34"/>
  <instrumentation android:name="pro.veor.notes.NotesStorageProof" android:targetPackage="$pkg"/>
  <application android:allowBackup="false" android:testOnly="true"/>
</manifest>
XML
  classpath="$sdk:build/classes:vendor/*"
  mkdir -p "$work/host"
  javac --release 8 -encoding UTF-8 -proc:none -cp "$classpath" -d "$work/host" tests/SpaceSplitInstallerTest.java
  java -ea -cp "$work/host:$classpath" pro.veor.notes.SpaceSplitInstallerTest | tee "$proof/archive-flags.txt"
  javac --release 8 -encoding UTF-8 -proc:none -cp "$classpath" -d "$work/classes" tests/NotesStorageProof.java
  "$bt/d8" --min-api 28 --lib "$sdk" --classpath build/classes --output "$work/dex" $(find "$work/classes" -name '*.class')
  "$bt/aapt2" link -I "$sdk" --manifest "$work/AndroidManifest.xml" -o "$work/base.apk"
  (cd "$work/dex" && zip -q ../base.apk classes*.dex)
  "$bt/zipalign" -f -P 16 4 "$work/base.apk" "$work/aligned.apk"
  "$bt/apksigner" sign --ks "$SIGNING_KEY" --ks-key-alias notes --ks-pass env:KEY_PASS \
    --key-pass env:KEY_PASS --out "$work/checks.apk" "$work/aligned.apk"
  "$bt/apksigner" verify --print-certs "$work/checks.apk" \
      | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' > "$proof/signer.txt"
  grep -Exq '[0-9a-fA-F]{64}' "$proof/signer.txt"
  printf '%s\n' "reference=$ref" "candidate=$GITHUB_SHA" "run=$GITHUB_RUN_ID/$GITHUB_RUN_ATTEMPT" > "$proof/source.txt"
  (cd "$work" && sha256sum before.apk after.apk checks.apk) | tee "$proof/apks.sha256"
  exit 0
fi

[[ "$1" == device ]]
mapfile -t serials < <(adb devices | awk 'NR>1 && $2=="device" {print $1}')
[[ "${#serials[@]}" == 1 && "${serials[0]}" =~ ^emulator-[0-9]+$ ]]
export ANDROID_SERIAL="${serials[0]}"
device() { timeout 30s adb "$@"; }
[[ "$(device shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(device shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
[[ "$(device shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]
for p in "$pkg" "$companion"; do
  [[ -z "$(device shell pm path "$p" | tr -d '\r')" ]]
done
install_app() {
  local apk="$work/$1.apk" path
  timeout 75s adb install --no-incremental -r "$apk"
  path="$(device shell pm path "$pkg" | tr -d '\r' | sed -n 's/^package://p')"
  [[ "$path" =~ ^/data/app/[^[:space:]]+/base.apk$ ]]
  device exec-out cat "$path" | cmp - "$apk"
  echo "PASS installed exact $1 APK" | tee -a "$proof/installed.txt"
}
instrument() {
  timeout 90s adb shell am instrument -w -e stage "$1" -e signer "$(cat "$proof/signer.txt")" "$companion/pro.veor.notes.NotesStorageProof" \
      | tr -d '\r' | tee "$proof/$1.txt"
  grep -Fq "assertions=PASS storage $1" "$proof/$1.txt"
  grep -Fq "certificate=PASS synthetic APK signer" "$proof/$1.txt"
}
install_app before
device install --no-incremental -t "$work/checks.apk"
instrument before
install_app after
instrument after
grep -Fq 'cleanup=PASS processed=40 ' "$proof/after.txt"
grep -Fq 'replication=PASS' "$proof/after.txt"
grep -Fq 'receipt=PASS' "$proof/after.txt"
grep -Fq 'protectedFiles=PASS' "$proof/after.txt"
grep -Fq 'delayed=PASS' "$proof/after.txt"
device shell am force-stop "$pkg"
instrument restart
grep -Fq 'cleanup=PASS resumed' "$proof/restart.txt"
grep -Fq 'delayed=PASS force-stop' "$proof/restart.txt"

# Read the persisted synthetic records in the installed app itself.
device shell input keyevent KEYCODE_WAKEUP
device shell am start -W -n "$pkg/.MainActivity" | tr -d '\r' | tee "$proof/launch.txt"
grep -Fxq 'Status: ok' "$proof/launch.txt"

# Android may print either the long or short component. Only the focused window
# counts, never mFocusedApp or a running activity hidden by another window.
read_focus() {
  device shell dumpsys window | tr -d '\r' | awk '/mCurrentFocus=/ {print}'
}
app_focused() {
  grep -Eq 'mCurrentFocus=Window\{[^}]*[[:space:]]pro\.veor\.notes/(pro\.veor\.notes)?\.MainActivity([[:space:]}]|$)' "$1"
}
snapshot() {
  device exec-out screencap -p > "$proof/notes.png"
  device shell uiautomator dump --compressed /data/local/tmp/storage-proof.xml
  device exec-out cat /data/local/tmp/storage-proof.xml > "$proof/hierarchy.xml"
}
for _ in {1..30}; do
  read_focus | tee "$proof/before-focus.txt" >> "$proof/launch-focus.txt"
  if app_focused "$proof/before-focus.txt"; then break; fi
  sleep 0.4
done
if ! app_focused "$proof/before-focus.txt"; then
  cat "$proof/before-focus.txt"
  snapshot || true
  read_focus > "$proof/after-focus.txt"
  exit 1
fi
snapshot
read_focus | tee "$proof/after-focus.txt"
app_focused "$proof/after-focus.txt"
test -s "$proof/notes.png"
grep -Fq 'package="pro.veor.notes"' "$proof/hierarchy.xml"
grep -Fq 'QA restored' "$proof/hierarchy.xml"
grep -Fq 'QA attachment' "$proof/hierarchy.xml"
if grep -Fq 'QA hidden' "$proof/hierarchy.xml"; then exit 1; fi
(cd "$proof" && sha256sum *.txt notes.png hierarchy.xml > evidence.sha256)
echo "PASS old failure, in-place recovery, adjacent cases and persisted local records"
