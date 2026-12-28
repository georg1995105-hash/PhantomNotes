# GitHub-hosted disposable test harness. Checkout and app worktrees stay untouched on the owner's servers.
from pathlib import Path
p=Path("tests/discovery-fallback-qa/DiscoveryQA.java")
s=p.read_text()
def once(t,a,b):
    if t.count(a)!=1: raise RuntimeError("Unexpected immutable fixture: "+a[:80])
    return t.replace(a,b)
s=once(s," void sourceFlow()throws Exception{",Path("tests/peer-note-qa/methods.java.inc").read_text()+"\n void sourceFlow()throws Exception{")
s=once(s,'hub.rename(NA);hub.automatic(true);hub.scan();','hub.rename(NA);')
for line in s.splitlines():
    if 'Synthetic source catalog never genuinely' in line:
        s=once(s,line,'     // No media indexing is required for a notes-only grant.')
    if 'source_actual_local_photo_catalog_ready' in line:
        s=once(s,line,'     // Intentionally do not manufacture or inspect user media.')
s=once(s,'online(peer,phase+"-source",30000);durableHint(peer,phase+"-source");','if(phase.equals("fresh")||phase.equals("proof")){online(peer,phase+"-source",30000);sourceNotes(in,out,peer);return;}\n     online(peer,phase+"-source",30000);durableHint(peer,phase+"-source");')
s=once(s,'online(peer,phase+"-receiver",30000);durableHint(peer,phase+"-receiver");','if(phase.equals("fresh")||phase.equals("proof")){online(peer,phase+"-receiver",30000);receiverNotes(in,out,peer);return;}\n    online(peer,phase+"-receiver",30000);durableHint(peer,phase+"-receiver");')
p.write_text(s)
p=Path("tests/discovery-fallback-qa/run.sh")
s=once(p.read_text(),"for version in candidate; do","for version in old candidate; do")
marker='for p in "$a" "$b"; do adb install'
assert s.count(marker)==1
p.write_text(s[:s.index(marker)]+'''for version in old candidate; do
 phase=fresh; [[ "$version" = old ]] || phase=proof
 out="$proof/$phase"; mkdir -p "$out"
 for p in "$a" "$b"; do
   # Identical fixture package and signing key. Never erase app data between old and new.
   adb install --no-incremental -r "$RUNNER_TEMP/discovery-apks/$version-$p.apk"
 done
 ticket=$(openssl rand -hex 32); first=""
 cleanup(){ if [[ -n "$first" ]]; then kill "$first" 2>/dev/null || true; fi; }
 trap cleanup EXIT
 timeout 210s adb shell am instrument -w -e phase "$phase" -e fixture_ticket "$ticket" "$a/pro.veor.notes.DiscoveryQA" > "$out/source.log" 2>&1 & first=$!
 for i in {1..70}; do grep -Eq '^INSTRUMENTATION_STATUS: port=[0-9]+' "$out/source.log" && break; kill -0 "$first" 2>/dev/null || break; sleep 1; done
 port=$(sed -nE 's/^INSTRUMENTATION_STATUS: port=([0-9]+).*/\\1/p' "$out/source.log"|tail -1)
 if ! [[ "$port" =~ ^[0-9]+$ && "$port" -gt 0 && "$port" -lt 65536 ]]; then cat "$out/source.log"; exit 1; fi
 rc=0; timeout 130s adb shell am instrument -w -e phase "$phase" -e fixture_ticket "$ticket" -e fixture_port "$port" "$b/pro.veor.notes.DiscoveryQA" > "$out/receiver.log" 2>&1 || rc=$?
 if ! grep -Fq "PASS discovery $phase" "$out/receiver.log"; then adb shell am force-stop "$a"; fi
 wait "$first" || rc=1; first=""
 for pair in "a:$a" "b:$b"; do side="${pair%%:*}"; pkg="${pair#*:}"; adb pull "/sdcard/Android/data/$pkg/files/discovery-proof-$phase-$side/result.txt" "$out/$side.result" >/dev/null || true; done
 cat "$out/source.log" "$out/receiver.log"
 for f in "$out"/*.result; do test ! -f "$f" || cat "$f"; done
 grep -Fq "PASS discovery $phase" "$out/source.log"
 grep -Fq "PASS discovery $phase" "$out/receiver.log"; test "$rc" = 0
 if [[ "$phase" = fresh ]]; then grep -Fq baseline_real_grant_missing_peer_entry=true "$out/b.result"; else grep -Fq actual_dpad_read_no_private_or_trash_no_copy_denial_revoke_offline_reconnect=true "$out/b.result"; fi
 adb shell am force-stop "$a"; adb shell am force-stop "$b"
done
''')
