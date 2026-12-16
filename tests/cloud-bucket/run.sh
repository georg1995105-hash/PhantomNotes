#!/usr/bin/env bash
# Synthetic cloud release gate. All network traffic in this suite is loopback.
set -euo pipefail
cd "$(dirname "$0")/../.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir "$work/classes"
deps="${BUCKET_TEST_DEPS:-$PWD/vendor}"
cp="$deps/okhttp-3.14.9.jar:$deps/okio-1.17.2.jar"
test -f "$deps/okhttp-3.14.9.jar" && test -f "$deps/okio-1.17.2.jar"
javac --release 11 -encoding UTF-8 -cp "$cp" -d "$work/classes" \
    src/pro/veor/notes/CloudNetworkPolicy.java src/pro/veor/notes/CloudDiagnosticScope.java src/pro/veor/notes/BucketCost.java src/pro/veor/notes/BoundedSourceRead.java src/pro/veor/notes/cloudlab/*.java \
    tests/BucketCostTest.java tests/cloud-bucket/*.java tools/ProvisionCard.java
keytool -genkeypair -alias fixture -storetype PKCS12 -keyalg RSA -keysize 2048 -validity 2 \
    -dname CN=s3.fixture.test -ext 'SAN=dns:s3.fixture.test,dns:test-fixture.s3.hf.co,dns:test-fixture.xethub.hf.co' \
    -storepass test-only-fixture-key -keypass test-only-fixture-key \
    -keystore "$work/localhost-fixture.p12" >/dev/null 2>&1
java -ea -cp "$work/classes:$cp" pro.veor.notes.CloudNetworkPolicyTest
java -ea -cp "$work/classes:$cp" pro.veor.notes.CloudDiagnosticScopeTest
java -ea -cp "$work/classes:$cp" pro.veor.notes.BucketCostTest
java -ea -cp "$work/classes:$cp" pro.veor.notes.cloudlab.CheckpointDigestOracleTest
java -ea -cp "$work/classes:$cp" pro.veor.notes.cloudlab.OwnerRecoveryTest
java -ea -cp "$work/classes:$cp" pro.veor.notes.cloudlab.BucketEngineTest
java -ea -cp "$work/classes:$cp" pro.veor.notes.cloudlab.CloudAdmissionTest
java -ea -cp "$work/classes:$cp" pro.veor.notes.cloudlab.CloudEnrollmentTest
java -ea -cp "$work/classes:$cp" pro.veor.notes.cloudlab.HfEnrollmentPairTest "$work"
java -ea -cp "$work/classes:$cp" pro.veor.notes.cloudlab.CloudWriterRestartTest
java -ea -Xmx360m -cp "$work/classes:$cp" pro.veor.notes.cloudlab.FirstCheckpoint "$work/first-visible"
java -ea -cp "$work/classes:$cp" pro.veor.notes.cloudlab.SharedReadRestartTest
java -ea -cp "$work/classes:$cp" pro.veor.notes.cloudlab.ImmutablePutRaceTest
java -ea -cp "$work/classes:$cp" pro.veor.notes.cloudlab.VaultTest
java -ea -cp "$work/classes:$cp" pro.veor.notes.cloudlab.S3HttpsTest "$work/localhost-fixture.p12"
python3 tests/cloud-bucket/test_overwrite_model.py
