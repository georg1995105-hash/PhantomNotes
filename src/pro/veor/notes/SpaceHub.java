package pro.veor.notes;

import android.content.*;
import android.net.Uri;
import android.os.*;
import android.util.AtomicFile;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.zip.*;

final class SpaceHub {
    private static SpaceHub instance;
    static synchronized SpaceHub get(Context c){
        if(instance==null)instance=new SpaceHub(c.getApplicationContext());
        return instance;
    }
    final Context app;
    final SharedPreferences prefs;
    private final String self;
    private final SpaceTrash trash;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final Set<Runnable> listeners=new CopyOnWriteArraySet<>();
    private final ExecutorService scans=Executors.newSingleThreadExecutor();
    private final ExecutorService storage=Executors.newSingleThreadExecutor();
    private final ThreadPoolExecutor senders=new ThreadPoolExecutor(4,4,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(128));
    private final Set<SpaceWire.Link> routes=ConcurrentHashMap.newKeySet();
    private final Map<SpaceWire.Link,SpaceCatalog.Transfer> transfers=new ConcurrentHashMap<>();
    private final Map<String,SpaceCatalog> peers=new ConcurrentHashMap<>();
    private final Map<Long,Request> actions=new ConcurrentHashMap<>();
    private final ThreadPoolExecutor changes=new ThreadPoolExecutor(1,1,20,TimeUnit.SECONDS,new ArrayBlockingQueue<>(20));
    private final Map<Long,Request> waiting=new ConcurrentHashMap<>();
    private final AtomicLong ids=new AtomicLong();
    private final AtomicInteger generation=new AtomicInteger();
    private final AtomicBoolean scanning=new AtomicBoolean(),dirty=new AtomicBoolean();
    private final Object scanFinished=new Object();
    private volatile long lastScanNanos;
    private volatile SpaceCatalog local,shared,browsing;
    private volatile boolean ready,browseVisible;
    private volatile SpaceWire wire;
    private volatile String problem="",browseProblem="";
    volatile boolean backgroundFailed;
    // The local cache is deliberately NOT a published source. Only an authenticated
    // participant seeing a live original may ask its owner to change or delete it.
    private volatile SpaceOffline copies,restoring;
    final SpaceCloudCatalog cloud=new SpaceCloudCatalog();
    private final SpacePeerNames peerNames;
    private volatile int session;
    private final Set<SpaceWire.Link> extended=ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor checks=new ThreadPoolExecutor(1,1,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4));
    private final ExecutorService mirroring=Executors.newSingleThreadExecutor();
    private final AtomicBoolean mirrorBusy=new AtomicBoolean(),mirrorPending=new AtomicBoolean();
    private volatile String copyIssue="";

    private SpaceOffline privateCopies(String group){
        String generation=prefs.getString("copy-generation","");
        if(generation.isEmpty()){
            generation=SpaceCode.id();
            prefs.edit().putString("copy-generation",generation).apply();
        }
        File dir=new File(app.getNoBackupFilesDir(),"space-copies-v1-"+generation);
        SpaceOffline result=new SpaceOffline(dir,group+":"+generation);
        applyQuota(result);
        result.quarantine(prefs.getStringSet("blocked-copies",Collections.emptySet()),values->{
            if(result==copies)prefs.edit().putStringSet("blocked-copies",values).commit();
        });
        return result;
    }
    private void restoreCopies(){
        SpaceOffline vault=copies;
        if(vault==null)return;
        Map<String,List<SpaceFile>> fallback=new LinkedHashMap<>();
        for(SpaceFile f:vault.load())fallback.computeIfAbsent(f.device,k->new ArrayList<>()).add(f);
        // Keep voluntarily saved files discoverable if Android evicts its ordinary metadata
        // cache. A partial catalogue has no version and always requests a fresh snapshot.
        synchronized(this){
            if(copies!=vault)return;
            for(Map.Entry<String,List<SpaceFile>> p:fallback.entrySet()){
                SpaceCatalog known=peers.get(p.getKey());
                if(known==null||known.version.isEmpty())peers.put(p.getKey(),
                        new SpaceCatalog(p.getKey(),known==null?"":known.name,"",p.getValue()));
            }
        }
        for(SpaceCatalog peer:peers.values())if(!peer.version.isEmpty())vault.reconcile(peer);
    }
    int session(){return session;}
    boolean current(SpaceFile f){
        if(f.cloud!=null)return enabled()&&!hidden(f)&&cloud.current(f);
        SpaceCatalog cat=f.local?localSource(f):peers.get(f.device);
        if(cat==null||!cat.device.equals(f.device)||!cat.contains(f))return false;
        SpaceFile now=cat.index.get(f.id);
        return !hidden(now)&&(!f.local||!SpaceAuto.isFile(f.uri)||SpaceAuto.accessible(this,f));
    }
    private SpaceCatalog visibleLocal(){
        SpaceCatalog extra=browsing;
        return extra!=null&&!automatic()&&SpaceAuto.allowed(app)?extra:local;
    }
    private SpaceCatalog localSource(SpaceFile f){
        return SpaceAuto.isFile(f.uri)?visibleLocal():local;
    }
    SpaceFile localVersion(SpaceFile f){
        SpaceCatalog cat=localSource(f);
        return self.equals(f.device)&&cat.contains(f)?cat.index.get(f.id):null;
    }
    List<Uri> visibleTrees(){
        return SpaceAuto.allowed(app)?Collections.singletonList(SpaceAuto.ROOT):trees();
    }
    void localCatalogueVisible(boolean visible){browseVisible=visible;}
    private boolean lanCurrent(SpaceFile f){return enabled()&&local.contains(f)&&current(f);}
    boolean cached(SpaceFile f){
        SpaceOffline vault=copies;
        return vault!=null&&vault.has(f)&&current(f);
    }
    private boolean synchronizing(SpaceFile f){
        SpaceWire.Link link=best(f.device);
        SpaceCatalog known=peers.get(f.device);
        return link!=null&&known!=null&&!known.version.equals(link.version);
    }
    boolean available(SpaceFile f){
        return current(f)&&(f.cloud!=null?f.cloud.online():f.local||cached(f)||online(f.device)&&!synchronizing(f));
    }
    boolean saving(SpaceFile f){
        SpaceOffline vault=copies;
        return vault!=null&&vault.syncing(f);
    }
    String availability(SpaceFile f){
        if(f.cloud!=null){
            if(!current(f))return "Нет доступа";
            String archived=original(f.device,f.id)==null?"В облаке":"Архивная версия";
            return f.cloud.online()?archived:archived+" · нужен интернет";
        }
        if(f.local)return available(f)?"На устройстве":"Нет доступа";
        if(cached(f))return "Доступно без сети";
        if(saving(f))return "Сохранение…";
        if(restoring!=null||synchronizing(f))return "Обновление…";
        return available(f)?"Только по сети":"Нет копии";
    }
    List<SpaceFile> offlineFiles(){
        SpaceOffline vault=copies;
        if(vault==null)return Collections.emptyList();
        List<SpaceFile> saved=new ArrayList<>();
        for(SpaceFile f:vault.saved())if(cached(f))saved.add(f.available(online(f.device)));
        return vault==copies?saved:Collections.emptyList();
    }
    void offlineCount(java.util.function.IntConsumer callback){
        int group=session;
        storage.execute(()->{
            int count=offlineFiles().size();
            ui.post(()->callback.accept(group==session?count:-1));
        });
    }
    private byte[] sourceHash(SpaceFile f,java.util.function.BooleanSupplier valid)throws IOException{
        if(!f.local||f.size<0)throw new IOException("Неизвестный размер файла");
        try{
            java.security.MessageDigest md=java.security.MessageDigest.getInstance("SHA-256");
            if(SpaceAuto.isFile(f.uri))return SpaceAuto.hash(app,f,md,()->valid.getAsBoolean()&&current(f));
            for(long offset=0;offset<f.size;){
                if(!valid.getAsBoolean()||!current(f))throw new IOException("Доступ изменился");
                SpaceLocal.checkInterrupted();
                int need=(int)Math.min(SpaceFile.BLOCK,f.size-offset);
                byte[] b=SpaceFiles.read(app,f,offset,need);
                if(b.length!=need)throw new EOFException();
                md.update(b);offset+=b.length;
            }
            if(!valid.getAsBoolean()||!current(f))throw new IOException("Доступ изменился");
            return md.digest();
        }catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    byte[] expectedHash(SpaceFile f)throws IOException{
        if(f.cloud!=null){
            if(!available(f))throw new IOException("Облако недоступно");
            return f.cloud.expectedHash();
        }
        if(f.local)return sourceHash(f,()->true);
        SpaceOffline vault=copies;
        if(vault==null||!current(f))throw new IOException("Нет сохранённого файла");
        return vault.expectedHash(f);
    }
    // A user-requested export reads only a complete private copy. Unlike playback,
    // a missing/broken block must never fall back to the network.
    void writeCached(SpaceFile f,int group,OutputStream out)throws IOException{
        SpaceOffline vault=copies;
        if(group!=session||vault==null||f.local||f.cloud!=null||f.size<0||!cached(f))throw new IOException();
        byte[] expected=vault.expectedHash(f);
        try{
            java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
            for(long offset=0;offset<f.size;){
                SpaceLocal.checkInterrupted();
                if(group!=session||vault!=copies||!current(f))throw new IOException();
                int need=(int)Math.min(SpaceFile.BLOCK,f.size-offset);
                byte[] block=vault.read(f,offset,need);
                try{
                    if(block.length!=need)throw new EOFException();
                    digest.update(block);out.write(block);offset+=need;
                }finally{Arrays.fill(block,(byte)0);}
            }
            if(group!=session||vault!=copies||!cached(f)||!java.security.MessageDigest.isEqual(expected,digest.digest()))
                throw new IOException("Копия не подтверждена");
        }catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}
        finally{Arrays.fill(expected,(byte)0);}
    }
    private SpaceOffline.Source remote(SpaceFile f,SpaceOffline vault,boolean auto){
        return new SpaceOffline.Source(){
            public boolean valid(){
                SpaceWire.Link link=best(f.device);
                return vault==copies&&current(f)&&link!=null&&!synchronizing(f)&&extended.contains(link)&&enabled()
                        &&(!auto||autoCopies()&&link.direct());
            }
            public byte[] digest()throws IOException{
                SpaceWire.Link link=best(f.device);
                if(link==null||!extended.contains(link))throw new IOException("Обновите «Заметки» на источнике");
                if(!valid()||auto&&!link.direct())throw new IOException("Нет связи с источником");
                return extra(link,f,0);
            }
            public byte[] block(long offset,int count)throws IOException{
                return request(f,offset,count,auto);
            }
        };
    }
    SpaceFile prepare(SpaceFile f)throws IOException{return prepare(f,false);}
    private SpaceFile prepare(SpaceFile f,boolean auto)throws IOException{
        if(f.cloud!=null){
            if(auto||!available(f))throw new IOException("Облако недоступно");
            // Caller (e.g. approved APK install) stages only its one file and verifies SHA.
            return f;
        }
        if(!current(f))throw new IOException("Файл изменился или доступ отозван");
        if(f.local||cached(f))return f;
        SpaceOffline vault=copies;
        if(vault==null||!online(f.device))throw new IOException("Источник не в сети");
        if(vault==restoring)throw new IOException("Проверяем сохранённые копии");
        SpaceWire.Link source=best(f.device);
        if(source==null||!extended.contains(source))throw new IOException("Обновите «Заметки» на источнике");
        vault.save(f,remote(f,vault,auto),auto?this::copySignal:this::signal);
        if(vault!=copies||!current(f)||!vault.has(f))throw new IOException("Файл изменился");
        return f;
    }
    void discard(SpaceFile f)throws IOException{
        SpaceOffline vault=copies;
        if(vault==null||!cached(f))throw new IOException("Нет сохранённого файла");
        vault.discard(f,remote(f,vault,false));
        synchronized(this){
            if(vault==copies){
                Set<String> ignored=new HashSet<>(prefs.getStringSet("skip-copies",Collections.emptySet()));
                ignored.add(copyId(f));prefs.edit().putStringSet("skip-copies",ignored).apply();
            }
        }
        signal();
    }
    private static String copyId(SpaceFile f){return f.device+":"+f.id+":"+f.date+":"+f.size;}
    int copyMiB(){
        int value=prefs.getInt("copy-limit",512);
        return value==2048||value==8192?value:512;
    }
    private int fullLimit(){
        int mib=prefs.getInt("copy-all-limit",0);
        return mib>0&&mib<=SpaceOffline.MAX_MIB?mib:0;
    }
    boolean allCopies(){return autoCopies()&&fullLimit()>0;}
    private long copyLimit(){return (allCopies()?fullLimit():copyMiB())*SpaceOffline.MIB;}
    private void applyQuota(SpaceOffline vault){
        int limit=fullLimit();
        if(autoCopies()&&limit>0)vault.fullQuota(limit);else vault.quota(copyMiB()*SpaceOffline.MIB);
    }
    synchronized void copyLimit(int mib){
        if(mib!=512&&mib!=2048&&mib!=8192)throw new IllegalArgumentException();
        prefs.edit().putInt("copy-limit",mib).apply();
        if(copies!=null&&!allCopies())applyQuota(copies);
        copyIssue="";signal();scheduleCopies();
    }
    boolean autoCopies(){return prefs.getBoolean("copy-here",false);}
    synchronized void autoCopies(boolean yes){
        prefs.edit().putBoolean("copy-here",yes&&enabled()).remove("copy-all-limit").apply();
        if(copies!=null)applyQuota(copies);
        copyIssue="";signal();scheduleCopies();
    }
    // Consent and the confirmed ceiling belong to this receiver and this group only.
    synchronized void allCopies(int limitMiB){
        if(!enabled()||copies==null||limitMiB<=0||limitMiB>SpaceOffline.MAX_MIB)return;
        prefs.edit().putBoolean("copy-here",true).putInt("copy-all-limit",limitMiB).apply();
        applyQuota(copies);copyIssue="";signal();scheduleCopies();
    }
    private long lastCopySignal;
    private void copySignal(){
        long now=System.nanoTime();
        if(now-lastCopySignal<TimeUnit.MILLISECONDS.toNanos(900))return;
        lastCopySignal=now;
        signal();
    }
    // One file per source each round. Each catalogue entry is visited at most
    // once per pass: a bad or partial file cannot trigger an endless retry.
    private String mirrorAll(SpaceOffline vault){
        List<SpaceCatalog> sources=new ArrayList<>(peers.values());
        Set<String> skip=prefs.getStringSet("skip-copies",Collections.emptySet());
        int[] next=new int[sources.size()];
        boolean problem=false,waiting=false,unsupported=false,legacy=false;
        String capacity="";
        for(boolean pending=true;pending;){
            pending=false;
            for(int i=0;i<sources.size();i++){
                if(copies!=vault||!enabled()||!allCopies())return "";
                SpaceCatalog c=sources.get(i);
                if(next[i]>=c.items.size())continue;
                SpaceWire.Link link=best(c.device);
                if(link==null||!link.direct()||c!=peers.get(c.device)||!c.version.equals(link.version)){
                    waiting=true;next[i]=c.items.size();continue;
                }
                if(!extended.contains(link)){legacy=true;next[i]=c.items.size();continue;}
                while(next[i]<c.items.size()){
                    SpaceFile f=c.items.get(next[i]++);
                    if(hidden(f)||vault.has(f)||!skip.isEmpty()&&skip.contains(copyId(f)))continue;
                    if(f.size<0||f.size>SpaceOffline.MAXIMUM){unsupported=true;continue;}
                    if(!enabled()||!allCopies()||vault!=copies)return "";
                    try{prepare(f,true);}
                    catch(IOException e){
                        String detail=e.getMessage();
                        if("Мало места на устройстве".equals(detail))
                            capacity="Не всё поместилось. Освободите место для остальных копий.";
                        else if("Нет места в кэше".equals(detail)||"Копия не помещается".equals(detail)
                                ||"Увеличьте лимит копий в «Моих устройствах»".equals(detail))
                            capacity="Не всё поместилось. Нажмите здесь, чтобы проверить лимит.";
                        else if(!online(f.device))waiting=true;
                        else problem=true;
                        // Keep going: a later, smaller item may still fit safely.
                    }
                    pending|=next[i]<c.items.size();
                    break;
                }
            }
        }
        if(!capacity.isEmpty())return capacity;
        if(legacy)return "Для автокопий обновите «Заметки» на источнике.";
        if(problem)return "Не все файлы сохранены. Повторим при следующей проверке.";
        if(unsupported)return "Есть файлы без размера или больше 64 ГиБ.";
        return waiting?"Ожидаем прямого подключения к другим устройствам.":"";
    }
    // Consent is per receiver. Never run an automatic transfer through the internet relay.
    // Only the pre-existing recent mode limits each pass to the 12 newest entries.
    void scheduleCopies(){
        SpaceOffline vault=copies;
        if(vault==null||vault==restoring||!enabled()||!autoCopies())return;
        mirrorPending.set(true);
        if(!mirrorBusy.compareAndSet(false,true))return;
        mirroring.execute(()->{
            try{
                mirrorPending.set(false);
                if(vault!=copies)return;
                if(allCopies()){
                    String issue=mirrorAll(vault);
                    if(vault==copies&&allCopies())copyIssue=issue;
                    return;
                }
                // Rank the same bounded recent set on every pass, even after some
                // entries have been saved. Excluding them here downloads successively
                // older waves despite "Только недавние файлы" being selected.
                final int maxRecent=12;
                Comparator<SpaceFile> newest=Comparator.comparingLong((SpaceFile f)->f.date).reversed()
                        .thenComparing(f->f.device).thenComparing(f->f.id);
                PriorityQueue<SpaceFile> recent=new PriorityQueue<>(maxRecent+1,newest.reversed());
                Set<String> skip=prefs.getStringSet("skip-copies",Collections.emptySet());
                boolean legacy=false;
                for(SpaceCatalog c:peers.values()){
                    SpaceWire.Link link=best(c.device);
                    if(link==null||!link.direct()||!c.version.equals(link.version))continue;
                    if(!extended.contains(link)){legacy=true;continue;}
                    long limit=copyLimit();
                    for(SpaceFile f:c.items)if(!hidden(f)&&f.size>=0&&f.size<=limit
                            &&!skip.contains(copyId(f))
                            &&(recent.size()<maxRecent||newest.compare(f,recent.peek())<0)){
                        recent.add(f);
                        if(recent.size()>maxRecent)recent.poll();
                    }
                }
                List<SpaceFile> todo=new ArrayList<>(recent);
                todo.sort(newest);
                String issue=legacy?"Для автокопий обновите «Заметки» на источнике.":"";
                for(SpaceFile f:todo){
                    if(!enabled()||!autoCopies()||allCopies()||vault!=copies)return;
                    if(vault.has(f))continue;
                    SpaceWire.Link link=best(f.device);
                    if(link==null||!link.direct())continue;
                    try{prepare(f,true);}
                    catch(IOException e){
                        String detail=e.getMessage();
                        if("Нет места в кэше".equals(detail)||"Мало места на устройстве".equals(detail)){
                            issue=detail+" · Новые автокопии приостановлены.";break;
                        }
                        issue="Некоторые файлы не сохранены. Повторим при следующей проверке.";
                    }
                }
                if(vault==copies&&!allCopies())copyIssue=issue;
            }finally{
                mirrorBusy.set(false);signal();
                if(mirrorPending.get())scheduleCopies();
            }
        });
    }
    static final class CopyPlan {
        int total,ready,excluded,unknown,oversized,limitMiB;
        long local,other,used,free,remaining;
        boolean incomplete;
        String description(){
            return "В общем списке других устройств: "+total+" · "+volume(other)+(incomplete?" (неполные данные)":"")
                +"\nБез сети здесь: "+ready+" из "+total+(excluded>0?" · исключено: "+excluded:"")
                +(unknown==0?"":"\nБез размера: "+unknown)+(oversized==0?"":"\nБольше 64 ГиБ: "+oversized)
                +"\nДля новых копий: до "+volume(remaining)+" · свободно: "+volume(free);
        }
    }
    // This is a snapshot, not an assertion that all original libraries are known.
    // The writer rechecks physical free space before every file and every block.
    private CopyPlan plan(){
        CopyPlan plan=new CopyPlan();
        SpaceOffline vault=copies;
        Set<String> skip=prefs.getStringSet("skip-copies",Collections.emptySet());
        for(SpaceFile f:visibleLocal().items)if(!hidden(f)){
            if(f.size<0||Long.MAX_VALUE-plan.local<f.size)plan.incomplete=true;else plan.local+=f.size;
        }
        for(SpaceCatalog peer:peers.values()){
            if(peer.version.isEmpty()||peer.items.size()>=50000)plan.incomplete=true;
            for(SpaceFile f:peer.items)if(!hidden(f)){
                plan.total++;
                boolean saved=vault!=null&&vault.has(f);
                boolean excluded=!saved&&!skip.isEmpty()&&skip.contains(copyId(f));
                if(saved)plan.ready++;
                if(excluded)plan.excluded++;
                if(f.size<0){plan.unknown++;plan.incomplete=true;continue;}
                if(Long.MAX_VALUE-plan.other<f.size)plan.incomplete=true;else plan.other+=f.size;
                if(f.size>SpaceOffline.MAXIMUM){plan.oversized++;continue;}
                if(!saved&&!excluded)plan.remaining+=SpaceOffline.estimate(f);
            }
        }
        plan.used=vault==null?0:vault.usage();
        plan.free=app.getNoBackupFilesDir().getUsableSpace();
        if(plan.free>SpaceOffline.FULL_RESERVE){
            long limit=Math.min(SpaceOffline.MAX_MIB*SpaceOffline.MIB,plan.free-SpaceOffline.FULL_RESERVE);
            plan.limitMiB=(int)Math.min(SpaceOffline.MAX_MIB,(plan.used+limit)/SpaceOffline.MIB);
        }
        return plan;
    }
    void copyPlan(java.util.function.Consumer<CopyPlan> consumer){
        storage.execute(()->{
            CopyPlan current=plan();
            ui.post(()->consumer.accept(current));
        });
    }
    void storageSummary(java.util.function.Consumer<String> consumer){
        storage.execute(()->{
            CopyPlan current=plan();
            String summary="На устройстве: "+volume(current.local)+(automatic()&&SpaceAuto.truncated()?" (неполные данные)":"");
            if(copies!=null){
                summary+="\n"+current.description()+"\nЗанято копиями: "+volume(current.used)+" из "+volume(copyLimit());
                if(!copyIssue.isEmpty()&&current.ready+current.excluded<current.total)summary+="\n"+copyIssue;
            }
            String result=summary;
            ui.post(()->consumer.accept(result));
        });
    }
    static String volume(long bytes){
        if(bytes<1024)return bytes+" Б";
        double n=bytes;int unit=0;
        String[] units={"Б","КиБ","МиБ","ГиБ","ТиБ","ПиБ","ЭиБ"};
        while(n>=1024&&unit<units.length-1){n/=1024;unit++;}
        return String.format(Locale.getDefault(),"%.1f %s",n,units[unit]);
    }
    private SpaceHub(Context c){
        app=c;
        prefs=c.getSharedPreferences("space-v1",Context.MODE_PRIVATE);
        peerNames=new SpacePeerNames(c.getSharedPreferences("space-peer-names-v1",Context.MODE_PRIVATE));
        SpaceLocalRelease.prepare(prefs);
        trash=new SpaceTrash(prefs);
        self=prefs.getString("id",SpaceCode.id());
        prefs.edit().putString("id",self).apply();
        local=shared=catalog(Collections.emptyList());ready=trees().isEmpty();
        if(!code().isEmpty()){
            SpaceOffline previous=restoring=copies=privateCopies(code());
            storage.execute(()->{
                try{
                    restore();
                    if(previous==copies)restoreCopies();
                }finally{
                    if(restoring==previous){restoring=null;signal();scheduleCopies();}
                }
            });
        }
        checks.allowCoreThreadTimeOut(true);
        senders.allowCoreThreadTimeOut(true);
    }
    String self(){return self;}
    String name(){return prefs.getString("name",Build.MODEL);}
    String code(){return prefs.getString("code","");}
    boolean enabled(){return SpaceLocalRelease.lanAllowed(prefs);}
    boolean cloudOnly(){return SpaceLocalRelease.CLOUD_AVAILABLE&&prefs.getBoolean("cloud-only",false);}
    synchronized void prepareCloud(boolean writer)throws IOException{
        if(!SpaceLocalRelease.CLOUD_AVAILABLE)throw new IOException("Cloud is disabled");
        if(writer&&!SpaceAuto.allowed(app))throw new IOException("Storage access required");
        if(!code().isEmpty()&&!enabled())throw new IOException("Existing group paused");
        // Do not change a pre-existing group, expose newly discovered files
        // over LAN or require a resident LAN service for cloud-only enrolment.
        String current=code().isEmpty()?SpaceCode.fresh():code();
        if(!prefs.edit().putString("code",current).putBoolean("on",true)
                .putBoolean("before-cloud-auto",cloudOnly()?prefs.getBoolean("before-cloud-auto",false):automatic())
                .putBoolean("cloud-only",true).putBoolean("auto-write",false).commit())throw new IOException();
        disconnect();SpaceService.stop(app);
        if(copies==null)copies=privateCopies(current);
        if(writer)automatic(true);
        scan();
    }
    synchronized void resumeLAN(){
        if(!cloudOnly())return;
        if(!prefs.getBoolean("before-cloud-auto",false)&&automatic())automatic(false);
        prefs.edit().remove("cloud-only").remove("before-cloud-auto").putBoolean("auto-write",false).apply();
        refresh();signal();
    }
    boolean automatic(){return prefs.getBoolean("auto",false);}
    boolean autoWritable(){
        checkAccess();
        return android.os.Build.VERSION.SDK_INT>=30 && automatic() && enabled() && prefs.getBoolean("auto-write",false) && SpaceAuto.allowed(app);
    }
    synchronized void autoWrite(boolean allow){
        prefs.edit().putBoolean("auto-write",allow && android.os.Build.VERSION.SDK_INT>=30 && automatic() && enabled() && SpaceAuto.allowed(app)).apply();
        signal();
    }
    synchronized void automatic(boolean on){
        if(on && !SpaceAuto.allowed(app))return;
        if(on==automatic())return;
        // Never reactivate legacy per-folder deletion grants when changing access modes.
        for(String value:new HashSet<>(prefs.getStringSet("write",Collections.emptySet())))writable(Uri.parse(value),false);
        prefs.edit().putBoolean("auto",on).putBoolean("auto-write",false).apply();
        invalidateSources();
    }
    synchronized void exclude(Set<String> names){
        prefs.edit().putStringSet("auto-hidden",new HashSet<>(names)).apply();
        invalidateSources();
    }
    // A revoked system permission must not revive the remote-delete switch.
    private void checkAccess(){
        if(!automatic()||SpaceAuto.allowed(app))return;
        synchronized(this){
            if(!automatic()||SpaceAuto.allowed(app))return;
            prefs.edit().putBoolean("auto",false).putBoolean("auto-write",false).apply();
            generation.incrementAndGet();
            ready=true;problem="";browsing=null;local=shared=catalog(Collections.emptyList());
            announce();signal();
        }
    }
    private void invalidateSources(){
        generation.incrementAndGet();
        ready=true;problem="";browsing=null;local=shared=catalog(Collections.emptyList());
        announce();signal();refresh();
    }
    List<Uri> trees(){
        if(automatic()&&SpaceAuto.allowed(app))return Collections.singletonList(SpaceAuto.ROOT);
        List<Uri> selected=manualTrees();
        if(selected.isEmpty())return selected;
        Set<Uri> granted=SpaceLocal.readGrants(app.getContentResolver());
        selected.removeIf(tree->!SpaceLibrary.isSource(tree)&&!granted.contains(tree));
        return selected;
    }
    synchronized boolean addManual(Uri tree){
        if(!SpaceLocal.isFolderRoot(tree)||!SpaceLocal.hasReadGrant(app.getContentResolver(),tree))return false;
        Set<String> before=new HashSet<>(prefs.getStringSet("trees",Collections.emptySet())),chosen=new HashSet<>(before);
        boolean priorAuto=automatic(),priorWrite=prefs.getBoolean("auto-write",false);
        String requested=prefs.getString("auto-request",null);
        boolean changed=chosen.add(tree.toString())||priorAuto;
        if(!changed)return true;
        if(!prefs.edit().putStringSet("trees",chosen).putBoolean("auto",false)
                .putBoolean("auto-write",false).remove("auto-request").commit()){
            // Do not leave a failed commit's in-memory selection active.
            prefs.edit().putStringSet("trees",before).putBoolean("auto",priorAuto)
                .putBoolean("auto-write",priorWrite).putString("auto-request",requested).apply();
            return false;
        }
        invalidateSources();return true;
    }
    synchronized boolean removeManual(Uri tree){
        Set<String> before=new HashSet<>(prefs.getStringSet("trees",Collections.emptySet())),chosen=new HashSet<>(before);
        if(!chosen.remove(tree.toString()))return true;
        Set<String> priorWrite=new HashSet<>(prefs.getStringSet("write",Collections.emptySet())),writable=new HashSet<>(priorWrite);
        writable.remove(tree.toString());
        if(!prefs.edit().putStringSet("trees",chosen).putStringSet("write",writable).commit()){
            prefs.edit().putStringSet("trees",before).putStringSet("write",priorWrite).apply();return false;
        }
        if(!SpaceLibrary.isSource(tree))try{
            app.getContentResolver().releasePersistableUriPermission(tree,
                Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        }catch(RuntimeException denied){
            try{app.getContentResolver().releasePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
            catch(RuntimeException ignored){}
        }
        invalidateSources();return true;
    }
    List<Uri> manualTrees(){
        List<Uri> list=new ArrayList<>();
        for(String s:new TreeSet<>(prefs.getStringSet("trees",Collections.emptySet())))list.add(Uri.parse(s));
        return list;
    }
    private SpaceCatalog catalog(List<SpaceFile> list){return new SpaceCatalog(self,name(),SpaceCode.id(),list);}
    boolean writable(Uri tree){
        return "com.android.externalstorage.documents".equals(tree.getAuthority())&&trees().contains(tree)
            &&prefs.getStringSet("write",Collections.emptySet()).contains(tree.toString());
    }
    synchronized void writable(Uri tree,boolean on){
        Set<String> writable=new HashSet<>(prefs.getStringSet("write",Collections.emptySet()));
        if(on&&trees().contains(tree)&&"com.android.externalstorage.documents".equals(tree.getAuthority())){
            writable.add(tree.toString());
        }else{
            writable.remove(tree.toString());
            try{app.getContentResolver().releasePersistableUriPermission(tree,Intent.FLAG_GRANT_WRITE_URI_PERMISSION);}
            catch(RuntimeException ignored){}
        }
        prefs.edit().putStringSet("write",writable).apply();signal();
    }
    synchronized void clearManual(){
        List<Uri> roots=manualTrees();
        if(roots.isEmpty())return;
        prefs.edit().remove("trees").remove("write").apply();
        for(Uri uri:roots)if(!SpaceLibrary.isSource(uri))try{
            app.getContentResolver().releasePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        }catch(RuntimeException ignored){}
        if(!automatic())invalidateSources();
    }
    synchronized void rename(String s){
        prefs.edit().putString("name",s).apply();
        local=catalog(local.items);publish();
    }
    synchronized void change(String text){
        exchangeTicket=SpaceCode.id();
        disconnect();
        if(!text.equals(code())){
            cloud.clear(null);
            session++;
            SpaceOffline previous=copies;copies=restoring=null;
            if(previous!=null){previous.close();mirroring.execute(previous::clear);}
            prefs.edit().remove("copy-generation").remove("copy-here").remove("copy-all-limit").remove("copy-limit").remove("blocked-copies").remove("skip-copies").apply();
            copyIssue="";
            SpaceExportProvider.revokeAll();
            SpaceFiles.dropPreviews();
            if(!text.isEmpty())copies=privateCopies(text);
        }
        prefs.edit().putBoolean("auto-write",false).remove("auto-request").apply();
        for(String value:new HashSet<>(prefs.getStringSet("write",Collections.emptySet())))writable(Uri.parse(value),false);
        prefs.edit().putString("code",text).putBoolean("on",!text.isEmpty()).remove("cloud-only").apply();
        peers.clear();
        storage.execute(()->cache().delete());
        refresh();
    }
    private volatile String exchangeTicket=SpaceCode.id();
    String exchangeTicket(){return exchangeTicket;}
    // 0: stale, 1: persisted off, -1: stopped in-process, disk write failed.
    synchronized int disableExchange(String ticket){
        if(ticket==null||!ticket.equals(exchangeTicket)||!enabled())return 0;
        return exchange(false)?1:-1;
    }
    void pause(boolean pause){exchange(!pause);}
    synchronized boolean exchange(boolean on){
        if(on&&(code().isEmpty()||cloudOnly()))return false;
        if(enabled()!=on)exchangeTicket=SpaceCode.id();
        boolean saved=prefs.edit().putBoolean("on",on).commit();
        // SharedPreferences updates its in-process map even if disk writing
        // fails. In that case do not start exchange or leave sockets open.
        if(!saved&&on)prefs.edit().putBoolean("on",false).apply();
        if(!on||!saved)disconnect();
        refresh();
        return saved;
    }
    synchronized void connect(){
        if(enabled()&&!cloudOnly()&&wire==null){
            wire=new SpaceWire(app,this,new SpaceCode(code()));wire.start();
        }
    }
    synchronized void disconnect(){
        SpaceWire w=wire;wire=null;
        if(w!=null)w.close();
        routes.clear();transfers.clear();extended.clear();
        signal();
    }
    void listen(Runnable callback){listeners.add(callback);}
    void unlisten(Runnable callback){listeners.remove(callback);}
    private final Runnable notifyListeners=()->{for(Runnable r:listeners)r.run();};
    void signal(){ui.removeCallbacks(notifyListeners);ui.postDelayed(notifyListeners,75);}
    void refresh(){
        if(enabled()&&!cloudOnly())SpaceService.ensure(app);
        else SpaceService.stop(app);
        scan();
    }
    void scanVisibleIfDue(long intervalMs){
        if(!scanning.get()&&(lastScanNanos==0||System.nanoTime()-lastScanNanos>=TimeUnit.MILLISECONDS.toNanos(intervalMs)))scan();
    }
    void scan(){
        checkAccess();
        dirty.set(true);
        if(!scanning.compareAndSet(false,true))return;
        scans.execute(()->{
            try{
                do{
                    dirty.set(false);
                    int epoch=generation.get();
                    List<Uri> roots=trees();
                    boolean broadView=browseVisible&&!automatic()&&SpaceAuto.allowed(app);
                    if(automatic()||!SpaceAuto.allowed(app)){browsing=null;browseProblem="";}
                    if(broadView){
                        try{
                            List<SpaceFile> rows=SpaceFiles.scan(app,self,Collections.singletonList(SpaceAuto.ROOT));
                            checkAccess();
                            synchronized(this){
                                if(generation.get()==epoch&&!automatic()&&SpaceAuto.allowed(app)){
                                    if(browsing==null||!browsing.same(rows))browsing=catalog(rows);
                                    browseProblem="";
                                }
                            }
                            signal();
                        }catch(Exception unavailable){
                            // Never replace the previously authorized LAN
                            // catalogue with the local-only observation.
                            if(!SpaceAuto.allowed(app))browsing=null;
                            else browseProblem="Общие файлы пока недоступны. Проверьте разрешение Android.";
                        }
                    }
                    try{
                        List<SpaceFile> list=SpaceFiles.scan(app,self,roots);
                        checkAccess();
                        if(generation.get()!=epoch)continue;
                        problem=(automatic()||broadView)&&SpaceAuto.truncated()?"Каталог заполнен. Можно исключить лишние папки.":"";
                        if(!ready||!local.same(list)){
                            SpaceCatalog fresh=catalog(list);
                            synchronized(this){if(generation.get()!=epoch)continue;local=fresh;ready=true;publish();}
                        }
                        lastScanNanos=System.nanoTime();
                    }catch(Exception e){
                        checkAccess();
                        if(generation.get()!=epoch)continue;
                        String failure=String.valueOf(e.getMessage());
                        if(failure.equals("Too many documents"))
                            problem="Достигнут предел просмотра: 100 000 элементов.";
                        else if(failure.startsWith("Too many"))
                            problem="В список помещается до 50 000 файлов.";
                        else if(failure.equals("Path too long"))
                            problem="Файлы со слишком длинным путём не помещаются в каталог.";
                        else problem="Не удалось прочитать файлы. Проверьте доступ в разделе «Устройства и файлы».";
                    }
                }while(dirty.get());
            }finally{
                scanning.set(false);
                synchronized(scanFinished){scanFinished.notifyAll();}
                signal();if(dirty.get())scan();
            }
        });
    }
    private SpaceWire.Link best(String peer){
        SpaceWire.Link any=null;
        for(SpaceWire.Link l:routes)if(l.active()&&peer.equals(l.peer)){
            if(l.direct())return l;
            any=l;
        }
        return any;
    }
    boolean online(String peer){return self.equals(peer)||best(peer)!=null;}
    String connection(String peer){
        SpaceWire.Link l=best(peer);
        return l==null?"Не в сети":l.direct()?"Напрямую":"Через интернет";
    }
    String status(){
        if(!problem.isEmpty())return problem;
        if(browseVisible&&!browseProblem.isEmpty())return browseProblem;
        if(scanning.get()&&visibleLocal().items.isEmpty()&&!visibleTrees().isEmpty())return "Обновление файлов…";
        if(!transfers.isEmpty())return "Получаем список файлов…";
        if(!code().isEmpty()&&!enabled())return "Обмен отключён";
        if(enabled()&&backgroundFailed)return "Не удалось запустить обмен в фоне.";
        SpaceWire transport=wire;
        if(enabled()&&code().contains("/")&&(transport==null||!transport.connected()))return "Нет связи с ретранслятором · Поиск в локальной сети";
        return "";
    }
    Map<String,String> devices(){
        Map<String,String> result=new LinkedHashMap<>();
        result.put(self,name());
        Map<String,String> confirmed=peerNames.known(code());
        List<SpaceCatalog> snapshot=new ArrayList<>(peers.values());
        int unnamed=0;
        for(SpaceCatalog peer:snapshot)if(peer.name.isEmpty()&&!confirmed.containsKey(peer.device))unnamed++;
        for(SpaceCatalog peer:snapshot){
            String fallback=peer.name.isEmpty()?"Сохранённые копии"+(unnamed>1?" · "+peer.device.substring(0,6):""):peer.name;
            result.put(peer.device,confirmed.getOrDefault(peer.device,fallback));
        }
        for(Map.Entry<String,String> e:cloud.labels().entrySet())result.putIfAbsent(e.getKey(),e.getValue());
        return result;
    }
    boolean binEnabled(){return prefs.getBoolean("bin",true);}
    void bin(boolean on){prefs.edit().putBoolean("bin",on).apply();signal();}
    boolean hasTrash(){
        if(!binEnabled())return false;
        if(shared.hasTrash)return true;
        for(SpaceCatalog p:peers.values())if(p.hasTrash)return true;
        return false;
    }
    String stamp(SpaceFile f){return f.local?trash.stamp(f):f.binStamp;}
    boolean hidden(SpaceFile f){return !stamp(f).isEmpty();}
    synchronized boolean publishCloud(int group,Object scope,List<SpaceFile> rows,Map<String,String> labels,
                                      java.util.function.BooleanSupplier valid){
        if(group!=session||!enabled()||!valid.getAsBoolean())return false;
        cloud.publish(scope,rows,labels);
        signal();return true;
    }
    SpaceFile archivedVersion(SpaceFile active){
        if(active.local||active.cloud!=null||hidden(active))return null;
        SpaceFile archived=cloud.lookup(active.device,active.id);
        return archived!=null&&available(archived)?archived.available(online(active.device)):null;
    }
    byte[] cloudCandidate(String device,String id,long offset,int count)throws IOException{
        SpaceFile direct=original(device,id);
        if(direct==null||!available(direct))throw new IOException("Direct copy unavailable");
        byte[] result=new byte[count];
        try{
            for(int done=0;done<count;){
                SpaceLocal.checkInterrupted();
                int need=Math.min(SpaceFile.BLOCK,count-done);
                SpaceOffline vault=copies;
                byte[] part;
                if(direct.local)part=SpaceFiles.read(app,direct,offset+done,need);
                else if(vault!=null&&cached(direct))part=vault.read(direct,offset+done,need);
                else part=request(direct,offset+done,need,true); // Never bounce the archive's LAN attempt through a relay.
                if(!current(direct)){
                    Arrays.fill(part,(byte)0);throw new IOException("Direct copy changed");
                }
                try{if(part.length!=need)throw new EOFException();System.arraycopy(part,0,result,done,need);}
                finally{Arrays.fill(part,(byte)0);}
                done+=need;
            }
            return result;
        }catch(IOException|RuntimeException failure){Arrays.fill(result,(byte)0);throw failure;}
    }
    List<SpaceFile> files(){return collect(false);}
    // Cloud upload sources are a measured local census, never peers, private
    // app attachments, temp files, downloaded cache or a partial media result.
    static final class Census {
        final SpaceCatalog catalog;
        final Object bin;
        final int generation;
        final List<SpaceFile> files;
        Census(SpaceCatalog catalog,Object bin,int generation,List<SpaceFile> files){
            this.catalog=catalog;this.bin=bin;this.generation=generation;
            this.files=Collections.unmodifiableList(files);
        }
    }
    boolean cloudCensusCurrent(Census approved){
        return local==approved.catalog&&generation.get()==approved.generation&&trash.generation()==approved.bin
            &&enabled()&&automatic()&&SpaceAuto.allowed(app)&&ready&&problem.isEmpty()&&SpaceAuto.cloudCensusComplete()&&!scanning.get()&&!dirty.get();
    }
    // Called on the admitted writer's worker, never by a reader. A process
    // started by JobScheduler may have no LAN service or in-memory catalogue.
    // Reuse a running/recent scan; scan() alone does not start SpaceService.
    // A null result means the scan needs more time, not an upload failure.
    Census writerCensus(java.util.function.BooleanSupplier admitted,long waitNanos)throws IOException{
        long start=System.nanoTime();
        int group=session,epoch=generation.get();
        SpaceLocal.checkInterrupted();
        if(!admitted.getAsBoolean())throw new InterruptedIOException();
        if(!enabled()||!automatic()||!SpaceAuto.allowed(app))throw new IOException("Нет доступа к общим файлам");
        if(waitNanos<=0)return null;
        if(!scanning.get()&&(!ready||!problem.isEmpty()||!SpaceAuto.cloudCensusComplete()
                ||lastScanNanos==0||start-lastScanNanos>=TimeUnit.SECONDS.toNanos(90)))scan();
        while(true){
            SpaceLocal.checkInterrupted();
            if(!admitted.getAsBoolean()||session!=group||generation.get()!=epoch)throw new InterruptedIOException();
            long left=waitNanos-(System.nanoTime()-start);
            if(left<=0)return null;
            synchronized(scanFinished){
                if(!scanning.get()&&!dirty.get())break;
                try{TimeUnit.NANOSECONDS.timedWait(scanFinished,Math.min(left,TimeUnit.MILLISECONDS.toNanos(250)));}
                catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new InterruptedIOException();}
            }
        }
        try{
            Census result=cloudCensus();
            if(session!=group||result.generation!=epoch||!admitted.getAsBoolean())throw new InterruptedIOException();
            return result;
        }catch(IOException changed){
            if(!(changed instanceof InterruptedIOException)&&(scanning.get()||dirty.get()))return null;
            throw changed;
        }
    }
    Census cloudCensus()throws IOException {
        checkAccess();
        if(!enabled()||!automatic()||!SpaceAuto.allowed(app)||!ready||!problem.isEmpty()
              ||!SpaceAuto.cloudCensusComplete()||scanning.get())
            throw new IOException("Локальный каталог не готов или неполный");
        SpaceCatalog exact=local;int epoch=generation.get();Object bin=trash.generation();
        List<SpaceFile> visible=new ArrayList<>(exact.items.size());
        for(SpaceFile file:exact.items)if(file.local&&SpaceAuto.isFile(file.uri)&&!hidden(file)){
            if(file.size<0)throw new IOException("Файл без размера");
            visible.add(file);
        }
        Census approved=new Census(exact,bin,epoch,visible);
        if(!cloudCensusCurrent(approved))throw new IOException("Локальный каталог изменился");
        return approved;
    }
    List<SpaceFile> cloudOriginals()throws IOException{return cloudCensus().files;}
    List<SpaceFile> trashFiles(){return collect(true);}
    private List<SpaceFile> collect(boolean removed){
        checkAccess();
        List<SpaceFile> all=new ArrayList<>();
        SpaceCatalog visible=visibleLocal();
        for(SpaceFile f:visible.items)if(hidden(f)==removed)all.add(f.stamped(stamp(f)));

        if(removed){
            for(SpaceCatalog peer:peers.values()){
                boolean live=online(peer.device);
                for(SpaceFile file:peer.items)if(hidden(file))all.add(file.available(live));
            }
            return all;
        }
        for(SpaceCatalog peer:peers.values()){
            boolean live=online(peer.device);
            for(SpaceFile f:peer.items)if(!hidden(f)){
                SpaceFile replica=cloud.lookup(f.device,f.id);
                if(replica==null||!cloudChoice(replica,f))all.add(f.available(live));
            }
        }
        for(SpaceFile replica:cloud.rows())if(cloudChoice(replica,original(replica.device,replica.id)))all.add(replica.available(online(replica.device)));
        return all;
    }
    private SpaceFile original(String device,String id){
        if(self.equals(device)){
            SpaceFile visible=visibleLocal().index.get(id);
            return visible==null?local.index.get(id):visible;
        }
        SpaceCatalog cat=peers.get(device);
        return cat==null?null:cat.index.get(id);
    }
    // Archive and source revisions are distinct even if all metadata matches.
    // Prefer a live original or existing explicit offline copy, otherwise show
    // the authenticated archive as its own version. No version inference.
    private boolean cloudChoice(SpaceFile replica,SpaceFile direct){
        return enabled()&&replica.cloud.current()&&!hidden(replica)&&(direct==null||
                !direct.local&&!hidden(direct)&&!online(direct.device)&&!cached(direct));
    }
    SpaceFile lookup(String device,String id){
        SpaceFile f=original(device,id),replica=cloud.lookup(device,id);
        if(replica!=null&&cloudChoice(replica,f))return replica.available(online(device));
        return f==null?null:f.available(online(device));
    }
    void forgetDeleted(String id){trash.changeId(id,null);}
    void mark(SpaceFile f,boolean inTrash){
        if(!f.local||!self.equals(f.device))throw new IllegalArgumentException();
        trash.change(f,inTrash);
        ui.removeCallbacks(republish);ui.postDelayed(republish,150);
        signal();
    }
    private final Runnable republish=()->scans.execute(()->{synchronized(this){publish();}});
    private void publish(){
        if(!trash.any())shared=catalog(local.items);
        else{
            List<SpaceFile> view=new ArrayList<>(local.items.size());
            for(SpaceFile f:local.items)view.add(f.stamped(stamp(f)));
            shared=catalog(view);
        }
        announce();
    }
    private interface Output {void write(DataOutputStream out)throws IOException;}
    private static byte[] pack(int type,Output writer)throws IOException{
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        DataOutputStream out=new DataOutputStream(data);
        out.writeByte(type);writer.write(out);
        return data.toByteArray();
    }
    private void send(SpaceWire.Link l,Runnable job){
        try{senders.execute(()->{if(enabled()&&l.active())job.run();});}
        catch(RejectedExecutionException ex){l.stop();}
    }
    void greet(SpaceWire.Link l){send(l,()->hello(l));}
    void hello(SpaceWire.Link l){
            if(!enabled()||!l.active())return;
            checkAccess();
            SpaceCatalog now=shared;
            try{l.send(pack(1,out->{out.writeUTF(self);out.writeUTF(now.name);out.writeUTF(ready?now.version:"00000000000000000000000000000000");out.writeByte(2);}));}
            catch(IOException e){l.stop();}
    }
    private void announce(){for(SpaceWire.Link l:routes)greet(l);signal();}
    void lost(SpaceWire.Link l){
        routes.remove(l);transfers.remove(l);extended.remove(l);
        for(Request r:actions.values())if(r.link==l)r.answer.completeExceptionally(new IOException());
        for(Request r:waiting.values())if(r.link==l)r.answer.completeExceptionally(new IOException());
        if(l.peer!=null){
            SpaceWire.Link fallback=best(l.peer);
            if(fallback!=null)sync(fallback);
        }
        signal();
    }
    private synchronized void sync(SpaceWire.Link l){
        SpaceCatalog known=peers.get(l.peer);
        if(l.version==null||l!=best(l.peer)||known==null)return;
        if(l.version.equals(known.version)||l.version.equals("00000000000000000000000000000000")){
            transfers.remove(l);return;
        }
        SpaceCatalog.Transfer active=transfers.get(l);
        if(active!=null&&active.version.equals(l.version))return;
        SpaceCatalog.Transfer t=new SpaceCatalog.Transfer(l.version,l.name);
        transfers.put(l,t);
        ask(l,t);
    }
    private void ask(SpaceWire.Link l,SpaceCatalog.Transfer t){
        int offset=t.items.size();
        send(l,()->{
            try{if(transfers.get(l)==t)l.send(pack(2,out->{out.writeUTF(t.version);out.writeInt(offset);}));}
            catch(IOException e){l.stop();}
        });
    }
    void message(SpaceWire.Link l,byte[] data)throws IOException{
        if(!enabled()||!l.active())return;
        DataInputStream in=new DataInputStream(new ByteArrayInputStream(data));
        int type=in.readUnsignedByte();
        if(type==1){
            String peer=SpaceCatalog.id(in),name=SpaceCatalog.field(in,128),version=SpaceCatalog.id(in);
            if(self.equals(peer)||l.peer!=null&&!l.peer.equals(peer))throw new IOException();
            synchronized(this){
                if(!enabled()||!l.active())return;
                if(peers.size()>=16&&!peers.containsKey(peer))throw new IOException();
                boolean first=l.peer==null;
                if(in.available()>=1&&in.readUnsignedByte()>=2)extended.add(l);
                l.peer=peer;l.version=version;l.name=name;routes.add(l);
                if(first)greet(l);
                SpaceCatalog old=peers.get(peer);
                if(old==null)peers.put(peer,new SpaceCatalog(peer,name,"",Collections.emptyList()));
                if(l==best(peer)){
                    peerNames.remember(code(),peer,name,true);
                    for(SpaceWire.Link other:routes)if(other!=l&&peer.equals(other.peer))transfers.remove(other);
                    sync(l);
                }
            }
            signal();scheduleCopies();return;
        }
        if(l.peer==null)throw new IOException();
        if(type==2){
            String ver=SpaceCatalog.id(in);int start=in.readInt();
            send(l,()->{
                try{
                    checkAccess();
                    SpaceCatalog snapshot=shared;
                    if(!snapshot.version.equals(ver)){greet(l);return;}
                    byte[] page=snapshot.page(start);
                    checkAccess();
                    if(snapshot==shared)l.send(pack(3,out->out.write(page)));else greet(l);
                }catch(IOException e){l.stop();}
            });
        }else if(type==3){
            try(DataInputStream page=new DataInputStream(new InflaterInputStream(in))){
                if(page.readByte()!=3)throw new IOException();
                String ver=SpaceCatalog.id(page);
                SpaceCatalog.Transfer transfer=transfers.get(l);
                if(transfer==null||!transfer.version.equals(ver))return;
                int before=transfer.items.size();
                if(!transfer.append(l.peer,page)){if(before!=transfer.items.size())ask(l,transfer);return;}
                SpaceCatalog done=new SpaceCatalog(l.peer,transfer.name,transfer.version,transfer.items);
                synchronized(this){
                    if(!transfers.remove(l,transfer)||!l.active())return;
                    peers.put(l.peer,done);
                }
                SpaceOffline vault=copies;
                if(vault!=null)storage.execute(()->{
                    if(copies==vault&&peers.get(done.device)==done){
                        vault.reconcile(done);signal();scheduleCopies();
                    }
                });
                remember();signal();
            }
        }else if(type==4){
            long req=in.readLong();String file=SpaceCatalog.field(in,128);
            long start=in.readLong();int length=in.readInt();
            if(start<0||length<0||length>SpaceFile.BLOCK)throw new IOException();
            if(in.available()!=0&&in.available()!=16)throw new IOException();
            boolean check=in.available()==16;
            long size=check?in.readLong():0,date=check?in.readLong():0;
            send(l,()->respond(l,req,file,start,length,check,size,date));
        }else if(type==5){
            Request req=waiting.get(in.readLong());
            if(req==null||l!=req.link)return;
            if(!in.readBoolean()){req.answer.completeExceptionally(new IOException());return;}
            byte[] bytes=new byte[in.available()];in.readFully(bytes);
            req.answer.complete(bytes);
        }else if(type==9){
            long req=in.readLong();
            String file=SpaceCatalog.field(in,128);
            long size=in.readLong(),date=in.readLong();int edge=in.readInt();
            if(in.available()!=0||edge<0||edge>1024||size< -1||date<0)throw new IOException();
            Runnable job=()->serveExtra(l,req,file,size,date,edge);
            if(edge>0)send(l,job);
            else try{checks.execute(job);}catch(RejectedExecutionException e){unavailable(l,req);}
        }else if(type==7){
            checkAccess();
            long request=in.readLong();
            String target=SpaceCatalog.id(in),id=SpaceCatalog.field(in,128);
            int action=in.readUnsignedByte();
            String expected=in.readUTF();
            long modified=in.readLong();
            if(!target.equals(self)||action>3||in.available()!=0||
                (!expected.isEmpty()&&!expected.matches("[0-9a-f]{32}")))throw new IOException();
            SpaceFile entry=local.index.get(id);
            if(entry==null||entry.date!=modified){reply(l,request,2);return;}
            if(action==2&&!trash.canPurge(entry,expected)){reply(l,request,8);return;}
            long start=System.nanoTime();
            try{changes.execute(()->{
                if(!l.active())return;
                int status=3;
                try{
                    status=SpaceManage.apply(app,entry,action,expected,true,
                        ()->l.active()&&lanCurrent(entry)&&System.nanoTime()-start<5_000_000_000L);
                }catch(RuntimeException ignored){}
                reply(l,request,status);
                if(status==0&&action>=2)scan();
            });}catch(RejectedExecutionException e){reply(l,request,3);}
        }else if(type==8){
            Request request=actions.get(in.readLong());
            if(request!=null&&request.link==l)request.answer.complete(new byte[]{in.readByte()});
        }else throw new IOException();
    }
    private void reply(SpaceWire.Link l,long request,int status){
        try{l.send(pack(8,out->{out.writeLong(request);out.writeByte(status);}));}
        catch(IOException e){l.stop();}
    }
    // Never queue requests offline. Never replay a destructive request on another link.
    int manage(SpaceFile f,int action,String expected,String group){
        if(f.cloud!=null)return 5; // No cloud credential or route grants administration of originals.
        if(!code().equals(group)||binEnabled()!=(action!=3))return 2;
        if(f.local&&action==2&&!trash.canPurge(f,expected))return 8;
        if(f.local)return SpaceManage.apply(app,f,action,expected,false,
            ()->code().equals(group)&&binEnabled()==(action!=3));
        SpaceWire.Link link=best(f.device);
        if(link==null)return 5;
        Request req=new Request(link);
        long seq=ids.incrementAndGet();
        actions.put(seq,req);
        try{
            if(!link.send(pack(7,o->{
                o.writeLong(seq);o.writeUTF(f.device);o.writeUTF(f.id);
                o.writeByte(action);o.writeUTF(expected);o.writeLong(f.date);
            })))return 6;
            return req.answer.get(20,TimeUnit.SECONDS)[0]&255;
        }catch(InterruptedException e){Thread.currentThread().interrupt();return 6;}
        catch(Exception e){return 6;}
        finally{actions.remove(seq);}
    }
    private void respond(SpaceWire.Link l,long req,String id,long start,int length,boolean check,long size,long date){
        checkAccess();
        try{
            SpaceFile file=local.index.get(id);
            if(file==null||!lanCurrent(file)||check&&(file.size!=size||file.date!=date))throw new IOException();
            byte[] bytes=length==0?SpaceFiles.thumbnail(app,file):SpaceFiles.read(app,file,start,length);
            if(!lanCurrent(file)||!l.active())throw new IOException();
            l.send(pack(5,o->{o.writeLong(req);o.writeBoolean(true);o.write(bytes);}));
        }catch(Exception e){
            try{l.send(pack(5,o->{o.writeLong(req);o.writeBoolean(false);}));}catch(IOException ignored){}
        }
    }
    private static class Request {
        final SpaceWire.Link link;
        final CompletableFuture<byte[]> answer=new CompletableFuture<>();
        Request(SpaceWire.Link link){this.link=link;}
    }
    // Optional v2 features are advertised at the end of HELLO, which v1 already ignores.
    // Unknown opcodes are never sent to a legacy sender.
    private void serveExtra(SpaceWire.Link l,long id,String file,long size,long date,int edge){
        try{
            checkAccess();
            SpaceFile f=local.index.get(file);
            if(f==null||!lanCurrent(f)||f.size!=size||f.date!=date||!l.active())throw new IOException();
            byte[] data;
            if(edge==0){
                if(f.size<0||f.size>SpaceOffline.MAXIMUM)throw new IOException();
                long start=System.nanoTime();
                data=sourceHash(f,()->l.active()&&lanCurrent(f)&&System.nanoTime()-start<TimeUnit.SECONDS.toNanos(f.size>SpaceOffline.RECENT_MAX?895:175));
            }else data=SpaceFiles.thumbnail(app,f,edge);
            if(!lanCurrent(f)||!l.active()||data.length>196608)throw new IOException();
            l.send(pack(5,o->{o.writeLong(id);o.writeBoolean(true);o.write(data);}));
        }catch(IOException|RuntimeException e){unavailable(l,id);}
    }
    private void unavailable(SpaceWire.Link l,long id){
        try{l.send(pack(5,o->{o.writeLong(id);o.writeBoolean(false);}));}catch(IOException ignored){}
    }
    private byte[] extra(SpaceWire.Link link,SpaceFile f,int edge)throws IOException{
        if(!current(f)||!extended.contains(link))throw new IOException("Недоступная версия");
        long id=ids.incrementAndGet();
        Request req=new Request(link);
        waiting.put(id,req);
        try{
            if(!link.send(pack(9,o->{o.writeLong(id);o.writeUTF(f.id);o.writeLong(f.size);
                o.writeLong(f.date);o.writeInt(edge);})))throw new IOException("Источник не в сети");
            byte[] data=req.answer.get(edge==0?(f.size>SpaceOffline.RECENT_MAX?900:180):20,TimeUnit.SECONDS);
            if(!current(f)||(edge==0?data.length!=32:data.length<8||data.length>196608))
                throw new IOException("Нет подтверждения от источника");
            return data;
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
        catch(ExecutionException|TimeoutException e){throw new IOException("Нет ответа от источника",e);}
        finally{waiting.remove(id);}
    }
    byte[] thumbnail(SpaceFile f,int edgePx)throws IOException{
        int edge=Math.max(32,Math.min(1024,edgePx));
        if(!current(f))throw new IOException("Файл изменился");
        if(f.local||cached(f)||f.cloud!=null)return SpaceFiles.thumbnail(app,f,edge);
        SpaceWire.Link link=best(f.device);
        if(link!=null&&extended.contains(link))return extra(link,f,edge);
        byte[] legacy=thumbnail(f);
        ByteArrayOutputStream data=new ByteArrayOutputStream(legacy.length+8);
        new DataOutputStream(data).writeLong(-1L);data.write(legacy);
        return data.toByteArray();
    }
    byte[] thumbnail(SpaceFile f)throws IOException{return read(f,0,0);}
    byte[] read(SpaceFile f,long off,int len)throws IOException{
        boolean trace=android.util.Log.isLoggable("NotesSpacePerf",android.util.Log.DEBUG);
        long start=trace?System.nanoTime():0;
        String where=f.local?"local":"network";
        try{
            if(off<0||len<0||len>(f.cloud==null?SpaceFile.BLOCK:1024*1024)||!current(f))throw new IOException("Файл недоступен");
            if(f.local)return len==0?SpaceFiles.thumbnail(app,f):SpaceFiles.read(app,f,off,len);
            if(f.cloud!=null){
                where="cloud";
                if(!f.cloud.online())throw new IOException("Для облака нужен интернет");
                return len==0?SpaceFiles.thumbnail(app,f):f.cloud.read(off,len);
            }
            SpaceOffline vault=copies;
            if(len>0&&vault!=null&&vault.has(f)){
                where="cache";
                try{
                    byte[] data=vault.read(f,off,len);
                    if(copies!=vault||!current(f))throw new IOException("Доступ изменился");
                    return data;
                }catch(IOException e){
                    signal();
                    if(copies!=vault||!current(f)||!online(f.device))throw e;
                    where="network";
                }
            }
            return request(f,off,len,false);
        }finally{
            if(trace)android.util.Log.d("NotesSpacePerf",where+"-read "+(System.nanoTime()-start)/1000+"us");
        }
    }
    private byte[] request(SpaceFile f,long off,int len,boolean directOnly)throws IOException{
        SpaceWire.Link last=null;
        for(int attempt=0;attempt<2;attempt++){
            SpaceWire.Link link=best(f.device);
            if(link==null||link==last||!current(f)||directOnly&&!link.direct())break;
            last=link;
            Request req=new Request(link);long id=ids.incrementAndGet();
            waiting.put(id,req);
            try{
                if(!link.send(pack(4,o->{o.writeLong(id);o.writeUTF(f.id);o.writeLong(off);o.writeInt(len);
                        if(extended.contains(link)){o.writeLong(f.size);o.writeLong(f.date);}
                })))continue;
                byte[] b=req.answer.get(20,TimeUnit.SECONDS);
                if(!current(f)||b.length>(len==0?65536:len)||len>0&&f.size>=0
                        &&b.length!=Math.max(0,Math.min(len,f.size-off)))throw new IOException();
                return b;
            }catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
            catch(TimeoutException e){link.stop();}
            catch(ExecutionException ignored){}
            finally{waiting.remove(id);}
        }
        throw new IOException("Файл недоступен");
    }
    private AtomicFile cache(){return new AtomicFile(new File(app.getCacheDir(),"space-catalog-v2"));}
    private final AtomicBoolean queued=new AtomicBoolean();
    private void remember(){
        if(!queued.compareAndSet(false,true))return;
        storage.execute(()->{
            queued.set(false);
            if(code().isEmpty())return;
            AtomicFile f=cache();FileOutputStream stream=null;
            try{
                stream=f.startWrite();
                GZIPOutputStream zip=new GZIPOutputStream(stream);
                DataOutputStream out=new DataOutputStream(new BufferedOutputStream(zip));
                out.writeUTF(new SpaceCode(code()).room.substring(0,16));
                int total=0;
                for(SpaceCatalog c:peers.values()){
                    if(c.version.isEmpty()||total+c.items.size()>60000)continue;
                    total+=c.items.size();
                    out.writeBoolean(true);out.writeUTF(c.device);out.writeUTF(c.name);out.writeUTF(c.version);
                    out.writeInt(c.items.size());
                    for(SpaceFile item:c.items)SpaceCatalog.write(out,item);
                }
                out.writeBoolean(false);out.flush();zip.finish();
                if(stream.getChannel().size()>12*1024*1024)throw new IOException();
                f.finishWrite(stream);
            }catch(Exception e){if(stream!=null)f.failWrite(stream);}
        });
    }
    private void restore(){
        String old=code();
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new GZIPInputStream(cache().openRead())))){
            if(!new SpaceCode(old).room.startsWith(in.readUTF()))return;
            while(in.readBoolean()){
                String peer=SpaceCatalog.id(in),name=SpaceCatalog.field(in,128),version=SpaceCatalog.id(in);
                int count=in.readInt();if(count<0||count>50000)throw new IOException();
                List<SpaceFile> list=new ArrayList<>();
                for(int i=0;i<count;i++)list.add(SpaceCatalog.read(in,peer));
                synchronized(this){
                    if(!old.equals(code()))return;
                    SpaceCatalog prior=peers.get(peer);
                    if(prior==null||prior.version.isEmpty()){
                        peerNames.remember(old,peer,name,false);
                        peers.put(peer,new SpaceCatalog(peer,name,version,list));
                    }
                }
            }
            signal();
        }catch(Exception ignored){}
    }
}
