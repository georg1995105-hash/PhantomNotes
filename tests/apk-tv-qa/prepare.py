from pathlib import Path
import os,sys,re,shutil,subprocess
root=Path(os.environ['GITHUB_WORKSPACE']);work=Path(sys.argv[1]);phase=sys.argv[2];assert phase in ('base','candidate')
def rep(s,a,b):
 assert s.count(a)==1,'fixture anchor mismatch '+a[:80]
 return s.replace(a,b)
assert subprocess.check_output(['git','-C',str(work),'rev-parse','HEAD'],text=True).strip()==os.environ['BASE' if phase=='base' else 'CANDIDATE']
p=work/'tests/NotesPairAcceptance.java';s=p.read_text()
s=rep(s,'String ticket;int coordinatorPort;','String ticket,phase;int coordinatorPort;')
s=rep(s,'ticket=args.getString("fixture_ticket","");','phase=args.getString("phase","");ticket=args.getString("fixture_ticket","");')
i=s.index('    void source()throws Exception{');j=s.index('    public void onStart(){',i)
s=s[:i]+'    void source()throws Exception{new ApkQA(this).source();}\n    void receiver()throws Exception{new ApkQA(this).receiver();}\n'+s[j:]
s=rep(s,'}catch(Throwable failure){result.putString','}catch(Throwable failure){android.util.Log.e("APKTV28","fixture failed",failure);result.putString')
p.write_text(s);shutil.copyfile(root/'tests/apk-tv-qa/ApkQA.java',work/'tests/ApkQA.java')
p=work/'tests/run-notes-pair-acceptance.sh';s=p.read_text()
s=rep(s,'for p in "${ok[@]}"; do adb uninstall "$p" >/dev/null; done','true # Keep both app sandboxes through the in-place candidate upgrade.')
s=rep(s,"for p in \"$a\" \"$b\"; do ! adb shell pm list packages | tr -d '\\r' | grep -Fxq \"package:$p\"; done",'true')
s=rep(s,'adb shell wm size 640x1280; adb shell wm density 320','true # untouched native TV layout')
s=rep(s,'tests/NotesPairAcceptance.java','tests/NotesPairAcceptance.java tests/ApkQA.java')
s=re.sub(r'^keytool -genkeypair .*?fixture\.p12.*?$', 'cp "$RUNNER_TEMP/fixture.p12" "$tmp/fixture.p12"',s,flags=re.M)
s=rep(s,' <instrumentation android:name=', ' <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE"/><uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES"/>\n <instrumentation android:name=')
s=rep(s,'  <activity android:name="pro.veor.notes.SpaceDevices"', '  <receiver android:name="pro.veor.notes.SpaceSplitInstaller&#36;Result" android:exported="false"/>\n  <activity android:name="pro.veor.notes.SpaceActivity" android:exported="false"/><activity android:name="pro.veor.notes.MainActivity" android:exported="false"/>\n  <activity android:name="pro.veor.notes.SpaceDevices"')
s=rep(s,'adb install --no-incremental -g "$tmp/$p.signed.apk"; ok+=("$p")','adb install -r --no-incremental -g "$tmp/$p.signed.apk"; ok+=("$p"); adb shell pm grant "$p" android.permission.READ_EXTERNAL_STORAGE; adb shell appops set "$p" REQUEST_INSTALL_PACKAGES allow')
s=s.replace('timeout 110s adb','timeout 340s adb').replace('timeout 65s adb','timeout 300s adb').replace('for i in {1..60}','for i in {1..90}')
s=s.replace('-e fixture_ticket "$ticket"','-e phase '+phase+' -e fixture_ticket "$ticket"')
s=rep(s,"echo 'PASS: visible 320dp QR and separate identities; paired live text, consent and revocation. Synthetic camera result; not a physical camera test.'","echo 'APK fixture through two isolated Notes UIDs completed'")
p=work/'tests/run-apk-fixture.sh';p.write_text(s);subprocess.run(['bash',str(p)],cwd=work,check=True)
