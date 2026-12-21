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
assert '"Отключить",disable' in service
assert "new Intent(this,Disable.class).setAction(ACTION_DISABLE)" in service
assert "PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_CANCEL_CURRENT" in service
assert 'disableExchange(intent.getStringExtra("exchange-ticket"))' in service
assert "START_NOT_STICKY" in service and "STOP_FOREGROUND_REMOVE" in service
devices = (java / "SpaceDevices.java").read_text()
host = next(n for n in manifest.findall("./application/service") if n.get(ns+"name")==".SpaceService")
assert host.get(ns+"foregroundServiceType") == "connectedDevice"
assert host.get(ns+"stopWithTask") == "false" and host.get(ns+"exported") == "false"
assert 'if(!SpaceLocalRelease.lanAllowed(' in service
assert 'if(running!=this||!hub.enabled()||hub.cloudOnly())' in service
assert 'return START_STICKY' in service and '.setOngoing(true)' in service
assert 'Notification.FOREGROUND_SERVICE_IMMEDIATE' in service
assert 'hub.scheduleCopies' not in service
assert 'registerNetworkCallback(request,lan,main)' in service and 'unregisterNetworkCallback(lan)' in service
assert 'TRANSPORT_WIFI' in service and 'TRANSPORT_ETHERNET' in service
assert 'NET_CAPABILITY_NOT_VPN' in service and 'NET_CAPABILITY_INTERNET' not in service
assert 'if(next.equals(connected))return;' in service and 'if(active())hub.connect();' in service
render = devices[devices.index("private void render()"):devices.index("private void peerCard(")]
assert render.count('toggle("Обмен в фоне"') == 1
assert render.index('peerCard(') < render.index('toggle("Обмен в фоне"') < render.index('pairingControls(')
assert 'hub.linkedDevices()' in render and 'on&&hub.online(e.getKey())' in render
assert 'online?"В сети":"Не в сети"' in devices
assert 'hub.exchange(enabled)' in render and 'setContentDescription(name)' in devices
assert "requestPermissions(" not in render and 'Разрешить уведомление' in render
assert "storageSummary" not in render and 'Обмен по Wi-Fi' not in render
assert 'setCornerRadius' in devices and 'new LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1)' in devices
assert 'row.setMinimumHeight(dp(90))' in devices
assert 'row.setBaselineAligned(false)' in devices
assert 'qr(row,"Добавить устройство"' in devices and 'qr(row,"Сканировать QR"' in devices
assert 'SpacePair.invite(this)' in devices and 'SpacePair.scan(this)' in devices
for retired in ["Пауза","Копии без сети","Копии здесь","Все файлы без сети","Только недавние файлы","hub.copyLimit(","hub.allCopies(","hub.autoCopies("]:
    assert retired not in devices
assert 'setTitle("Удалить связь с устройствами?")' in devices
assert 'if(session==hub.session())' in devices
assert 'ticket.equals(hub.exchangeTicket())' in devices
assert "SpaceService.refreshNotice()" in devices
assert "SpaceService.stop(" not in devices
for icon in ["i_qr_show","i_qr_scan","i_stop_exchange"]:
    assert ElementTree.parse(root / "res/drawable" / (icon+".xml")).getroot().tag=="vector"
print("PASS device wiring: peers first, background switch and guarded notification OFF, QR cards, no auto-copy controls, LAN-aware sticky service.")

# A paused pair must take the consent UI rather than just failing.
assert "NotesRecoveryGuard.blocksNetwork(this)" in render and "NotesExchangeResume.ask(this,true" in render
assert "Включите его переключателем" in render
main=(java/"MainActivity.java").read_text()
settings=main[main.index("private void settings()"):main.index("private void noteDataTools()")]
for label in ("Скрытые заметки","Проверить локальный журнал","Офлайн-восстановление заметок","Резервная копия"): assert label not in settings
assert "Другие действия" in settings and "handler.post(this::maybeRecoveryChoice)" not in main
