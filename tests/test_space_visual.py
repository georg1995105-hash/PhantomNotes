"""Visual acceptance after Android upgrade; disposable emulator and synthetic images only."""
from pathlib import Path
import math
import sys
import re
import struct
import subprocess as sp
import tempfile
import time
import xml.etree.ElementTree as ET
import zlib

PKG = "pro.veor.notes"
PROOF = Path("android-proof")
PROOF.mkdir(exist_ok=True)
SCREEN_DIR = "/data/local/tmp/space-visual.xml"
FIXTURES = "/sdcard/Download/NotesSpaceQA"
def adb(*args, raw=False):
    value = sp.check_output(["adb", *map(str,args)], timeout=120)
    return value if raw else value.decode("utf-8","replace")

def dump():
    # The Android 36 runner has occasionally SIGKILLed uiautomator while
    # traversing a just-committed WebView. Retry only the observer, with a
    # freshly written compact hierarchy. Never reuse XML from an older frame.
    for attempt in range(3):
        adb("shell","rm","-f",SCREEN_DIR)
        args=("shell","uiautomator","dump")
        if attempt:
            args+=("--compressed",)
        try:
            adb(*args,SCREEN_DIR)
        except sp.CalledProcessError as e:
            if e.returncode!=137 or attempt==2:
                raise
            time.sleep(.25*(attempt+1))
            continue
        xml=ET.fromstring(adb("exec-out","cat",SCREEN_DIR))
        assert xml.tag=="hierarchy" and next(xml.iter("node"),None) is not None, "Fresh Android hierarchy missing"
        return xml
    raise AssertionError("Android did not produce a fresh UI hierarchy")

def label(n): return n.get("content-desc") or n.get("text") or ""
def notes(tree): return (n for n in tree.iter("node") if n.get("package")==PKG)
def match(tree,wanted):
    return next((n for n in notes(tree) if label(n)==wanted or label(n).startswith(wanted+", ")),None)
def bounds(n): return tuple(map(int,re.findall(r"-?\d+",n.get("bounds",""))))
def tap(n):
    l,t,r,b=bounds(n)
    assert r>l and b>t,(label(n),bounds(n))
    adb("shell","input","tap",(l+r)//2,(t+b)//2)
def wait(*captions):
    for _ in range(12):
        try:
            root=dump()
            for s in captions:
                obj=match(root,s)
                if obj is not None:return obj
        except (ET.ParseError,sp.SubprocessError): pass
        time.sleep(.5)
    raise AssertionError("Missing visual element: "+repr(captions))

def fixture(k):
    # Synthetic test card: sunrise over two mountain ridges, no outside assets.
    palette = [
        ((37,65,112),(247,166,108),(76,78,123),(38,52,84)),
        ((19,86,103),(156,226,193),(42,135,125),(21,85,85)),
        ((116,69,117),(254,185,170),(170,109,144),(84,62,104)),
        ((61,113,166),(192,222,238),(103,161,190),(49,94,144)),
        ((155,76,45),(253,208,127),(215,124,74),(138,68,57)),
        ((33,54,94),(174,158,228),(92,99,159),(43,53,105)),
        ((38,105,85),(233,227,144),(123,163,91),(57,96,79)),
    ]
    n=448
    top,bottom,far,near=palette[(k*3+k//7)%len(palette)]
    cx=int(n*(.23+.085*((k*5)%7)))
    cy=int(n*(.22+.042*(k%5)))
    radius=25+k%4*5
    def chunk(tag,body):
        return struct.pack(">I",len(body))+tag+body+struct.pack(">I",zlib.crc32(tag+body))
    scan=[]
    ridge1=[int(235+46*math.cos(x*.023+k)+32*math.sin(x*.012+k)) for x in range(n)]
    ridge2=[int(335+32*math.cos(x*.017-k)+19*math.sin(x*.032+2*k)) for x in range(n)]
    for y in range(n):
        blend=min(1.,y/(.79*n))
        sky=bytes(round(a*(1-blend)+b*blend) for a,b in zip(top,bottom))
        row=bytearray(sky*n)
        if abs(y-cy)<=radius:
            dx=int(math.sqrt(radius**2-(y-cy)**2))
            row[(cx-dx)*3:(cx+dx)*3]=bytes((255,240,182))*(2*dx)
        if y>=150:
            for ridge,color in ((ridge1,far),(ridge2,near)):
                start=None
                for x,level in enumerate(ridge):
                    if y>=level:
                        if start is None:start=x
                    elif start is not None:
                        row[3*start:3*x]=bytes(color)*(x-start)
                        start=None
                if start is not None:row[3*start:]=bytes(color)*(n-start)
        scan.append(b"\0"+row)
    return b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",n,n,8,2,0,0,0))+chunk(b"IDAT",zlib.compress(b"".join(scan),6))+chunk(b"IEND",b"")

def frame():
    raw=adb("exec-out","screencap",raw=True)
    width,height,fmt=struct.unpack_from("<III",raw)
    header=len(raw)-width*height*4
    assert fmt in (1,2) and header in (12,16,20),(width,height,fmt,header)
    return raw[header:],width,height

def rendered(rect,raw,w,h):
    left,top,right,bottom=rect
    x=(left+right)//2
    colors=[]
    for f in (0.08,0.22,0.45,0.64,0.90):
        y=int(top+(bottom-top)*f)
        if 0<=x<w and 0<=y<h:
            i=4*(y*w+x);colors.append(raw[i:i+3])
    return len(colors)==5 and max(abs(a-b) for layer in colors[2:] for a,b in zip(colors[0],layer))>25 and colors[0]!=colors[1]

def installed_version_code():
    result=adb("shell","dumpsys","package",PKG)
    version=re.search(r"\bversionCode=(\d+)",result)
    assert version is not None,"Cannot identify installed Notes"
    return int(version.group(1))

def advanced_space_required():
    return installed_version_code()>=90

def restored_home_categories():
    return installed_version_code()>=91

def open_file_browser():
    if advanced_space_required():
        tap(wait("Настройки"))
        tap(wait("Файлы и папки"))
    else:
        tap(wait("Устройства","Пространство"))

def photo_grid(name,width,height,dpi,expected):
    adb("shell","am","force-stop",PKG)
    adb("shell","wm","size",f"{width}x{height}")
    adb("shell","wm","density",dpi)
    adb("shell","am","start","-W","-n",PKG+"/.MainActivity")
    open_file_browser()
    first=wait("Фото","Подключить файлы")
    if label(first)=="Подключить файлы":
        tap(first)
        first=wait("Фото")
    tap(first)
    wait("Показать списком")
    return verify_grid(name,expected)

def verify_grid(name,expected):
    for _ in range(10):
        root=dump()
        cells=[n for n in notes(root) if re.match(r"^QA-\d\d\.png",n.get("content-desc",""))]
        if len(cells)>=min(expected)*2:break
        time.sleep(.4)
    if not cells:raise AssertionError("No photos after synthetic fixture import")
    rects=[bounds(node) for node in cells]
    columns=sum(1 for box in rects if box[1]==rects[0][1])
    ET.ElementTree(root).write(PROOF/(name+".xml"),encoding="utf-8")
    print(name,"columns",columns,"rectangles",rects[:6],flush=True)
    assert columns in expected,(columns,expected)
    complete=[r for r in rects if r[3]-r[1]>=.95*(r[2]-r[0])]
    assert len(complete)>=columns*2
    for rect in complete:assert abs((rect[2]-rect[0])-(rect[3]-rect[1]))<=3,rect
    for _ in range(12):
        data,w,h=frame()
        rendered_count=sum(rendered(rect,data,w,h) for rect in complete)
        if rendered_count>=len(complete)-1:break
        time.sleep(.5)
    if name=="space-tablet":
        # A permanent empty sidebar used to leave ~35% of the screen unused.
        occupied=rects[columns-1][2]-rects[0][0]
        assert occupied>=w*.90,("Grid does not span the tablet",occupied,w)
        print("PASS full-width tablet",occupied,"of",w,flush=True)
    time.sleep(.4)
    (PROOF/(name+".png")).write_bytes(adb("exec-out","screencap","-p",raw=True))
    print("Real photo pixels:",rendered_count,"of",len(complete),flush=True)
    assert rendered_count>=math.ceil(len(complete)*.85)
    if name=="space-phone" and "--gesture" in sys.argv:
        # At a stable long click, start selection; drag through at least three items.
        x1,y1,x2,y2=rects[0]
        a,b,c,d=rects[columns+1]
        sx,sy,ex,ey=(x1+x2)//2,(y1+y2)//2,(a+c)//2,(b+d)//2
        # A draganddrop command waits exactly one timeout and races a busy UI.
        adb("shell",f"input motionevent DOWN {sx} {sy}; sleep 1; input motionevent MOVE {ex} {ey}; sleep .2; input motionevent UP {ex} {ey}")
        selected=wait("Отменить выбор")
        ux=dump()
        print("Selected:",[label(n) for n in notes(ux) if label(n).startswith("Выбрано файлов")])
        (PROOF/"space-range.png").write_bytes(adb("exec-out","screencap","-p",raw=True))
        assert match(ux,"Выбрано файлов · "+str(columns+2)) is not None
        tap(selected)
    print("PASS",name,flush=True)
    return columns

def choose_columns(option):
    tap(wait("Сортировка и колонки. Сначала новые"))
    # AlertDialog may expose its action label in uppercase.
    tap(wait("Колонки","КОЛОНКИ"))
    wait("Колонки в галерее")
    tap(wait(option))
    wait("Показать списком")
    time.sleep(.6)

def manual_columns(automatic):
    assert automatic==2,("Expected two recognizable photos on 405dp phone",automatic)
    choose_columns("3 колонки")
    verify_grid("space-phone-three",{3})
    # Kill the actual app process. The preference must survive a cold restart.
    photo_grid("space-phone-three-reopened",810,1710,320,{3})
    choose_columns("Авто")
    verify_grid("space-phone-auto-restored",{automatic})
    print("PASS manual 3, persisted 3, reset Auto",flush=True)

if __name__=="__main__":
    assert adb("shell","getprop","ro.kernel.qemu").strip()=="1" or adb("shell","getprop","ro.boot.qemu").strip()=="1","Disposable emulator only"
    try:
        adb("shell","appops","set","--uid",PKG,"MANAGE_EXTERNAL_STORAGE","allow")
        adb("shell","mkdir","-p",FIXTURES)
        with tempfile.TemporaryDirectory() as d:
            for k in range(48):(Path(d)/("QA-%02d.png"%k)).write_bytes(fixture(k))
            adb("push",d+"/.",FIXTURES+"/")
        if "--html" in sys.argv:
            from test_space_html import seed_html, html_from_grid
            page=seed_html()
        photo_grid("space-tablet",1680,1120,240,{5})
        automatic=photo_grid("space-phone",810,1710,320,{2})
        if "--manual-columns" in sys.argv:manual_columns(automatic)
        if "--html" in sys.argv:html_from_grid(*page)
    except Exception:
        (PROOF/"space-qa-failure.png").write_bytes(adb("exec-out","screencap","-p",raw=True))
        try:ET.ElementTree(dump()).write(PROOF/"space-qa-failure.xml",encoding="utf-8")
        except Exception:pass
        raise
    finally:
        adb("shell","wm","size","reset")
        adb("shell","wm","density","reset")
