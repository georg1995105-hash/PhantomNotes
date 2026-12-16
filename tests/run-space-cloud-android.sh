#!/usr/bin/env bash
# Build the isolated QA identity, run only with a caller-provided disposable AVD.
# The APK has no INTERNET permission and cannot read or modify the Notes app.
set -euo pipefail
cd "$(dirname "$0")/.."

lifecycle=false
intake=false
case "${1:-}" in
  --lifecycle) lifecycle=true; shift ;;
  --intake) intake=true; shift ;;
  --help|-h)
    printf '%s\n' 'Usage: tests/run-space-cloud-android.sh [--lifecycle|--intake]' \
      'Default: Android Keystore, consent, job configuration and paused settings.' \
      '--lifecycle: additionally exercise Android JobScheduler start, timeout, cancel and retry.' \
      '--intake: isolated actual mounted originals; temporarily grants shared-storage access to the disposable fixture only.' \
      'Requires one disposable, already booted AVD; ANDROID_SERIAL selects it explicitly.' \
      'Evidence: NOTES_CLOUD_ANDROID_PROOF_DIR (default: android-proof/cloud-fixture).'
    exit 0 ;;
esac
fail() { printf 'Cloud Android fixture: %s\n' "$*" >&2; exit 1; }
(( $# == 0 )) || fail 'unknown argument (use --help)'
: "${ANDROID_JAR:?}" "${ANDROID_TOOLS:?}"
command -v timeout >/dev/null || fail 'GNU timeout is required'

serial=${ANDROID_SERIAL:-}
if [[ -z "$serial" ]]; then
  devices=$(timeout 20s adb devices) || fail 'cannot enumerate Android devices'
  mapfile -t emulators < <(awk '$1 ~ /^emulator-[0-9]+$/ && $2 == "device" {print $1}' <<< "$devices")
  (( ${#emulators[@]} == 1 )) || fail 'select exactly one booted emulator using ANDROID_SERIAL'
  serial=${emulators[0]}
fi
[[ "$serial" =~ ^emulator-[0-9]+$ ]] || fail 'refusing a physical or non-local Android device'
adb_to() { local duration=$1; shift; timeout --kill-after=5s "$duration" adb -s "$serial" "$@"; }
[[ "$(adb_to 20s get-state)" == device ]] || fail "$serial is unavailable"
[[ "$(adb_to 20s shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ||
   "$(adb_to 20s shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]] || fail 'not an Android emulator'
[[ "$(adb_to 20s shell getprop sys.boot_completed | tr -d '\r')" == 1 ]] || fail "$serial has not finished booting"

pkg=pro.veor.notes.cloudfixture
component="$pkg/pro.veor.notes.SpaceCloudAndroidTest"
packages=$(adb_to 20s shell pm list packages "$pkg" | tr -d '\r') || fail 'cannot check installed packages'
! grep -Fxq "package:$pkg" <<< "$packages" || fail "fixture already installed on $serial; use a fresh AVD"

out=$(mktemp -d)
installed=false
storage_granted=false
cleanup() {
  local result=$?
  if $storage_granted; then
    adb_to 30s shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE default >/dev/null || result=1
  fi
  if $installed && ! adb_to 30s uninstall "$pkg"; then
    printf 'Unable to remove the disposable fixture from %s\n' "$serial" >&2
    (( result != 0 )) || result=1
  fi
  rm -rf -- "$out"
  exit "$result"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
proof_root=${NOTES_CLOUD_ANDROID_PROOF_DIR:-android-proof/cloud-fixture}
mkdir -p -- "$proof_root"
proof=$(mktemp -d "$proof_root/run.XXXXXX")
printf 'emulator=%s\nlifecycle=%s\nintake=%s\n' "$serial" "$lifecycle" "$intake" | tee "$proof/run.txt"

cat > "$out/AndroidManifest.xml" <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="pro.veor.notes.cloudfixture">
 <uses-sdk android:minSdkVersion="30" android:targetSdkVersion="34"/>
 <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
 <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED"/>
 <instrumentation android:name="pro.veor.notes.SpaceCloudAndroidTest" android:targetPackage="pro.veor.notes.cloudfixture"/>
 <application android:allowBackup="false" android:theme="@style/AppTheme" android:label="Notes Cloud Fixture">
  <activity android:name="pro.veor.notes.SpaceCloudSettings" android:exported="false"/>
  <service android:name="pro.veor.notes.SpaceCloudJobs" android:permission="android.permission.BIND_JOB_SERVICE" android:exported="false"/>
 </application>
</manifest>
XML
if $intake; then
  sed -i '/<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"\/>/a\ <uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE"/>' "$out/AndroidManifest.xml"
fi
mkdir -p "$out"/{classes,dex}
if [ ! -f build/tesseract.jar ]; then bash fetch-deps.sh; bash fetch-ocr.sh; fi
deps=(vendor/core-3.5.3.jar vendor/okhttp-3.14.9.jar vendor/okio-1.17.2.jar build/tesseract.jar)
# Only this isolated, unsigned-with-production-keys fixture can inject a
# temporary verification public key. Android release sources are unchanged.
sed 's/return CloudGrant.publicKey(Base64.getUrlDecoder().decode(RELEASE_ISSUER));/return SpaceCloudAndroidTest.fixtureIssuer.getPublic();/' \
  src/pro/veor/notes/SpaceCloudEvidence.java > "$out/SpaceCloudEvidence.java"
grep -Fq 'SpaceCloudAndroidTest.fixtureIssuer.getPublic()' "$out/SpaceCloudEvidence.java"
javac --release 8 -encoding UTF-8 -proc:none -cp "$ANDROID_JAR:$(IFS=:; echo "${deps[*]}")" -d "$out/classes" \
  $(find src -name '*.java' ! -name LocalSpeech.java ! -name SpaceCloudEvidence.java) "$out/SpaceCloudEvidence.java" tests/cloud-bucket/{CloudEnrollmentTest,BundleOpaqueArchiveV3Test}.java tests/SpaceCloudAndroidTest.java
"$ANDROID_TOOLS/d8" --min-api 30 --lib "$ANDROID_JAR" --output "$out/dex" "${deps[@]}" $(find "$out/classes" -name '*.class')
"$ANDROID_TOOLS/aapt2" compile --dir res -o "$out/res.zip"
"$ANDROID_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest "$out/AndroidManifest.xml" -o "$out/unsigned.apk" "$out/res.zip"
(cd "$out/dex" && zip -q ../unsigned.apk classes*.dex)
keytool -genkeypair -alias fixture -keyalg RSA -keysize 2048 -validity 2 -dname CN=DisposableCloudTest \
  -storetype PKCS12 -keystore "$out/key.p12" -storepass only-local -keypass only-local >/dev/null 2>&1
"$ANDROID_TOOLS/zipalign" -f -P 16 4 "$out/unsigned.apk" "$out/aligned.apk"
"$ANDROID_TOOLS/apksigner" sign --ks "$out/key.p12" --ks-key-alias fixture --ks-pass pass:only-local \
  --out "$out/fixture.apk" "$out/aligned.apk"
"$ANDROID_TOOLS/apksigner" verify "$out/fixture.apk"
"$ANDROID_TOOLS/aapt2" dump permissions "$out/fixture.apk" > "$out/permission-check"
! grep -Fq android.permission.INTERNET "$out/permission-check" || fail 'fixture unexpectedly has internet'
if $intake; then grep -Fq android.permission.MANAGE_EXTERNAL_STORAGE "$out/permission-check"; fi
adb_to 90s install --no-incremental "$out/fixture.apk" | tee "$proof/install.log"
installed=true

instrument() {
  local name=$1 marker=$2; shift 2
  local log="$proof/$name.log"
  adb_to 240s shell am instrument -w "$@" "$component" | tr -d '\r' | tee "$log" || fail "$name failed or timed out: $log"
  if ! grep -Fxq "$marker" "$log" || grep -Eq '^(FAIL cloud fixture:|INSTRUMENTATION_FAILED:|INSTRUMENTATION_ABORTED:)' "$log"; then
    fail "$name did not pass: $log"
  fi
}

if $intake; then
  instrument intake-denied 'PASS Android K intake denied before storage grant' -e intake denied
  storage_granted=true
  adb_to 30s shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
  instrument intake 'PASS Android K mounted census, exact V1 source adapter, signed grouped/segmented/empty, cancel and V1 archive retained' -e intake allowed
else
  instrument basic 'PASS Android Keystore, consent, JobScheduler, paused settings, safe disconnect'
  if $lifecycle; then
    instrument lifecycle 'PASS Android JobService start, OS stop, transport cancellation, restart, pause' -e lifecycle true
  fi
fi
printf 'Android cloud fixture logs: %s\n' "$proof"
