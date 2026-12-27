"""Integrated HTML preview UX, with an optional isolated emulator-only path."""
import re
import sys
import subprocess
from xml.etree.ElementTree import ParseError
import time
from test_space_visual import (PKG, PROOF, FIXTURES, adb, frame, wait, tap, notes, dump, label, match)

FIRST=((8,121,106),(120,68,168))
AFTER_SCROLL=((157,52,53),(10,85,146))
MODAL=(27,35,57)
OPEN=(239,202,97)
CLOSE=(226,149,195)
EDIT=(209,220,225)
INPUT_CONFIRMED=(245,151,35)
DESKTOP_BASE=(30,89,101)
CSS_MARKER=(252,164,50)
DESKTOP_NAME="SpaceDesktopScaleProof.html"
# A desktop document without a mobile viewport. Deliberately keep author width
# and anchor the reference by CSS pixels; do not make a mobile copy of the page.
DESKTOP_PAGE=b"""<!doctype html><meta charset="utf-8"><style>
html,body{margin:0;min-width:1800px;min-height:100vh;background:#1e5965}
#ruler{position:absolute;top:24px;left:8px;width:96px;height:72px;background:#fca432}
</style><body><div id="ruler"></div></body>"""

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
#open{position:fixed;top:31%;left:50%;transform:translateX(-50%);white-space:nowrap;background:#efca61}
#sheet{position:fixed;bottom:0;left:0;right:0;height:35%;background:#1b2339;padding:12px;box-sizing:border-box}
#edit{position:absolute;bottom:15%;left:10%;width:48%;box-sizing:border-box;background:#d1dce1}
#close{position:absolute;right:10%;top:12%;background:#e295c3}
#typed{position:fixed;top:3%;left:10%;width:18%;height:4%;z-index:3}
#typed.confirmed{background:#f59723}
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
edit.oninput=()=>{const marker=document.getElementById("typed");
marker.classList.toggle("confirmed",edit.value==="EDITORPROOF");};
addEventListener("scroll",()=>{if(scrollY>50)document.body.classList.add("scrolled")});</script></body>"""
    path.write_text(page,encoding="utf-8")
    adb("push",path,FIXTURES+"/"+path.name)
    desktop=PROOF/DESKTOP_NAME
    desktop.write_bytes(DESKTOP_PAGE)
    adb("push",desktop,FIXTURES+"/"+DESKTOP_NAME)
    text=PROOF/"SpacePageNativeProof.txt"
    text.write_text("Штатные панели текстового файла",encoding="utf-8")
    adb("push",text,FIXTURES+"/"+text.name)
    return path, page

def fullscreen_intro_button(hierarchy):
    # This is Android's first-use tip, not HTML or app chrome. Require its
    # native title and button IDs in SystemUI, never tap a page control.
    nodes=[n for n in hierarchy.iter("node") if n.get("package")=="com.android.systemui"]
    if not any(n.get("resource-id")=="com.android.systemui:id/immersive_cling_title"
               and n.get("text")=="Viewing full screen" for n in nodes):
        return None
    return next((n for n in nodes if n.get("resource-id")=="com.android.systemui:id/ok"
                 and n.get("text")=="Got it" and n.get("clickable")=="true"),None)

def dismiss_fullscreen_intro(hierarchy=None):
    # The hint is delayed and can first appear after a passing frame or on
    # immersive re-entry. Never click a dialog rendered by Notes or the page.
    try:
        button=fullscreen_intro_button(hierarchy if hierarchy is not None else dump())
    except (ParseError,subprocess.SubprocessError):
        return False
    if button is None:return False
    tap(button)
    print("Dismissed Android's one-time fullscreen tip",flush=True)
    return True

def expected_pixels(points,colors,gesture=None):
    replay_pending=False
    for attempt in range(24):
        pixels,w,h=frame()
        samples=[]
        for x,y in points:
            i=(w*int(h*y)+int(w*x))*4
            samples.append(tuple(pixels[i:i+3]))
        if all(abs(a-b)<=5 for goal,actual in zip(colors,samples) for a,b in zip(goal,actual)):
            return w,h
        if replay_pending:
            # The system hint may have consumed an input. Give it time to
            # disappear and retry only if the expected pixels are still absent.
            gesture()
            replay_pending=False
            gesture=None
        elif attempt in (2,6,12,18) and dismiss_fullscreen_intro():
            replay_pending=gesture is not None
            time.sleep(.5)
        time.sleep(.5)
    raise AssertionError(("Missing HTML colors",points,samples))

def primary_display(display):
    # Dumpsys output for the current logical display. Capturing the hardware
    # safe area from Android is independent of which pixels the app paints.
    # Do not infer this from a black band: that could hide a Notes toolbar.
    header=re.search(r"(?m)^\s*Display:\s*mDisplayId=0\b",display)
    if not header:
        raise AssertionError("Default logical display not found in dumpsys")
    primary=display[header.end():]
    next_display=re.search(r"(?m)^\s*Display:\s*mDisplayId=\d+\b",primary)
    if next_display:
        primary=primary[:next_display.start()]
    return primary

def physical_insets(display):
    primary=primary_display(display)
    cutout=re.search(r"DisplayCutout\{insets=Rect\((\d+), (\d+) - (\d+), (\d+)\)",primary)
    if cutout:
        return tuple(map(int,cutout.groups()))
    if "DisplayCutout{" in primary:
        raise AssertionError("Unrecognised format for physical cutout")
    return 0,0,0,0

def viewport_edges(display,w,h):
    left,top,right,bottom=physical_insets(display)
    # Use only independently reported *visible* navigation on display 0,
    # never WebView bounds, pixel color, or arbitrary app padding.
    frames=set()
    for line in primary_display(display).splitlines():
        if not re.match(r"^\s*InsetsSource id=",line) or "type=navigationBars" not in line:
            continue
        if "visible=false" in line:
            continue
        m=re.search(r"\bframe=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]\s+visible=true\b",line)
        assert m is not None,("Unrecognised visible Android navigation source",line)
        frames.add(tuple(map(int,m.groups())))
    assert len(frames)<=1,("Ambiguous visible Android navigation source",frames)
    if frames:
        l,t,r,b=next(iter(frames))
        if l==0 and r==w and b==h and 0<t<h:
            bottom=max(bottom,h-t)
        elif l==0 and t==0 and b==h and 0<r<w:
            left=max(left,r)
        elif r==w and t==0 and b==h and 0<l<w:
            right=max(right,w-l)
        else:
            raise AssertionError(("Android navigation does not touch one display edge",frames,w,h))
    assert 0<=left+right<w//4 and 0<=top+bottom<h//4,(left,top,right,bottom,w,h)
    return left,top,w-right,h-bottom

def usable_viewport(w,h):
    return viewport_edges(adb("shell","dumpsys","window","displays"),w,h)

def html_points(points,w,h,edges):
    l,t,r,b=edges
    return tuple(((l+x*(r-l))/w,(t+y*(b-t))/h) for x,y in points)

def fullscreen(colors=FIRST,gesture=None,top_left_fraction=.15):
    _,w,h=frame()
    left,top,right,bottom=usable_viewport(w,h)
    x1=(left+(right-left)*.15)/w
    x2=(left+(right-left)*.85)/w
    # Keep the strict edge probe. The system navigation area is the only
    # additional exclusion; any app footer above it still fails.
    y1=(top+max(3,h//150))/h
    y2=(bottom-max(3,h//150))/h
    top_x=(left+(right-left)*top_left_fraction)/w
    return expected_pixels(((top_x,y1),(x2,y1),(x1,y2),(x2,y2)),colors+colors,gesture=gesture)

def rendered_control(color, top, bottom):
    # Derive the target from its actual rendered footprint. Fractions alone
    # are not a touch coordinate: screen cutouts and display density vary.
    pixels,w,h=frame()
    xs=[];ys=[]
    l,t,r,b=usable_viewport(w,h)
    for y in range(int(b*top),int(b*bottom),3):  # HTML extends behind the top cutout; inspect actual pixels.
        for x in range(l+(r-l)//12,r-(r-l)//12,3):
            i=(w*y+x)*4
            if tuple(pixels[i:i+3])==color:
                xs.append(x);ys.append(y)
    if len(xs)<40:return None
    return (min(xs)+max(xs))//2,(min(ys)+max(ys))//2

def tap_rendered(color,top,bottom):
    for attempt in range(10):
        point=rendered_control(color,top,bottom)
        if point is not None:
            adb("shell","input","tap",*point)
            return
        if attempt in (1,4,7):dismiss_fullscreen_intro()
        time.sleep(.25)
    raise AssertionError(("Missing HTML control",color))

def assert_no_notes_chrome():
    for _ in range(3):
        root=dump()
        if not dismiss_fullscreen_intro(root):break
        time.sleep(.5)
    else: raise AssertionError("Android fullscreen tip did not close")
    for caption in ("Закрыть просмотр","Сведения","Поделиться","В корзину","Удалить"):
        assert not match(root,caption),("Unexpected Notes toolbar",caption)

SEARCH_HINTS={"Поиск файлов","Поиск на всех устройствах","Поиск в категории"}

def search_state(tree):
    fields=[n for n in notes(tree) if n.get("class")=="android.widget.EditText"]
    if len(fields)!=1 or match(tree,"Пространство") is None:
        return None
    field=fields[0]
    value=field.get("text","")
    clear=match(tree,"Очистить поиск")
    if clear is None and (value in SEARCH_HINTS or value==field.get("hint")):
        value=""
    return field,value,clear

def wait_search_state(stage,accepted):
    last=None
    for _ in range(10):
        state=search_state(dump())
        if state is not None:
            field,value,_=state
            last=(value,field.get("focused"))
            if accepted(state):return state
        time.sleep(.25)
    raise AssertionError(("Space search",stage,"last value and focus",last))

def find_by_search(query,filename):
    # These are fixed synthetic names. Submit bounded keyboard input and verify
    # every prefix in the real EditText; never search for an unobserved query.
    assert re.fullmatch(r"[A-Za-z0-9]+",query),query
    # On the new advanced Space browser search is an explicit action.
    # Require the old real EditText interaction once opened.
    snapshot=dump()
    if search_state(snapshot) is None:
        button=match(snapshot,"Поиск")
        if button is not None:tap(button)
    field,value,clear=wait_search_state("search screen",lambda _:True)
    if value or clear is not None:
        assert clear is not None,("Non-empty search cannot be cleared",value)
        tap(clear)
        field,_,_=wait_search_state("clear previous query",lambda s:s[1]=="" and s[2] is None)
    if field.get("focused")!="true":tap(field)
    wait_search_state("focus empty search",lambda s:s[0].get("focused")=="true" and s[1]=="")
    for start in range(0,len(query),6):
        chunk=query[start:start+6]
        adb("shell","input","text",chunk)
        expected=query[:start+len(chunk)]
        wait_search_state("enter "+expected,lambda s:s[0].get("focused")=="true" and s[1]==expected)
    adb("shell","input","keyevent","KEYCODE_ENTER")
    wait_search_state("submit "+query,lambda s:s[1]==query)
    return wait(filename)

def open_by_search(query,filename):
    tap(find_by_search(query,filename))

def visible_ruler_width(pixels,w,h,color):
    # Quantify real rendered CSS dimensions, independent of Accessibility DOM.
    _,top,_,_=physical_insets(adb("shell","dumpsys","window","displays"))
    widest=0
    for y in range(top+2,min(h,top+h//3),2):
        run=0
        for x in range(min(w,w//2+2)):
            i=(w*y+x)*4
            if tuple(pixels[i:i+3])==color:
                run+=1
                widest=max(widest,run)
            else:run=0
    return widest

def prove_desktop_scale():
    open_by_search("SpaceDesktopScaleProof",DESKTOP_NAME)
    # The intentionally painted ruler covers the default upper-left probe
    # at phone density. Keep that corner check at the bottom, and sample
    # background above outside the marker; its width is asserted below.
    fullscreen((DESKTOP_BASE,DESKTOP_BASE),top_left_fraction=.35)
    density=adb("shell","wm","density")
    values=re.findall(r"(?m)^(?:Override|Physical) density:\s*(\d+)",density)
    assert values,density
    expected=96*int(values[-1])/160
    actual=0
    for attempt in range(8):
        pixels,w,h=frame()
        actual=visible_ruler_width(pixels,w,h,CSS_MARKER)
        if abs(actual-expected)<=max(4,expected*.05):break
        if attempt in (1,4,6):dismiss_fullscreen_intro()
        time.sleep(.25)
    else: raise AssertionError(("Desktop CSS ruler was scaled",actual,expected,density))
    assert_no_notes_chrome()
    assert adb("exec-out","cat",FIXTURES+"/"+DESKTOP_NAME,raw=True)==DESKTOP_PAGE
    (PROOF/"space-html-css-scale.png").write_bytes(adb("exec-out","screencap","-p",raw=True))
    adb("shell","input","keyevent","KEYCODE_BACK")
    wait(DESKTOP_NAME)
    tap(wait("Очистить поиск"))
    print("PASS wide source CSS scale (no overview shrink), unchanged original",flush=True)

def prove_html(path,page):
    open_by_search("SpacePageProof",path.name)
    print("Opened HTML fixture in Space",flush=True)
    w,h=fullscreen()
    assert_no_notes_chrome()
    edges=usable_viewport(w,h)
    (sx,sy),(ex,ey)=html_points(((.28,.83),(.28,.22)),w,h,edges)
    modal_points=html_points(((.15,.97),(.85,.97)),w,h,edges)
    scroll=lambda:adb("shell","input","swipe",int(w*sx),int(h*sy),int(w*ex),int(h*ey),500)
    scroll()
    fullscreen(AFTER_SCROLL,gesture=scroll)
    # Tap a real HTML button (not a synthetic WebView API action). Modal is
    # pinned to the very bottom, so an app footer would change its position.
    open_modal=lambda:tap_rendered(OPEN,.25,.49)
    open_modal()
    expected_pixels(modal_points,(MODAL,MODAL),gesture=open_modal)
    assert_no_notes_chrome()
    (PROOF/"space-html-modal-full.png").write_bytes(adb("exec-out","screencap","-p",raw=True))

    tap_rendered(EDIT,.81,.98)
    for attempt in range(10):
        ime=adb("shell","dumpsys","input_method")
        if "mInputShown=true" in ime or "isInputViewShown()=true" in ime:break
        if attempt in (1,4,7) and dismiss_fullscreen_intro():tap_rendered(EDIT,.81,.98)
        time.sleep(.3)
    else: raise AssertionError("HTML editor did not open Android keyboard")
    adb("shell","input","text","EDITORPROOF")
    # Verify the WebView input was usable with the keyboard up and occupied
    # the area above it. Android Back first dismisses the IME, not the viewer.
    for attempt in range(10):
        if rendered_control(INPUT_CONFIRMED,.0,.20) is not None:break
        if attempt in (1,4,7):dismiss_fullscreen_intro()
        time.sleep(.25)
    else: raise AssertionError("HTML did not receive expected input above Android keyboard")
    adb("shell","input","keyevent","KEYCODE_BACK")
    expected_pixels(modal_points,(MODAL,MODAL))
    close_modal=lambda:tap_rendered(CLOSE,.66,.82)
    close_modal()
    fullscreen(AFTER_SCROLL,gesture=close_modal)
    adb("shell","input","keyevent","KEYCODE_MENU")
    tap(wait("HTML на весь экран"))
    fullscreen(AFTER_SCROLL)
    assert_no_notes_chrome()
    (PROOF/"space-html.png").write_bytes(adb("exec-out","screencap","-p",raw=True))
    assert adb("exec-out","cat",FIXTURES+"/"+path.name,raw=True)==page.encode()
    adb("shell","input","keyevent","KEYCODE_BACK")
    wait(path.name)
    tap(wait("Очистить поиск"))
    prove_desktop_scale()
    open_by_search("SpacePageNativeProof","SpacePageNativeProof.txt")
    tap(wait("Закрыть просмотр"))
    print("PASS full-screen HTML, modal, IME, scroll, toggle, Android Back, normal text toolbar, original bytes",flush=True)

def html_from_grid(path,page):
    # Keep the same Space Activity foreground during the signed upgrade check.
    wait("Показать списком")
    tap(wait("Назад"))
    for _ in range(10):
        tree=dump()
        if match(tree,"Все файлы") is not None and match(tree,"Показать списком") is None:
            break
        time.sleep(.25)
    else: raise AssertionError("Space did not return from the photo grid to the all-files search")
    prove_html(path,page)

if __name__=="__main__" and "--standalone" in sys.argv:
    adb("shell","mkdir","-p",FIXTURES)
    path,page=seed_html()
    adb("shell","am","start","-W","-n",PKG+"/.MainActivity")
    from test_space_visual import open_file_browser
    open_file_browser()
    initial=wait("Все файлы","Подключить файлы")
    if label(initial)=="Подключить файлы":
        tap(initial)
        wait("Все файлы")
    prove_html(path,page)
