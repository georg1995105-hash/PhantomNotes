#!/usr/bin/env bash
# Build time only: neither documents nor OCR data leave the device while recognising.
set -euo pipefail
mkdir -p vendor build/ocr/assets/tessdata
fetch() {
  local url="$1" digest="$2" dest="vendor/${1##*/}" tmp
  if ! echo "$digest  $dest" | sha256sum --check --status 2>/dev/null; then
    tmp=$(mktemp "$dest.XXXXXX")
    if ! curl --proto '=https' --proto-redir '=https' -fsSL --retry 3 --connect-timeout 10 --max-time 120 "$url" -o "$tmp" ||
        ! echo "$digest  $tmp" | sha256sum --check --status; then
      rm -f "$tmp"
      echo "No verified download for $dest" >&2
      exit 1
    fi
    mv -f "$tmp" "$dest"
  fi
}
fetch https://jitpack.io/cz/adaptech/tesseract4android/tesseract4android/4.9.0/tesseract4android-4.9.0.aar bce5d6413a1a5ae3d7240033fbbc851ba3217d0a08d9769400e17a077f42cb2a
fetch https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/4.1.0/rus.traineddata e16e5e036cce1d9ec2b00063cf8b54472625b9e14d893a169e2b0dedeb4df225
fetch https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/4.1.0/eng.traineddata 7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2
cp vendor/{rus,eng}.traineddata build/ocr/assets/tessdata/
aar=vendor/tesseract4android-4.9.0.aar
unzip -p "$aar" classes.jar > build/tesseract.jar
for abi in arm64-v8a armeabi-v7a x86_64 x86; do
  mkdir -p "build/ocr/lib/$abi"
  for name in libjpeg libleptonica libpngx libtesseract; do
    dest="build/ocr/lib/$abi/$name.so"
    unzip -p "$aar" "jni/$abi/$name.so" > "$dest"
    test -s "$dest"
    if [[ "$abi" == arm64-v8a || "$abi" == x86_64 ]]; then
      # Check every 64-bit LOAD segment, not just APK entry alignment.
      readelf -Wl "$dest" | awk '/^  LOAD / {n++; if ($NF !~ /^(0x4000|0x8000|0x10000|0x20000|0x200000)$/) bad=1} END{exit (!n || bad)}'
    fi
  done
done
