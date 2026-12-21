"""Targeted visual/routing proof on a disposable Android emulator, before and after OTA."""
import os
import re
import subprocess as sp
import sys
import time
from pathlib import Path
from test_backup_settings_row import PKG, adb, nodes, screen, tap

OUT = Path("android-proof/home-nav")
LABELS = ["Ссылки", "Заметки", "Устройства"]

def control(tree, label):
    hits = [n for n in nodes(tree, label) if n.get("content-desc") == label and n.get("clickable") == "true"]
    assert len(hits) == 1, (label, len(hits))
    return hits[0]

def rect(n):
    x, y, xx, yy = map(int, re.findall(r"\d+", n.get("bounds")))
    return x, y, xx, yy

def choose(n):
    x, y, xx, yy = rect(n)
    adb("shell", "input", "tap", str((x+xx)//2), str((y+yy)//2))

def home():
    adb("shell", "am", "start", "-S", "-W", "-n", PKG + "/.MainActivity")
    return screen("Настройки")

def resumed(name):
    for _ in range(10):
        state=adb("shell","dumpsys","activity","activities")
        if any(("ResumedActivity:" in l or "topResumedActivity" in l or "mResumedActivity" in l) and
               (PKG+"/."+name in l or PKG+"/"+PKG+"."+name in l) for l in state.splitlines()):
            return
        time.sleep(.2)
    raise AssertionError("Wrong screen: " + name)

def before():
    t=home()
    assert not nodes(t, "Обмен")
    a,b,c=[rect(control(t,l)) for l in LABELS[:2]+["Пространство"]]
    assert c[2]-c[0]<min(a[2]-a[0],b[2]-b[0])
    print("PASS old icon-only narrower:", a,b,c, flush=True)

def after(width):
    adb("shell", "wm", "density", "160")
    height=900 if width>500 else 760
    adb("shell", "wm", "size", f"{width}x{height}")
    t=home()
    controls = [control(t,l) for l in LABELS]
    boxes=[rect(n) for n in controls]
    assert all(n.get("focusable")=="true" for n in controls)
    assert (all(r[1]==boxes[0][1] and r[3]==boxes[0][3] and r[3]-r[1]>=48 for r in boxes)
            and max(r[2]-r[0] for r in boxes)-min(r[2]-r[0] for r in boxes)<=1
            and abs(boxes[0][0]-(width-boxes[2][2]))<=1
            and boxes[2][2]-boxes[0][0]<=336 and boxes[2][2]-boxes[0][0]>=min(260,width-48)), boxes
    for label,n in zip(LABELS,controls):
        assert any(child.get("text")==label and rect(child)[2]-rect(child)[0]>0
                   for child in n.iter("node")), ("missing visible label",label)
    # Verify top hit targets are separate, on-screen, and the original actions remain.
    search = "Поиск заметок" if nodes(t, "Поиск заметок") else "Поиск ссылок"
    headers=[rect(control(t,l)) for l in ["Обмен",search,"Настройки"]]
    assert all(0<=r[0]<r[2]<=width and r[2]-r[0]>=40 for r in headers),headers
    assert all(a[2]<=b[0] for a,b in zip(headers,headers[1:])),headers
    OUT.mkdir(parents=True,exist_ok=True)
    (OUT/f"home-{width}.png").write_bytes(sp.check_output(["adb","exec-out","screencap","-p"]))
    for label in LABELS[:2]:
        choose(control(t,label))
        t=screen("Настройки")
        assert control(t,label).get("selected")=="true",label
        if width==320:
            choose(control(t,"Обмен"));screen("Мои устройства");resumed("SpaceDevices")
            adb("shell","input","keyevent","KEYCODE_BACK");t=screen("Настройки")
            assert control(t,label).get("selected")=="true"
    if width!=320:
        choose(control(t,"Обмен"));screen("Мои устройства");resumed("SpaceDevices")
        adb("shell","input","keyevent","KEYCODE_BACK");t=screen("Настройки")
    choose(control(t,"Устройства"));screen("Пространство");resumed("SpaceActivity")
    adb("shell","input","keyevent","KEYCODE_BACK");t=screen("Настройки")
    assert control(t,"Заметки").get("selected")=="true"
    print("PASS home",width,"tiles",boxes,"top",headers,"routes/back",flush=True)

if __name__=="__main__":
    assert adb("shell","getprop","ro.kernel.qemu").strip()=="1"
    if sys.argv[1]=="before":before()
    elif sys.argv[1]=="after":
        try:
            for width in (320,412,820):after(width)
        finally:
            adb("shell","wm","size","reset");adb("shell","wm","density","reset")
    else: raise SystemExit(2)
