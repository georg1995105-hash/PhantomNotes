"""Optional after test_space_visual.py: render local CSS and JS through genuine Notes."""
import time
from test_space_visual import (PKG, PROOF, FIXTURES, adb, frame, wait, tap)

def html_page():
    assert adb("shell","getprop","ro.kernel.qemu").strip()=="1" or adb("shell","getprop","ro.boot.qemu").strip()=="1"
    path=PROOF/"SpacePageProof.html"
    # No URLs or external data. Inline JS enables the two CSS test colors.
    page="""<!doctype html><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>body{margin:0;color:white;font:18px sans-serif;text-align:center}
body.ready{background:linear-gradient(to right,#08796a 50%,#7844a8 50%)}
h1{padding:10vh 0 0;margin:0;font-size:24px}</style>
<body><h1>Проверка HTML</h1><p id="status"></p><script>
document.getElementById("status").textContent="CSS и JavaScript работают";
document.body.classList.add("ready");</script></body>"""
    path.write_text(page,encoding="utf-8")
    adb("push",path,FIXTURES+"/"+path.name)
    adb("shell","am","force-stop",PKG)
    adb("shell","am","start","-W","-n",PKG+"/.MainActivity")
    tap(wait("Пространство"))
    # "Все файлы" is available once catalog is initialized. Search by plain ASCII basename.
    wait("Все файлы")
    from test_space_visual import notes,dump
    field=next(n for n in notes(dump()) if n.get("class")=="android.widget.EditText")
    tap(field)
    adb("shell","input","text","SpacePageProof")
    adb("shell","input","keyevent","KEYCODE_ENTER")
    tap(wait(path.name))
    expected=((8,121,106),(120,68,168))
    for _ in range(24):
        pixels,w,h=frame()
        samples=[]
        for x in (w//4,3*w//4):
            i=(w*(h//2)+x)*4
            samples.append(tuple(pixels[i:i+3]))
        if all(abs(a-b)<=5 for goal,actual in zip(expected,samples) for a,b in zip(goal,actual)):
            (PROOF/"space-html.png").write_bytes(adb("exec-out","screencap","-p",raw=True))
            assert adb("exec-out","cat",FIXTURES+"/"+path.name,raw=True)==page.encode()
            print("PASS actual Notes HTML viewer, CSS, inline JS, byte-identical source",samples,flush=True)
            return
        time.sleep(.5)
    raise AssertionError(("Missing rendered two-color CSS background after inline JS",samples))

if __name__=="__main__":
    try:html_page()
    except Exception:
        (PROOF/"space-html-failure.png").write_bytes(adb("exec-out","screencap","-p",raw=True))
        raise
