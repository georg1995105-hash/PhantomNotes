# Private HF device enrollment (1.5.1)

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
   Verify the remote copy from a second device before relying on it.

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
* Private free storage is not a guarantee of lifetime service. This build
  independently enforces short-lived card activation (up to 24 h; writer
  inventory quote valid 30 min from measurement), and a **maximum of 30 days**
  for the active roster/credential proof. A fresh authorized card is
  required to continue, not a fresh APK. Expiry does not delete any data.
  No server is present to silently extend grants. A valid paused writer can
  resume the same proof with its original approval timestamp. Renewal uses
  verified own history and the exact durable ledger; no duplicate is assumed
  solely from file names, timestamps or sizes. Changed files can exhaust
  remaining capacity and stop the batch. No automatic deletion or cleanup.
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
