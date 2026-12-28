package pro.veor.notes;

import android.content.Context;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.net.Uri;
import android.provider.MediaStore.MediaColumns;
import android.content.SharedPreferences;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.lang.reflect.*;
import java.security.*;
import java.nio.file.*;

/** Local synthetic fixtures. Two production hubs with in-memory links, never live credentials or sockets. */
final class SpaceOfflineCheck {
    private static final int BLOCK=SpaceFile.BLOCK;
    private static final byte[] original=new byte[BLOCK*2+125];
    private static final String device=SpaceCode.id();
    private static byte[] digest;
    private static File temp;
    private static void check(boolean yes,String what){if(!yes)throw new AssertionError(what);}
    private static void await(BooleanSupplier done,String what)throws Exception{
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        while(!done.getAsBoolean()){
            if(System.nanoTime()>until)throw new AssertionError(what);Thread.sleep(10);
        }
    }
    private interface IO {void run()throws IOException;}
    private static void rejects(IO action,String why)throws IOException{
        try{action.run();throw new AssertionError(why);}catch(IOException expected){}
    }
    private static SpaceFile entry(long date){
        return new SpaceFile("sample",device,"sample.pdf","application/pdf","folder",original.length,date,null,true);
    }
    private static class Source implements SpaceOffline.Source {
        int ranges;
        public boolean valid(){return true;}
        public byte[] digest(){return digest.clone();}
        public byte[] block(long at,int size)throws IOException{
            ranges++;return Arrays.copyOfRange(original,(int)at,(int)at+size);
        }
    }
    private static void faults()throws Exception{
        SpaceFile f=entry(100);
        Source source=new Source();
        SpaceOffline tiny=new SpaceOffline(new File(temp,"quota"),"test",1000,()->999999999L);
        SpaceOffline low=new SpaceOffline(new File(temp,"low"),"test",SpaceOffline.MAXIMUM,()->SpaceOffline.FULL_RESERVE);
        File bad=new File(temp,"unavailable");Files.write(bad.toPath(),new byte[]{7});
        SpaceOffline unavailable=new SpaceOffline(bad,"test");
        rejects(()->tiny.save(f,source,()->{}),"quota");
        rejects(()->low.save(f,source,()->{}),"reserve");
        rejects(()->unavailable.save(f,source,()->{}),"storage unavailable");
        check(source.ranges==0,"transferred bytes before admission");
        File folder=new File(temp,"vault");
        SpaceOffline cache=new SpaceOffline(folder,"first");
        Source broken=new Source(){
            public byte[] block(long at,int n)throws IOException{
                if(at>=BLOCK)throw new EOFException();return super.block(at,n);
            }
        };
        rejects(()->cache.save(f,broken,()->{}),"partial advertised");
        check(!cache.has(f)&&!cache.syncing(f)&&broken.ranges==1,"partial");
        rejects(()->cache.read(f,0,100),"partial readable");
        SpaceOffline resumed=new SpaceOffline(folder,"first");
        check(resumed.load().isEmpty(),"restart advertised incomplete file");
        resumed.save(f,source,()->{});
        check(source.ranges==2&&resumed.has(f)&&!resumed.has(entry(101)),"bad resume or stale version");
        check(Arrays.equals(Arrays.copyOfRange(original,BLOCK-4,BLOCK+4),resumed.read(f,BLOCK-4,8)),"cross-range read");
        check(new SpaceOffline(folder,"other-group").load().isEmpty(),"different key accepted");
        SpaceOffline restart=new SpaceOffline(folder,"first");
        check(restart.load().size()==1&&restart.has(f)&&Arrays.equals(restart.expectedHash(f),digest),"restart");
        SpaceCatalog bin=new SpaceCatalog(device,"sender",SpaceCode.id(),Collections.singletonList(f.stamped(SpaceCode.id())));
        restart.reconcile(bin);check(!restart.has(f)&&new SpaceOffline(folder,"first").load().isEmpty(),"trash access");
        restart.reconcile(new SpaceCatalog(device,"sender",SpaceCode.id(),Collections.singletonList(f)));
        check(restart.has(f),"restore");
        Source mismatch=new Source(){public byte[] digest(){return new byte[32];}};
        rejects(()->restart.discard(f,mismatch),"unverified eviction");
        check(restart.has(f),"unsafe reclamation");
        File sealed=Objects.requireNonNull(folder.listFiles((d,n)->n.endsWith(".full")))[0];
        File conflict=new File(folder,sealed.getName().replace(".full",".held"));
        check(conflict.mkdir(),"synthetic rename failure");
        Set<String> denied=new HashSet<>();
        restart.quarantine(denied,items->{denied.clear();denied.addAll(items);});
        restart.reconcile(bin);
        check(!denied.isEmpty(),"quarantine failure not recorded");
        SpaceOffline retry=new SpaceOffline(folder,"first");
        retry.quarantine(denied,items->{});
        check(retry.load().isEmpty(),"restart resurrected revoked item");
        restart.reconcile(new SpaceCatalog(device,"sender",SpaceCode.id(),Collections.singletonList(f)));
        check(restart.has(f)&&denied.isEmpty(),"confirmed restore failed");
        try(RandomAccessFile r=new RandomAccessFile(sealed,"rw")){
            long pos=r.length()-3;r.seek(pos);int b=r.readUnsignedByte();r.seek(pos);r.write(b^1);
        }
        rejects(()->restart.read(f,f.size-8,8),"corrupt block accepted");
        check(!restart.has(f),"bad copy still marked ready");
        SpaceFile changed=entry(200);
        rejects(()->restart.save(changed,mismatch,()->{}),"digest mismatch");
        check(!restart.has(changed)&&!restart.has(f),"hash failure visible");
        restart.save(changed,new Source(),()->{});
        restart.discard(changed,new Source());
        check(!restart.has(changed),"reproducible copy not released");
        System.out.println("OK low space, quota, unavailable storage, resume, digest, encryption/key binding, exact version, trash restore, corruption, verified eviction");
    }
    private static void largeVault()throws Exception{
        File dir=new File(temp,"full-vault");
        byte[] emptyHash=MessageDigest.getInstance("SHA-256").digest(new byte[0]);
        Source empty=new Source(){public byte[] digest(){return emptyHash;}};
        SpaceOffline vault=new SpaceOffline(dir,"full",SpaceOffline.MAXIMUM,()->2*SpaceOffline.FULL_RESERVE);
        SpaceFile first=new SpaceFile("zero",device,"проверка.txt","text/plain","Папка",0,101,null,true);
        vault.save(first,empty,()->{});
        check(vault.usage()==SpaceOffline.estimate(first),"wrong preflight for legacy seal");
        for(int i=1;i<=1024;i++){
            SpaceFile f=new SpaceFile("f"+i,device,"file-"+i+".txt","text/plain","folder",0,100,null,true);
            vault.save(f,empty,()->{});
        }
        check(vault.saved().size()==1025&&vault.usage()==1025*4096L,"full mode retained recent cap or bad charge");
        SpaceOffline reboot=new SpaceOffline(dir,"full");
        check(reboot.load().size()==1025&&reboot.has(first),"old and new copies did not survive reboot");
        SpaceOffline restricted=new SpaceOffline(dir,"full",4096,()->Long.MAX_VALUE);
        restricted.load();
        rejects(()->restricted.save(entry(201),new Source(),()->{}),"no deletion on downgrade");
        check(reboot.has(first)&&reboot.usage()==vault.usage(),"mode switch dropped copies");
        SpaceOffline low=new SpaceOffline(new File(temp,"full-low"),"full",SpaceOffline.MAXIMUM,()->SpaceOffline.FULL_RESERVE);
        Source source=new Source();
        rejects(()->low.save(entry(301),source,()->{}),"full reserve");
        check(source.ranges==0,"read into physical reserve");
        System.out.println("OK 1025 files in full mode, legacy header, cold start, quota downgrade, usage and 1 GiB reserve");
    }
    private static void budget()throws Exception{
        long cap=100_000_000_000L,floor=1L<<30;
        check(SpaceOffline.MAXIMUM==cap&&SpaceOffline.FULL_RESERVE==floor,"wrong units");
        // Sparse files; only file lengths are charged. No actual 100 GB allocation.
        File dir=new File(temp,"limit");check(dir.mkdir(),"mkdir");
        SpaceFile small=entry(200);
        long target=(cap/4096)*4096;
        long cost=SpaceOffline.estimate(small);
        for(String suffix:new String[]{".held",".full",".part"}){
            File preexisting=new File(dir,"existing"+suffix);
            try(RandomAccessFile r=new RandomAccessFile(preexisting,"rw")){
                r.setLength(suffix.equals(".held")?target-cost-8192:1);
            }
        }
        SpaceOffline vault=new SpaceOffline(dir,"test",Long.MAX_VALUE,()->floor+cost);
        check(vault.usage()==target-cost,"charged total includes all scratch, full, held");
        Source partial=new Source(){
            public byte[] block(long at,int size)throws IOException{
                if(at==BLOCK) {
                    check(!vault.has(small)&&vault.progress(small)==BLOCK*100L/small.size,"inflight visibility/progress");
                    throw new EOFException();
                }
                return super.block(at,size);
            }
        };
        rejects(()->vault.save(small,partial,()->{}),"partial succeeded");
        check(vault.usage()>target-cost&&vault.usage()<target,"partial charge missing");
        Source retry=new Source();
        vault.save(small,retry,()->{});
        check(vault.has(small)&&vault.usage()==target&&retry.ranges==2&&vault.progress(small)==-1,"resume charged twice");
        Source never=new Source(){public byte[] digest(){throw new AssertionError("digest before admission");}};
        rejects(()->vault.save(entry(201),never,()->{}),"100GB cap");
        rejects(()->vault.save(new SpaceFile("huge",device,"huge.pdf","application/pdf","folder",cap,1,null,true),never,()->{}),"overhead ignored");
        check(vault.usage()==target&&vault.has(small),"existing file lost");
        long[] free={floor+cost};
        SpaceOffline race=new SpaceOffline(new File(temp,"reserve"),"test",cap,()->free[0]);
        Source pressure=new Source(){
            public byte[] block(long at,int size)throws IOException{
                free[0]=floor;return super.block(at,size);
            }
        };
        rejects(()->race.save(small,pressure,()->{}),"wrote below reserve");
        check(!race.has(small)&&race.usage()==4096&&pressure.ranges==1,"disk pressure not rechecked before write");
        System.out.println("PASS 100,000,000,000 bytes incl. charged .full/.part/.held, 1 GiB reserve during I/O, progress + resume.");
    }
    private static void largeAndCancelled()throws Exception{
        File dir=new File(temp,"interrupt-and-resume");
        SpaceOffline vault=new SpaceOffline(dir,"test",100_000_000_000L,()->Long.MAX_VALUE);
        // Preflight only: ensure that the former 64 GiB limit cannot quietly reappear.
        SpaceFile huge=new SpaceFile("preflight",device,"big.pdf","application/pdf","folder",65L<<30,1,null,true);
        boolean[] started={false};
        Source preflight=new Source(){
            public byte[] digest(){started[0]=true;return null;}
        };
        rejects(()->vault.save(huge,preflight,()->{}),"unknown digest");
        check(started[0]&&preflight.ranges==0&&!vault.has(huge),"hidden 64 GiB gate or unverified transfer");
        SpaceFile f=entry(501);
        Source interrupted=new Source(){
            boolean connected=true;
            public boolean valid(){return connected;}
            public byte[] block(long at,int size)throws IOException{
                if(at==BLOCK)connected=false;
                return super.block(at,size);
            }
        };
        rejects(()->vault.save(f,interrupted,()->{}),"stopped peer was published");
        check(interrupted.ranges==2&&!vault.has(f)&&!vault.syncing(f),"stopped peer state");
        Source retry=new Source(){
            public byte[] block(long at,int size)throws IOException{
                if(ranges==0)check(at==BLOCK,"revoked bytes committed");
                check(!vault.has(f)&&vault.progress(f)>=0&&vault.progress(f)<100,"early availability");
                return super.block(at,size);
            }
        };
        vault.save(f,retry,()->{});
        check(vault.has(f)&&retry.ranges==2&&Arrays.equals(digest,vault.expectedHash(f)),"retry after stop");
        System.out.println("PASS >64 GiB admission only, in-block disconnect, explicit resume at last authenticated boundary.");
    }
    /** No external MediaStore. Verify the app's calls, bytes and pending-row lifecycle. */
    private static final class Downloads extends ContentResolver {
        final Uri collection=Uri.parse("content://media/external_primary/downloads");
        final ByteArrayOutputStream data=new ByteArrayOutputStream();
        int inserted,deleted,published;
        boolean noSpace,failPublish,interrupt;
        Runnable beforePublish;
        Uri pending;
        public Uri insert(Uri target,ContentValues values){
            check(pending==null&&target.equals(collection)&&Integer.valueOf(1).equals(values.get(MediaColumns.IS_PENDING))
                &&"Download/".equals(values.get(MediaColumns.RELATIVE_PATH))
                &&"new.pdf".equals(values.get(MediaColumns.DISPLAY_NAME)),"wrong pending destination");
            data.reset();return pending=Uri.parse(collection+"/"+(++inserted));
        }
        public OutputStream openOutputStream(Uri row,String mode){
            check(row.equals(pending)&&"w".equals(mode),"overwriting non-pending row");
            return new OutputStream(){
                public void write(int one){throw new AssertionError();}
                public void close(){if(beforePublish!=null)beforePublish.run();}
                public void write(byte[] b,int at,int len)throws IOException{
                    check(len<=BLOCK,"unbounded output");
                    if(noSpace&&data.size()>0)throw new IOException("ENOSPC");
                    data.write(b,at,len);
                    if(interrupt)Thread.currentThread().interrupt();
                }
            };
        }
        public int update(Uri row,ContentValues values,String selection,String[] args){
            check(row.equals(pending)&&Integer.valueOf(0).equals(values.get(MediaColumns.IS_PENDING))
                &&Arrays.equals(original,data.toByteArray()),"published partial or wrong bytes");
            if(failPublish)return 0;
            pending=null;published++;return 1;
        }
        public int delete(Uri row,String selection,String[] args){
            check(row.equals(pending),"removed an unrelated file");
            pending=null;deleted++;return 1;
        }
    }
    private static void export(SpaceHub hub,SpaceFile remote,SpaceFile missing,Downloads downloads)throws Exception{
        int group=hub.session();
        check(!hub.online(remote.device)&&SpaceFiles.canDownload(hub,remote)&&!SpaceFiles.canDownload(hub,missing),"download gating");
        int api=android.os.Build.VERSION.SDK_INT;
        try{
            android.os.Build.VERSION.SDK_INT=28;
            check(!SpaceFiles.canDownload(hub,remote),"pre-MediaStore download");
            android.os.Build.VERSION.SDK_INT=29;
            check(!SpaceFiles.canDownload(hub,remote),"legacy write without grant");
        }finally{android.os.Build.VERSION.SDK_INT=api;}
        rejects(()->SpaceFiles.saveOffline(hub,missing,group,downloads.collection),"metadata exported");
        rejects(()->SpaceFiles.saveOffline(hub,remote,group+1,downloads.collection),"stale group");
        check(downloads.inserted==0,"created invalid entry");
        downloads.noSpace=true;
        rejects(()->SpaceFiles.saveOffline(hub,remote,group,downloads.collection),"ENOSPC success");
        downloads.noSpace=false;downloads.failPublish=true;
        rejects(()->SpaceFiles.saveOffline(hub,remote,group,downloads.collection),"failed publish success");
        downloads.failPublish=false;downloads.interrupt=true;
        try{rejects(()->SpaceFiles.saveOffline(hub,remote,group,downloads.collection),"interruption success");}
        finally{Thread.interrupted();downloads.interrupt=false;}
        check(downloads.pending==null&&downloads.published==0&&downloads.deleted==3,"leaked failed rows");
        SpaceFiles.saveOffline(hub,remote,group,downloads.collection);
        check(downloads.pending==null&&downloads.published==1&&downloads.inserted==4&&hub.cached(remote),"export failed");
        System.out.println("OK cold offline download: byte-exact new row, uncached/old session refused, ENOSPC, cancel, publication failure cleaned");
    }
    private static final class TestContext extends Context {
        final Downloads downloads=new Downloads();
        public ContentResolver getContentResolver(){return downloads;}
        final SharedPreferences prefs=new SharedPreferences();
        final File shared,internal;
        TestContext(String title,String code,boolean sharing){
            shared=new File(temp,title+"-volume");internal=new File(temp,title+"-private");
            check(shared.mkdirs()&&internal.mkdirs(),"test dirs");
            prefs.edit().putString("name",title).putString("code",code).putBoolean("auto",sharing).apply();
        }
        public File getCacheDir(){return internal;}
        public File getNoBackupFilesDir(){return internal;}
        public SharedPreferences getSharedPreferences(String name,int flags){return prefs;}
        public <T> T getSystemService(Class<T> c){
            return c.cast(new StorageManager(new StorageVolume(shared)));
        }
    }
    private static SpaceHub newHub(Context context)throws Exception{
        Constructor<SpaceHub> c=SpaceHub.class.getDeclaredConstructor(Context.class);
        c.setAccessible(true);return c.newInstance(context);
    }
    private static void paired()throws Exception{
        String code=SpaceCode.fresh();
        TestContext a=new TestContext("sender",code,true),b=new TestContext("receiver",code,false);
        File document=new File(a.shared,"new.pdf");
        Files.write(document.toPath(),original);
        SpaceHub sender=SpaceHub.get(a),receiver=newHub(b);
        sender.scan();
        await(()->sender.files().size()==1,"sender scan");
        SpaceWire.Link toReceiver=new SpaceWire.Link(),toSender=new SpaceWire.Link();
        // The real transport sends the hub hello on both links, before either endpoint
        // reads application frames. A direct, reentrant in-memory callback must not
        // deliver a later catalog request ahead of the other endpoint's initial hello.
        SpaceWire.Link unopened=new SpaceWire.Link();
        ByteArrayOutputStream requestBytes=new ByteArrayOutputStream();
        try(DataOutputStream frame=new DataOutputStream(requestBytes)){
            frame.writeByte(2);frame.writeUTF("00000000000000000000000000000000");frame.writeInt(0);
        }
        try{sender.message(unopened,requestBytes.toByteArray());throw new AssertionError("unannounced catalog request accepted");}
        catch(IOException expected){check(unopened.peer==null&&unopened.sent.isEmpty(),"unannounced catalog exposed data");}
        byte[][] greetings=new byte[2][];
        toReceiver.target=data->{check(greetings[0]==null&&data.length>1&&data[0]==1,"initial source hello");greetings[0]=data.clone();};
        toSender.target=data->{check(greetings[1]==null&&data.length>1&&data[0]==1,"initial receiver hello");greetings[1]=data.clone();};
        sender.hello(toReceiver);receiver.hello(toSender);
        check(greetings[0]!=null&&greetings[1]!=null,"both production hub greetings required");
        CountDownLatch started=new CountDownLatch(1);
        Runnable opening=()->{try{check(started.await(5,TimeUnit.SECONDS),"initial greetings not delivered");}
            catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}};
        toReceiver.target=data->{opening.run();receiver.message(toSender,data);};
        toSender.target=data->{opening.run();sender.message(toReceiver,data);};
        try{receiver.message(toSender,greetings[0]);sender.message(toReceiver,greetings[1]);}
        finally{started.countDown();}
        System.out.println("PASS: both genuine hub greetings precede normal concurrent catalog requests; unannounced catalog denied");
        await(()->receiver.files().size()==1,"missing remote file");
        SpaceFile remote=receiver.files().get(0);
        waitFor(receiver,"storage");waitMirror(receiver);
        check(!receiver.cached(remote)&&!remote.local&&toSender.sent.stream().noneMatch(m->m[0]==4||m[0]==9),"silent download");
        check(!receiver.download(remote,receiver.session()+1),"stale UI request accepted");
        check(receiver.download(remote,receiver.session()),"download request rejected");
        waitMirror(receiver);
        check(receiver.cached(remote)&&Arrays.equals(receiver.expectedHash(remote),digest),"wrong source digest");
        check(receiver.files().size()==1&&b.shared.list().length==0,"duplicate or gallery export");
        File big=new File(a.shared,"large.pdf");
        Files.write(big.toPath(),new byte[1200000]);
        for(int i=0;i<17;i++)Files.write(new File(a.shared,"tiny-"+i+".txt").toPath(),new byte[]{(byte)i});
        sender.scan();
        await(()->receiver.files().size()==19,"missing new files");
        waitFor(receiver,"storage");
        check(receiver.offlineFiles().size()==1,"new files silently copied");
        SpaceFile large=receiver.files().stream().filter(f->f.name.equals("large.pdf")).findFirst().get();
        check(receiver.available(large)&&receiver.availability(large).equals("Только по сети"),"remote label");
        for(SpaceFile f:receiver.files())if(f!=large&&!f.name.equals(large.name)&&!receiver.cached(f))
            check(receiver.download(f,receiver.session()),"explicit download rejected");
        waitMirror(receiver);
        check(receiver.offlineFiles().size()==18&&!receiver.cached(large),"downloaded an unselected file");
        check(receiver.download(large,receiver.session()),"large file request");waitMirror(receiver);
        check(receiver.offlineFiles().size()==19&&receiver.cached(large),"explicit large file failed");
        receiver.discard(large);waitMirror(receiver);
        check(!receiver.cached(large)&&receiver.offlineFiles().size()==18,"discarded copy recreated");

        int linked=receiver.session();
        String notice=receiver.exchangeTicket();
        int starts=SpaceService.starts;
        check(receiver.disableExchange(null)==0&&receiver.disableExchange("stale")==0&&receiver.enabled(),"foreign notification");
        int stops=SpaceService.stops;
        check(receiver.disableExchange(notice)==1&&!receiver.enabled()&&SpaceService.stops>stops,"OFF not saved/stopped");
        check(!receiver.prefs.getBoolean("on",true)&&receiver.session()==linked&&receiver.code().equals(code)
            &&receiver.cached(remote)&&!receiver.online(remote.device),"OFF removed copies, mode or pairing");
        check(Arrays.equals(receiver.read(remote,0,256),Arrays.copyOf(original,256)),"OFF broke saved file");
        int traffic=toReceiver.sent.size()+toSender.sent.size();
        receiver.hello(toSender);sender.hello(toReceiver);
        check(traffic+1==toReceiver.sent.size()+toSender.sent.size()&&!receiver.online(remote.device),"paused exchange accepted traffic");
        receiver.refresh();receiver.connect();
        check(SpaceService.starts==starts&&!receiver.enabled(),"refresh restarted explicitly stopped exchange");
        SpaceHub stoppedRestart=newHub(b);waitFor(stoppedRestart,"storage");
        check(!stoppedRestart.enabled()&&stoppedRestart.cached(remote)&&stoppedRestart.code().equals(code),"cold OFF not retained");
        receiver.prefs.failNextCommit=true;
        check(!receiver.exchange(true)&&!receiver.enabled()&&SpaceService.starts==starts,"failed enable started service");
        check(receiver.exchange(true)&&receiver.enabled()&&SpaceService.starts>starts,"explicit reenable failed");
        check(receiver.disableExchange(notice)==0&&receiver.enabled(),"old notification paused new exchange");
        receiver.prefs.failNextCommit=true;
        check(receiver.disableExchange(receiver.exchangeTicket())==-1&&!receiver.enabled()&&receiver.cached(remote),"failed OFF commit kept connection or erased copied data");
        check(receiver.exchange(true)&&receiver.enabled(),"manual reenable after failed save");
        System.out.println("PASS exchange OFF action: private scope ticket, no stale action after reenable, no automatic restart, cached bytes and pairing kept.");

        toSender.active=toReceiver.active=false;
        receiver.lost(toSender);sender.lost(toReceiver);
        check(!receiver.available(large)&&receiver.availability(large).equals("Не в сети"),"metadata claimed as original");
        SpaceUiCatalog saved=new SpaceUiCatalog(receiver.offlineFiles(),remote.device,SpaceUiCatalog.SAVED,SpaceUiCatalog.ALL,null,null,"",0);
        check(saved.count()==18&&saved.files.stream().noneMatch(f->f.online||!receiver.available(f)),"offline filter");
        waitFor(receiver,"storage");
        SpaceHub restart=newHub(b);waitFor(restart,"storage");
        check(restart.offlineFiles().size()==18&&!restart.available(large),"restart lost state");
        check(new File(b.internal,"space-catalog-v2").delete(),"no metadata");
        SpaceHub evicted=newHub(b);waitFor(evicted,"storage");
        check(evicted.files().size()==18&&evicted.cached(remote)&&!evicted.available(large),"eviction lost complete copies");
        check(Arrays.equals(Arrays.copyOfRange(original,1,100),evicted.read(remote,1,99)),"recovered read mismatch");
        export(evicted,remote,large,b.downloads);
        check(!receiver.online(remote.device)&&!receiver.lookup(remote.device,remote.id).online,"pretending source online");
        check(receiver.available(remote)&&"Доступно без сети".equals(receiver.availability(remote)),"saved original unavailable");
        check(receiver.manage(remote,1,"",code)==5,"offline delete appeared successful");
        rejects(()->receiver.discard(remote),"discard without live proof");
        // Exercise the real .stream() path as the receiver after the source disconnected.
        Field field=SpaceHub.class.getDeclaredField("instance");field.setAccessible(true);field.set(null,receiver);
        try(InputStream in=remote.stream(b);ByteArrayOutputStream out=new ByteArrayOutputStream()){
            SpaceFiles.copy(in,out,remote.size);
            check(Arrays.equals(digest,MessageDigest.getInstance("SHA-256").digest(out.toByteArray())),"offline SHA-256");
        }
        try(InputStream in=remote.stream(b)){
            check(in.read()==(original[0]&255),"first byte");
            b.downloads.beforePublish=()->receiver.change("");
            rejects(()->SpaceFiles.saveOffline(receiver,remote,receiver.session(),b.downloads.collection),"group revoked before publish");
            check(b.downloads.pending==null&&b.downloads.deleted==4&&b.downloads.published==1,"published after revoke");
            rejects(in::read,"retained in-memory read after group revoke");
        }
        check(!receiver.available(remote)&&receiver.offlineFiles().isEmpty(),"unpair did not revoke");
        check(Arrays.equals(original,Files.readAllBytes(document.toPath())),"source mutated");
        receiver.change(SpaceCode.fresh());String formerGroup=receiver.exchangeTicket();
        receiver.change(SpaceCode.fresh());
        check(receiver.enabled()&&receiver.disableExchange(formerGroup)==0&&receiver.enabled(),"old group notification stopped replacement group");
        System.out.println("OK two linked SpaceHubs: opt-in only, no automatic relay, unseen file copied, source offline, byte-exact read/share stream, no gallery duplicates, no queued deletion, access revoked");
    }
    private static void manualOnly()throws Exception{
        String code=SpaceCode.fresh();
        TestContext a=new TestContext("recent-sender",code,true),b=new TestContext("recent-receiver",code,false);
        b.prefs.edit().putBoolean("copy-here",true).putInt("copy-all-limit",16000000).putInt("copy-limit",512).apply();
        long date=1_700_000_000_000L;
        for(int i=0;i<20;i++){
            Path p=a.shared.toPath().resolve("fixture-"+i+".txt");
            Files.write(p,new byte[]{(byte)i});
            Files.setLastModifiedTime(p,java.nio.file.attribute.FileTime.fromMillis(date));
        }
        SpaceHub sender=SpaceHub.get(a),receiver=newHub(b);
        sender.scan();await(()->sender.files().size()==20,"first source catalog");
        SpaceWire.Link toReceiver=new SpaceWire.Link(),toSender=new SpaceWire.Link();
        toReceiver.target=data->receiver.message(toSender,data);
        toSender.target=data->sender.message(toReceiver,data);
        sender.hello(toReceiver);
        await(()->receiver.files().size()==20,"nearby index did not discover full source");
        waitFor(receiver,"storage");waitMirror(receiver);
        check(receiver.offlineFiles().isEmpty()&&toSender.sent.stream().noneMatch(m->m[0]==4||m[0]==9),
            "discovery silently downloads before receiver opted in");
        SpaceFile one=receiver.files().get(0);
        // Keep the worker suspended briefly: repeated tap must enqueue once,
        // and a request queued before OFF/ON may not revive itself.
        Field field=SpaceHub.class.getDeclaredField("mirroring");field.setAccessible(true);
        CountDownLatch gate=new CountDownLatch(1);
        ((ExecutorService)field.get(receiver)).submit(()->{gate.await(5,TimeUnit.SECONDS);return null;});
        check(receiver.download(one,receiver.session())&&receiver.download(one,receiver.session())&&receiver.saving(one),"queue or duplicate");
        receiver.exchange(false);receiver.exchange(true);
        gate.countDown();waitMirror(receiver);
        check(receiver.offlineFiles().isEmpty()&&!receiver.saving(one),"queued job survived OFF");
        sender.hello(toReceiver);await(()->receiver.available(one),"reconnect");
        toSender.target=message->{if(message[0]==9)throw new IllegalStateException("synthetic transport loss");sender.message(toReceiver,message);};
        check(receiver.download(one,receiver.session()),"failure fixture");waitMirror(receiver);
        check(receiver.downloadFailed(one)&&!receiver.saving(one)&&!receiver.cached(one),"failure not retryable");
        toSender.target=data->sender.message(toReceiver,data);
        check(receiver.download(one,receiver.session()),"manual retry");waitMirror(receiver);
        check(receiver.cached(one)&&!receiver.downloadFailed(one)&&receiver.offlineFiles().size()==1,"retry lost state or backfilled");
        Path newer=a.shared.toPath().resolve("newer.txt");
        byte[] data={9,8,7,6,5};
        Files.write(newer,data);
        Files.setLastModifiedTime(newer,java.nio.file.attribute.FileTime.fromMillis(date+2000));
        sender.scan();
        await(()->receiver.files().size()==21,"new nearby file didn't propagate by catalog update");
        SpaceFile added=receiver.files().stream().filter(f->f.name.equals("newer.txt")).findFirst().get();
        waitMirror(receiver);
        check(receiver.offlineFiles().size()==1&&!receiver.cached(added)&&receiver.cached(one),"new arrivals automatically downloaded");
        check(receiver.download(added,receiver.session()),"new file request");waitMirror(receiver);
        check(receiver.offlineFiles().size()==2&&Arrays.equals(data,receiver.read(added,0,data.length)),"new arrival wrong bytes");
        check(receiver.exchange(false),"receiver master OFF didn't persist");
        toReceiver.active=false;toSender.active=false;
        sender.lost(toReceiver);receiver.lost(toSender);
        Path noRoute=a.shared.toPath().resolve("created-while-receiver-off.txt");
        Files.write(noRoute,new byte[]{4});sender.scan();
        await(()->sender.files().size()==22,"local source no longer sees file");
        waitMirror(receiver);
        check(!receiver.enabled()&&receiver.files().size()==21&&receiver.offlineFiles().size()==2
            &&Files.exists(newer)&&Arrays.equals(data,receiver.read(added,0,data.length)),
            "OFF resumed, deleted an original, or lost prior offline bytes");
        Field instance=SpaceHub.class.getDeclaredField("instance");instance.setAccessible(true);instance.set(null,null);
        System.out.println("PASS no automatic copying despite legacy settings, dedup, queued OFF/ON, failure + retry, new file opt-in, durable OFF.");
    }
    private static void waitMirror(SpaceHub hub)throws Exception{
        waitFor(hub,"mirroring");
    }
    private static void waitFor(SpaceHub hub,String field)throws Exception{
        Field f=SpaceHub.class.getDeclaredField(field);f.setAccessible(true);
        ((ExecutorService)f.get(hub)).submit(()->{}).get(5,TimeUnit.SECONDS);
    }
    public static void main(String[] args){
        try{
            temp=new File(args[0]);
            new Random(523L).nextBytes(original);
            digest=MessageDigest.getInstance("SHA-256").digest(original);
            faults();largeVault();budget();largeAndCancelled();manualOnly();paired();
            System.exit(0);
        }catch(Throwable failure){failure.printStackTrace();System.exit(1);}
    }
}
