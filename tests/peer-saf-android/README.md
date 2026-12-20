# Paired original file SAF fixture

This test-only harness builds, signs and installs two disposable APKs with distinct Android UIDs. It uses the unchanged production PeerOriginalSave helper, its real ACTION_CREATE_DOCUMENT request and Android's scoped URI result grants, selecting a strictly bounded synthetic DocumentsProvider through a test-only button. The provider can access only its own four fixed private synthetic files. It cannot reach a user's Downloads or notes.

On one booted disposable emulator with supported acceleration and API 28 or 36, set NOTES_SAF_SYNTHETIC=1 and NOTES_SAF_API to the emulator's SDK, then run bash tests/peer-saf-android/run.sh. With no guard or with other devices, the script refuses. It refuses to overwrite an installed fixture package, verifies a receipt, then uninstalls only packages installed by this invocation. It does not publish binaries or artifacts.

Proof intended: exactly 1 MiB selected new-file copy, no output after cancellation or pre-write authority withdrawal, no mutation or deletion of an existing document, one real partial append reported without deletion, and an intentional complete external copy remains after the original authority is revoked. This controls the provider, so it does not prove stock DocumentsUI, a cloud provider, physical Android devices, APK signing/OTA compatibility, or protected notes.
