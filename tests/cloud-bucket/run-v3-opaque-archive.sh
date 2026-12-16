#!/usr/bin/env bash
# Synthetic encrypted data path only; no provider endpoints or credentials.
set -euo pipefail
cd "$(dirname "$0")/../.."
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
deps="${BUCKET_TEST_DEPS:-$PWD/vendor}"
cp="$deps/okhttp-3.14.9.jar:$deps/okio-1.17.2.jar"
mkdir "$work/classes"
ffmpeg -nostdin -loglevel error -f lavfi -i 'testsrc2=size=96x64:rate=5' -t 3 \
    -c:v libx264 -pix_fmt yuv420p -g 1 -movflags +faststart "$work/clip.mp4"
javac --release 11 -encoding UTF-8 -cp "$cp" -d "$work/classes" \
    src/pro/veor/notes/{BucketCost,BoundedSourceRead}.java src/pro/veor/notes/cloudlab/*.java \
    tests/cloud-bucket/BundleOpaqueArchiveV3Test.java
java -ea -Xmx224m -cp "$work/classes:$cp" pro.veor.notes.cloudlab.BundleOpaqueArchiveV3Test "$work/state" "$work/clip.mp4"
