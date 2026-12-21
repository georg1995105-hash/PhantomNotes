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
    private final SpacePeerNotes receivedNotes;
    private static final String RECEIVED_NOTES_GENERATION="received-note-generation";

    private volatile int session;
    private final Set<SpaceWire.Link> shareNotes=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> offerNoteCopies=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> photoProtocol=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> offerNotePhotos=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> voiceProtocol=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> offerNoteVoice=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> pdfProtocol=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> offerNotePdf=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> wavProtocol=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> offerNoteWav=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> htmlProtocol=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> offerNoteHtml=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> extraNoteProtocol=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> offerNoteExtras=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> inertNoteProtocol=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> offerInertNotes=ConcurrentHashMap.newKeySet();
    private final Set<SpaceWire.Link> extended=ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor checks=new ThreadPoolExecutor(1,1,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4));
    private final ExecutorService mirroring=Executors.newSingleThreadExecutor();
    // Manual, single-file downloads. No Activity references, persisted work or
    // "copy-here" jobs. The hub owns requests even while the list isn't visible.
    private final Map<String,String> downloadQueue=new ConcurrentHashMap<>();
    private final Map<String,String> failed=Collections.synchronizedMap(new LinkedHashMap<String,String>(){
        @Override protected boolean removeEldestEntry(Map.Entry<String,String> item){return size()>128;}
    });

    private SpaceOffline privateCopies(String group){
        String generation=prefs.getString("copy-generation","");
        if(generation.isEmpty()){
            generation=SpaceCode.id();
            prefs.edit().putString("copy-generation",generation).apply();
        }
        File dir=new File(app.getNoBackupFilesDir(),"space-copies-v1-"+generation);
        SpaceOffline result=new SpaceOffline(dir,group+":"+generation);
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
        return vault!=null&&(vault.syncing(f)||!downloadQueue.isEmpty()&&downloadQueue.containsKey(copyId(f)));
    }
    String availability(SpaceFile f){
        if(f.cloud!=null){
            if(!current(f))return "Нет доступа";
            String archived=original(f.device,f.id)==null?"В облаке":"Архивная версия";
            return f.cloud.online()?archived:archived+" · нужен интернет";
        }
        if(f.local)return available(f)?"На устройстве":"Нет доступа";
        if(cached(f))return "Доступно без сети";
        if(saving(f))return "Загрузка…";
        if(restoring!=null||synchronizing(f))return "Обновление…";
        if(!available(f))return "Не в сети";
        return failed.getOrDefault(copyId(f),"Только по сети");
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
    private SpaceOffline.Source remote(SpaceFile f,SpaceOffline vault,String ticket){
        return new SpaceOffline.Source(){
            public boolean valid(){
                SpaceWire.Link link=best(f.device);
                return vault==copies&&current(f)&&link!=null&&!synchronizing(f)&&extended.contains(link)&&enabled()
                        &&ticket.equals(exchangeTicket);
            }
            public byte[] digest()throws IOException{
                SpaceWire.Link link=best(f.device);
                if(link==null||!extended.contains(link))throw new IOException("Обновите «Заметки» на источнике");
                if(!valid())throw new IOException("Нет связи с источником");
                return extra(link,f,0);
            }
            public byte[] block(long offset,int count)throws IOException{
                if(!valid())throw new IOException("Нет связи с источником");
                return request(f,offset,count,false);
            }
        };
    }
    SpaceFile prepare(SpaceFile f)throws IOException{return prepare(f,exchangeTicket);}
    private SpaceFile prepare(SpaceFile f,String ticket)throws IOException{
        if(f.cloud!=null){
            if(!available(f))throw new IOException("Облако недоступно");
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
        vault.save(f,remote(f,vault,ticket),this::signal);
        if(vault!=copies||!current(f)||!vault.has(f))throw new IOException("Файл изменился");
        return f;
    }
    void discard(SpaceFile f)throws IOException{
        SpaceOffline vault=copies;
        if(vault==null||!cached(f))throw new IOException("Нет сохранённого файла");
        vault.discard(f,remote(f,vault,exchangeTicket));
        failed.remove(copyId(f));
        signal();
    }
    private static String copyId(SpaceFile f){return f.device+":"+f.id+":"+f.date+":"+f.size;}
    int downloadProgress(SpaceFile f){
        SpaceOffline vault=copies;
        return vault==null?-1:vault.progress(f);
    }
    boolean downloadFailed(SpaceFile f){return failed.containsKey(copyId(f));}
    synchronized boolean download(SpaceFile f,int group){
        if(group!=session||f.local||f.cloud!=null||!enabled()||copies==null||copies==restoring
                ||!available(f)||cached(f)||f.size<0)return false;
        String id=copyId(f),ticket=exchangeTicket;
        if(saving(f))return true;
        if(downloadQueue.size()>=64)return false;
        downloadQueue.put(id,ticket);
        failed.remove(id);
        signal();
        mirroring.execute(()->{
            String reason=null;
            try{
                if(group!=session||!ticket.equals(exchangeTicket)||!enabled())return;
                prepare(f,ticket);
            }catch(SpaceOffline.NoSpace full){
                reason=full.getMessage();
            }catch(IOException|RuntimeException error){
                reason="Не загружено";
            }finally{
                // OFF followed by ON, or a new group, must not resume stale work.
                synchronized(this){
                    if(downloadQueue.remove(id,ticket)&&group==session&&ticket.equals(exchangeTicket)&&reason!=null)
                        failed.put(id,reason);
                }
                signal();
            }
        });
        return true;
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
                    if(restoring==previous){restoring=null;signal();}
                }
            });
        }
        receivedNotes=new SpacePeerNotes(this);
        if(enabled()&&prefs.getString(RECEIVED_NOTES_GENERATION,"").isEmpty())
            prefs.edit().putString(RECEIVED_NOTES_GENERATION,SpaceCode.id()).apply();
        resetReceivedNotes();
        checks.allowCoreThreadTimeOut(true);
        senders.allowCoreThreadTimeOut(true);
    }
    String self(){return self;}
    String name(){
        String alias=prefs.getString("name","").trim();
        return alias.isEmpty()?Build.MODEL:alias;
    }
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
        resetReceivedNotes();
        if(copies==null)copies=privateCopies(current);
        if(writer)automatic(true);
        scan();
    }
    synchronized void resumeLAN(){
        if(!cloudOnly())return;
        if(!prefs.getBoolean("before-cloud-auto",false)&&automatic())automatic(false);
        prefs.edit().remove("cloud-only").remove("before-cloud-auto").putBoolean("auto-write",false).putString(RECEIVED_NOTES_GENERATION,SpaceCode.id()).apply();
        resetReceivedNotes();
        refresh();signal();
    }
    boolean automatic(){return prefs.getBoolean("auto",false);}
    private String localShareScope(){
        if(!enabled()||cloudOnly()||prefs.getBoolean("cloud-only",false)||code().isEmpty())return "";
        try{
            SpaceCode group=new SpaceCode(code());
            if(!group.host.isEmpty())return "";
            return SpaceCode.hex(SpaceCode.digest("notes-local-share-v2:"+group.text));
        }catch(RuntimeException invalid){return "";}
    }
    private synchronized void rememberLocalShare(SpaceWire.Link link){
        String scope=localShareScope();
        if(scope.isEmpty()||!link.direct()||!link.active())return;
        if(!scope.equals(prefs.getString("local-share-v2","")))
            prefs.edit().putString("local-share-v2",scope).apply();
        shareAfterLocalPair();
    }
    private synchronized void shareAfterLocalPair(){
        if(automatic()||!SpaceAuto.allowed(app))return;
        String scope=localShareScope();
        if(!scope.isEmpty()&&scope.equals(prefs.getString("local-share-v2","")))
            automatic(true); // The existing setter clears previously granted write rights.
    }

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
        downloadQueue.clear();failed.clear();
        disconnect();
        if(!text.equals(code())){
            resetNoteConsent(prefs.edit()).putBoolean("auto",false).apply();
            cloud.clear(null);
            session++;
            SpaceOffline previous=copies;copies=restoring=null;
            if(previous!=null){previous.close();mirroring.execute(previous::clear);}
            prefs.edit().remove("copy-generation").remove("copy-here").remove("copy-all-limit").remove("copy-limit").remove("blocked-copies").remove("skip-copies").apply();
            SpaceExportProvider.revokeAll();
            SpaceFiles.dropPreviews();
            if(!text.isEmpty())copies=privateCopies(text);
        }
        prefs.edit().putBoolean("auto-write",false).remove("auto-request").remove("local-share-v2").apply();
        for(String value:new HashSet<>(prefs.getStringSet("write",Collections.emptySet())))writable(Uri.parse(value),false);
        SharedPreferences.Editor groupEdit=prefs.edit().putString("code",text).putBoolean("on",!text.isEmpty()).remove("cloud-only");
        boolean newGroup=!text.equals(code())||!enabled();
        if(text.isEmpty())groupEdit.remove(RECEIVED_NOTES_GENERATION);
        else if(newGroup||prefs.getString(RECEIVED_NOTES_GENERATION,"").isEmpty())
            groupEdit.putString(RECEIVED_NOTES_GENERATION,SpaceCode.id());
        groupEdit.apply();
        resetReceivedNotes();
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
        boolean changed=enabled()!=on;
        if(changed){exchangeTicket=SpaceCode.id();downloadQueue.clear();failed.clear();}
        SharedPreferences.Editor exchangeEdit=prefs.edit().putBoolean("on",on);
        if(!on)resetNoteConsent(exchangeEdit).remove(RECEIVED_NOTES_GENERATION);
        else if(changed||prefs.getString(RECEIVED_NOTES_GENERATION,"").isEmpty())
            exchangeEdit.putString(RECEIVED_NOTES_GENERATION,SpaceCode.id());
        boolean saved=exchangeEdit.commit();
        // SharedPreferences updates its in-process map even if disk writing
        // fails. In that case do not start exchange or leave sockets open.
        if(!saved&&on)prefs.edit().putBoolean("on",false).apply();
        if(!on||!saved)disconnect();
        if(changed||!on||!saved)resetReceivedNotes();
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
        routes.clear();transfers.clear();extended.clear();shareNotes.clear();offerNoteCopies.clear();photoProtocol.clear();offerNotePhotos.clear();voiceProtocol.clear();offerNoteVoice.clear();pdfProtocol.clear();offerNotePdf.clear();wavProtocol.clear();offerNoteWav.clear();htmlProtocol.clear();offerNoteHtml.clear();extraNoteProtocol.clear();offerNoteExtras.clear();inertNoteProtocol.clear();offerInertNotes.clear();
        signal();
    }
    void listen(Runnable callback){listeners.add(callback);}
    void unlisten(Runnable callback){listeners.remove(callback);}
    private final Runnable notifyListeners=()->{for(Runnable r:listeners)r.run();};
    void signal(){ui.removeCallbacks(notifyListeners);ui.postDelayed(notifyListeners,75);}
    void refresh(){
        shareAfterLocalPair();
        if(enabled()&&!cloudOnly())SpaceService.ensure(app);
        else SpaceService.stop(app);
        scan();
    }
    // Called only when the ordinary Notes activity becomes visible. Recover the
    // existing opted-in service if Android stopped it; do not activate exchange.
    void resumeNoteExchange(){
        if(!noteExchangeAllowed()||cloudOnly())return;
        SpaceService.ensure(app);
        for(SpaceWire.Link link:routes)if(link.peer!=null&&peerNotes(link.peer)){
            receivedNotes.kick();break;
        }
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
    Map<String,String> devices(){return labels(false);}
    Map<String,String> linkedDevices(){return labels(true);}
    private Map<String,String> labels(boolean includeRemembered){
        Map<String,String> result=new LinkedHashMap<>();
        result.put(self,name());
        Map<String,String> confirmed=peerNames.known(code());
        List<SpaceCatalog> snapshot=new ArrayList<>(peers.values());
        int unnamed=0;
        for(SpaceCatalog peer:snapshot)if(peer.name.isEmpty()&&!confirmed.containsKey(peer.device))unnamed++;
        for(SpaceCatalog peer:snapshot){
            String fallback=peer.name.isEmpty()?"Имя пока не получено"+(unnamed>1?" · "+peer.device.substring(0,6):""):peer.name;
            result.put(peer.device,confirmed.getOrDefault(peer.device,fallback));
        }
        if(includeRemembered)for(Map.Entry<String,String> e:confirmed.entrySet())result.putIfAbsent(e.getKey(),e.getValue());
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
            try{l.send(pack(1,out->{out.writeUTF(self);out.writeUTF(now.name);out.writeUTF(ready?now.version:"00000000000000000000000000000000");out.writeByte(11);out.writeBoolean(notesShared());out.writeBoolean(notesCopiesShared());out.writeBoolean(notesPhotosShared());out.writeBoolean(notesVoiceShared());out.writeBoolean(notesPdfShared());out.writeBoolean(notesWavShared());out.writeBoolean(notesHtmlShared());out.writeBoolean(notesExtrasShared());out.writeBoolean(notesInertShared());}));}
            catch(IOException e){l.stop();}
    }
    private void announce(){for(SpaceWire.Link l:routes)greet(l);signal();}
    void lost(SpaceWire.Link l){
        routes.remove(l);transfers.remove(l);extended.remove(l);shareNotes.remove(l);offerNoteCopies.remove(l);photoProtocol.remove(l);offerNotePhotos.remove(l);voiceProtocol.remove(l);offerNoteVoice.remove(l);pdfProtocol.remove(l);offerNotePdf.remove(l);wavProtocol.remove(l);offerNoteWav.remove(l);htmlProtocol.remove(l);offerNoteHtml.remove(l);extraNoteProtocol.remove(l);offerNoteExtras.remove(l);inertNoteProtocol.remove(l);offerInertNotes.remove(l);
        for(Request r:actions.values())if(r.link==l)r.answer.completeExceptionally(new IOException());
        for(Request r:waiting.values())if(r.link==l)r.answer.completeExceptionally(new IOException());
        synchronized(this){
            if(l.peer!=null){
                SpaceWire.Link fallback=best(l.peer);
                if(fallback!=null){
                    sync(fallback);
                    peerNoteCopiesOffered(l.peer,shareNotes.contains(fallback),offerNoteCopies.contains(fallback),offerNotePhotos.contains(fallback),offerNoteVoice.contains(fallback),offerNotePdf.contains(fallback),offerNoteWav.contains(fallback),offerNoteHtml.contains(fallback),offerNoteExtras.contains(fallback),offerInertNotes.contains(fallback));
                }else peerNoteDisconnected(l.peer);
            }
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
                int capabilities=in.available()>0?in.readUnsignedByte():0;
                if(capabilities>=2)extended.add(l);
                boolean readable=capabilities>=3&&in.available()>0&&in.readBoolean();
                boolean copyable=capabilities>=4&&in.available()>0&&in.readBoolean()&&readable;
                boolean photos=capabilities>=5&&in.available()>0&&in.readBoolean()&&copyable;
                boolean voice=capabilities>=6&&in.available()>0&&in.readBoolean()&&photos;
                boolean pdf=capabilities>=7&&in.available()>0&&in.readBoolean()&&voice&&supportsNotePdf();
                boolean wav=capabilities>=8&&in.available()>0&&in.readBoolean()&&voice;
                boolean html=capabilities>=9&&in.available()>0&&in.readBoolean()&&voice;
                boolean extras=capabilities>=10&&in.available()>0&&in.readBoolean()&&voice;
                boolean inert=capabilities>=11&&in.available()>0&&in.readBoolean()&&voice;
                if(capabilities>=11)inertNoteProtocol.add(l);else inertNoteProtocol.remove(l);
                if(inert)offerInertNotes.add(l);else offerInertNotes.remove(l);
                if(capabilities>=10)extraNoteProtocol.add(l);else extraNoteProtocol.remove(l);
                if(extras)offerNoteExtras.add(l);else offerNoteExtras.remove(l);
                if(capabilities>=9)htmlProtocol.add(l);else htmlProtocol.remove(l);
                if(html)offerNoteHtml.add(l);else offerNoteHtml.remove(l);
                if(capabilities>=8)wavProtocol.add(l);else wavProtocol.remove(l);
                if(wav)offerNoteWav.add(l);else offerNoteWav.remove(l);
                if(capabilities>=7&&supportsNotePdf())pdfProtocol.add(l);else pdfProtocol.remove(l);
                if(pdf)offerNotePdf.add(l);else offerNotePdf.remove(l);
                if(capabilities>=6)voiceProtocol.add(l);else voiceProtocol.remove(l);
                if(voice)offerNoteVoice.add(l);else offerNoteVoice.remove(l);
                if(capabilities>=5)photoProtocol.add(l);else photoProtocol.remove(l);
                if(photos)offerNotePhotos.add(l);else offerNotePhotos.remove(l);
                if(readable)shareNotes.add(l);else shareNotes.remove(l);
                if(copyable)offerNoteCopies.add(l);else offerNoteCopies.remove(l);
                l.peer=peer;l.version=version;l.name=name;routes.add(l);
                if(first){
                    rememberLocalShare(l);
                    greet(l);
                }
                SpaceCatalog old=peers.get(peer);
                if(old==null)peers.put(peer,new SpaceCatalog(peer,name,"",Collections.emptyList()));
                if(l==best(peer)){
                    peerNames.remember(code(),peer,name,true,peers.keySet());
                    peerNoteCopiesOffered(peer,readable,copyable,photos,voice,pdf,wav,html,extras,inert);
                    // A recovered route may offer the same scope as before the outage.
                    // Do not wait for an old periodic poll just because a copy exists.
                    if(first&&readable&&noteExchangeAllowed())receivedNotes.kick();
                    for(SpaceWire.Link other:routes)if(other!=l&&peer.equals(other.peer))transfers.remove(other);
                    sync(l);
                }
            }
            signal();return;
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
                        vault.reconcile(done);signal();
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
        }else if(type==10||type==11){
            long req=in.readLong(),note=in.readLong(),cursor=in.readLong(),revision=in.readLong();
            if(note<0||cursor<0||revision<0||in.available()!=0)throw new IOException();
            String ticket=exchangeTicket;
            boolean forCopy=type==11;
            if(!mayServeNotes(l,ticket,forCopy)){unavailable(l,req);return;}
            try{checks.execute(()->serveNotes(l,req,note,cursor,revision,ticket,forCopy));}
            catch(RejectedExecutionException full){unavailable(l,req);}
        }else if(type==12||type==13||type==14||type==15||type==16||type==17||type==18){
            long req=in.readLong(),note=in.readLong(),cursor=in.readLong(),revision=in.readLong();
            String photo=in.readUTF();
            boolean voice=type>=13,inert=type==18;
            int flags=type>=16?in.readUnsignedByte():0;
            // Catalogue/text advertise independent permitted families; a chunk always
            // names exactly one family (v17 cannot read an older family's actual bytes).
            if((flags&~(inert?15:type==17?7:3))!=0||type>=16&&flags!=0&&!photo.isEmpty())throw new IOException();
            boolean html=type==16||(flags&4)!=0,extras=type==17||(flags&8)!=0;
            boolean wav=type==15||(flags&2)!=0,pdf=type==14||type==15&&in.readBoolean()||(flags&1)!=0;
            if(type==15&&pdf&&!photo.isEmpty())throw new IOException();
            if(note<0||cursor<0||revision<0||in.available()!=0||!photo.isEmpty()&&
                    (note==0||cursor>=(inert?PeerInertFile.MAX_BYTES:extras?SpaceNotePhoto.MAX_MP3:html?SpaceNotePhoto.MAX_HTML:pdf?Math.max(SpaceNotePhoto.MAX_VOICE,SpaceNotePhoto.MAX_PDF):voice?SpaceNotePhoto.MAX_VOICE:SpaceNotePhoto.MAX_BYTES)||!photo.matches("[a-f0-9]{32}")))throw new IOException();
            String ticket=exchangeTicket;
            if(!mayServeNotePhotos(l,ticket,voice,pdf,wav,html,extras,inert)){unavailable(l,req);return;}
            try{checks.execute(()->serveNotePhotos(l,req,note,cursor,revision,photo,ticket,voice,pdf,wav,html,extras,inert));}
            catch(RejectedExecutionException full){unavailable(l,req);}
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
    // Consent follows this group only. Existing groups never opt in on upgrade.
    private String noteScope(){
        String group=code();return group.isEmpty()?"":SpaceCode.hex(SpaceCode.digest("share-note-v1:"+group));
    }
    boolean noteExchangeAllowed(){
        SharedPreferences settings=app.getSharedPreferences("settings",Context.MODE_PRIVATE);
        return enabled()&&!settings.getBoolean("app_lock",false)&&!settings.getBoolean("locked",false);
    }
    boolean notesShared(){
        String scope=prefs.getString("shared-note-scope","");
        return !scope.isEmpty()&&noteExchangeAllowed()&&scope.equals(noteScope());
    }
    static boolean supportsNotePdf(){return Build.VERSION.SDK_INT>=30;}
    boolean notesInertShared(){
        String scope=prefs.getString("copy-note-original-file-scope","");
        return !scope.isEmpty()&&notesVoiceShared()&&scope.equals(noteScope());
    }
    boolean notesExtrasShared(){
        String scope=prefs.getString("copy-note-common-media-scope","");
        return !scope.isEmpty()&&notesVoiceShared()&&scope.equals(noteScope());
    }
    boolean notesHtmlShared(){
        String scope=prefs.getString("copy-note-html-scope","");
        return !scope.isEmpty()&&notesVoiceShared()&&scope.equals(noteScope());
    }
    boolean notesWavShared(){
        String scope=prefs.getString("copy-note-wav-scope","");
        return !scope.isEmpty()&&notesVoiceShared()&&scope.equals(noteScope());
    }
    boolean notesPdfShared(){
        String scope=prefs.getString("copy-note-pdf-scope","");
        return supportsNotePdf()&&!scope.isEmpty()&&notesVoiceShared()&&scope.equals(noteScope());
    }
    boolean notesVoiceShared(){
        String scope=prefs.getString("copy-note-voice-scope","");
        return !scope.isEmpty()&&notesPhotosShared()&&scope.equals(noteScope());
    }
    boolean notesPhotosShared(){
        String scope=prefs.getString("copy-note-photo-scope","");
        return !scope.isEmpty()&&notesCopiesShared()&&scope.equals(noteScope());
    }
    boolean notesCopiesShared(){
        String scope=prefs.getString("copy-note-scope","");
        return !scope.isEmpty()&&notesShared()&&scope.equals(noteScope());
    }
    boolean hasAuthenticatedPeer(){
        for(SpaceWire.Link link:routes)if(link.active()&&link.peer!=null)return true;
        return false;
    }
    boolean hasAnyAuthenticatedNotePeer(){
        return hasAuthenticatedPeer()||!peerNames.known(code()).isEmpty();
    }
    synchronized boolean shareNotes(boolean allow,int expectedSession){
        if(expectedSession!=session||allow&&(!noteExchangeAllowed()||code().isEmpty()))return false;
        SharedPreferences.Editor e=prefs.edit();
        if(allow)e.putString("shared-note-scope",noteScope());
        else resetNoteConsent(e);
        boolean ok=e.commit();
        if(!ok)resetNoteConsent(prefs.edit()).apply();
        announce();return ok;
    }
    private SharedPreferences.Editor resetNoteConsent(SharedPreferences.Editor e){
        return e.remove("shared-note-scope").remove("copy-note-scope").remove("copy-note-photo-scope").remove("copy-note-voice-scope").remove("copy-note-pdf-scope").remove("copy-note-wav-scope").remove("copy-note-html-scope").remove("copy-note-common-media-scope").remove("copy-note-original-file-scope");
    }
    synchronized boolean shareNotesAndCopies(int expectedSession,String ticket){
        if(expectedSession!=session||!exchangeTicket.equals(ticket)||!noteExchangeAllowed()
            ||code().isEmpty()||!hasAuthenticatedPeer())return false;
        String scope=noteScope();
        SharedPreferences.Editor e=prefs.edit().putString("shared-note-scope",scope).putString("copy-note-scope",scope)
            .putString("copy-note-photo-scope",scope).putString("copy-note-voice-scope",scope).putString("copy-note-wav-scope",scope).putString("copy-note-html-scope",scope).putString("copy-note-common-media-scope",scope).putString("copy-note-original-file-scope",scope);
        if(supportsNotePdf())e.putString("copy-note-pdf-scope",scope);else e.remove("copy-note-pdf-scope");
        boolean ok=e.commit();
        if(!ok)resetNoteConsent(prefs.edit()).apply();
        announce();return ok;
    }
    boolean peerNotes(String peer){
        SpaceWire.Link link=best(peer);return noteExchangeAllowed()&&link!=null&&shareNotes.contains(link);
    }
    private void resetReceivedNotes(){
        receivedNotes.changeGroup(enabled()&&!cloudOnly()?code():"",prefs.getString(RECEIVED_NOTES_GENERATION,""));
        signal();
    }
    void peerNoteCopiesOffered(String peer,boolean live,boolean offered,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert){receivedNotes.offered(peer,live,offered,photos,voice,pdf,wav,html,extras,inert);}
    void peerNoteDisconnected(String peer){receivedNotes.disconnected(peer);}
    List<SpacePeerNotes.Note> peerNoteCopies(){return receivedNotes.list();}
    boolean peerNoteCopiesLimited(){return receivedNotes.limited();}
    SpacePeerNotes.Note peerNoteCopy(String peer,long id){return receivedNotes.get(peer,id);}
    AutoCloseable watchPeerPdf(SpacePeerNotes.Note n,SpaceNotePhoto pdf,Runnable withdrawn){return receivedNotes.watchPdf(n,pdf,withdrawn);}
    AutoCloseable watchPeerWav(SpacePeerNotes.Note n,SpaceNotePhoto wav,Runnable withdrawn){return receivedNotes.watchWav(n,wav,withdrawn);}
    AutoCloseable watchPeerHtml(SpacePeerNotes.Note n,SpaceNotePhoto html,Runnable withdrawn){return receivedNotes.watchHtml(n,html,withdrawn);}
    boolean peerAllowsNoteCopies(String peer){
        SpaceWire.Link link=best(peer);return noteExchangeAllowed()&&link!=null&&offerNoteCopies.contains(link);
    }

    boolean peerAllowsNotePhotos(String peer){
        SpaceWire.Link link=best(peer);return noteExchangeAllowed()&&link!=null&&offerNotePhotos.contains(link);
    }
    boolean peerAllowsNoteVoice(String peer){
        SpaceWire.Link link=best(peer);return noteExchangeAllowed()&&link!=null&&offerNoteVoice.contains(link);
    }
    boolean peerAllowsNotePdf(String peer){
        SpaceWire.Link link=best(peer);return supportsNotePdf()&&noteExchangeAllowed()&&link!=null&&offerNotePdf.contains(link);
    }
    boolean peerAllowsNoteWav(String peer){
        SpaceWire.Link link=best(peer);return noteExchangeAllowed()&&link!=null&&offerNoteWav.contains(link);
    }
    AutoCloseable watchPeerExtra(SpacePeerNotes.Note n,SpaceNotePhoto item,Runnable withdrawn){return receivedNotes.watchExtra(n,item,withdrawn);}
    AutoCloseable watchPeerInert(SpacePeerNotes.Note n,SpaceNotePhoto item,Runnable withdrawn){return receivedNotes.watchInert(n,item,withdrawn);}
    boolean peerAllowsNoteInert(String peer){
        SpaceWire.Link link=best(peer);return noteExchangeAllowed()&&link!=null&&offerInertNotes.contains(link);
    }
    boolean peerAllowsNoteExtras(String peer){
        SpaceWire.Link link=best(peer);return noteExchangeAllowed()&&link!=null&&offerNoteExtras.contains(link);
    }
    boolean peerAllowsNoteHtml(String peer){
        SpaceWire.Link link=best(peer);return noteExchangeAllowed()&&link!=null&&offerNoteHtml.contains(link);
    }
    private boolean mayServeNotePhotos(SpaceWire.Link link,String ticket,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert){
        return photoProtocol.contains(link)&&mayServeNotes(link,ticket,true)&&notesPhotosShared()
            &&(!voice||voiceProtocol.contains(link)&&notesVoiceShared())
            &&(!pdf||pdfProtocol.contains(link)&&notesPdfShared())
            &&(!wav||wavProtocol.contains(link)&&notesWavShared())
            &&(!html||htmlProtocol.contains(link)&&notesHtmlShared())
            &&(!extras||extraNoteProtocol.contains(link)&&notesExtrasShared())
            &&(!inert||inertNoteProtocol.contains(link)&&notesInertShared());
    }
    private void serveNotePhotos(SpaceWire.Link link,long request,long note,long cursor,long revision,String photo,String ticket,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert){
        try{
            if(!mayServeNotePhotos(link,ticket,voice,pdf,wav,html,extras,inert))throw new IOException();
            byte[] data=photo.isEmpty()?SpaceNoteData.page(app,note,cursor,revision,true,voice,pdf,wav,html,extras,inert)
                :SpaceNoteData.photo(app,note,revision,photo,(int)cursor,voice,pdf,wav,html,extras,inert);
            if(!mayServeNotePhotos(link,ticket,voice,pdf,wav,html,extras,inert))throw new IOException();
            link.send(pack(5,o->{o.writeLong(request);o.writeBoolean(true);o.write(data);}));
        }catch(IOException|RuntimeException unavailable){unavailable(link,request);}
    }
    byte[] readPeerNotePhotos(String peer,long note,long cursor,long revision,String photo)throws IOException{
        return readPeerNotePhotos(peer,note,cursor,revision,photo,false);
    }
    byte[] readPeerNotePhotos(String peer,long note,long cursor,long revision,String photo,boolean voice)throws IOException{
        return readPeerNotePhotos(peer,note,cursor,revision,photo,voice,false);
    }
    byte[] readPeerNotePhotos(String peer,long note,long cursor,long revision,String photo,boolean voice,boolean pdf)throws IOException{
        return readPeerNotePhotos(peer,note,cursor,revision,photo,voice,pdf,false);
    }
    byte[] readPeerNotePhotos(String peer,long note,long cursor,long revision,String photo,boolean voice,boolean pdf,boolean wav)throws IOException{
        return readPeerNotePhotos(peer,note,cursor,revision,photo,voice,pdf,wav,false);
    }
    byte[] readPeerNotePhotos(String peer,long note,long cursor,long revision,String photo,boolean voice,boolean pdf,boolean wav,boolean html)throws IOException{
        return readPeerNotePhotos(peer,note,cursor,revision,photo,voice,pdf,wav,html,false);
    }
    byte[] readPeerNotePhotos(String peer,long note,long cursor,long revision,String photo,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras)throws IOException{
        return readPeerNotePhotos(peer,note,cursor,revision,photo,voice,pdf,wav,html,extras,false);
    }
    byte[] readPeerNotePhotos(String peer,long note,long cursor,long revision,String photo,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert)throws IOException{
        if(pdf&&!supportsNotePdf()||!photo.isEmpty()&&(inert&&(extras||html||pdf||wav)||extras&&(html||pdf||wav)||html&&(pdf||wav)||pdf&&wav))throw new IOException();
        SpaceWire.Link link=best(peer);
        Set<SpaceWire.Link> allowed=inert?offerInertNotes:extras?offerNoteExtras:html?offerNoteHtml:wav?offerNoteWav:pdf?offerNotePdf:voice?offerNoteVoice:offerNotePhotos;
        if(link==null||!allowed.contains(link)||pdf&&!offerNotePdf.contains(link)||wav&&!offerNoteWav.contains(link)
                    ||html&&!offerNoteHtml.contains(link)||extras&&!offerNoteExtras.contains(link)
                ||!noteExchangeAllowed())throw new IOException();
        String ticket=exchangeTicket;long id=ids.incrementAndGet();Request req=new Request(link);
        waiting.put(id,req);
        try{
            if(!link.send(pack(inert?18:extras?17:html?16:wav?15:pdf?14:voice?13:12,o->{
                o.writeLong(id);o.writeLong(note);o.writeLong(cursor);o.writeLong(revision);o.writeUTF(photo);
                if(inert)o.writeByte((pdf?1:0)|(wav?2:0)|(html?4:0)|(extras?8:0));
                else if(extras)o.writeByte((pdf?1:0)|(wav?2:0)|(html?4:0));
                else if(html)o.writeByte((pdf?1:0)|(wav?2:0));else if(wav)o.writeBoolean(pdf);
            })))throw new IOException();
            byte[] page=req.answer.get(8,TimeUnit.SECONDS);
            if(page.length>(photo.isEmpty()?32768:SpaceNotePhoto.CHUNK)||!ticket.equals(exchangeTicket)||!link.active()||link!=best(peer)
                    ||!allowed.contains(link)||pdf&&!offerNotePdf.contains(link)||wav&&!offerNoteWav.contains(link)
                    ||html&&!offerNoteHtml.contains(link)||extras&&!offerNoteExtras.contains(link)
                    ||!noteExchangeAllowed())throw new IOException();
            return page;
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
        catch(ExecutionException|TimeoutException e){throw new IOException(e);}
        finally{waiting.remove(id);}
    }
    private boolean mayServeNotes(SpaceWire.Link link,String ticket,boolean forCopy){
        return ticket.equals(exchangeTicket)&&link.active()&&routes.contains(link)&&link.peer!=null
            &&(forCopy?notesCopiesShared():notesShared());
    }
    private void serveNotes(SpaceWire.Link l,long req,long note,long cursor,long revision,String ticket,boolean forCopy){
        try{
            if(!mayServeNotes(l,ticket,forCopy))throw new IOException();
            byte[] data=SpaceNoteData.page(app,note,cursor,revision);
            if(!mayServeNotes(l,ticket,forCopy))throw new IOException();
            l.send(pack(5,o->{o.writeLong(req);o.writeBoolean(true);o.write(data);}));
        }catch(IOException|RuntimeException unavailable){unavailable(l,req);}
    }
    byte[] readPeerNotes(String peer,long note,long cursor,long revision)throws IOException{
        return readPeerNotePage(peer,note,cursor,revision,false);
    }
    byte[] readPeerNoteCopies(String peer,long note,long cursor,long revision)throws IOException{
        return readPeerNotePage(peer,note,cursor,revision,true);
    }
    private byte[] readPeerNotePage(String peer,long note,long cursor,long revision,boolean forCopy)throws IOException{
        Set<SpaceWire.Link> allowed=forCopy?offerNoteCopies:shareNotes;
        SpaceWire.Link link=best(peer);
        if(link==null||!allowed.contains(link)||!noteExchangeAllowed())throw new IOException();
        String ticket=exchangeTicket;long id=ids.incrementAndGet();Request req=new Request(link);
        waiting.put(id,req);
        try{
            if(!link.send(pack(forCopy?11:10,o->{o.writeLong(id);o.writeLong(note);o.writeLong(cursor);o.writeLong(revision);})))throw new IOException();
            byte[] page=req.answer.get(8,TimeUnit.SECONDS);
            if(page.length>32768||!ticket.equals(exchangeTicket)||!link.active()||link!=best(peer)
                ||!allowed.contains(link)||!noteExchangeAllowed())throw new IOException();
            return page;
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
        catch(ExecutionException|TimeoutException e){throw new IOException(e);}
        finally{waiting.remove(id);}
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
                data=sourceHash(f,()->l.active()&&lanCurrent(f)&&System.nanoTime()-start<TimeUnit.SECONDS.toNanos(f.size>SpaceOffline.LONG_HASH_THRESHOLD?895:175));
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
            byte[] data=req.answer.get(edge==0?(f.size>SpaceOffline.LONG_HASH_THRESHOLD?900:180):20,TimeUnit.SECONDS);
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
                        peerNames.remember(old,peer,name,false,peers.keySet());
                        peers.put(peer,new SpaceCatalog(peer,name,version,list));
                    }
                }
            }
            signal();
        }catch(Exception ignored){}
    }
}
