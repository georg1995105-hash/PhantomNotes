# Peer note snapshots (JVM)

Run from the repository root with a JDK on PATH and an Android SDK platform jar:

    ANDROID_JAR=/path/to/android.jar python3 tests/peer-note-snapshots/run.py

The test supplies synthetic replies for five distinct peers. It exercises the real
receiver, including equal note IDs, multi-page bodies, at-rest confidentiality,
consent, restart, withdrawal and group cleanup. Files are created in a temporary
directory. Android framework classes and transport are test stand-ins; the test
does not replace the two-UID Android acceptance test.
