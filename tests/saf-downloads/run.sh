#!/usr/bin/env bash
# Synthetic exact stock Android DocumentsUI Downloads verify. Requires a disposable booted emulator, never a physical device.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_HOME:?}"
test "${NOTES_SAF_SYNTHETIC:-}" = 1
bt="${ANDROID_TOOLS:-$ANDROID_HOME/build-tools/36.0.0}"
jar="${ANDROID_JAR:-$ANDROID_HOME/platforms/android-36/android.jar}"
qa=pro.veor.notes.safdownloadsqa
abi="${NOTES_SAF_API:?Expected emulator API (28 or 36)}"
[[ "$abi" == 28 || "$abi" == 36 ]]
mapfile -t serials < <(adb devices | awk 'NR > 1 && $2=="device" {print $1}')
[[ "${#serials[@]}" == 1 && "${serials[0]}" =~ ^emulator-[0-9]+$ ]]
export ANDROID_SERIAL="${serials[0]}"
shellprop(){ adb shell getprop "$1" | tr -d '\r'; }
test "$(shellprop ro.kernel.qemu)" = 1 || test "$(shellprop ro.boot.qemu)" = 1
test "$(shellprop sys.boot_completed)" = 1
test "$(shellprop ro.build.version.sdk)" = "$abi"
for p in "$qa"; do
  ! adb shell pm list packages | tr -d '\r' | grep -Fxq "package:$p"
done
test -x "$bt/d8" && test -r "$jar"
work=$(mktemp -d)
installed=()
cleanup(){ code=$?; set +e; for p in "${installed[@]}"; do timeout 25s adb uninstall "$p" >/dev/null; done; rm -rf -- "$work"; exit "$code"; }
trap cleanup EXIT
keytool -genkeypair -alias disposable -keyalg RSA -keysize 2048 -validity 2 -dname CN=DisposableNotesSafQA -keystore "$work/ephemeral.p12" -storepass only-local -keypass only-local >/dev/null 2>&1
compile(){
  app="$1"; shift; manifest="$1"; shift
  mkdir "$work/$app-classes" "$work/$app-dex"
  javac --release 8 -encoding UTF-8 -proc:none -cp "$jar" -d "$work/$app-classes" "$@"
  mapfile -t objects < <(find "$work/$app-classes" -type f -name '*.class')
  "$bt/d8" --min-api 28 --lib "$jar" --output "$work/$app-dex" "${objects[@]}"
  "$bt/aapt2" link -I "$jar" --manifest "$manifest" -o "$work/$app-unaligned.apk"
  (cd "$work/$app-dex" && zip -q "$work/$app-unaligned.apk" classes.dex)
  "$bt/zipalign" -f -P 16 4 "$work/$app-unaligned.apk" "$work/$app.apk"
  "$bt/apksigner" sign --ks "$work/ephemeral.p12" --ks-key-alias disposable --ks-pass pass:only-local --out "$work/$app.signed.apk" "$work/$app.apk"
  adb install --no-incremental "$work/$app.signed.apk"
  installed+=("$app")
}
root=tests/saf-downloads
compile "$qa" "$root/AndroidManifest.xml" src/pro/veor/notes/PeerInertFile.java src/pro/veor/notes/PeerOriginalSave.java "$root/PeerOriginalSafQa.java"
timeout 120s adb shell am instrument -w "$qa/pro.veor.notes.PeerOriginalSafQa" | tee "$work/receipt.log"
if [[ "$abi" == 28 ]]; then
  grep -Fq 'PASS legacy stock DocumentsUI selected blank unchanged, external save refused' "$work/receipt.log"
  echo "PASS API $abi: stock Downloads legacy refusal preserved its exact blank synthetic document"
else
  grep -Fq 'PASS stock DocumentsUI Downloads: 1 MiB exact, revoked blank retained, nonempty target untouched' "$work/receipt.log"
  echo "PASS API $abi: stock Android DocumentsUI and local Downloads append path"
fi
if grep -Fq 'FAIL ' "$work/receipt.log"; then exit 1; fi
