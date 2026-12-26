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

# Numeric preference IDs remain stable, but only four dark palettes are selectable.
names_match=re.search(r'THEME_NAMES=\{(.*?)\};',s).group(1)
assert re.findall(r'"([^"]+)"',names_match)==["Obsidian · графит","Nexus Fluid","Jade · изумруд","Deep Ocean"]
assert 'i>=0&&i<THEME_NAMES.length?i:1' in s
assert 'putBoolean("fluid_surfaces",fluid)' in s
material=(Path('src/pro/veor/notes/Emerald.java').read_text())
tokens=re.search(r'MATERIALS=\{(.*?)\};',material,re.S).group(1)
surfaces=re.findall(r'\{([^{}]+)\}',tokens)
assert len(surfaces)==4
for palette,surface in zip(rows,surfaces):
 bg,card,accent,txt,mut,line,sel=[x[4:] for x in palette.split(',')]
 top,cardtop,dock=[x[4:] for x in surface.split(',')]
 assert all(contrast(fg,surf)>=4.5 for fg,surf in [(txt,top),(mut,top),(txt,cardtop),(mut,cardtop),(mut,dock)])
assert 'ValueAnimator.areAnimatorsEnabled()' in material
assert 'setEnterFadeDuration(120)' in material and 'setExitFadeDuration(90)' in material
assert 'readableTop(' in material
print("Four dark selectable palettes, compatibility aliases, readable material stops and reduced motion OK")
