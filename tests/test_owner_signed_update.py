"""Verify the second, owner-installed production APK on the ephemeral CI device.
The stable release's full test suite is separate and always required.
"""
from pathlib import Path
import re
import subprocess as sp
import sys
import time
from xml.etree import ElementTree as ET

PKG = "pro.veor.notes"
MARKER = "OwnerSignedUpdateProof"

def adb(*args, raw=False):
    return sp.check_output(["adb", *map(str,args)], text=not raw, timeout=90)
def sh(*args):
    return adb("shell", *args).strip()
def find(*queries, prefix=False, editor=False):
    seen = []
    for _ in range(10):
        sh("uiautomator","dump","/sdcard/notes-owner-upgrade-ui.xml")
        nodes = ET.fromstring(sh("cat","/sdcard/notes-owner-upgrade-ui.xml")).iter("node")
        seen = []
        for n in nodes:
            if n.get("package") != PKG: continue
            names=[n.get("content-desc",""),n.get("text","")]
            seen.extend(x for x in names if x)
            if editor and n.get("class")!="android.widget.EditText":continue
            if any(name==expect or (prefix and name.startswith(expect)) for name in names for expect in queries):
                return n
        time.sleep(.25)
    raise AssertionError((queries,seen))
def tap(*queries,**kw):
    n=find(*queries,**kw);x,y,r,b=map(int,re.findall(r"\d+",n.attrib["bounds"]))
    sh("input","tap",str((x+r)//2),str((y+b)//2))
def start():
    sh("am","force-stop",PKG);sh("am","start","-W","-n",PKG+"/.MainActivity")
def installed(version, code):
    info=sh("dumpsys","package",PKG)
    assert "versionName="+version+"\n" in info and re.search(r"\bversionCode="+re.escape(code)+r"\b",info)

old,new,oldver,oldcode,newver,newcode=sys.argv[1:]
assert sh("getprop","ro.boot.qemu")=="1", "This test is only for the disposable CI emulator"
# Switching baselines occurs only before the fixture is created, never between upgrade steps.
installed(newver,newcode)
assert adb("uninstall",PKG).strip()=="Success"
assert "Success" in adb("install","--no-incremental","-g",old)
installed(oldver,oldcode);start()
tap("Заметки");tap("Новая заметка")
find("Текст заметки",editor=True);sh("input","text",MARKER);find(MARKER,editor=True)
sh("input","keyevent","KEYCODE_BACK");tap("Назад");find(MARKER)
tap("Настройки");tap("Оформление",prefix=True)
tap("Deep Ocean",prefix=True);find("Deep Ocean, выбрана",prefix=True)
retiring_fluid = int(oldcode)==85 and int(newcode)>=86
if retiring_fluid:
    tap("Fluid · стекло",prefix=True)
    find("Fluid · стекло, выбран")
    start()
    tap("Настройки");tap("Оформление",prefix=True)
    find("Fluid · стекло, выбран")
sh("am","force-stop",PKG)
assert "Success" in adb("install","--no-incremental","-r",new)
installed(newver,newcode);start()
tap("Заметки");tap(MARKER);find(MARKER,editor=True);tap("Назад")
tap("Настройки");find("Оформление · Deep Ocean",prefix=True)
proof=Path("android-proof");proof.mkdir(exist_ok=True)
(proof/"manual-baseline-settings.png").write_bytes(adb("exec-out","screencap","-p",raw=True))
if retiring_fluid:
    tap("Оформление · Deep Ocean",prefix=True)
    find("Deep Ocean, выбрана",prefix=True)
    def verify_single_material():
        sh("uiautomator","dump","/sdcard/notes-owner-upgrade-ui.xml")
        nodes=ET.fromstring(sh("cat","/sdcard/notes-owner-upgrade-ui.xml")).iter("node")
        labels=[n.get("content-desc") or n.get("text") or "" for n in nodes if n.get("package")==PKG]
        assert not any(v=="Стиль" or v.startswith(("Fluid ·","Matte ·")) for v in labels), labels
        for theme in ("Titanium Frost","Aurora Glass","Volt Studio","Nexus Fluid","Deep Ocean"):
            assert any(t==theme or t.startswith(theme+", ") for t in labels),labels
    verify_single_material()
    start()
    tap("Настройки");tap("Оформление",prefix=True)
    verify_single_material()
    (proof/"matte-only-upgrade.png").write_bytes(adb("exec-out","screencap","-p",raw=True))
    print("PASS signed upgrade retires selected Fluid, no material toggle after cold restart; all five themes retained")
print("PASS production signed in-place update",oldver,oldcode,"->",newver,newcode,"retained note body and theme; no reset during update")
