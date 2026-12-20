#!/usr/bin/env bash
set -euo pipefail
: "${RUNNER_TEMP:?Disposable GitHub runner temp directory required}"
pkg=pro.veor.notes.isolatedpdfqa
instrument=pro.veor.notes.prototype.PdfIsolatedSyntheticSmoke
apk="$RUNNER_TEMP/notes-isolated-pdf-qa.apk"
[[ "$apk" == /* && -f "$apk" && ! -L "$apk" ]]
mapfile -t serials < <(timeout 15s adb devices | awk 'NR>1 && $2=="device" {print $1}')
[[ "${#serials[@]}" == 1 && "${serials[0]}" =~ ^emulator-[0-9]+$ ]]
serial="${serials[0]}"
[[ -z "${ANDROID_SERIAL:-}" || "$ANDROID_SERIAL" == "$serial" ]]
prop(){ timeout 12s adb -s "$serial" shell getprop "$1" | tr -d '\r'; }
[[ "$(prop ro.boot.qemu)" == 1 || "$(prop ro.kernel.qemu)" == 1 ]]
[[ "$(prop sys.boot_completed)" == 1 && "$(prop ro.build.version.sdk)" == 36 ]]
packages="$(timeout 20s adb -s "$serial" shell pm list packages | tr -d '\r')"
if grep -Fxq "package:$pkg" <<< "$packages"; then
  echo 'Refusing to overwrite an installed fixture package.' >&2
  exit 1
fi
installed=0
cleanup(){
  code=$?
  if (( installed )) && ! timeout 25s adb -s "$serial" uninstall "$pkg" >/dev/null; then
    echo 'Disposable fixture package cleanup failed.' >&2
    code=1
  fi
  exit "$code"
}
trap cleanup EXIT
timeout 35s adb -s "$serial" install --no-incremental "$apk"
installed=1
if ! result="$(timeout --kill-after=5s 160s adb -s "$serial" shell am instrument -w "$pkg/$instrument" | tr -d '\r')"; then
  echo 'Android instrumentation did not complete.' >&2
  exit 1
fi
# The fixture outputs only a fixed receipt or diagnostic label, not logcat or PDF data.
printf '%s\n' "$result" | grep -E '^INSTRUMENTATION_(RESULT: (assertion|failure|result|isolated_read_only_render|revocation|crash_recovery)=|CODE: )' || true
grep -Fxq 'INSTRUMENTATION_RESULT: result=PASS isolated Android PDF render, revoke and crash recovery' <<< "$result"
grep -Fxq 'INSTRUMENTATION_RESULT: isolated_read_only_render=pass' <<< "$result"
grep -Fxq 'INSTRUMENTATION_RESULT: revocation=pass' <<< "$result"
grep -Fxq 'INSTRUMENTATION_RESULT: crash_recovery=pass' <<< "$result"
grep -Fxq 'INSTRUMENTATION_CODE: -1' <<< "$result"
if grep -Eq '^INSTRUMENTATION_RESULT: (failure|assertion)=' <<< "$result"; then
  exit 1
fi
