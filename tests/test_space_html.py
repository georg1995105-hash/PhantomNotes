"""Integrated HTML preview UX, with an optional isolated emulator-only path."""
import sys
import time
from test_space_visual import (PKG, PROOF, FIXTURES, adb, frame, wait, tap, notes, dump, label, match)

FIRST=((8,121,106),(120,68,168))
AFTER_SCROLL=((157,52,53),(10,85,146))
MODAL=(27,35,57)

def seed_html():
    assert adb("shell","getprop","ro.kernel.qemu").strip()=="1" or adb("shell","getprop","ro.boot.qemu").strip()=="1"
    path=PROOF/"SpacePageProof.html"
    # No URLs, external data, or scripts. Buttons and modal are HTML controls,
    # not framework dialogs, matching the reported bottom-sheet interaction.
    page="""<!doctype html><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>
body{margin:0;color:white;font:18px sans-serif;text-align:center;min-height:220vh}
body.ready{background:linear-gradient(to right,#08796a 50%,#7844a8 50%)}
body.scrolled{background:linear-gradient(to right,#9d3435 50%,#0a5592 50%)}
h1{padding:10vh 0 0;margin:0;font-size:24px}
button,input{font:18px sans-serif;padding:12px}
#open{position:fixed;top:31%;left:50%;transform:translateX(-50%);white-space:nowrap}
#sheet{position:fixed;bottom:0;left:0;right:0;height:35%;background:#1b2339;padding:12px;box-sizing:border-box}
#edit{position:absolute;bottom:15%;left:10%;width:48%;box-sizing:border-box}
#close{position:absolute;right:10%;top:12%}
</style>
<body><h1>Проверка HTML</h1><p id="status"></p><button id="open">Расходы</button>
<section id="sheet" hidden aria-label="Расходы"><button id="close">Закрыть расходы</button>
<input id="edit" aria-label="Сумма расхода" type="text"><output id="typed"></output></section>
<script>
document.getElementById("status").textContent="CSS и JavaScript работают";
document.body.classList.add("ready");
const sheet=document.getElementById("sheet"), edit=document.getElementById("edit");
document.getElementById("open").onclick=()=>sheet.hidden=false;
document.getElementById("close").onclick=()=>sheet.hidden=true;
edit.oninput=()=>document.getElementById("typed").textContent=edit.value;
addEventListener("scroll",()=>{if(scrollY>50)document.body.classList.add("scrolled")});</script></body>"""
    path.write_text(page,encoding="utf-8")
    adb("push",path,FIXTURES+"/"+path.name)
    text=PROOF/"SpacePageNativeProof.txt"
    text.write_text("Штатные панели текстового файла",encoding="utf-8")
    adb("push",text,FIXTURES+"/"+text.name)
    return path, page

def expected_pixels(points,colors):
    for _ in range(24):
        pixels,w,h=frame()
        samples=[]
        for x,y in points:
            i=(w*int(h*y)+int(w*x))*4
            samples.append(tuple(pixels[i:i+3]))
        if all(abs(a-b)<=5 for goal,actual in zip(colors,samples) for a,b in zip(goal,actual)):
            return w,h
        time.sleep(.5)
    raise AssertionError(("Missing HTML colors",points,samples))

def fullscreen(colors=FIRST):
    # Status bar and footer previously took the extreme top and bottom; sample
    # actual rendered WebView colors at both edges, not just its center.
    return expected_pixels(((.15,.016),(.85,.016),(.15,.983),(.85,.983)),colors+colors)

def assert_no_notes_chrome():
    root=dump()
    for caption in ("Закрыть просмотр","Сведения","Поделиться","В корзину","Удалить"):
        assert not match(root,caption),("Unexpected Notes toolbar",caption)

def prove_html(path,page):
    field=next(n for n in notes(dump()) if n.get("class")=="android.widget.EditText")
    tap(field)
    adb("shell","input","text","SpacePageProof")
    adb("shell","input","keyevent","KEYCODE_ENTER")
    tap(wait(path.name))
    print("Opened HTML fixture in Space",flush=True)
    w,h=fullscreen()
    assert_no_notes_chrome()
    adb("shell","input","swipe",int(w*.28),int(h*.83),int(w*.28),int(h*.22),500)
    fullscreen(AFTER_SCROLL)
    # Tap a real HTML button (not a synthetic WebView API action). Modal is
    # pinned to the very bottom, so an app footer would change its position.
    adb("shell","input","tap",w//2,int(h*.33))
    expected_pixels(((.15,.97),(.85,.97)),(MODAL,MODAL))
    assert_no_notes_chrome()
    (PROOF/"space-html-modal-full.png").write_bytes(adb("exec-out","screencap","-p",raw=True))

    adb("shell","input","tap",int(w*.34),int(h*.91))
    for _ in range(10):
        ime=adb("shell","dumpsys","input_method")
        if "mInputShown=true" in ime or "isInputViewShown()=true" in ime:break
        time.sleep(.3)
    else: raise AssertionError("HTML editor did not open Android keyboard")
    adb("shell","input","text","EDITORPROOF")
    # Verify the WebView input was usable with the keyboard up and occupied
    # the area above it. Android Back first dismisses the IME, not the viewer.
    text=wait("EDITORPROOF")
    assert label(text)=="EDITORPROOF"
    adb("shell","input","keyevent","KEYCODE_BACK")
    expected_pixels(((.15,.97),(.85,.97)),(MODAL,MODAL))
    adb("shell","input","tap",int(w*.79),int(h*.72))
    fullscreen(AFTER_SCROLL)
    adb("shell","input","keyevent","KEYCODE_MENU")
    tap(wait("HTML на весь экран"))
    fullscreen(AFTER_SCROLL)
    assert_no_notes_chrome()
    (PROOF/"space-html.png").write_bytes(adb("exec-out","screencap","-p",raw=True))
    assert adb("exec-out","cat",FIXTURES+"/"+path.name,raw=True)==page.encode()
    adb("shell","input","keyevent","KEYCODE_BACK")
    wait(path.name)
    tap(wait("Очистить поиск"))
    field=next(n for n in notes(dump()) if n.get("class")=="android.widget.EditText")
    tap(field)
    adb("shell","input","text","SpacePageNativeProof")
    adb("shell","input","keyevent","KEYCODE_ENTER")
    tap(wait("SpacePageNativeProof.txt"))
    tap(wait("Закрыть просмотр"))
    print("PASS full-screen HTML, modal, IME, scroll, toggle, Android Back, normal text toolbar, original bytes",flush=True)

def html_from_grid(path,page):
    # Keep the same Space Activity foreground during the signed upgrade check.
    wait("Показать списком")
    tap(wait("Назад"))
    wait("Все файлы")
    prove_html(path,page)

if __name__=="__main__" and "--standalone" in sys.argv:
    adb("shell","mkdir","-p",FIXTURES)
    path,page=seed_html()
    adb("shell","am","start","-W","-n",PKG+"/.MainActivity")
    tap(wait("Пространство"))
    initial=wait("Все файлы","Подключить файлы")
    if label(initial)=="Подключить файлы":
        tap(initial)
        wait("Все файлы")
    prove_html(path,page)
