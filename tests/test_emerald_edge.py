import subprocess as s, xml.etree.ElementTree as ET, re, time, struct, tempfile, json
from pathlib import Path
out=Path('android-proof/emerald-edge');out.mkdir(parents=True,exist_ok=True)
pkg='pro.veor.notes'
def adb(*args,raw=False):return s.check_output(['adb',*map(str,args)],text=not raw,timeout=40)
def xml():
 for _ in range(3):
  try:
   raw=adb('exec-out','uiautomator','dump','/dev/tty')
   return ET.fromstring(raw[raw.index('<?xml'):raw.rindex('</hierarchy>')+12])
  except (ET.ParseError,ValueError,s.SubprocessError):time.sleep(.2)
 raise AssertionError('Cannot read live Android UI')
def nodes(t):return [n for n in t.iter('node') if n.get('package')==pkg]
def label(n):return n.get('content-desc') or n.get('text') or ''
def rect(n):return tuple(map(int,re.findall(r'-?\d+',n.get('bounds',''))))
def wait(name,click=False):
 for _ in range(12):
  r=next((n for n in nodes(xml()) if label(n)==name and (not click or n.get('clickable')=='true')),None)
  if r is not None:return r
  time.sleep(.2)
 raise AssertionError(('missing live action',name))
def tap(n):
 x,y,r,b=rect(n);adb('shell','input','tap',(x+r)//2,(y+b)//2)
def launch():
 adb('shell','am','start','-S','-W','-a','android.intent.action.MAIN','-c','android.intent.category.LAUNCHER','-n',pkg+'/.MainActivity')
def shot(name):
 t=xml();(out/(name+'.xml')).write_bytes(ET.tostring(t));(out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p',raw=True));return t
def frame():
 a=adb('exec-out','screencap',raw=True);w,h,fmt=struct.unpack_from('<III',a);off=len(a)-w*h*4
 assert fmt in (1,2) and off in (12,16,20),(w,h,fmt,off)
 return a[off:],w,h
def rgb(f,x,y):
 a,w,h=f;return a[(y*w+x)*4:(y*w+x)*4+3]
def status_geometry(tag,t):
 display=adb('shell','dumpsys','window','displays')
 # Frame from the real status-bars InsetsSource, not guessed pixel height.
 found=re.findall(r'(?:type=statusBars|type=STATUS_BAR)[^\n]*?frame=\[\s*0,\s*0\s*\]\[\s*\d+,\s*(\d+)\s*\]', display,re.I)
 if not found:found=re.findall(r'InsetsSource[^\n]*?statusBars[^\n]*?mFrame=\[\s*0,\s*0\s*\]\[\s*\d+,\s*(\d+)\s*\]',display,re.I)
 if not found:
  m=re.findall(r'insets=Rect\(0,\s*(\d+)\s*-\s*0,',display)
  if m:found=m
 (out/(tag+'-window.txt')).write_text('\n'.join(l for l in display.splitlines() if 'statusBars' in l or 'StatusBar' in l or 'DisplayCutout' in l)[:13000])
 f=frame();w,h=f[1:];heads=[n for n in nodes(t) if n.get('text') in ('Пространство','Заметки') and rect(n)[1]<h/4]
 assert heads
 if found:
  top=int(found[0]);assert 10<top<h/8,found
 else:
  # Reliable system resource for the bar even if this SDK dumps it with a different syntax.
  val=adb('shell','cmd','overlay','lookup','android','android:dimen/status_bar_height')
  m=re.search(r'(\d+(?:\.\d+)?)dp',val)
  assert m,('no status inset found',val)
  dens=int(re.findall(r'(\d+)',adb('shell','wm','density'))[-1]);top=round(float(m[1])*dens/160)
 assert min(rect(n)[1] for n in heads)>=top,('title behind status',top,[rect(n) for n in heads])
 samples=[(rgb(f,x,top-3),rgb(f,x,top+3)) for x in (4,8,w-5)]
 d=[max(abs(int(a)-int(b)) for a,b in zip(u,v)) for u,v in samples]
 assert max(d)<=12,('visible hard status seam',top,samples,d)
 print("STATUS_SURFACE",tag,top,d,flush=True)
names=("Фото","Видео","APK","Архивы","PDF","Markdown","HTML","Документы","Аудио","Другие")
def cards(t):
 return [label(n).split(", ",1)[0] for n in nodes(t) if n.get('class')=='android.widget.LinearLayout' and n.get('content-desc','').split(", ",1)[0] in names]
def snapshot(expanded):
 for _ in range(10):
  t=xml()
  assert not any(label(n) in ("Следующие категории","Предыдущие категории") for n in nodes(t))
  a=cards(t)
  if a==list(names if expanded else ()):return t
  time.sleep(.25)
 raise AssertionError(('missing cards in one screen',a))
try:
 assert adb('shell','getprop','ro.build.version.sdk').strip()=='36'
 assert adb('shell','getprop','ro.kernel.qemu').strip()=='1' or adb('shell','getprop','ro.boot.qemu').strip()=='1'
 adb('shell','wm','size','922x2048');adb('shell','wm','density','400')
 adb('shell','appops','set','--uid',pkg,'MANAGE_EXTERNAL_STORAGE','allow')
 adb('shell','mkdir','-p','/sdcard/Download/NotesEdgeQA')
 with tempfile.TemporaryDirectory() as td:
  p=Path(td)/'edge-proof.txt';p.write_text('Synthetic test fixture')
  adb('push',p,'/sdcard/Download/NotesEdgeQA/')
 for mode in ('threebutton','gestural'):
  overlay='com.android.internal.systemui.navbar.'+mode
  res=s.run(['adb','shell','cmd','overlay','enable-exclusive','--category',overlay],text=True,capture_output=True)
  assert res.returncode==0,(mode,res.stderr,res.stdout)
  time.sleep(.8);assert re.search(r'\[x\]\s+'+re.escape(overlay),adb('shell','cmd','overlay','list'))
  launch();wait('Заметки');tap(wait('Устройства',True));wait('Все файлы')
  t=snapshot(True);t=shot(mode+'-space');status_geometry(mode,t)
  bxs=[rect(n) for n in nodes(t) if n.get('class')=='android.widget.LinearLayout' and n.get('content-desc','').split(", ",1)[0] in names]
  assert len({b[1] for b in bxs})<=3,bxs
  f=wait('Свернуть категории');tap(f);snapshot(False);shot(mode+'-collapsed')
  adb('shell','input','keyevent','KEYCODE_BACK');tap(wait('Устройства',True));wait('Все файлы');snapshot(False)
  tap(wait('Показать категории'));snapshot(True)
  edit=next(n for n in nodes(xml()) if n.get('class')=='android.widget.EditText')
  tap(edit);time.sleep(.5);adb('shell','input','text','edge-proof');wait('Результаты')
  adb('shell','input','keyevent','KEYCODE_BACK');time.sleep(.5)
  shot(mode+'-search')
  adb('shell','input','keyevent','KEYCODE_BACK');time.sleep(.4)
  print("NAV_MODE",mode,"all ten, fold persisted, expand, IME",flush=True)
 print("EDGE_MOBILE_PASS",flush=True)
finally:
 try:shot('last-window')
 except (ValueError,AssertionError,s.SubprocessError):pass
 adb('shell','wm','density','reset');adb('shell','wm','size','reset')
