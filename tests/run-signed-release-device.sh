#!/usr/bin/env bash
# Called as one command by the Android emulator action; keep all gates even when one fails.
bash tests/configure-ci-emulator-input.sh || exit 1;
failed=0;
export ANDROID_JAR="$ANDROID_HOME/platforms/android-36/android.jar";
python3 tests/test_upgrade_android.py previous.apk "Notes-${VERSION}.apk" "$PREVIOUS_VERSION" "$PREVIOUS_CODE" "$VERSION" "$VERSION_CODE" || failed=1;
python3 -u tests/test_personal_html_android.py || failed=1;
bash tests/run-space-cloud-android.sh --lifecycle || failed=1;
bash tests/cloud-bucket/run-android-media.sh || failed=1;
if [ -f owner-baseline.apk ]; then
python3 tests/test_owner_signed_update.py owner-baseline.apk "Notes-${VERSION}.apk" "$OWNER_VERSION" "$OWNER_CODE" "$VERSION" "$VERSION_CODE" || failed=1;
elif [ "$PREVIOUS_CODE" -eq 85 ] && [ "$VERSION_CODE" -ge 86 ]; then
python3 tests/test_owner_signed_update.py previous.apk "Notes-${VERSION}.apk" "$PREVIOUS_VERSION" "$PREVIOUS_CODE" "$VERSION" "$VERSION_CODE" || failed=1;
fi;
exit "$failed"
