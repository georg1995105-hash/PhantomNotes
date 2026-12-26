import subprocess as s, xml.etree.ElementTree as ET, re, time, struct, tempfile, json
from pathlib import Path
from test_space_visual import fixture
out=Path('android-proof/emerald-materials');out.mkdir(parents=True,exist_ok=True)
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
try:
 assert adb('shell','getprop','ro.build.version.sdk').strip()=='36'
 assert adb('shell','getprop','ro.kernel.qemu').strip()=='1' or adb('shell','getprop','ro.boot.qemu').strip()=='1'
 adb('shell','wm','size','922x2048');adb('shell','wm','density','400')
 adb('shell','appops','set','--uid',pkg,'MANAGE_EXTERNAL_STORAGE','allow')
 adb('shell','mkdir','-p','/sdcard/Download/NotesMaterialsQA')
 with tempfile.TemporaryDirectory() as td:
  p=Path(td)/'preview-QA.png';p.write_bytes(fixture(7));adb('push',p,'/sdcard/Download/NotesMaterialsQA/')
  p=Path(td)/'preview-QA.txt';p.write_text('Synthetic proof');adb('push',p,'/sdcard/Download/NotesMaterialsQA/')
  p=Path(td)/'preview-QA.mp4';s.run(['ffmpeg','-hide_banner','-loglevel','error','-f','lavfi','-i','color=c=teal:s=320x180:r=5:d=5','-c:v','libx264','-pix_fmt','yuv420p','-an','-y',str(p)],check=True);adb('push',p,'/sdcard/Download/NotesMaterialsQA/')
 launch();wait('Заметки');tap(wait('Ссылки'));wait('Новая ссылка')
 for url,host in [('https://github.com/proof','github.com'),('https://claude.ai/proof','claude.ai'),('https://developer.android.com/proof','developer.android.com'),('https://youtube.com/proof','youtube.com'),('https://drive.google.com/proof','drive.google.com'),('https://local-fixture.invalid/path','local-fixture.invalid')]:
  create_link(url,host)
 palette=['Obsidian · графит','Nexus Fluid','Jade · изумруд','Deep Ocean']
 pixel={}
 for ix,p in enumerate(palette):
  settings();selection(p)
  for style in ('Matte · матовый','Fluid · стекло'):
   selection(style);t=shot('settings-%d-%s'%(ix,style.split()[0]))
   assert not any(label(n) in ('Слива','Бумага','Фарфор','Как в системе') for n in nodes(t))
   home();t=shot('links-%d-%s'%(ix,style.split()[0]))
   assert any(n.get('text')=='github.com' for n in nodes(t))
   f=frame()
   edge=[tuple(rgb(f,5,y)) for y in (120,400,700,1100,1500)]
   assert len(set(edge))>=4,('Flat or banded palette',p,edge)
   pixel[(ix,style)]=edge
   settings()
  home()
 launch();wait('Заметки');settings();assert 'выбран' in label(wait('Deep Ocean',True));assert 'выбран' in label(wait('Fluid · стекло',True));home()
 tap(wait('Устройства'));wait('Все файлы');t=shot('space-recent')
 def widths(tree):
  d={}
  for n in nodes(tree):
   lab=label(n)
   if not lab.startswith('preview-QA.') or n.get('class')!='android.widget.LinearLayout':continue
   image=next((x for x in n.iter('node') if x.get('class')=='android.widget.ImageView'),None)
   if image is not None:
    x,y,r,b=rect(image);d[lab.split(',')[0]]=r-x
  return d
 for tag in ('recent','all'):
  if tag=='all':tap(wait('Все файлы'));wait('Категории');t=shot('space-all')
  d=widths(t);assert set(d)=={'preview-QA.png','preview-QA.mp4','preview-QA.txt'},d
  assert d['preview-QA.png']>=1.15*d['preview-QA.txt'] and d['preview-QA.mp4']>=1.15*d['preview-QA.txt'],d
  print('MEDIA_WIDTHS',tag,d,flush=True)
 print('MATERIALS_PASS',pixel,flush=True)
finally:
 try:shot('materials-final')
 except (ValueError,AssertionError,s.SubprocessError):pass
 adb('shell','wm','density','reset');adb('shell','wm','size','reset')
