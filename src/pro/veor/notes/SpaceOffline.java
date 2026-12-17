package pro.veor.notes;

import java.io.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * An explicitly authorised receiver's private, bounded cache. Never a source directory.
 * Each block has its own nonce and is bound to the exact version, digest and offset.
 * A .part, even of the expected length, is never available to a reader.
 */
final class SpaceOffline {
    // Decimal 100 GB, physical free-space reserve of 1 GiB. Never read a legacy
    // "recent"/"all" preference as either consent or a storage entitlement.
    static final long MAXIMUM=100_000_000_000L, FULL_RESERVE=1L<<30;
    static final long LONG_HASH_THRESHOLD=8L<<30;
    static final class NoSpace extends IOException {
        NoSpace(String message){super(message);}
    }
    private static final int BLOCK=SpaceFile.BLOCK, OVERHEAD=12+16, HEADER_LIMIT=16384;
    private static final String FULL=".full", PART=".part", HELD=".held";
    interface Source {
        byte[] digest() throws IOException;
        byte[] block(long offset,int count) throws IOException;
        boolean valid();
    }
    private final File dir;
    private final SecretKeySpec key;
    private final long quota;
    private volatile long charged=-1;
    private final LongSupplier usable;
    private volatile boolean closed;
    private final Map<String,Entry> ready=new ConcurrentHashMap<>();
    private final Map<String,Entry> held=new ConcurrentHashMap<>();
    private static final class Progress { volatile long done; }
    private final Map<String,Progress> active=new ConcurrentHashMap<>();
    private final Object writer=new Object();
    // If a volume refuses an atomic quarantine rename, remember the deny-list separately
    // so clearing Android's normal catalogue cache cannot revive a revoked file.
    private final Set<String> blocked=ConcurrentHashMap.newKeySet();
    private java.util.function.Consumer<Set<String>> storeBlocked=entries->{};
    void quarantine(Set<String> entries,java.util.function.Consumer<Set<String>> persist){
        blocked.addAll(entries);storeBlocked=persist;
    }

    SpaceOffline(File dir,String secret){
        this(dir,secret,MAXIMUM,dir::getUsableSpace);
    }
    SpaceOffline(File dir,String secret,long quota,LongSupplier usable){
        this.dir=dir;
        this.key=new SecretKeySpec(SpaceCode.digest("notes-private-copies-v1:"+secret),"AES");
        this.quota=Math.min(MAXIMUM,Math.max(0,quota));
        this.usable=usable;
    }
    private static String identity(SpaceFile f){
        return f.device+":"+f.id+":"+f.size+":"+f.date;
    }
    private static String token(SpaceFile f){return SpaceCode.hex(SpaceCode.digest(identity(f)));}
    private static boolean same(SpaceFile a,SpaceFile b){
        return a!=null&&!b.local&&identity(a).equals(identity(b))&&a.name.equals(b.name)
                &&a.mime.equals(b.mime)&&a.path.equals(b.path);
    }
    private static final class Entry {
        final SpaceFile file;
        final byte[] hash;
        final String token,aad;
        final int header;
        final long length;
        Entry(SpaceFile f,byte[] hash,String token,int header){
            this.file=f;this.hash=hash;this.token=token;this.header=header;
            aad=token+":"+SpaceCode.hex(hash)+":";
            length=header+f.size+((f.size+BLOCK-1)/BLOCK)*OVERHEAD;
        }
    }
    // Admission and status checks called by UI never hit the file system.
    boolean has(SpaceFile f){
        if(closed||f.local||ready.isEmpty()||!f.binStamp.isEmpty())return false;
        Entry e=ready.get(identity(f));
        return e!=null&&same(e.file,f);
    }
    // Only complete, authenticated files. Never enumerate the filesystem on each refresh.
    List<SpaceFile> saved(){
        List<SpaceFile> files=new ArrayList<>(ready.size());
        for(Entry entry:ready.values())if(has(entry.file))files.add(entry.file);
        return files;
    }
    byte[] expectedHash(SpaceFile f)throws IOException{
        Entry e=ready.get(identity(f));
        if(e==null||!has(f))throw new IOException("Сначала сохраните файл");
        return e.hash.clone();
    }
    boolean syncing(SpaceFile f){return !closed&&!active.isEmpty()&&active.containsKey(identity(f));}
    // Replayed blocks are counted only after authentication. The last 1% belongs to
    // the digest, fd sync, atomic rename and publication of the exact version.
    int progress(SpaceFile f){
        Progress progress=closed?null:active.get(identity(f));
        if(progress==null)return -1;
        return f.size<=0?0:(int)Math.min(99,progress.done*100/f.size);
    }
    private static long charge(long bytes){
        return bytes>Long.MAX_VALUE-4095?Long.MAX_VALUE:Math.max(4096L,((bytes+4095)/4096)*4096);
    }
    // DataOutputStream.writeUTF includes a 2-byte prefix and uses modified UTF-8.
    private static int utfBytes(String value){
        int n=2;
        for(int i=0;i<value.length();i++){
            char c=value.charAt(i);
            n+=c>0&&c<=127?1:c<=2047?2:3;
        }
        return n;
    }
    static long estimate(SpaceFile f){
        long header=4+OVERHEAD+32+16+utfBytes(f.device)+utfBytes(f.id)+utfBytes(f.name)
                +utfBytes(f.path)+utfBytes(f.mime)+utfBytes(f.binStamp);
        return charge(header+f.size+((f.size+BLOCK-1)/BLOCK)*OVERHEAD);
    }
    private static long charge(File f){return f.exists()?charge(f.length()):0;}
    // Count .held, .part and .full once. The only writer then accounts for each
    // mutation, including a failed/resumable transfer. Quarantine renames cost zero.
    private void measure()throws IOException{
        if(charged>=0)return;
        File[] files=dir.listFiles();
        if(files==null)throw new IOException("Хранилище недоступно");
        long used=0;
        for(File f:files) {
            long cost=charge(f.length());
            if(Long.MAX_VALUE-used<cost)throw new IOException("Хранилище недоступно");
            used+=cost;
        }
        charged=used;
    }
    long usage(){
        long used=charged;
        if(used>=0)return used; // no waiting for a large live transfer
        synchronized(writer){
            if(dir.isDirectory())try{measure();}catch(IOException ignored){}
            return Math.max(0,charged);
        }
    }
    private byte[] crypt(boolean encrypt,String aad,byte[] bytes)throws IOException{
        if(!encrypt&&bytes.length<OVERHEAD)throw new IOException("Повреждённая копия");
        try{
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            byte[] iv=encrypt?SpaceCode.random(12):Arrays.copyOf(bytes,12);
            c.init(encrypt?Cipher.ENCRYPT_MODE:Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,iv));
            c.updateAAD(SpaceCode.utf("space-copy-1:"+aad));
            if(!encrypt)return c.doFinal(bytes,12,bytes.length-12);
            byte[] out=Arrays.copyOf(iv,bytes.length+OVERHEAD);
            c.doFinal(bytes,0,bytes.length,out,12);return out;
        }catch(GeneralSecurityException ex){throw new IOException("Проверка копии не пройдена",ex);}
    }
    private byte[] header(SpaceFile f,String name,byte[] digest)throws IOException{
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(data)){
            out.writeUTF(f.device);
            SpaceCatalog.write(out,f);
            out.write(digest);
        }
        byte[] encrypted=crypt(true,name,data.toByteArray());
        if(encrypted.length>HEADER_LIMIT)throw new IOException("Слишком длинное имя");
        return encrypted;
    }
    private Entry parse(RandomAccessFile in,String name)throws IOException{
        int size=in.readInt();
        if(size<OVERHEAD||size>HEADER_LIMIT)throw new IOException("Повреждён заголовок");
        byte[] payload=new byte[size];in.readFully(payload);
        try(DataInputStream data=new DataInputStream(new ByteArrayInputStream(crypt(false,name,payload)))){
            SpaceFile f=SpaceCatalog.read(data,SpaceCatalog.id(data));
            byte[] hash=new byte[32];data.readFully(hash);
            if(f.size<0||f.size>MAXIMUM||data.available()!=0||!f.binStamp.isEmpty()||!name.equals(token(f)))
                throw new IOException("Неверная версия");
            return new Entry(f,hash,name,4+size);
        }
    }
    // Read only small authenticated headers at startup. Ranges are authenticated again on use.
    List<SpaceFile> load(){
        List<SpaceFile> recovered=new ArrayList<>();
        synchronized(writer){
            File[] files=dir.listFiles();
            if(files==null||closed)return recovered;
            for(File file:files){
                String n=file.getName();
                if(!n.matches("[0-9a-f]{64}\\.(full|held)"))continue;
                try(RandomAccessFile in=new RandomAccessFile(file,"r")){
                    Entry e=parse(in,n.substring(0,64));
                    if(in.length()!=e.length||closed)continue;
                    if(n.endsWith(HELD)||blocked.contains(e.token))held.put(identity(e.file),e);
                    else{ready.put(identity(e.file),e);recovered.add(e.file);}
                }catch(IOException|RuntimeException ignored){}
            }
        }
        return recovered;
    }
    // Never reclaim an original or the last completed copy because a peer disappeared.
    // Hide a revoked or trashed version even if Android later drops the ordinary catalogue.
    void reconcile(SpaceCatalog peer){
        if(closed)return;
        for(Entry e:ready.values())if(peer.device.equals(e.file.device)){
            SpaceFile now=peer.index.get(e.file.id);
            if(same(now,e.file)&&now.binStamp.isEmpty())continue;
            String id=identity(e.file);
            if(ready.remove(id,e)){
                held.put(id,e);
                if(!new File(dir,e.token+FULL).renameTo(new File(dir,e.token+HELD))
                        &&blocked.add(e.token))storeBlocked.accept(new HashSet<>(blocked));
            }
        }
        for(Entry e:held.values())if(peer.device.equals(e.file.device)){
            SpaceFile now=peer.index.get(e.file.id);
            if(!same(now,e.file)||!now.binStamp.isEmpty())continue;
            String id=identity(e.file);
            File target=new File(dir,e.token+FULL);
            boolean restored=blocked.contains(e.token)?target.isFile():new File(dir,e.token+HELD).renameTo(target);
            if(restored&&held.remove(id,e)){
                if(blocked.remove(e.token))storeBlocked.accept(new HashSet<>(blocked));
                ready.put(id,e);
            }
        }
    }
    private static MessageDigest sha256(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    private static void guard(boolean good)throws IOException{
        if(!good||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Обмен прерван");
    }
    private static int blockSize(Entry e,long pos){return (int)Math.min(BLOCK,e.file.size-pos);}
    private byte[] decryptBlock(RandomAccessFile in,Entry e,long pos)throws IOException{
        in.seek(e.header+pos+(pos/BLOCK)*OVERHEAD);
        byte[] b=new byte[blockSize(e,pos)+OVERHEAD];in.readFully(b);
        return crypt(false,e.aad+pos,b);
    }
    byte[] read(SpaceFile f,long at,int count)throws IOException{
        String id=identity(f);
        Entry e=ready.get(id);
        if(e==null||!has(f)||at<0||count<0||count>BLOCK)throw new IOException("Нет сохранённой копии");
        if(at>=f.size||count==0)return new byte[0];
        try(RandomAccessFile in=new RandomAccessFile(new File(dir,e.token+FULL),"r")){
            if(in.length()!=e.length)throw new IOException("Неверная длина копии");
            int needed=(int)Math.min(count,f.size-at);
            byte[] out=new byte[needed];
            for(int done=0;done<needed;){
                long pos=at+done;
                int off=(int)(pos%BLOCK);
                byte[] data=decryptBlock(in,e,pos-off);
                int n=Math.min(needed-done,data.length-off);
                System.arraycopy(data,off,out,done,n);done+=n;
            }
            if(closed||ready.get(id)!=e)throw new IOException("Доступ изменился");
            return out;
        }catch(IOException ex){ready.remove(id,e);throw ex;}
    }

    private void reserve(long extra)throws NoSpace{
        if(usable.getAsLong()<FULL_RESERVE+Math.max(0,extra))
            throw new NoSpace("Мало места на устройстве");
    }
    private void budget(File part,long expected)throws IOException{
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Хранилище недоступно");
        measure();
        long prev=charge(part),needed=charge(expected);
        if(prev>charged||needed>quota||charged-prev>quota-needed)
            throw new NoSpace("Нет места для загрузки");
        reserve(needed-prev);
    }
    void save(SpaceFile f,Source src,Runnable changed)throws IOException{
        if(closed||f.local||f.cloud!=null||!f.binStamp.isEmpty()||f.size<0)
            throw new IOException("Файл не подходит для сохранения");
        if(f.size>quota)throw new NoSpace("Файл не помещается");
        if(has(f))return;
        String id=identity(f);
        Progress progress=new Progress();
        if(active.putIfAbsent(id,progress)!=null)throw new IOException("Уже загружается");
        try{
            changed.run();
            synchronized(writer){
                if(has(f))return;
                guard(!closed&&src.valid());
                String name=token(f);
                File part=new File(dir,name+PART),dest=new File(dir,name+FULL);
                budget(part,estimate(f));
                byte[] hash=src.digest();
                if(hash==null||hash.length!=32)throw new IOException("Нет контрольной суммы источника");
                byte[] header=header(f,name,hash);
                Entry e=new Entry(f,hash,name,header.length+4);
                budget(part,e.length);
                guard(!closed&&src.valid());
                long priorPart=charge(part),priorFull=charge(dest);
                try{
                    MessageDigest digest=sha256();
                    try(RandomAccessFile data=new RandomAccessFile(part,"rw")){
                        long pos=0;
                        if(data.length()>0){
                            try{
                                Entry prior=parse(data,name);
                                if(!same(prior.file,f)||prior.header!=e.header||!MessageDigest.isEqual(prior.hash,hash))
                                    throw new IOException("Версия изменилась");
                                while(pos<f.size&&data.getFilePointer()+blockSize(e,pos)+OVERHEAD<=data.length()){
                                    guard(!closed&&src.valid());
                                    byte[] b=decryptBlock(data,e,pos);
                                    digest.update(b);pos+=b.length;progress.done=pos;
                                }
                            }catch(InterruptedIOException interrupted){throw interrupted;}
                            catch(IOException damaged){pos=0;progress.done=0;digest.reset();}
                        }
                        if(pos==0){
                            data.setLength(0);data.seek(0);
                            reserve(charge(e.length));
                            data.writeInt(header.length);data.write(header);
                        }else data.setLength(data.getFilePointer());
                        while(pos<f.size){
                            guard(!closed&&src.valid());
                            int need=blockSize(e,pos);
                            long growth=charge(data.length()+need+OVERHEAD)-charge(data.length());
                            reserve(growth);
                            byte[] bytes=src.block(pos,need);
                            if(bytes==null||bytes.length!=need)throw new EOFException("Неполная передача");
                            guard(!closed&&src.valid());
                            byte[] sealed=crypt(true,e.aad+pos,bytes);
                            // The read may have blocked while another app filled the disk.
                            reserve(growth);
                            data.write(sealed);
                            digest.update(bytes);pos+=bytes.length;progress.done=pos;
                        }
                        if(data.length()!=e.length||!MessageDigest.isEqual(hash,digest.digest())){
                            data.setLength(0);throw new IOException("Контрольная сумма не совпала");
                        }
                        data.getFD().sync();
                    }
                    guard(!closed&&src.valid());
                    if(!part.renameTo(dest))throw new IOException("Не удалось сохранить копию");
                    ready.put(id,e);
                    if(closed||!src.valid()){
                        ready.remove(id,e);held.put(id,e);
                        if(!dest.renameTo(new File(dir,name+HELD))&&blocked.add(name))
                            storeBlocked.accept(new HashSet<>(blocked));
                        throw new IOException("Обмен прерван");
                    }
                }finally{
                    long after=charge(part),complete=charge(dest);
                    // A just-finished transfer can be quarantined by a concurrent revoke.
                    if(complete==0&&held.containsKey(id))complete=charge(new File(dir,name+HELD));
                    charged+=after+complete-priorPart-priorFull;
                }
            }
        }finally{active.remove(id);changed.run();}
    }
    void discard(SpaceFile f,Source live)throws IOException{
        String id=identity(f);
        synchronized(writer){
            Entry e=ready.get(id);
            if(e==null||!has(f)||!live.valid()||!MessageDigest.isEqual(e.hash,live.digest())||!live.valid())
                throw new IOException("Не удалось подтвердить оригинал");
            if(!new File(dir,e.token+FULL).delete())throw new IOException("Не удалось убрать копию");
            ready.remove(id,e);
            if(charged>=0)charged-=charge(e.length);
        }
    }
    void close(){closed=true;ready.clear();held.clear();}
    // Called after explicit unpairing, against this generation's private cache only.
    void clear(){
        close();
        synchronized(writer){
            File[] files=dir.listFiles();
            if(files!=null)for(File f:files)if(f.getName().matches("[0-9a-f]{64}\\.(full|part|held)"))f.delete();
            dir.delete();
        }
    }
}
