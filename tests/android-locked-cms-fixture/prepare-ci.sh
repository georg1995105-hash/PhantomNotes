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
# Provision an empty AVD definition only (no emulator, ADB, installed APK, or lock-screen/PIN).
# The previous stock QA runs used the public avdmanager pixel profile successfully.
mkdir -m 700 "$work"/{metadata-home,metadata-android,metadata-tmp,avd}
avd=NotesCmsDisposable36
avdhome="$work/avd"
avdmanager="$(realpath -e -- "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager")"
sdk="$(realpath -e -- "$ANDROID_HOME")"
[[ "$avdmanager" == "$sdk"/cmdline-tools/*/bin/avdmanager && -x "$avdmanager" ]]
[[ -z "$(ls -A "$avdhome")" ]]
[[ "$work" =~ ^/[A-Za-z0-9._/-]+$ ]]
isolated=(env -i HOME="$work/metadata-home" ANDROID_USER_HOME="$work/metadata-android"
          ANDROID_AVD_HOME="$avdhome" ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
          PATH="$JAVA_HOME/bin:/usr/bin:/bin" JAVA_HOME="$JAVA_HOME" TMPDIR="$work/metadata-tmp" LC_ALL=C
          "JAVA_TOOL_OPTIONS=-Duser.home=$work/metadata-home -Djava.io.tmpdir=$work/metadata-tmp -Djava.util.prefs.userRoot=$work/metadata-home")
jvm_props=$(timeout 10s "${isolated[@]}" "$JAVA_HOME/bin/java" -XshowSettings:properties -version 2>&1)
for prop in "user.home = $work/metadata-home" "java.io.tmpdir = $work/metadata-tmp" "java.util.prefs.userRoot = $work/metadata-home"; do
  if ! grep -Fxq "    $prop" <<<"$jvm_props"; then
    echo 'HOLD: SDK metadata JVM did not honor isolated Java home/tmp/preferences' >&2; exit 78
  fi
done
echo 'PREFLIGHT_METADATA_JVM_PRIVATE_HOME: user.home/tmpdir/preferences verified'
echo 'PREFLIGHT_AVD_METADATA_CREATE: stock SDK default API36 x86 serial profile; no guest started'
if printf 'no\n' | timeout 70s "${isolated[@]}" \
      "$avdmanager" create avd --name "$avd" --device pixel --path "$avdhome/$avd.avd" \
      --package 'system-images;android-36;default;x86_64' >"$work/avd-create.log" 2>&1; then
  echo 'PREFLIGHT_AVD_METADATA_CREATE_COMPLETE'
else
  rc=$?
  printf 'HOLD: official avdmanager create avd returned %d (pre-credential)\n' "$rc" >&2
  # Only stock manager error/exception lines, bounded and before any real/synthetic credential.
  grep -Ei '(^error:|^warning:|illegalargumentexception|no such file|not found|permission denied|path is not valid|exception in thread|invalid package|valid system image paths)' \
    "$work/avd-create.log" | cut -c1-240 | head -15 >&2 || true
  exit "$rc"
fi
ini="$avdhome/$avd.ini"
profile="$avdhome/$avd.avd"
config="$profile/config.ini"
[[ -O "$ini" && -O "$profile" && -O "$config" && -f "$ini" && -d "$profile" && -f "$config" ]]
[[ ! -L "$ini" && ! -L "$profile" && ! -L "$config" && -s "$config" ]]
[[ "$(realpath -e -- "$profile")" == "$(realpath -e -- "$avdhome")/$avd.avd" ]]
[[ "$(find "$avdhome" -mindepth 1 -maxdepth 1 -printf '%f\n' | sort)" == "$(printf '%s\n' "$avd.avd" "$avd.ini")" ]]
grep -Fxq "path=$profile" "$ini"
grep -Eq '^image\.sysdir\.1[[:space:]]*=[[:space:]]*system-images/android-36/default/x86_64/[[:space:]]*$' "$config"
grep -Eq '^tag\.id[[:space:]]*=[[:space:]]*default[[:space:]]*$' "$config"
grep -Eq '^abi\.type[[:space:]]*=[[:space:]]*x86_64[[:space:]]*$' "$config"
if [[ -n "$(find "$avdhome" "$work/metadata-home" "$work/metadata-android" -type l -print -quit)"    || -n "$(find "$avdhome" "$work/metadata-home" "$work/metadata-android" \
              \( -name 'adbkey*' -o -name '*.p12' -o -name '*.pem' -o -name '*.jks' -o -name 'snapshots' -o -name 'userdata-qemu.img*' \) \
              -print -quit)" ]]; then
  echo 'HOLD: fresh AVD setup unexpectedly includes key, symlink or prior guest data' >&2; exit 78
fi
stat -c '%d:%i:%u' "$avdhome" "$ini" "$profile" "$config" >"$work/fresh-avd.inodes"
sha256sum "$ini" "$config" >"$work/fresh-avd.sha256"
printf '%s\n' "$sdk" >"$work/fresh-avd.sdkdir"
rm -rf -- "$work/metadata-home" "$work/metadata-android" "$work/metadata-tmp" "$work/avd-create.log"
echo 'PREFLIGHT_STOCK_AVD_PROFILE_ATTESTED: unique AVD path/inodes, no device runtime or keys'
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
