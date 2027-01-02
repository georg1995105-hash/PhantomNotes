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
    private String stage;
    private Context app;
    private SharedPreferences state;
    private Store local;
    private long record,isolated;
    private boolean before;

    @Override public void onCreate(Bundle args){
        super.onCreate(args);
        stage=args.getString("stage");
        start();
    }
    private static void check(boolean ok,String label){if(!ok)throw new AssertionError(label);}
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
                    local.remove(row);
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
                local.remove(part);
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
        Source(Context base){super(base);}
        @Override public Context getApplicationContext(){return this;}
        @Override public File getDatabasePath(String name){return super.getDatabasePath("source-"+name);}
        @Override public File getFilesDir(){return getBaseContext().getDir("source",MODE_PRIVATE);}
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

    @Override public void onStart(){
        super.onStart();
        Bundle out=new Bundle();
        try{
            app=getTargetContext();
            check("pro.veor.notes".equals(app.getPackageName())&&"pro.veor.notes.storagechecks".equals(getContext().getPackageName()),
                "wrong instrumented target");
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
                else if("after".equals(stage))repair(sender,code,scope,journal);
                else{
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
