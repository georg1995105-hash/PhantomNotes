#!/usr/bin/env bash
set -euo pipefail
umask 077
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
[[ "${GITHUB_ACTIONS:-}" == true && "${GITHUB_EVENT_NAME:-}" == pull_request ]]
[[ "${GITHUB_REPOSITORY:-}" == georg1995105-hash/PhantomNotes && "${GITHUB_RUN_ATTEMPT:-}" == 1 ]]
[[ "${GITHUB_RUN_ID:-}" =~ ^[0-9]+$ ]]
: "${ANDROID_HOME:?}" "${JAVA_HOME_17_X64:?}" "${RUNNER_TEMP:?}"
work="$RUNNER_TEMP/notes-cms-fixture"
test -d "$work" && test ! -L "$work" && test -O "$work"
sha256sum -c "$work/current-fixture.sha256"
sha256sum -c "$work/fresh-avd.sha256"
test -r /dev/kvm && test -w /dev/kvm
net="notes-cms-${GITHUB_RUN_ID}"
sudo ip netns add "$net"
cleanup(){
  local code=$? cleanup_error=0 sig pid n current
  trap - EXIT INT TERM
  # Only pids in the fresh namespace created by this invocation, and only while they are there.
  for sig in TERM KILL; do
    while read -r pid; do
      if [[ "$pid" =~ ^[0-9]+$ ]] && sudo ip netns identify "$pid" 2>/dev/null | grep -Fxq -- "$net"; then
        sudo kill "-$sig" -- "$pid" 2>/dev/null || true
      fi
    done < <(sudo ip netns pids "$net")
    for n in {1..10}; do
      current="$(sudo ip netns pids "$net" 2>/dev/null)" || { cleanup_error=1; break; }
      if [[ -z "$current" ]]; then break; fi
      sleep .2
    done
    if [[ -z "$current" ]]; then break; fi
  done
  if [[ -n "${current:-}" ]]; then cleanup_error=1; fi
  if ! sudo ip netns del "$net"; then cleanup_error=1; fi
  if ! timeout 12s rm -rf -- "$work"; then cleanup_error=1; fi
  if (( cleanup_error )); then
    echo "QA_NAMESPACE_CLEANUP_INCOMPLETE: original_status=$code" >&2
    if (( code == 0 )); then code=80; fi
  else
    echo "QA_NAMESPACE_CLEANUP_FINISHED: original_status=$code"
  fi
  exit "$code"
}
trap cleanup EXIT
sudo ip -n "$net" link set dev lo up
mkdir -m 700 "$work"/{home,runtime-android,tmp}
sudo ip netns exec "$net" runuser -u "$(id -un)" -- env -i \
  PATH=/usr/bin:/bin HOME="$work/home" TMPDIR="$work/tmp" ANDROID_TMP="$work/tmp" \
  ANDROID_AVD_HOME="$work/avd" ANDROID_USER_HOME="$work/runtime-android" \
  ANDROID_HOME="$ANDROID_HOME" ANDROID_SDK_ROOT="$ANDROID_HOME" JAVA_HOME="$JAVA_HOME_17_X64" \
  NOTES_QA_NAMESPACE="$net" LC_ALL=C \
  timeout --signal=TERM --kill-after=15s 12m bash "$PWD/drive-stock-avd.sh" "$work"
