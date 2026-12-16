# Private HF device enrollment (1.5.2)

The signed APK contains an **admission public key**, not an account, access
key, recovery seed, private issuer, permission to read a bucket, or permission
to upload a device's files. It cannot safely link an unknown installation on
its own. No OTA or publication is implied by a local build.

## Device entry point

1. Install over the existing signed app. Never clear the app or uninstall to
   solve a signature mismatch. Open **Пространство → Мои устройства и папки →
   Облако → Создать паспорт → Скопировать**. The public request starts with
   NOTES-PASSPORT-1:. Verify the short fingerprint on the actual device.
   A TV can display the public QR and does not have to type an account key.
2. On the trusted owner's side, make a **different** single-bucket credential
   for each installation, independently verify its scope and role, and issue
   only that device's encrypted response. Never use a master credential.
3. On the requesting device choose **Принять карточку**. Paste the sealed
   response, read its QR if it fits, or open the small, encrypted card file
   (useful for TV and long rosters). The optional picker is only for the
   pairing envelope, never for selecting folders or deciding what to sync.
4. Approve on the device. Writers need Android 11+, a touch device, permission
   for shared storage, valid demand/capacity checks, and explicit consent.
   Android 9/10, TV and no-touch devices are cloud viewers only. The previous
   LAN group remains saved, but its persistent service is paused during cloud
   mode. Restoring LAN is a separate action that pauses cloud work.
5. The read-only check must pass online before first activation. Writers
   default to an unmetered network. JobScheduler is best effort, not a
   24/7 service or real-time guarantee. On a pause or outage keep originals.
   Verify the remote copy from a second device before relying on it. Healthy
   automatic continuations are eligible after 15 seconds; actual failures
   retain the 60-second initial retry and exponential JobScheduler backoff.
   The writer processes at most eight sequential packs (up to 8 MiB each)
   per file and phase in one batch, yielding earlier under the existing
   deadline. This is not a guaranteed start time or transfer rate.

## Manual synchronization

On a paired installation, the **Автосинхронизация** switch on the cloud
screen controls automatic activity. Off cancels Android jobs and implicit
refresh on opening Space. It does not disconnect the profile or its keys,
change signed write approval, delete anything, or prevent opening an
already listed cloud file on demand. **Синхронизировать сейчас** refreshes
the catalogue and processes authorized copies while the cloud screen
remains visible, in bounded batches (up to 20 minutes per gesture).
Leaving the screen cancels that manual lease; no restart, retry or
continuation is persisted. Reopen the screen and press the button to
resume later. Network, budget and permission gates still apply. The mode
persists across updates and replacing the card on that installation.

## Screenshots

The device list, cloud status, public device passport and its QR, and setup
instructions can be captured. Never render a sealed response, recovery secret
or access key in these windows. The separate LAN invitation QR is a credential,
not a public passport. Its window, the scanner, recovery screens and protected
notes retain their screenshot restrictions.

## Trust, lifetime, limits

* Android Keystore stores a persistent EC signing key, a one-use RSA-OAEP
  recipient and an independent AES key for local storage. The passport is
  signed by the EC key. The issuer signs an AES-GCM envelope sealed to this
  installation's RSA public key. An inner owner-signed roster, namespace,
  credential, role and quota evidence are checked against the local device.
  Only ciphertext or public information goes through the QR/clipboard/file
  path. A consumed recipient is deleted before activation; interrupted imports
  may require a new passport. Neither the APK nor ordinary app backup contains
  the owner or admission private key. The private owner kit must be backed up
  separately in owner-controlled encrypted storage before real use.
* Opening a credential is not upload consent. No authenticated write is
  accepted under the previously failed storage provider. HF client writes use
  immutable ciphertext hashes, signed If-None-Match: *, verified readback,
  and a durable per-writer ledger. Credentials to the provider are **not**
  equivalent to provider-enforced WORM; an independent backup remains
  necessary. External deletions, revocation and loss of credentials may
  affect recovery. Changes to owner membership require a higher signed epoch,
  redistribution and revocation of any outdated provider credentials.
* Free storage and provider availability are not guaranteed. V1 cards and
  profiles keep their original limits: card ≤24 h, initial writer consent
  within 30 min of inventory, active credential/roster ≤30 days. Updating
  the APK never upgrades a V1 authority. Existing, unconsumed public
  requests from 1.5.0/1.5.1 still work with newly issued cards on 1.5.2.
* The opt-in V2 owner grant and issuer proof must **both** specify managed
  access. Only the encrypted outer card and passport formats are unchanged.
  Redeem the card and approve initial writes within 30 min of the inventory;
  installation is single-use, not a recurring pass. The signed membership
  persists across jobs and APK updates. An approved writer may resume that
  same permission; an expired quote cannot mint a new one. The installed
  profile keeps any actual credential deadline and requires live HF access.
  Changing the allocation, proof or roster cannot silently reuse approval.
  Reinstallation, key loss, disconnect, explicit revocation, actual provider
  expiry, or a missed initial window may require fresh provisioning.
* The issuer verifies **initial** role, inventory and write isolation, not
  perpetual future provider behaviour. Live checks use a TLS-authenticated
  signed LIST for each writer on fresh/staged projections or a bounded
  single-prefix LIST before a cached projection may be reused. File opening
  fetches the authenticated descriptor. Writes still require explicit user
  consent, a complete scan, the ledger and a conditional PUT; permission
  failure is not a successful sync. A device cannot erase previously
  downloaded data or prove provider-side revocation while offline.
* The signed total is limited to 80 GiB, split across the active writers.
  Bounds include up to 16 participants, 50,000 cloud rows and 64 GiB per
  file. The on-device scan excludes protected/hidden paths, exclusions,
  private app data and unsupported objects. An incomplete scan is not a
  successful all-files backup. Only confirmed, published files remain
  available remotely after their source powers off. Reads are on demand.
* Verify on disposable data before enabling broad uploads. A live provider
  protocol test, a JVM synthetic store, Android instrumentation and a physical
  phone are different evidence. Neither a passed JVM test nor an APK build
  establishes that a particular person's devices are already connected.

## Owner-side provisioning and rotation

In the protected offline input to ProvisionCard, V1 is still the default.
Set `enrollment=provider-managed` explicitly to request V2. Always pass the
real fixed `accessExpiresUtcMillis` when one exists. Only if the scoped
credential genuinely has no fixed deadline use the literal
`accessExpiresUtcMillis=provider-managed`. Zero on the signed V2 wire denotes
the absence of a local scheduled cutoff, never a provider promise. Use
separate revocable backing tokens, not two derived keys sharing an account
token. The offline issuer cannot independently inspect HF permissions or
validate an operator's inventory assertion.

Issue the initial pair against one paused, measured private bucket, with the
same signed roster and budget. V2 conservatively reserves **all** existing
retained bytes in addition to the sum of the signed allocations, both at
issuance and validation. That initial snapshot is not added again each sync.
The 80 GiB application ceiling is not an account-wide or fee guarantee.

Before changing writers, devices or shares, pause all writers, revoke old
credentials at HF and verify access denial for each old role (including
write denial using disposable probes only). A higher epoch protects a
device that has actually learned it; it does not remotely revoke other
installations. Re-measure retained storage and reconcile outstanding
reservations, including removed devices and ambiguous writes. Never reuse
reserved capacity on the assumption that an object disappeared. Only then
issue replacement device-bound cards with a higher signed epoch; reduce
new allocations if needed. No automatic pruning, deletion or shared keys.

## Engineering entry points

* `bash tests/cloud-bucket/run.sh`: ephemeral issuer with 2 writers and a
  viewer, signed grants, independent metadata projections, exact on-demand
  payload and negative admissions on a synthetic store; no external traffic.
* `tests/run-space-cloud-android.sh`: separate package, disposable signature,
  no INTERNET; replaces only the verification public key in the fixture copy.
* `tools/ProvisionCard.java`: trusted offline owner-side issuer, **not** bundled
  in the APK. Feed scoped credentials through a protected pipe, never argv,
  URLs, logs or chat. Do not issue without independently measured inventory,
  role evidence, private access, and confirmation of device ownership.
* `HfPrivateSmoke`: deliberate isolated staging test only, never on a personal
  bucket. Its optional egress adapter exists in JVM test sources only, not in
  the app. It creates a 128-byte synthetic object; it never deletes objects.
