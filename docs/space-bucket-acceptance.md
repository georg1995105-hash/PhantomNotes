# Notes Space: Bucket.ru release gates

The branch is not a production cloud activation. Source and recipient data stay private;
no live endpoint, private bucket, existing credentials, or customer data were used.
The existing LAN and per-device opt-in offline mirror remain separate. The application
keeps provider admission disabled; saving settings alone cannot enable cloud traffic.

| Review | Implemented and confirmed on local synthetic inputs | Remaining before activation |
| --- | --- | --- |
| 1 — Protect stored objects | Opaque addressed encrypted objects; no cloud DELETE; exact same-object retry; SIGv4 TLS hostname and range checks; model proves no-delete is not write-once and conditions can be ignored. | Real isolated two-key provider test: changed PUT at same name, If-None-Match: *, stale If-Match, two writers, provider guarantees/config for preserving versions and recovery. No tested Bucket account. Never use an exposed key. |
| 2 — Signed catalog | Per-writer independent signed versions and bounded encrypted pages. Exact packed receipt before publication. Interrupted/lost root result reconciles exact key; completed rows survive process recreation. Same name/size/date tested with a different digest; two authors preserved. 50k/16m scan caps and unavailable paths prevent claiming a full scan. Absence does not publish a deletion. | Large-library timing/recovery, retained-version compaction before 2048 roots/source or 50k feed; metadata-only incremental refresh for tens of thousands of files. No claim previously unseen stale-LIST detection unless an owner witness is available. |
| 3 — Native source-off path | Synthetic SpaceHub receives cloud-only rows without previous peer/cache, no fake online or remote-delete authority, exact media stream with bounded page cache, explicit SAF save verifies whole SHA prior to writing, existing APK/APKS stages verify whole SHA and require Android installer. | Device acceptance of fresh viewer with actual photo/PDF/share/save/APK/APKS and permission/app-lock/SD scenarios; Android fixtures must run in hosted KVM. Thumbnails currently decode on demand through the same range route, no independent tiny cloud thumbnails. |
| 4 — Range and fallback | S3 exact HTTP 206 and Content-Range; 200 denied, AEAD each 1 MiB block with position/content binding; read-amplification reduced to one GET per aligned cache miss. An explicitly opened archived version may attempt direct bytes only when they match its signed block SHA; 1.5 s bound and sticky cloud after one failed/slow read. | Current ordinary direct UI viewer is not automatically rebound to an unproven cloud revision. A compatible source-side attestation would enable seamless failover there. Real provider first-frame/seek latency, actual byte metering, cancellation, and hardware playback not yet measured. |
| 5 — Persistent jobs | AES-GCM outbox contains resumable SHA state/pack receipts/staged root only; no entire additional original. JCA differential over 4097 short sizes and 71 MiB restart; terminal holds/retry bounds, explicit resume, opt-in and assigned Android socket+DNS route. No new resident service. | Hosted job lifecycle and media fixtures plus actual share/licence screens, reboot, Doze, and Android versions/OEMs. Full local audit still reads files for exact SHA (no retransmission on full equality); amortize scans for large libraries before defaults. |
| 6 — Cost limit | Signed independent shares whose sum is capped; two 800 MiB requests under 1 GiB denied, 64 KiB minimum and durable pre-PUT reserve; owner quote from tariff helper; ambiguous/abandoned objects remain budgeted. | Actual provider usage and egress reporting, treatment of retained versions and orphan cleanup without deleting shared/live blocks. App caps only its own reserved writes, not provider spend; no full-account charge promise. Intentionally unsupported multipart. |
| 7 — Restore/revocation | Distinct owner pin + per-device EC signer, scoped hardware-protected local credentials, witnessed cold baseline, signed epoch transitions survive reboot. Explicit 24h invitation acceptance vs 30d roster validity; user version and group changes invalidate readers/late snapshots. | Renewable roster authority without manual re-enrollment, independent provider credential revocation on a second real account, recovery of the owner's signing authority, verification that a revoked holder cannot access future versions, and scoped no-secret-typing TV enrollment. Old content cannot be cryptographically recalled from someone who already downloaded it. |
| 8 — Acceptance | Host SHA/authority/corruption/late reply tests and existing SpaceHub/direct/offline regressions. API36 compile. Separate no-INTERNET Android fixture builds actual resumed writer then opens a tail-indexed MP4 with native MediaExtractor and a read-byte limit. | Hosted Android instrument runs and actual clean device B, then source-off/hung A, photo/PDF, export/installer, damaged block/network changes/reboot/over quota, working OTA upgrade and physical devices. No provider activity or stable publication. |

## Running the local checks

```sh
bash tests/cloud-bucket/run.sh           # JVM; only loopback TLS and synthetic bytes
python3 tests/space-hub/run.py          # set ANDROID_JAR; host mocks, actual Hub code
bash tests/run-space-cloud-android.sh   # isolated synthetic package; requires Android SDK/emulator
bash tests/cloud-bucket/run-android-media.sh
```

Never use a released APK as a test control here. For any later real test require
explicit owner access, an independently isolated empty test container, newly issued
restricted keys, and no customer or personal data. Afterward verify that the
capability is safe before turning on a stable build. Unknown or ignored conditions
are not evidence of provider immutability.

Bucket.ru documents [protected write](https://bucket.ru/docs) as write access
without delete, and its [object documentation](https://bucket.ru/docs/objects)
warns that a same-name upload can replace the previous copy without recovery.
The container creation form only exposes name and public/private access.
Do not treat a new private container or a restricted key by itself as
overwrite protection. A real provider proof must cover an unconditional
replacement request as well as conditional requests: a cooperative app using
conditional PUT would not constrain another holder of the same write grant.
If the provider cannot prevent replacement or retain an independently
recoverable protected version, do not enable direct device writes.

An isolated live pilot did reject sequential overwrites by protected writers
and return the original bytes. It accepted two concurrent writes of different
bytes to the same new object, however, both with and without a conditional
create header. Both requests reported success, only one body remained, and
versioning was not enabled. Direct device writes stay disabled. This finding
does not invalidate the repeat/authentication checks for content-addressed
objects on a provider with an actual atomic create or independent recovery.

## Positive preflight and independent reader projection

A console checkbox, a successful GET, or a previous role label does not grant writes.
An approved distribution would pin a separate deployment issuer, after the provider's
restricted role, overwrite/version preservation and inventory semantics have been
verified. Its signed report binds the private bucket, archive, roster and exact S3
access identifier by hash, and distinguishes reader and protected writer. It carries a
verified storage measurement; consent requires a fresh measurement, complete local
census, finite signed shares, and an exact local reservation balance. The unapproved
build contains no issuer, and the production gate remains off. Test issuers are
ephemeral and never shipped as pins. Creating an enrolled profile, importing a
report (once enabled), and consenting to upload remain distinct steps.

The report's retained billable bytes are not the logical size of current catalog
files. The projected added billable ceiling includes encrypted blocks, descriptors,
minimum object charges and conservatively budgeted pages; no forecast is a bill.
A writer can explicitly use its device only for viewing, without a write budget.
An active writer also refreshes the same signed public-to-that-vault projection as a
viewer, independently of write progress. Archived playback first attempts LAN or a
verified existing device copy if available and proves the archived block hash;
it never adds a WAN relay hop or guesses a revision from metadata. When ordinary
direct playback cannot prove equivalence, the user can explicitly open the archived
version rather than silently mixing them.

A later deployment still needs real provider checks and a supported evidence issuer.
The short signed inventory freshness applies to committing initial write consent;
the durable reservation ledger and scope/credential expiry separately govern queued
work. No new settings, files, users, keys or charges were created at the provider.
