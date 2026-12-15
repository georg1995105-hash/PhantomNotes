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
    private volatile SpaceCatalog local,shared;
    private volatile boolean ready;
    private volatile SpaceWire wire;
    private volatile String problem="";
    volatile boolean backgroundFailed;
    private SpaceHub(Context c){
        app=c;
        prefs=c.getSharedPreferences("space-v1",Context.MODE_PRIVATE);
        trash=new SpaceTrash(prefs);
        self=prefs.getString("id",SpaceCode.id());
        prefs.edit().putString("id",self).apply();
        local=shared=catalog(Collections.emptyList());ready=trees().isEmpty();
        if(!code().isEmpty())storage.execute(this::restore);
        senders.allowCoreThreadTimeOut(true);
    }
    String self(){return self;}
    String name(){return prefs.getString("name",Build.MODEL);}
    String code(){return prefs.getString("code","");}
    boolean enabled(){return !code().isEmpty()&&prefs.getBoolean("on",true);}
    boolean automatic(){return prefs.getBoolean("auto",false);}
    boolean autoWritable(){
        checkAccess();
        return automatic() && enabled() && prefs.getBoolean("auto-write",false) && SpaceAuto.allowed();
    }
    synchronized void autoWrite(boolean allow){
        prefs.edit().putBoolean("auto-write",allow && automatic() && enabled() && SpaceAuto.allowed()).apply();
        signal();
    }
    synchronized void automatic(boolean on){
        if(on && !SpaceAuto.allowed())return;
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
        if(!automatic()||SpaceAuto.allowed())return;
        synchronized(this){
            if(!automatic()||SpaceAuto.allowed())return;
            prefs.edit().putBoolean("auto",false).putBoolean("auto-write",false).apply();
            generation.incrementAndGet();
            ready=true;problem="";local=shared=catalog(Collections.emptyList());
            announce();signal();
        }
    }
    private void invalidateSources(){
        generation.incrementAndGet();
        ready=true;problem="";local=shared=catalog(Collections.emptyList());
        announce();signal();refresh();
    }
    List<Uri> trees(){
        if(automatic())return SpaceAuto.allowed()?Collections.singletonList(SpaceAuto.ROOT):Collections.emptyList();
        return manualTrees();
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
        disconnect();
        prefs.edit().putBoolean("auto-write",false).remove("auto-request").apply();
        for(String value:new HashSet<>(prefs.getStringSet("write",Collections.emptySet())))writable(Uri.parse(value),false);
        prefs.edit().putString("code",text).putBoolean("on",!text.isEmpty()).apply();
        peers.clear();
        storage.execute(()->cache().delete());
        refresh();
    }
    void pause(boolean pause){
        prefs.edit().putBoolean("on",!pause).apply();
        if(pause)disconnect();
        refresh();
    }
    synchronized void connect(){
        if(enabled()&&wire==null){
            wire=new SpaceWire(app,this,new SpaceCode(code()));wire.start();
        }
    }
    synchronized void disconnect(){
        SpaceWire w=wire;wire=null;
        if(w!=null)w.close();
        routes.clear();transfers.clear();
        signal();
    }
    void listen(Runnable callback){listeners.add(callback);}
    void unlisten(Runnable callback){listeners.remove(callback);}
    private final Runnable notifyListeners=()->{for(Runnable r:listeners)r.run();};
    void signal(){ui.removeCallbacks(notifyListeners);ui.postDelayed(notifyListeners,75);}
    void refresh(){
        if(enabled())SpaceService.ensure(app);
        else SpaceService.stop(app);
        scan();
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
                    try{
                        List<SpaceFile> list=SpaceFiles.scan(app,self,roots);
                        checkAccess();
                        if(generation.get()!=epoch)continue;
                        problem=automatic()&&SpaceAuto.truncated()?"Каталог заполнен. Можно исключить лишние папки.":"";
                        if(!ready||!local.same(list)){
                            SpaceCatalog fresh=catalog(list);
                            synchronized(this){if(generation.get()!=epoch)continue;local=fresh;ready=true;publish();}
                        }
                    }catch(Exception e){
                        checkAccess();
                        if(generation.get()!=epoch)continue;
                        problem=String.valueOf(e.getMessage()).startsWith("Too many")?
                            "Не все файлы поместились в каталог (до 50 000 файлов).":"Проверьте доступ к файлам в «Моих устройствах».";
                    }
                }while(dirty.get());
            }finally{scanning.set(false);signal();if(dirty.get())scan();}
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
        if(scanning.get()&&local.items.isEmpty()&&!trees().isEmpty())return "Обновление файлов…";
        if(!transfers.isEmpty())return "Получаем список файлов…";
        if(!code().isEmpty()&&!enabled())return "Обмен приостановлен";
        if(enabled()&&backgroundFailed)return "Фоновый доступ недоступен. Откройте «Мои устройства».";
        SpaceWire transport=wire;
        if(enabled()&&code().contains("/")&&(transport==null||!transport.connected()))return "Нет связи с ретранслятором · Поиск в локальной сети";
        return "";
    }
    Map<String,String> devices(){
        Map<String,String> result=new LinkedHashMap<>();
        result.put(self,name());
        for(SpaceCatalog peer:peers.values())result.put(peer.device,peer.name);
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
    List<SpaceFile> files(){return collect(false);}
    List<SpaceFile> trashFiles(){return collect(true);}
    private List<SpaceFile> collect(boolean removed){
        checkAccess();
        List<SpaceFile> all=new ArrayList<>();
        for(SpaceFile f:local.items)if(hidden(f)==removed)all.add(f.stamped(stamp(f)));

        for(SpaceCatalog peer:peers.values()){
            boolean live=online(peer.device);
            for(SpaceFile file:peer.items)if(hidden(file)==removed)all.add(file.available(live));
        }
        return all;
    }
    SpaceFile lookup(String device,String id){
        SpaceCatalog cat=self.equals(device)?local:peers.get(device);
        SpaceFile f=cat==null?null:cat.index.get(id);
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
        try{senders.execute(()->{if(l.active())job.run();});}
        catch(RejectedExecutionException ex){l.stop();}
    }
    void greet(SpaceWire.Link l){send(l,()->hello(l));}
    void hello(SpaceWire.Link l){
            checkAccess();
            SpaceCatalog now=shared;
            try{l.send(pack(1,out->{out.writeUTF(self);out.writeUTF(now.name);out.writeUTF(ready?now.version:"00000000000000000000000000000000");}));}
            catch(IOException e){l.stop();}
    }
    private void announce(){for(SpaceWire.Link l:routes)greet(l);signal();}
    void lost(SpaceWire.Link l){
        routes.remove(l);transfers.remove(l);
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
        DataInputStream in=new DataInputStream(new ByteArrayInputStream(data));
        int type=in.readUnsignedByte();
        if(type==1){
            String peer=SpaceCatalog.id(in),name=SpaceCatalog.field(in,128),version=SpaceCatalog.id(in);
            if(self.equals(peer)||l.peer!=null&&!l.peer.equals(peer))throw new IOException();
            synchronized(this){
                if(!l.active())return;
                if(peers.size()>=16&&!peers.containsKey(peer))throw new IOException();
                boolean first=l.peer==null;
                l.peer=peer;l.version=version;l.name=name;routes.add(l);
                if(first)greet(l);
                SpaceCatalog old=peers.get(peer);
                if(old==null)peers.put(peer,new SpaceCatalog(peer,name,"",Collections.emptyList()));
                if(l==best(peer)){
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
                remember();signal();
            }
        }else if(type==4){
            long req=in.readLong();String file=SpaceCatalog.field(in,128);
            long start=in.readLong();int length=in.readInt();
            if(start<0||length<0||length>SpaceFile.BLOCK)throw new IOException();
            send(l,()->respond(l,req,file,start,length));
        }else if(type==5){
            Request req=waiting.get(in.readLong());
            if(req==null||l!=req.link)return;
            if(!in.readBoolean()){req.answer.completeExceptionally(new IOException());return;}
            byte[] bytes=new byte[in.available()];in.readFully(bytes);
            req.answer.complete(bytes);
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
                        ()->l.active()&&System.nanoTime()-start<5_000_000_000L);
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
    private void respond(SpaceWire.Link l,long req,String id,long start,int length){
        checkAccess();
        try{
            SpaceFile file=local.index.get(id);
            if(file==null||hidden(file))throw new IOException();
            byte[] bytes=length==0?SpaceFiles.thumbnail(app,file):SpaceFiles.read(app,file,start,length);
            if(!local.contains(file)||hidden(file)||!l.active())throw new IOException();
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
    byte[] thumbnail(SpaceFile f)throws IOException{return read(f,0,0);}
    byte[] read(SpaceFile f,long off,int len)throws IOException{
        if(hidden(f))throw new IOException();
        if(f.local){
            if(!local.contains(f))throw new IOException();
            return len==0?SpaceFiles.thumbnail(app,f):SpaceFiles.read(app,f,off,len);
        }
        SpaceWire.Link last=null;
        for(int attempt=0;attempt<2;attempt++){
            SpaceWire.Link link=best(f.device);
            if(link==null||link==last)break;
            last=link;
            Request req=new Request(link);long id=ids.incrementAndGet();
            waiting.put(id,req);
            try{
                if(!link.send(pack(4,o->{o.writeLong(id);o.writeUTF(f.id);o.writeLong(off);o.writeInt(len);})))continue;
                byte[] b=req.answer.get(20,TimeUnit.SECONDS);
                if(b.length>(len==0?65536:len)||len>0&&f.size>=0&&b.length!=Math.min(len,f.size-off))throw new IOException();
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
                synchronized(this){if(!old.equals(code()))return;SpaceCatalog prior=peers.get(peer);if(prior==null||prior.version.isEmpty())peers.put(peer,new SpaceCatalog(peer,name,version,list));}
            }
            signal();
        }catch(Exception ignored){}
    }
}
