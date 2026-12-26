import subprocess as s, xml.etree.ElementTree as ET, re, time, struct, tempfile, json
from pathlib import Path
out=Path('android-proof/emerald-final');out.mkdir(parents=True,exist_ok=True)
pkg='pro.veor.notes'
def adb(*args,raw=False):return s.check_output(['adb',*map(str,args)],text=not raw,timeout=40)
def xml():
 for _ in range(3):
  try:
   raw=adb('exec-out','uiautomator','dump','/dev/tty')
   return ET.fromstring(raw[raw.index('<?xml'):raw.rindex('</hierarchy>')+12])
  except (ET.ParseError,ValueError,s.SubprocessError):time.sleep(.2)
 raise AssertionError('Cannot read live Android interface')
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
def frame():
 a=adb('exec-out','screencap',raw=True);w,h,fmt=struct.unpack_from('<III',a);off=len(a)-w*h*4
 assert fmt in (1,2) and off in (12,16,20);return a[off:],w,h
def rgb(f,x,y):
 a,w,h=f;return a[(y*w+x)*4:(y*w+x)*4+3]
def settings():
 tap(wait('Настройки'));tap(wait('Оформление · ',True));wait('Оформление')
def home():
 tap(wait('Назад'));adb('shell','input','keyevent','KEYCODE_BACK');wait('Ссылки')
def selection(name):
 n=wait(name,True)
 if 'выбран' not in label(n):tap(n);n=wait(name,True)
 assert 'выбран' in label(n),(name,label(n))
def create_link(url,host):
 tap(wait('Новая ссылка'))
 e=next((x for x in nodes(xml()) if x.get('class')=='android.widget.EditText' and x.get('focused')=='true'),None)
 if e is None:e=next(x for x in nodes(xml()) if x.get('class')=='android.widget.EditText')
 tap(e);adb('shell','input','text',url);tap(wait('Готово'));wait(host)
def status_continuity(tag):
 f=frame();w,h=f[1:];display=adb('shell','dumpsys','window','displays')
 found=re.findall(r'(?:type=statusBars|type=STATUS_BAR)[^\n]*?frame=\[\s*0,\s*0\s*\]\[\s*\d+,\s*(\d+)\s*\]',display,re.I)
 if not found:found=re.findall(r'InsetsSource[^\n]*?statusBars[^\n]*?mFrame=\[\s*0,\s*0\s*\]\[\s*\d+,\s*(\d+)\s*\]',display,re.I)
 if not found:
  val=adb('shell','cmd','overlay','lookup','android','android:dimen/status_bar_height')
  m=re.search(r'(\d+(?:\.\d+)?)dp',val);assert m,('no status inset',val)
  dens=int(re.findall(r'(\d+)',adb('shell','wm','density'))[-1]);top=round(float(m[1])*dens/160)
 else:top=int(found[0])
 assert 10<top<h/8,(tag,top)
 samples=[(rgb(f,x,top-3),rgb(f,x,top+3)) for x in (4,8,w-5)]
 d=[max(abs(int(a)-int(b)) for a,b in zip(u,v)) for u,v in samples]
 assert max(d)<=12,('visible hard status seam',tag,top,samples,d)
 print('FINAL_STATUS',tag,top,d,flush=True)
try:
 assert adb('shell','getprop','ro.build.version.sdk').strip()=='36'
 assert adb('shell','getprop','ro.kernel.qemu').strip()=='1' or adb('shell','getprop','ro.boot.qemu').strip()=='1'
 adb('shell','wm','size','922x2048');adb('shell','wm','density','400')
 launch();wait('Заметки');tap(wait('Ссылки'));wait('Новая ссылка')
 for url,host in [('https://github.com/proof','github.com'),('https://claude.ai/proof','claude.ai'),('https://local-fixture.invalid/path?secret=hidden#test','local-fixture.invalid')]:
  create_link(url,host)
 t=shot('links-final')
 texts=[n.get('text') for n in nodes(t) if n.get('class')=='android.widget.TextView']
 for brand,host in [('GitHub','github.com'),('Claude','claude.ai')]:
  assert texts.count(brand)==1 and texts.count(host)==1,(brand,host,texts)
 assert texts.count('local-fixture.invalid')==1 and texts.count('/path')==1,texts
 assert not any('secret=hidden' in x or '#test' in x for x in texts if x),texts
 status_continuity('links-home')
 tap(wait('Заметки'))
 for mode in ('threebutton','gestural'):
  overlay='com.android.internal.systemui.navbar.'+mode
  adb('shell','cmd','overlay','enable-exclusive','--category',overlay);time.sleep(.6)
  launch();wait('Заметки');tap(wait('Новая заметка'))
  e=next((x for x in nodes(xml()) if x.get('class')=='android.widget.EditText' and x.get('focused')=='true'),None)
  assert e is not None;adb('shell','input','text','FinalStatusProof')
  t=shot('ime-'+mode);assert any(n.get('text')=='FinalStatusProof' for n in nodes(t))
  assert 'mInputShown=true' in adb('shell','dumpsys','input_method')
  status_continuity(mode+'-ime')
  tap(wait('Готово'));wait('Заметки')
 print('FINAL_VISUAL_PASS real link labels no duplicated host/no query, seamless editor and home status, both native navigation modes',flush=True)
finally:
 try:shot('last')
 except (ValueError,AssertionError,s.SubprocessError):pass
 adb('shell','wm','density','reset');adb('shell','wm','size','reset')
