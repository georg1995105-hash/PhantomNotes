#!/usr/bin/env bash
# One booted disposable Android emulator, two separate fixture package UIDs.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?}"
sdk="${ANDROID_JAR:-$ANDROID_HOME/platforms/android-36/android.jar}"
bt="${ANDROID_TOOLS:-$ANDROID_HOME/build-tools/36.0.0}"
case "${NOTES_LAYOUT_PROFILE:-both}" in
  both)
    ANDROID_JAR="$sdk" python3 tests/peer-note-snapshots/run.py
    NOTES_LAYOUT_PROFILE=phone bash "$0"
    NOTES_LAYOUT_PROFILE=tablet bash "$0"
    exit 0 ;;
  phone) size=640x1280; dpi=320; font=1.0; expected=phone-compact ;;
  tablet) size=1400x1100; dpi=160; font=1.30; expected=tablet-large-text ;;
  *) echo 'Unknown Notes test layout'; exit 2 ;;
esac
echo "Verifying Notes in the $NOTES_LAYOUT_PROFILE fixture"
mapfile -t serials < <(adb devices | awk 'NR>1 && $2=="device" {print $1}')
[[ "${#serials[@]}" == 1 && "${serials[0]}" =~ ^emulator-[0-9]+$ ]]
export ANDROID_SERIAL="${serials[0]}"
[[ $(adb shell getprop ro.kernel.qemu | tr -d '\r') == 1 || $(adb shell getprop ro.boot.qemu | tr -d '\r') == 1 ]]
a=pro.veor.notes.pairqaa; b=pro.veor.notes.pairqab
tmp=$(mktemp -d)
ok=(); oldsize=$(adb shell wm size | sed -n 's/^Override size: //p' | tr -d '\r')
olddpi=$(adb shell wm density | sed -n 's/^Override density: //p' | tr -d '\r')
oldfont=$(adb shell settings get system font_scale | tr -d '\r')
cleanup(){ code=$?; set +e; for p in "${ok[@]}"; do adb uninstall "$p" >/dev/null; done
  adb shell wm size "${oldsize:-reset}"; adb shell wm density "${olddpi:-reset}"
  if [[ -z "$oldfont" || "$oldfont" == null ]]; then adb shell settings delete system font_scale
  else adb shell settings put system font_scale "$oldfont"; fi
  rm -rf -- "$tmp"; exit "$code"; }
trap cleanup EXIT
for p in "$a" "$b"; do ! adb shell pm list packages | tr -d '\r' | grep -Fxq "package:$p"; done
adb shell wm size "$size"; adb shell wm density "$dpi"
adb shell settings put system font_scale "$font"
mkdir "$tmp/classes" "$tmp/dex"
deps="vendor/core-3.5.3.jar"
javac --release 8 -encoding UTF-8 -proc:none -cp "$sdk:build/classes:$deps" -d "$tmp/classes" tests/NotesPairAcceptance.java tests/NotesPairLayoutChecks.java
"$bt/d8" --min-api 28 --lib "$sdk" --classpath build/classes --classpath "$deps" --output "$tmp/dex" $(find "$tmp/classes" -name '*.class')
shopt -s nullglob
dex=(build/dex/classes*.dex)
(( ${#dex[@]} > 0 ))
mkdir "$tmp/all"; cp "${dex[@]}" "$tmp/all/"
cp "$tmp/dex/classes.dex" "$tmp/all/classes$((${#dex[@]}+1)).dex"
keytool -genkeypair -alias test -keyalg RSA -keysize 2048 -validity 2 -dname CN=DisposableNotesPairQA -keystore "$tmp/fixture.p12" -storepass only-local -keypass only-local >/dev/null 2>&1
for p in "$a" "$b"; do
cat > "$tmp/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$p">
 <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="34"/>
 <uses-permission android:name="android.permission.INTERNET"/><uses-permission android:name="android.permission.CAMERA"/>
 <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/><uses-permission android:name="android.permission.ACCESS_WIFI_STATE"/>
 <uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE"/>
 <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/><uses-permission android:name="android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE"/>
 <uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>
 <queries><package android:name="$a"/><package android:name="$b"/></queries>
 <instrumentation android:name="pro.veor.notes.NotesPairAcceptance" android:targetPackage="$p"/>
 <application android:allowBackup="false" android:theme="@style/AppTheme" android:label="Disposable notes pairing fixture">
  <activity android:name="pro.veor.notes.MainActivity" android:exported="false"/>
  <activity android:name="pro.veor.notes.SpaceDevices" android:exported="false"/>
  <activity android:name="pro.veor.notes.SpacePair" android:exported="false"/>
  <activity android:name="pro.veor.notes.SpaceCamera" android:exported="false"/>
  <service android:name="pro.veor.notes.SpaceService" android:exported="false" android:foregroundServiceType="connectedDevice"/>
  <service android:name="pro.veor.notes.PdfIsolatedService" android:isolatedProcess="true" android:exported="false"/>
 </application>
</manifest>
XML
"$bt/aapt2" link -I "$sdk" --manifest "$tmp/AndroidManifest.xml" -o "$tmp/$p.apk" build/res.zip
(cd "$tmp/all" && zip -q "$tmp/$p.apk" classes*.dex)
"$bt/zipalign" -f -P 16 4 "$tmp/$p.apk" "$tmp/$p.aligned.apk"
"$bt/apksigner" sign --ks "$tmp/fixture.p12" --ks-key-alias test --ks-pass pass:only-local --out "$tmp/$p.signed.apk" "$tmp/$p.aligned.apk"
adb install --no-incremental -g "$tmp/$p.signed.apk"; ok+=("$p")
done
ticket=$(openssl rand -hex 32)
timeout 335s adb shell am instrument -w -e fixture_ticket "$ticket" "$a/pro.veor.notes.NotesPairAcceptance" > "$tmp/a.log" 2>&1 & first=$!
for i in {1..60}; do grep -Eq '^INSTRUMENTATION_STATUS: port=[0-9]+' "$tmp/a.log" && break; kill -0 "$first" 2>/dev/null || break; sleep 1; done
if ! grep -q 'ready-source' "$tmp/a.log"; then cat "$tmp/a.log"; echo 'Source did not expose a visible valid invitation'; exit 1; fi
port=$(sed -nE 's/^INSTRUMENTATION_STATUS: port=([0-9]+).*/\1/p' "$tmp/a.log" | tail -1)
[[ "$port" =~ ^[0-9]+$ && "$port" -gt 0 && "$port" -lt 65536 ]]
timeout 275s adb shell am instrument -w -e fixture_ticket "$ticket" -e fixture_port "$port" "$b/pro.veor.notes.NotesPairAcceptance" > "$tmp/b.log" 2>&1 || { cat "$tmp/b.log"; exit 1; }
wait "$first" || { cat "$tmp/a.log" "$tmp/b.log"; exit 1; }
cat "$tmp/a.log" "$tmp/b.log"
for p in a b; do grep -Fq 'PASS Notes pairing fixture' "$tmp/$p.log"; done
grep -Eq "^INSTRUMENTATION_STATUS: notes_layout=$expected[[:space:]]*$" "$tmp/b.log"
grep -Eq '^INSTRUMENTATION_STATUS: ordinary_background=android_task_stopped_cached_exactly_once_and_rendered_on_return[[:space:]]*$' "$tmp/b.log"
case "${NOTES_SAF_API:-}" in
  28) grep -Eq '^INSTRUMENTATION_STATUS: save_lifecycle=legacy_cache_retained_no_external_save[[:space:]]*$' "$tmp/b.log" ;;
  36) grep -Eq '^INSTRUMENTATION_STATUS: save_lifecycle=real_stock_cancel_paused_(stopped_)?resumed_same_note_(visible|reopened)[[:space:]]*$' "$tmp/b.log" ;;
esac
echo "PASS $NOTES_LAYOUT_PROFILE: visible QR, separate identities, Notes cards, keyboard, offline restore and revocation. Synthetic camera and input; not a physical device test."
