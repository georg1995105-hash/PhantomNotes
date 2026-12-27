#!/usr/bin/env python3
"""Adapt the repository's existing two-isolated-UID peer fixture inside a disposable hosted worktree.
No QR, credential, app database, keystore or personal material is collected."""
from pathlib import Path
import os, subprocess as sub, sys, re, shutil
root=Path(os.environ["GITHUB_WORKSPACE"]); work=Path(sys.argv[1]); phase=sys.argv[2]; assert phase in ("baseline","candidate")
assert sub.check_output(["git","-C",str(work),"rev-parse","HEAD"],text=True).strip()=={"baseline":"43758362f84d515373f5a11c594612e0825520da","candidate":"a3b702915f76a53464727646f88dc113f8feb924"}[phase]
def rep(s,a,b):
 assert s.count(a)==1, "Fixture changed: "+a[:80]
 return s.replace(a,b)
def between(s,a,b,repl):
 begin=s.index(a);end=s.index(b,begin)+len(b);return s[:begin]+repl+s[end:]
f=work/"tests/NotesPairAcceptance.java";s=f.read_text()
s=rep(s,'SpaceDevices d=devices();String qr=invite(d);need(!hub.notesShared(),"Default is not private");','''if(hub.code().isEmpty())hub.change(SpaceCode.fresh());
            String qr="NOTES1:"+hub.code();
            hub.rename("QA photo peer");hub.automatic(true);hub.scan();
            await(()->{for(SpaceFile q:hub.files())if(q.local&&TvPeerPhotoQA.NAME.equals(q.name))return true;return false;},"Synthetic photo missing on source");''')
s=between(s,'need(in.readInt()==1,"Missing paired/pre-consent check");','need(in.readInt()==5,"Modern pairing confirmation did not complete");','need(in.readInt()==42,"Missing completed viewer scenario");')
s=between(s,'need(!hub.self().equals(owner)&&hub.code().isEmpty()', 'need(hub.code().equals(qr.substring(7)),"Pairing mismatch");','''need(!hub.self().equals(owner),"peer identity collision");
            boolean upgrading="candidate".contentEquals(ctx.getApplicationInfo().loadLabel(ctx.getPackageManager()));
            if(upgrading)need(hub.code().equals(qr.substring(7)),"Lost established pairing on upgrade");
            else {need(hub.code().isEmpty(),"Unexpected pre-existing pairing");hub.change(new SpaceCode(qr.substring(7)).text);}
            // Enrollment uses the normal app API with a fresh disposable owner group;
            // this test does not claim to validate QR/camera. The normal authenticated
            // transport, catalogue, file reads, Space UI and remote are exercised.''')
s=between(s,'need(!hub.peerNotes(owner),"Notes already shared after pairing");','out.writeInt(5);out.flush();','new TvPeerPhotoQA(this,owner).run();out.writeInt(42);out.flush();')
s=s.replace('setSoTimeout(35000)','setSoTimeout(150000)').replace('setSoTimeout(45000)','setSoTimeout(90000)')
f.write_text(s);shutil.copyfile(root/"tests/tv-peer-qa/TvPeerPhotoQA.java",work/"tests/TvPeerPhotoQA.java")
g=work/"tests/run-notes-pair-acceptance.sh";s=g.read_text()
s=rep(s,'for p in "${ok[@]}"; do adb uninstall "$p" >/dev/null; done','true # Keep both app identities, data and pairing across in-place update.')
s=rep(s,'for p in "$a" "$b"; do ! adb shell pm list packages | tr -d \'\\r\' | grep -Fxq "package:$p"; done','true # Fresh emulator for baseline, same install for candidate.')
s=rep(s,'adb shell wm size 640x1280; adb shell wm density 320','true # Use real Android TV mode and the emulator device screen.')
s=rep(s,'tests/NotesPairAcceptance.java','tests/NotesPairAcceptance.java tests/TvPeerPhotoQA.java')
s=re.sub(r'^keytool -genkeypair .*?fixture\.p12.*?$', 'cp "$RUNNER_TEMP/tv-qa-key.p12" "$tmp/fixture.p12"',s,flags=re.M)
s=rep(s,'android:label="Disposable notes pairing fixture"', 'android:label="'+phase+'"')
s=rep(s,' <instrumentation android:name=', ' <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE"/>\n <instrumentation android:name=')
s=rep(s,'  <activity android:name="pro.veor.notes.SpaceDevices"', '  <activity android:name="pro.veor.notes.SpaceActivity" android:exported="false"/>\n  <activity android:name="pro.veor.notes.SpaceDevices"')
s=rep(s,'adb install --no-incremental -g "$tmp/$p.signed.apk"; ok+=("$p")','adb install -r --no-incremental "$tmp/$p.signed.apk"; ok+=("$p"); if [[ "$p" == "$a" ]]; then adb shell pm grant "$p" android.permission.READ_EXTERNAL_STORAGE; fi')
s=s.replace('timeout 110s adb','timeout 230s adb').replace('timeout 65s adb','timeout 170s adb').replace('Source did not expose a visible valid invitation','Source did not expose the isolated peer endpoint')
s=re.sub(r"^echo 'PASS: visible 320dp QR.*$", "echo 'PASS: two synthetic peers, remote-file viewer regression'",s,flags=re.M)
g.write_text(s)
sub.run(["bash",str(g)],cwd=work,check=True)
