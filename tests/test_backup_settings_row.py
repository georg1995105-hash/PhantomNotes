"""On an isolated emulator, verify the real backup entry and both file pickers."""
import re
import subprocess as sp
import sys
import time
import xml.etree.ElementTree as ET

PKG = "pro.veor.notes"
BACKUP = "Резервная копия"
TOOLS = ("Скрытые заметки", "Проверить локальный журнал", "Офлайн-восстановление заметок")


def adb(*args):
    return sp.check_output(["adb", *args], text=True, timeout=30)


def nodes(tree, label):
    def matches(n):
        return n.get("package") == PKG and any(
            n.get(k, "").casefold() == label.casefold() for k in ("text", "content-desc")
        )
    return [n for n in tree.iter("node") if matches(n)]


def screen(label):
    for _ in range(10):
        try:
            adb("shell", "uiautomator", "dump", "/sdcard/notes-backup-row-proof.xml")
            tree = ET.fromstring(adb("shell", "cat", "/sdcard/notes-backup-row-proof.xml"))
            if nodes(tree, label):
                return tree
        except (ET.ParseError, sp.SubprocessError):
            pass
        time.sleep(0.35)
    raise AssertionError("Missing control: " + label)


def tap(tree, label):
    targets = nodes(tree, label)
    assert targets, label
    n = next((v for v in targets if v.get("clickable") == "true"), targets[0])
    x, y, xx, yy = [int(a) for a in re.findall(r"\d+", n.get("bounds", ""))]
    adb("shell", "input", "tap", str((x + xx) // 2), str((y + yy) // 2))


def settings():
    adb("shell", "am", "start", "-S", "-W", "-n", PKG + "/.MainActivity")
    tap(screen("Настройки"), "Настройки")
    return screen("Пространство")


def picker(label, intent):
    t = settings()
    tap(t, BACKUP)
    dialog = screen("Восстановить")
    assert nodes(dialog, "Сохранить") and nodes(dialog, BACKUP)
    tap(dialog, label)
    for _ in range(15):
        state = adb("shell", "dumpsys", "activity", "activities")
        if (intent in state and any("documentsui" in line.lower() and
                ("topResumedActivity" in line or "mResumedActivity" in line
                 or "ResumedActivity:" in line) for line in state.splitlines())):
            adb("shell", "input", "keyevent", "KEYCODE_BACK")
            return
        time.sleep(0.4)
    raise AssertionError("Missing system file picker: " + intent)


def main():
    assert len(sys.argv) == 2 and sys.argv[1] in ("before", "after")
    assert adb("shell", "getprop", "ro.kernel.qemu").strip() == "1", "Only disposable emulator"
    old = sys.argv[1] == "before"
    t = settings()
    assert bool(nodes(t, BACKUP)) == (not old)
    assert not any(nodes(t, name) for name in TOOLS)
    tap(t, "Другие действия")
    more = screen("Данные заметок")
    assert bool(nodes(more, BACKUP)) == old
    assert all(nodes(more, name) for name in TOOLS)
    if old:
        tap(more, BACKUP)
        d = screen("Восстановить")
        assert nodes(d, "Сохранить")
    else:
        picker("Сохранить", "android.intent.action.CREATE_DOCUMENT")
        picker("Восстановить", "android.intent.action.OPEN_DOCUMENT")
    print("PASS backup row", sys.argv[1], flush=True)


if __name__ == "__main__":
    main()
