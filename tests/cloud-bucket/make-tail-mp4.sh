#!/usr/bin/env bash
# Generate a large, seekable, reproducible-shape MP4 using only synthetic pixels.
set -euo pipefail
out="${1:?output path required}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
base="$tmp/clip.mp4"
ffmpeg -hide_banner -loglevel error -nostdin -y -f lavfi -i testsrc2=s=960x540:r=24 \
  -t 25 -an -c:v libx264 -preset ultrafast -crf 15 -g 24 -threads 2 "$base"
size=$(stat -c '%s' "$base")
test "$size" -ge 1048576 && test "$size" -le 33554432
repeats=$(( (70*1048576 + size - 1) / size - 1 ))
# Remux without faststart; moov must be read from the far end of the actual MP4.
ffmpeg -hide_banner -loglevel error -nostdin -y -stream_loop "$repeats" -i "$base" -map 0:v:0 -c copy "$out"
python3 - "$out" <<'PY'
import os
import struct
import sys
n=os.path.getsize(sys.argv[1])
assert 64*1024**2 <= n < 120*1024**2, n
with open(sys.argv[1], "rb") as f:
    boxes={}
    off=0
    while off < n:
        f.seek(off)
        size, tag=struct.unpack(">I4s",f.read(8))
        if size == 1: size=struct.unpack(">Q",f.read(8))[0]
        if size == 0: size=n-off
        assert size >= 8 and off+size <= n
        boxes[tag]=off
        off+=size
    assert b"mdat" in boxes and b"moov" in boxes
    assert boxes[b"mdat"]<boxes[b"moov"] and boxes[b"moov"]>n-1024**2, boxes
    print(f"Synthetic tail-index MP4: {n} bytes, moov offset {boxes[b'moov']}")
PY
