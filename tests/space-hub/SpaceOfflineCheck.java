package pro.veor.notes;

import android.content.Context;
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
        SpaceOffline low=new SpaceOffline(new File(temp,"low"),"test",SpaceOffline.LIMIT,()->SpaceOffline.RESERVE);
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
        SpaceOffline vault=new SpaceOffline(dir,"full",SpaceOffline.LIMIT,()->2*SpaceOffline.FULL_RESERVE);
        SpaceFile first=new SpaceFile("zero",device,"проверка.txt","text/plain","Папка",0,101,null,true);
        vault.save(first,empty,()->{});
        check(vault.usage()==SpaceOffline.estimate(first),"wrong preflight for legacy seal");
        // Preserve the same on-disk generation and authenticated v1 header on mode switch.
        vault.fullQuota(16384);
        for(int i=1;i<=1024;i++){
            SpaceFile f=new SpaceFile("f"+i,device,"file-"+i+".txt","text/plain","folder",0,100,null,true);
            vault.save(f,empty,()->{});
        }
        check(vault.saved().size()==1025&&vault.usage()==1025*4096L,"full mode retained recent cap or bad charge");
        SpaceOffline reboot=new SpaceOffline(dir,"full");
        check(reboot.load().size()==1025&&reboot.has(first),"old and new copies did not survive reboot");
        reboot.quota(SpaceOffline.LIMIT);
        rejects(()->reboot.save(entry(201),new Source(),()->{}),"recent mode cap");
        check(reboot.has(first)&&reboot.usage()==vault.usage(),"mode switch dropped copies");
        SpaceOffline low=new SpaceOffline(new File(temp,"full-low"),"full",SpaceOffline.LIMIT,()->SpaceOffline.FULL_RESERVE);
        low.fullQuota(32768);
        Source source=new Source();
        rejects(()->low.save(entry(301),source,()->{}),"full reserve");
        check(source.ranges==0,"read into physical reserve");
        System.out.println("OK 1025 files in full mode, legacy header, cold start, quota downgrade, usage and 1 GiB reserve");
    }
    private static final class TestContext extends Context {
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
        toReceiver.other=data->receiver.message(toSender,data);
        toSender.other=data->sender.message(toReceiver,data);
        sender.hello(toReceiver);
        await(()->receiver.files().size()==1,"missing remote file");
        SpaceFile remote=receiver.files().get(0);
        check(!receiver.autoCopies()&&!receiver.cached(remote)&&!remote.local,"silent download");
        check(receiver.copyMiB()==512,"default quota");
        receiver.copyLimit(2048);check(receiver.copyMiB()==2048,"2 GiB preference");
        receiver.copyLimit(8192);check(receiver.copyMiB()==8192,"8 GiB preference");
        receiver.copyLimit(512);
        toSender.direct=false;
        receiver.autoCopies(true);
        waitMirror(receiver);
        check(!receiver.cached(remote)&&toSender.sent.stream().noneMatch(m->m[0]==4||m[0]==9),"auto copy used internet relay");
        toSender.direct=true;
        receiver.scheduleCopies();
        await(()->receiver.cached(remote),"mirror failed");
        check(Arrays.equals(receiver.expectedHash(remote),digest),"wrong source digest");
        check(receiver.files().size()==1&&b.shared.list().length==0,"duplicate or gallery export");
        receiver.autoCopies(false);
        check(!receiver.allCopies()&&receiver.available(remote),"mode change lost copy");
        File big=new File(a.shared,"large.pdf");
        Files.write(big.toPath(),new byte[1200000]);
        for(int i=0;i<17;i++)Files.write(new File(a.shared,"tiny-"+i+".txt").toPath(),new byte[]{(byte)i});
        sender.scan();
        await(()->receiver.files().size()==19,"missing new files");
        waitFor(receiver,"storage");
        check(receiver.offlineFiles().size()==1,"new files silently copied");
        SpaceFile large=receiver.files().stream().filter(f->f.name.equals("large.pdf")).findFirst().get();
        check(receiver.available(large)&&receiver.availability(large).equals("Только по сети"),"remote label");
        toSender.direct=false;
        int n=toSender.sent.size();
        receiver.allCopies(1);waitMirror(receiver);
        check(receiver.allCopies()&&receiver.offlineFiles().size()==1&&
            toSender.sent.subList(n,toSender.sent.size()).stream().noneMatch(m->m[0]==4||m[0]==9),"full mirror used relay");
        toSender.direct=true;
        receiver.scheduleCopies();waitMirror(receiver);
        check(receiver.offlineFiles().size()==18&&!receiver.cached(large),"limited mode starved smaller files");
        Method measure=SpaceHub.class.getDeclaredMethod("plan");measure.setAccessible(true);
        SpaceHub.CopyPlan estimate=(SpaceHub.CopyPlan)measure.invoke(receiver);
        check(estimate.total==19&&estimate.ready==18&&estimate.remaining==SpaceOffline.estimate(large)
            &&estimate.remaining>large.size&&estimate.used==SpaceOffline.estimate(remote)+17*4096,"preflight/progress mismatch");
        receiver.allCopies(16384);waitMirror(receiver);
        check(receiver.offlineFiles().size()==19&&receiver.cached(large),"all mode missed old/large file");
        receiver.discard(large);receiver.scheduleCopies();waitMirror(receiver);
        check(!receiver.cached(large)&&receiver.offlineFiles().size()==18,"discarded copy recreated");
        toSender.active=toReceiver.active=false;
        receiver.lost(toSender);sender.lost(toReceiver);
        check(!receiver.available(large)&&receiver.availability(large).equals("Нет копии"),"metadata claimed as original");
        SpaceUiCatalog saved=new SpaceUiCatalog(receiver.offlineFiles(),remote.device,SpaceUiCatalog.SAVED,SpaceUiCatalog.ALL,null,null,"",0);
        check(saved.count()==18&&saved.files.stream().noneMatch(f->f.online||!receiver.available(f)),"offline filter");
        waitFor(receiver,"storage");
        SpaceHub restart=newHub(b);waitFor(restart,"storage");
        check(restart.allCopies()&&restart.offlineFiles().size()==18&&!restart.available(large),"restart lost state");
        check(new File(b.internal,"space-catalog-v2").delete(),"no metadata");
        SpaceHub evicted=newHub(b);waitFor(evicted,"storage");
        check(evicted.files().size()==18&&evicted.cached(remote)&&!evicted.available(large),"eviction lost complete copies");
        check(Arrays.equals(Arrays.copyOfRange(original,1,100),evicted.read(remote,1,99)),"recovered read mismatch");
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
            receiver.change("");
            rejects(in::read,"retained in-memory read after group revoke");
        }
        check(!receiver.available(remote)&&!receiver.autoCopies()&&!receiver.allCopies()&&receiver.offlineFiles().isEmpty(),"unpair did not revoke");
        check(Arrays.equals(original,Files.readAllBytes(document.toPath())),"source mutated");
        System.out.println("OK two linked SpaceHubs: opt-in only, no automatic relay, unseen file copied, source offline, byte-exact read/share stream, no gallery duplicates, no queued deletion, access revoked");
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
            faults();largeVault();paired();
            System.exit(0);
        }catch(Throwable failure){failure.printStackTrace();System.exit(1);}
    }
}
