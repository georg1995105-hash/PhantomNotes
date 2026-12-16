> Legacy Bucket.ru design notes, not the current HF onboarding. See [private device cards](hf-private-card.md).

# Cloud settings and bounded Android work

Android glue only, not a released Bucket.ru integration. It requires the separately
reviewed SpaceCloudRuntime.Backend and an authenticated archive roster. A process
without that backend fails closed. Common LAN discovery, SpaceService, file
permissions and existing local copies are separate and unchanged.

## 5 · Queue lifecycle and visible progress

- There is no cloud foreground service, permanent socket, or idle cloud listener.
  Standard persisted jobs are constrained by Android to allowed network, battery
  and storage; periodic is 15 minutes minimum, not a guarantee of prompt upload.
  The explicit action **Синхронизировать сейчас / Повторить сейчас** also uses a
  bounded worker and honors the selected network policy. A batch has a 90-second
  client deadline or stops at local key expiry, whichever is earlier. Android can delay or interrupt earlier. The backend owns the
  actual durable block/manifest checkpoint and must continue it after restart.
- Jobs bind to the Android-selected route (manual work uses a selected active
  route). The backend must use that route's socket factory and DNS; never bind
  the whole process or silently retry on another route. Cancel/watch closes
  in-flight requests on pause, deadline, onStopJob, or loss of the admitted
  network. The passive route monitor exists only for a running batch; stale
  callbacks cannot finish/remove a replacement job. Progress records verified completions separately
  from transferred bytes. If the process died, the UI does not claim it is
  still syncing.
- Temporary errors have at most four consecutive attempts before an explicit
  retry, with Android exponential backoff; successful work resets that count.
  Android stopping a worker or withdrawing its route preserves rather than
  consuming that retry budget. A client-side deadline still counts as a failed
  attempt if the grant is active.
  Access/roster faults, full storage, exceeded quota and expired grants terminate
  scheduled work instead of replaying writes. Local/previously saved data is
  not changed. After **Force Stop** reopen Notes to allow its scheduler to recover.
  Do not advertise a deadline for sync or unconditional background execution.
- Reference: [Android JobScheduler](https://developer.android.com/reference/android/app/job/JobScheduler)
  and [network constraints and persisted jobs](https://developer.android.com/reference/android/app/job/JobInfo.Builder).

## 6 · Upload consent and estimated costs

- A saved key is paused. **Проверить подключение** is an explicit read-only
  verification/estimate; it must never PUT. Upload requires exact metadata,
  authorized writer roster, explicit user activation, confirmed applicable tariff
  and balance, bounded byte capacity, and confirmation that no disclosed key still
  has access to that container. Android cannot independently prove this last
  statement from S3. Do not consent on behalf of the owner.
- Each writer also needs a non-overlapping signed allocation in the backend; the
  app's locally entered limit is not a distributed atomic reservation. If the
  provider capability test, trusted roster or assigned quota is unknown, fail
  closed. No client pretends to cap the vendor bill, clean staged server objects
  or delete older versions. Storage and an example egress cost are estimates
  using rates from the separate public BucketCost calculation, not account data.

## 7 · Credentials, expiry, rotation, TV

- Endpoint/region are fixed to the reviewed Bucket.ru origin. A separate limited
  credential per device with expiry is entered into a FLAG_SECURE settings
  screen, with no passwords in saved View state/autofill, Intents, logs, QR or
  backup. A random-IV AES-GCM envelope under Android Keystore is stored in
  no-backup app storage. The binary envelope binds to the device's credential
  profile ID; pending work is checked separately against the activation epoch.
- Access key rotation is separate from the 256-bit archive recovery seed. Enter
  the same recovery seed and newly scoped credential to retain the archive ID.
  Revoke an individual credential in Bucket.ru; removing an app profile only
  removes local credentials/jobs. It never deletes originals or S3 objects.
  Once an authorized device has copied data, future revocation cannot recall
  that copy. End-to-end restore needs the backend's authenticated roster as well.
- TV enrollment is **blocked**, not a demand to type secrets with the remote:
  the existing LAN QR pairs a local group but cannot establish a cloud reader
  grant or owner roster pin. Future enrollment must provision a separate
  reader-only scoped grant to a physically verified device over a new,
  authenticated, short-lived protected channel. Do not relay the writer's
  credential or include the archive recovery seed in the LAN QR.

## Tests and limits

- Host SpaceCloudRuntimeTest verifies scope, key-independent vault identity,
  wipe, invalidation and cancellation, and no default backend.
- tests/run-space-cloud-android.sh builds an isolated emulator-only app ID
  signed with a disposable key and **without INTERNET permission**. The fixture
  exercises actual Keystore/no-backup envelope, admission, synthetic progress,
  retry cap, persisted JobScheduler constraints, pause and stale generation,
  secure settings UI and local disconnect. It cannot change the real Notes app
  or connect to Bucket.ru. On a booted disposable emulator (such as the hosted
  KVM runner), add `--lifecycle` to also exercise actual scheduler IPC:

  ```sh
  ANDROID_JAR="$ANDROID_HOME/platforms/android-36/android.jar" \
    bash tests/run-space-cloud-android.sh --lifecycle
  ```

  The flag runs both independent checks. The lifecycle check uses an in-process
  fake backend and Android's own job timeout command: real job dispatch, transport
  cancellation observed on the Android main thread, first worker release, then a
  second real job execution with verified progress. The platform-specific shell
  message is a diagnostic only, never the pass/fail condition. The scheduler needs an Android-validated
  route; the fixture neither changes Wi-Fi/network settings nor connects to any
  endpoint. A missing route is a test infrastructure failure, not a pass or
  skip. This non-network fake proves scheduler behavior, not network throughput.
  The runner pins a verified emulator serial, removes only its disposable test
  APK, and preserves separate logs under `android-proof/cloud-fixture` (or
  `NOTES_CLOUD_ANDROID_PROOF_DIR`). It does not reboot the AVD or change the
  independent MediaExtractor fixture. Neither mode proves reboot/force-stop
  recovery, real background throughput, Bucket.ru permissions or revoke,
  TV onboarding, or end-to-end cloud playback.
