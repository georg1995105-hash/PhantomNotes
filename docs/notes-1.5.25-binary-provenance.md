# Provenance of the audited Notes 1.5.25 APK

This document and the dedicated manual workflow describe a **binary-only promotion**.
The app source tree for this particular APK is unavailable. The release tag records
the audit workflow, not the exact app sources of the APK. No checkout at this tag
is represented as a reproducible build of the released binary.

The accepted binary is the original previously delivered signed Notes APK:
Android package `pro.veor.notes`, version `1.5.25`, versionCode `69`,
17,426,437 bytes, SHA-256
`0baf35027d0dcea2559616ea15efd626c69656db648bcb23f00dfc83484b678f`.
The original Notes signing certificate must match. Nothing is re-signed.

Use the unpublished **v1.5.25** GitHub draft with exactly `Notes.apk` and
`Notes.apk.sha256`. Provide the visible draft slug (`untagged-…`) to the manual audit workflow on
`main`. `publish=false` validates without promotion. `publish=true` first completes
the same audit, including compiled manifest restrictions and an in-place signed
upgrade on a disposable Android 36 emulator. Only then does a separate job
re-read and promote the same draft and verify the actual public Latest download.

The ordinary source-build release workflow is unchanged. For future releases,
restore the correct app sources and advance both app version and Android versionCode.
