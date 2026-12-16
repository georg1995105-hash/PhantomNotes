#!/usr/bin/env bash
# LOCAL synthetic V2 only. Do not mix with live V1 heads or provider access.
set -euo pipefail
cd "$(dirname "$0")/../.."
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
deps="${BUCKET_TEST_DEPS:-$PWD/vendor}"
cp="$deps/okhttp-3.14.9.jar:$deps/okio-1.17.2.jar"
mkdir "$work/classes"
javac --release 11 -encoding UTF-8 -cp "$cp" -d "$work/classes" \
    src/pro/veor/notes/{BucketCost,BoundedSourceRead}.java src/pro/veor/notes/cloudlab/*.java \
    tests/cloud-bucket/BundleRangesV2Test.java
java -ea -Xmx360m -cp "$cp:$work/classes" pro.veor.notes.cloudlab.BundleRangesV2Test "$work" "$@"
