"""Fail closed on unexpected manifest entrypoints in the production local Notes APK.
Does not authorize a release or replace cloud-admission, signer or runtime gates.
"""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

from release_identity import ANDROID, PACKAGE, manifest

ROOT = Path(__file__).resolve().parents[1]
AAPT_NS = "http://schemas.android.com/apk/res/android:"
COMPONENTS = {
    "activity": {".MainActivity", ".SpaceActivity", ".SpaceDevices", ".SpaceMarkdown", ".SpacePair", ".SpaceCamera"},
    "service": {".SpaceService", ".PdfIsolatedService"},
    "receiver": {".SpaceService$Boot", ".SpaceSplitInstaller$Result"},
    "provider": {".SpaceExportProvider", ".UpdateProvider", ".AttachmentProvider"},
}
AUTHORITIES = {
    ".SpaceExportProvider": PACKAGE + ".space.export",
    ".UpdateProvider": PACKAGE + ".update",
    ".AttachmentProvider": PACKAGE + ".attachments",
}
COMPONENT_TAGS = set(COMPONENTS) | {"activity-alias", "instrumentation"}

def require(ok, message):
    if not ok:
        raise ValueError(message)

def local_source():
    marker = ROOT / "src/pro/veor/notes/SpaceLocalRelease.java"
    if not marker.is_file():
        return False
    matches = re.findall(r"^\s*static final boolean CLOUD_AVAILABLE\s*=\s*(false|true);\s*$",
                         marker.read_text(), re.M)
    require(len(matches) == 1, "Unknown local release policy")
    return matches[0] == "false"

def read_binary(apk, aapt2):
    """Use SDK aapt2 on the exact signed package, not just its build source."""
    listing = subprocess.check_output([str(aapt2), "dump", "xmltree", "--file",
                                       "AndroidManifest.xml", str(apk)], text=True, timeout=30)
    stack, root = [], None
    for line in listing.splitlines():
        element = re.match(r"^( +)E: ([a-zA-Z0-9_-]+)(?: |$)", line)
        if element:
            depth, name = len(element[1]), element[2]
            while stack and stack[-1][0] >= depth:
                stack.pop()
            node = ET.Element(name)
            if stack:
                stack[-1][1].append(node)
            else:
                require(root is None, "Two binary manifest roots")
                root = node
            stack.append((depth, node))
            continue
        attr = re.match(r"^( +)A: ([^=( ]+)(?:\(0x[0-9a-f]+\))?=(.+)$", line)
        if not attr:
            continue
        require(bool(stack) and len(attr[1]) > stack[-1][0], "Malformed binary manifest attribute")
        key = attr[2].replace(AAPT_NS, ANDROID)
        quoted = re.match(r'^"([^"]*)"', attr[3])
        stack[-1][1].set(key, quoted[1] if quoted else attr[3])
    require(root is not None, "Missing binary manifest")
    return root

def validate(root, code):
    require(root.tag == "manifest" and root.get("package") == PACKAGE, "Wrong application identity")
    apps = root.findall("application")
    require(len(apps) == 1 and not root.findall("instrumentation"), "Unexpected application/instrumentation")
    app = apps[0]
    for attr in ("name", "appComponentFactory", "manageSpaceActivity", "backupAgent"):
        require(app.get(ANDROID+attr) is None, "Unexpected application hook")
    require(app.get(ANDROID+"allowBackup") == "false" and app.get(ANDROID+"usesCleartextTraffic") == "false",
            "Local release must keep privacy/transport policy")
    all_components = [child for child in app if child.tag in COMPONENT_TAGS]
    allow = {tag:set(names) for tag,names in COMPONENTS.items()}
    if code >= 62:
        allow["receiver"].add(".SpaceService$Disable")
    found = set()
    for c in all_components:
        name = c.get(ANDROID+"name")
        require(name in allow.get(c.tag,()), "Unexpected component: " + str(name))
        require((name, c.tag) not in found, "Duplicate entrypoint")
        found.add((name, c.tag))
        require(c.get(ANDROID+"exported") == ("true" if name == ".MainActivity" else "false"),
                "Unexpected exposure for " + name)
        require(c.get(ANDROID+"process") is None, "Unexpected extra process")
        if name == ".PdfIsolatedService":
            require(c.attrib == {ANDROID+"name": name, ANDROID+"exported": "false",
                                 ANDROID+"isolatedProcess": "true"} and len(c) == 0,
                    "PDF renderer must be a private isolated service with no extra entrypoints")
        if c.tag == "provider":
            require(c.get(ANDROID+"authorities") == AUTHORITIES[name]
                    and c.get(ANDROID+"grantUriPermissions") == "true", "Changed content URI scope")
        if name != ".MainActivity" and name != ".SpaceService$Boot":
            require(not c.findall("intent-filter"), "Unexpected intent filter: " + name)
    require(found == {(name,tag) for tag,names in allow.items() for name in names}, "Missing expected entrypoint")
    main = next(c for c in all_components if c.get(ANDROID+"name") == ".MainActivity")
    filters = {frozenset((e.tag,tuple(sorted(e.attrib.items()))) for e in f)
               for f in main.findall("intent-filter")}
    def entries(action, categories, data=()):
        return frozenset([("action", ((ANDROID+"name", action),)),
                          *(("category", ((ANDROID+"name", cat),)) for cat in categories), *data])
    launcher = entries("android.intent.action.MAIN", ("android.intent.category.LAUNCHER",
                                                      "android.intent.category.LEANBACK_LAUNCHER"))
    shared = {entries("android.intent.action."+action,("android.intent.category.DEFAULT",),
                      (("data",((ANDROID+"mimeType","*/*"),)),))
              for action in ("SEND","SEND_MULTIPLE")}
    viewer = entries("android.intent.action.VIEW",("android.intent.category.DEFAULT",),
                     (("data",((ANDROID+"scheme","content"),)), ("data",((ANDROID+"mimeType","*/*"),))))
    require(filters == {launcher, viewer} | shared, "Unexpected exported intent scope")

def verify(apk, aapt2):
    if not local_source():
        return False
    _,code = manifest(ROOT/"AndroidManifest.xml")
    validate(ET.parse(ROOT/"AndroidManifest.xml").getroot(), code)
    validate(read_binary(apk,aapt2), code)
    print("PASS exact production local Notes package: allowlisted components, no cloud entrypoints or extra export.")
    return True

if __name__ == "__main__":
    if len(sys.argv)!=3:
        raise SystemExit("usage: require_local_release.py APK AAPT2")
    verify(Path(sys.argv[1]),Path(sys.argv[2]))
