package pro.veor.notes;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.util.*;

/** The editor and sync engine share one durable transaction boundary. */
final class NoteSyncDb {
    static final String NONE="00000000000000000000000000000000";
    final Store store;
    final SQLiteDatabase db;
    final String scope;

    NoteSyncDb(Store store,String scope){this.store=store;this.scope=scope;db=store.getWritableDatabase();}

    static void initialize(SQLiteDatabase db){
        // A grant belongs to one restored record, its exact sync identity and its original room.
        db.execSQL("CREATE TABLE IF NOT EXISTS note_recovery_share (scope TEXT NOT NULL, note INTEGER NOT NULL REFERENCES notes(id) ON DELETE CASCADE, uuid TEXT NOT NULL, PRIMARY KEY(scope,note))");
        // One already sealed, unconfirmed publish per hidden note and room. Older
        // readers can keep using the v3 schema and its single active outbox.
        db.execSQL("CREATE TABLE IF NOT EXISTS note_sync_held(scope TEXT NOT NULL, uuid TEXT NOT NULL,"
            +" note INTEGER NOT NULL REFERENCES notes(id) ON DELETE CASCADE, rev TEXT NOT NULL,"
            +" generation TEXT NOT NULL, frame BLOB NOT NULL, PRIMARY KEY(scope,uuid), UNIQUE(scope,rev))");
        if(initialized(db))return;
        db.beginTransaction();
        try{
            if(!initialized(db))create(db);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    private static boolean initialized(SQLiteDatabase db){
        try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='note_sync_ids'",null)){
            return c.moveToFirst();
        }
    }

    private static void create(SQLiteDatabase db){
        db.execSQL("CREATE TABLE note_sync_ids (uuid TEXT PRIMARY KEY, local INTEGER UNIQUE REFERENCES notes(id) ON DELETE SET NULL, generation TEXT NOT NULL)");
        db.execSQL("CREATE TABLE note_sync_heads (scope TEXT NOT NULL, uuid TEXT NOT NULL, rev TEXT NOT NULL, seq INTEGER NOT NULL, generation TEXT NOT NULL, PRIMARY KEY(scope,uuid))");
        db.execSQL("CREATE TABLE note_sync_cursor (scope TEXT PRIMARY KEY, seq INTEGER NOT NULL, rev BLOB NOT NULL)");
        db.execSQL("CREATE TABLE note_sync_outbox (scope TEXT PRIMARY KEY, uuid TEXT NOT NULL, rev TEXT NOT NULL, generation TEXT NOT NULL, deleted INTEGER NOT NULL, frame BLOB NOT NULL)");
        db.execSQL("CREATE TABLE note_sync_blobs (scope TEXT NOT NULL, attachment TEXT NOT NULL, ref BLOB NOT NULL, PRIMARY KEY(scope,attachment))");
        db.execSQL("CREATE TABLE note_sync_apply (entry INTEGER PRIMARY KEY CHECK(entry=1))");
        db.execSQL("CREATE TABLE note_sync_conflict (uuid TEXT PRIMARY KEY)");
        db.execSQL("CREATE TABLE note_sync_inbox (scope TEXT NOT NULL, seq INTEGER NOT NULL, uuid TEXT NOT NULL, frame BLOB NOT NULL, PRIMARY KEY(scope,seq))");
        db.execSQL("CREATE INDEX note_sync_inbox_note ON note_sync_inbox(scope,uuid,seq)");
        db.execSQL("INSERT INTO note_sync_ids SELECT lower(hex(randomblob(16))),id,lower(hex(randomblob(16))) FROM notes");
        String skip=" WHEN NOT EXISTS (SELECT 1 FROM note_sync_apply) BEGIN ";
        db.execSQL("CREATE TRIGGER sync_note_insert AFTER INSERT ON notes"+skip
            +"INSERT INTO note_sync_ids VALUES(lower(hex(randomblob(16))),new.id,lower(hex(randomblob(16)))); END");
        db.execSQL("CREATE TRIGGER sync_note_update AFTER UPDATE OF kind,title,body,pinned,protected_note,mono_ranges ON notes"+skip
            +"UPDATE note_sync_ids SET generation=lower(hex(randomblob(16))) WHERE local=new.id; END");
        db.execSQL("CREATE TRIGGER sync_note_delete BEFORE DELETE ON notes"+skip
            +"UPDATE note_sync_ids SET generation=lower(hex(randomblob(16))) WHERE local=old.id; END");
        db.execSQL("CREATE TRIGGER sync_attachment_insert AFTER INSERT ON attachments"+skip
            +"UPDATE note_sync_ids SET generation=lower(hex(randomblob(16))) WHERE local=new.note; END");
        db.execSQL("CREATE TRIGGER sync_attachment_delete AFTER DELETE ON attachments"+skip
            +"UPDATE note_sync_ids SET generation=lower(hex(randomblob(16))) WHERE local=old.note; END");
    }

    static final class Pending {
        final String uuid,parent,generation;
        final long local,seq;
        Pending(Cursor c){uuid=c.getString(0);local=c.getLong(1);generation=c.getString(2);parent=c.getString(3);seq=c.getLong(4);}
    }
    // Never un-isolate a restored record globally: another paired room must not inherit consent.
    // Bind the grant to the UUID so that a legacy deletion which detaches a local copy cannot re-publish it.
    private static final String GRANTED =
        "i.local IS NOT NULL AND NOT EXISTS (SELECT 1 FROM note_local_state f WHERE f.note=i.local AND f.isolated=1 AND NOT EXISTS ("
        + "SELECT 1 FROM note_recovery_share g JOIN notes n ON n.id=g.note WHERE g.scope=? AND g.uuid=i.uuid AND g.note=i.local AND n.protected_note=0))";
    private static final String SHAREABLE = GRANTED
        +" AND NOT EXISTS (SELECT 1 FROM note_local_state f WHERE f.note=i.local AND f.hidden=1)";
    private static final String NOT_HELD =
        "NOT EXISTS (SELECT 1 FROM note_sync_held d WHERE d.scope=? AND d.uuid=i.uuid AND d.note=i.local)";
    static void allowRecovered(Store store,String scope){
        // All restored rows are already locally stored ordinary copies; never include arbitrary
        // isolated notes, hidden rows, protected records, or rows from a different invitation.
        store.getWritableDatabase().execSQL("INSERT OR IGNORE INTO note_recovery_share(scope,note,uuid)"
            +" SELECT r.scope,r.note,i.uuid FROM note_recovered_revision r JOIN note_sync_ids i ON i.local=r.note"
            +" JOIN notes n ON n.id=r.note JOIN note_local_state f ON f.note=r.note"
            +" WHERE r.scope=? AND f.hidden=0 AND f.isolated=1 AND n.protected_note=0",new Object[]{scope});
    }
    Pending pending(Set<String> blocked){
        try(Cursor c=db.rawQuery("SELECT i.uuid,coalesce(i.local,0),i.generation,coalesce(h.rev,?),coalesce(h.seq,0) FROM note_sync_ids i"
            +" LEFT JOIN note_sync_heads h ON h.scope=? AND h.uuid=i.uuid WHERE coalesce(h.generation,'')<>i.generation"
            +" AND "+SHAREABLE+" AND "+NOT_HELD+" ORDER BY i.rowid",new String[]{NONE,scope,scope,scope})){
            while(c.moveToNext())if(!blocked.contains(c.getString(0)))return new Pending(c);
            return null;
        }
    }
    Pending find(String uuid){
        try(Cursor c=db.rawQuery("SELECT i.uuid,coalesce(i.local,0),i.generation,coalesce(h.rev,?),coalesce(h.seq,0) FROM note_sync_ids i"
            +" LEFT JOIN note_sync_heads h ON h.scope=? AND h.uuid=i.uuid WHERE i.uuid=?",new String[]{NONE,scope,uuid})){
            return c.moveToFirst()?new Pending(c):null;
        }
    }
    boolean dirty(Pending note){
        if(note==null)return false;
        try(Cursor c=db.rawQuery("SELECT generation FROM note_sync_heads WHERE scope=? AND uuid=?",new String[]{scope,note.uuid})){
            return !c.moveToFirst()||!note.generation.equals(c.getString(0));
        }
    }
    void skip(Pending p){head(p.uuid,p.parent,p.seq,p.generation);}
    long cursor(){
        try(Cursor c=db.rawQuery("SELECT seq FROM note_sync_cursor WHERE scope=?",new String[]{scope})){
            return c.moveToFirst()?c.getLong(0):0;
        }
    }
    byte[] request()throws IOException{
        java.nio.ByteBuffer state=java.nio.ByteBuffer.allocate(48);
        try(Cursor c=db.rawQuery("SELECT seq,rev FROM note_sync_cursor WHERE scope=?",new String[]{scope})){
            boolean present=c.moveToFirst();
            state.putLong(present?c.getLong(0):0);
            state.put(present?c.getBlob(1):NoteSyncTransport.ZERO);
        }
        try(Cursor c=db.rawQuery("SELECT seq,rev FROM note_sync_heads WHERE scope=? AND seq>0 ORDER BY seq DESC LIMIT 1",new String[]{scope})){
            boolean present=c.moveToFirst();
            state.putLong(present?c.getLong(0):0);
            state.put(present?NoteSyncTransport.binary(c.getString(1)):NoteSyncTransport.ZERO);
        }
        return NoteSyncTransport.message('L',state.array());
    }
    void intake(long seq,String uuid,byte[] rev,byte[] frame){
        db.beginTransaction();
        try{
            db.execSQL("INSERT OR IGNORE INTO note_sync_inbox VALUES (?,?,?,?)",new Object[]{scope,seq,uuid,frame});
            db.execSQL("INSERT OR REPLACE INTO note_sync_cursor VALUES (?,?,?)",new Object[]{scope,seq,rev});
            // A delayed echo can arrive after another note has occupied the active
            // outbox. Settle only this room, revision and original local copy.
            Outbox held;
            try(Cursor c=db.rawQuery("SELECT d.uuid,d.rev,d.generation,0,d.frame FROM note_sync_held d"
                +" JOIN note_sync_ids i ON i.uuid=d.uuid AND i.local=d.note"
                +" WHERE d.scope=? AND d.rev=? AND "+GRANTED,new String[]{scope,SpaceCode.hex(rev),scope})){
                held=c.moveToFirst()?new Outbox(c):null;
            }
            if(held!=null)acknowledgeEcho(held);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    byte[] incoming(Set<String> blocked){
        // A hidden copy retains its files until the user restores it. Keep only the
        // existing revision envelopes in SQLite, without fetching their payloads.
        // Leave the oldest revision first for that UUID, but allow all other UUIDs.
        try(Cursor c=db.rawQuery("SELECT uuid,frame FROM note_sync_inbox i WHERE scope=? AND seq=("
            +"SELECT min(seq) FROM note_sync_inbox WHERE scope=i.scope AND uuid=i.uuid)"
            +" AND NOT EXISTS (SELECT 1 FROM note_sync_ids n JOIN note_local_state f ON f.note=n.local"
            +" LEFT JOIN note_sync_heads h ON h.scope=i.scope AND h.uuid=n.uuid"
            +" WHERE n.uuid=i.uuid AND f.hidden=1 AND i.seq>coalesce(h.seq,0)"
            +" AND EXISTS (SELECT 1 FROM attachments a WHERE a.note=n.local)"
            +" AND substr(i.frame,42,1)=x'00') ORDER BY seq",new String[]{scope})){
            while(c.moveToNext())if(!blocked.contains(c.getString(0)))return c.getBlob(1);
            return null;
        }
    }
    void complete(long seq){
        db.delete("note_sync_inbox","scope=? AND seq=?",new String[]{scope,Long.toString(seq)});
    }
    void head(String uuid,String rev,long seq,String generation){
        db.execSQL("INSERT OR REPLACE INTO note_sync_heads VALUES (?,?,?,?,?)",new Object[]{scope,uuid,rev,seq,generation});
    }
    byte[] blob(String attachment){
        try(Cursor c=db.rawQuery("SELECT ref FROM note_sync_blobs WHERE scope=? AND attachment=?",new String[]{scope,attachment})){
            return c.moveToFirst()?c.getBlob(0):null;
        }
    }
    void blob(String attachment,byte[] ref){
        db.execSQL("INSERT OR REPLACE INTO note_sync_blobs VALUES (?,?,?)",new Object[]{scope,attachment,ref});
    }
    static final class Outbox {
        final String uuid,rev,generation;
        final boolean deleted;
        final byte[] frame;
        Outbox(Cursor c){uuid=c.getString(0);rev=c.getString(1);generation=c.getString(2);deleted=c.getInt(3)==1;frame=c.getBlob(4);}
    }
    private boolean shareable(String uuid){
        try(Cursor c=db.rawQuery("SELECT 1 FROM note_sync_ids i WHERE i.uuid=? AND "+SHAREABLE,new String[]{uuid,scope})){
            return c.moveToFirst();
        }
    }
    private static String idAt(byte[] frame,int offset){
        return SpaceCode.hex(Arrays.copyOfRange(frame,offset,offset+16));
    }
    private static boolean validPublish(Outbox sent){
        byte[] frame=sent.frame;
        return !sent.deleted&&frame.length==50+65+28&&frame[0]=='P'&&frame[49]==0
            &&sent.rev.equals(idAt(frame,1))&&sent.uuid.equals(idAt(frame,17));
    }
    // A publish may have committed even if the caller never received its ACK. Intake
    // precedes outbox processing, so an exact journal echo can settle the old generation
    // locally, including when a subsequent hide forbids sending even a retry.
    private boolean acknowledgeEcho(Outbox sent){
        byte[] publish=sent.frame;
        if(!validPublish(sent))return false;
        long seq;
        String accepted;
        try(Cursor c=db.rawQuery("SELECT seq,uuid,frame FROM note_sync_inbox WHERE scope=? AND uuid IN (?,?)"
            +" AND hex(substr(frame,10,16))=upper(?) LIMIT 2",new String[]{scope,sent.uuid,sent.rev,sent.rev})){
            if(!c.moveToFirst())return false;
            seq=c.getLong(0);accepted=c.getString(1);
            byte[] echo=c.getBlob(2);
            // Y replaces the parent field with a sequence and may use rev as conflict UUID.
            // Compare the entire flag and sealed body, not just the visible identifiers.
            if(c.moveToNext()||echo.length!=publish.length-8||echo[0]!='Y'||echo[41]!=0
                ||seq<1||seq!=java.nio.ByteBuffer.wrap(echo,1,8).getLong()
                ||!sent.rev.equals(idAt(echo,9))||!accepted.equals(idAt(echo,25))
                ||!Arrays.equals(Arrays.copyOfRange(publish,49,publish.length),Arrays.copyOfRange(echo,41,echo.length)))return false;
        }
        Pending current=find(sent.uuid);
        if(current==null||current.local==0||seq<=current.seq||seq>cursor()
            ||!current.parent.equals(idAt(publish,33))
            ||(!accepted.equals(sent.uuid)&&find(accepted)!=null))return false;
        recordAcknowledgement(sent,accepted,seq);
        complete(seq);
        return true;
    }
    private void holdHidden(Outbox sent){
        if(!validPublish(sent))return;
        Pending current=find(sent.uuid);
        if(current==null||current.local==0||!current.parent.equals(idAt(sent.frame,33)))return;
        db.execSQL("INSERT OR REPLACE INTO note_sync_held(scope,uuid,note,rev,generation,frame)"
            +" SELECT ?,i.uuid,i.local,?,?,? FROM note_sync_ids i JOIN note_local_state flags ON flags.note=i.local"
            +" WHERE i.uuid=? AND flags.hidden=1 AND "+GRANTED,
            new Object[]{scope,sent.rev,sent.generation,sent.frame,sent.uuid,scope});
    }
    // Never re-send under a different invitation, a detached UUID, a revoked grant
    // or a parent that advanced while an older client was installed.
    void reconcileHeld(){
        db.execSQL("DELETE FROM note_sync_held WHERE scope=? AND NOT EXISTS (SELECT 1 FROM note_sync_ids i"
            +" LEFT JOIN note_sync_heads h ON h.scope=? AND h.uuid=i.uuid"
            +" WHERE i.uuid=note_sync_held.uuid AND i.local=note_sync_held.note"
            +" AND upper(coalesce(h.rev,?))=hex(substr(note_sync_held.frame,34,16))"
            +" AND "+GRANTED+")",new Object[]{scope,scope,NONE,scope});
    }
    private Outbox resumeVisible(){
        for(;;){
            Outbox held;
            try(Cursor c=db.rawQuery("SELECT d.uuid,d.rev,d.generation,0,d.frame FROM note_sync_held d"
                +" JOIN note_sync_ids i ON i.uuid=d.uuid AND i.local=d.note"
                +" WHERE d.scope=? AND "+SHAREABLE+" ORDER BY d.rowid LIMIT 1",new String[]{scope,scope})){
                if(!c.moveToFirst())return null;
                held=new Outbox(c);
            }
            db.delete("note_sync_held","scope=? AND uuid=?",new String[]{scope,held.uuid});
            Pending current=find(held.uuid);
            if(!validPublish(held)||current==null||!current.parent.equals(idAt(held.frame,33))||!dirty(current))continue;
            // P may have committed even when the read side still returns no Y.
            // Reuse the same revision. A newer generation remains pending after ACK.
            db.execSQL("INSERT INTO note_sync_outbox VALUES (?,?,?,?,0,?)",
                new Object[]{scope,held.uuid,held.rev,held.generation,held.frame});
            return held;
        }
    }
    Outbox outbox(){
        db.beginTransaction();
        try{
            Outbox saved;
            try(Cursor c=db.rawQuery("SELECT uuid,rev,generation,deleted,frame FROM note_sync_outbox WHERE scope=?",new String[]{scope})){
                saved=c.moveToFirst()?new Outbox(c):null;
            }
            if(saved!=null){
                if(!saved.deleted&&acknowledgeEcho(saved))saved=null;
                else if(saved.deleted||!shareable(saved.uuid)){
                    // Never publish an old tombstone or bypass current local visibility and grants.
                    holdHidden(saved);
                    db.delete("note_sync_outbox","scope=?",new String[]{scope});
                    saved=null;
                }
            }
            if(saved==null)saved=resumeVisible();
            db.setTransactionSuccessful();
            return saved;
        }finally{db.endTransaction();}
    }
    boolean queue(Pending p,String rev,boolean deleted,byte[] frame){
  if(deleted)return false;
        db.beginTransaction();
        try{
            Pending latest=find(p.uuid);
            if(latest==null||latest.local!=p.local||!latest.generation.equals(p.generation)||!latest.parent.equals(p.parent))return false;
            try(Cursor c=db.rawQuery("SELECT 1 FROM note_sync_ids i WHERE i.uuid=? AND "+SHAREABLE
                +" AND "+NOT_HELD,new String[]{p.uuid,scope,scope})){
                if(!c.moveToFirst())return false;
            }
            db.execSQL("INSERT INTO note_sync_outbox VALUES (?,?,?,?,?,?)",new Object[]{scope,p.uuid,rev,p.generation,deleted?1:0,frame});
            db.setTransactionSuccessful();
            return true;
        }finally{db.endTransaction();}
    }
    void acknowledge(Outbox sent,String accepted,long seq){
        db.beginTransaction();
        try{
            recordAcknowledgement(sent,accepted,seq);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    private void recordAcknowledgement(Outbox sent,String accepted,long seq){
        Pending current=find(sent.uuid);
        if(current!=null){
            if(accepted!=null&&!sent.uuid.equals(accepted)){
                // The original identity belongs to the winning remote revision. Keep the
                // active editor and attachment IDs on the accepted local conflict copy.
                db.execSQL("UPDATE note_sync_ids SET local=NULL WHERE uuid=?",new Object[]{sent.uuid});
                db.execSQL("INSERT INTO note_sync_ids VALUES (?,?,?)",new Object[]{accepted,
                    current.local==0?null:current.local,current.generation});
                conflict(accepted);
                head(sent.uuid,current.parent,current.seq,current.generation);
            }
            if(accepted==null)head(current.uuid,current.parent,current.seq,sent.generation);
            else head(accepted,sent.rev,seq,sent.generation);
        }
        String[] identity={scope,sent.uuid,sent.rev};
        db.delete("note_sync_outbox","scope=? AND uuid=? AND rev=?",identity);
        db.delete("note_sync_held","scope=? AND uuid=? AND rev=?",identity);
    }
    private void conflict(String uuid){
        db.execSQL("INSERT OR IGNORE INTO note_sync_conflict VALUES (?)",new Object[]{uuid});
    }
    static final class AttachmentData {
        final String id,name,mime;
        final long size;
        final byte[] ref;
        AttachmentData(String id,String name,String mime,long size,byte[] ref){
            this.id=id;this.name=name;this.mime=mime;this.size=size;this.ref=ref;
        }
    }
    static final class Snapshot {
        final String title,body,mono;
        final int kind;
        final boolean pinned,secure;
        final List<AttachmentData> attachments;
        Snapshot(String title,String body,String mono,int kind,boolean pinned,boolean secure,List<AttachmentData> attachments){
            this.title=title;this.body=body;this.mono=mono;this.kind=kind;this.pinned=pinned;this.secure=secure;this.attachments=attachments;
        }
    }
    boolean apply(Pending fresh,String uuid,String rev,long seq,Snapshot snapshot,boolean conflict)throws IOException{
        boolean queued=false;
        synchronized(NoteSync.EDITORS){
            db.beginTransaction();
            try{
                Pending local=find(uuid);
                if(local!=null&&local.seq>=seq){
                    complete(seq);db.setTransactionSuccessful();return true;
                }
                if(local!=null&&(fresh==null||!local.generation.equals(fresh.generation)||dirty(local)
                        ||NoteSync.EDITORS.containsValue(local.local)))return false;
                if(local==null&&fresh!=null)return false;
                db.execSQL("INSERT INTO note_sync_apply VALUES (1)");
                Long id=local==null||local.local==0?null:local.local;
    if(snapshot==null){
     if(id!=null){
      // A mixed-version peer may still send an old global tombstone. The
      // history can advance, but the receiving device owns its saved copy.
      String copy=SpaceCode.id();
      db.execSQL("UPDATE note_sync_ids SET local=NULL WHERE uuid=?",new Object[]{uuid});
      db.execSQL("INSERT INTO note_sync_ids VALUES (?,?,?)",new Object[]{copy,id,SpaceCode.id()});
      Store.isolate(db,id);
      if(hasVoiceDraft(id))conflict(copy);
     }
     id=null;
                }else{
                    List<Store.Attachment> old=id==null?Collections.emptyList():store.files(id);
                    // Recheck after network I/O, under the same writer lock as replacement.
                    if(!old.isEmpty()&&store.hidden(id))return false;
                    // A complete, authorized replacement supersedes these exact IDs
                    // even when a local PIN protects the note. Keep the PIN and every
                    // ID reused by the new snapshot. Never infer ownership by scanning.
                    boolean removable=!old.isEmpty()&&shareable(uuid);
                    Set<String> obsolete=new HashSet<>();
                    if(removable)for(Store.Attachment a:old)obsolete.add(a.id);
                    ContentValues values=new ContentValues();
                    values.put("kind",snapshot.kind);values.put("title",snapshot.title);
                    values.put("body",snapshot.body);values.put("mono_ranges",snapshot.mono);
                    values.put("pinned",snapshot.pinned?1:0);
                    values.put("protected_note",snapshot.secure||id!=null&&store.hasPin(id)?1:0);
                    values.put("changed",System.currentTimeMillis());
                    if(id==null)id=db.insertOrThrow("notes",null,values);
                    else db.update("notes",values,"id=?",new String[]{Long.toString(id)});
                    db.delete("attachments","note=?",new String[]{Long.toString(id)});
                    for(AttachmentData a:snapshot.attachments){
                        ContentValues item=new ContentValues();
                        item.put("note",id);item.put("id",a.id);item.put("name",a.name);
                        item.put("mime",a.mime);item.put("size",a.size);
                        db.insertOrThrow("attachments",null,item);
                        blob(a.id,a.ref);
                        obsolete.remove(a.id);
                    }
                    for(String removed:obsolete)queued|=AttachmentCleanup.enqueue(store,db,removed);
                }
                String generation=SpaceCode.id();
                db.execSQL("INSERT OR REPLACE INTO note_sync_ids VALUES (?,?,?)",new Object[]{uuid,id,generation});
                if(conflict)conflict(uuid);
                head(uuid,rev,seq,generation);
                complete(seq);
                db.execSQL("DELETE FROM note_sync_apply");
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
        if(queued)store.wakeCleanup();
        return true;
    }
    private boolean hasVoiceDraft(long id){
        try(Cursor c=db.rawQuery("SELECT 1 FROM voice_draft WHERE note=?",new String[]{Long.toString(id)})){
            return c.moveToFirst();
        }
    }
}
