#!/usr/bin/env bash
set -euo pipefail
export ANDROID_JAR="$ANDROID_HOME/platforms/android-36/android.jar" ANDROID_TOOLS="$ANDROID_HOME/build-tools/36.0.0"
sdk="$ANDROID_JAR"; bt="$ANDROID_TOOLS"; out="$GITHUB_WORKSPACE/qa-apks"; mkdir -p "$out"
export SIGNING_KEY="$RUNNER_TEMP/category-build.p12" KEY_PASS=disposable-ci-only
keytool -genkeypair -alias notes -keyalg RSA -keysize 2048 -validity 2 -dname CN=DisposableCategoryBuild -keystore "$SIGNING_KEY" -storepass "$KEY_PASS" -keypass "$KEY_PASS"
fixture="$RUNNER_TEMP/category-fixture.p12"; keytool -genkeypair -alias test -keyalg RSA -keysize 2048 -validity 2 -dname CN=DisposableCategoryFixture -keystore "$fixture" -storepass only-local -keypass only-local
for name in baseline candidate; do
 sha="$BASE"; [[ "$name" != candidate ]] || sha="$CANDIDATE"
 git worktree add --detach "$RUNNER_TEMP/$name" "$sha"
 (
 cd "$RUNNER_TEMP/$name"; test "$(git rev-parse HEAD)" = "$sha"; bash build.sh
 read -r VERSION CODE < <(python3 tests/release_identity.py manifest AndroidManifest.xml)
 tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT;mkdir "$tmp/classes" "$tmp/dex" "$tmp/all"
 deps=vendor/core-3.5.3.jar
 javac --release 8 -encoding UTF-8 -proc:none -cp "$sdk:build/classes:$deps" -d "$tmp/classes" "$GITHUB_WORKSPACE/tests/category-home-qa/CategoryHomeQA.java"
 "$bt/d8" --min-api 28 --lib "$sdk" --classpath build/classes --classpath "$deps" --output "$tmp/dex" $(find "$tmp/classes" -name '*.class')
 shopt -s nullglob
 dex=(build/dex/classes*.dex); ((${#dex[@]}>0)); cp "${dex[@]}" "$tmp/all/"; cp "$tmp/dex/classes.dex" "$tmp/all/classes$((${#dex[@]}+1)).dex"
 cat > "$tmp/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="pro.veor.notes.categoryhomeqa" android:versionCode="$CODE" android:versionName="$VERSION">
 <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="34"/>
 <uses-permission android:name="android.permission.INTERNET"/>
 <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
 <uses-permission android:name="android.permission.ACCESS_WIFI_STATE"/>
 <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32"/>
 <uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE"/>
 <instrumentation android:name="pro.veor.notes.CategoryHomeQA" android:targetPackage="pro.veor.notes.categoryhomeqa"/>
 <application android:allowBackup="false" android:theme="@style/AppTheme" android:label="Category Home QA" android:icon="@drawable/icon">
  <activity android:name="pro.veor.notes.MainActivity" android:launchMode="singleTop" android:exported="false" android:configChanges="orientation|screenSize|keyboardHidden"/>
  <activity android:name="pro.veor.notes.SpaceActivity" android:exported="false" android:configChanges="orientation|screenSize|keyboardHidden|smallestScreenSize"/>
  <activity android:name="pro.veor.notes.SpaceDevices" android:exported="false"/>
  <activity android:name="pro.veor.notes.SpacePair" android:exported="false"/>
  <service android:name="pro.veor.notes.SpaceService" android:exported="false" android:foregroundServiceType="connectedDevice"/>
 </application>
</manifest>
XML
 "$bt/aapt2" link -I "$sdk" --manifest "$tmp/AndroidManifest.xml" -o "$tmp/fixture.apk" build/res.zip
 (cd "$tmp/all" && zip -q "$tmp/fixture.apk" classes*.dex)
 "$bt/zipalign" -f -P 16 4 "$tmp/fixture.apk" "$tmp/fixture.aligned.apk"
 "$bt/apksigner" sign --ks "$fixture" --ks-key-alias test --ks-pass pass:only-local --out "$out/$name.apk" "$tmp/fixture.aligned.apk"
 "$bt/apksigner" verify --print-certs "$out/$name.apk" > "$out/$name.cert"
 printf '%s %s %s\n' "$sha" "$VERSION" "$CODE" > "$out/$name.source"
 )
done
cd "$out"; sha256sum baseline.apk candidate.apk > sha256.txt
test "$(grep 'Signer #1 certificate SHA-256 digest:' baseline.cert)" = "$(grep 'Signer #1 certificate SHA-256 digest:' candidate.cert)"
