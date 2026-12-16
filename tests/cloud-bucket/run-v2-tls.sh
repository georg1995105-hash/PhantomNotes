#!/usr/bin/env bash
# Loopback only. No provider endpoints, secrets, or production trust stores.
set -euo pipefail
cd "$(dirname "$0")/../.."
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
deps="${BUCKET_TEST_DEPS:-$PWD/vendor}"
cp="$deps/okhttp-3.14.9.jar:$deps/okio-1.17.2.jar"
mkdir "$work/classes"
javac --release 11 -encoding UTF-8 -cp "$cp" -d "$work/classes" \
    src/pro/veor/notes/{BucketCost,BoundedSourceRead}.java src/pro/veor/notes/cloudlab/*.java \
    tests/cloud-bucket/{BundleRangesV2Test,BundleS3HttpsTest,S3HttpsTest}.java
fixture(){
    keytool -genkeypair -alias fixture -storetype PKCS12 -keyalg RSA -keysize 2048 -validity 2 \
        -dname "CN=$2" -ext "SAN=dns:$2" -storepass test-only-fixture-key -keypass test-only-fixture-key \
        -keystore "$work/$1.p12" >/dev/null 2>&1
}
fixture correct s3.fixture.test
fixture wrong-ca s3.fixture.test
fixture wrong-san other.fixture.test
java -ea -cp "$work/classes:$cp" pro.veor.notes.cloudlab.S3HttpsTest "$work/correct.p12"
java -ea -cp "$work/classes:$cp" pro.veor.notes.cloudlab.BundleS3HttpsTest "$work" \
    "$work/correct.p12" "$work/wrong-ca.p12" "$work/wrong-san.p12"
