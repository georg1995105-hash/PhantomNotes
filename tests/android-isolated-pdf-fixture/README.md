# Isolated Android PDF synthetic verifier
Private non-product prototype. It does not import, read, export, sync, or
publish real notes. The fixture generates a small marked PDF in memory.
This isolated QA APK requires API 30 because public `Os.fcntlInt(F_GETFL)` starts there.
This does not change the main application's minimum version.
No OS permissions, provider, URI grants, JavaScript, network, or external
Intent viewers are declared or used. The Android service is non-exported
and `isolatedProcess=true`; it checks its isolated UID and lack of
permissions and that it cannot open an owner-only synthetic file.

The parent authorizes a single read-only seekable proxy backed by the local
bounded lease. Only its descriptor, size, requested page, and test ticket
cross to the service. Original PDF bytes are never sent as a Binder byte
array or written to a plaintext temporary file. The child verifies descriptor
mode and size, caps the input to 4 MiB, page count to 64 and raster edge to
1440 pixels. It returns pixels via a separately allocated SharedMemory handle
which has been reduced to read-only after removing its write mapping. The
parent verifies UID, ticket, shape, page count and memory before copying.

A revoked scope rejects reads and publication; close wipes the private lease.
Its authorization supplier must be nonblocking cached state, never synchronous I/O.
The synthetic harness revokes in the first actual descriptor read. It also kills only
the disposable isolated process deliberately, verifies its armed reply and binder DeathRecipient, then renders
on a fresh connection. A parent timeout, disconnect, failed frame or bad
layout yields no result. The child's bound watchdog can terminate a long
native operation only in its own isolated process. Product UI would also
need to remove already presented rasters on group/access/lifecycle changes,
and never reuse the synthetic crash opcode or canary.

This is not an authoritative PDF file-type verifier. Header and EOF checks
are admission limits; malformed, password-protected and unsupported files
can fail in the standard PdfRenderer parser. App integration, user approval
for ordinary PDF sync, PDF text selection/search, wider attachment types,
and Android runtime receipts are separate from this source and JVM test.
