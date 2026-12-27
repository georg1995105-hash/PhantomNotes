#!/usr/bin/env python3
"""Build a test-only companion with the same app classes; no production hooks.
Only called on an isolated GitHub-hosted AVD. The test packages retain their
own synthetic group/identity across the base -> candidate in-place upgrade
and the subsequent process restart."""
from pathlib import Path
import os, subprocess as sub, sys, re, shutil
root=Path(os.environ["GITHUB_WORKSPACE"]); work=Path(sys.argv[1]); phase=sys.argv[2]
assert phase in ("base","online","toggle","reopen","layout")
assert sub.check_output(["git","-C",str(work),"rev-parse","HEAD"],text=True).strip()==(os.environ["BASE"] if phase=="base" else os.environ["CANDIDATE"])
def rep(s,a,b):
 assert s.count(a)==1, "Fixture changed: "+a[:80]
 return s.replace(a,b)
template=(work/"tests/run-notes-pair-acceptance.sh").read_text()
if phase in ("base","online","layout"):
 f=work/"tests/NotesPairAcceptance.java";s=f.read_text()
 s=rep(s,"String ticket;int coordinatorPort;","String ticket,phase;int coordinatorPort;")
 s=rep(s,'ticket=args.getString("fixture_ticket","");','phase=args.getString("fixture_phase","");ticket=args.getString("fixture_ticket","");')
 begin=s.index("    void source()throws Exception{");end=s.index("    public void onStart(){",begin)
 s=s[:begin]+"""    void source()throws Exception{new LanSpaceQA(this).source();}
    void receiver()throws Exception{new LanSpaceQA(this).receiver();}
"""+s[end:]
 f.write_text(s);shutil.copyfile(root/"tests/lan-space-qa/LanSpaceQA.java",work/"tests/LanSpaceQA.java")
g=work/"tests/run-lan-space-qa.sh";s=template
s=rep(s,'for p in "${ok[@]}"; do adb uninstall "$p" >/dev/null; done','true # Keep both synthetic identities, data and pairing across in-place update.')
s=rep(s,'for p in "$a" "$b"; do ! adb shell pm list packages | tr -d \'\\r\' | grep -Fxq "package:$p"; done','true # Fresh emulator for baseline, same install for candidate.')
s=rep(s,'adb shell wm size 640x1280; adb shell wm density 320','true # Do not fake TV configuration: actual Android TV AVD.')
s=rep(s,'tests/NotesPairAcceptance.java','tests/NotesPairAcceptance.java tests/LanSpaceQA.java')
s=re.sub(r'^keytool -genkeypair .*?fixture\.p12.*?$', 'cp "$RUNNER_TEMP/lan-qa-key.p12" "$tmp/fixture.p12"',s,flags=re.M)
s=rep(s,'android:label="Disposable notes pairing fixture"', 'android:label="LAN TV QA"')
s=rep(s,' <instrumentation android:name=', ' <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE"/>\n <instrumentation android:name=')
s=rep(s,'  <activity android:name="pro.veor.notes.SpaceDevices"', '  <activity android:name="pro.veor.notes.MainActivity" android:launchMode="singleTop" android:exported="false"/>\n  <activity android:name="pro.veor.notes.SpaceActivity" android:exported="false"/>\n  <activity android:name="pro.veor.notes.SpaceDevices"')
s=rep(s,'adb install --no-incremental -g "$tmp/$p.signed.apk"; ok+=("$p")','adb install -r --no-incremental "$tmp/$p.signed.apk"; ok+=("$p"); if [[ "$p" == "$a" ]]; then adb shell pm grant "$p" android.permission.READ_EXTERNAL_STORAGE; fi')
if phase in ("toggle","reopen"):
 start=s.index('mkdir "$tmp/classes"');end=s.index('ticket=$(openssl',start)
 s=s[:start]+"# Reuse same installed candidate, without APK rebuild.\n"+s[end:]
s=s.replace('timeout 110s adb','timeout 245s adb').replace('timeout 65s adb','timeout 210s adb').replace('Source did not expose a visible valid invitation','Source did not expose synthetic coordination endpoint')
s=rep(s,'-e fixture_ticket "$ticket" "$a/','-e fixture_phase '+phase+' -e fixture_ticket "$ticket" "$a/')
s=rep(s,'-e fixture_ticket "$ticket" -e fixture_port "$port" "$b/','-e fixture_phase '+phase+' -e fixture_ticket "$ticket" -e fixture_port "$port" "$b/')
s=re.sub(r"^echo 'PASS: visible 320dp QR.*$", "echo 'PASS: LAN Space QA "+phase+"'",s,flags=re.M)
g.write_text(s);sub.run(["bash",str(g)],cwd=work,check=True)
