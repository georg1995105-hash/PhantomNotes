"""On the TV AVD only. UI actions are D-pad/OK/Back, never taps or coordinates."""
import subprocess as s, time, xml.etree.ElementTree as ET, re, json, os
from pathlib import Path
out=Path('android-proof/tv-emerald');out.mkdir(parents=True,exist_ok=True)
pkg='pro.veor.notes'
def adb(*args, binary=False):return s.check_output(['adb',*map(str,args)],timeout=28,text=not binary)
def key(k):adb('shell','input','keyevent',k);time.sleep(.12)
def dump():
 for n in range(3):
  try:
   raw=adb('exec-out','uiautomator','dump','/dev/tty')
   return ET.fromstring(raw[raw.index('<?xml'):raw.rindex('</hierarchy>')+12])
  except (ValueError,ET.ParseError,s.SubprocessError):time.sleep(.25)
 raise AssertionError('Cannot read live TV accessibility tree')
def label(n):return (n.get('content-desc') or n.get('text') or n.get('resource-id') or n.get('class') or '')
def rect(n):return tuple(map(int,re.findall(r'-?\d+',n.get('bounds',''))))
def center(n):
 x,y,r,b=rect(n);return ((x+r)//2,(y+b)//2)
def visible(t):return [n for n in t.iter('node') if len(rect(n))==4 and n.get('enabled')=='true' and rect(n)[2]>rect(n)[0] and rect(n)[3]>rect(n)[1]]
events=[]
def shot(name):
 (out/(name+'.xml')).write_bytes(ET.tostring(dump()))
 (out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p',binary=True))
def choose(name,press=True):
 used=set()
 for i in range(24):
  items=visible(dump()); targets=[n for n in items if (label(n)==name or label(n).startswith(name+'. ')) and n.get('focusable')=='true']
  assert targets,(name,'no focusable target',[(label(n),n.get('focusable')) for n in items if n.get('clickable')=='true'][:26])
  focus=next((n for n in items if n.get('focused')=='true'),None)
  if focus is not None and (label(focus)==name or label(focus).startswith(name+'. ')):
   events.append('focus '+name)
   if press:key('KEYCODE_DPAD_CENTER');events.append('activate '+name)
   return
  if focus is None:key('KEYCODE_DPAD_DOWN');continue
  x,y=center(focus);X,Y=center(targets[0]);dx=X-x;dy=Y-y
  horiz='RIGHT' if dx>0 else 'LEFT';vert='DOWN' if dy>0 else 'UP'
  opts=([horiz,vert] if abs(dx)>=abs(dy) else [vert,horiz])+['UP','LEFT','RIGHT','DOWN']
  keyname=next((k for k in opts if (label(focus),rect(focus),k) not in used),None)
  assert keyname,('focus trap',name,label(focus),rect(focus))
  used.add((label(focus),rect(focus),keyname));key('KEYCODE_DPAD_'+keyname)
 raise AssertionError(('unreachable',name,events[-8:]))
def native(name):
 # GridView remains the sole Android focus owner. Exercise the highlighted native row/tile,
 # do not emulate clicks on its deliberately non-focusable visual subviews.
 wanted=lambda n:label(n)==name or label(n).startswith(name+', ')
 # Start with a visible section action, then go down once, exactly as with a handset remote.
 deadline=time.monotonic()+7
 while time.monotonic()<deadline and not any(wanted(n) for n in visible(dump())):time.sleep(.25)
 names=['Все файлы','Категории','Сортировка','Фильтр по статусу']
 items=visible(dump());anchor=next((x for x in names if any(n.get('focusable')=='true' and (label(n)==x or label(n).startswith(x+'. ')) for n in items)),None)
 assert anchor,('no section action for native grid',name)
 choose(anchor,False);key('KEYCODE_DPAD_DOWN')
 seen=set()
 for _ in range(24):
  items=visible(dump()); targets=[n for n in items if wanted(n)]
  assert targets,(name,'not found',[(label(n),n.get('selected')) for n in items if n.get('selected')=='true'])
  f=next((n for n in items if n.get('focused')=='true'),None)
  sel=[n for n in items if n.get('selected')=='true' and (label(n).startswith(name) or (n.get('class')=='android.widget.LinearLayout' and n.get('content-desc')))]
  if any(wanted(n) for n in sel):
   events.append('native-focus '+name);key('KEYCODE_DPAD_CENTER');events.append('activate '+name);return
  ref=sel[0] if sel else f
  if ref is None:key('KEYCODE_DPAD_DOWN');continue
  x,y=center(ref);X,Y=center(targets[0]);dx=X-x;dy=Y-y
  a,b=('RIGHT' if dx>0 else 'LEFT'),('DOWN' if dy>0 else 'UP')
  options=([a,b] if abs(dx)>=abs(dy) else [b,a])+['DOWN','LEFT','UP','RIGHT']
  sig=(label(ref),rect(ref),ref.get('focused'));d=next((z for z in options if (sig,z) not in seen),None)
  assert d,(name,'native focus trapped',sig,[(label(z),rect(z)) for z in sel])
  seen.add((sig,d));key('KEYCODE_DPAD_'+d)
 raise AssertionError(('unreachable native grid',name))
def has(name):return any(label(n)==name or n.get('text')==name for n in visible(dump()))
def start():adb('shell','am','start','-S','-W','-a','android.intent.action.MAIN','-c','android.intent.category.LEANBACK_LAUNCHER','-n',pkg+'/.MainActivity');time.sleep(.6)
def current(activity):return any(activity in l for l in adb('shell','dumpsys','activity','activities').splitlines() if 'ResumedActivity' in l or 'topResumedActivity' in l)
try:
 assert adb('shell','getprop','ro.build.version.sdk').strip()=='28'
 assert 'android.software.leanback' in adb('shell','pm','list','features')
 assert adb('shell','getprop','ro.kernel.qemu').strip()=='1' or adb('shell','getprop','ro.boot.qemu').strip()=='1'
 adb('shell','mkdir','-p','/sdcard/Download/NotesEmeraldQA')
 import tempfile
 with tempfile.TemporaryDirectory() as td:
  src=Path(td)/'Emerald-TV-photo.png'
  import struct,zlib
  def chunk(t,x):return struct.pack('>I',len(x))+t+x+struct.pack('>I',zlib.crc32(t+x)&0xffffffff)
  src.write_bytes(b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',120,80,8,2,0,0,0))+chunk(b'IDAT',zlib.compress((b'\0'+bytes([23,168,122])*120)*80))+chunk(b'IEND',b''))
  adb('push',src,'/sdcard/Download/NotesEmeraldQA/');video=Path(td)/'Emerald-TV-video.mp4'
  s.run(['ffmpeg','-hide_banner','-loglevel','error','-f','lavfi','-i','color=c=teal:s=320x180:d=24','-c:v','mpeg4','-an','-y',str(video)],check=True);adb('push',video,'/sdcard/Download/NotesEmeraldQA/')
 start();assert current('SpaceActivity'),'Cold launch did not open Space'
 shot('01-cold-space');choose('Устройства' if has('Устройства') and not has('Обмен') else 'Обмен')
 assert current('SpaceDevices'),'Exchange did not open devices';shot('02-devices');key('KEYCODE_BACK');assert current('SpaceActivity')
 choose('Ссылки');assert current('MainActivity') and has('Новая ссылка');shot('03-links')
 choose('Заметки');assert has('Новая заметка');shot('04-notes')
 choose('Новая заметка');assert current('MainActivity');shot('05-editor')
 key('KEYCODE_BACK');time.sleep(.4)
 if not has('Новая заметка'):key('KEYCODE_BACK')
 if not has('Новая заметка'):start();choose('Заметки')
 choose('Настройки');assert has('Резервная копия');shot('06-settings')
 choose('Резервная копия');shot('06-backup');key('KEYCODE_BACK');assert has('Резервная копия')
 choose('Другие действия');assert has('Данные заметок');shot('06-data-tools');key('KEYCODE_BACK')
 key('KEYCODE_BACK');choose('Пространство');assert current('SpaceActivity')
 choose('Настроить категории');shot('07-categories');key('KEYCODE_BACK');assert current('SpaceActivity')
 choose('Фильтр по статусу');shot('08-filter');key('KEYCODE_BACK')
 choose('Все файлы');choose('Сортировка');shot('09-sort');key('KEYCODE_BACK')
 key('KEYCODE_BACK')
 choose('Пространство',False);shot('10-focused')
 for k,fn,tag in [('Фото','Emerald-TV-photo.png','photo'),('Видео','Emerald-TV-video.mp4','video')]:
  native(k)
  for _ in range(7):
   if has('Категории'):break
   time.sleep(.25)
  native(fn);assert current('SpaceViewer'),(tag,'viewer not open');time.sleep(.8);shot('11-'+tag)
  key('KEYCODE_DPAD_CENTER')
  if tag=='video':
   key('KEYCODE_DPAD_DOWN');assert has('Воспроизвести') or has('Пауза'), 'no usable native player controls'
   shot('12-playback');key('KEYCODE_MEDIA_PAUSE')
  else:
   key('KEYCODE_DPAD_LEFT');key('KEYCODE_DPAD_CENTER')
  key('KEYCODE_BACK');time.sleep(.25)
  if current('SpaceViewer'):key('KEYCODE_BACK')
  assert current('SpaceActivity');key('KEYCODE_BACK');assert has('Все файлы')
 print('TV_DPAD_ONLY_PASS',json.dumps(events,ensure_ascii=False),flush=True)
finally:
 (out/'journal.json').write_text(json.dumps(events,ensure_ascii=False,indent=2))
 shot('final')
