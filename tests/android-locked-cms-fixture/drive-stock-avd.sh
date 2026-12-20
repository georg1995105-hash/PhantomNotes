#!/usr/bin/env bash
set -euo pipefail
umask 077
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
dir="${1:?}"
[[ "${NOTES_QA_NAMESPACE:-}" =~ ^notes-cms-[0-9]+$ ]]
[[ -d "$dir" && -O "$dir" && "$HOME" == "$dir/home" && "$ANDROID_AVD_HOME" == "$dir/avd" ]]
[[ "$ANDROID_USER_HOME" == "$dir/runtime-android" && -d "$ANDROID_USER_HOME" && -O "$ANDROID_USER_HOME" ]]
[[ -z "$(ls -A "$HOME")" && -z "$(ls -A "$ANDROID_USER_HOME")" ]]
python3 - <<'PY'
devs={line.split(':',1)[0].strip() for line in open('/proc/net/dev').read().splitlines()[2:]}
assert devs=={'lo'},'no isolated loopback namespace'
assert len(open('/proc/net/route').read().strip().splitlines())<=1,'IPv4 routing table is nonempty'
PY
echo 'QA_LOOPBACK_NAMESPACE_VERIFIED'
# Netns check precedes all SDK tools and ADB in this script. No downloads within this namespace.
: "${ANDROID_HOME:?}" "${JAVA_HOME:?}"
export PATH="$JAVA_HOME/bin:/usr/bin:/bin"
emulator="$ANDROID_HOME/emulator/emulator"
adb="$ANDROID_HOME/platform-tools/adb"
avd=NotesCmsDisposable36
pkg=pro.veor.notes.cmslockedfixtureqa
serial=emulator-5554
ui_dump="/data/local/tmp/${NOTES_QA_NAMESPACE}-synthetic-ui.xml"
a(){ timeout 30s "$adb" -H 127.0.0.1 -P 5037 -s "$serial" "$@"; }
prop(){ a shell getprop "$1" | tr -d '\r'; }
test -r /dev/kvm && test -w /dev/kvm
sha256sum -c "$dir/current-fixture.sha256"
emu_pid=''
adb_pid=''
child=''
installed=0
owned_child_live() {
  local pid="$1"
  [[ -n "$pid" ]] && jobs -p | grep -Fxq -- "$pid" && kill -0 "$pid" 2>/dev/null
}
stop_owned_child(){
  local pid="$1" kind="$2" i
  [[ -n "$pid" ]] || return 0
  if owned_child_live "$pid"; then kill "$pid" 2>/dev/null || true; fi
  for i in {1..15}; do if ! owned_child_live "$pid"; then break; fi; sleep .1; done
  if owned_child_live "$pid"; then kill -KILL "$pid" 2>/dev/null || true; fi
  for i in {1..10}; do if ! owned_child_live "$pid"; then break; fi; sleep .1; done
  if owned_child_live "$pid"; then
    printf 'CLEANUP_HOLD: owned %s process did not stop in bounded window\n' "$kind" >&2
    return 1
  fi
  # The job has terminated or was never alive. No unbounded wait on a running process.
  wait "$pid" 2>/dev/null || true
}
cleanup(){
  local code=$? cleanup_error=0
  trap - EXIT INT TERM
  stop_owned_child "$child" instrumentation-client || cleanup_error=1
  if (( installed )); then
    # Never point cleanup commands at an unrelated listener. Successful explicit uninstall
    # is desirable but the dedicated SDK guest will be deleted even if its own ADB is gone.
    if [[ -n "$adb_pid" ]] && local_adb_socket "$adb_pid"; then
      timeout 4s "$adb" -H 127.0.0.1 -P 5037 -s "$serial" shell rm -f "$ui_dump" >/dev/null 2>&1 || cleanup_error=1
      if ! timeout 7s "$adb" -H 127.0.0.1 -P 5037 -s "$serial" uninstall "$pkg" | grep -Fxq Success; then cleanup_error=1; fi
    else
      cleanup_error=1
    fi
  fi
  stop_owned_child "$emu_pid" emulator || cleanup_error=1
  stop_owned_child "$adb_pid" adb || cleanup_error=1
  if [[ -n "$adb_pid" ]]; then local_adb_socket 0 || cleanup_error=1; fi
  if (( cleanup_error )); then
    printf 'QA_CLEANUP_INCOMPLETE: original_phase_status=%s\n' "$code" >&2
    if (( code == 0 )); then code=80; fi
  else
    printf 'QA_CLEANUP_FINISHED: original_phase_status=%s\n' "$code"
  fi
  exit "$code"
}
trap cleanup EXIT
trap 'exit 143' TERM
trap 'exit 130' INT
# Handed-off metadata files must be the same fresh, uniquely named filesystem objects.
profile="$ANDROID_AVD_HOME/$avd.avd"
ini="$ANDROID_AVD_HOME/$avd.ini"
config="$profile/config.ini"
[[ -O "$ini" && -O "$profile" && -O "$config" && -f "$ini" && -d "$profile" && -f "$config" ]]
[[ ! -L "$ini" && ! -L "$profile" && ! -L "$config" ]]
[[ "$(realpath -e -- "$profile")" == "$(realpath -e -- "$ANDROID_AVD_HOME")/$avd.avd" ]]
[[ "$(find "$ANDROID_AVD_HOME" -mindepth 1 -maxdepth 1 -printf '%f\n' | sort)" == "$(printf '%s\n' "$avd.avd" "$avd.ini")" ]]
[[ "$(stat -c '%d:%i:%u' "$ANDROID_AVD_HOME" "$ini" "$profile" "$config")" == "$(cat "$dir/fresh-avd.inodes")" ]]
[[ "$(realpath -e -- "$ANDROID_HOME")" == "$(cat "$dir/fresh-avd.sdkdir")" ]]
sha256sum -c "$dir/fresh-avd.sha256"
grep -Fxq "path=$profile" "$ini"
grep -Eq '^image\.sysdir\.1[[:space:]]*=[[:space:]]*system-images/android-36/default/x86_64/[[:space:]]*$' "$config"
if [[ -n "$(find "$ANDROID_AVD_HOME" -type l -print -quit)" || -n "$(find "$ANDROID_AVD_HOME" \
    \( -name 'adbkey*' -o -name '*.p12' -o -name '*.pem' -o -name '*.jks' -o -name 'snapshots' -o -name 'userdata-qemu.img*' \) \
    -print -quit)" ]]; then
  echo 'HOLD: reused or non-stock guest profile; no guest launched' >&2; exit 78
fi
echo 'QA_FRESH_AVD_HANDOFF_VERIFIED'
# Require no pre-existing socket on this namespace's ADB port. After launching the official
# held child, verify actual loopback-only kernel bind, UID, inode in its descriptor table,
# and executable identity. Never let a client auto-start/discover a daemon at that endpoint.
local_adb_socket(){
  python3 - "$1" "$adb" <<'PY_ADB'
import os, sys
from pathlib import Path
pid, executable = int(sys.argv[1]), Path(sys.argv[2]).resolve(strict=True)
records = []
for table in ('/proc/net/tcp', '/proc/net/tcp6'):
    try:
        lines = Path(table).read_text().splitlines()[1:]
    except FileNotFoundError:
        if table.endswith('tcp6'):
            continue
        raise
    for line in lines:
        c = line.split()
        host, port = c[1].split(':')
        if port == '13AD' and c[3] == '0A':
            records.append((table, host, int(c[7]), c[9]))
if pid == 0:
    raise SystemExit(0 if not records else 1)
if len(records) != 1:
    raise SystemExit(1)
table,host,uid,inode = records[0]
if table != '/proc/net/tcp' or host != '0100007F' or uid != os.getuid():
    raise SystemExit(1)
try:
    if Path(f'/proc/{pid}/exe').resolve(strict=True) != executable or Path(f'/proc/{pid}').stat().st_uid != uid:
        raise SystemExit(1)
    target = f'socket:[{inode}]'
    for f in Path(f'/proc/{pid}/fd').iterdir():
        try:
            if os.readlink(f) == target:
                raise SystemExit(0)
        except FileNotFoundError:
            continue
except (FileNotFoundError, PermissionError, ProcessLookupError):
    pass
raise SystemExit(1)
PY_ADB
}
if ! local_adb_socket 0; then
  echo 'HOLD: pre-existing namespace ADB listener; refusing to connect/stop it' >&2
  exit 78
fi
# Stock ADB recognizes the literal localhost for listening. An explicit numeric host is
# a remote-client address and is not supported as a TCP server bind by its socket parser.
"$adb" -L tcp:localhost:5037 server nodaemon >"$dir/adb-start.log" 2>&1 &
adb_pid=$!
owned=0
for ((i=0;i<38;i++)); do
  if ! kill -0 "$adb_pid" 2>/dev/null; then break; fi
  if local_adb_socket "$adb_pid"; then owned=1; break; fi
  sleep .15
done
if (( ! owned )); then
  echo 'HOLD: no exact self-owned loopback ADB listener in isolated namespace'
  grep -Ei '(^adb:|could not|failed|cannot|permission denied)' "$dir/adb-start.log" | cut -c1-200 | head -10 >&2 || true
  exit 78
fi
[[ -z "$("$adb" -H 127.0.0.1 -P 5037 devices | awk 'NR > 1 && NF' )" ]]
echo 'QA_ADB_LOCAL_SERVER_VERIFIED'
"$emulator" -avd "$avd" -port 5554 -accel on -gpu swiftshader_indirect -no-window -no-metrics -noaudio -no-boot-anim \
  -no-snapshot -wipe-data -memory 3072 -cores 2 >"$dir/emulator.log" 2>&1 &
emu_pid=$!
echo 'QA_GUEST_PROCESS_STARTED: waiting for actual boot'
boot=0
for ((i=0;i<36;i++)); do
  kill -0 "$emu_pid" 2>/dev/null || break
  if [[ "$(timeout 3s "$adb" -H 127.0.0.1 -P 5037 -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" == 1 ]]; then boot=1; break; fi
  sleep 5
done
if (( ! boot )); then
  echo 'HOLD: stock KVM guest not booted. No CPU/stock-image fallback.'
  # Allowlist fixed pre-guest loader/KVM/emulator diagnostics only, no guest/UI log exposure.
  grep -E 'error while loading shared libraries|^emulator: ERROR|KVM requires|Could not open /dev/kvm|^ERROR +[|] (Unknown AVD|Unknown option|Invalid value|[A-Za-z0-9 _.-]+disk space)' "$dir/emulator.log" | head -12 || true
  exit 78
fi
mapfile -t serials < <("$adb" -H 127.0.0.1 -P 5037 devices | awk 'NR > 1 && NF {print $1":"$2}')
[[ "${#serials[@]}" == 1 && "${serials[0]}" == emulator-5554:device ]]
[[ "$(prop ro.kernel.qemu)" == 1 && "$(prop ro.build.version.sdk)" == 36 ]]
[[ "$(prop ro.system.build.fingerprint)" == 'Android/sdk_phone64_x86_64/emu64x:16/BE2A.250530.026.D1/13818094:userdebug/test-keys' ]]
[[ "$(prop ro.product.cpu.abi)" == x86_64 ]]
[[ -z "$(a shell pm list packages -3)" && -z "$(a reverse --list)" ]]
[[ -z "$("$adb" -H 127.0.0.1 -P 5037 forward --list)" ]]
[[ "$(a emu avd name | head -n1 | tr -d '\r')" == "$avd" ]]
echo 'STOCK_API36_AVD: loopback-only host; new wipe-data guest; no installed user packages'
# Fresh one-off QA system credential. No user secret, logging, export, verify/recovery or runtime injection.
set +x
PIN=$(python3 -c 'import secrets; print(secrets.randbelow(90000000)+10000000)')
[[ "$PIN" =~ ^[0-9]{8}$ ]]
if ! a shell locksettings set-pin --user 0 "$PIN" >"$dir/enrollment.log" 2>&1; then
  echo 'HOLD: stock LockSettings credential enrollment failed.'; exit 79
fi
if ! grep -Fq 'Pin set to' "$dir/enrollment.log"; then
  echo 'HOLD: no exact stock credential enrollment receipt.'; exit 79
fi
rm -f -- "$dir/enrollment.log"
receipt(){
  local token="$1" max="$2" i
  for ((i=0;i<max;i++)); do
    if grep -Fq -- "$token" "$phase"; then return 0; fi
    if ! kill -0 "$child" 2>/dev/null; then break; fi
    sleep 1
  done
  echo "HOLD: fixed checkpoint not reached: $token"
  grep -E '^INSTRUMENTATION_(CODE: -?[0-9]+|STATUS: checkpoint=([A-Z_]+)(:[a-zA-Z0-9_; =/,.-]+)?|RESULT: result=FAIL:[A-Za-z0-9_]+: [A-Za-z0-9_ ;+=/().,-]{1,140})$' "$phase" || true
  return 1
}
select_ui(){
  local stage="$1" attempts="${2:-6}" i xy
  for ((i=0;i<attempts;i++)); do
    a shell rm -f "$ui_dump" >/dev/null 2>&1 || return 79
    if timeout 7s "$adb" -H 127.0.0.1 -P 5037 -s "$serial" shell uiautomator dump "$ui_dump" >/dev/null 2>&1 \
      && xy=$(timeout 5s "$adb" -H 127.0.0.1 -P 5037 -s "$serial" exec-out cat "$ui_dump" 2>/dev/null \
      | python3 parse-stock-ui.py "$stage" 2>/dev/null); then
      a shell rm -f "$ui_dump" >/dev/null 2>&1 || return 79
      printf '%s\n' "$xy"
      return 0
    fi
    sleep 1
  done
  echo "HOLD: exact System UI/app selector unavailable: $stage" >&2
  return 79
}
send_pin_events(){
  # Real digit input to an already verified foreground stock credential UI, not locksettings verify.
  local -a keys=()
  local i
  for ((i=0;i<${#PIN};i++)); do keys+=("KEYCODE_${PIN:i:1}"); done
  a shell input keyevent "${keys[@]}" KEYCODE_ENTER >/dev/null
}
observe_live_policy(){
  timeout 4s "$adb" -H 127.0.0.1 -P 5037 -s "$serial" shell dumpsys window policy 2>/dev/null \
    | python3 parse-stock-ui.py "$1" >/dev/null 2>&1
}
wait_live_policy(){
  local stage="$1" n
  for ((n=0;n<12;n++)); do
    if observe_live_policy "$stage"; then return 0; fi
    sleep .25
  done
  echo "HOLD: precise stock Keyguard policy state not observed: $stage" >&2
  return 79
}
wake_stock_bouncer(){
  local size width height
  a shell input keyevent KEYCODE_WAKEUP || return 79
  if select_ui keyguard 1 >/dev/null 2>&1; then return 0; fi
  size="$(a shell wm size | sed -n 's/^Physical size: \([0-9]\+\)x\([0-9]\+\).*$/\1 \2/p' | tr -d '\r')" || return 79
  read -r width height <<< "$size" || return 79
  [[ "$width" =~ ^[0-9]+$ && "$height" =~ ^[0-9]+$ && "$width" -ge 400 && "$height" -ge 600 ]] || return 79
  # Touch the standard show-bouncer surface only, no shell dismiss or credential verification.
  a shell input swipe "$((width/2))" "$((height*90/100))" "$((width/2))" "$((height*30/100))" 300 || return 79
  select_ui keyguard >/dev/null
}
# A newly enrolled PIN is not an unlock. The first screen-off policy snapshot is a
# transition diagnostic, not authentication. Wait for the real SystemUI bouncer
# before entering anything, then require secure, awake, unlocked readback.
a shell input keyevent KEYCODE_SLEEP
if observe_live_policy keyguard-off-policy; then
  echo 'QA_INITIAL_SLEEP_POLICY: observed'
else
  echo 'QA_INITIAL_SLEEP_POLICY: outside exact screen-off snapshot'
fi
wake_stock_bouncer || exit 79
echo 'QA_INITIAL_STOCK_BOUNCER_VISIBLE: exact stock PIN selector'
send_pin_events
wait_live_policy initial-unlocked-policy || exit 79
echo 'QA_INITIAL_STOCK_BOUNCER_UNLOCKED: secure keyguard dismissed by ordinary credential input'
a install --no-streaming "$dir/fixture.apk" >/dev/null
installed=1
phase="$dir/instrumentation.txt"
timeout 215s "$adb" -H 127.0.0.1 -P 5037 -s "$serial" shell am instrument -w -r "$pkg/.LockedCmsInstrumentation" >"$phase" 2>&1 &
child=$!
receipt 'checkpoint=READY_FOR_LOCK' 16
a shell input keyevent KEYCODE_SLEEP
receipt 'checkpoint=LOCKED_RECEIPT:ciphertext_only;native_auth_denied;actual_keyguard_locked' 56
wake_stock_bouncer || exit 79
send_pin_events
receipt 'checkpoint=READY_OPEN_BUTTON:hardware_auth=' 63
point="$(select_ui open)" || exit 79
read -r x y <<<"$point"
[[ "$x" =~ ^[0-9]+$ && "$y" =~ ^[0-9]+$ ]]
a shell input tap "$x" "$y"
select_ui prompt >/dev/null || exit 79
send_pin_events
unset PIN
receipt 'checkpoint=PASS:wrong_owner;wrong_revision;bad_inner_owner;bad_inner_revision;missing_auth;revoked;native_opaque_CMS_open' 18
for _remain in {1..20}; do if ! owned_child_live "$child"; then break; fi; sleep .2; done
if owned_child_live "$child"; then
  echo 'HOLD: instrumentation transport never finalized after its success marker' >&2
  exit 78
fi
wait "$child"
child=''
grep -Fxq 'INSTRUMENTATION_CODE: -1' "$phase"
grep -Eq '^INSTRUMENTATION_RESULT: result=PASS: device-locked ciphertext receipt and OS-authenticated exact CMS open; hardwareAuth=(true|false)$' "$phase"
printf '%s\n' 'PASS_PLATFORM_ONLY: actual locked/noninteractive receipt, real credential UI & opaque Keystore CMS, negative scopes and revoked file.' \
  'PHYSICAL_HARDWARE_UNVERIFIED: this is an emulator, regardless of software-reported KeyInfo.'
