package pro.veor.notes;
import android.content.*;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.sqlite.*;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.*;

final class Store extends SQLiteOpenHelper {
 final Context ctx;
 private final boolean automaticCleanup;
 Store(Context c){this(c,true);}
 Store(Context c,boolean automaticCleanup){
  super(c,"notes.db",null,3);
  ctx=c.getApplicationContext();this.automaticCleanup=automaticCleanup;
 }
 void wakeCleanup(){if(automaticCleanup)AttachmentCleanup.wake(ctx);}
 public void onConfigure(SQLiteDatabase db){db.setForeignKeyConstraintsEnabled(true);}
 public void onOpen(SQLiteDatabase d){super.onOpen(d);if(!d.isReadOnly()){
  d.execSQL("CREATE INDEX IF NOT EXISTS attachments_note ON attachments(note)");
  d.execSQL("CREATE TABLE IF NOT EXISTS note_pin(note INTEGER PRIMARY KEY REFERENCES notes(id) ON DELETE CASCADE,salt BLOB NOT NULL, digest BLOB NOT NULL, failures INTEGER NOT NULL DEFAULT 0, retry INTEGER NOT NULL DEFAULT 0)");
  d.execSQL("CREATE TABLE IF NOT EXISTS voice_draft(note INTEGER PRIMARY KEY REFERENCES notes(id) ON DELETE CASCADE, text TEXT NOT NULL, caret INTEGER NOT NULL)");
  d.execSQL("CREATE TABLE IF NOT EXISTS note_local_state(note INTEGER PRIMARY KEY REFERENCES notes(id) ON DELETE CASCADE, hidden INTEGER NOT NULL DEFAULT 0, isolated INTEGER NOT NULL DEFAULT 0)");
 d.execSQL("CREATE TABLE IF NOT EXISTS note_recovered_revision(scope TEXT NOT NULL, revision TEXT NOT NULL, note INTEGER NOT NULL REFERENCES notes(id) ON DELETE CASCADE, PRIMARY KEY(scope,revision))");
 NoteSyncDb.initialize(d);
 AttachmentCleanup.initialize(d);
 if(automaticCleanup&&AttachmentCleanup.pending(d))wakeCleanup();
 }}
 public void onCreate(SQLiteDatabase d){
  d.execSQL("CREATE TABLE notes(id INTEGER PRIMARY KEY, kind INTEGER NOT NULL, title TEXT NOT NULL DEFAULT '', body TEXT NOT NULL DEFAULT '', changed INTEGER NOT NULL, pinned INTEGER NOT NULL DEFAULT 0, protected_note INTEGER NOT NULL DEFAULT 0, mono_ranges TEXT NOT NULL DEFAULT '')");
  d.execSQL("CREATE TABLE attachments(id TEXT PRIMARY KEY, note INTEGER NOT NULL REFERENCES notes(id) ON DELETE CASCADE, name TEXT NOT NULL, mime TEXT NOT NULL, size INTEGER NOT NULL)");
  d.execSQL("CREATE INDEX note_kind ON notes(kind,pinned,changed)");
 }
 public void onUpgrade(SQLiteDatabase d,int a,int b){if(a<2)d.execSQL("ALTER TABLE notes ADD COLUMN protected_note INTEGER NOT NULL DEFAULT 0");if(a<3)d.execSQL("ALTER TABLE notes ADD COLUMN mono_ranges TEXT NOT NULL DEFAULT ''");}
 static final class Note {
  long id,changed; int kind,attachmentCount; boolean pinned,secure,syncConflict; String title,body,mono;
  boolean matchesRevision(long target,long revision){return id==target&&changed==revision;}
 }
 static final class Attachment {String id,name,mime; long size,note;}
 Note read(Cursor c){Note n=new Note();n.id=c.getLong(0);n.kind=c.getInt(1);n.title=c.getString(2);n.body=c.getString(3);n.changed=c.getLong(4);n.pinned=c.getInt(5)!=0;n.secure=c.getInt(6)!=0;n.mono=c.getString(7);int conflict=c.getColumnIndex("sync_conflict");n.syncConflict=conflict>=0&&c.getInt(conflict)!=0;return n;}
 Note get(long id){try(Cursor c=getReadableDatabase().rawQuery("SELECT id,kind,title,body,changed,pinned,protected_note,mono_ranges FROM notes WHERE id=?",new String[]{""+id})){return c.moveToFirst()?read(c):null;}}
 List<Note> list(int kind){
  return list(kind,"",null);
 }
 List<Note> list(int kind,String query,android.os.CancellationSignal signal){
  SQLiteDatabase db=getReadableDatabase();
  List<Note> out=new ArrayList<>();
  String[] args={String.valueOf(kind)};
  NoteSearch search=query.isEmpty()?null:new NoteSearch(query);
  Set<Long> attachments=new HashSet<>();
  if(search!=null){
   String names="SELECT a.note,a.name FROM attachments a JOIN notes n ON n.id=a.note WHERE n.kind=? AND n.protected_note=0 AND NOT EXISTS(SELECT 1 FROM note_local_state WHERE note=n.id AND hidden=1)";
   try(Cursor c=db.rawQuery(names,args,signal)){
    while(c.moveToNext()){
     signal.throwIfCanceled();
     if(search.matches(c.getString(1)))attachments.add(c.getLong(0));
    }
   }
  }
  String projection=search==null
   ?"CASE WHEN protected_note=1 THEN '' ELSE substr(title,1,256) END,CASE WHEN protected_note=1 THEN '' WHEN kind=0 THEN body ELSE substr(body,1,512) END"
   :"title,body";
  String sql="SELECT id,kind,"+projection+",changed,pinned,protected_note,'',"
   +"CASE WHEN protected_note=1 THEN 0 ELSE (SELECT count(*) FROM attachments WHERE note=notes.id) END, "
   +"EXISTS(SELECT 1 FROM note_sync_ids i JOIN note_sync_conflict c ON c.uuid=i.uuid WHERE i.local=notes.id) AS sync_conflict "
   +"FROM notes WHERE kind=? AND NOT EXISTS(SELECT 1 FROM note_local_state WHERE note=notes.id AND hidden=1) AND (protected_note=1 OR length(trim(title))>0 OR length(trim(body))>0 "
   +"OR EXISTS (SELECT 1 FROM attachments WHERE note=notes.id) OR EXISTS (SELECT 1 FROM voice_draft WHERE note=notes.id))"
   +(search==null?"":" AND protected_note=0")+" ORDER BY pinned DESC,changed DESC,id DESC";
  try(Cursor c=db.rawQuery(sql,args,signal)){
   while(c.moveToNext()){
    if(signal!=null)signal.throwIfCanceled();
    Note n=read(c);
    if(search!=null){
     if(!attachments.contains(n.id)&&!search.matches(n.title)&&!search.matches(n.body))continue;
     if(n.title.length()>256)n.title=n.title.substring(0,256);
     if(kind!=0&&n.body.length()>512)n.body=n.body.substring(0,512);
    }
    n.attachmentCount=c.getInt(8);out.add(n);
   }
  }
  return out;
 }
 void migrateGlobalLock(){getWritableDatabase().execSQL("UPDATE notes SET protected_note=1");NoteSync.changed(ctx);}
 boolean hasPin(long id){
  try(Cursor c=getReadableDatabase().rawQuery("SELECT 1 FROM note_pin WHERE note=?",new String[]{""+id})){return c.moveToFirst();}
 }
 void setPin(long id,byte[] salt,byte[] digest){
  SQLiteDatabase db=getWritableDatabase();
  db.beginTransaction();
  try{
   ContentValues v=new ContentValues();
   v.put("protected_note",digest==null?0:1);
   if(db.update("notes",v,"id=?",new String[]{""+id})!=1)throw new IllegalStateException();
   db.delete("note_pin","note=?",new String[]{""+id});
   if(digest!=null){
    v.clear();v.put("note",id);v.put("salt",salt);v.put("digest",digest);
    db.insertOrThrow("note_pin",null,v);
   }
   db.setTransactionSuccessful();
  }finally{db.endTransaction();}
  NoteSync.changed(ctx);
 }
 // PIN checks run on a dedicated serial executor.
 // Zero means success, -1 a mismatch, positive values are remaining seconds.
 int checkPin(long id,String pin)throws Exception{
  SQLiteDatabase db=getWritableDatabase();
  String[] args={""+id};
  try(Cursor c=db.rawQuery("SELECT salt,digest,failures,retry FROM note_pin WHERE note=?",args)){
   if(!c.moveToFirst())throw new IllegalStateException();
   long now=System.currentTimeMillis(),left=c.getLong(3)-now;
   if(left>0)return (int)Math.min(900,(left+999)/1000);
   boolean ok=java.security.MessageDigest.isEqual(c.getBlob(1),NotePin.digest(id,c.getBlob(0),pin,false));
   if(ok&&c.getInt(2)==0&&c.getLong(3)==0)return 0;
   int failures=ok?0:c.getInt(2)+1;
   int delay=failures<5?0:Math.min(900,30<<Math.min(5,failures-5));
   ContentValues v=new ContentValues();v.put("failures",failures);v.put("retry",delay==0?0:now+delay*1000L);
   if(db.update("note_pin",v,"note=?",args)!=1)throw new IllegalStateException();
   return ok?0:delay==0?-1:delay;
  }
 }
 long create(int kind,String title,String body){ContentValues v=new ContentValues();v.put("kind",kind);v.put("title",title);v.put("body",body);v.put("changed",System.currentTimeMillis());long id=getWritableDatabase().insertOrThrow("notes",null,v);NoteSync.changed(ctx);return id;}
 void save(long id,String title,String body,String mono){ContentValues v=new ContentValues();v.put("mono_ranges",mono);v.put("title",title);v.put("body",body);v.put("changed",System.currentTimeMillis());if(getWritableDatabase().update("notes",v,"id=?",new String[]{""+id})!=1)throw new SQLiteException("Note was not updated");NoteSync.changed(ctx);}
 void pin(Note n){ContentValues v=new ContentValues();v.put("pinned",n.pinned?0:1);getWritableDatabase().update("notes",v,"id=?",new String[]{""+n.id});NoteSync.changed(ctx);}
 File dir(){File f=new File(ctx.getFilesDir(),"attachments");if(!f.exists())f.mkdirs();return f;}
 File file(String id){if(!id.matches("[a-f0-9]{32}"))throw new IllegalArgumentException("invalid id");return new File(dir(),id);}
 Attachment readA(Cursor c){Attachment a=new Attachment();a.id=c.getString(0);a.note=c.getLong(1);a.name=c.getString(2);a.mime=c.getString(3);a.size=c.getLong(4);return a;}
 List<Attachment> files(long id){List<Attachment> result=new ArrayList<>();try(Cursor c=getReadableDatabase().rawQuery("SELECT id,note,name,mime,size FROM attachments WHERE note=? ORDER BY rowid",new String[]{""+id})){while(c.moveToNext())result.add(readA(c));}return result;}
 Attachment attachment(String id){try(Cursor c=getReadableDatabase().rawQuery("SELECT id,note,name,mime,size FROM attachments WHERE id=?",new String[]{id})){return c.moveToFirst()?readA(c):null;}}
 void remove(Attachment a){remove(a,-1);}
 void remove(Attachment a,long authorizedNote){
  SQLiteDatabase db=getWritableDatabase();
  boolean queued;
  db.beginTransaction();
  try{
   Note owner=get(a.note);
   if(owner==null||hidden(a.note)||((owner.secure||hasPin(a.note))&&authorizedNote!=a.note))
    throw new SQLiteException("Attachment no longer available");
   if(db.delete("attachments","id=? AND note=? AND name=? AND mime=? AND size=?",
       new String[]{a.id,Long.toString(a.note),a.name,a.mime,Long.toString(a.size)})!=1)
    throw new SQLiteException("Attachment changed");
   queued=AttachmentCleanup.enqueue(this,db,a.id);
   db.setTransactionSuccessful();
  }catch(IOException unsafe){throw new SQLiteException("Cannot verify attachment file",unsafe);}
  finally{db.endTransaction();}
  if(queued)wakeCleanup();
  notifySync();
 }
 void pruneEmpty(long id){Note n=get(id);if(n==null||n.secure||n.pinned||!n.title.trim().isEmpty()||!n.body.trim().isEmpty()||!files(id).isEmpty())return;getWritableDatabase().delete("notes","id=? AND protected_note=0 AND pinned=0 AND title=? AND body=? AND mono_ranges=? AND changed=? AND NOT EXISTS (SELECT 1 FROM attachments WHERE note=notes.id) AND NOT EXISTS (SELECT 1 FROM voice_draft WHERE note=notes.id)",new String[]{""+id,n.title,n.body,n.mono,""+n.changed});}
 void delete(long id){
  SQLiteDatabase db=getWritableDatabase();db.beginTransaction();
  try{
   db.execSQL("INSERT OR IGNORE INTO note_local_state(note) SELECT id FROM notes WHERE id=?",new Object[]{id});
   db.execSQL("UPDATE note_local_state SET hidden=1 WHERE note=?",new Object[]{id});
   db.setTransactionSuccessful();
  }finally{db.endTransaction();}
 }
 boolean hidden(long id){
  try(Cursor c=getReadableDatabase().rawQuery("SELECT 1 FROM note_local_state WHERE note=? AND hidden=1",new String[]{Long.toString(id)})){return c.moveToFirst();}
 }
 List<Note> hiddenNotes(){
  ArrayList<Note> notes=new ArrayList<>();
  try(Cursor c=getReadableDatabase().rawQuery("SELECT n.id,n.kind,CASE WHEN n.protected_note=1 THEN '' ELSE substr(n.title,1,100) END,CASE WHEN n.protected_note=1 THEN '' ELSE substr(n.body,1,100) END,n.changed,n.pinned,n.protected_note,'' FROM notes n JOIN note_local_state f ON f.note=n.id WHERE f.hidden=1 ORDER BY n.changed DESC",null)){
   while(c.moveToNext())notes.add(read(c));
  }
  return notes;
 }
 void unhide(long id){
  getWritableDatabase().execSQL("UPDATE note_local_state SET hidden=0 WHERE note=?",new Object[]{id});
  notifySync();
 }
 static void isolate(SQLiteDatabase d,long id){
  d.execSQL("INSERT OR IGNORE INTO note_local_state(note) VALUES (?)",new Object[]{id});
  d.execSQL("UPDATE note_local_state SET isolated=1 WHERE note=?",new Object[]{id});
 }
 Attachment add(long note,Uri uri)throws IOException{
  ContentResolver resolver=ctx.getContentResolver();
  String name="Файл",mime=null;
  long size=-1;
  try{mime=resolver.getType(uri);}catch(RuntimeException ignored){}
  try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
   if(c!=null&&c.moveToFirst()){
    int title=c.getColumnIndex(OpenableColumns.DISPLAY_NAME),bytes=c.getColumnIndex(OpenableColumns.SIZE);
    if(title>=0&&!c.isNull(title))name=c.getString(title);
    if(bytes>=0&&!c.isNull(bytes))size=c.getLong(bytes);
   }
  }catch(RuntimeException unsupported){
   // Older providers may reject a projection containing SIZE.
   try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
    if(c!=null&&c.moveToFirst()&&!c.isNull(0))name=c.getString(0);
   }catch(RuntimeException ignored){}
  }
  final long expected=size;
  return saveAttachment(note,name,mime,out->{
   // Release the provider before INSERT. A late read/close failure must be safe to retry.
   if(ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())){
    try(AssetFileDescriptor asset=resolver.openAssetFileDescriptor(uri,"r")){
     if(asset==null)throw new IOException("Файл недоступен");
     long length=asset.getLength();
     try(InputStream in=asset.createInputStream()){
      // getLength() describes the URI's slice, not the backing container.
      if(length>=0&&expected>=0&&length!=expected)throw new IOException("Изменился размер файла");
      return transfer(in,out,length>=0?length:expected);
     }
    }
   }
   try(InputStream in=resolver.openInputStream(uri)){return transfer(in,out,expected);}
  });
 }
 // Some document providers give neither a useful filename nor a MIME type.
 // Probe only the bounds of the finished private copy, on the import worker.
 private static String attachmentType(File file,String mime){
  if(mime!=null&&!mime.trim().isEmpty()&&!"application/octet-stream".equalsIgnoreCase(mime)&&!"*/*".equals(mime))return mime;
  try{
   android.graphics.BitmapFactory.Options info=new android.graphics.BitmapFactory.Options();
   info.inJustDecodeBounds=true;
   android.graphics.BitmapFactory.decodeFile(file.getAbsolutePath(),info);
   if(info.outWidth>0&&info.outHeight>0&&info.outMimeType!=null&&info.outMimeType.startsWith("image/"))return info.outMimeType;
  }catch(RuntimeException|OutOfMemoryError ignored){}
  return "application/octet-stream";
 }
 private interface Source {long writeTo(FileOutputStream out)throws IOException;}
 private static long transfer(InputStream in,FileOutputStream out,long expected)throws IOException{
  if(in==null)throw new IOException("Файл недоступен");
  byte[] b=new byte[65536];int n;long size=0;
  while((n=in.read(b))!=-1){
   if(n==0||expected>=0&&n>expected-size)throw new IOException("Не удалось прочитать файл");
   out.write(b,0,n);size+=n;
  }
  if(expected>=0&&size!=expected)throw new IOException("Файл прочитан не полностью");
  return size;
 }
 Attachment copy(long note,String name,String mime,InputStream in)throws IOException{
  return saveAttachment(note,name,mime,out->transfer(in,out,-1));
 }
 private Attachment saveAttachment(long note,String name,String mime,Source source)throws IOException{
  String id=UUID.randomUUID().toString().replace("-","");File f=file(id);long size;
  name=name.replaceAll("[\\p{Cntrl}/\\\\]","_");if(name.isEmpty())name="Файл";if(name.length()>240)name=name.substring(0,240);
  if(!f.createNewFile())throw new IOException("Не удалось создать файл");
  Attachment saved=new Attachment();
  try{
   try(FileOutputStream out=new FileOutputStream(f)){
    size=source.writeTo(out);
    out.getFD().sync();
   }
   saved.id=id;saved.note=note;saved.name=name;saved.mime=attachmentType(f,mime);saved.size=size;
   ContentValues v=new ContentValues();
   v.put("id",id);v.put("note",note);v.put("name",name);v.put("mime",saved.mime);v.put("size",size);
   getWritableDatabase().insertOrThrow("attachments",null,v);
  }catch(Exception e){f.delete();throw new IOException("Не удалось сохранить файл",e);}
  notifySync();
  return saved;
 }
 // SQLite already committed the change. A missed wake-up can wait for the next sync.
 private void notifySync(){
  try{NoteSync.changed(ctx);}catch(RuntimeException unavailable){
   android.util.Log.w("PhantomNotes","Sync scheduling deferred");
  }
 }
}
