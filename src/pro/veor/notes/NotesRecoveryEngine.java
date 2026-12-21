package pro.veor.notes;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;

/** Explicit device-authenticated recovery. Never rewrites the original journal or sends a frame. */
final class NotesRecoveryEngine {
    private NotesRecoveryEngine() {}

    static final class Proof {
        private final Context app;
        private final long expiry;
        private boolean consumed;
        private Proof(Context app) {
            this.app=app.getApplicationContext();
            expiry=SystemClock.elapsedRealtime()+45000;
        }
        synchronized boolean consume(Context context) {
            if(consumed||context.getApplicationContext()!=app||SystemClock.elapsedRealtime()>expiry)return false;
            consumed=true;
            return true;
        }
    }

    // MainActivity calls this only from the existing DEVICE_CREDENTIAL success callback.
    static Proof afterDeviceCredential(Context app) {return new Proof(app);}

    static final class Locked extends IOException {
        Locked(){super("Исходный PIN защищённой заметки недоступен");}
    }

    static final class Counts {
        int restored, protectedSkipped, duplicate, unavailable;
    }


    enum JournalState { NO_FILE, EMPTY, CURRENT_PAIR, OLD_WITHOUT_TRUST, UNREADABLE }

    static final class JournalReport {
        final JournalState state;
        final boolean journalOnOtherDevice;
        JournalReport(JournalState state, boolean journalOnOtherDevice) {
            this.state=state;
            this.journalOnOtherDevice=journalOnOtherDevice;
        }
    }

    private static boolean ownsJournal(Context app, NotesLanInvite invite) {
        return invite!=null&&invite.owner.equals(NotesRecoveryGuard.prefs(app).getString("id",""));
    }

    private static String trustedJournalScope(Context app, NotesLanInvite invite) {
        return ownsJournal(app,invite)?invite.scope():null;
    }

    /** Metadata only. The existing active invitation resolves the scope; no content or old trust is opened. */
    static JournalReport diagnose(Context context, Proof proof)throws IOException {
        Context app=context.getApplicationContext();
        if(proof==null||!proof.consume(app))throw new IOException("Подтверждение устройства не получено");
        if(!NotesRecoveryGuard.blocksNetwork(app))throw new IOException("Перед диагностикой остановите обмен");
        NotesLanInvite active=NotesLanInvite.savedForRecovery(app);
        String scope=trustedJournalScope(app,active);
        boolean remote=active!=null&&scope==null;
        JournalState state;
        try{
            File source=app.getDatabasePath("notes-lan-journal.db");
            if(!source.exists())state=JournalState.NO_FILE;
            else if(!source.isFile()||!source.canRead())state=JournalState.UNREADABLE;
            else try(SQLiteDatabase journal=openOriginalJournalForRead(source)){
                // Preparing these metadata queries detects unreadable/unsupported journal structure.
                exists(journal,"SELECT 1 FROM chunks LIMIT 0",null);
                boolean any=exists(journal,"SELECT 1 FROM revisions WHERE scope IS NOT NULL LIMIT 1",null);
                if(!any)state=JournalState.EMPTY;
                else if(scope!=null&&exists(journal,"SELECT 1 FROM revisions WHERE scope=? LIMIT 1",new String[]{scope}))
                    state=JournalState.CURRENT_PAIR;
                else state=JournalState.OLD_WITHOUT_TRUST;
            }
        }catch(android.database.sqlite.SQLiteException|SecurityException unavailable){
            state=JournalState.UNREADABLE;
        }
        NotesLanInvite current=NotesLanInvite.savedForRecovery(app);
        String currentScope=trustedJournalScope(app,current);
        if(!NotesRecoveryGuard.blocksNetwork(app)||Thread.currentThread().isInterrupted()
                ||!java.util.Objects.equals(scope,currentScope)||remote!=(current!=null&&currentScope==null))
            throw new IOException("Диагностика прервана");
        return new JournalReport(state,remote);
    }

    private static SQLiteDatabase openOriginalJournalForRead(File source){
        // Android's default corruption handler can delete a corrupt database even on a read path.
        // Neither the diagnostic nor the recovery reader may do that.
        return SQLiteDatabase.openDatabase(source.getPath(),null,
                SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                ignored->{});
    }

    private static boolean exists(SQLiteDatabase db,String sql,String[] args){
        try(Cursor row=db.rawQuery(sql,args)){return row.moveToFirst();}
    }

    static boolean hasOwnerJournal(Context app) {
        NotesLanInvite invite=NotesLanInvite.savedForRecovery(app);
        return ownsJournal(app,invite)&&app.getDatabasePath("notes-lan-journal.db").isFile();
    }

    static Counts restore(Context context,Proof proof)throws IOException {
        Context app=context.getApplicationContext();
        if(proof==null||!proof.consume(app))throw new IOException("Подтверждение устройства не получено");
        if(!NotesRecoveryGuard.blocksNetwork(app))throw new IOException("Перед восстановлением остановите обмен");
        NotesLanInvite invite=NotesLanInvite.savedForRecovery(app);
        if(invite==null||!hasOwnerJournal(app))throw new IOException("Нет локального журнала. Откройте восстановление на устройстве, которое показывало QR.");
        File source=app.getDatabasePath("notes-lan-journal.db");
        Counts result=new Counts();
        String scope=invite.scope();
        String sql="SELECT v.id,v.note,v.content FROM revisions t "
                +"JOIN revisions v ON v.seq=(SELECT MAX(a.seq) FROM revisions a "
                +"WHERE a.scope=t.scope AND a.note=t.note AND a.seq<t.seq AND a.deleted=0) "
                +"WHERE t.scope=? AND t.deleted=1 AND t.seq=(SELECT MAX(h.seq) FROM revisions h "
                +"WHERE h.scope=t.scope AND h.note=t.note) ORDER BY t.seq DESC";
        try(SQLiteDatabase journal=openOriginalJournalForRead(source);
                Store destination=new Store(app);
                NoteSyncTransport decoder=new NoteSyncTransport(invite.notes,
                   ()->stillOffline(app,invite),input->readChunk(journal,scope,input));
                Cursor rows=journal.rawQuery(sql,new String[]{scope})) {
            NoteSync.Session session=new NoteSync.Session(destination,scope,decoder);
            while(rows.moveToNext()){
                if(!stillOffline(app,invite))throw new IOException("Автономное восстановление остановлено");
                String rev=rows.getString(0);
                if(recovered(destination,scope,rev)){result.duplicate++;continue;}
                ArrayList<File> created=new ArrayList<>();
                boolean kept=false;
                try{
                    byte[] ref=reference(decoder,rev,rows.getString(1),rows.getBlob(2));
                    NoteSyncDb.Snapshot snapshot=session.recoverOrdinary(ref,created);
                    if(!stillOffline(app,invite))throw new IOException("Автономное восстановление остановлено");
                    kept=saveLocal(destination,scope,rev,snapshot);
                    if(kept)result.restored++;else result.duplicate++;
                }catch(Locked protectedNote){result.protectedSkipped++;}
                catch(IOException|RuntimeException item){result.unavailable++;}
                finally{if(!kept)for(File file:created)file.delete();}
            }
        }
        return result;
    }

    private static boolean stillOffline(Context app,NotesLanInvite invite){
        if(!NotesRecoveryGuard.blocksNetwork(app)||Thread.currentThread().isInterrupted())return false;
        NotesLanInvite current=NotesLanInvite.savedForRecovery(app);
        return current!=null&&current.text().equals(invite.text());
    }

    private static byte[] readChunk(SQLiteDatabase journal,String scope,byte[] command)throws IOException {
        if(command.length!=33||command[0]!='G')throw new IOException("Восстановление только читает локальный журнал");
        String ref=SpaceCode.hex(Arrays.copyOfRange(command,1,33));
        try(Cursor c=journal.rawQuery("SELECT content FROM chunks WHERE scope=? AND id=?",new String[]{scope,ref})){
            return c.moveToFirst()?NoteSyncTransport.message('Y',c.getBlob(0)):new byte[]{'N'};
        }
    }

    private static byte[] reference(NoteSyncTransport decoder,String rev,String note,byte[] content)throws IOException {
        byte[] raw=NoteSyncTransport.binary(rev);
        if(raw.length!=16)throw new IOException("Неверная ревизия");
        byte[] body=decoder.seal(false,"notes-sync-revision-v1",raw,content);
        if(body.length!=65||body[0]!=0)throw new IOException("Неверная ревизия");
        String source=SpaceCode.hex(Arrays.copyOfRange(body,1,17));
        if(!note.equals(source)&&!note.equals(rev))throw new IOException("Неверная ревизия");
        return Arrays.copyOfRange(body,33,65);
    }

    private static boolean recovered(Store store,String scope,String rev) {
        try(Cursor c=store.getReadableDatabase().rawQuery("SELECT 1 FROM note_recovered_revision WHERE scope=? AND revision=?",new String[]{scope,rev})){
            return c.moveToFirst();
        }
    }

    private static boolean saveLocal(Store store,String scope,String rev,NoteSyncDb.Snapshot data)throws IOException {
        if(data.secure)throw new Locked();
        SQLiteDatabase db=store.getWritableDatabase();
        db.beginTransaction();
        try{
            if(recovered(store,scope,rev)){db.setTransactionSuccessful();return false;}
            ContentValues row=new ContentValues();
            row.put("kind",data.kind);
            row.put("title",data.title);
            row.put("body",data.body);
            row.put("mono_ranges",data.mono);
            row.put("changed",System.currentTimeMillis());
            row.put("pinned",data.pinned?1:0);
            row.put("protected_note",0);
            long id=db.insertOrThrow("notes",null,row);
            Store.isolate(db,id);
            for(NoteSyncDb.AttachmentData a:data.attachments){
                ContentValues attachment=new ContentValues();
                attachment.put("id",a.id);attachment.put("note",id);attachment.put("name",a.name);
                attachment.put("mime",a.mime);attachment.put("size",a.size);
                db.insertOrThrow("attachments",null,attachment);
            }
            db.execSQL("INSERT INTO note_recovered_revision VALUES (?,?,?)",new Object[]{scope,rev,id});
            db.setTransactionSuccessful();return true;
        }finally{db.endTransaction();}
    }
}
