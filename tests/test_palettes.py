import re
from pathlib import Path
from xml.etree import ElementTree as ET

source = Path("src/pro/veor/notes/NotesAppearance.java").read_text()
styles = ET.parse("res/values/styles.xml").getroot()
android = "{http://schemas.android.com/apk/res/android}"

def luminance(color):
    rgb = [(color >> shift & 255) / 255 for shift in (16, 8, 0)]
    return sum(weight * (value / 12.92 if value <= .04045 else ((value + .055) / 1.055) ** 2.4)
               for weight, value in zip((.2126, .7152, .0722), rgb))

def contrast(a, b):
    lo, hi = sorted((luminance(a), luminance(b)))
    return (hi + .05) / (lo + .05)

def mix(first, second, weight):
    return sum(round((first >> shift & 255) * (1 - weight) +
                     (second >> shift & 255) * weight) << shift for shift in (16, 8, 0))

def style_items(name):
    style = styles.find(f"style[@name='{name}']")
    return {item.attrib["name"]: item.text.upper() for item in style}

rows = re.findall(r'^    \w+\((\d+), "([^"]+)", "([^"]+)",(.*?)\)', source, re.M | re.S)
assert [(int(id_), name) for id_, name, _, _ in rows] == [
    (0, "Titanium Frost"), (6, "Aurora Glass"), (2, "Volt Studio"),
    (1, "Nexus Fluid"), (3, "Deep Ocean"),
]
assert "return NEXUS;" in source and 'getInt("theme",2)' in source
for _, name, style, values in rows:
    colors = [int(value, 16) for value in re.findall(r"0xff[0-9a-f]{6}", values)]
    (base, text, muted, accent, accent_ink, note, pinned, note_text, note_muted, _,
     tile, tile_text, tile_muted, controls, _, dock, selected, selected_ink,
     *icons) = colors
    assert len(icons) == 10
    def limit_dark(top):
        cap = (min(luminance(fg) for fg in (muted, note_muted, tile_muted, *icons)) + .05)/4.55-.05
        while luminance(top)>cap:
            top = mix(top, 0, .045)
        return top
    def glass_stops(fill):
        return (limit_dark(mix(fill,accent,.37)),mix(fill,base,.28),mix(base,0,.55))
    def lit_stops(fill):
        return (mix(fill,0xffffff,.36),mix(fill,accent,.55))
    pairs = [(text, base), (muted, base), (text, controls), (muted, controls), (muted, dock),
             (accent_ink, accent), (selected_ink, selected),
             (accent, mix(controls, accent, .13)), (muted, mix(controls, accent, .13))]
    pairs += [(fg, fill) for fg in (note_text, note_muted) for fill in (note, pinned, *glass_stops(note), *glass_stops(pinned))]
    pairs += [(fg, fill) for fg in (tile_text, tile_muted, *icons) for fill in (tile, *glass_stops(tile))]
    pairs += [(fg, fill) for fg in (text, muted) for fill in (*glass_stops(controls), *glass_stops(dock))]
    pairs += [(accent_ink, fill) for fill in lit_stops(accent)]
    active_ink = 0x26354b if style == "Aurora" else selected_ink
    pairs += [(active_ink, fill) for fill in (lit_stops(selected) if luminance(active_ink)<.25 else glass_stops(selected))]
    backdrop_top = (0x393558 if style=="Aurora" else 0x102936 if style=="Ocean" else base)
    pairs += [(fg, fill) for fg in (text,muted) for fill in (limit_dark(mix(backdrop_top,accent,.20)),mix(base,accent,.075),mix(base,0,.35))]
    for ink, fill in ((muted, dock), (0x26354b if style == "Aurora" else selected_ink, selected)):
        feedback = 0 if luminance(ink) > .5 else 0xffffff
        pairs.append((ink, mix(fill, feedback, .12)))
    if style == "Aurora":
        pairs += [(note_muted, stop) for stop in (0x4c4967, 0x365967)]
        pairs += [(0x26354b, stop) for stop in (0xc7b9f4, 0xb1e6eb)]
    if style == "Nexus":
        pairs += [(note_muted, stop) for stop in (0x43557a, 0x2e405e)]
    for fg, fill in pairs:
        assert contrast(fg, fill) >= 4.5, (name, f"{fg:06x}", f"{fill:06x}", contrast(fg, fill))
    items = style_items("Notes" + style)
    assert items["android:windowBackground"] == f"#{base & 0xffffff:06X}"
    assert items["android:colorAccent"] == f"#{accent & 0xffffff:06X}"
    dialog = ET.parse(f"res/drawable/dialog_{style.lower()}.xml").getroot().find("solid")
    assert dialog.get(android + "color").upper() == f"#{controls & 0xffffff:06X}"
    print(name, "contrast and native resources OK")

main = Path("src/pro/veor/notes/MainActivity.java").read_text()
material = Path("src/pro/veor/notes/Emerald.java").read_text()
assert 'putBoolean("fluid_surfaces",fluid)' in main
assert "ValueAnimator.areAnimatorsEnabled()" in material
assert "setEnterFadeDuration(120)" in material and "setExitFadeDuration(90)" in material
