"""Run the unchanged remaining large-font and last-row mandatory tests."""
import subprocess
from test_personal_html_android import adb, ACT, PKG, PROOF, tap, wait, verify_large_short_home,verify_last_row_both_navbars,dump, ET
try:
 assert "1" in [adb("shell","getprop",k).strip() for k in ("ro.kernel.qemu","ro.boot.qemu")]
 adb('shell','wm','density','360');adb('shell','wm','size','720x1600')
 adb('shell','am','start','-W','-n',ACT,'-a','android.intent.action.SEND','-t','text/plain','--es','android.intent.extra.TEXT','SyntheticLargeDockProof')
 tap(wait('Готово'))
 verify_large_short_home()
 verify_last_row_both_navbars()
 print('EDGE_LARGE_DOCK_PASS unchanged 150% font + last row both nav modes',flush=True)
except Exception:
 (PROOF/'large-failure.png').write_bytes(adb('exec-out','screencap','-p',raw=True));ET.ElementTree(dump()).write(PROOF/'large-failure.xml',encoding='utf-8');raise
finally:
 adb('shell','wm','density','reset');adb('shell','wm','size','reset')
