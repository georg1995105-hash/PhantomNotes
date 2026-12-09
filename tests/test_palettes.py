import re, xml.etree.ElementTree as ET
from pathlib import Path
s=Path('src/pro/veor/notes/MainActivity.java').read_text()
palettes=re.search(r'PALETTES=\{(.*?)\};',s).group(1)
rows=re.findall(r'\{([^{}]+)\}',palettes)
styles=ET.parse('res/values/styles.xml').getroot()
def lum(h):
 rgb=[int(h[i:i+2],16)/255 for i in (0,2,4)]
 return sum(w*(v/12.92 if v<=.04045 else ((v+.055)/1.055)**2.4) for w,v in zip((.2126,.7152,.0722),rgb))
def contrast(a,b):
 a,b=sorted([lum(a),lum(b)])
 return (b+.05)/(a+.05)
names=['Graphite','Midnight','Forest','Plum','Paper','Snow']
assert len(rows)==len(names)
for name,row in zip(names,rows):
 bg,card,accent,txt,mut,line,sel=[x[4:] for x in row.split(',')]
 for fg,surface in [(txt,bg),(txt,card),(mut,bg),(mut,card),(accent,bg),(accent,card),(accent,sel)]:
  assert contrast(fg,surface)>=4.5,(name,fg,surface,contrast(fg,surface))
 items={x.attrib['name']:x.text.upper() for x in styles.find(f"style[@name='Notes{name}']")}
 assert items['android:windowBackground']=='#'+bg.upper()
 assert items['android:colorAccent']=='#'+accent.upper()
 dialog=ET.parse(f'res/drawable/dialog_{name.lower()}.xml').getroot().find('solid')
 assert list(dialog.attrib.values())[0].upper()=='#'+card.upper()
 print(name,'contrast and resource consistency OK')
