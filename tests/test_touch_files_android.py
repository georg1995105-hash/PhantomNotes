"""Touch layout & remote-control regressions, only on disposable hosted emulators.
All payloads here are synthetic; the phone/tablet check upgrades the same
installation in place. No cloud accounts, peers or personal files are used."""
from pathlib import Path
import math
import re
import struct
import subprocess as sp
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
import zlib
from test_space_visual import PKG, PROOF, adb, frame, dump, notes, match, label, tap, bounds, wait, fixture
from test_space_html import find_by_search, fullscreen_intro_button, dismiss_fullscreen_intro
D="/sdcard/Download/NotesTouchLayoutQA"
PHOTO="LayoutQAPhotoA.png"
SECOND="LayoutQAPhotoB.png"
VIDEO="LayoutQAVideo.mp4"
DOC="LayoutQAReport.txt"
TABS=("Ссылки","Заметки","Пространство","Обмен","Настройки")

from test_space_visual import advanced_space_required, restored_home_categories

def key(name): adb("shell","input","keyevent","KEYCODE_"+name)
def clickable(tree,name):
    return next((n for n in notes(tree) if label(n)==name and n.get("clickable")=="true"),None)
def expect(predicate,stage,timeout=40):
    until=time.monotonic()+timeout
    last=None
    while time.monotonic()<until:
        try:
            last=dump()
            value=predicate(last)
            if value is not None and value is not False:return value
        except (ET.ParseError,sp.SubprocessError):pass
        time.sleep(.30)
    raise AssertionError("Missing or incorrect "+stage)
def route(name):
    tap(expect(lambda t:clickable(t,name),"clickable tab "+name))
    expect(lambda t: (n:=clickable(t,name)) is not None and n.get("selected")=="true",name+" selected after one tap")
def snapshot(name,tree=None):
    if tree is None:tree=dump()
    ET.ElementTree(tree).write(PROOF/(name+".xml"),encoding="utf-8")
    (PROOF/(name+".png")).write_bytes(adb("exec-out","screencap","-p",raw=True))

def grant_storage():
    if int(adb("shell","getprop","ro.build.version.sdk").strip())>=30:
        adb("shell","appops","set","--uid",PKG,"MANAGE_EXTERNAL_STORAGE","allow")
    else:
        adb("shell","pm","grant",PKG,"android.permission.READ_EXTERNAL_STORAGE")

def seed():
    adb("shell","mkdir","-p",D)
    with tempfile.TemporaryDirectory() as tmp:
        path=Path(tmp)
        # Exact two-color test card; colored pixels prove a real thumb is shown.
        row=b"\0"+bytes((240,32,188))*120+bytes((32,236,104))*120
        def chunk(name,data):return struct.pack(">I",len(data))+name+data+struct.pack(">I",zlib.crc32(name+data))
        (path/PHOTO).write_bytes(b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",240,180,8,2,0,0,0))+chunk(b"IDAT",zlib.compress(row*180))+chunk(b"IEND",b""))
        for i,name in enumerate((SECOND,"LayoutQAPhotoC.png","LayoutQAPhotoD.png","LayoutQAPhotoE.png","LayoutQAPhotoF.png")):
            (path/name).write_bytes(fixture(i))
        (path/DOC).write_text("Notes test document: alpha / beta",encoding="utf-8")
        sp.run(["ffmpeg","-hide_banner","-loglevel","error","-y","-f","lavfi","-i","testsrc2=size=320x240:rate=15","-t","2","-c:v","libx264","-pix_fmt","yuv420p","-movflags","+faststart",str(path/VIDEO)],check=True)
        for f in path.iterdir(): adb("push",f,D+"/"+f.name)
        # newest file is the distinctive photo, second is another photo; the
        # report and video stay ahead of the other gap-filling photos.
        for f in ("LayoutQAPhotoF.png","LayoutQAPhotoE.png","LayoutQAPhotoD.png","LayoutQAPhotoC.png",DOC,VIDEO,SECOND,PHOTO):
            adb("shell","touch",D+"/"+f)
            time.sleep(1.05)
        return {f.name:f.read_bytes() for f in path.iterdir()}

def enter(name,w,h,dpi):
    adb("shell","am","force-stop",PKG)
    adb("shell","wm","size",f"{w}x{h}")
    adb("shell","wm","density",dpi)
    adb("shell","am","start","-W","-n",PKG+"/.MainActivity")
    tap(expect(lambda t:next((n for n in (clickable(t,"Пространство"),clickable(t,"Устройства")) if n is not None),None),name+": Space entry"))
    expect(lambda t:match(t,"Связь устройств" if advanced_space_required() else "Все файлы"),"Space home")
    if (n:=match(dump(),"Подключить файлы")) is not None:
        tap(n)
        if restored_home_categories():locate(PHOTO)
        else:expect(lambda t:match(t,PHOTO if advanced_space_required() else "Фото"),"permitted catalogue")
    return dump()

def visible(name):
    return next((n for n in notes(dump()) if label(n).startswith(name+", ") or label(n)==name),None)
def enter_settings_from_space():
    # The advanced browser is a child of Settings on version 90. Its Back
    # returns through the existing root; on tablets the real tab is available.
    for _ in range(5):
        tree=dump()
        if match(tree,"Файлы и папки") is not None:return
        action=clickable(tree,"Настройки")
        if action is not None:tap(action)
        else:key("BACK")
        time.sleep(.25)
    raise AssertionError("Settings storage entries not reachable")

def open_advanced_from_space():
    enter_settings_from_space()
    tap(wait("Файлы и папки"))
    expect(lambda t:clickable(t,"Все файлы"),"advanced categories from Settings")

def open_trash():
    if advanced_space_required():enter_settings_from_space()
    tap(wait("Корзина"))

def return_after_trash():
    if not advanced_space_required():return
    tree=dump()
    nav=next((x for x in (clickable(tree,"Пространство"),clickable(tree,"Устройства")) if x is not None),None)
    if nav is None:
        key("BACK")
        nav=expect(lambda t:next((x for x in (clickable(t,"Пространство"),clickable(t,"Устройства")) if x is not None),None),"return to compact Space")
    tap(nav)
    expect(lambda t:match(t,"Связь устройств"),"compact Space after bin restore")

def all_files():
    tree=dump()
    if not advanced_space_required() or clickable(tree,"Все файлы") is not None:
        tap(expect(lambda t:clickable(t,"Все файлы"),"all files"))
    if restored_home_categories():locate(PHOTO)
    else:expect(lambda t:match(t,PHOTO),"all files contains photo fixture")
def locate(name):
    for _ in range(10):
        n=visible(name)
        if n is not None:return n
        tree=dump()
        grid=next((x for x in notes(tree) if x.get("class")=="android.widget.GridView"),None)
        if grid is None:raise AssertionError("File grid missing")
        l,t,r,b=bounds(grid)
        adb("shell","input","swipe",(l+r)//2,int(b-(b-t)*.18),(l+r)//2,int(t+(b-t)*.2),350)
    raise AssertionError("File not found in list: "+name)
def thumb_pixels(rect):
    """Measure the real footprint of the known PNG in this specific row."""
    raw,w,h=frame()
    l,t,r,b=rect;xs=[];ys=[];count=0
    for y in range(max(t,0),min(b,h),2):
        for x in range(max(l,0),min(r,w),2):
            i=(y*w+x)*4
            rr,g,bb=raw[i:i+3]
            if rr>200 and g<70 and 145<bb<230 or rr<75 and g>195 and 65<bb<150:
                xs.append(x);ys.append(y);count+=1
    if not xs or count<75:return 0,0
    return max(xs)-min(xs)+2,max(ys)-min(ys)+2
def photo_measure(name,min_width,dpi):
    for _ in range(25):
        n=visible(PHOTO)
        if n is not None:
            width,height=thumb_pixels(bounds(n))
            if width>=min_width*dpi/160 and height>=min_width*dpi/210:
                print(name,"real photo",width,height,"px",flush=True)
                snapshot(name);return width,height
        time.sleep(.4)
    raise AssertionError("Actual thumbnail missing/too small: "+name)
def verify_tabs(name):
    tree=expect(lambda t:t if all(clickable(t,x) is not None for x in TABS) else None,"five complete tabs "+name)
    boxes=[bounds(clickable(tree,x)) for x in TABS]
    widths=[r-l for l,t,r,b in boxes]
    _,w,h=frame()
    assert min(widths)>0 and max(b[1] for b in boxes)-min(b[1] for b in boxes)<=5,boxes
    assert min(b[0] for b in boxes)>0 and max(b[2] for b in boxes)<w,boxes
    assert max(b[3] for b in boxes)<h*.23,boxes
    snapshot(name+"-nav",tree)
def one_tap(name,proof):
    node=expect(lambda t:match(t,name),"file "+name)
    tap(node) # deliberately do not tap again
    expect(lambda t:match(t,"Закрыть просмотр"),"native viewer after a single touch "+name)
    # Android's first-use SystemUI immersive hint may arrive after the
    # viewer itself. It is not a second touch on the file or an app action.
    for _ in range(5):
        if dismiss_fullscreen_intro():time.sleep(.4)
        else:
            time.sleep(.35)
            if fullscreen_intro_button(dump()) is None:break
    else:raise AssertionError("Android fullscreen introduction did not close")
    snapshot(proof)
    key("BACK")
    tree=dump()
    if fullscreen_intro_button(tree) is not None:
        # Only replay Back after observing an actual system-only hint that
        # intercepted the original key, never for a missing Notes route.
        assert dismiss_fullscreen_intro(tree)
        time.sleep(.35)
        key("BACK")
    expect(lambda t:match(t,name),"returned to same visible file "+name)
def long_press(n):
    l,t,r,b=bounds(n)
    x,y=(l+r)//2,(t+b)//2
    adb("shell","input","swipe",x,y,x,y,900)
def bin_selection(before,label_name):
    # Both files are synthetic names, proven byte-for-byte before moving them.
    all_files()
    long_press(locate(PHOTO))
    expect(lambda t:match(t,"Выбрано файлов · 1"),"one selected")
    tap(locate(SECOND))
    expect(lambda t:match(t,"Выбрано файлов · 2"),"two selected")
    snapshot(label_name+"-selection")
    tap(wait("В корзину"))
    wait("Переместить в корзину?")
    confirm=lambda t:next((n for n in notes(t) if n.get("resource-id")=="android:id/button1" and n.get("text","").casefold()=="в корзину"),None)
    tap(expect(confirm,"explicit move-to-bin confirmation"))
    expect(lambda t:match(t,"Связь устройств" if advanced_space_required() else "Корзина") is not None
           and match(t,PHOTO) is None and match(t,SECOND) is None,"both removed from catalogue")
    for f,data in before.items():assert adb("exec-out","cat",D+"/"+f,raw=True)==data,("original changed",f)
    open_trash()
    expect(lambda t:match(t,PHOTO) is not None and match(t,SECOND) is not None,"selected files in bin")
    snapshot(label_name+"-bin")
    # Verify Checkable rows: restore only first; second must remain in bin.
    tap(wait(PHOTO))
    tap(expect(lambda t:next((n for n in notes(t) if n.get("resource-id")=="android:id/button1" and n.get("text","").casefold()=="вернуть"),None),"selection-aware restore action"))
    return_after_trash()
    if restored_home_categories():locate(PHOTO)
    else:expect(lambda t:match(t,PHOTO),"first file restored in original list")
    open_trash()
    expect(lambda t:match(t,SECOND) is not None and match(t,PHOTO) is None,"second remains in bin")
    tap(expect(lambda t:next((n for n in notes(t) if n.get("resource-id")=="android:id/button1" and "вернуть" in n.get("text","").casefold()),None),"restore last synthetic file"))
    return_after_trash()
    if restored_home_categories():locate(SECOND)
    else:expect(lambda t:match(t,SECOND),"second restored")
    for f,data in before.items():assert adb("exec-out","cat",D+"/"+f,raw=True)==data,("original changed",f)
def baseline_and_touch(baseline,apk,resume=False,resume_viewers=False):
    if resume or resume_viewers:
        # Source/APK identity is checked by the retry workflow. The previous
        # in-place baseline/candidate measurements and landscape navigation
        # are retained in run 52013145389; no reason to repeat them.
        print("RESUME after proven same-install landscape list comparison and five routes in run 52013145389",flush=True)
        adb("install","-g",apk);grant_storage();originals=seed()
        old=None
    else:
        adb("install","-g",baseline);grant_storage();originals=seed()
        enter("baseline",1680,1120,240);all_files()
        old,_=photo_measure("touch-baseline-tablet-all",18,240)
        # This is an actual same-package/signature update, not an uninstall.
        adb("install","-r","-g",apk);grant_storage()
        for f,data in originals.items():assert adb("exec-out","cat",D+"/"+f,raw=True)==data
    for name,w,h,dpi,tablet in (("tablet-land",1680,1120,240,True),("tablet-port",1120,1680,240,True),("phone-port",810,1710,320,False),("phone-land",1710,810,320,False)):
        tree=enter(name,w,h,dpi)
        if resume_viewers and name=="tablet-land":
            bin_selection(originals,name)
            print("PASS local-only bin; prior landscape viewers/layout unchanged",flush=True)
            continue
        if resume and name=="tablet-land":
            all_files()
        else:
            if tablet:
                verify_tabs(name)
                for x in ("Ссылки","Заметки","Пространство","Обмен","Настройки","Пространство"):
                    route(x)
                verify_tabs(name+"-after-routes")
            else:
                assert not all(clickable(tree,x) is not None for x in TABS),"Tablet route strip leaked into phone"
            if match(dump(),"Свернуть категории") is not None:tap(wait("Свернуть категории"))
            expect(lambda t:match(t,PHOTO),"Recent photo")
            photo_measure(name+"-recent",(52 if tablet else 48)-5,dpi)
            if match(dump(),"Показать категории") is not None:tap(wait("Показать категории"))
            all_files()
            width,_=photo_measure(name+"-all",(52 if tablet else 48)-5,dpi)
            if old is not None and tablet and name=="tablet-land":assert 45*dpi/160<=width<=55*dpi/160,("compact tablet thumbnail",old,width)
        one_tap(PHOTO,name+"-photo")
        if name in ("tablet-land","phone-port"):
            # A real document and a real H.264 file through the normal search.
            if advanced_space_required():open_advanced_from_space();all_files()
            tap(find_by_search("LayoutQAVideo",VIDEO))
            expect(lambda t:match(t,"Закрыть просмотр"),"video viewer after one tap")
            snapshot(name+"-video")
            key("BACK");expect(lambda t:match(t,VIDEO),"returned to video result")
            tap(find_by_search("LayoutQAReport",DOC))
            expect(lambda t:match(t,"Закрыть просмотр"),"text viewer after one tap")
            snapshot(name+"-document")
            key("BACK")
            tap(wait("Очистить поиск"))
            if match(dump(),"Категории") is not None and clickable(dump(),"Категории") is not None:tap(wait("Категории"))
            # Gallery and explicitly selected list mode use the same sources.
            tap(wait("Фото"));wait("Показать списком")
            tree=expect(lambda t:t if match(t,PHOTO) is not None and match(t,SECOND) is not None else None,"photo gallery")
            snapshot(name+"-gallery",tree)
            tap(wait("Показать списком"));wait("Показать галерею")
            photo_measure(name+"-photo-list",(52 if tablet else 48)-5,dpi)
            tap(wait("Назад"));expect(lambda t:clickable(t,"Все файлы"),"back to categories")
            if name=="tablet-land":bin_selection(originals,name)
        print("PASS touch",name,flush=True)
    for f,data in originals.items():assert adb("exec-out","cat",D+"/"+f,raw=True)==data
def tv(apk):
    adb("install","-g",apk);grant_storage();seed()
    adb("shell","am","start","-W","-n",PKG+"/.MainActivity")
    compact=advanced_space_required()
    expect(lambda t:clickable(t,"Пространство") is not None and clickable(t,"Связь устройств" if compact else "Все файлы") is not None,"TV auto opens Space")
    snapshot("tv-space")
    t=dump()
    focus=lambda p:next((n for n in notes(p) if n.get("focused")=="true"),None)
    assert focus(t) is not None,"TV missing focus"
    # From the initial Space tab, right and left must move focus on the route strip.
    assert label(focus(t))=="Пространство","Initial focus must be Space"
    if label(focus(t))=="Пространство":
        key("DPAD_RIGHT")
        expect(lambda x:focus(x) is not None and label(focus(x))=="Обмен","right D-pad")
        key("DPAD_LEFT")
        expect(lambda x:focus(x) is not None and label(focus(x))=="Пространство","left D-pad")
    if compact:
        key("DPAD_DOWN")
        expect(lambda t:focus(t) is not None and label(focus(t))=="Связь устройств","switch reachable from TV route")
        key("DPAD_DOWN")
        expect(lambda t:focus(t) is not None and label(focus(t))=="Все","device chip reachable from switch")
        key("DPAD_DOWN")
        if restored_home_categories():
            target=expect(lambda t:focus(t) if focus(t) is not None and label(focus(t)) in
                          ("Свернуть категории","Показать категории") else None,"collapse arrow reachable")
            if label(target)=="Свернуть категории":key("DPAD_CENTER")
            expect(lambda t:match(t,"Показать категории"),"restored block collapsed")
            key("DPAD_DOWN")
        expect(lambda t:match(t,PHOTO),"actual fixture visible in direct recent list")
        snapshot("tv-focus-direct-list")
        key("DPAD_CENTER")
    else:
        # Reach the file grid using the real remote. Each step reads the current
        # focus geometry; it never taps a coordinate or programmatically requests focus.
        for _ in range(24):
            t=dump();f=focus(t);target=clickable(t,"Все файлы")
            if f is None or target is None:raise AssertionError("Lost TV focus or all-files control")
            print("TV focused",label(f),bounds(f),flush=True)
            if label(f)=="Все файлы":break
            a,b,c,d=bounds(f); l,top,r,bottom=bounds(target)
            dx=(l+r-a-c)/2;dy=(top+bottom-b-d)/2
            if abs(dy)>36:key("DPAD_DOWN" if dy>0 else "DPAD_UP")
            else:key("DPAD_RIGHT" if dx>0 else "DPAD_LEFT")
            time.sleep(.12)
        else:raise AssertionError("All files unreachable with D-pad")
        snapshot("tv-focus-all-files")
        key("DPAD_CENTER")
        expect(lambda t:match(t,PHOTO),"TV All files opened with OK")
        key("DPAD_DOWN")
        key("DPAD_CENTER")
    expect(lambda t:match(t,"Закрыть просмотр"),"TV opens native viewer with OK")
    snapshot("tv-viewer")
    key("BACK")
    expect(lambda t:match(t,PHOTO),"TV Back returns file list")
    snapshot("tv-back")
    print("PASS TV launch and D-Pad OK/Back",flush=True)
if __name__=="__main__":
    assert adb("shell","getprop","ro.kernel.qemu").strip()=="1","Disposable emulator required"
    try:
        if sys.argv[1]=="tv":tv(sys.argv[2])
        else:baseline_and_touch(sys.argv[1],sys.argv[2],"--resume-after-tablet-list" in sys.argv,"--resume-after-tablet-viewers" in sys.argv)
    except Exception:
        try:snapshot("touch-layout-failure")
        except Exception:pass
        raise
    finally:
        if sys.argv[1]!="tv":
            adb("shell","wm","size","reset")
            adb("shell","wm","density","reset")
