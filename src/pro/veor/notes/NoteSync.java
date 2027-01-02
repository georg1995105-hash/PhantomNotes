package pro.veor.notes;

import android.app.job.*;
import android.content.*;
import android.os.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Opt-in replication of the private note database over the room's existing relay. */
public final class NoteSync extends JobService {
    private static final int RUN=0x4e535931, PERIODIC=0x4e535932;
    private static final String ENABLED="notes-sync-scope-v1", STATUS="notes-sync-status-v1";
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK=Executors.newSingleThreadExecutor();
    private static final Set<Runnable> LISTENERS=new CopyOnWriteArraySet<>();
    static final Map<Object,Long> EDITORS=new WeakHashMap<>();
    private static long wakeEpoch;
    private static Context scheduled;
    private static JobParameters running;
    private static final Runnable RUN_LATER=()->{
        Context app=scheduled;scheduled=null;
        // An explicit change or WSS reconnect refreshes a deferred one-shot run.
        // Leave the active run alone; it observes the wake epoch when finishing.
        if(app!=null&&running==null&&configuration(app)!=null)schedule(app,RUN);
    };
    private Future<?> worker;

    private static SharedPreferences prefs(Context app){return app.getSharedPreferences("space-v1",MODE_PRIVATE);}
    private static SpaceCode group(Context app){
        try{
            SharedPreferences p=prefs(app);
            if(!SpaceLocalRelease.lanAllowed(p))return null;
            SpaceCode code=new SpaceCode(p.getString("code",""));
            return code.host.isEmpty()?null:code;
        }catch(IllegalArgumentException ex){return null;}
    }
    private static String scope(SpaceCode code){return code.proof("notes-sync-scope-v1:"+code.host);}
    private static final class Plan {
  final SpaceCode code;
  final NotesLanInvite local;
  Plan(SpaceCode code,NotesLanInvite local){this.code=code;this.local=local;}
  String scope(){return local==null?NoteSync.scope(code):local.scope();}
 }
 private static Plan configuration(Context app){
  if(NotesRecoveryGuard.blocksNetwork(app))return null;
  NotesLanInvite local=NotesLanInvite.current(app);
  if(local!=null)return new Plan(local.notes,local);
  SpaceCode code=group(app);
  return code!=null&&scope(code).equals(prefs(app).getString(ENABLED,""))?new Plan(code,null):null;
 }
 static boolean available(Context app){return group(app)!=null;}
    static boolean enabled(Context app){return configuration(app)!=null;}
    static String status(Context app){return enabled(app)?prefs(app).getString(STATUS,"Ожидает подключения"):"";}
    static boolean enable(Context app,boolean on,String expectedGroup){
  if(on&&NotesRecoveryGuard.blocksNetwork(app))return false;
        SpaceCode code=group(app);
        if(code==null||!code.text.equals(expectedGroup))return false;
        SharedPreferences.Editor e=prefs(app).edit().remove(STATUS);
        if(on)e.putString(NotesRecoveryGuard.CHOICE,NotesRecoveryGuard.CONTINUE).putString(ENABLED,scope(code));else e.remove(ENABLED);
        if(!e.commit())return false;
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        if(on)resume(app);else if(scheduler!=null){scheduler.cancel(RUN);scheduler.cancel(PERIODIC);}
        signal();
        return true;
    }
    private static void schedule(Context app,int id){
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        if(scheduler==null)return;
        try{
            if(id==PERIODIC&&scheduler.getPendingJob(id)!=null)return;
            JobInfo.Builder job=new JobInfo.Builder(id,new ComponentName(app,NoteSync.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true);
            if(id==PERIODIC)job.setPeriodic(15*60*1000L);
            else job.setBackoffCriteria(15000,JobInfo.BACKOFF_POLICY_EXPONENTIAL);
            scheduler.schedule(job.build());
        }catch(RuntimeException ignored){}
    }
    static void resume(Context context){
        Context app=context.getApplicationContext();
        if(configuration(app)==null)return;
        schedule(app,PERIODIC);
        changed(app);
    }
    static void changed(Context context){
        Context app=context.getApplicationContext();
        if(configuration(app)==null)return;
        MAIN.post(()->{wakeEpoch++;scheduled=app;MAIN.removeCallbacks(RUN_LATER);MAIN.postDelayed(RUN_LATER,800);});
    }
    static void addListener(Runnable listener){LISTENERS.add(listener);}
    static void removeListener(Runnable listener){LISTENERS.remove(listener);}
    private static void signal(){MAIN.post(()->{for(Runnable listener:LISTENERS)listener.run();});}
    static Store.Note open(Object editor,Store store,long id){
        synchronized(EDITORS){
            Store.Note note=store.get(id);
            if(note!=null)EDITORS.put(editor,id);
            return note;
        }
    }
    static void close(Object editor,Context app){
        boolean wasEditing;
        synchronized(EDITORS){wasEditing=EDITORS.remove(editor)!=null;}
        if(wasEditing)changed(app);
    }
    @Override public boolean onStartJob(JobParameters args){
        Plan code=configuration(this);
        if(code==null)return false;
        if(running!=null){wakeEpoch++;return false;}
        running=args;
        long startEpoch=wakeEpoch;
        worker=WORK.submit(()->{
            boolean retry=false;
            try(Store store=new Store(this);NoteSyncTransport transport=code.local==null?
      new NoteSyncTransport(code.code,()->configured(code)):
      new NoteSyncTransport(code.code,()->configured(code),body->SpaceHub.get(this).notesLanRequest(code.local,body))){
                String status=new Session(store,code.scope(),transport).sync();
                report(code,status);
            }catch(IOException|RuntimeException e){
                String reason=e instanceof IOException?e.getMessage():null;
                if(reason==null||reason.length()>160)reason="Не удалось синхронизировать заметки";
                report(code,reason);
                retry=true;
            }finally{
                boolean reschedule=retry;
                MAIN.post(()->{
                    if(running!=args)return;
                    running=null;
                    jobFinished(args,reschedule);
                    if(wakeEpoch!=startEpoch)changed(this);
                });
            }
        });
        return true;
    }
    private boolean configured(Plan code){
        Plan current=configuration(this);
        return current!=null&&current.scope().equals(code.scope());
    }
    private void report(Plan code,String status){
        if(configured(code)){
            prefs(this).edit().putString(STATUS,status).apply();signal();
        }
    }
    @Override public boolean onStopJob(JobParameters args){
        if(running==args){running=null;worker.cancel(true);}
        return configuration(this)!=null;
    }

    static final class Session {
        private static final int MAX_METADATA=8*1024*1024;
        private static final long MAX_ATTACHMENT=2147483648L;
        final NoteSyncDb local;
        final NoteSyncTransport net;

  Session(Store store,String scope,NoteSyncTransport transport){
   local=new NoteSyncDb(store,scope);net=transport;
        }
        String sync()throws IOException{
            Set<String> blocked=new HashSet<>();
            String problem=null;
            boolean full=false;
            for(;;){
                byte[] frame=net.request(local.request());
                if(frame.length==1&&frame[0]=='R')return "История на сервере откатилась. Изменения сохранены здесь.";
                if(frame.length==1&&frame[0]=='N')break;
                if(frame.length<42+61||frame[0]!='Y')throw corruption();
                long seq=ByteBuffer.wrap(frame,1,8).getLong();
                if(seq<=local.cursor())throw corruption();
                local.intake(seq,key(frame),Arrays.copyOfRange(frame,9,25),frame);
            }
            try{
                local.reconcileHeld();
                for(NoteSyncDb.Outbox saved;(saved=local.outbox())!=null;)publish(saved);
                for(NoteSyncDb.Pending next;(next=local.pending(blocked))!=null;){
                    net.checkActive();
                    try{prepare(next);}
                    catch(NoteSyncTransport.Quota|NoteSyncTransport.LinkFailure|InterruptedIOException e){throw e;}
                    catch(IOException e){blocked.add(next.uuid);problem=reason(e);continue;}
                    NoteSyncDb.Outbox ready=local.outbox();
                    if(ready!=null)publish(ready);
                }
            }catch(NoteSyncTransport.Quota e){full=true;problem=e.getMessage();}
            for(byte[] frame;(frame=local.incoming(blocked))!=null;){
                net.checkActive();
                String uuid=key(frame);
                try{
                    if(!receive(frame))blocked.add(uuid);
                }catch(NoteSyncTransport.LinkFailure|InterruptedIOException e){throw e;}
                catch(IOException e){blocked.add(uuid);if(!full)problem=reason(e);}
            }
            if(problem!=null)return problem;
            return blocked.isEmpty()?"Все изменения переданы":"Ожидает сохранения открытой или изменённой заметки";
        }
        private static String reason(IOException issue){
            String reason=issue.getMessage();
            return reason==null?"Не удалось передать одну из заметок":reason;
        }
        private void prepare(NoteSyncDb.Pending next)throws IOException{
            Store.Note note=next.local==0?null:local.store.get(next.local);
            boolean deleted=note==null;
            List<Store.Attachment> files=deleted?Collections.emptyList():local.store.files(next.local);
            if(deleted&&next.seq==0||!deleted&&next.seq==0&&note.title.trim().isEmpty()&&note.body.trim().isEmpty()&&files.isEmpty()&&!note.pinned&&!note.secure){
                local.skip(next);return;
            }
            byte[] metadata=deleted?new byte[0]:snapshot(note,files);
            byte[] ref=deleted?new byte[0]:net.upload(new ByteArrayInputStream(metadata));
            byte[] rev=SpaceCode.random(16), uuid=NoteSyncTransport.binary(next.uuid), parent=NoteSyncTransport.binary(next.parent);
            byte[] flag=new byte[]{(byte)(deleted?1:0)};
            byte[] body=net.seal(true,"notes-sync-revision-v1",rev,NoteSyncTransport.message(flag[0],uuid,parent,ref));
            net.checkActive();
            local.queue(next,SpaceCode.hex(rev),deleted,NoteSyncTransport.message('P',rev,uuid,parent,flag,body));
        }
        private byte[] snapshot(Store.Note note,List<Store.Attachment> files)throws IOException{
            long metadataSize=7+stringBytes(note.title)+stringBytes(note.body)+stringBytes(note.mono);
            for(Store.Attachment a:files){
                metadataSize+=40+stringBytes(a.name)+stringBytes(a.mime);
                if(a.size<0||a.size>MAX_ATTACHMENT)throw new IOException("Есть вложение больше 2 ГиБ. Остальные заметки синхронизируются.");
            }
            if(metadataSize>MAX_METADATA||files.size()>10000)
                throw new IOException("Слишком большой объём текста или вложений в одной заметке");
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            DataOutputStream out=new DataOutputStream(bytes);
            out.writeByte(note.kind);out.writeBoolean(note.pinned);out.writeBoolean(note.secure);
            string(out,note.title);string(out,note.body);string(out,note.mono);
            out.writeInt(files.size());
            for(Store.Attachment a:files){
                net.checkActive();
                byte[] ref=local.blob(a.id);
                if(ref==null||!net.available(ref)){
                    File source=local.store.file(a.id);
                    if(!source.isFile()||source.length()!=a.size)throw new IOException("Недоступно вложение заметки");
                    try(InputStream in=new FileInputStream(source)){ref=net.upload(in);}
                    local.blob(a.id,ref);
                }
                string(out,a.name);string(out,a.mime);out.writeLong(a.size);out.write(ref);
            }
            return bytes.toByteArray();
        }
        private void publish(NoteSyncDb.Outbox outbox)throws IOException{
  if(outbox.deleted)throw new IOException("Сетевое удаление заметок отключено");
            byte[] reply=net.request(outbox.frame);
            net.checkActive();
            if(reply.length==1&&reply[0]=='N'&&outbox.deleted){local.acknowledge(outbox,null,0);return;}
            if(reply.length!=25||reply[0]!='Y')throw new IOException("Ретранслятор не сохранил изменение");
            long seq=ByteBuffer.wrap(reply,1,8).getLong();
            String key=SpaceCode.hex(Arrays.copyOfRange(reply,9,25));
            if(seq<1||!key.equals(outbox.uuid)&&!key.equals(outbox.rev))throw new IOException("Недопустимый ответ ретранслятора");
            local.acknowledge(outbox,key,seq);
        }
        private boolean receive(byte[] frame)throws IOException{
            if(frame.length<42+61||frame[0]!='Y')throw corruption();
            long seq=ByteBuffer.wrap(frame,1,8).getLong();
            byte[] rev=Arrays.copyOfRange(frame,9,25);
            String hexRev=SpaceCode.hex(rev), uuid=key(frame);
            int deleted=frame[41];
            byte[] body=net.seal(false,"notes-sync-revision-v1",rev,Arrays.copyOfRange(frame,42,frame.length));
            if(deleted<0||deleted>1||body.length!=(deleted==1?33:65)||body[0]!=deleted)throw corruption();
            String source=SpaceCode.hex(Arrays.copyOfRange(body,1,17));
            if(!uuid.equals(source)&&!uuid.equals(hexRev))throw corruption();
            NoteSyncDb.Pending ours=local.find(uuid);
            if(ours!=null&&ours.seq>=seq){local.complete(seq);return true;}
            synchronized(EDITORS){
                if(ours!=null&&EDITORS.containsValue(ours.local))return false;
            }
            if(local.dirty(ours))return false;
            ArrayList<File> created=new ArrayList<>();
            boolean applied=false;
            try{
                NoteSyncDb.Snapshot remote=deleted==1?null:download(ours,Arrays.copyOfRange(body,33,65),created);
                net.checkActive();
                applied=local.apply(ours,uuid,hexRev,seq,remote,!uuid.equals(source));
                if(applied)signal();
                return applied;
            }finally{
                if(!applied)for(File f:created)f.delete();
            }
        }
        NoteSyncDb.Snapshot recoverOrdinary(byte[] ref,List<File> created)throws IOException{
            return download(null,ref,created,true);
        }
        private NoteSyncDb.Snapshot download(NoteSyncDb.Pending ours,byte[] ref,List<File> created)throws IOException{
            return download(ours,ref,created,false);
        }
        private NoteSyncDb.Snapshot download(NoteSyncDb.Pending ours,byte[] ref,List<File> created,boolean ordinaryOnly)throws IOException{
            ByteArrayOutputStream payload=new ByteArrayOutputStream();
            net.download(ref,payload,MAX_METADATA);
            DataInputStream in=new DataInputStream(new ByteArrayInputStream(payload.toByteArray()));
            int kind=in.readUnsignedByte();boolean pinned=in.readBoolean(),secure=in.readBoolean();
            if(kind>1)throw corruption();
            if(ordinaryOnly&&secure)throw new NotesRecoveryEngine.Locked();
            String title=string(in), body=string(in), mono=string(in);
            int count=in.readInt();
            if(count<0||count>10000)throw corruption();
            Store.Note previousNote=ours==null||ours.local==0?null:local.store.get(ours.local);
            // A pre-existing share URI must not continue to resolve to a newly protected note.
            List<Store.Attachment> previous=previousNote==null||secure&&!previousNote.secure
                ?new ArrayList<>():local.store.files(ours.local);
            ArrayList<NoteSyncDb.AttachmentData> files=new ArrayList<>();
            for(int i=0;i<count;i++){
                net.checkActive();
                String name=string(in),mime=string(in);
                long size=in.readLong();byte[] blob=new byte[32];in.readFully(blob);
                if(size<0||size>MAX_ATTACHMENT||name.isEmpty()||name.length()>240||name.matches(".*[\\p{Cntrl}/\\\\].*"))throw corruption();
                String id=null;
                for(Iterator<Store.Attachment> it=previous.iterator();it.hasNext();){
                    Store.Attachment a=it.next();
                    if(a.size!=size)continue;
                    File saved=local.store.file(a.id);
                    // The cached reference describes the original upload, not the current file.
                    if(saved.isFile()&&saved.length()==size&&Arrays.equals(blob,local.blob(a.id))){
                        id=a.id;it.remove();break;
                    }
                }
                if(id==null){
                    id=SpaceCode.id();File target=local.store.file(id);
                    if(!target.createNewFile())throw new IOException("Не удалось создать файл");
                    created.add(target);
                    try(FileOutputStream out=new FileOutputStream(target)){
                        net.download(blob,out,size);out.getFD().sync();
                    }
                    if(target.length()!=size)throw corruption();
                }
                files.add(new NoteSyncDb.AttachmentData(id,name,mime,size,blob));
            }
            if(in.available()!=0)throw corruption();
            return new NoteSyncDb.Snapshot(title,body,mono,kind,pinned,secure,files);
        }
        private static void string(DataOutputStream out,String value)throws IOException{
            byte[] bytes=value.getBytes(StandardCharsets.UTF_8);out.writeInt(bytes.length);out.write(bytes);
        }
        private static long stringBytes(String value){return 4L+value.getBytes(StandardCharsets.UTF_8).length;}
        private static String key(byte[] frame){return SpaceCode.hex(Arrays.copyOfRange(frame,25,41));}
        private static String string(DataInputStream in)throws IOException{
            int count=in.readInt();
            if(count<0||count>in.available())throw corruption();
            byte[] bytes=new byte[count];in.readFully(bytes);
            return new String(bytes,StandardCharsets.UTF_8);
        }
        private static IOException corruption(){return new IOException("Повреждены данные синхронизации");}
    }
}
