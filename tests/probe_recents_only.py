"""Fast diagnostic on a disposable Android 36 emulator. No release or secrets."""
import pathlib
import re
import subprocess as s
import time
import xml.etree.ElementTree as ET

pkg = "pro.veor.notes"
proof = pathlib.Path("recents-proof")
proof.mkdir(exist_ok=True)
def adb(*args, binary=False):
    return s.check_output(["adb",*map(str,args)], timeout=45, text=not binary, stderr=s.STDOUT)
def shell(*args): return adb("shell", *args)
def ui(name):
    for _ in range(3):
        try:
            shell("rm","-f","/sdcard/recents-probe.xml")
            shell("uiautomator","dump","/sdcard/recents-probe.xml")
            data=shell("cat","/sdcard/recents-probe.xml")
            break
        except s.CalledProcessError:
            time.sleep(.5)
    else:
        raise RuntimeError("UIAutomator repeatedly failed to produce a fresh XML")
    (proof/(name+".xml")).write_text(data)
    (proof/(name+".png")).write_bytes(adb("exec-out","screencap","-p",binary=True))
    return ET.fromstring(data)
def ids():
    return set(map(int,re.findall(r"(?m)^\s*\*?\s*Recent #\d+:\s*Task\{[^\n]*?(?:\bid=|#)(\d+)",shell("dumpsys","activity","recents"))))
def open_card(label, component, name):
    out=shell("am","start","-W","-a","android.intent.action.MAIN","-c","android.intent.category.LAUNCHER","-n",component)
    print(name, "am start:",out.strip(),flush=True)
    package=component.split("/")[0]
    for _ in range(10):
        top=shell("dumpsys","activity","activities")
        hit=re.search(r"(?m)^\s*(?:topResumedActivity|mResumedActivity|ResumedActivity)\s*[:=].*?"+re.escape(package)+r"/[^\n]*?\bt(\d+)\b",top)
        if hit:break
        time.sleep(.5)
    else:
        # Diagnostic only: a previously opened Notes task may already be paused
        # on Home. Resolve the exact native component, and require it also be
        # the first visible card plus the named Notes snapshot below.
        (proof/(name+"-activities.txt")).write_text(top)
        paused=re.findall(r"(?m)^\s*mLastPausedActivity:\s*ActivityRecord\{[^\n]*?"+re.escape(component)+r"\s+t(\d+)\b",top)
        if len(set(paused))!=1:
            ui(name+"-not-resumed")
            raise RuntimeError("No unique recently opened task for "+component)
        ident=int(paused[0])
        print(name,"exact last-paused diagnostic task",ident,flush=True)
    if hit:
        ident=int(hit[1])
    # Open Overview from the verified app task, not during the transition home.
    shell("input","keyevent","KEYCODE_APP_SWITCH")
    tree=None
    for attempt in range(5):
        tree=ui(name+"-before")
        if any(n.get("resource-id","").endswith(":id/overview_panel") for n in tree.iter("node")):
            break
        if attempt==1 and not any(n.get("resource-id","").endswith(":id/overview_panel") for n in tree.iter("node")):
            buttons=[n for n in tree.iter("node") if n.get("resource-id","")=="com.android.systemui:id/recent_apps" and n.get("clickable")=="true"]
            if len(buttons)==1:
                a,b,c,d=map(int,re.findall(r"\d+",buttons[0].get("bounds")))
                shell("input","tap",(a+c)//2,(b+d)//2)
        time.sleep(.4)
    else:
        raise RuntimeError("The Android Overview panel never became active for "+name)
    recent=shell("dumpsys","activity","recents")
    (proof/(name+"-recents-before.txt")).write_text(recent)
    ranked=re.findall(r"(?m)^\s*\*?\s*RecentTaskInfo #\d+:[^\n]*\n\s*(?:taskId|id)=(\d+)\b",recent)
    if not ranked:
        ranked=re.findall(r"(?m)^\s*\*?\s*Recent #\d+:\s*Task\{[^\n]*?(?:\bid=|#)(\d+)\b[^\n]*\btype=standard\b",recent)
    cards=[n for n in tree.iter("node") if n.get("resource-id","").partition(":id/")[2] in ("snapshot","task_thumbnail") and len(re.findall(r"\d+",n.get("bounds","")))==4]
    matched=[n for n in cards if n.get("content-desc","").strip().casefold()==label.casefold()]
    if len(matched)==1 and ident in ids() and (hit or (ranked and int(ranked[0])==ident)):
        cards=matched
    elif not hit or len(cards)!=1 or not ranked or int(ranked[0])!=ident:
        raise RuntimeError(f"No proven {label} card; matched {len(matched)}, candidates {len(cards)}, ranked {ranked}, task {ident}")
    a,b,c,d=map(int,re.findall(r"\d+",cards[0].get("bounds")))
    return ident, ((a+c)//2,(b+d)//2 if "shell" in name else d-max(8,(d-b)//100))
def finish(name,ident):
    for _ in range(8):
        if ident not in ids():
            time.sleep(.4)
            if ident not in ids():
                print(name,"REMOVED",ident,flush=True)
                return True
        time.sleep(.4)
    ui(name+"-after")
    print(name,"NOT REMOVED",ident,flush=True)
    return False
def shell_swipe(x,y):
    cmd=shell("input","touchscreen","-d",0,"swipe",x,y,x,24,160)
    print("shell input result:", cmd, flush=True)
def native_device():
    log=shell("getevent","-lp")
    (proof/"getevent.txt").write_text(log)
    state=shell("dumpsys","input")
    (proof/"dumpsys-input.txt").write_text(state)
    devices=re.split(r"(?m)(?=^  Device -?\d+: )",state)
    mapped=[re.search(r"^  Device \d+: ([^\n]+)",d)[1].strip()
            for d in devices if re.search(r"^  Device \d+: virtio_input_multi_touch_\d+\b",d)
            and "Touch Input Mapper (mode - DIRECT):" in d
            and re.search(r"(?m)^ {6}Viewport INTERNAL: displayId=0,[^\n]*isActive=\[1\]",d)]
    if len(mapped)!=1:
        raise RuntimeError(f"No unique virtual touch device mapped to display 0: {mapped}")
    for entry in re.split(r"(?m)(?=^add device \d+:)",log):
        dev=re.search(r"add device \d+: (/dev/input/event\d+)",entry)
        codes=dict((k,(int(lo),int(hi))) for k,lo,hi in re.findall(r"(ABS_MT_POSITION_[XY])\s+:?[^\n]*?min (-?\d+), max (-?\d+)",entry))
        if dev and len(codes)==2 and "ABS_MT_TRACKING_ID" in entry and re.search(r'\bname:\s*"' + re.escape(mapped[0]) + r'"',entry):
            return dev[1],codes,"BTN_TOUCH" in entry,"ABS_MT_PRESSURE" in entry
    raise RuntimeError("No direct virtual multitouch device available")
def native_swipe(x,y):
    dev,codes,btn,pressure=native_device()
    limits=tuple(map(int,re.findall(r"(\d+)x(\d+)",shell("wm","size"))[-1]))
    def pos(k,p,n):
        lo,hi=codes[k]
        return round(lo+(hi-lo)*p/(n-1))
    yy=lambda p:pos("ABS_MT_POSITION_Y",p,limits[1])
    xx=pos("ABS_MT_POSITION_X",x,limits[0])
    def ev(t,c,v): return f"sendevent {dev} {t} {c} {v}"
    commands=[ev(3,47,0),ev(3,57,79),ev(3,53,xx),ev(3,54,yy(y)),ev(3,48,8),ev(3,49,8)]
    if btn: commands.append(ev(1,330,1))
    if pressure:commands.append(ev(3,58,50))
    commands.append(ev(0,0,0))
    for i in range(1,21):
        commands+=["sleep 0.012",ev(3,54,yy(round(y+(24-y)*i/20))),ev(0,0,0)]
    commands.append(ev(3,57,-1))
    if btn:commands.append(ev(1,330,0))
    commands.append(ev(0,0,0))
    print("native physical touch trajectory:",dev,codes,limits,flush=True)
    shell("set -e; "+"; ".join(commands))

def await_device(require_root=False):
    for attempt in range(20):
        try:
            if shell("getprop","sys.boot_completed").strip()=="1":
                uid=shell("id","-u").strip()
                if not require_root or uid=="0":
                    return uid
        except s.CalledProcessError as err:
            print("ADB reconnect:",err.output.strip(),flush=True)
        time.sleep(1)
    raise RuntimeError("The booted emulator did not reconnect with the expected ADB identity")

print("ADB before root:",await_device(),flush=True)
try:
    print(adb("root").strip(),flush=True)
except s.CalledProcessError as err:
    # On a fast daemon restart the transport can close before adb returns.
    # This is not a pass: verify the reconnected guest uid independently.
    print("ADB root command returned:",err.output.strip(),flush=True)
print("emulator uid",await_device(require_root=True),flush=True)
assert "Success" in adb("install","-r","-g","baseline.apk")
checked=[]
for scale in ("window_animation_scale","transition_animation_scale","animator_duration_scale"):
    shell("settings","put","global",scale,"1")
overlay="com.android.internal.systemui.navbar.threebutton"
if overlay in shell("cmd","overlay","list","--user",0):
    print(shell("cmd","overlay","enable-exclusive","--user",0,"--category",overlay),flush=True)
    time.sleep(2)
for label,comp,kind,func in [
    ("Заметки",pkg+"/.MainActivity","notes-evdev",native_swipe),
    ("Заметки",pkg+"/.MainActivity","notes-evdev-retry",native_swipe),
]:
    try:
        ident,(x,y)=open_card(label,comp,kind)
        print(kind,ident,x,y,flush=True)
        if kind=="notes-warm":
            continue
        func(x,y)
        checked.append((kind,finish(kind,ident)))
        if kind.startswith("notes-evdev") and checked[-1][1]:
            break
    except (RuntimeError,s.SubprocessError) as err:
        print(kind,type(err).__name__,str(err),getattr(err,"output",""),flush=True)
        checked.append((kind,False))
        shell("input","keyevent","KEYCODE_HOME")
print(checked,flush=True)
assert any(ok and name.startswith("notes-") for name,ok in checked), "No observed Notes card dismissal"
