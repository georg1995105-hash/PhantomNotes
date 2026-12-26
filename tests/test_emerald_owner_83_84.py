"""One real signed update from the exact previously delivered owner binary (83)."""
import subprocess as s, xml.etree.ElementTree as ET, re, time, os
from pathlib import Path
out=Path('android-proof/owner-83-84');out.mkdir(parents=True,exist_ok=True)
pkg='pro.veor.notes';note='OwnerUpgrade83To84Proof';host='local-fixture.invalid'
def adb(*args,raw=False):return s.check_output(['adb',*map(str,args)],text=not raw,timeout=60)
def xml():
 for _ in range(3):
  try:
   raw=adb('exec-out','uiautomator','dump','/dev/tty')
   return ET.fromstring(raw[raw.index('<?xml'):raw.rindex('</hierarchy>')+12])
  except (ET.ParseError,ValueError,s.SubprocessError):time.sleep(.25)
 raise AssertionError('Cannot read live Android UI')
def nodes(t):return [n for n in t.iter('node') if n.get('package')==pkg]
def label(n):return n.get('content-desc') or n.get('text') or ''
def rect(n):return tuple(map(int,re.findall(r'-?\d+',n.get('bounds',''))))
def wait(name,prefix=False):
 for _ in range(14):
  hits=[n for n in nodes(xml()) if label(n)==name or prefix and label(n).startswith(name)]
  if hits:return hits[0]
  time.sleep(.25)
 raise AssertionError(('Missing interactive target',name))
def tap(n):
 x,y,r,b=rect(n);adb('shell','input','tap',(x+r)//2,(y+b)//2)
def launch():adb('shell','am','start','-S','-W','-a','android.intent.action.MAIN','-c','android.intent.category.LAUNCHER','-n',pkg+'/.MainActivity')
def shot(name):
 t=xml();(out/(name+'.xml')).write_bytes(ET.tostring(t));(out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p',raw=True));return t
def switch(name):
 n=wait(name);tap(n)
def editor_text(value):
 e=next((x for x in nodes(xml()) if x.get('class')=='android.widget.EditText' and x.get('focused')=='true'),None)
 if e is None:e=next(x for x in nodes(xml()) if x.get('class')=='android.widget.EditText');tap(e)
 adb('shell','input','text',value);wait(value)
def settings():
 tap(wait('Настройки'));tap(wait('Оформление · ',True));wait('Оформление')
def home():
 tap(wait('Назад'));adb('shell','input','keyevent','KEYCODE_BACK');wait('Ссылки')
def installed(code,version):
 p=adb('shell','dumpsys','package',pkg)
 assert re.search(r'\bversionCode='+str(code)+r'\b',p) and re.search(r'\bversionName='+re.escape(version)+r'\b',p)
 uid_line=adb('shell','pm','list','packages','-U',pkg)
 uid=re.search(r'package:'+re.escape(pkg)+r'\s+uid:(\d+)',uid_line)
 first=re.search(r'firstInstallTime=([^\n]+)',p)
 assert uid and first,(uid_line,first);return (uid[1],first[1].strip())
try:
 assert adb('shell','getprop','ro.kernel.qemu').strip()=='1' or adb('shell','getprop','ro.boot.qemu').strip()=='1'
 assert 'Success' in adb('install','-g',os.environ['OWNER_PREVIOUS']);before=installed(83,'1.5.39')
 launch();wait('Заметки');tap(wait('Новая заметка'));editor_text(note);tap(wait('Готово'));wait(note);shot('83-note')
 switch('Ссылки');tap(wait('Новая ссылка'));editor_text('https://'+host+'/upgrade83');tap(wait('Готово'));wait(host);shot('83-link')
 settings();tap(wait('Графит',True));assert 'выбран' in label(wait('Графит',True));shot('83-theme');home()
 adb('shell','am','force-stop',pkg)
 assert 'Success' in adb('install','-r',os.environ['OWNER_CURRENT']);after=installed(84,'1.5.40')
 assert before==after,('UID or first install identity changed',before,after)
 launch();wait('Ссылки')
 restored=xml();assert any(n.get('selected')=='true' and label(n)=='Ссылки' for n in nodes(restored))
 texts=[n.get('text') for n in nodes(restored)];assert host in texts and '/upgrade83' in texts,texts
 shot('84-restored-link');switch('Заметки');wait(note);tap(wait(note));wait(note);shot('84-note');tap(wait('Готово'))
 switch('Ссылки');t=shot('84-link');texts=[n.get('text') for n in nodes(t)];assert host in texts and '/upgrade83' in texts,texts
 settings();assert 'выбран' in label(wait('Obsidian · графит',True));shot('84-theme')
 print('OWNER_83_84_PASS exact signed owner binary; same UID and firstInstallTime; original note, real link path and legacy Graphite preference retained without data reset',before,flush=True)
finally:
 try:shot('last')
 except (ValueError,AssertionError,s.SubprocessError):pass
