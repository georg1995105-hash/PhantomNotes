"""Real signed update smoke test on disposable Android emulator, no personal data."""
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path
import sys

from require_local_release import local_source
PKG = "pro.veor.notes"
ACTIVITY = PKG + "/.MainActivity"
MARKER = "NotesUpgradeProof20261209"
def adb(*args):
    return subprocess.check_output(["adb", *(str(arg) for arg in args)], text=True, timeout=60)
def ui():
    adb("shell", "uiautomator", "dump", "/sdcard/notes-proof.xml")
    return ET.fromstring(adb("shell", "cat", "/sdcard/notes-proof.xml"))
def wait_node(value, prop="text"):
    for _ in range(15):
        try:
            for n in ui().iter("node"):
                if n.get("package") == PKG and n.get(prop) == value:
                    return n
        except (subprocess.SubprocessError, ET.ParseError):
            pass
        time.sleep(1)
    raise AssertionError("Missing UI: " + value)
def wait_open_editor(label):
    # A list row can contain exactly the same text. Require the editor AND
    # its toolbar in one snapshot before sending Back or another input.
    last=None
    for _ in range(15):
        try:
            last=ui()
            nodes=[n for n in last.iter("node") if n.get("package")==PKG]
            field=next((n for n in nodes if n.get("class")=="android.widget.EditText" and n.get("text")==label),None)
            if field is not None and any(n.get("content-desc")=="Готово" and n.get("enabled")=="true" for n in nodes):
                return field
        except (subprocess.SubprocessError, ET.ParseError):
            pass
        time.sleep(.3)
    if last is not None:
        ET.ElementTree(last).write("android-proof/editor-timeout.xml",encoding="utf-8")
    raise AssertionError("Selected note did not open in editor: "+label)

def tap_wide_note_once(label):
    # Wait for the resized display and row to settle, then require a single tap.
    previous=None
    for _ in range(8):
        tree=ui()
        nodes=[n for n in tree.iter("node") if n.get("package")==PKG]
        row=next((n for n in nodes if n.get("text")==label),None)
        if row is not None and any(n.get("content-desc")=="Новая заметка" for n in nodes):
            box=bounds(row)
            if box==previous and box[2]>box[0] and box[3]>box[1]:
                print("Wide row bounds",box,flush=True)
                ET.ElementTree(tree).write("android-proof/wide-before.xml",encoding="utf-8")
                tap(row)
                return
            previous=box
        time.sleep(.3)
    raise AssertionError("Wide note list did not settle")

def wait_formatted_editor():
    for _ in range(15):
        try:
            for n in ui().iter("node"):
                if n.get("package")==PKG and n.get("class")=="android.widget.EditText" and MARKER in n.get("text","") and "────────" in n.get("text",""):
                    return n
        except (subprocess.SubprocessError, ET.ParseError):
            pass
        time.sleep(1)
    raise AssertionError("Formatted note missing original text or inserted divider")
def tap(node):
    a,b,c,d=map(int,re.findall(r"\d+",node.get("bounds","")))
    adb("shell","input","tap",str((a+c)//2),str((b+d)//2))
def bounds(node):
    return tuple(map(int,re.findall(r"\d+",node.get("bounds",""))))
def editor_node():
    for n in ui().iter("node"):
        if n.get("package")==PKG and n.get("class")=="android.widget.EditText" and MARKER in n.get("text",""):
            return n
    raise AssertionError("Note editor not found")
def selection_visible():
    # Android's non-focusable floating toolbar is omitted by uiautomator dump.
    # Inspect actual framebuffer pixels in the note area, not the IME.
    import struct
    raw=subprocess.check_output(["adb","exec-out","screencap"],timeout=20)
    width,height,fmt=struct.unpack_from("<III",raw)
    pixel_bytes=width*height*4
    header=len(raw)-pixel_bytes
    assert fmt in (1,2) and header in (12,16), (width,height,fmt,header)
    band_rows=0; handle_hits=0
    dx=max(1,width//100);dy=max(1,height//500)
    for y in range(int(height*.065),int(height*.29),dy):
        bright=0; blue=0; samples=0
        for x in range(0,width,dx):
            i=header+(y*width+x)*4
            red,green,blue_channel=raw[i:i+3]
            if min(red,green,blue_channel)>175 and max(red,green,blue_channel)-min(red,green,blue_channel)<35:
                bright+=1
            if red>=120 and blue_channel>=200 and blue_channel>red+20 and green>red+8:
                blue+=1
            samples+=1
        if bright>samples*.65:
            band_rows+=1
        if y>height*.12:
            handle_hits+=blue
    return band_rows>=3 or handle_hits>=35
def proof_screen(name):
    with open("android-proof/"+name+".png","wb") as f:
        subprocess.run(["adb","exec-out","screencap","-p"],stdout=f,timeout=15,check=True)
def wait_selection(expected):
    for _ in range(10):
        if selection_visible()==expected:
            return
        time.sleep(.3)
    raise AssertionError("Selection toolbar visible should be " + str(expected))
def long_press_text():
    a,b,c,d=bounds(editor_node())
    x=a+min(70,(c-a)//5);y=b+min(38,(d-b)//4)
    adb("shell","input","swipe",str(x),str(y),str(x),str(y),"850")
    wait_selection(True)
def tap_blank(marker=MARKER):
    a,b,c,d=bounds(wait_node("Добавить разделитель","content-desc"))
    ed=next(n for n in ui().iter("node") if n.get("package")==PKG and n.get("class")=="android.widget.EditText" and marker in n.get("text",""))
    ea,eb,ec,edb=bounds(ed)
    # The note is short; its scroll container has free space just above the toolbar.
    x=(ea+ec)//2;y=max(eb+100,b-90)
    assert y<b,"No free space for outside tap"
    adb("shell","input","tap",str(x),str(y))
def wait_saved_in_editor(marker=MARKER):
    for _ in range(12):
        nodes=list(ui().iter("node"))
        editors=[n for n in nodes if n.get("package")==PKG and n.get("class")=="android.widget.EditText" and marker in n.get("text","")]
        if editors and editors[0].get("focused")=="false" and any(n.get("content-desc")=="Готово" for n in nodes):
            wait_selection(False)
            # Android input method service reports actual IME visibility.
            ime=adb("shell","dumpsys","input_method")
            if re.search(r"\bmInputShown=true\b",ime):
                time.sleep(.25)
                continue
            return
        time.sleep(.25)
    raise AssertionError("Blank tap did not finish editing in the same open note")
def wait_input_resumed(marker):
    for _ in range(12):
        nodes=list(ui().iter("node"))
        active=any(n.get("package")==PKG and n.get("class")=="android.widget.EditText" and marker in n.get("text","") and n.get("focused")=="true" for n in nodes)
        if active and re.search(r"\bmInputShown=true\b",adb("shell","dumpsys","input_method")):
            return
        time.sleep(.3)
    raise AssertionError("Second blank tap did not restore focused editor and visible keyboard")
def tap_line_end(marker=MARKER):
    ed=next(n for n in ui().iter("node") if n.get("class")=="android.widget.EditText" and marker in n.get("text",""))
    a,b,c,d=bounds(ed)
    adb("shell","input","tap",str(c-12),str(b+min(32,(d-b)//5)))
def installed(code, name):
    out=adb("shell","dumpsys","package",PKG)
    assert re.search(r"\bversionCode="+str(code)+r"\b",out),out[:1000]
    assert re.search(r"\bversionName="+re.escape(name)+r"\b",out),out[:1000]

def verify_note_pin():
    marker = "PrivateNotePinProof"
    def submit(prompt, digits, action):
        wait_node(prompt)
        field = wait_node("PIN-код", "content-desc")
        assert field.get("password") == "true", "PIN must be masked"
        tap(field)
        adb("shell", "input", "text", digits)
        button = wait_node("android:id/button1", "resource-id")
        assert button.get("text", "").casefold() == action.casefold()
        tap(button)

    def locked_row():
        for _ in range(12):
            tree = ui()
            for node in tree.iter("node"):
                if node.get("package")==PKG and node.get("text","").endswith("Защищённая заметка"):
                    assert marker not in ET.tostring(tree, encoding="unicode"), "Note preview leaked"
                    return node
            time.sleep(.5)
        raise AssertionError("Locked note missing")

    def open_locked():
        row = locked_row()
        tap(row)
        wait_node("Введите PIN-код")

    adb("shell", "am", "force-stop", PKG)
    adb("shell", "am", "start", "-W", "-n", ACTIVITY, "-a", "android.intent.action.SEND",
        "-t", "text/plain", "--es", "android.intent.extra.TEXT", marker)
    wait_open_editor(marker)
    tap(wait_node("Действия", "content-desc"))
    tap(wait_node("Установить PIN-код"))
    submit("Придумайте PIN-код", "0428", "Далее")
    submit("Повторите PIN-код", "0428", "Сохранить")
    locked_row()
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    open_locked()
    if int(sys.argv[6]) >= 35:
        field = wait_node("PIN-код", "content-desc")
        assert field.get("password") == "true"
        tap(field)
        adb("shell", "input", "text", "042")
        tree = ui()
        assert marker not in ET.tostring(tree, encoding="unicode")
        assert not any(n.get("resource-id")=="android:id/button1" for n in tree.iter("node"))
        assert any(n.get("content-desc")=="PIN-код" and n.get("focused")=="true" for n in tree.iter("node"))
        assert not any(n.get("text")=="Неверный PIN-код" for n in tree.iter("node"))
        adb("shell", "input", "text", "9")
        wait_node("Неверный PIN-код")
        field = wait_node("PIN-код", "content-desc")
        assert field.get("focused")=="true" and not field.get("text")
        adb("shell", "input", "text", "0428")
    else:
        submit("Введите PIN-код", "0429", "Открыть")
        wait_node("Неверный PIN-код")
        submit("Введите PIN-код", "0428", "Открыть")
    wait_open_editor(marker)
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    time.sleep(2)
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    open_locked()
    print("PIN persisted, hid preview, rejected wrong code, opened with leading zero and relocked on Home.")
    if int(sys.argv[6]) >= 36:
        tap(wait_node("PIN-код", "content-desc"))
        adb("shell", "input", "text", "0428")
        wait_open_editor(marker)
        tap(wait_node("Действия", "content-desc"))
        tap(wait_node("Снять защиту"))
        field = wait_node("PIN-код", "content-desc")
        assert field.get("password") == "true"
        wait_node("Снять защиту")
        assert not any(n.get("resource-id") == "android:id/button1" for n in ui().iter("node"))
        tap(field)
        adb("shell", "input", "text", "0429")
        wait_node("Неверный PIN-код")
        adb("shell", "input", "text", "0428")
        wait_node("Новая заметка", "content-desc")
        wait_node(marker)
        adb("shell", "am", "force-stop", PKG)
        adb("shell", "am", "start", "-W", "-n", ACTIVITY)
        tap(wait_node(marker))
        wait_open_editor(marker)
        print("Wrong PIN rejected; fourth correct digit removed protection and note reopened without PIN.")

def verify_typing_and_exit():
    marker = "TypingProof"
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "am", "start", "-W", "-n", ACTIVITY, "-a", "android.intent.action.SEND",
        "-t", "text/plain", "--es", "android.intent.extra.TEXT", marker)
    wait_open_editor(marker)
    tap_blank(marker)
    wait_input_resumed(marker)
    adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
    adb("shell", "input", "text", "Pause")
    time.sleep(1)
    wait_open_editor(marker + "Pause")
    # Kill without leaving the editor so that a lifecycle flush cannot hide a missed autosave.
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    tap(wait_node(marker + "Pause"))
    wait_open_editor(marker + "Pause")
    tap_blank(marker)
    wait_input_resumed(marker)
    adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
    # Capture the button before typing the suffix. A UI dump between typing and
    # exiting would let the debounce timer fire and mask a missing final save.
    a,b,c,d = bounds(wait_node("Готово", "content-desc"))
    adb("shell", f"input text End && input tap {(a+c)//2} {(b+d)//2}")
    wait_node("Новая заметка", "content-desc")
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    tap(wait_node(marker + "PauseEnd"))
    wait_open_editor(marker + "PauseEnd")
    print("Typing through autosave and immediate exit preserved the complete note after restart.")

PHOTO_MARKER = "NotesPhotoBeforeUpgrade"

def share_test_photo(marker):
    """Send an actual MediaStore URI. Remove the source once the private copy exists."""
    import struct
    import uuid
    import zlib

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    # Two distinct color blocks make an empty card or a filename impossible to pass.
    row = b"\0" + bytes((240, 32, 188)) * 120 + bytes((32, 236, 104)) * 120
    png = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 240, 140, 8, 2, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(row * 140)) + chunk(b"IEND", b""))
    name = "NotesProbe" + uuid.uuid4().hex + ".png"
    collection = "content://media/external_primary/images/media"
    adb("shell", "content", "insert", "--uri", collection, "--bind", "_display_name:s:" + name,
        "--bind", "mime_type:s:image/png")
    result = adb("shell", "content", "query", "--uri", collection, "--projection", "_id",
                 "--where", "\"_display_name='" + name + "'\"")
    ids = re.findall(r"_id=(\d+)", result)
    assert len(ids) == 1, "Could not create one synthetic MediaStore image: " + result
    uri = collection + "/" + ids[0]
    try:
        subprocess.run(["adb", "shell", "-T", "content", "write", "--uri", uri],
                       input=png, check=True, timeout=30)
        assert subprocess.check_output(["adb", "exec-out", "content", "read", "--uri", uri],
                                       timeout=30) == png, "MediaStore changed the test image"
        adb("shell", "am", "start", "-W", "-n", ACTIVITY, "-a", "android.intent.action.SEND",
            "--grant-read-uri-permission", "-d", uri, "-t", "image/png",
            "--eu", "android.intent.extra.STREAM", uri, "--es", "android.intent.extra.TEXT", marker)
        wait_open_editor(marker)
        wait_node("Действия с фото", "content-desc")
    finally:
        adb("shell", "content", "delete", "--uri", uri)

def photo_pixels(box=None):
    """Require the actual left/right pattern, not a clickable image with no bitmap."""
    import struct
    raw = subprocess.check_output(["adb", "exec-out", "screencap"], timeout=20)
    width, height, fmt = struct.unpack_from("<III", raw)
    header = len(raw) - width * height * 4
    assert fmt in (1, 2) and header in (12, 16, 20), (width, height, fmt, header)
    left, top, right, bottom = box or (0, 0, width, height)
    step = max(1, width // 120)
    middle = (left + right) // 2
    hits = 0
    for y in range(top, bottom, step):
        for x in range(left, middle, step):
            i = header + (y * width + x) * 4
            j = header + (y * width + right - 1 - (x - left)) * 4
            r, g, b = raw[i:i + 3]
            rr, gg, bb = raw[j:j + 3]
            if r > 210 and g < 65 and 155 < b < 220 and rr < 65 and gg > 205 and 70 < bb < 140:
                hits += 1
                if hits >= 100:
                    return True
    return False

def verify_photo_pixels(name, box=None):
    for _ in range(12):
        if photo_pixels(box):
            proof_screen(name)
            return
        time.sleep(.25)
    raise AssertionError("Missing real photo pixels: " + name)

def verify_upgraded_photo():
    # A photo saved by the previous APK must render after a cold upgrade.
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    tap(wait_node(PHOTO_MARKER))
    wait_open_editor(PHOTO_MARKER)
    card = wait_node("Открыть фото", "content-desc")
    verify_photo_pixels("photo-upgraded", bounds(card))
    tap(card)
    wait_node("Закрыть фото", "content-desc")
    verify_photo_pixels("photo-fullscreen")
    tap(wait_node("Закрыть фото", "content-desc"))

HTML_MARKER = "NotesExistingHtmlBeforeUpgrade"

def seed_existing_html(previous_code):
    # Real SEND import with the previously released APK. Only the test's
    # unique synthetic source is removed, so the upgrade must use its copy.
    from test_personal_html_android import local_html, page_visible
    with local_html() as (name, uri):
        adb("shell", "am", "start", "-W", "-n", ACTIVITY, "-a", "android.intent.action.SEND",
            "--grant-read-uri-permission", "-t", "text/html", "--eu", "android.intent.extra.STREAM", uri,
            "-d", uri, "--es", "android.intent.extra.SUBJECT", HTML_MARKER)
        if previous_code >= 73:
            page_visible("personal-full-baseline-import")
            tap(wait_node("Назад к заметкам", "content-desc"))
        else:
            wait_open_editor(HTML_MARKER)
            wait_node(name)
            tap(wait_node("Готово", "content-desc"))
        wait_node("Новая заметка", "content-desc")
    # Confirm a cold reopen on the baseline after removing the source.
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    tap(wait_node(HTML_MARKER))
    if previous_code >= 73:
        page_visible("personal-full-baseline-reopen")
    else:
        wait_open_editor(HTML_MARKER)
        wait_node(name)
    print("Baseline: existing HTML attachment persisted without its synthetic source.", flush=True)


def verify_existing_html_after_update():
    from test_personal_html_android import page_visible
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    tap(wait_node(HTML_MARKER))
    page_visible("personal-existing-html-after-signed-update")
    tap(wait_node("Назад к заметкам", "content-desc"))
    wait_node("Новая заметка", "content-desc")
    print("PASS signed upgrade: existing HTML attachment renders and accepts taps without reimport.", flush=True)


def verify_imported_photo():
    # Here renderFiles runs AFTER the editor was attached, with no scroll gesture.
    marker = "NotesPhotoAfterUpgrade"
    share_test_photo(marker)
    card = wait_node("Открыть фото", "content-desc")
    verify_photo_pixels("photo-imported", bounds(card))
    tap(wait_node("Готово", "content-desc"))
    tap(wait_node(marker))
    wait_open_editor(marker)
    verify_photo_pixels("photo-reopened", bounds(wait_node("Открыть фото", "content-desc")))
    print("Photo pixels verified on upgrade, fullscreen, import and reopen.", flush=True)

def wait_space_tile(title, scroll=False):
    # The second row can be below the fold on a short display. Scroll only the grid.
    for _ in range(10):
        try:
            tree=ui()
            grid=next((n for n in tree.iter("node") if n.get("package")==PKG
                       and n.get("class")=="android.widget.GridView"),None)
            if grid is not None:
                for node in grid.iter("node"):
                    if node.get("text")==title or node.get("content-desc","").startswith(title+", "):
                        return node
                if scroll and grid.get("scrollable")=="true":
                    left,top,right,bottom=bounds(grid)
                    x=str((left+right)//2)
                    dy=(bottom-top)//4
                    adb("shell","input","swipe",x,str(bottom-dy),x,str(top+dy),"350")
        except (subprocess.SubprocessError, ET.ParseError):
            pass
        time.sleep(.3)
    raise AssertionError("Missing Space category tile: "+title)

def verify_space_home():
    # «По папкам» is a separate header action, not an item in the category grid.
    first=("Фото","Видео","APK","Архивы","PDF")
    second=("Markdown","HTML","Документы","Аудио","Другие")
    kinds=set(first+second)

    def home_snapshot(folded, expected_page=None):
        target="Показать все папки" if folded else "Свернуть папки"
        grades=(first,) if folded else (first,second)
        last=None
        for _ in range(10):
            try:
                tree=ui()
            except (subprocess.SubprocessError,ET.ParseError):
                continue
            notes=[n for n in tree.iter("node") if n.get("package")==PKG]
            grid=next((n for n in notes if n.get("class")=="android.widget.GridView"),None)
            folders=[n for n in notes if n.get("content-desc")=="По папкам" and
                     n.get("clickable")=="true" and n.get("enabled")=="true"]
            fold=next((n for n in notes if n.get("content-desc")==target),None)
            if grid is None or len(folders)!=1 or fold is None:
                time.sleep(.25);continue
            children=set(grid.iter("node"))
            folder=folders[0]
            if folder in children:
                raise AssertionError("Folder action became a category tile")
            pagination=[(n,re.fullmatch(r"Страница (\d+) из (\d+)",n.get("content-desc","")))
                        for n in children]
            pages=[tuple(map(int,m.groups())) for _,m in pagination if m]
            page=pages[0] if len(pages)==1 else None
            if len(pages)>1 or (expected_page is not None and (page is None or page[0]!=expected_page)):
                time.sleep(.25);continue
            rows={}
            grid_left,grid_top,grid_right,grid_bottom=bounds(grid)
            for n in children:
                name,sep,count=n.get("content-desc","").partition(", ")
                if not sep or name not in kinds or not re.fullmatch(r"\d+ файл(?:а|ов)?",count):
                    continue
                x,y,right,bottom=bounds(n)
                if not (grid_left<=x<right<=grid_right and grid_top<=y<bottom<=grid_bottom):
                    continue
                rows.setdefault(y,[]).append((x,right,name))
            aligned=[sorted(rows[y]) for y in sorted(rows)]
            values=[tuple(name for _,_,name in row) for row in aligned]
            last=(target,page,values)
            if len(values)!=len(grades) or not values[0] or bounds(folder)[3]>min(rows):
                time.sleep(.25);continue
            if any(row[i][1]>row[i+1][0] for row in aligned for i in range(len(row)-1)):
                raise AssertionError("Category tiles overlap horizontally")
            if len(aligned)==2 and ([p[:2] for p in aligned[0]]!=[p[:2] for p in aligned[1]]):
                raise AssertionError("Category columns are not aligned across both rows")
            start=first.index(values[0][0]) if values[0][0] in first else -1
            if start<0 or any(seq!=order[start:start+len(values[0])] for order,seq in zip(grades,values)):
                time.sleep(.25);continue
            if page is None and (start!=0 or tuple(values)!=grades):
                time.sleep(.25);continue
            if page is not None and not 1<=page[0]<=page[1]<=len(first):
                raise AssertionError("Invalid visible category pager: "+str(page))
            return values,page,folder,fold
        try:proof_screen("space-categories-layout-diagnostic")
        except (OSError,subprocess.SubprocessError):pass
        raise AssertionError("Unexpected category geometry: "+str(last))

    expanded,page,folder,fold=home_snapshot(False)
    proof_screen("space-categories")
    if page is not None:
        assert page[0]==1
        visited=list(expanded[0]+expanded[1])
        for number in range(2,page[1]+1):
            next_page=wait_node("Следующие категории","content-desc")
            assert next_page.get("enabled")=="true"
            tap(next_page)
            rows,_,_,_=home_snapshot(False,number)
            visited.extend(rows[0]+rows[1])
        assert len(visited)==len(kinds) and set(visited)==kinds, visited
        assert wait_node("Следующие категории","content-desc").get("enabled")=="false"
        for number in range(page[1]-1,0,-1):
            prev=wait_node("Предыдущие категории","content-desc")
            assert prev.get("enabled")=="true"
            tap(prev)
            _,_,folder,fold=home_snapshot(False,number)

    tap(fold)
    _,_,folder,fold=home_snapshot(True)
    proof_screen("space-categories-folded")
    tap(fold)
    _,_,folder,_=home_snapshot(False)

    tap(folder)
    wait_node("Папки")
    wait_space_tile("Download",scroll=True)
    adb("shell","input","keyevent","KEYCODE_BACK")
    home_snapshot(False)
    tap(wait_space_tile("APK",scroll=True))
    wait_node("Категории")
    wait_node("APK")
    adb("shell","input","keyevent","KEYCODE_BACK")
    home_snapshot(False)
    print("Space category cards, separate folder action, APK navigation and folding PASS.",flush=True)

def verify_local_space():
    """Only on the same disposable emulator used for the real signed upgrade."""
    assert re.fullmatch(r"emulator-[0-9]+", adb("get-serialno").strip()), "Refusing a physical device"
    assert (adb("shell","getprop","ro.kernel.qemu").strip()=="1" or
            adb("shell","getprop","ro.boot.qemu").strip()=="1"), "Not an Android emulator"
    # The -g install of the previous release granted runtime permissions.
    # This profile must work with notifications denied; no automatic prompt.
    adb("shell", "pm", "revoke", PKG, "android.permission.POST_NOTIFICATIONS")
    adb("shell", "am", "force-stop", PKG)
    service = PKG + "/.SpaceService"

    def service_state():
        out=adb("shell","dumpsys","activity","services",service)
        matches=list(re.finditer(r"(?m)^[ \t]*\*? ?ServiceRecord\{([^\s]+)[^\n]*?"+re.escape(service)+r"(?:\s|[}\n])",out))
        if not matches:
            return False,None
        if len(matches)!=1:
            raise AssertionError("Multiple Notes service records")
        m=matches[0]
        record=out[m.end():].split("\n\n",1)[0]
        foreground=re.search(r"\bisForeground=true\b[^\n]*\bforegroundId=410\b",record) is not None
        process=re.search(r"\bapp=ProcessRecord\{[^\s]+ (\d+):"+re.escape(PKG)+r"(?:/|[ \t])",record)
        return True,(m.group(1),process[1]) if foreground and process is not None else None

    def wait_service(active, token=None):
        confirmed=0
        for _ in range(35):
            exists,identity=service_state()
            ok=bool(identity) and (token is None or token==identity) if active else not exists
            confirmed=confirmed+1 if ok else 0
            if confirmed>=3:
                return identity
            time.sleep(.25)
        raise AssertionError("Expected "+("same " if token is not None else "")+
                             ("live Notes foreground service" if active else "no Notes service"))

    def stays_off(seconds=10):
        deadline=time.monotonic()+seconds
        while True:
            if service_state()[0]:
                raise AssertionError("Exchange started again after OFF")
            if time.monotonic()>=deadline:
                return
            time.sleep(.25)

    def open_space():
        adb("shell", "am", "start", "-W", "-n", ACTIVITY)
        tap(wait_node("Устройства" if int(sys.argv[6]) == 73 else "Пространство", "content-desc"))
        wait_node("Пространство")
        wait_service(False)

    def devices():
        tap(wait_node("Мои устройства", "content-desc"))
        wait_node("Мои устройства")

    def background(checked):
        for _ in range(10):
            matching=[n for n in ui().iter("node") if n.get("package")==PKG
                      and n.get("class")=="android.widget.Switch"
                      and n.get("content-desc")=="Обмен в фоне"]
            if len(matching)==1 and matching[0].get("checkable")=="true" and matching[0].get("checked")==str(checked).lower():
                return matching[0]
            time.sleep(.25)
        raise AssertionError("Expected one native background switch: "+str(checked))

    def save_evidence(label, tree, error):
        # Only called after the pairing activity closed; no QR is captured.
        prefix=Path("android-proof/"+label)
        if tree is not None:
            ET.ElementTree(tree).write(prefix.with_suffix(".xml"),encoding="utf-8")
        if error is not None:
            prefix.with_suffix(".txt").write_text(str(error),encoding="utf-8")
        try:proof_screen(label)
        except (OSError,subprocess.SubprocessError):pass

    def display_size():
        size=re.findall(r"(\d+)x(\d+)",adb("shell","wm","size"))
        if not size:raise AssertionError("No emulator display size")
        return tuple(map(int,size[-1]))

    def current_notes_task(allow_main=False):
        # ActivityRecord identifies the actual foreground task, unlike affinity
        # labels and raw Recents rank (which can include launcher/hidden tasks).
        out=adb("shell","dumpsys","activity","activities")
        component=re.escape(PKG)+r"/(?:[.]|"+re.escape(PKG)+r"[.])"
        component+=r"(?:SpaceDevices|MainActivity)" if allow_main else "SpaceDevices"
        resumed=r"(?m)^[ \t]*(?:topResumedActivity|mResumedActivity|ResumedActivity)\s*[:=][ \t]*"
        match=set(re.findall(resumed+r"ActivityRecord\{[^\n]*?"+component+r"[ \t]+t(\d+)\b",out))
        if len(match)!=1:
            raise AssertionError("Could not verify the exact resumed Notes SpaceDevices task before Home")
        return int(match.pop())

    def recents():
        # Raw '* Recent #...' entries are authoritative for removal. Use
        # Visible recent task ordering for locating the first displayed card.
        out=adb("shell","dumpsys","activity","recents")
        lines=re.findall(r"(?m)^[ \t]*\*?[ \t]*Recent #(\d+):[ \t]*Task\{([^\n]*)",out)
        raw={}
        for rank,record in lines:
            identity=re.search(r"(?:\bid=|#)(\d+)\b",record)
            kind=re.search(r"\btype=([a-z]+)\b",record)
            is_notes=bool(re.search(r"(?<![\w.])"+re.escape(PKG)+r"(?![\w.])",record))
            if identity:raw[int(rank)]=(int(identity[1]),kind[1] if kind else "?",is_notes)
        visible={}
        # ActivityManager.RecentTaskInfo.dump() prints persistent ID as
        # "id=N userId=..." on the next line on API36. Accept taskId too.
        rank=None
        for line in out.splitlines():
            section=re.match(r"^\s*\*?\s*RecentTaskInfo #(\d+):(.*)$",line)
            if section:rank=int(section[1])
            elif not line.strip():rank=None;continue
            if rank is None:continue
            row=section[2] if section else line
            found=re.match(r"^\s*(?:taskId|id)=(\d+)\b",row)
            if found:
                visible[rank]=int(found[1]);rank=None
        if not raw and not visible and not re.search(r"(?m)^[ \t]*\(nothing\)[ \t]*$",out):
            raise AssertionError("Could not parse Android Recents task IDs")
        return raw,visible

    def shell(*args): return adb("shell",*args)
    proof=Path("android-proof")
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
            except subprocess.CalledProcessError as err:
                print("ADB reconnect:",(err.output or "").strip(),flush=True)
            time.sleep(1)
        raise RuntimeError("The booted emulator did not reconnect with the expected ADB identity")

    def prepare_virtual_recents():
        if not re.fullmatch(r"emulator-\d+",adb("get-serialno").strip()) or not any(shell("getprop",key).strip()=="1" for key in ("ro.kernel.qemu","ro.boot.qemu")):
            raise AssertionError("Native Recents test requires a disposable emulator")
        await_device()
        try:adb("root")
        except subprocess.CalledProcessError:pass # May disconnect while adbd restarts.
        await_device(require_root=True)
        for scale in ("window_animation_scale","transition_animation_scale","animator_duration_scale"):
            shell("settings","put","global",scale,"1")
        overlay="com.android.internal.systemui.navbar.threebutton"
        assert overlay in shell("cmd","overlay","list","--user",0)
        shell("cmd","overlay","enable-exclusive","--user",0,"--category",overlay)
        time.sleep(2)


    def swipe_away_notes(token, identity):
        # Pixel-style AVD, no physical gesture assumptions. A task may coexist
        # with other Notes/Settings tasks; only the resumed ID may disappear.
        home=adb("shell","cmd","package","resolve-activity","--brief","-a","android.intent.action.MAIN",
                 "-c","android.intent.category.HOME").strip().splitlines()[-1].split("/")[0]
        if not re.fullmatch(r"[a-z][\w]*(?:\.[\w]+)+",home):
            raise AssertionError("Could not resolve the emulator launcher for Recents")
        allowed={home,"com.android.launcher3","com.google.android.apps.nexuslauncher","com.android.systemui"}
        # The caller already verified that Home preserves the service.
        for _ in range(12):
            activities=adb("shell","dumpsys","activity","activities")
            if re.search(r"(?m)^\s*(?:topResumedActivity|mResumedActivity|ResumedActivity)\s*[:=].*?"+re.escape(home)+r"/",activities):
                break
            time.sleep(.25)
        else:
            raise AssertionError("Home did not settle to the launcher before Recents")
        adb("shell","am","start","-W","-a","android.intent.action.MAIN",
            "-c","android.intent.category.LAUNCHER","-n",ACTIVITY)
        for _ in range(12):
            try:launched=current_notes_task(allow_main=True)
            except AssertionError:time.sleep(.25);continue
            if launched==identity:break
            raise AssertionError(f"Launcher reopened task {launched}, not Notes task {identity}")
        else:
            raise AssertionError("Could not resume the exact Notes task before Recents verification")
        wait_service(True,token)
        adb("shell","input","keyevent","KEYCODE_APP_SWITCH")
        w,h=display_size()
        error=tree=None
        raw=visible={}
        def fail(reason):
            evidence=f"{reason}; target={identity}; raw rank->(task,type,isNotes)={raw}; visible rank->task={visible}"
            if error is not None:evidence+="; last UI error="+type(error).__name__
            save_evidence("space-local-recents-diagnostic",tree,evidence)
            raise AssertionError(evidence)
        # A second gesture is allowed only after re-identifying the exact
        # task and confirming the original service. It never replaces removal
        # with force-stop/ADB task commands or skips the notification test.
        for gesture_attempt in range(2):
            wait_service(True,token)
            for attempt in range(14):
                try:
                    raw,visible=recents()
                    tree=ui()
                except (subprocess.SubprocessError,ET.ParseError,AssertionError) as err:
                    error=err;time.sleep(.3);continue
                if not any(n.get("resource-id","").endswith(":id/overview_panel") for n in tree.iter("node")):
                    if attempt==2:
                        buttons=[n for n in tree.iter("node") if n.get("resource-id","")=="com.android.systemui:id/recent_apps" and n.get("clickable")=="true"]
                        if len(buttons)==1:tap(buttons[0])
                    time.sleep(.3);continue
                if identity not in {entry[0] for entry in raw.values()}|set(visible.values()):
                    time.sleep(.3);continue
                # Published visible ranking ignores non-app launcher's internal
                # tasks. Older dumps omit it, so use standard app task rank then.
                app_rank=sorted((rank,entry[0]) for rank,entry in raw.items() if entry[1] in ("standard","?"))
                first=visible[min(visible)] if visible else app_rank[0][1] if app_rank else None
                quickstep_ids={"snapshot","task_view","task_thumbnail","task_view_container","task_container"}
                quickstep_classes=("TaskView","TaskThumbnailView","TaskThumbnailViewDeprecated")
                valid={}
                for n in tree.iter("node"):
                    if n.get("package") not in allowed:continue
                    rid=n.get("resource-id","").partition(":id/")[2]
                    tag=" ".join(n.get(k,"") for k in ("text","content-desc")).casefold()
                    name=bool(re.search(r"(?<!\w)заметки(?!\w)",tag))
                    preview=rid in quickstep_ids or n.get("class","").endswith(quickstep_classes)
                    if not (preview or name):continue
                    box=bounds(n)
                    if len(box)!=4:continue
                    x,y,xx,yy=box
                    if not (w*.32<=xx-x<=w*.95 and h*.22<=yy-y<=h*.88 and y<h*.60 and yy>h*.25):continue
                    centered=x<w*.50<xx
                    # A label is corroborative, not a way to guess between
                    # multiple tasks of the same app.
                    notes_ids={entry[0] for entry in raw.values() if entry[2]}
                    named=name and (not notes_ids or notes_ids=={identity})
                    if not (named or (first==identity and centered and preview)):continue
                    score=(not named,abs(x+xx-w),(xx-x)*(yy-y))
                    valid[box]=min(score,valid.get(box,score))
                if valid:
                    x,y,xx,yy=min(valid,key=lambda box:valid[box])
                    x=(x+xx)//2
                    start_y=yy-max(8,(yy-y)//100)
                    print(f"Recents task {identity}: native swipe from ({x},{start_y}), attempt {gesture_attempt+1}",flush=True)
                    native_swipe(x,start_y)
                    break
                time.sleep(.3)
            else:
                fail("Could not locate the Notes preview in the actual launcher Recents UI")
            gone=0
            for _ in range(25):
                try:raw,visible=recents()
                except (subprocess.SubprocessError,AssertionError) as err:
                    error=err;gone=0;time.sleep(.25);continue
                remaining={entry[0] for entry in raw.values()}|set(visible.values())
                gone=gone+1 if identity not in remaining else 0
                if gone>=3:
                    try:wait_service(True,token)
                    except AssertionError as err:
                        error=err;fail("Exact Notes task was removed but original foreground service did not survive")
                    print(f"Notes task {identity} removed by Recents swipe with original foreground service alive.",flush=True)
                    return
                time.sleep(.25)
        try:tree=ui()
        except (subprocess.SubprocessError,ET.ParseError) as err:error=err
        fail("The swipe did not remove the exact resumed Notes task")

    def notification_posted():
        out=adb("shell","dumpsys","notification")
        header=re.search(r"(?m)^[ \t]*Notification List:[ \t]*$",out)
        if header is None:return False
        active=re.split(r"\n[ \t]*\n",out[header.end():].lstrip("\n"),maxsplit=1)[0]
        records=re.findall(r"(?m)^[ \t]*NotificationRecord\([^\n]*",active)
        return any(re.search(r"\bpkg="+re.escape(PKG)+r"(?=\s|,|\))",line)
                   and re.search(r"\bid=410\b",line) for line in records)

    def stop_from_shade(token):
        # Require the posted FGS notification and its visible action. Never
        # fake the intent, open app settings, or tap a similarly named action.
        for _ in range(20):
            if notification_posted():break
            time.sleep(.25)
        else:
            raise AssertionError("Missing Notes notification 410 from active list")
        wait_service(True,token)
        def labels(n):
            return [re.sub(r"\s+"," ",n.get(k,"")).strip().casefold() for k in ("text","content-desc")]
        def open_notifications():
            # Reset a possible full Quick Settings panel. Never pull it
            # farther down to look for a notification.
            adb("shell","cmd","statusbar","collapse")
            time.sleep(.65)
            adb("shell","cmd","statusbar","expand-notifications")
        expanded=set()
        remote={"android","com.android.systemui",PKG}
        record_ids={"expanded","expandable_notification_row","expandableNotificationRow","status_bar_latest_event_content",
                    "notification_content","notification_main_column","notification_row",
                    "notification_action_list_margin_target"}
        action_ids={"actions","action0","action1","action2","notification_action_list_margin_target"}
        width,height=display_size()
        open_notifications()
        saw_stack=False
        saw_notes=False
        tree=error=None
        for attempt in range(15):
            try:tree=ui()
            except (subprocess.SubprocessError,ET.ParseError) as err:
                error=err;time.sleep(.3);continue
            # Android 36 may keep the quick-settings scroll-view in the
            # normal notification shade too. Use the actual SystemUI stack
            # and its descendants, not focus names or generic QS containers.
            stacks=[n for n in tree.iter("node") if n.get("package")=="com.android.systemui"
                    and n.get("resource-id")=="com.android.systemui:id/notification_stack_scroller"]
            if len(stacks)!=1:
                if attempt in (2,5):open_notifications()
                time.sleep(.35);continue
            stack=stacks[0]
            saw_stack=True
            nodes=[n for n in stack.iter("node") if n.get("package") in remote]
            matches=[n for n in nodes if "обмен в фоне" in labels(n)]
            # Prefer the exact rendered template title over an aggregate
            # accessibility label on the same notification.
            matches=[n for n in matches if n.get("resource-id","").endswith(":id/title")] or matches
            if len(matches)!=1:
                brightness=any(n.get("resource-id")=="com.android.systemui:id/brightness_slider"
                               for n in tree.iter("node"))
                if brightness and attempt in (2,5,8):
                    open_notifications()
                elif not brightness and attempt in (3,6,9):
                    adb("shell","input","swipe",width//2,int(height*.80),width//2,int(height*.44),400)
                time.sleep(.35);continue
            saw_notes=True
            title=matches[0]
            parents={child:parent for parent in tree.iter() for child in parent}
            row=title
            for _ in range(8):
                row=parents.get(row)
                if row is None or row is stack or row.get("package") not in remote:break
                if row.get("resource-id","").partition(":id/")[2] not in record_ids:continue
                children=[n for n in row.iter("node") if n.get("package") in remote]
                # Android may omit row IDs; do not broaden to the stack or
                # a container with any other notification title.
                titles=[n for n in children if n.get("resource-id","").endswith(":id/title") and n.get("text")]
                if any(n is not title and "обмен в фоне" not in labels(n) for n in titles):break
                stops=[n for n in children if "отключить" in labels(n) and n.get("clickable")=="true"
                       and n.get("enabled")=="true" and n.get("resource-id","").partition(":id/")[2] in action_ids]
                if len(stops)==1:
                    if not notification_posted() or service_state()!=(True,token):
                        raise AssertionError("Notes foreground notification changed before the click")
                    save_evidence("space-local-notification-native-off-before",tree,None)
                    tap(stops[0])
                    wait_service(False)
                    adb("shell","cmd","statusbar","collapse")
                    print("Native Notes notification OFF action removed the live foreground service.",flush=True)
                    return
                expand=next((n for n in children
                             if (re.search(r"/(?:notification_?)?expand_?button$",n.get("resource-id",""),re.I)
                                 or any(v.startswith(("expand","развернуть")) for v in labels(n)))
                             and n.get("bounds") not in expanded and n.get("enabled")=="true"
                             and not any("collapse" in v or "свернуть" in v for v in labels(n))),None)
                if expand is not None:
                    expanded.add(expand.get("bounds"))
                    tap(expand)
                    break
            time.sleep(.35)
        save_evidence("space-local-notification-stop-diagnostic",tree,error)
        if not saw_stack:
            raise AssertionError("SystemUI never showed the notification stack")
        if not saw_notes:
            raise AssertionError("Active Notes notification 410 did not appear in the visible stack")
        raise AssertionError("Visible Notes notification row had no usable native OFF action")

    if int(sys.argv[6]) >= 62:
        prepare_virtual_recents()
    open_space()
    devices()
    add_device="Добавить устройство" if int(sys.argv[6])>=75 else "Показать QR"
    wait_node(add_device)
    wait_service(False)
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    # Seed only an ordinary synthetic file and use the exact Android AppOps
    # state read by the product. This is not a request from the application.
    target = "/sdcard/Download/NotesUpgradeProof/NotesUpgradeProof.md"
    adb("shell", "mkdir", "-p", "/sdcard/Download/NotesUpgradeProof")
    fixture = Path("android-proof/NotesUpgradeProof.md")
    fixture.write_text("NotesSpaceCatalogProof", encoding="utf-8")
    adb("push", str(fixture), target)
    adb("shell", "appops", "set", "--uid", PKG, "MANAGE_EXTERNAL_STORAGE", "allow")
    adb("shell", "am", "force-stop", PKG)
    open_space()
    verify_space_home()
    tap(wait_node("Все файлы"))
    file_row = wait_space_tile("NotesUpgradeProof.md",scroll=True)
    tap(file_row)
    wait_node("Закрыть просмотр", "content-desc")
    wait_node("NotesSpaceCatalogProof")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    wait_space_tile("NotesUpgradeProof.md",scroll=True)
    wait_service(False)
    proof_screen("space-local-file-no-exchange")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    wait_node("Все файлы")
    devices()
    tap(wait_node(add_device))
    # Do not dump or save the pairing QR; only check the foreground activity.
    for _ in range(20):
        activities = adb("shell", "dumpsys", "activity", "activities")
        if any(re.search(r"(?:mResumedActivity:|topResumedActivity[=:])",line) and PKG+"/.SpacePair" in line for line in activities.splitlines()):
            break
        time.sleep(.25)
    else:
        raise AssertionError("Native pairing invitation did not open")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    wait_node("Мои устройства")
    wait_service(True)

    if int(sys.argv[6]) >= 62:
        cta=wait_node("Разрешить уведомление")  # Explicit CTA, not a blocking OS popup.
        assert cta.get("enabled")=="true" and cta.get("clickable")=="true"
        tap(background(True))
        background(False)
        wait_service(False)
        adb("shell", "pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS")
        adb("shell", "am", "force-stop", PKG)
        open_space()
        devices()
        tap(background(False))
        background(True)
        token=wait_service(True)
        identity=current_notes_task()
        adb("shell","input","keyevent","KEYCODE_HOME")
        wait_service(True,token)
        swipe_away_notes(token,identity)
        stop_from_shade(token)
        stays_off(10)
        open_space()
        devices()
        background(False)
        wait_service(False)
        # Verify the OFF state survives process death, not just widget redraw.
        adb("shell", "am", "force-stop", PKG)
        open_space()
        devices()
        background(False)
        wait_service(False)
    else:
        tap(wait_node("Приостановить обмен"))
        wait_node("Возобновить обмен")
        wait_service(False)

    adb("shell", "am", "force-stop", PKG)
    open_space()
    tap(wait_node("Все файлы"))
    wait_space_tile("NotesUpgradeProof.md",scroll=True)
    assert adb("shell","cat",target) == "NotesSpaceCatalogProof"
    wait_service(False)
    proof_screen("space-local-exchange-off-after-restart")
    print("PASS local Space: opt-in and stop without required notification permission, no default exchange, ordinary file survived.",flush=True)

BASELINE_PREFERENCES_VERSION = "1.5.31"
BASELINE_PREFERENCES_CODE = 75
PROOF_THEME = "Слива"
DEFAULT_THEME = "Графит"
PROOF_START_TAB = "Ссылки"
DEFAULT_START_TAB = "Заметки"


def check_upgrade_fixture_tab(label):
    for _ in range(15):
        try:
            nodes = tuple(n for n in ui().iter("node") if n.get("package") == PKG)
            nav = next((n for n in nodes if n.get("content-desc") == label
                        and n.get("selected") == "true"), None)
            if nav is not None and any(n.get("text") == label for n in nodes):
                return
        except (subprocess.SubprocessError, ET.ParseError):
            pass
        time.sleep(0.3)
    raise AssertionError("Starting Notes tab was not restored: " + label)


def change_upgrade_fixture_theme(previous, chosen):
    tap(wait_node("Настройки", "content-desc"))
    tap(wait_node("Оформление · " + previous))
    tap(wait_node(chosen, "content-desc"))
    wait_node(chosen + ", выбрана", "content-desc")
    # Back from appearance goes to Settings. Back from Settings goes to Notes.
    adb("shell", "input", "keyevent", "4")
    wait_node("Оформление · " + chosen)
    adb("shell", "input", "keyevent", "4")
    wait_node("Настройки", "content-desc")


def check_upgrade_fixture_preferences(theme, tab, proof):
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    check_upgrade_fixture_tab(tab)
    tap(wait_node("Настройки", "content-desc"))
    theme_row = wait_node("Оформление · " + theme)
    tap(theme_row)
    wait_node(theme + ", выбрана", "content-desc")
    proof_screen(proof)
    adb("shell", "input", "keyevent", "4")
    wait_node("Оформление · " + theme)
    adb("shell", "input", "keyevent", "4")
    check_upgrade_fixture_tab(tab)


if len(sys.argv) != 7:
    raise SystemExit("usage: test_upgrade_android.py previous.apk candidate.apk previousVersion previousCode candidateVersion candidateCode")
Path("android-proof").mkdir(exist_ok=True)
try:
    assert "Success" in adb("install", "-g", sys.argv[1])
    installed(int(sys.argv[4]),sys.argv[3])
    if int(sys.argv[6]) >= 37:
        share_test_photo(PHOTO_MARKER)
        adb("shell", "am", "force-stop", PKG)
    if int(sys.argv[6]) >= 72:
        seed_existing_html(int(sys.argv[4]))
        adb("shell", "am", "force-stop", PKG)
    adb("shell","am","start","-W","-n",ACTIVITY,"-a","android.intent.action.SEND","-t","text/plain","--es","android.intent.extra.TEXT",MARKER)
    wait_node(MARKER)
    verify_1531_preferences = sys.argv[3] == BASELINE_PREFERENCES_VERSION
    if verify_1531_preferences:
        assert int(sys.argv[4]) == BASELINE_PREFERENCES_CODE, "Unexpected versionCode for the published 1.5.31 baseline"
        adb("shell", "am", "force-stop", PKG)
        adb("shell", "am", "start", "-W", "-n", ACTIVITY)
        check_upgrade_fixture_tab(DEFAULT_START_TAB)
        change_upgrade_fixture_theme(DEFAULT_THEME, PROOF_THEME)
        tap(wait_node(PROOF_START_TAB, "content-desc"))
        check_upgrade_fixture_tab(PROOF_START_TAB)
        check_upgrade_fixture_preferences(PROOF_THEME, PROOF_START_TAB, "ota-1531-settings-before")
        print("Baseline 1.5.31: non-default theme and Links tab stored through UI and cold restart.", flush=True)
    adb("shell","am","force-stop",PKG)
    assert "Success" in adb("install","-r",sys.argv[2])
    installed(int(sys.argv[6]),sys.argv[5])
    if verify_1531_preferences:
        check_upgrade_fixture_preferences(PROOF_THEME, PROOF_START_TAB, "ota-1531-settings-after")
        print("PASS signed install -r from 1.5.31: theme and starting tab preserved after cold restart.", flush=True)
        # Keep the existing note/HTML/formatting regression fixtures on the same defaults.
        change_upgrade_fixture_theme(PROOF_THEME, DEFAULT_THEME)
        tap(wait_node(DEFAULT_START_TAB, "content-desc"))
        check_upgrade_fixture_tab(DEFAULT_START_TAB)
        adb("shell", "am", "force-stop", PKG)
    if int(sys.argv[6]) >= 37:
        verify_upgraded_photo()
        adb("shell", "am", "force-stop", PKG)
    if int(sys.argv[6]) >= 72:
        verify_existing_html_after_update()
        adb("shell", "am", "force-stop", PKG)
    adb("shell","am","start","-W","-n",ACTIVITY)
    tap(wait_node(MARKER))
    wait_open_editor(MARKER)
    if int(sys.argv[6]) >= 28:
        if int(sys.argv[6]) >= 29:
            long_press_text()
            proof_screen("selection-before")
            tap(wait_node("Моно","content-desc"))
            wait_selection(False)
            proof_screen("selection-after-mono")
            if int(sys.argv[6]) >= 30:
                # Prior regression: after Mono already cleared selection, blank tap
                # did nothing. Require same open editor, no focus/IME, persistent content.
                tap_blank()
                wait_saved_in_editor()
                proof_screen("saved-after-mono")
                if int(sys.argv[6]) >= 31:
                    tap_blank()
                    wait_input_resumed(MARKER)
                    proof_screen("resumed-after-mono")
                    tap_blank()
                    wait_saved_in_editor()
                else:
                    tap_line_end()
                editor_node()
                print("Blank tap after Mono saved in place; note remains open and editable.")
            long_press_text()
            tap_blank()
            wait_selection(False)
            if int(sys.argv[6]) >= 30:
                wait_saved_in_editor()
            proof_screen("selection-after-blank")
            print("Mono selection finished immediately; outside tap cleared active selection.")
        else:
            tap(wait_node("Моно","content-desc"))
        tap(wait_node("Размер текста","content-desc"))
        slider=wait_node("Ползунок размера текста","content-desc")
        assert slider.get("class")=="android.widget.SeekBar"
        a,b,c,d=map(int,re.findall(r"\d+",slider.get("bounds","")))
        adb("shell","input","swipe",str((a+c)//2),str((b+d)//2),str(c-3),str((b+d)//2),"250")
        wait_node("Текущий размер: 28","content-desc")
        if int(sys.argv[6]) >= 29:
            # Tap outside the slider's rectangle, above the short note's toolbar.
            a,b,c,d=bounds(slider)
            ea,eb,ec,edb=bounds(editor_node())
            y=b-90
            assert y>eb
            adb("shell","input","tap",str((ea+ec)//2),str(y))
            for _ in range(8):
                if not any(n.get("content-desc")=="Ползунок размера текста" for n in ui().iter("node")):
                    break
                time.sleep(.2)
            else:
                raise AssertionError("Outside tap did not close slider")
            if int(sys.argv[6]) >= 30:
                wait_saved_in_editor()
                proof_screen("saved-after-slider")
            tap(wait_node("Размер текста","content-desc"))
            wait_node("Текущий размер: 28","content-desc")
            print("Outside tap saved and closed the font-size slider.")
        tap(wait_node("Добавить разделитель","content-desc"))
        wait_formatted_editor()
        with open("android-proof/formatting.png","wb") as f:
            subprocess.run(["adb","exec-out","screencap","-p"],stdout=f,timeout=15,check=True)
        if int(sys.argv[6]) >= 30:
            tap_blank()
            wait_saved_in_editor()
            proof_screen("saved-after-divider")
        else:
            tap(wait_node("Готово","content-desc"))
        adb("shell","am","force-stop",PKG)
        adb("shell","am","start","-W","-n",ACTIVITY)
        tap(wait_node(MARKER))
        wait_formatted_editor()
        tap(wait_node("Размер текста","content-desc"))
        wait_node("Текущий размер: 28","content-desc")
        tap(wait_node("Размер текста","content-desc"))
        print("Direct formatting controls, live slider, divider and persistence PASS.")
        if int(sys.argv[6]) >= 30:
            tap(wait_node("Готово","content-desc"))
            tap(wait_node("Новая заметка","content-desc"))
            time.sleep(.5)
            adb("shell","input","text","BlankTapSaveProof")
            wait_node("BlankTapSaveProof")
            tap_blank("BlankTapSaveProof")
            wait_saved_in_editor("BlankTapSaveProof")
            proof_screen("saved-typed-note")
            if int(sys.argv[6]) >= 31:
                tap_blank("BlankTapSaveProof")
                wait_input_resumed("BlankTapSaveProof")
                proof_screen("resumed-typed-note")
            else:
                tap_line_end("BlankTapSaveProof")
            adb("shell","input","keyevent","KEYCODE_MOVE_END")
            adb("shell","input","text","Continued")
            wait_node("BlankTapSaveProofContinued")
            tap_blank("BlankTapSaveProofContinued")
            wait_saved_in_editor("BlankTapSaveProofContinued")
            adb("shell","am","force-stop",PKG)
            adb("shell","am","start","-W","-n",ACTIVITY)
            tap(wait_node("BlankTapSaveProofContinued"))
            wait_open_editor("BlankTapSaveProofContinued")
            print("Typed note: save in place, continue typing, save again and recover exact content after force-stop PASS.")
            if int(sys.argv[6]) >= 31:
                # Fresh editor blank tap also starts typing; Back arrow and check remain navigation.
                tap_blank("BlankTapSaveProofContinued")
                wait_input_resumed("BlankTapSaveProofContinued")
                tap_blank("BlankTapSaveProofContinued")
                wait_saved_in_editor("BlankTapSaveProofContinued")
                tap(wait_node("Назад","content-desc"))
                wait_node("Новая заметка","content-desc")
                tap(wait_node("BlankTapSaveProofContinued"))
                tap(wait_node("Готово","content-desc"))
                wait_node("Новая заметка","content-desc")
                tap(wait_node("BlankTapSaveProofContinued"))
                wait_open_editor("BlankTapSaveProofContinued")
                print("Repeated blank tap restores keyboard/caret; header Back and check unchanged PASS.")
    elif int(sys.argv[6]) >= 27:
        tap(wait_node("Форматирование","content-desc"))
        tap(wait_node("Размер текста"))
        tap(wait_node("24 · Крупный"))
        tap(wait_node("Форматирование","content-desc"))
        tap(wait_node("Добавить разделитель"))
        tap(wait_node("Синий"))
        wait_formatted_editor()
        with open("android-proof/formatting.png","wb") as f:
            subprocess.run(["adb","exec-out","screencap","-p"],stdout=f,timeout=15,check=True)
        tap(wait_node("Готово","content-desc"))
        adb("shell","am","force-stop",PKG)
        adb("shell","am","start","-W","-n",ACTIVITY)
        tap(wait_node(MARKER))
        wait_formatted_editor()
        print("Formatting toolbar, size selection, colored divider and persistence PASS.")
    adb("shell","input","keyevent","4")
    tap(wait_node("Настройки","content-desc"))
    wait_node("Проверить обновления")
    print("Signed in-place upgrade preserved real note and opened update settings.")
    if int(sys.argv[6]) >= 49:
        # A manual check stays in a real update panel, even when the candidate
        # is newer than public Latest or the runner cannot reach GitHub.
        tap(wait_node("Проверить обновления"))
        wait_node("Обновления")
        proof_screen("ota-manual-check-panel")
        close_update = None
        for _ in range(10):
            snapshot = ui()
            # Native AlertDialog may visually transform the button to uppercase.
            # Scope to the app's enabled negative button, not any matching label.
            close_update = next((node for node in snapshot.iter("node")
                if node.get("package") == PKG and node.get("class") == "android.widget.Button"
                and node.get("resource-id") == "android:id/button2" and node.get("enabled") == "true"
                and node.get("text", "").casefold() == "закрыть"), None)
            if close_update is not None:
                break
        ET.ElementTree(snapshot).write("android-proof/ota-manual-check-panel.xml", encoding="utf-8")
        assert close_update is not None, "Missing enabled Close in the candidate update panel"
        tap(close_update)
        wait_node("Проверить обновления")
        print("PASS candidate OTA: manual check opens a persistent panel and returns to Settings.")
    if int(sys.argv[6]) >= 32:
        # Simulate a wide window on the disposable emulator after phone checks.
        adb("shell","am","force-stop",PKG)
        try:
            adb("shell","wm","size","1920x1200")
            adb("shell","wm","density","240")
            time.sleep(2)
            adb("shell","am","start","-W","-n",ACTIVITY)
            tap_wide_note_once("BlankTapSaveProofContinued")
            wait_open_editor("BlankTapSaveProofContinued")
            left=wait_node(MARKER)
            assert left.get("class")=="android.widget.TextView"
            assert bounds(left)[2] <= bounds(wait_node("Готово","content-desc"))[0]
            tap(left)
            wait_formatted_editor()
            assert bounds(wait_node("BlankTapSaveProofContinued"))[2] <= bounds(editor_node())[0]
            proof_screen("tablet-two-panes")
            print("Wide editor: note switch, layout and preserved formatting PASS.")
        except Exception:
            proof_screen("wide-failure")
            ET.ElementTree(ui()).write("android-proof/wide-failure.xml",encoding="utf-8")
            raise
        finally:
            adb("shell","wm","size","reset")
            adb("shell","wm","density","reset")
    if int(sys.argv[6]) >= 34:
        verify_note_pin()
    if int(sys.argv[6]) >= 36:
        verify_typing_and_exit()
    if int(sys.argv[6]) >= 37:
        verify_imported_photo()
    if local_source():
        verify_local_space()
    elif int(sys.argv[6]) >= 38:
        adb("shell", "am", "force-stop", PKG)
        adb("shell", "am", "start", "-W", "-n", ACTIVITY)
        tap(wait_node("Устройства" if int(sys.argv[6]) == 73 else "Пространство", "content-desc"))
        wait_node("Пространство")
        proof_screen("space-before-pairing")
        tap(wait_node("Мои устройства и папки", "content-desc"))
        wait_node("Мои устройства")
        if int(sys.argv[6]) >= 39:
            # The disposable emulator supplies an ordinary public file, without a tree grant.
            adb("shell","mkdir","-p","/sdcard/Download/NotesUpgradeProof")
            fixture=Path("android-proof/NotesUpgradeProof.md")
            fixture.write_text("NotesSpaceCatalogProof", encoding="utf-8")
            adb("push",str(fixture),"/sdcard/Download/NotesUpgradeProof/NotesUpgradeProof.md")
            adb("shell","appops","set","--uid",PKG,"MANAGE_EXTERNAL_STORAGE","allow")
            tap(wait_node("Подключить файлы"))
            wait_node("Общий доступ")
        adb("shell","input","keyevent","KEYCODE_BACK")
        if int(sys.argv[6]) >= 39:
            wait_node("Все файлы")
            if int(sys.argv[6]) >= 40:
                verify_space_home()
            tap(wait_node("Все файлы"))
            wait_node("NotesUpgradeProof.md")
            proof_screen("space-auto-catalog")
            adb("shell","input","keyevent","KEYCODE_BACK")
            wait_node("Все файлы")
        tap(wait_node("Назад", "content-desc"))
        wait_node("Устройства" if int(sys.argv[6]) == 73 else "Пространство", "content-desc")
        wait_node("Новая заметка", "content-desc")
        print("Space opens without access prompts and returns to Notes.")
    if int(sys.argv[6]) >= 41:
        # Capture actual photo tiles at phone and tablet sizes before a release.
        subprocess.run([sys.executable,str(Path(__file__).with_name("test_space_visual.py")),"--manual-columns","--html"],
                       check=True,timeout=500)
    if int(sys.argv[6]) >= 54:
        # The API 36 CI run took 144 s in this suite alone. Keep a bounded
        # budget with headroom for the hosted emulator, and keep every assertion.
        subprocess.run([sys.executable,str(Path(__file__).with_name("test_space_html_first_paint.py"))],
                       check=True,timeout=240)
finally:
    with open("android-proof/screen.png","wb") as f:
        subprocess.run(["adb","exec-out","screencap","-p"],stdout=f,timeout=15)
    Path("android-proof/logcat.txt").write_text(adb("logcat","-b","crash","-d","-t","100"))
