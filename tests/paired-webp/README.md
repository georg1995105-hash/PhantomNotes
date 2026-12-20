# Static paired WebP admission (host JVM)

```sh
out=$(mktemp -d)
javac --release 8 -d "$out" src/pro/veor/notes/PairedWebp.java tests/paired-webp/PairedWebpCheck.java
java -cp "$out" pro.veor.notes.PairedWebpCheck
```

These synthetic pixels were generated and decoded locally with libwebp via
Pillow. The fixture checks static lossy VP8, lossless VP8L, and VP8X with raw
or compressed alpha, plus invalid framing, unsupported types and geometry.
This is strict container admission, not compressed pixel validation. Android
decoder output and on-device compatibility require a separate runtime test.
