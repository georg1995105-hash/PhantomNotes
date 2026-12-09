"""Release identities for Notes CI; no network access or signing secrets."""
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "pro.veor.notes"
ANDROID = "{http://schemas.android.com/apk/res/android}"
VERSION_RE = r"(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)"
def identity(package, version, code):
    if package != PACKAGE or not isinstance(version, str) or not re.fullmatch(VERSION_RE, version):
        raise ValueError("Invalid Notes package/version")
    if not isinstance(code, str) or not re.fullmatch(r"[1-9]\d*", code) or int(code) > 2100000000:
        raise ValueError("Invalid Notes versionCode")
    return version, int(code)
def manifest(path):
    root = ET.parse(path).getroot()
    return identity(root.get("package"), root.get(ANDROID+"versionName"), root.get(ANDROID+"versionCode"))
def badging(text):
    m = re.search(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", text, re.M)
    if not m:
        raise ValueError("Missing APK identity")
    if re.search(r"^application-debuggable\s*$", text, re.M):
        raise ValueError("Debuggable APK")
    return identity(m[1], m[3], m[2])
def stable_release(data):
    tag = data.get("tag_name")
    if data.get("draft") is not False or data.get("prerelease") is not False or not isinstance(tag,str) or not re.fullmatch("v"+VERSION_RE, tag):
        raise ValueError("Not a canonical stable release")
    assets = [asset for asset in data.get("assets",[]) if asset.get("name") == "Notes.apk"]
    if len(assets) != 1:
        raise ValueError("Expected exactly one Notes.apk")
    digest = assets[0].get("digest")
    size = assets[0].get("size")
    if not isinstance(digest,str) or not re.fullmatch(r"sha256:[0-9a-f]{64}",digest) or type(size) is not int or not 0 < size <= 32*1024*1024:
        raise ValueError("Invalid APK asset digest/size")
    return tag, digest[7:], size
def require_upgrade(old, new):
    v = lambda s: tuple(map(int,s.split(".")))
    if old[1] >= new[1] or v(old[0]) >= v(new[0]):
        raise ValueError("Candidate is not a monotonic upgrade")
if __name__ == "__main__":
    command, path = sys.argv[1:3]
    if command == "manifest":
        print(*manifest(path))
    elif command == "badging":
        print(*badging(Path(path).read_text()))
    elif command == "release":
        print(*stable_release(json.loads(Path(path).read_text())))
    elif command == "upgrade":
        old, new = badging(Path(path).read_text()), badging(Path(sys.argv[3]).read_text())
        require_upgrade(old,new)
        print(*old,*new)
    else:
        raise SystemExit("Unknown command")
