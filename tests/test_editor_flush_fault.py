"""Compile exact editor flush methods with synthetic SQLite fault injection.
This is a JVM code-path check, not an Android Activity lifecycle test."""
from pathlib import Path
import re
import subprocess as sp
import tempfile

src=(Path(__file__).resolve().parents[1]/"src/pro/veor/notes/MainActivity.java").read_text()
def method(name):
    start=re.search(r"(?m)^ private (?:boolean|void) "+name+r"\(",src).start()
    a=src.index("{",start);n=1;b=a+1
    while n:
        if src[b]=="{":n+=1
        if src[b]=="}":n-=1
        b+=1
    return src[start:b]

main='''
import java.util.*;
import java.util.concurrent.*;
import android.database.sqlite.*;
class EditorOracle {
 static final int INPUT_METHOD_SERVICE=3;
 static class InputMethodManager {void hideSoftInputFromWindow(Object u,int i){}}
 Object getSystemService(int t){return new InputMethodManager();}
 static class TestRoot {Object getWindowToken(){return this;}} final TestRoot root=new TestRoot();
 volatile long saveRevision; long editing=103,authorizedNote=-1,editorDbRevision=1,transcriptDraftToClear=-1;
 boolean dictating,importing,foreground=true,home,cleared,editorSaveNotice;
 final class Edit {String text;Edit(String v){text=v;}String getText(){return text;}}
 Edit title=new Edit("label"),body=new Edit("pending edit");
 Object tabletAdapter=null;
 void updateTabletTitle(Store.Note n,String t,String b){}
 boolean allowed(Store.Note n){return true;}
 static final class NoteFormatting{static class Range{}static String write(List<Range> r,String b){return "";}}
 List<NoteFormatting.Range> formattingRanges(String body){return Collections.emptyList();}
 final class Store{
  final class Note{String title="label",body="previous",mono="";boolean secure;long changed=1;}
  final Note note=new Note();final SQLiteDatabase db=new SQLiteDatabase();
  SQLiteDatabase getWritableDatabase(){if(db.phase==1)throw new SQLiteException("open");return db;}
  Note get(long id){return db.phase==5?null:note;} long save(long id,String t,String b,String m){if(db.phase==3)throw new SQLiteException("write");db.change=()->{note.title=t;note.body=b;note.changed++;};return note.changed+1;}
  void pruneEmpty(long id){}
  final class Attachment{}
  List<Attachment> files(long id){return Collections.emptyList();}
  void setPin(long id,byte[] salt,byte[] digest){note.secure=digest!=null;}
 }
 final Store store=new Store();
 final Executor noteWrites=Runnable::run;
 final class H{void removeCallbacks(Runnable r){}} final H handler=new H(); final Runnable savePending=()->{};
 void runOnUiThread(Runnable r){r.run();}
 int errors;
 void toast(String s){if(s.contains("сохран"))errors++;}
 void cancelVoice(){} void stopDictation(boolean b){}
 void clearDraft(long id){cleared=true;}
 void pruneCurrentBlank(){}
 static class Intent {static final int FLAG_GRANT_READ_URI_PERMISSION=1;}
 Object uri(Store.Attachment a){return a;}
 void revokeUriPermission(Object uri,int flags){}
 boolean unlocked=true;
 void showAppLock(){throw new AssertionError();}
 void showHomeAfterFlush(){home=true;}
 static class Writes{boolean canDelete(long id){return true;}} final Writes attachmentWrites=new Writes();
'''
tail='''
 public static void main(String[]args){
  for(int phase=1;phase<=5;phase++){
    EditorOracle f=new EditorOracle(); f.store.db.phase=phase;
    f.back();
    if(f.home||f.errors!=1||!f.body.getText().equals("pending edit")||!f.store.note.body.equals("previous"))
      throw new AssertionError("failed flush allowed exit, lost edit, or hides error, phase="+phase);
    f.store.db.phase=0;f.back();
    if(!f.home||!f.store.note.body.equals("pending edit"))throw new AssertionError("retry didn't persist");
  }
  EditorOracle pin=new EditorOracle();
  pin.saveProtection(pin.editing,new byte[16],new byte[32]);
  if(!pin.home||pin.errors!=0||!pin.store.note.secure||!"pending edit".equals(pin.store.note.body))
    throw new AssertionError("PIN transition must save before locking and leave editor");
  EditorOracle failed=new EditorOracle();failed.store.db.phase=3;
  failed.saveProtection(failed.editing,new byte[16],new byte[32]);
  if(failed.home||failed.store.note.secure||failed.errors!=1||!"pending edit".equals(failed.body.getText()))
    throw new AssertionError("Failed write must keep the editor and skip PIN change");
  EditorOracle locked=new EditorOracle();locked.store.note.secure=true;
  locked.back();
  if(locked.home||locked.errors!=1||!"previous".equals(locked.store.note.body))
    throw new AssertionError("Unauthorized write must still fail");
  System.out.println("PASS PIN transition, failed save and protected write refusal");
  EditorOracle f=new EditorOracle();f.store.db.phase=3;f.saveEditor(true);
  if(f.errors!=1||f.home)throw new AssertionError("background fault disappeared");
  System.out.println("PASS exact Back/flush source: transactional open/begin/write/end failure or missing note held text and reported error, succeeded on retry; background error also reported.");
 }
}
'''
db='''
package android.database.sqlite;
public class SQLiteDatabase{
 public int phase;public Runnable change;private boolean success;
 public void beginTransaction(){if(phase==2)throw new SQLiteException("begin");change=null;success=false;}
 public void setTransactionSuccessful(){success=true;}
 public void endTransaction(){if(phase==4)throw new SQLiteException("end");if(success&&change!=null)change.run();}
}
'''
exc='package android.database.sqlite; public class SQLiteException extends RuntimeException{public SQLiteException(String s){super(s);}}'
with tempfile.TemporaryDirectory(prefix="notes-editor-fault-") as d:
 p=Path(d); android=p/"android/database/sqlite";android.mkdir(parents=True)
 (android/"SQLiteDatabase.java").write_text(db);(android/"SQLiteException.java").write_text(exc)
 (p/"EditorOracle.java").write_text(main+"\n".join(method(n) for n in ("flush","back","saveEditor","editorSaveFailure","saveProtection","showHome"))+tail)
 sp.run(["javac","-d",d,*map(str,p.rglob("*.java"))],check=True,timeout=45)
 sp.run(["java","-cp",d,"EditorOracle"],check=True,timeout=20)
