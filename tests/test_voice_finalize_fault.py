"""Exercise exact dictation finalize/restore methods with synthetic Android and SQLite faults."""
from pathlib import Path
import re, subprocess as sp, tempfile
src=(Path(__file__).resolve().parents[1]/"src/pro/veor/notes/MainActivity.java").read_text()

def method(name):
    start=re.search(r"(?m)^ private (?:boolean|void) "+name+r"\(",src).start()
    a=src.index("{",start); n=1; b=a+1
    while n:
        n+=(src[b]=="{")-(src[b]=="}")
        b+=1
    return src[start:b]
main='''
import android.database.sqlite.*;
import android.database.*;
import java.util.*;
import java.util.concurrent.*;
class VoiceOracle {
 long editing=1,authorizedNote=-1;
 boolean unlocked=true,foreground=true,editorSaveNotice,voiceSaveNotice,dictating=true,dictationStopping=true;
 final int VOICE_CONTINUE=0;
 int emptyTextSize=17,voiceIntent=1,errors,voiceCaret;
 long voiceNote=editing;
 long saveRevision;
 String persisted="Первый текст.",draft="тестовая фраза";
 boolean secure;
 long writes;
 final Edit title=new Edit("Имя заметки");
 Edit body=new Edit(persisted);
 final Store store=new Store();
 final class Store{
  final SQLiteDatabase db=new SQLiteDatabase();
  SQLiteDatabase getReadableDatabase(){return db;}
  SQLiteDatabase getWritableDatabase(){if(db.phase==1)throw new SQLiteException("open");return db;}
  final class Note{String title="Имя заметки",body=persisted,mono="";boolean secure=VoiceOracle.this.secure;long changed=1;}
  Note get(long id){return new Note();}
  void save(long id,String title,String body,String meta){
   if(db.phase==3)throw new SQLiteException("write");db.stage(()->{persisted=body;writes++;});
  }
 }
 static class Editable implements CharSequence{
  final StringBuilder b;Editable(String s){b=new StringBuilder(s);}
  public char charAt(int n){return b.charAt(n);}public int length(){return b.length();}
  public CharSequence subSequence(int a,int z){return b.subSequence(a,z);}
  public String toString(){return b.toString();}
  void insert(int at,String s){b.insert(at,s);}
 }
 static final class Edit{
  final Editable body;Edit(String s){body=new Editable(s);}
  Editable getText(){return body;}
  void setSelection(int i){}boolean hasFocus(){return true;}int getSelectionEnd(){return body.length();}
  void post(Runnable r){r.run();}
 }
 static final class SpannableStringBuilder extends Editable{
  SpannableStringBuilder(Editable e){super(e.toString());}
  void setSpan(SizeSpan s,int a,int b,int flags){}
 }
 static final class SizeSpan{SizeSpan(int size){}}
 static final class Spanned{static final int SPAN_INCLUSIVE_INCLUSIVE=18;}
 static class NoteFormatting {
  static class Range{}
  static String write(List<Range> r,CharSequence b){return "";}
 }
 List<NoteFormatting.Range> formattingRanges(Editable e){return Collections.emptyList();}
 final Executor noteWrites=Runnable::run;
 final static class H {void removeCallbacks(Runnable r){}}
 final H handler=new H();final Runnable savePending=()->{};
 final static class AttachmentWrites{boolean audioPending(long id){return false;}}
 final AttachmentWrites attachmentWrites=new AttachmentWrites();
 boolean allowed(Store.Note n){return n!=null&&(!n.secure||authorizedNote==editing);}
 Object tabletAdapter=new Object();
 void updateTabletTitle(Store.Note n,String t,String b){}
 int restored;
 void toast(String msg){if(msg.startsWith("Восстановлен"))restored++;else errors++;}
 void voiceMessage(String msg){errors++;}
 void stopDictation(boolean keep){dictating=false;dictationStopping=false;}
 void ensure(boolean good,String msg){if(!good)throw new AssertionError(msg);}
 void runOnUiThread(Runnable r){r.run();}
'''
tail='''

 public static void main(String[] args) {
  // For each failure verify that the existing draft AND the pre-insert live body survive.
  for(int phase=1;phase<=5;phase++){
   VoiceOracle f=new VoiceOracle(); SQLiteDatabase db=f.store.db;
   String original=f.persisted;db.draft("прежний черновик",original.length());db.phase=phase;
   f.ensure(!f.commitDraft(f.draft),"mistook transaction failure for success at "+phase);
   f.ensure(f.body.getText().toString().equals(original)&&f.persisted.equals(original)
    &&db.hasDraft()&&f.errors==1&&f.dictating&&!f.dictationStopping,"failed attempt lost editor or draft at "+phase);
   db.phase=0;f.flush();f.ensure(f.persisted.equals(original)&&db.hasDraft(),"autosave wrote unstaged text");
   f.ensure(f.commitDraft(f.draft)&&!f.dictating&&!db.hasDraft()&&f.writes==1,"explicit retry did not save exactly once");
   f.ensure(f.persisted.equals("Первый текст. Тестовая фраза")&&f.persisted.equals(f.body.getText().toString()),"staged text differs from editor");
  }
  VoiceOracle f=new VoiceOracle();SQLiteDatabase db=f.store.db;
  int at=f.persisted.length();db.draft(f.draft,at);f.dictating=false;
  f.secure=true;f.ensure(!f.restoreDraft(1)&&db.hasDraft()&&f.writes==0,"restored a protected draft without auth");
  f.authorizedNote=f.editing;
  f.ensure(!f.insertTranscript(f.draft,1,at,"другая версия")&&db.hasDraft()&&f.writes==0,"stale draft accepted");
  db.phase=3;
  f.ensure(!f.restoreDraft(1)&&db.hasDraft()&&f.restored==0,"restoration claimed success before commit");
  db.phase=0;
  f.ensure(f.restoreDraft(1)&&f.restoreDraft(1)&&f.restored==1&&f.writes==1&&!db.hasDraft(),"restored twice or skipped");
  System.out.println("PASS voice finalize: failed open/begin/write/commit/delete preserve prior draft and UI; one retry; stale/locked recovery refused; one authorized restore.");
 }

}
'''
db='''
package android.database.sqlite;
import android.database.Cursor;
import java.util.*;
public class SQLiteDatabase{
 static class Tx{final List<Runnable> ops=new ArrayList<>();boolean ok,failed;}
 final Deque<Tx> stack=new ArrayDeque<>();public int phase;
 String draft;int caret;
 public void draft(String value,int at){draft=value;caret=at;}
 public boolean hasDraft(){return draft!=null;}
 public void beginTransaction(){if(phase==2)throw new SQLiteException("begin");stack.push(new Tx());}
 public void setTransactionSuccessful(){stack.peek().ok=true;}
 public void endTransaction(){Tx done=stack.pop();if(phase==4)throw new SQLiteException("commit");boolean commit=done.ok&&!done.failed;
  if(stack.isEmpty()){if(commit)done.ops.forEach(Runnable::run);}
  else if(commit)stack.peek().ops.addAll(done.ops);else stack.peek().failed=true;
 }
 public void stage(Runnable r){if(stack.isEmpty())r.run();else stack.peek().ops.add(r);}
 public int delete(String table,String where,String[] args){if(phase==5)throw new SQLiteException("injected draft delete");
  if(draft==null||args.length==3&&(!draft.equals(args[1])||caret!=Integer.parseInt(args[2])))return 0;
  stage(()->draft=null);return 1;}
 public Cursor rawQuery(String query,String[] args){return new Cursor(draft,caret);}
}
'''
cursor='''package android.database;
public class Cursor implements AutoCloseable{
 final String value;final int at;public Cursor(String value,int at){this.value=value;this.at=at;}
 public boolean moveToFirst(){return value!=null;}public String getString(int n){return value;}
 public int getInt(int n){return at;}public void close(){}
}
'''
exc='package android.database.sqlite; public class SQLiteException extends RuntimeException{public SQLiteException(String s){super(s);}}'
with tempfile.TemporaryDirectory(prefix="notes-voice-fault-") as d:
 p=Path(d); android=p/"android/database/sqlite";android.mkdir(parents=True)
 (android/"SQLiteDatabase.java").write_text(db);(android/"SQLiteException.java").write_text(exc)
 (android.parent/"Cursor.java").write_text(cursor)
 (p/"VoiceOracle.java").write_text(main+"\n".join(method(n) for n in ("insertTranscript","restoreDraft","commitDraft","transcriptSaveFailure","clearDraft","flush","saveEditor","editorSaveFailure"))+tail)
 sp.run(["javac","-d",d,*map(str,p.rglob("*.java"))],check=True,timeout=45)
 sp.run(["java","-cp",d,"VoiceOracle"],check=True,timeout=20)
