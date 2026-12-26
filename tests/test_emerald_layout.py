"""Report geometry on real Android view trees, using only disposable emulated data."""
import os,subprocess as s,time,re,json
from pathlib import Path
from test_space_visual import adb,dump,wait,tap,label,bounds
from xml.etree import ElementTree as ET
out=Path('android-proof/emerald-layout');out.mkdir(parents=True,exist_ok=True)
pkg='pro.veor.notes'
def shot(n):
 # Android's own screenrecord honors FLAG_SECURE. Only synthetic unlocked app screens
 # are captured. Do not use the broken emulator screencap raw-buffer path on API37.
 import tempfile,subprocess
 t=dump()
 (out/(n+'.xml')).write_bytes(ET.tostring(t))
 with tempfile.TemporaryDirectory() as td:
  guest='/data/local/tmp/emerald-layout-'+n+'.mp4';host=Path(td)/'render.mp4'
  adb('shell','screenrecord','--time-limit','2','--bit-rate','8000000',guest)
  adb('pull',guest,str(host));adb('shell','rm','-f',guest)
  assert host.stat().st_size>1000,'Android screenrecord produced no frames'
  subprocess.run(['ffmpeg','-hide_banner','-loglevel','error','-y','-i',str(host),'-frames:v','1','-threads','1',str(out/(n+'.png'))],check=True)
  assert (out/(n+'.png')).read_bytes().startswith(bytes.fromhex('89504e470d0a1a0a'))
 return t
def go():adb('shell','am','start','-S','-W','-a','android.intent.action.MAIN','-c','android.intent.category.LAUNCHER','-n',pkg+'/.MainActivity')
def size(w,h,dp):
 adb('shell','wm','size',f'{w}x{h}');adb('shell','wm','density',str(dp));go()
def allnodes(t):return t.iter('node')
def button(t,n):return next(r for r in allnodes(t) if label(r)==n and r.get('clickable')=='true')
def contains(t,n):return any(label(r)==n or r.get('text')==n for r in allnodes(t))
try:
 assert adb('shell','getprop','ro.build.version.sdk').strip()=='37'
 assert adb('shell','getprop','ro.kernel.qemu').strip()=='1' or adb('shell','getprop','ro.boot.qemu').strip()=='1'
 for name,w,h,d in [('phone',1008,2240,420),('tablet-land',1680,1120,240),('tablet-port',1120,1680,240)]:
  size(w,h,d);wait('Заметки');t=shot(name+'-home')
  if name=='phone':
   nav=[bounds(button(t,n)) for n in ('Ссылки','Заметки','Устройства')];assert len({r[1] for r in nav})==1 and nav[0][1]>h/2
   tap(button(t,'Устройства'))
  else:
   nav=[bounds(button(t,n)) for n in ('Ссылки','Заметки','Пространство','Обмен','Настройки')];assert len({r[0] for r in nav})==1 and nav[0][0]<w/4
   tap(button(t,'Пространство'))
  wait('Все файлы');t=shot(name+'-space')
  assert not contains(t,'Сведения и действия')
  if name!='phone':
   tap(wait('Все файлы'));time.sleep(.7);t=dump()
   f=next((x for x in allnodes(t) if re.search(r'QA-\d\d\.png',label(x))),None)
   if not f:raise AssertionError(('fixture unavailable in all files',name))
   tap(f);wait('Сведения и действия');t=shot(name+'-inspection');assert contains(t,'Открыть')
   tap(wait('Закрыть'));time.sleep(.3);assert not contains(dump(),'Сведения и действия')
 print('EMERALD_LAYOUT_PASS phone, landscape tablet, portrait tablet, real selected-file inspector.')
finally:
 adb('shell','wm','density','reset');adb('shell','wm','size','reset')
