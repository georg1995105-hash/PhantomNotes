"""Static Android UI wiring only. SpaceOfflineCheck covers data and state changes."""
from pathlib import Path

src=Path(__file__).resolve().parents[1]/"src/pro/veor/notes"
activity=(src/"SpaceActivity.java").read_text()
hub=(src/"SpaceHub.java").read_text()
devices=(src/"SpaceDevices.java").read_text()
service=(src/"SpaceService.java").read_text()
for old in ("scheduleCopies(", "autoCopies(", "allCopies(", "copyLimit(", "copyPlan(", "mirrorAll("):
    assert old not in hub+activity+devices+service, old
for message in ("Все общие файлы без сети", "Настроить копии", "Ход сохранения", "Мои устройства и папки"):
    assert message not in activity
assert 'button("space_devices","Мои устройства",this::settings)' in activity
assert 'action(byFolder,()->navigate(FOLDERS,false))' in activity
assert 'SpaceUiCatalog.categoryMove(' in activity and 'SpaceUiCatalog.categoryGridColumns(' in activity
assert 'Следующие категории' not in activity and 'Предыдущие категории' not in activity
assert 'content.setBackground(tile?' in activity and 'listBackground(on)' in activity
assert 'new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)' in activity
row=activity.split('private final class Cell extends LinearLayout',1)[1]
for label in ('"Скачать"', '"Открыть"', '"Повторить"', '"В очереди"'):
    assert label in row, label
click=row.split('downloadButton.setOnClickListener',1)[1].split('});',1)[0]
for guard in ('!active', 'boundSession!=hub.session()', '!chosen.isEmpty()', '!currentVersion(boundFile)', 'equals(selectionKey)'):
    assert guard in click, guard
assert 'if(hub.cached(boundFile))open(index,false)' in click
assert 'download(boundFile,boundSession)' in click
assert 'hub.download(f,session)' in activity
assert 'hub.downloadProgress(f)' in row
assert 'main.removeCallbacks(updateTransfers)' in activity
assert 'if(active&&hasWindowFocus())SpaceInstall.start(this,f)' in activity
pause=activity.split('protected void onPause(){',1)[1].split('}',1)[0].strip()
assert pause.startswith('SpaceInstall.cancel(this);') and pause.endswith('super.onPause();')
assert 'hub.prepare(' not in activity
print("PASS source wiring: visible download/retry, stale-tap and pause safeguards, no legacy autosave or setup banner, unpaginated categories + folder entry.")
