#!/usr/bin/env bash
# Independent test-only APK. No INTERNET, network, production signer or app data.
set -euo pipefail
cd "$(dirname "$0")/../.."
mode=${1:-run}
case "$mode" in run|--writer|--composite-writer|--build-only|--host-preflight|--writer-host-preflight|--composite-host-preflight) ;; *)
    echo "Use: $0 [run|--writer|--composite-writer|--build-only|--host-preflight|--writer-host-preflight|--composite-host-preflight]" >&2; exit 2 ;;
esac
if [[ "$mode" != *host-preflight ]]; then : "${ANDROID_JAR:?}" "${ANDROID_TOOLS:?}"; fi
pkg=pro.veor.notes.bundlev2fixture
out=$(mktemp -d)
installed=0
cleanup(){
    local result=$1
    if (( installed )) && ! adb -s "$serial" uninstall "$pkg"; then
        echo "Could not remove disposable V2 fixture from $serial" >&2
        (( result != 0 )) || result=1
    fi
    rm -rf -- "$out"
    return "$result"
}
trap 'result=$?; cleanup "$result"; exit $?' EXIT
if [[ "$mode" == run || "$mode" == --writer || "$mode" == --composite-writer ]]; then
    serial=${ANDROID_SERIAL:?Select one disposable emulator with ANDROID_SERIAL}
    [[ "$serial" =~ ^emulator-[0-9]+$ ]]
    [[ "$(adb -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')" = 1 ||
       "$(adb -s "$serial" shell getprop ro.boot.qemu | tr -d '\r')" = 1 ]]
    [[ "$(adb -s "$serial" shell getprop sys.boot_completed | tr -d '\r')" = 1 ]]
    ! adb -s "$serial" shell pm path "$pkg" | grep -q '^package:'
fi
cat > "$out/AndroidManifest.xml" <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="pro.veor.notes.bundlev2fixture">
 <uses-sdk android:minSdkVersion="30" android:targetSdkVersion="34"/>
 <instrumentation android:name="pro.veor.notes.SpaceBundleV2AndroidTest" android:targetPackage="pro.veor.notes.bundlev2fixture"/>
 <application android:allowBackup="false" android:label="Notes Local V2 Fixture"/>
</manifest>
XML
mkdir -p "$out"/{classes,dex,assets}
ffmpeg -nostdin -loglevel error -f lavfi -i 'testsrc2=size=96x64:rate=5' -t 3 \
    -c:v libx264 -pix_fmt yuv420p -g 1 -movflags +faststart "$out/assets/bundle-fixture.mp4"
test "$(stat -c %s "$out/assets/bundle-fixture.mp4")" -le 131072
deps="${BUCKET_TEST_DEPS:-$PWD/vendor}"
cp="$deps/okhttp-3.14.9.jar:$deps/okio-1.17.2.jar"
if [[ "$mode" == *host-preflight ]]; then
    # The JVM checks the exact read adapter, but does not instantiate Android
    # SpaceFile. This shape stub is host-only, never linked into the fixture APK.
    cat > "$out/SpaceFile.java" <<'JAVA'
package pro.veor.notes;
final class SpaceFile {
    String device,id; boolean local; SpaceCloudCatalog.Read cloud;
    SpaceFile withCloud(SpaceCloudCatalog.Read source){throw new AssertionError("No host UI");}
}
JAVA
    cat > "$out/HostLifecycleCaller.java" <<'JAVA'
package pro.veor.notes.cloudlab;
import java.nio.file.*;
import java.util.Arrays;
public final class HostLifecycleCaller {
    public static void main(String[] args)throws Exception {
        Path root=Paths.get(args[0]),marker=root.resolve("host-pid");
        byte[] media=Files.readAllBytes(Paths.get(args[1]));
        if(args[2].equals("writer-crash")){
            BundleRangesV2Test.androidWriterCrash(root,media,Math.toIntExact(ProcessHandle.current().pid()),
                ()->Runtime.getRuntime().halt(73));
            throw new AssertionError("Host writer did not terminate");
        }else if(args[2].equals("writer-resume")){
            BundleRangesV2Test.androidWriterResume(root,media,Math.toIntExact(ProcessHandle.current().pid()),
                member->pro.veor.notes.SpaceBundleV2AdapterProbe.verify(member,media));
            System.out.println("PASS Stage D host: exact resumed root without replay, V2 append, V1 preseed witness intact");
        }else if(args[2].equals("composite-crash")){
            BundleRangesV2Test.androidCompositeCrash(root,media,Math.toIntExact(ProcessHandle.current().pid()),
                ()->Runtime.getRuntime().halt(74));
            throw new AssertionError("Host composite fixture did not terminate");
        }else if(args[2].equals("composite-resume")){
            BundleRangesV2Test.androidCompositeResume(root,media,Math.toIntExact(ProcessHandle.current().pid()),
                member->pro.veor.notes.SpaceBundleV2AdapterProbe.verify(member,media));
            System.out.println("PASS Stage F host: exact composite ACK without PUT, targeted adapter, previous pin and V1 intact");
        }else if(args[2].equals("prepare")){
            BundleRangesV2Test.androidPrepare(root,media);
            Files.writeString(marker,Long.toString(ProcessHandle.current().pid()));
            System.out.println("PASS JVM process 1: accepted unverified packet and persisted fixture state");
        }else{
            if(Long.parseLong(Files.readString(marker))==ProcessHandle.current().pid())throw new AssertionError("same process");
            byte[] selected=BundleRangesV2Test.androidResume(root,media,
                member->pro.veor.notes.SpaceBundleV2AdapterProbe.verify(member,media));
            if(!Arrays.equals(selected,media))throw new AssertionError("media bytes differ");
            System.out.println("PASS JVM process 2: no duplicate pack PUT, exact selected MP4, PKD1 tail and namespace isolation");
        }
    }
}
JAVA
    javac --release 11 -encoding UTF-8 -cp "$cp" -d "$out/classes" \
        src/pro/veor/notes/{BucketCost,BoundedSourceRead,SpaceCloudCatalog,SpaceBundleMemberRead}.java \
        src/pro/veor/notes/cloudlab/*.java tests/cloud-bucket/BundleRangesV2Test.java \
        tests/cloud-bucket/android-reader-fixture/SpaceBundleV2AdapterProbe.java \
        "$out/HostLifecycleCaller.java" "$out/SpaceFile.java"
    host(){ java -ea -cp "$out/classes:$cp" pro.veor.notes.cloudlab.HostLifecycleCaller "$out/state" "$out/assets/bundle-fixture.mp4" "$1"; }
    if [[ "$mode" == --writer-host-preflight ]]; then
        rc=0;host writer-crash || rc=$?
        test "$rc" -eq 73
        host writer-resume
    elif [[ "$mode" == --composite-host-preflight ]]; then
        rc=0;host composite-crash || rc=$?
        test "$rc" -eq 74
        host composite-resume
    else
        host prepare
        host resume
    fi
    exit 0
fi
javac --release 8 -encoding UTF-8 -proc:none -cp "$ANDROID_JAR:$cp" -d "$out/classes" \
    src/pro/veor/notes/{BucketCost,BoundedSourceRead,SpaceCloudCatalog,SpaceFile,SpaceBundleMemberRead}.java \
    src/pro/veor/notes/cloudlab/*.java \
    tests/cloud-bucket/BundleRangesV2Test.java tests/cloud-bucket/android-reader-fixture/*.java
"$ANDROID_TOOLS/d8" --min-api 30 --lib "$ANDROID_JAR" --output "$out/dex" \
    "$deps/okhttp-3.14.9.jar" "$deps/okio-1.17.2.jar" $(find "$out/classes" -name '*.class')
"$ANDROID_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest "$out/AndroidManifest.xml" -A "$out/assets" -0 mp4 -o "$out/unsigned.apk"
(cd "$out/dex" && zip -q ../unsigned.apk classes*.dex)
keytool -genkeypair -alias fixture -keyalg RSA -keysize 2048 -validity 2 -dname CN=DisposableBundleV2Test \
  -storetype PKCS12 -keystore "$out/key.p12" -storepass only-local -keypass only-local >/dev/null 2>&1
"$ANDROID_TOOLS/zipalign" -f -P 16 4 "$out/unsigned.apk" "$out/aligned.apk"
"$ANDROID_TOOLS/apksigner" sign --ks "$out/key.p12" --ks-key-alias fixture --ks-pass pass:only-local \
  --out "$out/fixture.apk" "$out/aligned.apk"
"$ANDROID_TOOLS/apksigner" verify "$out/fixture.apk"
"$ANDROID_TOOLS/aapt2" dump permissions "$out/fixture.apk" | tee "$out/permissions"
! grep -Fq android.permission.INTERNET "$out/permissions"
if [[ "$mode" == --build-only ]]; then
    echo "PASS isolated V2 Android fixture build / signature / no INTERNET"
    exit 0
fi
adb -s "$serial" install --no-incremental "$out/fixture.apk"
installed=1
proof=${NOTES_V2_ANDROID_PROOF_DIR:-android-proof/bundle-v2}
mkdir -p -- "$proof"
component="$pkg/pro.veor.notes.SpaceBundleV2AndroidTest"
instrument(){
    local phase=$1 marker=$2
    timeout 240s adb -s "$serial" shell am instrument -w -e phase "$phase" "$component" | tr -d '\r' | tee "$proof/$phase.log"
    grep -Fxq "$marker" "$proof/$phase.log"
    ! grep -Eq '^FAIL Android V2 fixture:|^INSTRUMENTATION_FAILED:' "$proof/$phase.log"
}
if [[ "$mode" == --writer || "$mode" == --composite-writer ]]; then
    # The fixture kills its own process after a private durable receipt. The
    # next phase independently checks that receipt and a different PID. The
    # shell deliberately does not force-stop the app for this proof.
    phase=writer
    if [[ "$mode" == --composite-writer ]]; then phase=composite; fi
    set +e
    timeout 240s adb -s "$serial" shell am instrument -w -e phase "$phase-crash" "$component" | tr -d '\r' | tee "$proof/$phase-crash.log"
    cut_status=("${PIPESTATUS[@]}")
    set -e
    (( cut_status[0] <= 1 && cut_status[1] == 0 && cut_status[2] == 0 ))
    ! grep -Eq '^FAIL Android V2 fixture:|^INSTRUMENTATION_FAILED:' "$proof/$phase-crash.log"
    stopped=0
    for attempt in {1..15}; do
        if ! adb -s "$serial" shell pidof "$pkg" | grep -Eq '[0-9]'; then stopped=1;break; fi
        sleep 0.2
    done
    test "$stopped" -eq 1
    if [[ "$phase" == composite ]]; then
        instrument composite-resume 'PASS V2 composite Android restart: exact ACK without PUT, targeted SpaceFile, previous pin and V1 intact'
        echo "PASS isolated V2 Android composite + process termination + previous pin and V1 witness"
    else
        instrument writer-resume 'PASS V2 durable Android writer: exact acknowledged root, native media, append, V1 witness intact'
        echo "PASS isolated V2 Android durable writer + process termination + V1 witness"
    fi
else
    instrument prepare 'PASS V2 prepare: accepted staged pack, no exposed head'
    adb -s "$serial" shell am force-stop "$pkg"
    instrument resume 'PASS V2 restart: exact bounded frames, Android media seek, isolated legacy read'
    echo "PASS isolated V2 Android prepare + process restart + cold read"
fi
