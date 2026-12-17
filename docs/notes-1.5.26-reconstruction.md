# Notes 1.5.26 source history
The 1.5.25 release tag promotes an independently signed APK and does not contain its exact application sources. This source release is based on the maintained local-only source, with the intervening installer, HTML, categories, file handling, and remembered device behavior reconstructed against the two official signed binaries. It is not a claim that the 1.5.25 source archive was recovered.

The new device screen replaces the previous settings layout. Manual downloads replace the offline auto-copy modes without removing completed copies or changing the pairing identity. Authenticated local QR pairing and Android read permission gate automatic catalogue visibility; this change does not grant remote deletion. The limit covers charged encrypted offline storage, including incomplete files, and preserves a free-space reserve. Cloud production entrypoints remain disabled.

The normal release workflow authenticates the previous stable APK, builds the checked-in source, checks package and signing identity, and tests an in-place Android upgrade before replacing Latest.
