#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
case "${FIXTURE_EXPECTED_API:-}" in
  28|36) ;;
  *) echo 'Only the approved disposable API 28/36 targets are supported.' >&2; exit 1 ;;
esac
pkg=pro.veor.notes.mtlsfixtureqa
instrument=pro.veor.notes.prototype.AndroidMutualTlsFixture
mapfile -t serials < <(adb devices | awk 'NR>1 && $2=="device" {print $1}')
[[ "${#serials[@]}" == 1 && "${serials[0]}" =~ ^emulator-[0-9]+$ ]]
serial="${serials[0]}"
[[ -z "${ANDROID_SERIAL:-}" || "$ANDROID_SERIAL" == "$serial" ]]
prop(){ adb -s "$serial" shell getprop "$1" | tr -d '\r'; }
[[ "$(prop ro.boot.qemu)" == 1 || "$(prop ro.kernel.qemu)" == 1 ]]
[[ "$(prop sys.boot_completed)" == 1 && "$(prop ro.build.version.sdk)" == "$FIXTURE_EXPECTED_API" ]]
packages="$(adb -s "$serial" shell pm list packages | tr -d '\r')"
if grep -Fxq "package:$pkg" <<< "$packages"; then
  echo 'Refusing to overwrite an installed fixture package.' >&2
  exit 1
fi
installed=0
cleanup(){
  code=$?
  if (( installed )) && ! adb -s "$serial" uninstall "$pkg" >/dev/null; then
    echo 'Disposable package cleanup failed.' >&2
    code=1
  fi
  exit "$code"
}
trap cleanup EXIT
apk=AndroidMtlsFixture-disposable.apk
[[ -f "$apk" && ! -L "$apk" ]]
adb -s "$serial" install --no-incremental "$apk"
installed=1
if ! result="$(timeout 160s adb -s "$serial" shell am instrument -w "$pkg/$instrument" | tr -d '\r')"; then
  echo 'Android instrumentation did not complete.' >&2
  exit 1
fi
# The fixture emits only fixed labels, SDK integer and exception names; never transfer general adb logs.
printf '%s\n' "$result" | grep -E '^INSTRUMENTATION_(RESULT: (assertion|cleanup|device_api|failure|result|tls12|tls13)=|CODE: )' || true
grep -Fxq 'INSTRUMENTATION_RESULT: result=PASS Android platform mTLS fixture' <<< "$result"
grep -Fxq 'INSTRUMENTATION_CODE: -1' <<< "$result"
grep -Fxq "INSTRUMENTATION_RESULT: device_api=$FIXTURE_EXPECTED_API" <<< "$result"
grep -Fxq 'INSTRUMENTATION_RESULT: tls12=pass' <<< "$result"
if [[ "$FIXTURE_EXPECTED_API" == 36 ]]; then
  grep -Fxq 'INSTRUMENTATION_RESULT: tls13=pass' <<< "$result"
elif grep -Eq '^INSTRUMENTATION_RESULT: tls13=' <<< "$result"; then
  echo 'Unexpected TLS 1.3 receipt on the API 28 target.' >&2
  exit 1
fi
if grep -Eq '^INSTRUMENTATION_RESULT: (failure|cleanup|assertion)=' <<< "$result"; then
  exit 1
fi
