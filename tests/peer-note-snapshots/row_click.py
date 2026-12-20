"""Exercise the actual Notes toggle with synthetic snapshots on a local JVM (no Android tap/window claim)."""
from pathlib import Path
import os, re, subprocess, sys, tempfile
root=Path(__file__).resolve().parents[2]
src=root/"src/pro/veor/notes"
stub=root/"tests/space-hub/stubs/android"
scratch=tempfile.TemporaryDirectory(prefix="notes-stale-click-")
out=Path(scratch.name)
code=(src/"MainActivity.java").read_text()
methods=[]
for name in ('currentPeerNote','togglePeerCard'):
    methods.append(re.search(r'^ private (?:boolean|void) '+name+r'\([^\n]*\)\{.*?^ \}',code,re.M|re.S).group(0))
fixture="""package pro.veor.notes;
import java.nio.charset.StandardCharsets;
import java.util.*;
final class RowClickProof {
 static final class Hub {
  SpacePeerNotes.Note current;
  SpacePeerNotes.Note peerNoteCopy(String peer,long id){
   return current!=null&&peer.equals(current.peer)&&id==current.id?current:null;
  }
 }
 final Hub peerHub=new Hub();
 String expandedPeerRow;
 boolean allow=true;
 int refreshes,changes;
 boolean canShowPeerRows(){return allow;}
 String peerKey(SpacePeerNotes.Note n){return n.peer+":"+n.id;}
 void refreshPeerRows(boolean v){refreshes++;}
 void closePeerHtml(){}
 void closePeerPdf(){}
 void stopPeerVoice(){}
 void notifyPeerCard(){changes++;}
 static void need(boolean yes,String why){if(!yes)throw new AssertionError(why);}
 static SpacePeerNotes.Note row(String peer,long id,long revision,String body,List<SpaceNotePhoto> media){
  return new SpacePeerNotes.Note(peer,"Synthetic",id,revision,"Test note",body,true,media);
 }
 public static void main(String[] args)throws Exception{
  String peer="00000000000000000000000000000001";
  RowClickProof ui=new RowClickProof();
  SpacePeerNotes.Note onScreen=row(peer,1,7,"synthetic text",Collections.emptyList());
  byte[] html="<p>Synthetic</p>".getBytes(StandardCharsets.UTF_8);
  SpaceNotePhoto item=new SpaceNotePhoto(new SpaceNotePhoto.Ref("00000000000000000000000000000002",SpaceNotePhoto.HTML,html.length),html);
  SpacePeerNotes.Note newCache=row(peer,1,7,"synthetic text",Collections.singletonList(item));
  ui.peerHub.current=newCache;
  need(!ui.currentPeerNote(onScreen),"Old copy unexpectedly passed the strict media guard");
  ui.togglePeerCard(onScreen);
  need(ui.peerKey(newCache).equals(ui.expandedPeerRow),"Clicked same note/revision but handler silently discarded the stale-media tap");
  need(ui.currentPeerNote(newCache),"Updated, authorized attachment did not remain actionable");
  for(SpacePeerNotes.Note disallowed:Arrays.asList(null,row(peer,1,8,"next revision",newCache.photos),
      row(peer,1,7,"different content under same revision",newCache.photos),
      new SpacePeerNotes.Note(peer,"Synthetic",1,7,"Different title","synthetic text",true,newCache.photos),
      row(peer,2,7,"synthetic text",newCache.photos),
      row("00000000000000000000000000000003",1,7,"synthetic text",newCache.photos),
      new SpacePeerNotes.Note(peer,"Synthetic",1,7,"Test note","synthetic text",false,Collections.emptyList()))){
   ui.expandedPeerRow=null;ui.peerHub.current=disallowed;ui.togglePeerCard(onScreen);
   need(ui.expandedPeerRow==null,"Opened absent, replaced, or foreign note");
  }
  ui.expandedPeerRow=null;ui.peerHub.current=newCache;ui.allow=false;ui.togglePeerCard(onScreen);
  need(ui.expandedPeerRow==null,"Opened note while access was disabled");
  System.out.println("PASS: actual row handler accommodates stale media only, retaining the exact media guard");
 }
""" + "\n".join(methods) + "\n}\n"
test=out/"RowClickProof.java"
test.write_text(fixture)
a=os.environ["ANDROID_JAR"]
subprocess.run(["javac","--release","8","-encoding","UTF-8","-classpath",a,"-d",str(out),
 str(stub/"content/Context.java"),str(stub/"content/SharedPreferences.java"),str(stub/"util/AtomicFile.java"),
 *(str(src/(n+".java")) for n in ("SpaceCode","PdfReadLease","PairedWebp","PairedMp3","PeerInertFile","SpaceNotePhoto","SpacePeerNotes")),
 str(root/"tests/peer-note-snapshots/ReceiverFixture.java"),str(test)],check=True)
sys.exit(subprocess.run(["java","-cp",str(out)+os.pathsep+a,"pro.veor.notes.RowClickProof"]).returncode)
