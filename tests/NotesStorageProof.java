package pro.veor.notes;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.os.SystemClock;
import android.system.Os;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.*;

/** One isolated emulator. The signed test companion runs against each installed APK. */
public final class NotesStorageProof extends Instrumentation {
    private static final String TITLE="QA attachment", RESTORED="QA restored";
    private static final byte[] DATA=new byte[NoteSyncTransport.CHUNK+129];
    static {new Random(94).nextBytes(DATA);}
    private String stage,signer;
    private Context app;
    private SharedPreferences state;
    private Store local;
    private long record,isolated;
    private boolean before;

    @Override public void onCreate(Bundle args){
        super.onCreate(args);
        stage=args.getString("stage");signer=args.getString("signer");
        start();
    }
    private static void check(boolean ok,String label){if(!ok)throw new AssertionError(label);}
    private static void gone(File file)throws Exception{
        long until=SystemClock.elapsedRealtime()+5000;
        while(file.exists()&&SystemClock.elapsedRealtime()<until)Thread.sleep(25);
        check(!file.exists(),"pending file was not removed");
    }
    @SuppressWarnings("deprecation")
    private void signing()throws Exception{
        File apk=new File(getContext().getApplicationInfo().sourceDir);
        PackageInfo archive=SpaceSplitInstaller.signedArchiveInfo(app,apk);
        check(SpaceSplitInstaller.hasVerifiedSigner(archive)&&getContext().getPackageName().equals(archive.packageName),
            "synthetic APK has no modern signer");
        Signature[] signatures=archive.signingInfo.getApkContentsSigners();
        check(signatures.length==1&&SpaceCode.hex(java.security.MessageDigest.getInstance("SHA-256")
            .digest(signatures[0].toByteArray())).equalsIgnoreCase(signer),"APK certificate mismatch");
        PackageInfo legacy=new PackageInfo();
        legacy.signatures=signatures;
        check(!SpaceSplitInstaller.hasVerifiedSigner(legacy),"legacy-only signature accepted");
    }
    private static Store.Attachment single(Store store,long id){
        List<Store.Attachment> files=store.files(id);
        check(files.size()==1,"expected one attachment");
        return files.get(0);
    }
    private static boolean intact(Store store,Store.Attachment a)throws IOException{
        File file=store.file(a.id);
        if(!file.isFile()||file.length()!=DATA.length||a.size!=DATA.length)return false;
        byte[] bytes=new byte[DATA.length];
        try(DataInputStream in=new DataInputStream(new FileInputStream(file))){in.readFully(bytes);}
        return Arrays.equals(bytes,DATA);
    }
    private static long find(Store store,String title,String body){
        long found=0;
        for(Store.Note note:store.list(1))if(title.equals(note.title)&&body.equals(note.body)){
            check(found==0,"duplicate "+title);found=note.id;
        }
        check(found>0,"missing "+title);
        return found;
    }
    private void visibility()throws Exception{
        check(find(local,RESTORED,"offline")==isolated,"local restored record changed");
        try(DataInputStream page=new DataInputStream(new ByteArrayInputStream(SpaceNoteData.page(app,0,0,0)))){
            check(page.readUnsignedByte()==(before?2:1)&&!page.readBoolean(),"live list count");
            if(before){
                check(page.readLong()==isolated,"original isolated entry missing");
                page.readLong();check(RESTORED.equals(page.readUTF()),"original isolated title");
            }
            check(page.readLong()==record&&page.readLong()==local.get(record).changed
                &&TITLE.equals(page.readUTF())&&page.available()==0,"ordinary record missing or extra data");
        }
        try(DataInputStream body=new DataInputStream(new ByteArrayInputStream(
                SpaceNoteData.page(app,record,0,local.get(record).changed)))){
            check(!body.readBoolean()&&TITLE.equals(body.readUTF())&&local.get(record).body.equals(body.readUTF()),
                "ordinary body not readable");
        }
        for(long id:new long[]{isolated,state.getLong("hidden",0),state.getLong("protected",0)}){
            boolean denied=false;
            Store.Note note=local.get(id);
            check(note!=null,"missing filtered note");
            try{SpaceNoteData.page(app,id,0,note.changed);}catch(IOException expected){denied=true;}
            check(denied==(!before||id!=isolated),"unexpected live detail access");
        }
    }

    // The framework still owns URI resolution, cursor handling and descriptor lifetimes.
    private static final class Document extends ContentProvider {
        final byte[] bytes={3,1,4,1,5};
        File container;
        Long reported;
        long declared;
        boolean rejectSize,failClose;
        int sent,closed;
        @Override public boolean onCreate(){return true;}
        @Override public String getType(Uri uri){return "application/x-test";}
        @Override public Uri insert(Uri uri,ContentValues values){throw new AssertionError();}
        @Override public int delete(Uri uri,String selection,String[] args){throw new AssertionError();}
        @Override public int update(Uri uri,ContentValues values,String selection,String[] args){throw new AssertionError();}
        @Override public Cursor query(Uri uri,String[] columns,String selection,String[] args,String order){
            MatrixCursor c=new MatrixCursor(columns);
            MatrixCursor.RowBuilder row=c.newRow();
            for(String col:columns){
                if(OpenableColumns.SIZE.equals(col)){
                    if(rejectSize){c.close();throw new IllegalArgumentException("size unsupported");}
                    row.add(reported);
                }else row.add("provider.bin");
            }
            return c;
        }
        @Override public AssetFileDescriptor openAssetFile(Uri uri,String mode)throws FileNotFoundException{
            if(container!=null){
                ParcelFileDescriptor fd=ParcelFileDescriptor.open(container,ParcelFileDescriptor.MODE_READ_ONLY);
                return new AssetFileDescriptor(fd,1,3);
            }
            try{
                ParcelFileDescriptor[] pipe=ParcelFileDescriptor.createPipe();
                try(OutputStream out=new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])){out.write(bytes,0,sent);}
                return new AssetFileDescriptor(pipe[0],0,declared){
                    @Override public FileInputStream createInputStream(){
                        return new ParcelFileDescriptor.AutoCloseInputStream(getParcelFileDescriptor()){
                            @Override public void close()throws IOException{
                                super.close();
                                Document.this.closed++;
                                if(failClose)throw new IOException("test provider close");
                            }
                        };
                    }
                };
            }catch(IOException e){throw new FileNotFoundException("test pipe unavailable");}
        }
    }

    private void documentImports()throws Exception{
        Document provider=new Document();
        ContentResolver resolver=ContentResolver.wrap(provider);
        Context documents=new ContextWrapper(app){
            @Override public Context getApplicationContext(){return this;}
            @Override public ContentResolver getContentResolver(){return resolver;}
        };
        Uri uri=Uri.parse("content://fixture/document");
        check(local.files(isolated).isEmpty(),"provider test setup");
        Set<String> initial=new HashSet<>(Arrays.asList(local.dir().list()));
        try(Store writer=new Store(documents)){
            // Close failure, EOF, overrun, descriptor EOF, two conflicting known lengths,
            // then valid retry, unknown/null, legacy and empty.
            Long[] lengths={5L,5L,4L,null,5L,3L,5L,null,-1L,null,0L};
            long[] declared={-1,-1,-1,5,3,5,5,-1,-1,-1,-1};
            int[] sent={5,3,5,3,3,5,5,5,5,5,0};
            for(int i=0;i<lengths.length;i++){
                provider.sent=sent[i];
                provider.declared=declared[i];
                provider.reported=lengths[i];
                provider.failClose=i==0;
                provider.rejectSize=i==9;
                int closed=provider.closed;
                boolean failed=false;
                Store.Attachment result=null;
                try{result=writer.add(isolated,uri);}catch(IOException expected){failed=true;}
                check(provider.closed==closed+1,"provider stream not closed exactly once "+i);
                if(!before&&i<6){
                    check(failed&&result==null&&local.files(isolated).isEmpty(),"unsafe provider failure "+i);
                }else{
                    // Reference committed the file before discovering the close error.
                    Store.Attachment row=single(local,isolated);
                    check(failed==(before&&i==0)&&((failed&&result==null)||(!failed&&result.id.equals(row.id))),
                        "provider result mismatch "+i);
                    check("provider.bin".equals(row.name)&&row.size==provider.sent,"provider metadata "+i);
                    try(DataInputStream saved=new DataInputStream(new FileInputStream(local.file(row.id)))){
                        byte[] bytes=new byte[provider.sent];saved.readFully(bytes);
                        check(saved.read()==-1&&Arrays.equals(bytes,Arrays.copyOf(provider.bytes,provider.sent)),
                            "provider bytes "+i);
                    }
                    local.remove(row);gone(local.file(row.id));
                }
                check(initial.equals(new HashSet<>(Arrays.asList(local.dir().list()))),"provider file leak "+i);
            }
            // The URI can legitimately refer to just three bytes of a larger file.
            provider.container=File.createTempFile("notes-slice-",".bin",app.getCacheDir());
            try{
                try(FileOutputStream file=new FileOutputStream(provider.container)){file.write(provider.bytes);}
                provider.reported=3L;
                Store.Attachment part=writer.add(isolated,uri);
                check(part.size==3&&part.id.equals(single(local,isolated).id),"descriptor slice row");
                try(DataInputStream saved=new DataInputStream(new FileInputStream(local.file(part.id)))){
                    byte[] content=new byte[3];saved.readFully(content);
                    check(saved.read()==-1&&Arrays.equals(content,Arrays.copyOfRange(provider.bytes,1,4)),
                        "descriptor slice boundaries");
                }
                local.remove(part);gone(local.file(part.id));
            }finally{check(provider.container.delete(),"slice fixture cleanup");}
            check(initial.equals(new HashSet<>(Arrays.asList(local.dir().list()))),"slice file leak");
        }
    }

    private void attachmentFaults()throws Exception{
        documentImports();
        // Fail exactly the post-INSERT scheduling lookup. File and SQLite stay real.
        class WakeFailure extends ContextWrapper {
            int calls;
            WakeFailure(Context base){super(base);}
            @Override public Context getApplicationContext(){return this;}
            @Override public SharedPreferences getSharedPreferences(String name,int mode){
                if("space-v1".equals(name)){calls++;throw new IllegalStateException("test scheduling unavailable");}
                return super.getSharedPreferences(name,mode);
            }
        }
        WakeFailure simulation=new WakeFailure(app);
        Store.Attachment saved=null;
        try(Store writer=new Store(simulation)){
            try{saved=writer.copy(isolated,"durable.bin","application/octet-stream",new ByteArrayInputStream(DATA));}
            catch(IOException expected){
                check(before&&expected.getCause() instanceof IllegalStateException,"unexpected write failure");
            }
        }
        Store.Attachment attached=single(local,isolated);
        check(simulation.calls==1,"did not reach sync wake");
        Store.Attachment extra=local.copy(isolated,"delete.bin","application/octet-stream",new ByteArrayInputStream(DATA));
        boolean deleteThrew=false;
        try(Store writer=new Store(simulation)){
            try{writer.remove(extra);}catch(IllegalStateException postCommit){deleteThrew=true;}
        }
        check(simulation.calls==2&&deleteThrew==before&&local.attachment(extra.id)==null,
            "delete wake failure did not match committed result");
        gone(local.file(extra.id));
        if(before){
            check(saved==null&&!local.file(attached.id).exists(),"original dangling attachment not reproduced");
            local.remove(attached);
            return;
        }
        check(saved!=null&&saved.id.equals(attached.id)&&intact(local,attached),"committed file lost after wake failure");
        String[] inventory=local.dir().list();
        check(inventory!=null,"missing storage");
        for(int i=0;i<2;i++){
            boolean failed=false;
            InputStream source=i==0?new InputStream(){
                @Override public int read()throws IOException{throw new IOException("test source failure");}
            }:new ByteArrayInputStream(DATA);
            try{local.copy(i==0?isolated:-100,"invalid.bin","application/octet-stream",source);}
            catch(IOException expected){failed=true;}
            check(failed&&new HashSet<>(Arrays.asList(inventory)).equals(new HashSet<>(Arrays.asList(local.dir().list())))
                &&single(local,isolated).id.equals(saved.id),"pre-commit rollback");
        }
    }

    // Two actual SQLite stores and private file roots, one local journal, no external endpoint.
    private static final class Source extends ContextWrapper {
        private final String label;
        Source(Context base){this(base,"source");}
        Source(Context base,String label){super(base);this.label=label;}
        @Override public Context getApplicationContext(){return this;}
        @Override public File getDatabasePath(String name){return super.getDatabasePath(label+"-"+name);}
        @Override public File getFilesDir(){return getBaseContext().getDir(label,MODE_PRIVATE);}
    }
    private static void sync(Store store,SpaceCode code,String scope,NoteSyncTransport.LocalExchange journal)throws IOException{
        try(NoteSyncTransport transport=new NoteSyncTransport(code,()->true,journal)){
            new NoteSync.Session(store,scope,transport).sync();
        }
    }
    private void seed(Store sender,SpaceCode code,String scope,NotesLanJournal journal)throws Exception{
        long from=sender.create(1,TITLE,"version one");
        sender.copy(from,"payload.bin","application/octet-stream",new ByteArrayInputStream(DATA));
        sync(sender,code,scope,journal::request);
        sync(local,code,scope,journal::request);
        record=find(local,TITLE,"version one");
        Store.Attachment previous=single(local,record);
        check(intact(local,previous),"initial replication");
        try(RandomAccessFile out=new RandomAccessFile(local.file(previous.id),"rw")){out.setLength(9);}
        sender.save(from,TITLE,"version two","");
        sync(sender,code,scope,journal::request);
        sync(local,code,scope,journal::request);
        check(find(local,TITLE,"version two")==record&&previous.id.equals(single(local,record).id)
            &&local.file(previous.id).length()==9,"original truncated reuse not reproduced");

        isolated=local.create(1,RESTORED,"offline");
        Store.isolate(local.getWritableDatabase(),isolated);
        long hidden=local.create(1,"QA hidden","hidden");
        local.delete(hidden);
        long locked=local.create(1,"QA locked","locked");
        local.setPin(locked,new byte[16],new byte[32]);
        check(state.edit().putString("fixture",code.text).putLong("source",from)
            .putLong("local",record).putLong("isolated",isolated).putLong("hidden",hidden)
            .putLong("protected",locked).putString("truncated",previous.id).commit(),"fixture state");
        visibility();
        attachmentFaults();
    }
    private void repair(Store sender,SpaceCode code,String scope,NotesLanJournal journal)throws Exception{
        long from=state.getLong("source",0);
        Store.Attachment broken=single(local,record);
        check(broken.id.equals(state.getString("truncated",""))&&local.file(broken.id).length()==9,
            "original broken install was reset");
        visibility();
        attachmentFaults();
        sender.save(from,TITLE,"version three","");
        sync(sender,code,scope,journal::request);
        Set<String> files=new HashSet<>(Arrays.asList(local.dir().list()));
        // Drop the second payload block once, after the first was written to staging.
        boolean[] progress={false,false};
        sync(local,code,scope,request->{
            if(request[0]=='G'&&progress[0]&&!progress[1]){
                progress[1]=true;throw new IOException("test interruption");
            }
            byte[] answer=journal.request(request);
            if(request[0]=='G'&&answer.length>NoteSyncTransport.CHUNK)progress[0]=true;
            return answer;
        });
        check(progress[1]&&find(local,TITLE,"version two")==record&&single(local,record).id.equals(broken.id)
            &&files.equals(new HashSet<>(Arrays.asList(local.dir().list()))),"partial transfer replaced old state");
        sync(local,code,scope,journal::request);
        Store.Attachment repaired=single(local,record);
        gone(local.file(broken.id));
        check(find(local,TITLE,"version three")==record&&!repaired.id.equals(broken.id)
            &&intact(local,repaired)&&!local.file(broken.id).exists(),"retry did not replace truncated attachment");

        NoteSync.open(this,local,record);
        try{
            sender.save(from,TITLE,"version four","");
            sync(sender,code,scope,journal::request);
            sync(local,code,scope,journal::request);
            check(find(local,TITLE,"version three")==record,"active editor was overwritten");
        }finally{NoteSync.close(this,app);}
        sync(local,code,scope,journal::request);
        check(find(local,TITLE,"version four")==record&&repaired.id.equals(single(local,record).id)
            &&intact(local,repaired),"healthy attachment was not reused");

        sender.save(from,TITLE,"remote edit","");
        local.save(record,TITLE,"local edit","");
        sync(sender,code,scope,journal::request);
        sync(local,code,scope,journal::request);
        long remote=find(local,TITLE,"remote edit");
        check(remote!=record&&find(local,TITLE,"local edit")==record&&intact(local,single(local,remote))
            &&intact(local,single(local,record)),"concurrent edits or attachment lost");
        local.delete(remote);
        sync(local,code,scope,journal::request);
        check(local.hidden(remote)&&intact(local,single(local,remote))&&find(sender,TITLE,"remote edit")==from,
            "local hide damaged another copy");
        check(state.edit().putLong("remote",remote).commit(),"checkpoint");
    }

    // Only the candidate stages load this helper. The same companion first reproduces
    // failures against the original APK, which predates the cleanup table.
    private static final class CleanupProof {
        private static final byte[] SMALL=Arrays.copyOf(DATA,4096);
        private static Store.Attachment add(Store store,long id)throws IOException{
            return store.copy(id,"qa.bin","application/octet-stream",new ByteArrayInputStream(SMALL));
        }
        private static long count(SQLiteDatabase db,String table){
            try(Cursor c=db.rawQuery("SELECT count(*) FROM "+table,null)){c.moveToFirst();return c.getLong(0);}
        }
        private static void denied(Store store,Store.Attachment a){
            boolean failed=false;
            try{store.remove(a);}catch(SQLiteException refusal){failed=true;}
            check(failed&&store.attachment(a.id)!=null,"unsafe or stale removal accepted");
        }
        private static void refuseQueue(SQLiteDatabase db){
            db.execSQL("CREATE TEMP TRIGGER fail_queue BEFORE INSERT ON attachment_cleanup "
                +"BEGIN SELECT RAISE(ABORT,'queue unavailable'); END");
        }
        static void storage(Context app,SharedPreferences state,Bundle result)throws Exception{
            Source fixture=new Source(app,"cleanup");
            try(Store store=new Store(fixture,false)){
                SQLiteDatabase db=store.getWritableDatabase();
                long first=store.create(1,"cleanup","one"),second=store.create(1,"cleanup","two");
                File orphan=store.file(SpaceCode.id());
                check(orphan.createNewFile(),"orphan fixture");
                Store.Attachment a=add(store,first);
                File original=store.file(a.id);
                a.note=second;denied(store,a);a.note=first;
                refuseQueue(db);denied(store,a);
                db.execSQL("DROP TRIGGER fail_queue");
                db.beginTransaction();
                try{
                    store.remove(a);
                    check(store.attachment(a.id)==null&&AttachmentCleanup.pending(db)&&original.isFile(),"uncommitted unlink");
                }finally{db.endTransaction();} // simulate an outer rollback
                check(single(store,first).id.equals(a.id)&&original.isFile()&&!AttachmentCleanup.pending(db),"queue rollback");
                store.delete(first);denied(store,a);store.unhide(first);
                store.setPin(first,new byte[16],new byte[32]);denied(store,a);
                store.setPin(first,null,null);

                File alias=store.file(SpaceCode.id());
                check(original.renameTo(alias),"move fixture");
                Os.symlink(alias.getPath(),original.getPath());
                denied(store,a);
                check(alias.length()==SMALL.length&&original.delete()&&alias.renameTo(original),"symlink followed");
                store.remove(a);
                File dir=store.dir();
                Os.chmod(dir.getPath(),0500);
                try{
                    check(!AttachmentCleanup.drain(store)&&AttachmentCleanup.pending(db)&&original.isFile(),
                        "failed unlink lost receipt");
                }finally{Os.chmod(dir.getPath(),0700);}
                db.execSQL("CREATE TEMP TRIGGER fail_receipt BEFORE DELETE ON attachment_cleanup "
                    +"BEGIN SELECT RAISE(ABORT,'lost receipt'); END");
                check(!AttachmentCleanup.drain(store)&&!original.exists()&&AttachmentCleanup.pending(db),
                    "interruption after unlink not captured");
                db.execSQL("DROP TRIGGER fail_receipt");
                check(AttachmentCleanup.drain(store)&&AttachmentCleanup.drain(store),"missing file retry");

                Store.Attachment moved=add(store,first);
                store.remove(moved);
                db.execSQL("INSERT INTO attachments(id,note,name,mime,size) VALUES(?,?,?,?,?)",
                    new Object[]{moved.id,second,moved.name,moved.mime,moved.size});
                store.setPin(second,new byte[16],new byte[32]);store.delete(second);
                check(!AttachmentCleanup.pending(db)&&AttachmentCleanup.drain(store)
                    &&single(store,second).id.equals(moved.id)&&store.file(moved.id).isFile(),"new reference removed");
                Store.Attachment replaced=add(store,first);
                File name=store.file(replaced.id);
                store.remove(replaced);
                check(name.renameTo(alias),"replace fixture");
                try(FileOutputStream file=new FileOutputStream(name)){file.write(SMALL);}
                check(AttachmentCleanup.drain(store)&&name.length()==SMALL.length&&alias.isFile()&&orphan.isFile(),
                    "different inode or pre-existing orphan removed");

                ArrayList<File> batch=new ArrayList<>();
                for(int i=0;i<40;i++){
                    Store.Attachment item=add(store,first);
                    batch.add(store.file(item.id));store.remove(item);
                }
                check(count(db,"attachment_cleanup")==batch.size(),"batch not queued");
                long start=SystemClock.elapsedRealtimeNanos();
                check(AttachmentCleanup.drain(store),"batch drain");
                long micros=(SystemClock.elapsedRealtimeNanos()-start)/1000;
                int removed=0;
                for(File file:batch)if(!file.exists())removed++;
                check(removed==batch.size()&&count(db,"attachment_cleanup")==0&&orphan.exists()
                    &&name.exists()&&store.file(moved.id).exists(),"batch changed unrelated files");
                result.putString("cleanup","PASS processed="+removed+" bytesPerFile="+SMALL.length+" elapsedUs="+micros);

                Store.Attachment interrupted=add(store,first);
                store.remove(interrupted);
                check(AttachmentCleanup.pending(db)&&store.file(interrupted.id).isFile()
                    &&store.attachment(interrupted.id)==null,"no durable pending work");
                check(state.edit().putString("interrupted",interrupted.id).putString("orphan",orphan.getName())
                    .putString("retained",moved.id).commit(),"restart fixture");
            }
        }
        static void resume(Context app,SharedPreferences state,Bundle result)throws Exception{
            String id=state.getString("interrupted","");
            Source fixture=new Source(app,"cleanup");
            try(Store previous=new Store(fixture,false)){
                check(previous.file(id).isFile()&&AttachmentCleanup.pending(previous.getWritableDatabase())
                    &&previous.attachment(id)==null,"pending deletion lost on process death");
            }
            try(Store reopened=new Store(fixture)){
                SQLiteDatabase db=reopened.getWritableDatabase();
                gone(reopened.file(id));
                long deadline=SystemClock.elapsedRealtime()+5000;
                while(AttachmentCleanup.pending(db)&&SystemClock.elapsedRealtime()<deadline)Thread.sleep(25);
                check(!AttachmentCleanup.pending(db)&&reopened.file(state.getString("orphan","")).exists()
                    &&reopened.file(state.getString("retained","")).isFile(),"restart cleanup scope");
                result.putString("cleanup","PASS resumed after force-stop");
            }
        }
        private static NoteSyncDb.Outbox loseReply(Store out,SpaceCode code,String scope,NotesLanJournal journal,
                                                   boolean delivered)throws Exception{
            boolean[] dropped={false};
            try{
                sync(out,code,scope,q->{
                    if(q[0]!='P')return journal.request(q);
                    if(delivered)check(journal.request(q)[0]=='Y',"publish rejected");
                    dropped[0]=true;
                    throw new IOException("lost reply");
                });
                throw new AssertionError("reply loss not reported");
            }catch(IOException expected){check(dropped[0],"failed before publish");}
            NoteSyncDb.Outbox saved=new NoteSyncDb(out,scope).outbox();
            check(saved!=null,"missing saved publish");
            return saved;
        }
        private static void noPublish(Store store,SpaceCode code,String scope,NotesLanJournal journal)throws IOException{
            sync(store,code,scope,q->{
                check(q[0]!='P'&&q[0]!='H'&&q[0]!='B',"hidden or already accepted note uploaded");
                return journal.request(q);
            });
        }
        static void receipts(Context app,SpaceCode code,Bundle result)throws Exception{
            String scope=code.proof("lost reply");
            Source source=new Source(app,"receipt-sender"),target=new Source(app,"receipt-reader");
            try(Store out=new Store(source,false);Store in=new Store(target,false);
                NotesLanJournal journal=new NotesLanJournal(source,scope)){
                NoteSyncDb db=new NoteSyncDb(out,scope);
                long first=out.create(1,"accepted","first");
                Store.Attachment attachment=add(out,first);
                NoteSyncDb.Outbox sent=loseReply(out,code,scope,journal,true);
                out.delete(first);
                db.db.execSQL("CREATE TEMP TRIGGER fail_echo BEFORE DELETE ON note_sync_inbox "
                    +"BEGIN SELECT RAISE(ABORT,'receipt interrupted'); END");
                boolean aborted=false;
                try{noPublish(out,code,scope,journal);}catch(SQLiteException refusal){aborted=true;}
                db.db.execSQL("DROP TRIGGER fail_echo");
                check(aborted&&db.find(sent.uuid).seq==0&&count(db.db,"note_sync_outbox")==1
                    &&count(db.db,"note_sync_inbox")==1,"receipt transaction split");
                long other=out.create(1,"independent","visible");
                String allowed=db.pending(Collections.emptySet()).uuid;
                int[] publishes={0};
                sync(out,code,scope,q->{
                    if(q[0]=='P'){
                        check(allowed.equals(SpaceCode.hex(Arrays.copyOfRange(q,17,33)))&&!allowed.equals(sent.uuid),
                            "hidden UUID escaped");
                        publishes[0]++;
                    }
                    return journal.request(q);
                });
                check(publishes[0]==1&&out.hidden(first)&&out.file(attachment.id).isFile()
                    &&find(out,"independent","visible")==other&&db.find(sent.uuid).parent.equals(sent.rev)
                    &&db.find(sent.uuid).seq==1&&db.outbox()==null&&count(db.db,"note_sync_inbox")==0,
                    "accepted hidden revision not reconciled");
                out.unhide(first);
                noPublish(out,code,scope,journal);noPublish(in,code,scope,journal);
                long peer=find(in,"accepted","first");
                check(find(out,"accepted","first")==first&&find(in,"independent","visible")>0
                    &&count(journal.getReadableDatabase(),"revisions")==2&&count(db.db,"note_sync_conflict")==0,
                    "duplicate after restore");

                // Another writer wins first. The accepted local copy uses the revision as its UUID.
                out.save(first,"accepted","local","");
                in.save(peer,"accepted","remote","");
                sync(in,code,scope,journal::request);
                NoteSyncDb.Outbox conflict=loseReply(out,code,scope,journal,true);
                out.delete(first);
                lag(out,code,scope);
                check(count(db.db,"note_sync_held")==1,"missing delayed conflict receipt");
                noPublish(out,code,scope,journal);
                check(out.hidden(first)&&db.find(conflict.rev).local==first&&db.find(conflict.rev).seq==4
                    &&find(out,"accepted","remote")!=first&&single(out,first).id.equals(attachment.id),
                    "conflict receipt reassigned hidden copy");
                out.unhide(first);
                noPublish(out,code,scope,journal);noPublish(in,code,scope,journal);
                long peerConflict=find(in,"accepted","local");
                check(peerConflict!=peer&&find(out,"accepted","local")==first
                    &&count(journal.getReadableDatabase(),"revisions")==4,"conflict replayed");

                out.save(first,"accepted","earlier","");
                NoteSyncDb.Outbox earlier=loseReply(out,code,scope,journal,true);
                out.save(first,"accepted","latest","");out.delete(first);
                noPublish(out,code,scope,journal);
                check(db.find(earlier.uuid).parent.equals(earlier.rev)&&db.dirty(db.find(earlier.uuid)),
                    "receipt incorrectly acknowledged a newer edit");
                out.unhide(first);
                sync(out,code,scope,journal::request);noPublish(in,code,scope,journal);
                check(find(in,"accepted","latest")==peerConflict&&count(journal.getReadableDatabase(),"revisions")==6,
                    "newer edit lost or duplicated");

                long unsent=out.create(1,"not delivered","pending");
                NoteSyncDb.Outbox missing=loseReply(out,code,scope,journal,false);
                out.delete(unsent);
                noPublish(out,code,scope,journal);
                check(db.find(missing.uuid).seq==0&&db.outbox()==null,"unaccepted publish acknowledged");
                out.unhide(unsent);
                sync(out,code,scope,journal::request);noPublish(in,code,scope,journal);
                check(find(in,"not delivered","pending")>0&&count(journal.getReadableDatabase(),"revisions")==7,
                    "missing publish failed to recover");

                noPublish(out,code,scope,journal);
                check(count(db.db,"note_sync_inbox")==0,"unexpected residual receipt");
                long mismatch=out.create(1,"isolated","unconfirmed");
                NoteSyncDb.Outbox invalid=loseReply(out,code,scope,journal,false);
                byte[] rev=NoteSyncTransport.binary(invalid.rev);
                byte[] frame=NoteSyncTransport.message('Y',java.nio.ByteBuffer.allocate(8).putLong(8).array(),
                    rev,NoteSyncTransport.binary(invalid.uuid),Arrays.copyOfRange(invalid.frame,49,invalid.frame.length));
                NoteSyncDb foreign=new NoteSyncDb(out,code.proof("different invitation"));
                foreign.intake(8,invalid.uuid,rev,frame);
                frame[frame.length-1]^=1;
                db.intake(8,invalid.uuid,rev,frame);
                check(db.outbox()!=null&&db.find(invalid.uuid).seq==0,"foreign or mismatched receipt accepted");
                Store.isolate(db.db,mismatch);
                check(db.outbox()==null&&db.pending(Collections.emptySet())==null&&db.find(invalid.uuid).seq==0
                    &&count(db.db,"note_sync_inbox")==2,"isolated revision or unrelated inbox consumed");
                result.putString("receipt","PASS lost ACK, hide, unrelated UUID, restore, conflict, newer edit, no ACK, isolation");
            }
        }
        // Simulate a read replica that temporarily lags behind accepted publishes.
        private static void lag(Store store,SpaceCode code,String scope)throws IOException{
            sync(store,code,scope,q->{
                check(q[0]=='L',"hidden data sent while waiting for history");
                return new byte[]{'N'};
            });
        }
        static void delay(Context app,SpaceCode code,SharedPreferences state,Bundle result)throws Exception{
            String scope=code.proof("delayed receipt");
            Source source=new Source(app,"held-sender");
            try(Store out=new Store(source,false);NotesLanJournal journal=new NotesLanJournal(source,scope)){
                NoteSyncDb db=new NoteSyncDb(out,scope);
                long first=out.create(1,"delayed","one");add(out,first);
                NoteSyncDb.Outbox sent=loseReply(out,code,scope,journal,true);
                out.delete(first);
                db.db.execSQL("CREATE TEMP TRIGGER fail_hold BEFORE INSERT ON note_sync_held "
                    +"BEGIN SELECT RAISE(ABORT,'no space'); END");
                boolean aborted=false;
                try{lag(out,code,scope);}catch(SQLiteException refusal){aborted=true;}
                db.db.execSQL("DROP TRIGGER fail_hold");
                check(aborted&&count(db.db,"note_sync_held")==0&&count(db.db,"note_sync_outbox")==1,
                    "failed handoff lost active publish");
                long second=out.create(1,"different","two");
                NoteSyncDb.Pending next=db.pending(Collections.emptySet());
                check(next.local==second,"hidden publish blocked another UUID");
                boolean[] dropped={false};
                try{
                    sync(out,code,scope,q->{
                        if(q[0]=='L')return new byte[]{'N'};
                        if(q[0]!='P')return journal.request(q);
                        check(next.uuid.equals(SpaceCode.hex(Arrays.copyOfRange(q,17,33)))
                            &&journal.request(q)[0]=='Y',"unexpected hidden publish");
                        dropped[0]=true;
                        throw new IOException("second reply lost");
                    });
                    throw new AssertionError("second reply not dropped");
                }catch(IOException expected){check(dropped[0],"failed before second publish");}
                NoteSyncDb.Outbox active=db.outbox();
                check(active!=null&&next.uuid.equals(active.uuid)&&count(db.db,"note_sync_held")==1
                    &&count(journal.getReadableDatabase(),"revisions")==2,"hidden handoff did not free active outbox");
                check(state.edit().putLong("heldId",first).putString("heldUuid",sent.uuid)
                    .putString("heldRev",sent.rev).putString("activeRev",active.rev).commit(),"delayed receipt fixture");
                result.putString("delayed","PASS hidden handoff rollback, two outstanding receipts");
            }
        }
        static void delayedRestart(Context app,SpaceCode code,SharedPreferences state,Bundle result)throws Exception{
            String scope=code.proof("delayed receipt");
            Source source=new Source(app,"held-sender");
            try(Store out=new Store(source,false);Store in=new Store(new Source(app,"held-reader"),false);
                NotesLanJournal journal=new NotesLanJournal(source,scope)){
                NoteSyncDb db=new NoteSyncDb(out,scope);
                long first=state.getLong("heldId",0);
                String uuid=state.getString("heldUuid","");
                NoteSyncDb.Outbox active=db.outbox();
                check(out.hidden(first)&&count(db.db,"note_sync_held")==1&&active!=null
                    &&active.rev.equals(state.getString("activeRev","")),"lost pending state at restart");
                int[] retries={0};
                sync(out,code,scope,q->{
                    if(q[0]=='L')return db.cursor()==0?journal.request(q):new byte[]{'N'};
                    check(Arrays.equals(active.frame,q),"late receipt displaced an unrelated publish");
                    retries[0]++;
                    return journal.request(q);
                });
                check(retries[0]==1&&db.find(uuid).parent.equals(state.getString("heldRev",""))
                    &&out.hidden(first)&&db.outbox()==null&&count(db.db,"note_sync_held")==0,
                    "late receipt lost or published hidden note");
                out.unhide(first);
                noPublish(out,code,scope,journal);noPublish(in,code,scope,journal);
                long peer=find(in,"delayed","one");
                check(find(out,"delayed","one")==first&&find(in,"different","two")>0
                    &&count(journal.getReadableDatabase(),"revisions")==2,"late echo caused duplicate");

                // Unhide before the echo is visible. The exact saved revision must
                // precede the new edit, without creating an extra conflict copy.
                out.save(first,"delayed","intermediate","");
                NoteSyncDb.Outbox previous=loseReply(out,code,scope,journal,true);
                out.save(first,"delayed","final","");out.delete(first);
                lag(out,code,scope);
                check(count(db.db,"note_sync_held")==1&&db.outbox()==null,"older generation lost during hide");
                out.unhide(first);
                ArrayList<byte[]> writes=new ArrayList<>();
                sync(out,code,scope,q->{
                    if(q[0]=='L')return new byte[]{'N'};
                    if(q[0]=='P')writes.add(q.clone());
                    return journal.request(q);
                });
                noPublish(out,code,scope,journal);noPublish(in,code,scope,journal);
                check(writes.size()==2&&Arrays.equals(previous.frame,writes.get(0))
                    &&previous.rev.equals(SpaceCode.hex(Arrays.copyOfRange(writes.get(1),33,49)))
                    &&find(in,"delayed","final")==peer&&count(journal.getReadableDatabase(),"revisions")==4
                    &&count(db.db,"note_sync_conflict")==0&&count(db.db,"note_sync_held")==0,
                    "stale read replay lost edit or created conflict");
                result.putString("delayed","PASS force-stop, targeted ACK, exact retry, latest generation");
            }
        }
        static void grants(Context app,SpaceCode code)throws Exception{
            String scope=code.proof("recovered grant");
            SpaceCode foreignCode=new SpaceCode(SpaceCode.fresh());
            String other=foreignCode.proof("other invitation");
            Source source=new Source(app,"held-grant");
            try(Store out=new Store(source,false);NotesLanJournal journal=new NotesLanJournal(source,scope);
                NotesLanJournal foreign=new NotesLanJournal(source,other)){
                NoteSyncDb db=new NoteSyncDb(out,scope);
                long id=out.create(1,"private recovery","one");
                Store.isolate(db.db,id);
                db.db.execSQL("INSERT INTO note_recovered_revision(scope,revision,note) VALUES (?,?,?)",
                    new Object[]{scope,SpaceCode.id(),id});
                NoteSyncDb.allowRecovered(out,scope);
                NoteSyncDb.Outbox saved=loseReply(out,code,scope,journal,false);
                out.delete(id);lag(out,code,scope);out.unhide(id);
                noPublish(out,foreignCode,other,foreign);
                check(count(db.db,"note_sync_held")==1&&count(foreign.getReadableDatabase(),"revisions")==0,
                    "pending publish crossed invitations");
                db.db.delete("note_recovery_share","scope=?",new String[]{scope});
                noPublish(out,code,scope,journal);
                check(count(db.db,"note_sync_held")==0&&db.outbox()==null&&out.get(id)!=null,
                    "revoked grant reactivated");
                // An older APK may have left an outbound tombstone in the single-slot outbox.
                db.db.execSQL("INSERT INTO note_sync_outbox VALUES (?,?,?,?,1,?)",
                    new Object[]{scope,saved.uuid,saved.rev,saved.generation,saved.frame});
                out.delete(id);lag(out,code,scope);
                check(db.outbox()==null&&count(db.db,"note_sync_held")==0,"legacy tombstone retained");

                long advanced=out.create(1,"old client","stale");
                NoteSyncDb.Outbox stale=loseReply(out,code,scope,journal,false);
                out.delete(advanced);lag(out,code,scope);
                check(count(db.db,"note_sync_held")==1,"missing old-client fixture");
                // An older writer already advanced the parent while this row was held.
                db.head(stale.uuid,SpaceCode.id(),9,stale.generation);
                out.unhide(advanced);db.reconcileHeld();
                check(count(db.db,"note_sync_held")==0&&db.outbox()==null,"older client replayed an obsolete parent");
            }
        }
        static void protectedFiles(Context app,SpaceCode code,Bundle result)throws Exception{
            String scope=code.proof("protected replacement");
            Source source=new Source(app,"guard-sender");
            try(Store out=new Store(source,false);Store in=new Store(new Source(app,"guard-reader"),false);
                NotesLanJournal journal=new NotesLanJournal(source,scope)){
                NoteSyncDb publisher=new NoteSyncDb(out,scope),reader=new NoteSyncDb(in,scope);
                long first=out.create(1,"guard","before");
                out.setPin(first,new byte[16],new byte[32]);
                Store.Attachment removed=add(out,first);
                out.copy(first,"retained.bin","application/octet-stream",new ByteArrayInputStream(SMALL,0,SMALL.length-1));
                String uuid=publisher.pending(Collections.emptySet()).uuid;
                sync(out,code,scope,journal::request);noPublish(in,code,scope,journal);
                long id=reader.find(uuid).local;
                check(in.get(id).secure&&in.files(id).size()==2,"protected note missing");
                in.setPin(id,new byte[16],new byte[32]);
                sync(in,code,scope,journal::request);noPublish(out,code,scope,journal);
                List<Store.Attachment> existing=in.files(id);
                File old=in.file(existing.get(0).id),retained=in.file(existing.get(1).id),orphan=in.file(SpaceCode.id());
                check(orphan.createNewFile()&&old.length()==SMALL.length&&retained.length()==SMALL.length-1,
                    "private attachment fixture");
                in.delete(id);
                out.remove(removed,first);out.save(first,"guard","after","");
                sync(out,code,scope,journal::request);noPublish(in,code,scope,journal);
                check(in.hidden(id)&&in.files(id).size()==2&&in.hasPin(id)&&old.isFile()
                    &&!AttachmentCleanup.pending(reader.db),"hidden protected data changed");
                in.unhide(id);
                refuseQueue(reader.db);
                boolean failed=false;
                try{noPublish(in,code,scope,journal);}catch(SQLiteException refusal){failed=true;}
                reader.db.execSQL("DROP TRIGGER fail_queue");
                check(failed&&in.files(id).size()==2&&in.hasPin(id)&&"before".equals(in.get(id).body)&&old.isFile(),
                    "protected replacement did not roll back");
                noPublish(in,code,scope,journal);
                check("after".equals(in.get(id).body)&&in.get(id).secure&&in.hasPin(id)
                    &&single(in,id).id.equals(existing.get(1).id)&&count(reader.db,"attachment_cleanup")==1
                    &&AttachmentCleanup.drain(in)&&!old.exists()&&retained.length()==SMALL.length-1&&orphan.exists(),
                    "protected cleanup escaped replacement");
                result.putString("protectedFiles","PASS PIN, hide, rollback, exact cleanup and retained bytes");
            }
        }
        static void replication(Context app,SpaceCode code,Bundle result)throws Exception{
            String scope=code.proof("synthetic delivery test");
            Source source=new Source(app,"queue-publisher"),destination=new Source(app,"queue-reader");
            try(Store out=new Store(source,false);Store in=new Store(destination,false);
                NotesLanJournal journal=new NotesLanJournal(source,scope)){
                long id=out.create(1,"delivery","one");
                Store.Attachment sent=add(out,id);
                NoteSyncDb publisher=new NoteSyncDb(out,scope),reader=new NoteSyncDb(in,scope);
                NoteSyncDb.Pending original=publisher.pending(Collections.emptySet());
                NoteSyncDb.Outbox saved=loseReply(out,code,scope,journal,true);
                check(saved!=null&&saved.generation.equals(original.generation),"pending frame lost");
                out.save(id,"delivery","two","");
                String newer=publisher.find(original.uuid).generation;
                ArrayList<byte[]> writes=new ArrayList<>();
                sync(out,code,scope,q->{
                    // If the read side still lacks the receipt, retry the same revision.
                    if(q[0]=='L')return new byte[]{'N'};
                    if(q[0]=='P')writes.add(q.clone());
                    return journal.request(q);
                });
                check(writes.size()==2&&Arrays.equals(saved.frame,writes.get(0))
                    &&!Arrays.equals(saved.frame,writes.get(1))&&!newer.equals(saved.generation)
                    &&publisher.outbox()==null&&publisher.pending(Collections.emptySet())==null
                    &&count(journal.getReadableDatabase(),"revisions")==2,"replay ordering or duplicate revision");
                sync(in,code,scope,journal::request);
                long copy=find(in,"delivery","two");
                Store.Attachment old=single(in,copy);
                File bytes=in.file(old.id);
                check(bytes.length()==SMALL.length,"initial peer file");
                in.delete(copy);
                out.remove(sent);out.save(id,"delivery","three","");
                sync(out,code,scope,journal::request);
                out.save(id,"delivery","four","");out.create(1,"unrelated","visible");
                sync(out,code,scope,journal::request);
                sync(in,code,scope,journal::request);
                check(find(in,"unrelated","visible")>0&&in.hidden(copy)&&"two".equals(in.get(copy).body)
                    &&old.id.equals(single(in,copy).id)&&bytes.isFile()&&count(reader.db,"note_sync_inbox")==2,
                    "hidden update dropped or blocked another UUID");
                sync(in,code,scope,q->{
                    check(q[0]!='G',"repeated hidden payload download");
                    return journal.request(q);
                });
                NoteSyncDb.Pending fresh=reader.find(original.uuid);
                NoteSyncDb.Snapshot empty=new NoteSyncDb.Snapshot("delivery","race","",1,false,false,Collections.emptyList());
                check(!reader.apply(fresh,original.uuid,SpaceCode.id(),fresh.seq+1,empty,false)
                    &&old.id.equals(single(in,copy).id)&&bytes.isFile(),"hide during transfer ignored");
                in.unhide(copy);
                refuseQueue(reader.db);
                boolean failed=false;
                try{sync(in,code,scope,journal::request);}catch(SQLiteException refusal){failed=true;}
                reader.db.execSQL("DROP TRIGGER fail_queue");
                check(failed&&find(in,"delivery","two")==copy&&old.id.equals(single(in,copy).id)&&bytes.isFile()
                    &&count(reader.db,"note_sync_inbox")==2,"replacement committed without cleanup receipt");
                sync(in,code,scope,journal::request);
                check(find(in,"delivery","four")==copy&&in.files(copy).isEmpty()
                    &&count(reader.db,"note_sync_inbox")==0&&count(reader.db,"attachment_cleanup")==1
                    &&bytes.isFile()&&AttachmentCleanup.drain(in)&&!bytes.exists(),"deferred update not applied");
                sync(in,code,scope,journal::request);
                check(count(journal.getReadableDatabase(),"revisions")==5&&reader.incoming(Collections.emptySet())==null,
                    "deferred revisions replayed again");

                long legacy=out.create(1,"legacy","saved");add(out,legacy);
                sync(out,code,scope,journal::request);sync(in,code,scope,journal::request);
                long retained=find(in,"legacy","saved");
                Store.Attachment keep=single(in,retained);
                NoteSyncDb.Pending head;
                try(Cursor c=reader.db.rawQuery("SELECT uuid FROM note_sync_ids WHERE local=?",new String[]{""+retained})){
                    check(c.moveToFirst(),"legacy identity");head=reader.find(c.getString(0));
                }
                check(reader.apply(head,head.uuid,SpaceCode.id(),head.seq+1,null,false)
                    &&single(in,retained).id.equals(keep.id)&&in.file(keep.id).isFile()
                    &&!AttachmentCleanup.pending(reader.db),"legacy tombstone removed bytes");
                result.putString("replication","PASS ACK replay, ordered generations, hidden versions, rollback, restore and tombstone");
            }
        }
    }

    @Override public void onStart(){
        super.onStart();
        Bundle out=new Bundle();
        try{
            app=getTargetContext();
            check("pro.veor.notes".equals(app.getPackageName())&&"pro.veor.notes.storagechecks".equals(getContext().getPackageName()),
                "wrong instrumented target");
            signing();out.putString("certificate","PASS synthetic APK signer");
            state=app.getSharedPreferences("synthetic-storage-proof",Context.MODE_PRIVATE);
            before="before".equals(stage);
            check(before||"after".equals(stage)||"restart".equals(stage),"unknown proof stage");
            String fixture=before?SpaceCode.fresh():state.getString("fixture","");
            SpaceCode code=new SpaceCode(fixture);
            String scope=code.proof("synthetic storage test");
            record=state.getLong("local",0);isolated=state.getLong("isolated",0);
            try(Store target=new Store(app);Store sender=new Store(new Source(app));NotesLanJournal journal=new NotesLanJournal(app,scope)){
                local=target;
                check(!target.getWritableDatabase().getPath().equals(sender.getWritableDatabase().getPath())
                    &&!target.dir().equals(sender.dir()),"stores not isolated");
                if(before)seed(sender,code,scope,journal);
                else if("after".equals(stage)){
                    repair(sender,code,scope,journal);
                    CleanupProof.storage(app,state,out);
                    CleanupProof.replication(app,code,out);
                    CleanupProof.receipts(app,code,out);
                    CleanupProof.grants(app,code);
                    CleanupProof.protectedFiles(app,code,out);
                    CleanupProof.delay(app,code,state,out);
                }else{
                    CleanupProof.resume(app,state,out);
                    CleanupProof.delayedRestart(app,code,state,out);
                    visibility();
                    check(find(local,TITLE,"local edit")==record&&intact(local,single(local,record))
                        &&intact(local,single(local,isolated))&&local.hidden(state.getLong("remote",0)),
                        "restart lost local state");
                }
            }
            if(!"restart".equals(stage))out.putString("documents",before
                ?"PASS reference close error, short, long and conflicting lengths reproduced"
                :"PASS atomic close, short/long/conflict rollback, retry, unknown, legacy, empty and slice");
            out.putString("assertions","PASS storage "+stage);
            finish(Activity.RESULT_OK,out);
        }catch(Throwable failure){
            String where=failure.getClass().getName();
            if(failure instanceof AssertionError)where+=" "+failure.getMessage();
            for(StackTraceElement line:failure.getStackTrace())
                if(line.getClassName().startsWith("pro.veor.notes."))where+=" "+line.getMethodName()+":"+line.getLineNumber();
            out.putString("failure",where);
            finish(Activity.RESULT_CANCELED,out);
        }
    }
}
