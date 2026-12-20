#!/usr/bin/env bash
set -euo pipefail
umask 077
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
[[ "${GITHUB_ACTIONS:-}" == true && "${GITHUB_EVENT_NAME:-}" == pull_request ]]
[[ "${GITHUB_REPOSITORY:-}" == 'georg1995105-hash/PhantomNotes' && "${GITHUB_RUN_ATTEMPT:-}" == 1 ]]
: "${ANDROID_HOME:?}" "${JAVA_HOME_17_X64:?}" "${RUNNER_TEMP:?}"
export JAVA_HOME="$JAVA_HOME_17_X64"
sdkmanager="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
test -x "$sdkmanager"
test -r /dev/kvm && test -w /dev/kvm
# Separate installs follow the earlier working runner's stock SDK entry points.
echo 'PREFLIGHT_SDK_TOOLS'
"$sdkmanager" --install 'platforms;android-36' 'build-tools;36.0.0' 'platform-tools'
echo 'PREFLIGHT_SDK_EMULATOR'
"$sdkmanager" --install emulator --channel=0
echo 'PREFLIGHT_SDK_DEFAULT_API36'
"$sdkmanager" --install 'system-images;android-36;default;x86_64' --channel=0
echo 'PREFLIGHT_SDK_INSTALL_COMPLETE'
root="$ANDROID_HOME/emulator"
emu="$root/emulator"
headless="$root/qemu/linux-x86_64/qemu-system-x86_64-headless"
for bin in "$emu" "$headless"; do
  if [[ ! -x "$bin" ]]; then
    echo "HOLD: prepared SDK executable absent: ${bin##*/}" >&2; exit 78
  fi
  printf 'PREFLIGHT_HOST_EXECUTABLE %s\n' "${bin##*/}"
  file --brief -- "$bin"
  interp=$(readelf -l "$bin" | sed -n 's/^.*Requesting program interpreter: \(.*\)\]$/\1/p')
  if [[ "$interp" != /lib64/ld-linux-x86-64.so.2 || ! -x "$interp" ]]; then
    echo "HOLD: expected x86_64 dynamic loader absent or image mismatch for ${bin##*/}" >&2; exit 78
  fi
  # The qemu launch wrapper normally exposes this SDK library dir to its own children.
  # This inspection is limited to the exact official binaries; no global library-path change.
  if ! libs=$(LD_LIBRARY_PATH="$root/lib64" ldd "$bin" 2>&1) || grep -Fq 'not found' <<<"$libs"; then
    printf 'HOLD: %s has unresolved host dependencies\n%s\n' "${bin##*/}" "$libs" >&2
    exit 78
  fi
done
src="$root/source.properties"
grep -Fxq 'Pkg.Revision=37.3.10' "$src"
grep -Fxq 'Pkg.BuildId=16970787' "$src"
echo 'PREFLIGHT_EMULATOR_VERSION'
if emu_version=$("$emu" -no-window -no-metrics -version 2>&1); then
  grep -m1 -F 'Android emulator version 37.3.10.0 (build_id 16970787)' <<<"$emu_version"
else
  rc=$?
  printf 'HOLD: stock emulator -version exited %d\n%s\n' "$rc" "$emu_version" >&2
  exit "$rc"
fi
echo 'PREFLIGHT_KVM_PROBE'
if acc=$("$emu" -accel-check 2>&1); then
  printf '%s\n' "$acc"
  grep -Fxq '0' <<<"$acc"
else
  rc=$?
  printf 'HOLD: official KVM preflight exited %d\n%s\n' "$rc" "$acc" >&2
  exit "$rc"
fi
image="$ANDROID_HOME/system-images/android-36/default/x86_64"
prop="$image/source.properties"
test -f "$prop"
for expected in 'Pkg.Revision=2' 'AndroidVersion.ApiLevel=36' 'SystemImage.Abi=x86_64' 'SystemImage.TagId=default'; do
  grep -Fxq "$expected" "$prop"
done
test -s "$image/system.img"
test -s "$image/vendor.img"
echo 'PREFLIGHT_DEFAULT_API36_IMAGE_MATCHED'
# Cached one-off test version, not for shipping; no code or user inputs are sent to Maven.
work="$RUNNER_TEMP/notes-cms-fixture"
mkdir -m 700 "$work"
names=(bcpkix bcprov bcutil)
sha=(3639a24ddf9ba4b7eba0659b44770e91eba816421888e571f285aadefe532cd6 0d81ecc3124536b539bce9aa3fe9621b7f84c9cee371b635a5b31c78b79ab1da c70b88ada58938cbc2f005d40329054078bcfa1149e6ffc03e9242eb6ab21836)
jars=()
tools="$ANDROID_HOME/build-tools/36.0.0"
lib="$ANDROID_HOME/platforms/android-36/android.jar"
mkdir "$work/classes" "$work/dex"
for n in "${names[@]}"; do
  f="$n-jdk18on-1.79.jar"
  curl --proto '=https' --tlsv1.2 --max-time 60 --fail --silent --show-error \
    "https://repo.maven.apache.org/maven2/org/bouncycastle/$n-jdk18on/1.79/$f" -o "$work/$f"
  printf '%s  %s\n' "${sha[${#jars[@]}]}" "$work/$f" | sha256sum -c -
  jars+=("$work/$f")
done
cp="$(IFS=:; echo "${jars[*]}")"
"$JAVA_HOME/bin/javac" --release 8 -Xlint:all,-options -cp "$lib:$cp" -d "$work/classes" FixtureActivity.java LockedCmsInstrumentation.java
"$tools/d8" --min-api 28 --lib "$lib" --output "$work/dex" "${jars[@]}" "$work/classes"/pro/veor/notes/cmslockedfixtureqa/*.class
"$tools/aapt2" link -I "$lib" --manifest AndroidManifest.xml -o "$work/unsigned.apk"
(cd "$work/dex" && zip -q "$work/unsigned.apk" classes*.dex)
"$tools/zipalign" -f 4 "$work/unsigned.apk" "$work/aligned.apk"
signer="$(mktemp -d "$work/signer.XXXXXX")"
trap 'rm -rf -- "$signer"' EXIT
"$JAVA_HOME/bin/keytool" -genkeypair -alias fixture -keyalg RSA -keysize 2048 -validity 1 \
  -dname 'CN=Disposable synthetic Notes CMS QA only' -storetype PKCS12 -keystore "$signer/signer.p12" \
  -storepass only-disposable-qa -keypass only-disposable-qa >/dev/null 2>&1
"$tools/apksigner" sign --ks "$signer/signer.p12" --ks-key-alias fixture --ks-pass pass:only-disposable-qa \
  --v2-signing-enabled true --v3-signing-enabled true --out "$work/fixture.apk" "$work/aligned.apk"
"$tools/apksigner" verify --min-sdk-version 28 "$work/fixture.apk"
meta=$("$tools/aapt2" dump badging "$work/fixture.apk")
test "$(grep '^uses-permission:' <<< "$meta" | sort)" = "$(printf "uses-permission: name='android.permission.USE_BIOMETRIC'\nuses-permission: name='android.permission.WAKE_LOCK'")"
if unzip -Z1 "$work/fixture.apk" | grep -E '^assets/|\.(p12|pfx|pem|jks)$'; then exit 1; fi
sha256sum "$work/fixture.apk" >"$work/current-fixture.sha256"
printf '%s\n' 'Prepared stock default API36 SDK and disposable test-only APK (not published).'
