Run with ANDROID_JAR set to the Android SDK platform jar, from the project root.

    python3 tests/space-hub/run.py

This runs the real catalog and hub on a JVM using in-memory Android and link substitutes. No peers, files or credentials are required.

SpaceOfflineCheck uses two real SpaceHub instances on the JVM and synthetic files
confined to the test process's temporary directory. The Android storage and
network classes are substitutes, not physical-device or relay results.
It checks opt-in direct transfer, exact SHA-256 after turning the source off,
authenticated resumption, no half-file visibility, quota and storage faults,
version/permission changes, trash, quarantine failures and group revocation.
