# Private paired HTML renderer checkpoint

Compile the app sources and `PeerHtmlRendererCheck.java` against the Android SDK.
For a runtime check, build a **disposable** APK with this directory's minimal
manifest and run the instrumentation on an isolated emulator:

    adb shell am instrument -w pro.veor.notes.peerhtmlqa/pro.veor.notes.PeerHtmlRendererCheck

Do not install this fixture over PhantomNotes. It only renders a synthetic
self-contained document and has no network or file grants. It checks owner-local
inline JS, remote static layout/scroll/anchor, blocked WebView capabilities and
off-main revocation. A real product still needs explicitly negotiated access,
secure typed storage, revocation from the receiver, a hosting secure window and
on-pause/detach coverage. The prototype is not wired to actual notes.

Paired static mode is not full interactive HTML: JavaScript, form submission,
external styles/data and browser navigation are intentionally unavailable. Keep
the original owner-local HTML behavior unchanged.

## Combined pairing checkpoint

Run the existing `tests/run-notes-pair-acceptance.sh` (after compiling the
disposable fixture inputs) in one QA workflow for the exact combined commit:

- Android API 28: `NOTES_LAYOUT_PROFILE=phone`. Require WAV and both static
  documents in an ordinary note without PDF. Do not treat this as an Android TV
  device test.
- Android API 36: `NOTES_LAYOUT_PROFILE=both`. Require compact and tablet
  receipts and a single existing consent action, v8 denial and v9 grant, exact
  HTML/XHTML bytes, offline WebView visual state, unchanged PDF/WAV,
  and erasure of an open HTML preview on HTML-only revoke.
- Run the host mixed-capability fixture in `tests/space-hub/run.py`:
  SDK 28 receiver must read v9 WAV/HTML flags but not PDF. Two emulators
  tested separately do not prove a direct cross-version device pairing.
  A real mixed pair is a distinct follow-up if it is required for release.

Use synthetic notes and temporary signing only, with no uploaded images or
APK. This checkpoint does not sign a release or change OTA.
