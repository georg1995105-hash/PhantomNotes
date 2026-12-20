# Android platform mTLS fixture (disposable, private scratch)

The existing `SpacePairChannel` verifies both holders of a one-time QR
secret, but its output is only a group code. It does not enroll either
persistent certificate or prove individual ownership of two device keys.
This fixture does not modify that handshake, add pairing screens, imply
safe enrollment from a group, or design a replacement protocol.

The standalone package uses a normal INTERNET permission for loopback only.
It generates four ephemeral app-scoped Android Keystore EC handles, which
remain opaque, and removes exactly those test aliases. No credential,
attestation, application data, or encoded private key is requested. The
test key manager only selects one opaque identity for a role; Android's
TrustManagerFactory still verifies the exact preapproved leaf. Both sides
also require the approved certificate and protocol after authentication and
before the synthetic roundtrip. There is no permissive trust strategy.

The fixture checks approved A/B, a non-enrolled C client, C posing as
server at the same endpoint, and B removal/re-enrollment. API 28 runs TLS
1.2; API 29+ additionally runs TLS 1.3. Trust rotation creates a new context;
production must retire old channels/session state as well. This technique
tests encryption after trusted enrollment, not the enrollment itself.

Offline build: `JDK=... ANDROID_JAR=... ANDROID_TOOLS=... bash build-disposable.sh`.
The APK is built with a temporary local fixture signer; do not share, install
on the user's device, or treat it as a product release.

On an explicitly selected clean API 28 or 36 QA emulator/device only:

1. Verify the fixture package is not already installed.
2. Install only the disposable APK on that verified QA target.
3. Run `adb -s QA_SERIAL shell am instrument -w pro.veor.notes.mtlsfixtureqa/pro.veor.notes.prototype.AndroidMutualTlsFixture`.
4. Require the exact PASS plus the matching `device_api` and TLS statuses.
5. Uninstall only the disposable fixture package from that QA target.

The local build does not execute Android or test hardware-backed auth. A
failed device run is not permission to fall back to a software identity,
turn off peer validation, or repurpose legacy group QR for protected notes.
