#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_JAR:?}" "${ANDROID_TOOLS:?}" "${JAVA_HOME:?}"
out="$(mktemp -d)"
trap 'rm -rf -- "$out"' EXIT
mkdir "$out/jvm" "$out/classes" "$out/dex"
javac="$JAVA_HOME/bin/javac"
java="$JAVA_HOME/bin/java"
aapt="$ANDROID_TOOLS/aapt2"
src=src/pro/veor/notes
checks=tests/peer-pdf
"$javac" --release 8 -encoding UTF-8 -proc:none -d "$out/jvm" \
    "$src/PdfReadLease.java" "$src/PdfFrameSlot.java" "$checks/PdfPreviewLifecycleCheck.java"
"$java" -cp "$out/jvm" pro.veor.notes.PdfPreviewLifecycleCheck
"$javac" --release 8 -encoding UTF-8 -proc:none -cp "$ANDROID_JAR" -d "$out/classes" \
    "$src"/{PdfReadLease,PdfFrameSlot,PdfIsolatedProtocol,PdfIsolatedReader,PdfIsolatedService,PeerPdfPreview}.java \
    "$checks"/PdfPreview{Fixture,AndroidCheck}.java
mapfile -t classes < <(find "$out/classes" -name '*.class')
"$ANDROID_TOOLS/d8" --min-api 30 --lib "$ANDROID_JAR" --output "$out/dex" "${classes[@]}"
test -s "$out/dex/classes.dex"
"$aapt" link -I "$ANDROID_JAR" --manifest "$checks/AndroidManifest.xml" -o "$out/fixture-manifest.apk"
fixture_manifest=$("$aapt" dump badging "$out/fixture-manifest.apk")
grep -Fx "minSdkVersion:'30'" <<<"$fixture_manifest"
grep -E "^package: name='pro.veor.notes.pdfpreviewlocalqa' " <<<"$fixture_manifest"
if grep -q '^uses-permission:' <<<"$fixture_manifest"; then exit 1; fi
echo 'PASS isolated native fixture compile/min30/manifest, zero permissions. No signing or device execution.'
