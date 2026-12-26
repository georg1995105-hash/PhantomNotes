import subprocess as s, xml.etree.ElementTree as ET, re, time
from pathlib import Path
out=Path('android-proof/emerald-layout');out.mkdir(parents=True,exist_ok=True)
def cmd(*args):return s.check_output(['adb',*args],text=True,timeout=35)
def xml():
 raw=cmd('exec-out','uiautomator','dump','/dev/tty')
 return ET.fromstring(raw[raw.index('<?xml'):raw.rindex('</hierarchy>')+12])
cmd('shell','wm','size','1200x1900');cmd('shell','wm','density','240')
cmd('shell','settings','put','system','accelerometer_rotation','0');cmd('shell','settings','put','system','user_rotation','0')
cmd('shell','am','start','-S','-W','-n','pro.veor.notes/.MainActivity');time.sleep(1)
for _ in range(4):
 t=xml();nodes=[n for n in t.iter('node') if n.get('text')=='Пространство' and n.get('focusable')=='true']
 if nodes:break
 time.sleep(.5)
assert len(nodes)==1,[(n.get('text'),n.get('bounds')) for n in t.iter('node') if n.get('text')]
n=nodes[0];x,y,r,b=map(int,re.findall(r'-?\d+',n.get('bounds')));assert r-x>=140 and y>0,(x,y,r,b)
(out/'tablet-portrait-rail.xml').write_bytes(ET.tostring(t));(out/'tablet-portrait-rail.png').write_bytes(s.check_output(['adb','exec-out','screencap','-p']))
print('PORTRAIT_RAIL',n.get('text'),n.get('bounds'),r-x)
