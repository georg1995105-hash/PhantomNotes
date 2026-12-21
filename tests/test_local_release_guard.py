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
    reject(lambda root,app: next(c for c in app if c.get(ANDROID+"name")==".SpaceExportProvider")
           .set(ANDROID+"authorities","pro.veor.notes.cloud"))
    reject(lambda root,app: ET.SubElement(next(c for c in app if c.get(ANDROID+"name")==".MainActivity")
                         .find("intent-filter"),"data",{ANDROID+"scheme":"https"}))
    reject(lambda root,app: root.set("package","pro.veor.notes.pilot"))
    def pdf(app):
        return next(c for c in app if c.get(ANDROID+"name") == ".PdfIsolatedService")
    reject(lambda root,app: app.remove(pdf(app)))
    reject(lambda root,app: pdf(app).attrib.pop(ANDROID+"isolatedProcess"))
    for attr, value in (("isolatedProcess","false"), ("exported","true"), ("permission","notes.test.permission"),
                        ("process",":notesOther"), ("directBootAware","true"), ("externalService","true")):
        reject(lambda root,app: pdf(app).set(ANDROID+attr, value))
    for tag in ("intent-filter", "meta-data"):
        reject(lambda root,app: ET.SubElement(pdf(app), tag))
    print("PASS manifest gate rejects extra or exposed components and requires exact isolated PDF renderer")
