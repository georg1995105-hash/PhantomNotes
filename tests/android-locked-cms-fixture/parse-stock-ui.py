"""Only selectors for public synthetic fixture + stock SystemUI; never logs accessibility XML."""
import re
import sys
import xml.etree.ElementTree as ET

stage = sys.argv[1]
b = sys.stdin.buffer.read(2*1024*1024+1)
if stage in ('keyguard-off-policy','initial-unlocked-policy'):
    # AOSP API36 dumps KeyguardServiceDelegate fields with one extra indent.
    # This is read-only observation, never command-level credential verification.
    if len(b) > 2*1024*1024:
        raise SystemExit(2)
    rows = b.decode('utf-8','strict').splitlines()
    roots = [(i, len(v)-len(v.lstrip(' '))) for i,v in enumerate(rows)
             if v.strip() == 'KeyguardServiceDelegate']
    if len(roots) != 1:
        raise SystemExit(2)
    index, indent = roots[0]
    state = {}
    for row in rows[index+1:]:
        if not row.strip():
            break
        spaces = len(row)-len(row.lstrip(' '))
        if spaces <= indent:
            break
        hit = re.fullmatch(r'([A-Za-z]+)=([A-Za-z0-9_]+)', row.strip())
        if spaces == indent+1 and hit:
            k,v = hit.groups()
            if k in state:
                raise SystemExit(2)
            state[k] = v
    expected = ({'showing':'true','screenState':'SCREEN_STATE_OFF','interactiveState':'INTERACTIVE_STATE_SLEEP'}
                if stage == 'keyguard-off-policy' else
                {'showing':'false','inputRestricted':'false','screenState':'SCREEN_STATE_ON',
                 'interactiveState':'INTERACTIVE_STATE_AWAKE'})
    expected.update({'secure':'true','deviceHasKeyguard':'true','enabled':'true','currentUser':'0'})
    if all(state.get(k)==v for k,v in expected.items()):
        print('detected')
        raise SystemExit(0)
    raise SystemExit(2)
if len(b) > 2*1024*1024 or b.count(b'<hierarchy') != 1 or b.count(b'</hierarchy>') != 1:
    raise SystemExit(2)
r = ET.fromstring(b[b.index(b'<hierarchy'):b.index(b'</hierarchy>')+len(b'</hierarchy>')])
prior = [n for n in r.iter('node') if n.get('package') == 'com.android.systemui']
pin_ids = {'com.android.systemui:id/pinEntry','com.android.systemui:id/lockPassword',
           'com.android.systemui:id/credential_input'}
if stage == 'keyguard':
    if any(n.get('resource-id') == 'com.android.systemui:id/pinEntry' for n in prior):
        print('detected')
        raise SystemExit(0)
elif stage == 'prompt':
    if (any(n.get('text') == 'Notes QA: authorize opening' for n in prior)
            and any(n.get('resource-id') in pin_ids or n.get('password') == 'true' for n in prior)):
        print('detected')
        raise SystemExit(0)
elif stage == 'open':
    for n in r.iter('node'):
        if (n.get('package') == 'pro.veor.notes.cmslockedfixtureqa'
                and n.get('text') == 'Open synthetic protected copy'
                and n.get('clickable') == 'true' and n.get('enabled') == 'true'):
            m = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', n.get('bounds', ''))
            if m:
                a,b,c,d=map(int,m.groups())
                if 0 <= a < c <= 4096 and 0 <= b < d <= 4096:
                    print((a+c)//2,(b+d)//2)
                    raise SystemExit(0)
raise SystemExit(2)
