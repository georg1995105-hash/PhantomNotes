"""In-place check for the exact pre-signed OTA. Only a disposable Android emulator."""
from pathlib import Path
import re
import subprocess as sp
import sys
import time
import xml.etree.ElementTree as ET

from notes_1525_binary_promotion import NEW, OLD, PKG, require, sha

ACTIVITY = PKG + "/.MainActivity"
SERVICE = PKG + "/.SpaceService"
MARKER = "NotesOTA1525KeepsThisNote"
NOTICE = "Пространство · обмен включён"
PROOF = Path("android-proof")

require(len(sys.argv)==3, "Usage: test_ota_1525_signed_upgrade.py PREVIOUS.apk CANDIDATE.apk")
previous, candidate = map(Path, sys.argv[1:])
require(sha(previous)==OLD[2] and sha(candidate)==NEW[2], "Upgrade inputs differ from audited APKs")
listed = sp.check_output(["adb","devices"], text=True, timeout=20)
devices = re.findall(r"(?m)^(emulator-\d+)[ \t]+device[ \t]*$", listed)
require(len(devices)==1, "Exactly one disposable Android emulator required")
serial = devices[0]

def adb(*args, timeout=25):
    return sp.check_output(["adb","-s",serial,*map(str,args)], text=True, timeout=timeout)

require(any(adb("shell","getprop",key).strip()=="1" for key in ("ro.kernel.qemu","ro.boot.qemu")),
        "Refusing physical hardware")
require(adb("shell","getprop","sys.boot_completed").strip()=="1", "Android has not finished starting")
require(adb("shell","pm","list","packages",PKG).strip()=="", "Expected a clean emulator")
PROOF.mkdir(exist_ok=True)

def wait(description, fn, seconds=38):
    deadline = time.monotonic()+seconds
    last = None
    while time.monotonic()<deadline:
        try:
            value = fn()
            if value is not None and value is not False:
                return value
        except (sp.SubprocessError, ET.ParseError) as failure:
            last = str(failure)
        time.sleep(.25)
    raise AssertionError(f"Missing {description}: {last or 'not present'}")

def ui():
    remote="/data/local/tmp/notes-1525-ota.xml"
    # Clean the temporary dump each time; a failed refresh must not be a stale success.
    adb("shell","rm","-f",remote)
    adb("shell","uiautomator","dump",remote,timeout=18)
    return ET.fromstring(adb("shell","cat",remote))

def find(label, prop="text", klass=None):
    return wait(label, lambda: next((n for n in ui().iter("node") if n.get("package")==PKG
                                      and n.get(prop)==label and (klass is None or n.get("class")==klass)),None))

def tap(node):
    x,y,r,b=map(int,re.findall(r"\d+", node.get("bounds","")))
    require(r>x and b>y,"UI target has no area")
    adb("shell","input","tap",(x+r)//2,(y+b)//2)

def screen(name):
    with open(PROOF/(name+".png"),"wb") as output:
        sp.run(["adb","-s",serial,"exec-out","screencap","-p"],check=True,stdout=output,timeout=20)

def start():
    adb("shell","am","start","-W","-n",ACTIVITY)

def restart():
    adb("shell","am","force-stop",PKG)
    start()

def exact_installed(spec):
    path = adb("shell","pm","path",PKG).strip()
    require(re.fullmatch(r"package:/data/[A-Za-z0-9._/+=~-]+/base\.apk",path) is not None,"Unexpected installed package path")
    digest = adb("shell","sha256sum",path.removeprefix("package:")).split()[0]
    require(digest==spec[2],"Installed APK differs from the verified bytes")
    version = adb("shell","dumpsys","package",PKG)
    require(re.search(r"\bversionCode="+str(spec[1])+r"\b",version) is not None,"Wrong Android versionCode")
    uid = re.search(r"\b(?:appId|userId)=(\d+)",version)
    require(uid is not None,"Android package UID not reported")
    return uid.group(1)

def service_state(running):
    expected=0
    def check():
        nonlocal expected
        lines=adb("shell","dumpsys","activity","services",SERVICE).splitlines()
        active=any("ServiceRecord{" in line and SERVICE in line for line in lines)
        expected=expected+1 if active==running else 0
        return expected>=3
    wait(f"local exchange foreground service running={running}",check)

def devices_page():
    tap(find("Пространство","content-desc"))
    tap(find("Мои устройства и папки","content-desc"))
    find("Устройства и файлы")

def switch(checked):
    def current():
        nodes=[n for n in ui().iter("node") if n.get("package")==PKG
               and n.get("content-desc")=="Обмен между устройствами"
               and n.get("class")=="android.widget.Switch"]
        if len(nodes)!=1 or nodes[0].get("checkable")!="true" or nodes[0].get("checked")!=str(checked).lower():
            return None
        return nodes[0]
    return wait(f"one real exchange Switch, checked={checked}",current)

def stop_in_notification():
    permitted={"android","com.android.systemui",PKG}
    def active_note():
        # This is a clean emulator, and the foreground-service notification
        # must actually be posted to Android rather than merely requested.
        state=adb("shell","dumpsys","notification")
        return any(re.search(r"NotificationRecord\(.*\bpkg="+re.escape(PKG)+r"(?:\s|[,)]|$)",line)
                   for line in state.partition("Notification List:")[2].split("  Snoozed notifications:")[0].splitlines())
    wait("posted system notification from Notes",active_note)
    adb("shell","cmd","statusbar","expand-notifications")
    display=re.findall(r"(\d+)x(\d+)",adb("shell","wm","size"))
    require(bool(display), "Cannot determine emulator screen size")
    width,height=map(int,display[-1])
    seen_title=False
    expanded=set()
    scrolled=0
    tries=0
    def strings(n):
        return [re.sub(r"\s+"," ",n.get(k,"")).strip().casefold() for k in ("text","content-desc")]
    def action():
        nonlocal seen_title,scrolled,tries
        tries+=1
        tree=ui()
        ns=list(tree.iter("node"))
        title=next((n for n in ns if n.get("package") in permitted and
                    any(NOTICE.casefold() in label for label in strings(n))),None)
        seen_title=seen_title or title is not None
        # SystemUI sometimes places actions outside the title's immediate AX
        # subtree. The exact action is unique on this clean emulator.
        stops=[n for n in ns if n.get("package") in permitted and
               "отключить обмен" in strings(n) and n.get("clickable")=="true"]
        if seen_title and len(stops)==1:
            return stops[0]
        if title is not None:
            parents={child:parent for parent in ns for child in parent}
            row=title
            for _ in range(7):
                row=parents.get(row)
                if row is None:break
                selectors=[n for n in row.iter("node") if n.get("package") in permitted
                           and (re.search(r"/(?:notification_?)?expand_?button$", n.get("resource-id",""), re.I)
                               or any(label.startswith(("expand","развернуть")) for label in strings(n)))]
                for expand in selectors:
                    marker=expand.get("bounds","")
                    if marker and marker not in expanded and not any("collapse" in v or "свернуть" in v for v in strings(expand)):
                        expanded.add(marker)
                        tap(expand)
                        return None
        if tries==3 and not seen_title and not any(n.get("package")=="com.android.systemui" for n in ns):
            adb("shell","input","swipe",width//2,8,width//2,height//2,400)
        elif tries>=3 and scrolled<3:
            scrolled+=1
            adb("shell","input","swipe",width//2,int(height*.80),width//2,int(height*.44),400)
        return None
    try:
        tap(wait("native exchange notification with the stop action",action,seconds=55))
        service_state(False)
    except AssertionError:
        screen("notification-stop-diagnostic")
        tree=ui()
        labels=[{"id":n.get("resource-id"),"text":n.get("text"),"desc":n.get("content-desc")}
                for n in tree.iter("node") if n.get("package") in permitted and
                (n.get("text") or n.get("content-desc"))]
        print("Notification locator diagnostic:",labels[:45],flush=True)
        raise
    adb("shell","cmd","statusbar","collapse")

require("Success" in adb("install","--no-incremental","-g",previous,timeout=120),"No baseline install")
uid = exact_installed(OLD)
start()
tap(find("Новая заметка","content-desc"))
title=find("Готово","content-desc")
adb("shell","input","text",MARKER)
find(MARKER,klass="android.widget.EditText")
tap(find("Готово","content-desc"))
find(MARKER)
adb("shell","am","force-stop",PKG)
require("Success" in adb("install","--no-incremental","-r",candidate,timeout=120),"No in-place upgrade")
require(exact_installed(NEW)==uid,"Android app UID changed")
# Deliberately deny the runtime notification before any exchange is enabled.
adb("shell","pm","revoke",PKG,"android.permission.POST_NOTIFICATIONS")
start()
tap(find(MARKER))
find(MARKER,klass="android.widget.EditText")
screen("preserved-note")
tap(find("Готово","content-desc"))
devices_page()
service_state(False)
tap(find("Подключить новое устройство"))
# The invitation QR is a credential, even on an emulator. Never dump it.
def invite():
    return any(re.search(r"(?:mResumedActivity:|topResumedActivity[=:])",line) and PKG+"/.SpacePair" in line
               for line in adb("shell","dumpsys","activity","activities").splitlines())
wait("native pairing activity",invite)
adb("shell","input","keyevent","KEYCODE_BACK")
find("Устройства и файлы")
service_state(True)
permission_cta = find("Разрешить уведомление", "content-desc", "android.widget.TextView")
require(permission_cta.get("enabled") == "true" and permission_cta.get("clickable") == "true"
        and (permission_cta.get("text") or "").splitlines()[0:1] == ["Разрешить уведомление"],
        "Expected an enabled opt-in notification action on the device screen")
tap(switch(True))
switch(False)
service_state(False)
adb("shell","pm","grant",PKG,"android.permission.POST_NOTIFICATIONS")
require("android.permission.POST_NOTIFICATIONS: granted=true" in adb("shell","dumpsys","package",PKG),
        "Notification permission is not actually granted in Android")
restart()
devices_page()
service_state(False)
tap(switch(False))
switch(True)
service_state(True)
stop_in_notification()
switch(False)
restart()
devices_page()
switch(False)
service_state(False)
screen("local-exchange-remained-off")
adb("shell","input","keyevent","KEYCODE_BACK")
adb("shell","input","keyevent","KEYCODE_BACK")
tap(find(MARKER))
find(MARKER,klass="android.widget.EditText")
print("PASS exact signed upgrade: Android UID and note retained; local pairing and manual/notification OFF, no surprise restart.")
