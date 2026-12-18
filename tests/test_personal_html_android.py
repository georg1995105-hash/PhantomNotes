"""User-entry-point acceptance on a disposable Android emulator, using only synthetic data."""
import re
import subprocess as sp
import time
import uuid
import xml.etree.ElementTree as ET
from contextlib import contextmanager

from test_space_visual import adb, bounds, dump, frame, label, notes, PKG, PROOF, tap, wait

ACT = PKG + "/.MainActivity"
PICKERS = {"com.google.android.documentsui", "com.android.documentsui"}
COLLECTION = "content://media/external_primary/downloads"
# Only applying the class from JS paints these two colors; a file row or a
# WebView with scripts/CSS disabled cannot produce this proof. A tap inside the
# painted page must change both colors, without leaving the native editor.
PAGE = b"""<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;min-height:100vh}body.painted{background:linear-gradient(to right,#18c796 50%,#b448db 50%)}body.tapped{background:linear-gradient(to right,#cf9231 50%,#263dad 50%)}</style>
<body><form action="https://notes-preview.invalid/must-not-submit" method="post"><button aria-label="Run local action" style="position:fixed;inset:0;width:100%;height:100%;background:transparent;border:0"></button></form>
<script>document.body.className='painted';document.forms[0].onsubmit=e=>{e.preventDefault();document.body.className='tapped'}</script></body>"""


def find(root, prop, value, packages):
    return next((n for n in root.iter("node") if n.get("package") in packages and n.get(prop) == value), None)


def await_ui(check, why, timeout=30):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        try:
            result = check(dump())
            if result is not None:
                return result
        except (ET.ParseError, sp.SubprocessError):
            pass
        time.sleep(.25)
    raise AssertionError(why)


def home(tab, enter=True, width_dp=320, short_large=False):
    plus = "Новая заметка" if tab == "Заметки" else "Новая ссылка"
    wait(plus)
    tree = dump()
    actions = []
    for name in ("Ссылки", "Заметки", "Пространство", plus):
        matches = [n for n in notes(tree) if n.get("content-desc") == name and n.get("clickable") == "true"]
        assert len(matches) == 1, (name, len(matches))
        actions.append(matches[0])
    boxes = list(map(bounds, actions))
    # A shared three-segment dock and an independent create control on the row above.
    # Measure edge-to-edge clearance, not just the distance between button centres.
    _, w, h = frame()
    assert w == round(width_dp * 2.25), (w, width_dp)
    px = w / width_dp
    assert all(0 <= l < r <= w and 0 <= t < b <= h for l, t, r, b in boxes), boxes
    if not short_large:
        assert min(b[1] for b in boxes) > h * .62, boxes
    dock, fab = boxes[:3], boxes[3]
    assert len({b[1] for b in dock}) == len({b[3] for b in dock}) == 1, dock
    assert all(a[2] == b[0] for a, b in zip(dock, dock[1:])), dock
    widths = [b[2] - b[0] for b in dock]
    assert min(widths) / px >= 48, widths
    legacy = 82 if width_dp < 360 else 92
    assert all(abs(actual - dp * px) <= 1 for actual, dp in zip(widths, (legacy, legacy, 48))), widths
    assert abs(dock[0][0] - (w - dock[2][2])) <= 2, ("Dock not centred", dock, w)
    assert dock[0][1] > fab[3] and 0.63 < (fab[1]+fab[3])/(2*h) < (0.79 if not short_large else 0.82), (
        "FAB must be in right-thumb reach, not adjacent to the navigation bar", fab, h)
    if not short_large:
        assert (dock[0][1] - fab[3])/px >= 40, ("FAB not noticeably raised", boxes)
    assert 22 <= (w - fab[2]) / px <= 26 and fab[0] > w / 2, ("FAB inset", fab, w)
    assert actions[2].get("class") == "android.widget.ImageButton", ("Space must be the original icon", actions[2].attrib)
    assert not any(n.get("text") for n in actions[2].iter("node")), "Devices must have no visible caption"
    assert not any(n.get("text") in ("Пространство", "Устройства") for n in notes(tree)), "Unexpected visible device caption"
    caption_heights = []
    for n, b, name in zip(actions[:2], dock[:2], ("Ссылки", "Заметки")):
        assert n.get("selected") == ("true" if name == tab else "false"), (name, tab)
        visible = next((child for child in n.iter("node") if child.get("text") == name), None)
        assert visible is not None, ("Missing dock caption", name)
        l, t, r, bottom = bounds(visible)
        assert b[0] <= l < r <= b[2] and b[1] < t < bottom <= b[3], (name, b, bounds(visible))
        caption_heights.append(bottom - t)
    # A wrapped label gets a taller visible TextView than the two single-line labels.
    assert max(caption_heights) - min(caption_heights) <= 1, ("A dock caption wrapped", caption_heights)
    assert bounds(find(tree, "content-desc", "Настройки", {PKG}))[3] < boxes[0][1]
    shot = PROOF / ("footer-%s-%s%s.png" % (width_dp, "notes" if tab == "Заметки" else "links",
                                           "-large-short" if short_large else ""))
    shot.write_bytes(adb("exec-out", "screencap", "-p", raw=True))
    print("PASS footer", width_dp, tab, "dock/FAB pixels:", boxes, flush=True)
    if not enter:
        lists = [n for n in notes(tree) if n.get("class") == "android.widget.ListView"]
        assert any(bounds(n)[3] <= dock[0][1] and bounds(n)[3] - bounds(n)[1] >= 48 * px
                   for n in lists), ("No usable list above the dock", boxes)
        return
    tap(actions[2])
    wait("Мои устройства", "Подключить файлы")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    wait(plus)


@contextmanager
def local_html(payload=PAGE):
    name = "NP" + uuid.uuid4().hex[:8] + ".html"
    adb("shell", "content", "insert", "--uri", COLLECTION, "--bind", "_display_name:s:" + name,
        "--bind", "mime_type:s:text/html", "--bind", "relative_path:s:Download/")
    rows = adb("shell", "content", "query", "--uri", COLLECTION, "--projection", "_id",
               "--where", "\"_display_name='" + name + "'\"")
    ids = re.findall(r"_id=(\d+)", rows)
    assert len(ids) == 1, ("Synthetic Downloads fixture not uniquely indexed", name, rows)
    uri = COLLECTION + "/" + ids[0]
    try:
        sp.run(["adb", "shell", "-T", "content", "write", "--uri", uri], input=payload, check=True, timeout=30)
        assert adb("exec-out", "content", "read", "--uri", uri, raw=True) == payload
        yield name, uri
    finally:
        adb("shell", "content", "delete", "--uri", uri)


def choose_from_picker(filename):
    tap(wait("Добавить файл"))
    # Select only the file created above, from the platform picker, never from
    # Notes' own file rows. Downloads is a fallback if Recents hasn't indexed it.
    def choice(tree):
        target = find(tree, "text", filename, PICKERS)
        if target is not None:
            return ("file", target)
        for word in ("Show roots", "Показать корневые папки", "Открыть меню"):
            item = find(tree, "content-desc", word, PICKERS)
            if item is not None:
                return ("drawer", item)
        return None

    action, item = await_ui(choice, "DocumentsUI: neither the fixture nor the roots drawer was visible")
    tap(item)
    if action == "drawer":
        def downloads(tree):
            # Provider/Android releases use different title IDs. Prefer the
            # roots list to the toolbar title if Downloads was already open.
            containers = [n for n in tree.iter("node") if n.get("resource-id", "").endswith(("/roots_list", "/roots_drawer"))]
            scope = containers[0] if containers else tree
            return next((n for n in scope.iter("node") if n.get("package") in PICKERS
                         and n.get("text") in ("Downloads", "Загрузки")), None)
        tap(await_ui(downloads, "DocumentsUI: no Downloads root"))
        tap(await_ui(lambda t: find(t, "text", filename, PICKERS), "DocumentsUI: exact HTML file not found"))
    # With EXTRA_ALLOW_MULTIPLE some picker builds stage a single selection.
    def picked(tree):
        if find(tree, "content-desc", "Готово", {PKG}) is not None:
            return ("editor", None)
        button = next((n for n in tree.iter("node") if n.get("package") in PICKERS
                       and n.get("resource-id", "").endswith("/button_select") and n.get("enabled") == "true"), None)
        return None if button is None else ("confirm", button)
    state, button = await_ui(picked, "DocumentsUI did not return the selection")
    if state == "confirm":
        tap(button)


def html_visible(marker, stage):
    def editor(tree):
        body = next((n for n in notes(tree) if n.get("class") == "android.widget.EditText" and n.get("text") == marker), None)
        return body if find(tree, "content-desc", "Готово", {PKG}) is not None else None
    await_ui(editor, "Original note editor and marker missing: " + stage)
    for tapped in (False, True):
        colors = ((207,146,49),(38,61,173)) if tapped else ((24,199,150),(180,72,219))
        x,y = find_paint(colors, stage)
        if not tapped:
            (PROOF / (stage + ".png")).write_bytes(adb("exec-out", "screencap", "-p", raw=True))
            adb("shell","input","tap",x,y)
    await_ui(editor, "HTML interaction left the note editor: " + stage)


def page_visible(stage):
    # A bigger fixed card must not pass: verify pixels at the four viewport
    # edges and prove a local JS action stays above native bottom controls.
    def reader(tree):
        b = find(tree, "content-desc", "Назад к заметкам", {PKG})
        e = find(tree, "content-desc", "Редактировать заметку", {PKG})
        if b is None or e is None:
            return None
        assert find(tree, "content-desc", "Добавить файл", {PKG}) is None
        assert find(tree, "text", "Текст заметки", {PKG}) is None
        return bounds(b), bounds(e)
    back_box, edit_box = await_ui(reader, "Full-page reader controls missing: " + stage)
    raw, w, h = frame()
    from test_space_html import viewport_edges
    display = adb("shell","dumpsys","window","displays")
    left, safe_top, right, safe_bottom = viewport_edges(display,w,h)
    (PROOF / (stage+"-display.txt")).write_text(display)
    top = min(back_box[1], edit_box[1])
    web = bounds(next(n for n in notes(dump()) if n.get("class")=="android.webkit.WebView"))
    # Compare against platform cutout and navigation geometry, never infer
    # allowance from a black band or the app's own reported frame.
    assert abs(web[0]-left)<=2 and abs(web[1]-safe_top)<=2 and abs(web[2]-right)<=2, (web,left,safe_top,right)
    assert 0 <= top-web[3] <= w*.03 and abs(max(back_box[3],edit_box[3])-safe_bottom)<w*.04, (web,back_box,edit_box,safe_bottom)
    assert top > h * .72 and back_box[2] <= edit_box[0], (back_box, edit_box, w, h)
    print("Full-page window:",stage,"safe:",(left,safe_top,right,safe_bottom),"WebView:",web,"actions:",back_box,edit_box,flush=True)
    for pressed in (False, True):
        colors = ((207,146,49),(38,61,173)) if pressed else ((24,199,150),(180,72,219))
        x,y = find_paint(colors, stage)
        raw, w, h = frame()
        for sy in (safe_top+max(2,h//400), web[3]-1-max(2,h//400)):
            for sx,color in ((left+max(2,w//200),colors[0]),(right-1-max(2,w//200),colors[1])):
                start = 4*(sy*w+sx)
                assert max(abs(a-b) for a,b in zip(raw[start:start+3],color)) <= 4, (stage, sx, sy, color)
        if not pressed:
            (PROOF / (stage+".png")).write_bytes(adb("exec-out", "screencap", "-p", raw=True))
            ET.ElementTree(dump()).write(PROOF / (stage+".xml"), encoding="utf-8")
            adb("shell","input","tap",x,y)
    await_ui(reader, "HTML interaction left the reader: "+stage)


def find_paint(expected, stage):
    end = time.monotonic() + 30
    while time.monotonic() < end:
        raw, w, h = frame()
        # The fixture occupies the full width of its card, not the toolbar.
        hits = []
        for y in range(h // 12, h * 9 // 10, max(1, h // 220)):
            colors = []
            for x in (w // 3, 2 * w // 3):
                i = 4 * (y * w + x)
                colors.append(raw[i:i + 3])
            if all(max(abs(a-b) for a,b in zip(actual,wanted)) <= 4 for actual,wanted in zip(colors,expected)):
                hits.append(y)
        if len(hits) >= 5:
            return w // 3, hits[len(hits)//2]
        time.sleep(.3)
    raise AssertionError("HTML did not paint its CSS/JS pattern inside the note: " + stage)


def verify(kind):
    marker = "PersonalHTML" + kind + uuid.uuid4().hex[:6]
    # The input remains part of the unmodified synthetic document. Its
    # confirmation color is set only when actual keyboard input reaches JS.
    form_page = PAGE.replace(b"</body>", b"""<input aria-label="Reader input" style="position:fixed;left:40%;top:20%;width:20%;height:32px;z-index:5;background:#16c7fb;border:0" oninput="if(this.value==='READER123')this.style.background='#fb6c20'"></body>""")
    with local_html(form_page if kind == "Share" else PAGE) as (name, uri):
        if kind == "Picker":
            tap(wait("Новая заметка"))
            await_ui(lambda t: next((n for n in notes(t) if n.get("class") == "android.widget.EditText"
                and n.get("focused") == "true"), None), "New note did not focus the editor")
            adb("shell", "input", "text", marker)
            await_ui(lambda t: find(t, "text", marker, {PKG}), "Typing did not reach the note")
            choose_from_picker(name)
        else:
            adb("shell", "am", "start", "-W", "-n", ACT, "-a", "android.intent.action.SEND",
                "--grant-read-uri-permission", "-t", "text/html", "--eu", "android.intent.extra.STREAM", uri,
                "-d", uri, "--es", "android.intent.extra.SUBJECT", marker)  # attachment only; no note body
        if kind == "Share":
            page_visible("personal-full-share-import")
        else:
            html_visible(marker, "personal-" + kind + "-import")
    # Source gone: even a renderer that accidentally kept using the provider
    # URI rather than the stored attachment cannot pass a cold reopen.
    tap(wait("Назад к заметкам" if kind == "Share" else "Готово"))
    wait("Новая заметка")
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "am", "start", "-W", "-n", ACT)
    tap(wait(marker))
    if kind == "Share":
        page_visible("personal-full-share-reopen")
        from test_space_html import tap_rendered, rendered_control
        full_bottom = bounds(wait("Редактировать заметку"))[3]
        tap_rendered((22,199,251), .04, .50)
        def ime_up(tree):
            state = adb("shell","dumpsys","input_method")
            box = find(tree, "content-desc", "Редактировать заметку", {PKG})
            if box is None or bounds(box)[3] >= full_bottom * .90:
                return None
            return True if ("mInputShown=true" in state or "isInputViewShown()=true" in state) else None
        await_ui(ime_up, "HTML input did not resize the page and bottom controls for the IME")
        adb("shell","input","text","READER123")
        end = time.monotonic() + 15
        while rendered_control((251,108,32), .01, .50) is None:
            if time.monotonic() > end:
                raise AssertionError("HTML did not receive Android keyboard input")
        (PROOF / "personal-full-reader-ime.png").write_bytes(adb("exec-out", "screencap", "-p", raw=True))
        adb("shell","input","keyevent","KEYCODE_BACK")
        await_ui(lambda t: True if (n:=find(t,"content-desc","Редактировать заметку",{PKG})) is not None
                 and abs(bounds(n)[3]-full_bottom)<=2 else None, "Back did not restore reader above navigation")
        # Android Back exits directly to the list rather than revealing a
        # duplicate editor; explicit Edit is the path to the original note.
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        wait("Новая заметка")
        tap(wait(marker))
        tap(wait("Редактировать заметку"))
        html_visible(marker, "personal-original-editor")
        with local_html() as (second, uri):
            choose_from_picker(second)
            # Second card may be below the scroll viewport. The editor must
            # remain editable rather than one attachment hiding the other.
            def finish_import(tree):
                if find(tree, "content-desc", "Новая заметка", {PKG}) is not None:
                    return True
                done = find(tree, "content-desc", "Готово", {PKG})
                if done is not None:
                    tap(done)  # app refuses to leave during an unfinished import
                return None
            await_ui(finish_import, "Second attachment import did not finish")
            tree = dump()
            row = next((n for n in notes(tree) if n.get("class") == "android.widget.ListView"), None)
            assert row is not None and any(find(item,"text",marker,{PKG}) is not None and
                find(item,"text","Вложения: 2",{PKG}) is not None for item in row), "Both attachments not listed"
        tap(wait(marker))
        wait("Добавить файл")
        assert find(dump(), "content-desc", "Редактировать заметку", {PKG}) is None
    else:
        html_visible(marker, "personal-" + kind + "-reopen")
    tap(wait("Готово"))
    wait("Новая заметка")



def verify_last_row(mode):
    # Seed *this disposable emulator* through the regular Share entry. No
    # run-as/database mutation: exercise real note ordering and row actions.
    prefix = "DockProof" + uuid.uuid4().hex[:6]
    for i in range(10):
        adb("shell", "am", "start", "-W", "-n", ACT, "-a", "android.intent.action.SEND",
            "-t", "text/plain", "--es", "android.intent.extra.TEXT", prefix + str(i))
    tap(wait("Готово"))
    tap(wait("Поиск заметок"))
    await_ui(lambda t: next((n for n in notes(t) if n.get("class") == "android.widget.EditText"
                            and n.get("focused") == "true"), None), "Search not focused")
    adb("shell", "input", "text", prefix)
    await_ui(lambda t: next((n for n in notes(t) if n.get("class") == "android.widget.EditText"
                            and n.get("text") == prefix), None), "Exact search query was not entered")
    # At 320x480, the keyboard may cover the whole results area. Verify what
    # was entered, dismiss ONLY a shown IME, then inspect the list, not before.
    def ime_shown():
        state = adb("shell", "dumpsys", "input_method")
        return "mInputShown=true" in state or "isInputViewShown()=true" in state
    if ime_shown():
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
    await_ui(lambda t: (find(t, "text", prefix + "9", {PKG}) if not ime_shown() and
                       find(t, "text", prefix, {PKG}) is not None else None),
             "Filter or latest note missing after closing the keyboard")
    # Search filters out unrelated fixtures. The oldest of the ten is the
    # last row: scroll it clear of the overlay and actually OPEN its menu.
    scrolls = []
    for _ in range(8):
        tree = dump()
        lv = next(n for n in notes(tree) if n.get("class") == "android.widget.ListView")
        row = next((child for child in lv if find(child, "text", prefix+"0", {PKG}) is not None), None)
        fab = bounds(find(tree, "content-desc", "Новая заметка", {PKG}))
        if row is not None and bounds(row)[3] <= fab[1]:
            menu = find(row, "content-desc", "Действия", {PKG})
            assert menu is not None
            ml,mt,mr,mb = bounds(menu)
            assert bounds(row)[1] <= mt < mb <= fab[1] and ml < mr, (mode, bounds(menu), fab)
            (PROOF / ("footer-last-row-" + mode + ".png")).write_bytes(adb("exec-out", "screencap", "-p", raw=True))
            tap(menu)
            wait("Редактировать")
            assert find(dump(), "text", prefix+"0", {PKG}) is not None, "Wrong note menu"
            adb("shell", "input", "keyevent", "KEYCODE_BACK")
            print("PASS: tenth (last) note and its own menu are reachable", mode,
                  "row", bounds(row), "menu", bounds(menu), "FAB", fab, "scrolls", scrolls, flush=True)
            return
        l,t,r,b = bounds(lv)
        # AbsListView starts dragging from a card, not from its empty bottom
        # padding. A fixed viewport fraction can land below the last card on
        # a short window with the Android three-button bar and never scroll.
        cards = [bounds(child) for child in lv if find(child, "content-desc", "Действия", {PKG}) is not None]
        cards = [(left, max(t, top), right, min(b, bottom)) for left,top,right,bottom in cards]
        roomy = [box for box in cards if box[3]-box[1] >= 40 and (box[1]+box[3])//2 > t+68]
        assert roomy, ("No visible card to start a real swipe", mode, cards, bounds(lv), fab)
        left,top,right,bottom = max(roomy, key=lambda box: box[3])
        x, start_y = max(l,left) + 32, (top+bottom)//2
        assert x < min(right,fab[0]) and start_y > t+40, (mode, x, start_y, fab)
        scrolls.append((left,top,right,bottom,start_y))
        adb("shell", "input", "swipe", x, start_y, x, t+28, 350)
    raise AssertionError(("Last filtered row did not clear the floating create action", mode, scrolls,
                          bounds(row) if row is not None else None, fab))


NAVBAR = {
    "gesture": "com.android.internal.systemui.navbar.gestural",
    "three-button": "com.android.internal.systemui.navbar.threebutton",
}


def navbar_overlays():
    value = adb("shell", "cmd", "overlay", "list", "--user", "0", "android")
    return dict((name, status == "x") for status,name in
                re.findall(r"^\[([ x])\] (\S+)$", value, re.MULTILINE))


def set_navbar(overlay):
    adb("shell", "cmd", "overlay", "enable-exclusive", "--user", "0", "--category", overlay)
    for _ in range(20):
        if navbar_overlays().get(overlay):
            return
        time.sleep(.25)
    raise AssertionError(("Navigation mode was not applied", overlay))


def verify_last_row_both_navbars():
    overlays = navbar_overlays()
    assert all(overlay in overlays for overlay in NAVBAR.values()), overlays
    enabled = [name for name, active in overlays.items()
               if active and name.startswith("com.android.internal.systemui.navbar.")]
    assert len(enabled) == 1, (overlays, enabled)
    original, = enabled
    try:
        # CI starts with gestures. Signed-upgrade coverage switches to the
        # three-button bar; both geometries must work on this disposable AVD.
        for mode, overlay in NAVBAR.items():
            set_navbar(overlay)
            adb("shell", "am", "force-stop", PKG)
            adb("shell", "am", "start", "-W", "-n", ACT)
            wait("Новая заметка")
            verify_last_row(mode)
    finally:
        set_navbar(original)


def verify_large_short_home():
    # Keep a meaningful list on this synthetic emulator, then measure its usable space
    # with a 480dp-high window and larger system text, not just normal phone proportions.
    original = adb("shell", "settings", "get", "system", "font_scale").strip()
    try:
        adb("shell", "settings", "put", "system", "font_scale", "1.5")
        adb("shell", "wm", "size", "720x1080")  # 320x480 dp at the test's 360 dpi
        adb("shell", "am", "force-stop", PKG)
        adb("shell", "am", "start", "-W", "-n", ACT)
        tap(await_ui(lambda t: find(t, "content-desc", "Заметки", {PKG}), "Notes tab missing at large system text"))
        assert float(adb("shell", "settings", "get", "system", "font_scale").strip()) == 1.5
        home("Заметки", enter=False, width_dp=320, short_large=True)
    finally:
        if original in ("", "null"):
            adb("shell", "settings", "delete", "system", "font_scale")
        else:
            adb("shell", "settings", "put", "system", "font_scale", original)


def main():
    assert "1" in [adb("shell", "getprop", k).strip() for k in ("ro.kernel.qemu", "ro.boot.qemu")]
    # Space UI can leave SpaceActivity on top in this same Android task.
    # A cold start gives us the real Notes entry point without erasing any data.
    try:
        adb("shell", "wm", "density", "360")
        for width_dp, size in ((400, "900x2000"), (320, "720x1600")):
            adb("shell", "wm", "size", size)
            adb("shell", "am", "force-stop", PKG)
            adb("shell", "am", "start", "-W", "-n", ACT)
            tap(await_ui(lambda t: find(t, "content-desc", "Заметки", {PKG}), "Notes tab missing"))
            home("Заметки", width_dp=width_dp)
            tap(wait("Ссылки"))
            home("Ссылки", width_dp=width_dp)
            tap(wait("Заметки"))
        verify("Picker")
        verify("Share")
        home("Заметки", enter=False)
        verify_large_short_home()
        verify_last_row_both_navbars()
        print("PASS: bottom Devices tab on both home lists, real picker/share, automatic live HTML and cold reopen.", flush=True)
    except Exception:
        (PROOF / "personal-failure.png").write_bytes(adb("exec-out", "screencap", "-p", raw=True))
        ET.ElementTree(dump()).write(PROOF / "personal-failure.xml", encoding="utf-8")
        raise
    finally:
        adb("shell", "wm", "size", "reset")
        adb("shell", "wm", "density", "reset")


if __name__ == "__main__":
    main()
