package pro.veor.notes;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Only the transaction removing a live attachment may nominate its private file. */
final class AttachmentCleanup implements Runnable {
    static void initialize(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS attachment_cleanup(id TEXT PRIMARY KEY NOT NULL, stamp TEXT NOT NULL)");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS cancel_attachment_cleanup AFTER INSERT ON attachments"
            +" BEGIN DELETE FROM attachment_cleanup WHERE id=new.id; END");
    }

    static boolean pending(SQLiteDatabase db){
        try(Cursor c=db.rawQuery("SELECT 1 FROM attachment_cleanup LIMIT 1",null)){return c.moveToFirst();}
    }

    private static File target(Context app,String id)throws IOException{
        if(id==null||!id.matches("[a-f0-9]{32}"))throw new IOException("Invalid attachment ID");
        File files=app.getFilesDir();
        if(files==null||!files.isAbsolute())throw new IOException("Missing private storage");
        return new File(new File(files,"attachments"),id);
    }

    // Private fixed directory and immutable, exclusively created names. Never follow
    // a symlink or remove a name reused after a crash, restore or interrupted retry.
    private static String stamp(File file)throws IOException{
        try{
            File root=file.getParentFile();
            if(!OsConstants.S_ISDIR(Os.lstat(root.getParent()).st_mode))throw new IOException("Invalid private root");
            StructStat dir=Os.lstat(root.getPath());
            if(!OsConstants.S_ISDIR(dir.st_mode))throw new IOException("Invalid attachment directory");
            StructStat s=Os.lstat(file.getPath());
            if(!OsConstants.S_ISREG(s.st_mode)||s.st_nlink!=1||s.st_dev!=dir.st_dev)
                throw new IOException("Invalid attachment file");
            return s.st_dev+":"+s.st_ino+":"+s.st_size+":"+s.st_mtim.tv_sec+":"+s.st_mtim.tv_nsec
                +":"+s.st_ctim.tv_sec+":"+s.st_ctim.tv_nsec;
        }catch(ErrnoException e){
            if(e.errno==OsConstants.ENOENT)return null;
            throw new IOException(e);
        }
    }

    private static boolean referenced(SQLiteDatabase db,String id){
        try(Cursor c=db.rawQuery("SELECT 1 FROM attachments WHERE id=?",new String[]{id})){return c.moveToFirst();}
    }

    static boolean enqueue(Store store,SQLiteDatabase db,String id)throws IOException{
        if(!db.inTransaction())throw new IllegalStateException("Attachment transaction required");
        if(referenced(db,id))return false;
        String stamp=stamp(target(store.ctx,id));
        if(stamp==null)return false;
        db.execSQL("INSERT INTO attachment_cleanup(id,stamp) VALUES (?,?)",new Object[]{id,stamp});
        return true;
    }

    // Take the writer lock for one file. If the process dies after unlink, the
    // next pass sees ENOENT and finishes the still-committed queue entry.
    private static void release(Store store,SQLiteDatabase db,String id)throws IOException,ErrnoException{
        db.beginTransaction();
        try{
            String expected;
            try(Cursor c=db.rawQuery("SELECT stamp FROM attachment_cleanup WHERE id=?",new String[]{id})){
                if(!c.moveToFirst())return;
                expected=c.getString(0);
            }
            if(!referenced(db,id)){
                File file=target(store.ctx,id);
                String actual=stamp(file);
                if(actual==null||expected.equals(actual)){
                    try{
                        FileDescriptor directory=Os.open(file.getParent(),OsConstants.O_RDONLY|OsConstants.O_NOFOLLOW,0);
                        try{
                            if(!OsConstants.S_ISDIR(Os.fstat(directory).st_mode))throw new IOException("Not a directory");
                            if(actual!=null)Os.remove(file.getPath());
                            Os.fsync(directory);
                        }finally{Os.close(directory);}
                    }catch(ErrnoException problem){
                        if(problem.errno!=OsConstants.ENOENT)throw problem;
                    }
                }
            }
            // A new reference or a different inode permanently cancels this request.
            db.delete("attachment_cleanup","id=?",new String[]{id});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    static boolean drain(Store store){
        SQLiteDatabase db=store.getWritableDatabase();
        if(db.inTransaction())throw new IllegalStateException("Cannot unlink before commit");
        String after="";
        for(;;){
            ArrayList<String> batch=new ArrayList<>(32);
            try(Cursor c=db.rawQuery("SELECT id FROM attachment_cleanup WHERE id>? ORDER BY id LIMIT 32",new String[]{after})){
                while(c.moveToNext())batch.add(c.getString(0));
            }
            for(String id:batch){
                after=id;
                try{release(store,db,id);}catch(IOException|ErrnoException|RuntimeException unavailable){
                    // Leave this entry durable. One failure must not starve other IDs.
                }
            }
            if(batch.size()<32)return !pending(db);
        }
    }

    private static final ScheduledThreadPoolExecutor WORK=new ScheduledThreadPoolExecutor(1);
    private static final HashMap<String,AttachmentCleanup> ACTIVE=new HashMap<>();
    static {
        WORK.setKeepAliveTime(30,TimeUnit.SECONDS);
        WORK.allowCoreThreadTimeOut(true);
    }
    private final String path;
    private final Context app;
    private boolean again;
    private int retries;

    private AttachmentCleanup(Context app,String path){this.app=app;this.path=path;}

    static void wake(Context app){
        try{
            String path=app.getDatabasePath("notes.db").getAbsolutePath();
            synchronized(ACTIVE){
                AttachmentCleanup job=ACTIVE.get(path);
                if(job!=null){job.again=true;return;}
                new AttachmentCleanup(app,path).schedule(0);
            }
        }catch(RuntimeException unavailable){
            // A failed post-commit wake must not roll back a successful import or removal.
            android.util.Log.w("PhantomNotes","Attachment cleanup deferred");
        }
    }

    private void schedule(int delay){
        ACTIVE.put(path,this);
        try{WORK.schedule(this,delay,TimeUnit.SECONDS);}
        catch(RuntimeException failure){ACTIVE.remove(path);throw failure;}
    }

    @Override public void run(){
        synchronized(ACTIVE){again=false;}
        boolean complete=false;
        try(Store worker=new Store(app,false)){
            complete=drain(worker);
        }catch(RuntimeException unavailable){
            android.util.Log.w("PhantomNotes","Attachment cleanup unavailable");
        }
        synchronized(ACTIVE){
            if(again){retries=0;schedule(0);}
            else if(!complete&&retries<3)schedule(1<<(2*retries++));
            else ACTIVE.remove(path); // A later writable open also resumes persisted work.
        }
    }
}
