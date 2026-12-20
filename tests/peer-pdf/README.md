# Isolated PDF preview checkpoint

The six `Pdf*` / `PeerPdfPreview` application components and the non-exported
isolated service in the manifest do not yet enable remote PDFs in Notes. The
existing photo/voice approval grants no PDF transfer or retention. Existing
local PDF opening and Android minSdk 28 are unchanged. The new reader refuses
API <30; no fallback to another parser or external URI.

Before wiring the view into a paired note, authenticate an explicit PDF scope,
publish its current group/peer/note revision/attachment before granting access,
and invoke view close on revoke, revision/identity change, Activity pause or
card collapse. Use the existing pairing consent UI and encrypted, bounded
attachment storage. Pass only a newly decrypted owned buffer, never a path,
content URI, shared buffer or note database. Once handed off the buffer is
cleared even if binding/validation fails. Platform rendering is capped at
4 MiB input, 64 pages, 1440 pixels per side, one active request and one queued.
The raster buffer is allocated by the application before handoff; the isolated
process returns only a fixed-size Binder receipt, not a file descriptor.
It is intentionally not an exporter and does not preserve copies outside
the app. A revocation does not claim to erase an earlier screenshot.

`bash tests/peer-pdf/check-local.sh` (with the cached JDK/Android SDK paths)
compiles the fixture and runs the host test without signing or publishing.
`PdfPreviewLifecycleCheck.java` is a host fixture on the real lease/frame
ownership classes. `PdfPreviewAndroidCheck` is for the disposable manifest
here, with the six exact product source files and the two fixture Java files.
Run it only on an isolated Android 30+ test system. It contains only one
generated PDF, no permissions, Notes user data or production signing.
