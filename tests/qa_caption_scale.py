import sys
sys.path.insert(0,"tests")
from test_personal_html_android import adb, ACT, tap, find, await_ui, PKG, home, dump, bounds, notes
assert adb("shell","getprop","ro.kernel.qemu").strip()=="1"
for width,height,scale in [(400,890,"1.0"),(320,480,"1.5")]:
    adb("shell","wm","density","360");adb("shell","wm","size",str(round(width*2.25))+"x"+str(round(height*2.25)))
    adb("shell","settings","put","system","font_scale",scale)
    adb("shell","am","start","-S","-W","-n",ACT)
    tap(await_ui(lambda t: find(t,"content-desc","Заметки",{PKG}), "Missing notes tab"))
    home("Заметки",width_dp=width,short_large=scale=="1.5")
    tree=await_ui(lambda t: t if find(t,"content-desc","Устройства",{PKG}) is not None else None,"Missing returned dock")
    caps=[next(n for n in notes(tree) if n.get("content-desc")==lab) for lab in ["Ссылки","Заметки","Устройства"]]
    heights=[bounds(next(n for n in c.iter("node") if n.get("text")==c.get("content-desc"))) for c in caps]
    print("PASS exact scaled UI",width,height,scale,[r[3]-r[1] for r in heights],"pixels",flush=True)
