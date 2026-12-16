#!/usr/bin/env bash
# Synthetic metadata-only wire proof. No real cloud or credentials.
set -euo pipefail
cd "$(dirname "$0")/../.."
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
deps="${BUCKET_TEST_DEPS:-$PWD/vendor}"
cp="$deps/okhttp-3.14.9.jar:$deps/okio-1.17.2.jar"
mkdir "$work/classes"
javac --release 11 -encoding UTF-8 -cp "$cp" -d "$work/classes" \
    src/pro/veor/notes/{BucketCost,BoundedSourceRead}.java src/pro/veor/notes/cloudlab/*.java \
    tests/cloud-bucket/BundleOpaqueDirectoryV3Test.java
java -ea -Xmx224m -cp "$work/classes:$cp" pro.veor.notes.cloudlab.BundleOpaqueDirectoryV3Test
