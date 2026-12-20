#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
classes="$(mktemp -d)"
trap 'rm -rf "$classes"' EXIT
javac -encoding UTF-8 -d "$classes" \
    src/pro/veor/notes/PeerInertFile.java tests/peer-inert-file/PeerInertFileCheck.java
java -cp "$classes" pro.veor.notes.PeerInertFileCheck
sql="$(java -cp "$classes" pro.veor.notes.PeerInertFileCheck sql)"
python3 - "$sql" <<'PY'
import sqlite3
import sys
db=sqlite3.connect(":memory:")
for mime, expected in {
    "IMAGE/JPEG":False," image/png ":False,"\timage/webp\r":False,"application/PDF; bogus":False,
    "audio/wav":False,"audio/x-wav":False,"audio/wave":False,"audio/vnd.wave":False,"audio/mpeg":False,
    "audio/mp3":False,"audio/x-mp3":False,"text/HTML ; charset=bogus":False,"application/xhtml+xml":False,
    "audio/*":False,"text / html":False,"":False,"a/b/c":False,"application/Kml":False,
    "a/b\0tail":False,"application/octet-stream":True,"text/plain; charset=UTF-8":True,
    "application/x.test+mock":True,"a-b/c-d":True,"application/vnd.android.package-archive":True,
    "video/mp4":True,"text/csv":True,None:False,
}.items():
    row=db.execute("SELECT CASE WHEN "+sys.argv[1]+" THEN 1 ELSE 0 END FROM (SELECT ? AS mime) a",(mime,)).fetchone()
    assert bool(row[0])==expected,(mime,row,expected)
print("PeerInertFile SQLite MIME predicate PASS")
PY
