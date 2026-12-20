# Peer note snapshots (JVM)

Run from the repository root with a JDK on PATH and an Android SDK platform jar:

    ANDROID_JAR=/path/to/android.jar python3 tests/peer-note-snapshots/run.py

The test supplies synthetic replies for five distinct peers. It exercises the real
receiver, including equal note IDs, multi-page bodies, at-rest confidentiality,
consent, restart, withdrawal and group cleanup. Files are created in a temporary
directory. Android framework classes and transport are test stand-ins; the test
does not replace the two-UID Android acceptance test.

To test a tap arriving just after the authorized cache changes its attachments
but before the list refreshes:

    ANDROID_JAR=/path/to/android.jar python3 tests/peer-note-snapshots/row_click.py

This runs the real guard and toggle methods against synthetic snapshots on the
JVM. It checks same-text/media-only updates and rejects stale media actions,
withdrawn access and mismatched note identity, title, body or revision. It does
not exercise Android accessibility or verify the actual tablet UI.
