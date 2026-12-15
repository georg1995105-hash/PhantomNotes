#!/usr/bin/env bash
# Offline companion to the signed release's existing CI tests. Run after build.sh.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_JAR:?set to Android API 36 platform jar}"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
cp="build/classes:build/tesseract.jar:$ANDROID_JAR"
tests=(SpaceGalleryTest SpaceViewerTest SpaceSplitInstallerTest SpaceTextTest SpaceCloudRuntimeTest)
for t in "${tests[@]}"; do
 javac --release 8 -encoding UTF-8 -cp "$cp" -d "$out" "tests/$t.java"
 java -ea -cp "$out:$cp" "pro.veor.notes.$t"
done
python3 tests/space-hub/run.py
