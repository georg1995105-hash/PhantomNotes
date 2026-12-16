# Owner recovery for a Notes cloud archive

This does not restore a Bucket.ru key, a device's writer key, the content
recovery key, the device approval list from an unverified source, or deleted
objects. It does not activate cloud sync or contact Bucket.ru. It works with
an unchanged owner fingerprint and the existing signed invitation format.

## Before losing the owner phone

1. On a safe phone/tablet, save the scoped cloud profile and pause cloud sync.
   For a genuinely **new, unused archive**, open **Доверенные устройства →
   Восстановление владельца → Подготовить комплект для нового архива**.
2. Save the displayed random recovery code and owner fingerprint separately
   (for example, in the owner's vault). Save the encrypted `.norkit` file to
   a separate trusted location via the Android file picker. Notes reads back
   and verifies the chosen file before enabling the owner signer on this phone.
   Notes does not send the file or code through group pairing, chat, clipboard,
   or a QR code. A user can deliberately copy the code from the secure window.
3. After the first invitation and each change to trusted devices, choose
   **Сохранить подписанный список**. Save the latest `.notesroster` file and
   keep its number and fingerprint in a separate trusted record. Keep the
   random content recovery key separately as already required. The kit is
   constant for the signer; the signed list/checkpoint is not.

## On a replacement device

1. Save a newly issued, scoped S3 credential and the existing content recovery
   key in a paused Notes profile (never reuse the old disclosed credential).
   This provides the same vault identifier and container name without granting
   the app permission to move data. Do not initialize a new owner for an
   existing vault.
2. Choose **Восстановить владельца** and open the `.norkit` plus the last
   `.notesroster`. Enter the recovery code, original owner fingerprint, and
   most recent roster number/fingerprint you recorded independently. If that
   independent last checkpoint is unavailable, the app cannot determine
   whether a signed on-disk list was rolled back. Do not guess or accept a list
   supplied only by the bucket. A trusted still-enrolled device/owner record
   must confirm it.
3. Notes verifies the encrypted file, exact vault/container scope, the
   original owner signature and key possession, the pinned roster and any
   greater local epoch/fingerprint. It imports the same P-256 signer into the
   app's AndroidKeyStore (non-exportable handle) and saves the verified list
   before granting signer access. Nothing is uploaded; the restored owner can
   sign separately scoped device invitations after this local step. S3 key
   expiry, revocation of a lost device and lost hardware keystore keys still
   require their separate provider/device procedures.

## Safety and verification

- Kit v1 contains one portable owner signing key as a signed scoped payload,
  sealed with AES-256-GCM under a domain-separated HKDF-SHA-256 key derived from
  32 bytes of independent randomness. Authentication never accepts a modified
  byte, a different bucket/vault or owner pin. The certificate is merely the
  required AndroidKeyStore import format, not a certificate trust operator.
- The first AndroidKeyStore-only owner whose key was never sealed cannot later
  be exported. A lost old non-exportable signing key cannot be re-created, and
  Notes does not silently replace such an owner, remove a restored signer,
  roll back an archived roster, or initialize epoch 1 over the restored list.
- A clean device cannot independently know that a valid signed snapshot is
  current. Its separately verified roster version and digest are a required
  trust root. Neither kit possession nor the content recovery key proves the
  latest membership. Keep the current checkpoint on a separate safe device.
- Android vendor support for private-key import can vary. A failed import
  never falls back to raw private-key storage or overwrites a different signer.
  The only portable private-key material outside the Keystore is the encrypted
  kit; process memory under a compromised OS is not protected by this design.
- `OwnerRecoveryTest` exercises exact pin after a clean restore, existing grant
  interoperability, certificate verification, roster rollback, wrong scope/code
  and every-byte tampering. `SpaceCloudAndroidTest` (no INTERNET permission)
  includes a native AndroidKeyStore import, key deletion, exact re-import,
  signature of a new invitation, and refusal to overwrite it. It does not cover
  real-device SAF providers, live S3, or secure TV enrollment. TV setup remains
  blocked rather than accepting long/shared secrets through the old QR scheme.
  The APK targets API 34 and accepts Android 9+ (API 28). Older releases
  required Android 11. On Android 9/10, shared storage requires an explicit
  read grant; no WRITE_EXTERNAL_STORAGE or remote deletion. Legacy modes
  fail closed if scoped storage does not allow full shared-volume access.
  A 28 AOSP test is not a physical X96/TV test or live cloud acceptance.
