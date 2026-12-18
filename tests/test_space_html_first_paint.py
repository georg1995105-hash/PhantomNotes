"""Frame-level regression for the real Notes HTML path; emulator/synthetic HTML only."""
import shutil
import subprocess as sp
import time
import uuid
import xml.etree.ElementTree as ET
from test_space_visual import adb, bounds, dump, FIXTURES, frame, label, match, notes, PKG, PROOF, tap, wait
from test_space_html import assert_no_notes_chrome, expected_pixels, find_by_search, search_state

SLOW = "SpacePaintDelayedFixture.html"
WHITE = "SpacePaintAuthoredWhiteFixture.html"
CYAN, MAGENTA, INK = (12, 125, 145), (158, 53, 105), (27, 38, 68)
# Put WebView's renderer under predictable local pressure before CSS/DOM
# exists. No timing is injected into the app under test and there is no I/O.
SLOW_PAGE = b"""<!doctype html><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<script>const end=performance.now()+1400;while(performance.now()<end){}</script>
<style>html,body{margin:0;min-height:100vh;background:linear-gradient(to right,#0c7d91 50%,#9e3569 50%)}
#capture-tick{position:fixed;right:3px;bottom:5vh;width:6px;height:7px;background:#fff;
 animation:tick 1s steps(2,end) infinite}
@keyframes tick{50%{transform:translateY(-8px);background:#000}}</style>
<body><p>First HTML paint</p><i id="capture-tick" aria-hidden="true"></i></body>"""
WHITE_PAGE = b"""<!doctype html><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>html,body{margin:0;min-height:100vh;background:#fff}
aside {position:absolute;top:10vh;left:8vw;width:60vw;height:20vh;background:#1b2644}</style>
<body><aside></aside></body>"""

def seed(name, data):
    path = PROOF / name
    path.write_bytes(data)
    adb("push", path, FIXTURES + "/" + name)

def show_notes_space():
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")
    tap(wait("Устройства", "Пространство"))
    initial = wait("Все файлы", "Подключить файлы")
    if label(initial) == "Подключить файлы":
        tap(initial)
        wait("Все файлы")
    # Match the user's entry point: category tile, then its actual file row.
    tap(wait("HTML"))
    wait(SLOW)

def max_error(pixel, goal):
    return max(abs(a - b) for a, b in zip(pixel, goal))

def measure_frames(movie):
    # Decode each original frame exactly once; re-time decoder output solely
    # to avoid a rawvideo muxer dropping equal-DTS frames from screenrecord.
    # An authored tick outside the crop prevents the recorder eliding the
    # static frames after paint, while the central sampling stays unchanged.
    w, h = 64, 112
    result = sp.run(["ffmpeg", "-v", "error", "-i", str(movie),
                     "-vf", f"scale={w}:{h}:flags=area,setpts=N/(30*TB)", "-fps_mode", "passthrough",
                     "-enc_time_base", "1:30", "-f", "rawvideo", "-pix_fmt", "rgb24", "pipe:1"],
                    check=True, stdout=sp.PIPE, timeout=30)
    raw = result.stdout
    frame_len = 3 * w * h
    assert raw and len(raw) % frame_len == 0, "could not decode frame-exact screen capture"
    crop = [(x,y) for x in range(int(.10*w),int(.90*w)) for y in range(int(.18*h),int(.82*h))]
    records = []
    for n in range(len(raw) // frame_len):
        offset = n*frame_len
        bright, match_expected, dark = 0, 0, 0
        for x,y in crop:
            i = offset + 3*(y*w+x)
            p = raw[i:i+3]
            bright += min(p) >= 239 and max(p)-min(p) <= 11
            dark += max(p) <= 120
            match_expected += max_error(p, CYAN if x < w//2 else MAGENTA) <= 20
        records.append((bright / len(crop), match_expected / len(crop), dark / len(crop)))
    first = next((i for i,(_,covered,_) in enumerate(records) if covered >= .88), None)
    # A missing marker, no transition and recording overruns never pass.
    assert first is not None and first>=1 and any(dark>=.75 for _,_,dark in records[:first]) and any(covered>=.88 for _,covered,_ in records[first+1:]), ("No observed dark→authored transition",len(records),first)
    flashes = [i for i,(white,_,_) in enumerate(records[:first]) if white >= .93]
    return len(records), first, flashes

def video_capture(node):
    # Require the baseline Notes search is dark, so other UI can't be
    # mistaken for an empty WebView.
    rgba,w,h=frame()
    bg=tuple(rgba[4*(w*(h//2)+w//5):4*(w*(h//2)+w//5)+3])
    assert max(bg)<120, ("Expected dark Notes search context", bg)
    rw,rh=2*min(w//2,180),2*round(min(w//2,180)*h/w)
    remote="/data/local/tmp/notes-first-paint-"+uuid.uuid4().hex+".mp4"
    dest=PROOF/"notes-html-opening.mp4"
    proc=sp.Popen(["adb","shell", "screenrecord","--size",f"{rw}x{rh}","--bit-rate","1200000",
                   "--time-limit","13",remote],stdout=sp.PIPE,stderr=sp.STDOUT)
    try:
        # Keep a generous pre-roll and then use the exact touch target seen in
        # the file list, not an internal test code path.
        time.sleep(1.05)
        if proc.poll() is not None:
            raise RuntimeError(proc.communicate()[0].decode("utf-8","replace"))
        tap(node)
        stdout,_=proc.communicate(timeout=24)
        assert proc.returncode==0, stdout.decode("utf-8","replace")
        adb("pull",remote,dest)
    finally:
        if proc.poll() is None:proc.kill()
        adb("shell","rm","-f",remote)
    return dest

def resumed_activity():
    activity=adb("shell","dumpsys","activity","activities")
    return next((row.strip() for row in activity.splitlines() if "mResumedActivity:" in row or "topResumedActivity=" in row),"")

def assert_filtered_list(name):
    wait(name)
    current=resumed_activity()
    assert ".SpaceActivity" in current, ("HTML back unexpectedly left the filtered file list",current)
    assert match(dump(),"Очистить поиск") is not None, "HTML back lost the query/filter"
    tap(wait("Очистить поиск"))

def assert_single_back(name):
    adb("shell","input","keyevent","KEYCODE_BACK")
    assert_filtered_list(name)

def assert_early_back():
    query="SpacePaintDelayedFixture"
    target=find_by_search(query,SLOW)
    # Enter can focus the grid while leaving Gboard visibly open. Watch the
    # actual IME, not field focus, and close only the shown keyboard before
    # the timed interaction. Do not retry a Back that could clear the filter.
    def ime_shown():
        state=adb("shell","dumpsys","input_method")
        return "mInputShown=true" in state or "isInputViewShown()=true" in state
    original_bounds=bounds(target)
    previous=None
    dismissed_ime=False
    last=None
    for _ in range(10):
        tree=dump()
        state=search_state(tree)
        assert state is not None and state[1]==query and state[2] is not None, (
            "Early Back: exact filter missing before tap", None if state is None else state[1])
        node=match(tree,SLOW)
        current=bounds(node) if node is not None else None
        shown=ime_shown()
        last=(current,shown,dismissed_ime)
        if current and shown and not dismissed_ime:
            adb("shell","input","keyevent","KEYCODE_BACK")
            dismissed_ime=True
        if current and not shown and current==previous:
            l,t,r,b=current
            assert l<r and t<b, current
            break
        previous=current if not shown else None
    else:
        raise AssertionError(("Early Back: row or keyboard did not settle before tap",original_bounds,last))
    adb("shell",f"input tap {(l+r)//2} {(t+b)//2}; sleep 0.35; input keyevent KEYCODE_BACK")
    # Any late canceled html callback now has enough time to run. It must not
    # show a page or change the search/list activity behind the closed viewer.
    time.sleep(2.0)
    assert_filtered_list(SLOW)

def main():
    assert adb("shell","getprop","ro.kernel.qemu").strip()=="1" or adb("shell","getprop","ro.boot.qemu").strip()=="1", "Never manipulate a real device with this test"
    assert shutil.which("ffmpeg"), "ffmpeg needed for actual frames"
    adb("shell","mkdir","-p",FIXTURES)
    seed(SLOW,SLOW_PAGE)
    seed(WHITE,WHITE_PAGE)
    show_notes_space()
    # Android's first fullscreen prompt is a different surface and can cover
    # authored colors. Warm once, dismiss only the recognized Android prompt,
    # then close, force-stop, and capture a cold WebView with prompt history.
    tap(find_by_search("SpacePaintDelayedFixture",SLOW))
    expected_pixels(((.15,.42),(.85,.42)),(CYAN,MAGENTA))
    assert_no_notes_chrome()
    assert_single_back(SLOW)
    show_notes_space()
    target=find_by_search("SpacePaintDelayedFixture",SLOW)
    initial_pid=adb("shell","pidof",PKG).strip()
    assert initial_pid.isdigit(), ("Expected one foreground Notes process",initial_pid)
    movie=video_capture(target)
    assert adb("shell","pidof",PKG).strip()==initial_pid, "Notes process restarted during HTML open"
    count,first,flashes=measure_frames(movie)
    print(f"Captured {count} display frames; first authored frame at {first}; empty white before first paint: {flashes}",flush=True)
    expected_pixels(((.15,.42),(.85,.42)),(CYAN,MAGENTA))
    assert_no_notes_chrome()
    assert_single_back(SLOW)
    # Conceal only the empty bootstrap surface; a white document must remain
    # white, not be converted to app/theme colors.
    tap(find_by_search("SpacePaintAuthoredWhiteFixture",WHITE))
    expected_pixels(((.50,.18),(.80,.52)),(INK,(255,255,255)))
    assert_no_notes_chrome()
    assert_single_back(WHITE)
    try:
        assert_early_back()
    except Exception:
        (PROOF/"early-back-failure.png").write_bytes(adb("exec-out","screencap","-p",raw=True))
        ET.ElementTree(dump()).write(PROOF/"early-back-failure.xml",encoding="utf-8")
        print("Early Back failure; active activity:",resumed_activity(),flush=True)
        raise
    for name,payload in ((SLOW,SLOW_PAGE),(WHITE,WHITE_PAGE)):
        assert adb("exec-out","cat",FIXTURES+"/"+name,raw=True)==payload, "source HTML was modified"
    assert not flashes, ("Blank white WebView frame before authored first paint",flashes)
    print("PASS first composed frame, unchanged authored white/HTML bytes, no toolbar, and one Back to same filtered list",flush=True)

if __name__=="__main__":
    main()
