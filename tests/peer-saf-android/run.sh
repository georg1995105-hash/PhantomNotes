#!/usr/bin/env bash
# Synthetic Android two-UID SAF verify. Requires a disposable booted emulator, never a physical device.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_HOME:?}"
test "${NOTES_SAF_SYNTHETIC:-}" = 1
bt="${ANDROID_TOOLS:-$ANDROID_HOME/build-tools/36.0.0}"
jar="${ANDROID_JAR:-$ANDROID_HOME/platforms/android-36/android.jar}"
client=pro.veor.notes.saf.client; source=pro.veor.notes.saf.source
abi="${NOTES_SAF_API:?Expected emulator API (28 or 36)}"
[[ "$abi" == 28 || "$abi" == 36 ]]
mapfile -t serials < <(adb devices | awk 'NR > 1 && $2=="device" {print $1}')
[[ "${#serials[@]}" == 1 && "${serials[0]}" =~ ^emulator-[0-9]+$ ]]
export ANDROID_SERIAL="${serials[0]}"
shellprop(){ adb shell getprop "$1" | tr -d '\r'; }
test "$(shellprop ro.kernel.qemu)" = 1 || test "$(shellprop ro.boot.qemu)" = 1
test "$(shellprop sys.boot_completed)" = 1
test "$(shellprop ro.build.version.sdk)" = "$abi"
for p in "$client" "$source"; do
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
  if [[ "$app" == "$source" ]]; then
    "$bt/aapt2" compile --dir tests/peer-saf-android/provider/res -o "$work/provider-resources.zip"
    mkdir "$work/provider-java"
    "$bt/aapt2" link -I "$jar" --manifest "$manifest" --java "$work/provider-java" \
      --auto-add-overlay -R "$work/provider-resources.zip" -o "$work/$app-unaligned.apk"
    set -- "$@" "$work/provider-java/pro/veor/notes/saf/source/R.java"
  else
    "$bt/aapt2" link -I "$jar" --manifest "$manifest" -o "$work/$app-unaligned.apk"
  fi
  javac --release 8 -encoding UTF-8 -proc:none -cp "$jar" -d "$work/$app-classes" "$@"
  mapfile -t objects < <(find "$work/$app-classes" -type f -name '*.class')
  "$bt/d8" --min-api 28 --lib "$jar" --output "$work/$app-dex" "${objects[@]}"
  (cd "$work/$app-dex" && zip -q "$work/$app-unaligned.apk" classes.dex)
  "$bt/zipalign" -f -P 16 4 "$work/$app-unaligned.apk" "$work/$app.apk"
  "$bt/apksigner" sign --ks "$work/ephemeral.p12" --ks-key-alias disposable --ks-pass pass:only-local --out "$work/$app.signed.apk" "$work/$app.apk"
  adb install --no-incremental "$work/$app.signed.apk"
  installed+=("$app")
}
root=tests/peer-saf-android
mapfile -t providers < <(find "$root/provider/src" -type f -name '*.java' | sort)
compile "$source" "$root/provider/AndroidManifest.xml" "${providers[@]}"
compile "$client" "$root/client/AndroidManifest.xml" \
  src/pro/veor/notes/PeerInertFile.java src/pro/veor/notes/PeerOriginalSave.java "$root/client/SyntheticSaveHost.java" "$root/client/SyntheticSafAcceptance.java"
timeout 120s adb shell am instrument -w "$client/pro.veor.notes.SyntheticSafAcceptance" | tee "$work/receipt.log"
if [[ "$abi" == 28 ]]; then
  grep -Fq 'PASS legacy SAF grant refused external write, blank kept and cancel' "$work/receipt.log"
  echo "PASS API $abi: separately granted legacy document kept blank; save refused without crash"
else
  grep -Fq 'PASS real SAF grant and append provider: 1 MiB exact, cancel, clash, revoke, partial, user copy kept' "$work/receipt.log"
  echo "PASS API $abi: two disposable Android UIDs, real document provider and scoped user-save contract"
fi
if grep -Fq 'FAIL ' "$work/receipt.log"; then exit 1; fi
