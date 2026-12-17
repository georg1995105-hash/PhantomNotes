"""Source-wiring checks for the Android UI and notification manifest.
Functional OFF/resume/storage and native build gates are separate.
"""
from pathlib import Path
from xml.etree import ElementTree

root = Path(__file__).resolve().parents[1]
java = root / "src/pro/veor/notes"
ns = "{http://schemas.android.com/apk/res/android}"
manifest = ElementTree.parse(root / "AndroidManifest.xml").getroot()
receivers = {node.get(ns + "name"): node for node in manifest.findall("./application/receiver")}
assert receivers[".SpaceService$Disable"].get(ns + "exported") == "false"
assert list(receivers[".SpaceService$Disable"]) == []
assert all("SpaceCloud" not in node.get(ns + "name", "") for node in manifest.findall("./application/*"))
service = (java / "SpaceService.java").read_text()
assert '.addAction(new Notification.Action.Builder(' in service
assert '"Отключить обмен",disable' in service
assert "new Intent(this,Disable.class).setAction(ACTION_DISABLE)" in service
assert "PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_CANCEL_CURRENT" in service
assert 'disableExchange(intent.getStringExtra("exchange-ticket"))' in service
assert "START_NOT_STICKY" in service and "STOP_FOREGROUND_REMOVE" in service
devices = (java / "SpaceDevices.java").read_text()
render = devices[devices.index("private void render()"):devices.index("private TextView section(")]
assert render.count('toggle("Обмен между устройствами"') == 1
assert render.index('toggle("Обмен между устройствами"') < render.index('title("Связанные устройства")')
assert 'hub.online(e.getKey())?"В сети' in render and '"Не в сети"' in render
assert "if(copiesExpanded)copyControls();" in render
assert "if(accessExpanded)accessControls" in render
assert "requestPermissions(" not in render
assert "storageSummary" not in render
assert 'Обмен по Wi-Fi' not in render  # legacy paired relay and Ethernet still supported
assert 'row.setTag(label)' in devices and 'setCornerRadius' in devices
assert 'hub.offlineCount(' in devices and "Доступно без сети: " in devices
assert 'setTitle("Удалить связь с устройствами?")' in devices
assert "SpaceService.refreshNotice()" in devices
print("PASS device UI wiring: top master and passive peers, rounded sections, compact copy count, notification permission-action and internal STOP only.")
