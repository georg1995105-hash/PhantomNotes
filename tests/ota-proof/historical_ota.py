"""One real historical OTA on a fresh isolated AVD. No mock or candidate adb install."""
import hashlib
from pathlib import Path
import re
import subprocess as sp
import sys
import time
from xml.etree import ElementTree as ET

PKG = "pro.veor.notes"
ACT = PKG + "/.MainActivity"
OLD = ("1.5.30", 74, "542353703268cb082d4630caa9ccc18fcd6b60f4499e294b11fbdaf212aa2e5b")
NEW = ("1.5.31", 75, "41e03d96198a4ce4c2db5af16674b78153fea66e2fabe6a5720e23154283c423")
MARK = "SyntheticNotesHistoricalOta1530"
AVD, SERIAL = "NotesHistoricalOtaQA", "emulator-5554"
SETTINGS = {"com.android.settings", "com.google.android.settings"}
INSTALLERS = {"com.android.packageinstaller", "com.google.android.packageinstaller",
              "com.android.permissioncontroller", "com.google.android.permissioncontroller"}
APP_LABEL = ["Заметки", "Notes"]
NET_ERRORS = ("Нет связи", "Не удалось", "Ошибка", "Сервер обновлений",
              "Файл обновления недоступен", "Файл повреждён", "Слишком много запросов",
              "GitHub ограничил", "Не найден", "Обновлений нет")
UNKNOWN_SOURCE_LABELS = ["Install unknown apps", "Установка неизвестных приложений",
                         "Установка неизвестных приложений из этого источника"]
SOURCE_SWITCH_LABELS = ["Allow from this source", "Разрешить из этого источника",
                        "Разрешить установку приложений из этого источника"]
INSTALL_ACTIONS = ["Install", "Update", "Установить", "Обновить"]


def require(condition, why):
    if not condition:
        raise RuntimeError(why)


def ui_match(tree, labels, packages, prop=None):
    labels = {s.casefold() for s in labels}
    attrs = [prop] if prop else ["text", "content-desc"]
    return [n for n in tree.iter("node") if n.get("package") in packages
            and n.get("enabled") != "false"
            and any(n.get(key, "").casefold() in labels for key in attrs)]


def one(tree, labels, packages, prop=None):
    matches = ui_match(tree, labels, packages, prop)
    require(len(matches) <= 1, "Ambiguous enabled UI target: " + repr(labels))
    return matches[0] if matches else None


def coords(elem):
    m = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", elem.get("bounds", ""))
    require(m, "UI target has no bounds")
    left, top, right, bottom = map(int, m.groups())
    require(right > left and bottom > top, "UI target has zero area")
    return ((left + right) // 2, (top + bottom) // 2)


def switch_for_notes(tree):
    if not ui_match(tree, UNKNOWN_SOURCE_LABELS, SETTINGS) or not ui_match(tree, APP_LABEL, SETTINGS):
        return None
    labels = ui_match(tree, SOURCE_SWITCH_LABELS, SETTINGS)
    require(len(labels) <= 1, "Ambiguous Notes OS consent label")
    if not labels:
        return None
    parents = {child: parent for parent in tree.iter() for child in parent}
    section = labels[0]
    for _ in range(5):
        if section is None or section.tag != "node" or section.get("package") not in SETTINGS:
            return None
        # The switch and exact consent label must share the same preference row,
        # not merely the same Settings window. The common ancestor cannot be a
        # scrolling list or the header containing the target card.
        if (section.get("scrollable") == "true" or ui_match(section, APP_LABEL, SETTINGS)
                or ui_match(section, UNKNOWN_SOURCE_LABELS, SETTINGS)):
            return None
        switches = [n for n in section.iter("node") if n.get("package") in SETTINGS
                    and n.get("class") in {"android.widget.Switch", "android.widget.CompoundButton"}
                    and n.get("checkable") == "true" and n.get("enabled") == "true"]
        require(len(switches) <= 1, "Ambiguous Notes OS consent switch")
        if switches:
            return switches[0]
        section = parents.get(section)
    return None


def native_install_button(tree):
    # No generic Android or third-party button is accepted.
    for pkg in INSTALLERS:
        hits = ui_match(tree, APP_LABEL, {pkg}, "text")
        if hits:
            action = one(tree, INSTALL_ACTIONS, {pkg}, "text")
            if action is not None and action.get("clickable") == "true":
                return action
    return None


def updater_error(tree, stage):
    for n in tree.iter("node"):
        t = n.get("text", "")
        if n.get("package") == PKG and t.startswith(NET_ERRORS):
            raise RuntimeError(f"{stage}: {t}")


def run(official_old_apk):
    def stage(name):
        print(name, flush=True)

    def adb(*v, timeout=30):
        return sp.check_output(["adb", "-H", "localhost", "-P", "5037", "-s", SERIAL,
                                *map(str, v)], text=True, timeout=timeout).strip()

    def sh(*v, timeout=30):
        return adb("shell", *v, timeout=timeout)

    def screen():
        file = "/data/local/tmp/notes-historical-ota.xml"
        sh("rm", "-f", file)
        sh("uiautomator", "dump", file)
        return ET.fromstring(sh("cat", file))

    def await_ui(label, fn, seconds=100):
        end = time.monotonic() + seconds
        last = ""
        while time.monotonic() < end:
            try:
                value = fn(screen())
                if value is not None and value is not False:
                    return value
            except (sp.SubprocessError, ET.ParseError) as e:
                last = type(e).__name__
            time.sleep(.5)
        raise RuntimeError(f"Android UI timed out: {label}" + (f" ({last})" if last else ""))

    def app_row(text, attr="text"):
        return await_ui(text, lambda tree: one(tree, [text], {PKG}, attr))

    def tap(n):
        sh("input", "tap", *coords(n))

    def cold():
        sh("am", "force-stop", PKG)
        sh("am", "start", "-W", "-n", ACT, timeout=70)

    def version():
        lines = sh("dumpsys", "package", PKG)
        found_code = re.search(r"(?m)^\s*versionCode=(\d+)\b", lines)
        found_name = re.search(r"(?m)^\s*versionName=(\S+)", lines)
        return (found_name[1], int(found_code[1])) if found_code and found_name else None

    def installed_hash():
        match = re.fullmatch(r"package:(/data/app/[\w./=+~-]+/base\.apk)", sh("pm", "path", PKG))
        require(match, "Unexpected package path or splits")
        return sh("sha256sum", match[1]).split()[0]

    def retained_note():
        tap(app_row(MARK))
        def actual_editor(tree):
            return next((n for n in ui_match(tree, [MARK], {PKG}, "text")
                         if n.get("class") == "android.widget.EditText"), None)
        await_ui("original synthetic note content in editor", actual_editor)

    names = adb("emu", "avd", "name").splitlines()
    require(names and names[0] == AVD, "Refuses unidentified device")
    require(any(sh("getprop", k) == "1" for k in ("ro.kernel.qemu", "ro.boot.qemu")),
            "Refuses physical hardware")
    require(sh("getprop", "sys.boot_completed") == "1" and sh("getprop", "ro.build.version.sdk") == "36",
            "Android API 36 not ready")
    require("package:" + PKG not in sh("pm", "list", "packages", PKG).splitlines(),
            "Must be a fresh synthetic Android instance")
    require(official_old_apk.is_file() and hashlib.sha256(official_old_apk.read_bytes()).hexdigest() == OLD[2],
            "Unexpected or unpinned old APK")
    sh("input", "keyevent", "KEYCODE_WAKEUP")
    sh("wm", "dismiss-keyguard")
    # The only adb install in this script installs the old exact release on an empty AVD.
    require("Success" in adb("install", str(official_old_apk), timeout=120), "Old release install failed")
    require(version() == OLD[:2] and installed_hash() == OLD[2], "Old installed package identity mismatch")
    stage("Old official 1.5.30 installed: verified code 74 and APK digest")
    sh("am", "start", "-W", "-n", ACT, "-a", "android.intent.action.SEND", "-t", "text/plain",
       "--es", "android.intent.extra.TEXT", MARK, timeout=70)
    await_ui("seed synthetic note", lambda t: next(iter(ui_match(t, [MARK], {PKG}, "text")), None))
    cold()
    retained_note()
    stage("Synthetic note persisted before update")
    cold()
    tap(app_row("Настройки", "content-desc"))
    tap(app_row("Проверить обновления"))
    stage("Real 1.5.30 UI has started its normal HTTPS update request")

    def expected_offer(tree):
        updater_error(tree, "Official 1.5.30 live update check")
        tit = one(tree, ["Обновление 1.5.31"], {PKG}, "text")
        msg = one(tree, ["Доступно обновление. Заметки и вложения сохранятся."], {PKG}, "text")
        if tit is not None and msg is not None:
            return one(tree, ["Обновить"], {PKG}, "text")
        return None

    tap(await_ui("official live 1.5.31 OTA offer", expected_offer, 120))
    stage("Exact real 1.5.31 offer accepted in Notes; downloads through its unmodified client")
    approved_source = False
    backed = False
    own_ready_tapped = False

    def installer(tree):
        nonlocal approved_source, backed, own_ready_tapped
        button = native_install_button(tree)
        if button is not None:
            return button
        consent = switch_for_notes(tree)
        if consent is not None and not backed:
            # Standard per-app user consent in Android Settings on this disposable AVD only.
            if consent.get("checked") == "true":
                sh("input", "keyevent", 4)
                backed = True
            elif not approved_source:
                tap(consent)
                approved_source = True
                stage("Android per-source approval clicked for Notes on synthetic AVD")
            return None
        updater_error(tree, "Official 1.5.30 download/verification")
        ready = one(tree, ["Установить"], {PKG}, "text")
        if ready is not None and not own_ready_tapped:
            tap(ready)
            own_ready_tapped = True
        return None

    tap(await_ui("native Android package installer confirmation with Notes label", installer, 170))
    stage("Native Android install confirmed")
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        got = version()
        if got == NEW[:2]:
            break
        require(got is None or got == OLD[:2], "Unexpected package version during Android install")
        time.sleep(1)
    if version() != NEW[:2]:
        try:
            failure = one(screen(), ["App not installed", "App not installed as package appears to be invalid.",
                                     "Приложение не установлено"], INSTALLERS, "text")
        except (sp.SubprocessError, ET.ParseError):
            failure = None
        detail = ": " + failure.get("text") if failure is not None else ""
        raise RuntimeError("Native Android installer did not replace 1.5.30 with 1.5.31" + detail)
    require(installed_hash() == NEW[2], "Installed APK is not the pinned official new asset")
    cold()
    retained_note()
    stage("PASS authentic 1.5.30/74 → live 1.5.31/75; canonical APK SHA-256 and retained note verified")


def selftest():
    tree = ET.fromstring('''<hierarchy>
      <node package="other" text="Установить" enabled="true" clickable="true"/>
      <node package="com.android.packageinstaller" text="Update" enabled="true" clickable="true" bounds="[1,3][5,9]"/>
    </hierarchy>''')
    require(native_install_button(tree) is None, "Install without exact app label must be rejected")
    tree.append(ET.fromstring('<node package="com.android.packageinstaller" text="Заметки" enabled="true"/>'))
    require(coords(native_install_button(tree)) == (3, 6), "Wrong package installer selection")
    require(switch_for_notes(tree) is None, "Unrelated OS controls must be ignored")
    settings = ET.fromstring('''<hierarchy>
      <node package="com.android.settings" text="Install unknown apps"/>
      <node package="com.android.settings">
        <node package="com.android.settings" text="Allow from this source"/>
        <node package="com.android.settings" class="android.widget.Switch" checkable="true" enabled="true"/>
      </node>
    </hierarchy>''')
    require(switch_for_notes(settings) is None, "Unknown-source action without Notes label must be rejected")
    settings.append(ET.fromstring('<node package="com.android.settings" text="Заметки"/>'))
    require(switch_for_notes(settings) is not None, "Specific Notes OS consent not detected")
    parent = list(settings)[1]
    switch = list(parent)[1]
    parent.remove(switch)
    settings.append(switch)
    require(switch_for_notes(settings) is None, "An unrelated sibling switch must not be used")
    try:
        updater_error(ET.fromstring('<hierarchy><node package="pro.veor.notes" text="Нет связи с сервером обновлений."/></hierarchy>'), "live test")
    except RuntimeError as err:
        require("live test:" in str(err), "Exact failing stage missing")
    else:
        raise RuntimeError("Missing channel error should not pass")
    print("PASS host-only safeguards and selectors; not an OTA completion")


if __name__ == "__main__":
    require(len(sys.argv) == 2, "Pass --selftest or the pinned prior release APK")
    if sys.argv[1] == "--selftest":
        selftest()
    else:
        run(Path(sys.argv[1]))
