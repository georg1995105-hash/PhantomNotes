"""Reproduce the two failed official editor cases on a disposable Android 36."""
import subprocess, ast, re, time
from pathlib import Path
src=Path('tests/test_upgrade_android.py');m=ast.parse(src.read_text(),filename=str(src))
# Use exactly the existing mandatory test helpers. Do not execute unrelated full upgrade.
pre=[] 
for n in m.body:
    if isinstance(n,(ast.If,ast.Try)):break
    pre.append(n)
a={'__name__':'emerald_targeted_editor','__file__':str(src)}
exec(compile(ast.Module(body=pre,type_ignores=[]),str(src),'exec'),a)
from test_personal_html_android import verify,home,wait,tap, adb as p_adb,dump
adb=a['adb'];Path('android-proof').mkdir(exist_ok=True)
assert adb('shell','getprop','ro.kernel.qemu').strip()=='1' or adb('shell','getprop','ro.boot.qemu').strip()=='1'
def assert_toolbar_above_ime():
    t=a['ui']()
    toolbar=[n for n in t.iter('node') if n.get('package')==a['PKG'] and n.get('content-desc') in ('Добавить файл','Готово')]
    assert len(toolbar)==2
    ime=[n for n in t.iter('node') if n.get('package','').endswith(('inputmethod.latin','latin')) and n.get('class') not in ('android.widget.FrameLayout','android.widget.LinearLayout')]
    # Device dumpsys ensures the actual keyboard window is shown; test by native button taps below.
    assert re.search(r'\bmInputShown=true\b',adb('shell','dumpsys','input_method'))
    if ime:
        keyboard=min(a['bounds'](n)[1] for n in ime if a['bounds'](n)[1]>0)
        assert max(a['bounds'](n)[3] for n in toolbar)<=keyboard,('editor controls behind IME',keyboard,[a['bounds'](n) for n in toolbar])
try:
 for mode in ('threebutton','gestural'):
    adb('shell','cmd','overlay','enable-exclusive','--category','com.android.internal.systemui.navbar.'+mode)
    adb('shell','am','start','-S','-W','-n',a['ACTIVITY'])
    a['tap'](a['wait_node']("Новая заметка","content-desc"))
    a['wait_node']('Готово','content-desc')
    adb('shell','input','text',a['MARKER']);a['wait_open_editor'](a['MARKER'])
    assert_toolbar_above_ime();a['proof_screen'](mode+'-typing')
    adb('shell','input','keyevent','KEYCODE_BACK');time.sleep(.4)
    a['long_press_text']();a['tap'](a['wait_node']('Моно','content-desc'));a['wait_selection'](False)
    a['tap_blank']();a['wait_saved_in_editor']();a['proof_screen'](mode+'-mono-saved')
    a['tap_blank']();a['wait_input_resumed'](a['MARKER']);assert_toolbar_above_ime()
    a['tap_blank']();a['wait_saved_in_editor']()
    a['tap'](a['wait_node']('Готово','content-desc'))
    print('EDGE_MONO_PASS',mode,flush=True)
 # The unchanged real media-store/OS file picker path and live renderer.
 verify('Picker')
 print('EDGE_PICKER_PASS',flush=True)
finally:
 try:a['proof_screen']('edge-editor-last')
 except subprocess.SubprocessError:pass