"""Mutation checks for production-only manifest restrictions."""
import copy
import xml.etree.ElementTree as ET
from require_local_release import ANDROID, ROOT, local_source, validate
from release_identity import manifest

if local_source():
    _, code = manifest(ROOT/"AndroidManifest.xml")
    source = ET.parse(ROOT/"AndroidManifest.xml").getroot()
    validate(source, code)
    def reject(edit):
        bad = copy.deepcopy(source)
        edit(bad, bad.find("application"))
        try:
            validate(bad, code)
        except ValueError:
            return
        raise AssertionError("Unsafe local APK manifest mutation admitted")
    def add(app, tag, name, **attrs):
        ET.SubElement(app, tag, {ANDROID+"name":name, ANDROID+"exported":"false",
                               **{ANDROID+k:v for k,v in attrs.items()}})
    for tag in ("activity","activity-alias","service","receiver","provider"):
        reject(lambda root,app: add(app,tag,".SpaceCloud"+tag.title()))
    reject(lambda root,app: ET.SubElement(root,"instrumentation",{ANDROID+"name":".Test"}))
    reject(lambda root,app: next(c for c in app if c.get(ANDROID+"name")==".SpaceDevices")
           .set(ANDROID+"exported","true"))
    if code >= 76:
        reject(lambda root,app: next(c for c in app if c.get(ANDROID+"name")==".NoteSync")
               .attrib.pop(ANDROID+"permission"))
    reject(lambda root,app: next(c for c in app if c.get(ANDROID+"name")==".SpaceExportProvider")
           .set(ANDROID+"authorities","pro.veor.notes.cloud"))
    reject(lambda root,app: ET.SubElement(next(c for c in app if c.get(ANDROID+"name")==".MainActivity")
                         .find("intent-filter"),"data",{ANDROID+"scheme":"https"}))
    reject(lambda root,app: root.set("package","pro.veor.notes.pilot"))
    print("PASS manifest gate rejects added components, test instrumentation, exports, scheme and app identity changes")
