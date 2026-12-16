package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.*;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import pro.veor.notes.BoundedSourceRead;
import pro.veor.notes.BucketCost;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Local synthetic range-capable format. No app, V1 reader or live provider accepts it. */
public final class BundleRangesV2Test {
    private static final String V="00112233445566778899aabbccddeeff",
        A="00000000000000000000000000000001", R="00000000000000000000000000000002";
    private static final String DOMAIN="notes/local-prototype/v2/";
    private static final int EPOCH=1, MEM=128*1024, GROUP=1024*1024, ROW_CAP=24, TAG_LEN=16, DOC=32*1024;
    private static final long SHARE=256L*1024*1024;
    private static final String PREFIX="proto-v2/"+V+"/"+A+"/e"+EPOCH+"/";
    private static final byte[] RECOVERY=new byte[32];
    private static final SecureRandom rng=new SecureRandom();
    private interface IO {void call()throws Exception;}
    private static void must(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    private static void need(boolean condition)throws IOException{if(!condition)throw new IOException("V2 proof not verified");}
    private static void reject(IO action)throws Exception{
        try{action.call();throw new AssertionError("Invalid V2 operation succeeded");}catch(IOException expected){}
    }
    private static void active(BooleanSupplier live)throws IOException{CloudIndex.guard(live);}
    private static String scope(String purpose){return DOMAIN+purpose+"/"+V+"/"+A+"/"+EPOCH+"/";}
    private static boolean objectKey(String key,String kind){
        String start=PREFIX+kind+"/";
        return key!=null&&key.startsWith(start)&&key.substring(start.length()).matches("[0-9a-f]{64}");
    }
    private static String addressed(String kind,byte[] body){return PREFIX+kind+"/"+hex(hash(body));}
    private static byte[] encode(IOData action)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(bytes)){action.write(out);}
        return bytes.toByteArray();
    }
    private interface IOData {void write(DataOutputStream out)throws IOException;}
    private static byte[] sign(byte[] data,PrivateKey author)throws IOException{
        try{
            Signature sig=Signature.getInstance("SHA256withECDSA");
            sig.initSign(author);sig.update(data);byte[] proof=sig.sign();
            return encode(out->{out.writeShort(proof.length);out.write(proof);out.write(data);});
        }catch(GeneralSecurityException denied){throw new IOException("V2 signing failed");}
    }
    private static byte[] signedBody(byte[] record,PublicKey author)throws IOException{
        need(record!=null&&record.length<=DOC);
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(record))){
            int n=in.readUnsignedShort();need(n>=8&&n<=128&&n<in.available());
            byte[] proof=new byte[n];in.readFully(proof);byte[] raw=new byte[in.available()];in.readFully(raw);
            Signature sig=Signature.getInstance("SHA256withECDSA");sig.initVerify(author);sig.update(raw);need(sig.verify(proof));return raw;
        }catch(GeneralSecurityException denied){throw new IOException("V2 signature failed");}
    }
    private static byte[] token(){byte[] x=new byte[16];rng.nextBytes(x);return x;}
    private static byte[] nonce(int member){
        return java.nio.ByteBuffer.allocate(12).putLong(0).putInt(member).array();
    }
    private static byte[] seal(boolean writing,String purpose,byte[] bundle,byte[] iv,byte[] aad,byte[] body)throws IOException{
        byte[] key=null;
        try{
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(RECOVERY,"HmacSHA256"));
            mac.update(text(scope(purpose)));key=mac.doFinal(bundle);
            Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(writing?Cipher.ENCRYPT_MODE:Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));
            aes.updateAAD(aad);return aes.doFinal(body);
        }catch(GeneralSecurityException invalid){throw new IOException("V2 authentication failed");}
        finally{if(key!=null)Arrays.fill(key,(byte)0);}
    }

    private static final class VirtualFile {
        final String id;final int size,revision;
        private final byte[] fixtureContents;
        VirtualFile(String id,int size,int revision){this.id=id;this.size=size;this.revision=revision;fixtureContents=null;}
        VirtualFile(String id,byte[] media,int revision){
            this.id=id;size=media.length;this.revision=revision;fixtureContents=media.clone();
        }
        byte[] slice(long start,int n)throws IOException{
            need(start>=0&&n>=0&&start<=size-n);
            if(fixtureContents!=null)return Arrays.copyOfRange(fixtureContents,(int)start,(int)start+n);
            byte[] data=new byte[n];int seed=id.hashCode()*31+revision;
            for(int j=0;j<n;j++){long pos=start+j;data[j]=(byte)(seed^(pos>>>4)^(pos>>>13)^(pos>>>20));}
            return data;
        }
        PackedFiles.Source source(BooleanSupplier live){
            return new PackedFiles.Source(){
                public InputStream open(){return new ByteArrayInputStream(new byte[0]);}
                public byte[] read(long offset,int count)throws IOException{
                    return BoundedSourceRead.readSliced(offset,count,256*1024,VirtualFile.this::slice,live);
                }
            };
        }
        CloudBatch.FileEntry entry(){return new CloudBatch.FileEntry(id,id+".bin","application/octet-stream","Download",size,revision);}
    }
    private static final class Originals {
        final Map<String,VirtualFile> files=new TreeMap<>();
        long epoch=EPOCH;boolean paused=false,allowed=true,full=true;
        Originals(){
            files.put("big",new VirtualFile("big",16*BLOCK+17,42));
            for(int n=0;n<767;n++){
                String id=String.format(Locale.ROOT,"s%04d",n);
                files.put(id,new VirtualFile(id,n<2?65536:12288+n*211%83149,n+2));
            }
        }
        Originals(byte[] media)throws IOException{
            need(media.length>0&&media.length<=MEM);
            files.put("big",new VirtualFile("big",8*BLOCK+17,42));
            files.put("clip",new VirtualFile("clip",media,7));
            // Same-sized neighbor for a meaningful ciphertext swap test.
            files.put("middle",new VirtualFile("middle",media.length,8));
            files.put("short",new VirtualFile("short",197,9));
        }
        void append(){for(int i=767;i<771;i++){String id="s0"+i;files.put(id,new VirtualFile(id,32768+i,i+2));}}
    }
    private static final class Freeze {
        final Map<String,VirtualFile> selected;final String id;final byte[] proof;
        private Freeze(Map<String,VirtualFile> selected,byte[] proof){
            this.selected=Collections.unmodifiableMap(selected);this.proof=proof;id=hex(hash(proof));
        }
        static Freeze capture(Originals files,CloudRoster.Verified roster,KeyPair signer,Path file)throws IOException{
            need(files.full&&files.allowed&&!files.paused&&files.epoch==roster.epoch);
            byte[] body=encode(out->{
                out.writeUTF(scope("frozen-census"));out.writeUTF(roster.fingerprint);out.writeInt(files.files.size());
                for(VirtualFile f:files.files.values()){out.writeUTF(f.id);out.writeInt(f.size);out.writeInt(f.revision);}
            });
            byte[] proof=sign(body,signer.getPrivate());writeStage(file,proof);
            return restore(roster,file);
        }
        static Freeze restore(CloudRoster.Verified trust,Path file)throws IOException{
            need(Files.size(file)<=DOC);
            byte[] proof=Files.readAllBytes(file),body=signedBody(proof,writer(trust));
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(body))){
                need(in.readUTF().equals(scope("frozen-census"))&&in.readUTF().equals(trust.fingerprint));
                int total=in.readInt();need(total>0&&total<=1024);Map<String,VirtualFile> files=new TreeMap<>();
                for(int i=0;i<total;i++){
                    String id=in.readUTF();int size=in.readInt(),rev=in.readInt();
                    need(id.matches("[a-z0-9-]{1,48}")&&size>0&&rev>=0&&files.put(id,new VirtualFile(id,size,rev))==null);
                }
                need(in.read()==-1);return new Freeze(files,proof);
            }
        }
        boolean permits(Originals source){
            if(source.paused||!source.allowed||!source.full||source.epoch!=EPOCH)return false;
            for(VirtualFile wanted:selected.values()){
                VirtualFile f=source.files.get(wanted.id);
                if(f==null||f.size!=wanted.size||f.revision!=wanted.revision)return false;
            }
            return true;
        }
    }
    private static PublicKey writer(CloudRoster.Verified roster)throws IOException{
        need(roster.epoch==EPOCH&&roster.vault.equals(V)&&roster.members.containsKey(A)&&roster.members.get(A).reservedBytes>0);
        return roster.members.get(A).signingKey;
    }
    private static void writeStage(Path file,byte[] bytes)throws IOException{
        Path parent=file.getParent();
        Path tmp=Files.createTempFile(parent,"prototype-stage-",".tmp");
        try{
            try(FileOutputStream out=new FileOutputStream(tmp.toFile())){out.write(bytes);out.getFD().sync();}
            Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            try(FileChannel directory=FileChannel.open(parent,StandardOpenOption.READ)){directory.force(true);}
        }finally{Files.deleteIfExists(tmp);}
    }

    private static final class Entry {
        final String id;final long offset;final int cipher,clear;final byte[] plainHash,cipherHash;
        Entry(String id,long offset,int cipher,int clear,byte[] plainHash,byte[] cipherHash){
            this.id=id;this.offset=offset;this.cipher=cipher;this.clear=clear;this.plainHash=plainHash;this.cipherHash=cipherHash;
        }
        byte[] aad(String frozen,int slot)throws IOException{
            return encode(out->{
                out.writeUTF(scope("member-frame"));out.writeUTF(frozen);out.writeInt(slot);out.writeUTF(id);
                out.writeLong(offset);out.writeInt(cipher);out.writeInt(clear);out.write(plainHash);
            });
        }
    }
    private static final class Toc {
        final byte[] bundle;final String frozen,object;final int total;final List<Entry> frames;
        Toc(byte[] bundle,String frozen,String object,int total,List<Entry> frames){
            this.bundle=bundle;this.frozen=frozen;this.object=object;this.total=total;this.frames=Collections.unmodifiableList(new ArrayList<>(frames));
        }
        byte[] encodeSigned(CloudRoster.Verified roster,PrivateKey writer)throws IOException{
            byte[] body=encode(out->{
                out.writeUTF(scope("table"));out.writeUTF(roster.fingerprint);out.write(bundle);out.writeUTF(frozen);
                out.writeUTF(object);out.writeInt(total);out.writeShort(frames.size());
                for(Entry x:frames){
                    out.writeUTF(x.id);out.writeLong(x.offset);out.writeInt(x.cipher);out.writeInt(x.clear);
                    out.write(x.plainHash);out.write(x.cipherHash);
                }
            });
            byte[] sig=sign(body,writer);
            byte[] iv=new byte[12];rng.nextBytes(iv);
            byte[] cipher=seal(true,"table-key",bundle,iv,text(scope("table-envelope")),sig);
            return encode(out->{out.write(bundle);out.write(iv);out.write(cipher);});
        }
        static Toc open(byte[] wire,CloudRoster.Verified roster)throws IOException{
            need(wire.length>16+12+TAG_LEN&&wire.length<=DOC);
            byte[] bundle=Arrays.copyOf(wire,16),iv=Arrays.copyOfRange(wire,16,28),cipher=Arrays.copyOfRange(wire,28,wire.length);
            byte[] raw=signedBody(seal(false,"table-key",bundle,iv,text(scope("table-envelope")),cipher),writer(roster));
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
                need(in.readUTF().equals(scope("table"))&&in.readUTF().equals(roster.fingerprint));
                byte[] embedded=new byte[16];in.readFully(embedded);need(MessageDigest.isEqual(bundle,embedded));
                String frozen=in.readUTF(),object=in.readUTF();int total=in.readInt(),count=in.readUnsignedShort();
                need(frozen.matches("[0-9a-f]{64}")&&objectKey(object,"pack")&&total>0&&total<=GROUP&&count>=1&&count<=ROW_CAP);
                List<Entry> frames=new ArrayList<>();Set<String> ids=new HashSet<>();long next=0;
                for(int i=0;i<count;i++){
                    String id=in.readUTF();long start=in.readLong();int n=in.readInt(),clear=in.readInt();
                    byte[] p=new byte[32],c=new byte[32];in.readFully(p);in.readFully(c);
                    need(id.matches("[a-z0-9-]{1,48}")&&ids.add(id)&&clear>0&&clear<=MEM&&n==clear+TAG_LEN
                        &&start==next&&n<=total-next);
                    next+=n;frames.add(new Entry(id,start,n,clear,p,c));
                }
                need(next==total&&in.read()==-1);return new Toc(bundle,frozen,object,total,frames);
            }
        }
    }
    private static final class Planned {
        final List<String> ids;final int bytes;
        Planned(List<String> ids,int bytes){this.ids=Collections.unmodifiableList(new ArrayList<>(ids));this.bytes=bytes;}
    }
    private static List<Planned> groups(Freeze frozen,Collection<String> ids)throws IOException{
        List<Planned> all=new ArrayList<>();List<String> group=new ArrayList<>();int bytes=0;
        for(String id:new TreeSet<>(ids)){
            VirtualFile f=frozen.selected.get(id);need(f!=null&&f.size<=MEM);
            int next=f.size+TAG_LEN;
            if(group.size()==ROW_CAP||bytes+next>GROUP){all.add(new Planned(group,bytes));group=new ArrayList<>();bytes=0;}
            bytes+=next;group.add(id);
        }
        if(!group.isEmpty())all.add(new Planned(group,bytes));
        return all;
    }
    /** Minted only after both exact immutable verifications. No raw key may
     * enter the author's freshly signed index as a verified table. */
    private static final class VerifiedTable {
        final String key,frozen;final List<String> members;
        private VerifiedTable(String key,Toc toc){
            this.key=key;frozen=toc.frozen;List<String> ids=new ArrayList<>();
            for(Entry entry:toc.frames)ids.add(entry.id);
            members=Collections.unmodifiableList(new ArrayList<>(ids));
        }
    }
    private static final class Prepared {
        final byte[] packet,table;final Toc toc;
        Prepared(byte[] packet,byte[] table,Toc toc){this.packet=packet;this.table=table;this.toc=toc;}
        static Prepared create(Freeze frozen,Originals source,Planned plan,KeyPair signer,CloudRoster.Verified roster,Path stage)throws IOException{
            BooleanSupplier live=()->frozen.permits(source);
            byte[] bundle=token();List<Entry> entries=new ArrayList<>();
            ByteArrayOutputStream pack=new ByteArrayOutputStream(plan.bytes);
            for(String id:plan.ids){
                active(live);
                VirtualFile f=source.files.get(id);
                byte[] clear=f.source(live).read(0,f.size);
                try{
                    byte[] plainHash=hash(clear);
                    Entry temp=new Entry(id,pack.size(),clear.length+TAG_LEN,clear.length,plainHash,null);
                    byte[] ciphertext=seal(true,"frame-key",bundle,nonce(entries.size()),temp.aad(frozen.id,entries.size()),clear);
                    entries.add(new Entry(id,temp.offset,temp.cipher,temp.clear,plainHash,hash(ciphertext)));
                    pack.write(ciphertext);
                }finally{Arrays.fill(clear,(byte)0);}
            }
            active(live);byte[] packet=pack.toByteArray();need(packet.length==plan.bytes);
            Toc toc=new Toc(bundle,frozen.id,addressed("pack",packet),packet.length,entries);
            byte[] table=toc.encodeSigned(roster,signer.getPrivate());
            Files.createDirectories(stage);writeStage(stage.resolve("packet"),packet);writeStage(stage.resolve("table"),table);
            return new Prepared(packet,table,toc);
        }
        static Prepared restore(Freeze frozen,Planned expected,Path stage,CloudRoster.Verified roster)throws IOException{
            Path tablePath=stage.resolve("table"),packetPath=stage.resolve("packet");
            need(Files.size(tablePath)<=DOC&&Files.size(packetPath)==expected.bytes);
            byte[] table=Files.readAllBytes(tablePath),packet=Files.readAllBytes(packetPath);Toc toc=Toc.open(table,roster);
            need(toc.frozen.equals(frozen.id)&&addressed("pack",packet).equals(toc.object)&&toc.total==packet.length
                &&toc.frames.size()==expected.ids.size());
            for(int i=0;i<toc.frames.size();i++){
                Entry frame=toc.frames.get(i);need(frame.id.equals(expected.ids.get(i))&&frozen.selected.get(frame.id).size==frame.clear);
                need(MessageDigest.isEqual(hash(Arrays.copyOfRange(packet,(int)frame.offset,(int)frame.offset+frame.cipher)),frame.cipherHash));
            }
            return new Prepared(packet,table,toc);
        }
        VerifiedTable upload(Store store,BooleanSupplier live)throws IOException{
            ImmutablePut.admit(toc.object,packet,store::get,store::put,live); // complete positive readback, not a ranged shortcut
            String key=addressed("table",table);
            ImmutablePut.admit(key,table,store::get,store::put,live);
            active(live);return new VerifiedTable(key,toc);
        }
    }

    private enum Fault { NONE, OFFSET, CONTENT_RANGE, NO_CONTENT_RANGE, FRAME, NEIGHBOR, STATUS, SHORT }
    private static final class Reply {
        final int status;final String contentRange;final byte[] bytes;
        Reply(int status,String contentRange,byte[] bytes){this.status=status;this.contentRange=contentRange;this.bytes=bytes;}
    }
    private static String contentRange(long offset,int count,long total){
        return "bytes "+offset+"-"+(offset+count-1)+"/"+total;
    }
    private static final class Store implements PackedFiles.Store,CloudIndex.Store {
        final Map<String,byte[]> objects=new TreeMap<>();
        CloudLedger ledger; BooleanSupplier live;
        int puts,misses,gets,lists,ranges,unknownGets,roots,fullV2PackGets;
        long wireUp,wireDown,rangeBytes,accounted;
        Runnable interruptAfterFirstV2,afterRange;
        String unresolved,corruptGet;
        Fault fault=Fault.NONE;long neighbor;
        private final Path durableFixtureObjects;
        Store(){durableFixtureObjects=null;}
        // Optional fake provider persistence for a SEPARATE Android test process.
        // Object path/contents are fixture-only, not production credentials or network.
        Store(Path directory)throws IOException{
            durableFixtureObjects=directory;
            Files.createDirectories(directory);
            try(DirectoryStream<Path> files=Files.newDirectoryStream(directory,"v2-fixture-*.object")){
                for(Path f:files){
                    need(Files.size(f)>0&&Files.size(f)<=PackedFiles.OBJECT_MAX+512);
                    try(DataInputStream in=new DataInputStream(Files.newInputStream(f))){
                        String key=in.readUTF();int n=in.readInt();need(n>0&&n<=PackedFiles.OBJECT_MAX);
                        byte[] body=new byte[n];in.readFully(body);need(in.read()==-1);
                        need(validStoredKey(key,body)&&f.getFileName().toString().equals(storageName(key))&&objects.put(key,body)==null);
                    }
                }
            }
        }
        private static String storageName(String key){return "v2-fixture-"+hex(hash(text(key)))+".object";}
        private static boolean validStoredKey(String key,byte[] bytes){
            return key.endsWith(hex(hash(bytes)))&&
                (key.startsWith("space-v1/"+V+"/")||objectKey(key,"pack")||objectKey(key,"table")||objectKey(key,"head"));
        }
        int requests(){return puts+misses+gets+lists+ranges;}
        public byte[] get(String o,int max)throws IOException{
            byte[] b=objects.get(o);
            if(b==null){misses++;return null;}
            need(b.length<=max);gets++;wireDown+=b.length;
            if(o.equals(unresolved))unknownGets++;
            if(objectKey(o,"pack"))fullV2PackGets++;
            byte[] reply=b.clone();
            if(o.equals(corruptGet)){corruptGet=null;reply[reply.length-1]^=1;}
            return reply;
        }
        public List<String> list(String prefix,int max)throws IOException{
            lists++;List<String> keys=new ArrayList<>();
            for(String k:objects.keySet())if(k.startsWith(prefix)){keys.add(k);need(keys.size()<=max);}
            return keys;
        }
        public void put(String key,byte[] bytes)throws IOException{
            active(live);need(ledger!=null&&validStoredKey(key,bytes));
            String reservation=key.startsWith(PREFIX)?"space-v1/"+V+"/blob/"+hex(hash(text(key))):key;
            ledger.reserve(reservation,bytes.length);active(live);
            must(!objects.containsKey(key),"immutable object was PUT twice");
            if(durableFixtureObjects!=null){
                Path record=durableFixtureObjects.resolve(storageName(key));need(!Files.exists(record));
                writeStage(record,encode(out->{out.writeUTF(key);out.writeInt(bytes.length);out.write(bytes);}));
            }
            objects.put(key,bytes.clone());
            puts++;wireUp+=bytes.length;if(objectKey(key,"head"))roots++;
            if(interruptAfterFirstV2!=null&&objectKey(key,"pack")){
                unresolved=key;Runnable stop=interruptAfterFirstV2;interruptAfterFirstV2=null;stop.run();
            }
        }
        public byte[] range(String key,long offset,int n,long total)throws IOException{return reply(key,offset,n,total).bytes;}
        Reply reply(String key,long offset,int n,long total)throws IOException{
            byte[] body=objects.get(key);need(body!=null&&body.length==total&&n>0&&offset>=0&&offset<=total-n);
            ranges++;Fault one=fault;fault=Fault.NONE;
            long actual=one==Fault.OFFSET?offset+1:one==Fault.NEIGHBOR?neighbor:offset;
            need(actual>=0&&actual<=total-n);
            byte[] selected=Arrays.copyOfRange(body,(int)actual,(int)actual+n);
            if(one==Fault.FRAME)selected[0]^=1;
            if(one==Fault.SHORT)selected=Arrays.copyOf(selected,n-1);
            rangeBytes+=selected.length;wireDown+=selected.length;
            if(afterRange!=null){Runnable hook=afterRange;afterRange=null;hook.run();}
            return new Reply(one==Fault.STATUS?200:206,
                one==Fault.NO_CONTENT_RANGE?null:contentRange(one==Fault.CONTENT_RANGE?offset+1:offset,n,total),selected);
        }
    }
    private interface Work<T>{T run()throws Exception;}
    private static <T> T transaction(Path ledgerPath,Store store,BooleanSupplier live,Work<T> work)throws Exception{
        active(live);store.live=live;
        try(CloudLedger ledger=new CloudLedger(ledgerPath.toFile(),SHARE,!Files.exists(ledgerPath))){
            store.ledger=ledger;
            try{return work.run();}finally{store.accounted=ledger.accounted();store.ledger=null;}
        }
    }
    private static byte[] exact(Store store,String key,String kind,int max)throws IOException{
        need(objectKey(key,kind));byte[] result=store.get(key,max);
        need(result!=null&&addressed(kind,result).equals(key));return result;
    }
    private static final class Head {
        final int sequence,frozenCount,smallVisible;final String frozen,previous,legacy;
        final List<String> tables;
        Head(int sequence,int frozenCount,int smallVisible,String frozen,String previous,String legacy,List<String> tables){
            this.sequence=sequence;this.frozenCount=frozenCount;this.smallVisible=smallVisible;
            this.frozen=frozen;this.previous=previous;this.legacy=legacy;this.tables=Collections.unmodifiableList(new ArrayList<>(tables));
        }
        byte[] encodeSigned(CloudRoster.Verified trust,PrivateKey signer)throws IOException{
            return sign(encode(out->{
                out.writeUTF(scope("head"));out.writeUTF(trust.fingerprint);out.writeInt(sequence);out.writeInt(frozenCount);
                out.writeInt(smallVisible);out.writeUTF(frozen);out.writeUTF(previous);out.writeUTF(legacy);out.writeShort(tables.size());
                for(String table:tables)out.writeUTF(table);
            }),signer);
        }
        static Head open(byte[] wire,CloudRoster.Verified roster)throws IOException{
            byte[] body=signedBody(wire,writer(roster));
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(body))){
                need(in.readUTF().equals(scope("head"))&&in.readUTF().equals(roster.fingerprint));
                int seq=in.readInt(),total=in.readInt(),visible=in.readInt();
                String frozen=in.readUTF(),previous=in.readUTF(),legacy=in.readUTF();int count=in.readUnsignedShort();
                need(seq>0&&total>0&&total<=1024&&visible>0&&visible<=total&&
                    frozen.matches("[0-9a-f]{64}")&&((seq==1&&previous.isEmpty())||(seq>1&&objectKey(previous,"head")))&&
                    (legacy.isEmpty()||legacy.matches("space-v1/"+V+"/catalog/[0-9a-f]{64}/[0-9]{19}-[0-9a-f]{64}"))&&count>=1&&count<=128);
                Set<String> tables=new LinkedHashSet<>();
                for(int i=0;i<count;i++){String table=in.readUTF();need(objectKey(table,"table")&&tables.add(table));}
                need(in.read()==-1);return new Head(seq,total,visible,frozen,previous,legacy,new ArrayList<>(tables));
            }
        }
    }
    private static String publish(Store store,Freeze frozen,String previous,List<VerifiedTable> verifiedTables,
                                 CloudIndex.Head legacy,CloudRoster.Verified roster,KeyPair signer,BooleanSupplier live)throws IOException{
        active(live);
        int sequence=1;Head old=null;
        if(!previous.isEmpty()){
            old=Head.open(exact(store,previous,"head",DOC),roster);
            need(verifiedTables.size()>=old.tables.size()&&frozen.selected.size()>=old.frozenCount);
            sequence=Math.addExact(old.sequence,1);
        }
        List<String> tableKeys=new ArrayList<>();Set<String> visible=new HashSet<>();
        for(VerifiedTable table:verifiedTables){
            int slot=tableKeys.size();
            if(old!=null&&slot<old.tables.size())need(table.key.equals(old.tables.get(slot)));
            else need(table.frozen.equals(frozen.id));
            tableKeys.add(table.key);
            for(String member:table.members)need(frozen.selected.containsKey(member)&&visible.add(member));
        }
        String exactLegacy="";
        if(legacy!=null){
            need(legacy.source.equals(A)&&legacy.rows.size()==1);
            CloudIndex.Row original=legacy.rows.get(0);
            need(frozen.selected.containsKey(original.id)&&!visible.contains(original.id)
                &&frozen.selected.get(original.id).size==original.size);
            exactLegacy=legacy.object;
        }
        need(old==null||old.legacy.isEmpty()||old.legacy.equals(exactLegacy));
        byte[] signed=new Head(sequence,frozen.selected.size(),visible.size(),frozen.id,previous,exactLegacy,tableKeys)
            .encodeSigned(roster,signer.getPrivate());
        String key=addressed("head",signed);
        ImmutablePut.admit(key,signed,store::get,store::put,live);return key;
    }
    private static Head cold(Store store,CloudRoster.Verified roster,int minimum)throws IOException{
        TreeMap<Integer,Map.Entry<String,Head>> ordered=new TreeMap<>();
        for(String key:store.list(PREFIX+"head/",16)){
            Head head=Head.open(exact(store,key,"head",DOC),roster);
            need(ordered.put(head.sequence,new AbstractMap.SimpleImmutableEntry<>(key,head))==null);
        }
        if(ordered.isEmpty()){need(minimum==0);return null;}
        Head latest=null;String earlier="";
        for(Map.Entry<String,Head> item:ordered.values()){
            Head here=item.getValue();
            need((latest==null&&here.sequence==1)||(latest!=null&&here.sequence==latest.sequence+1
                &&here.previous.equals(earlier)&&here.tables.size()>=latest.tables.size()
                &&here.smallVisible>=latest.smallVisible&&here.frozenCount>=latest.frozenCount
                &&(latest.legacy.isEmpty()||here.legacy.equals(latest.legacy))
                &&here.tables.subList(0,latest.tables.size()).equals(latest.tables)));
            latest=here;earlier=item.getKey();
        }
        need(latest.sequence>=minimum);return latest;
    }
    private static byte[] selected(Store store,Head head,String tableKey,String id,CloudRoster.Verified roster,BooleanSupplier live)throws IOException{
        active(live);need(head.tables.contains(tableKey));
        Toc table=Toc.open(exact(store,tableKey,"table",DOC),roster);
        for(int i=0;i<table.frames.size();i++){
            Entry f=table.frames.get(i);if(!f.id.equals(id))continue;
            active(live);Reply reply=store.reply(table.object,f.offset,f.cipher,table.total);
            need(reply.status==206&&contentRange(f.offset,f.cipher,table.total).equals(reply.contentRange)
                    &&reply.bytes.length==f.cipher&&MessageDigest.isEqual(hash(reply.bytes),f.cipherHash));
            byte[] clear=seal(false,"frame-key",table.bundle,nonce(i),f.aad(table.frozen,i),reply.bytes);
            boolean valid=false;
            try{
                active(live);need(clear.length==f.clear&&MessageDigest.isEqual(hash(clear),f.plainHash));
                valid=true;return clear;
            }finally{if(!valid)Arrays.fill(clear,(byte)0);}
        }
        throw new IOException("V2 member not found");
    }

    private static CloudWriter.Result legacy(Store store,Freeze frozen,Originals originals,List<VirtualFile> files,
                                             Path working,CloudRoster.Verified roster,KeyPair author,BooleanSupplier live)throws Exception{
        return legacy(store,frozen,originals,files,working,roster,author,live,8);
    }
    private static CloudWriter.Result legacy(Store store,Freeze frozen,Originals originals,List<VirtualFile> files,
                                             Path working,CloudRoster.Verified roster,KeyPair author,BooleanSupplier live,int packsPerSlice)throws Exception{
        Files.createDirectories(working);Path state=working.resolve("heads");
        PackedFiles packs=new PackedFiles(V,RECOVERY,store);CloudIndex index=new CloudIndex(V,RECOVERY,store);
        CloudMilestones high=CloudMilestones.admitted(state,roster,!Files.exists(state));
        CloudWriter writer=new CloudWriter(working.resolve("queue"),A,author,roster,RECOVERY,packs,index,high);
        List<CloudBatch.FileEntry> entries=new ArrayList<>();
        for(VirtualFile x:files){need(frozen.selected.containsKey(x.id));entries.add(x.entry());}
        return writer.step(entries,id->originals.files.get(id).source(live),64,packsPerSlice,live,live);
    }
    private static void meter(Store store){
        must(store.accounted==store.objects.values().stream().mapToLong(bytes->BucketCost.objectBillableBytes(bytes.length)).sum(),
            "object accounting differs");
    }

    /** Called only by the disposable Android fixture. All keys and bytes below
     * are test-owned, local and never read from a real Android profile. */
    public static void androidPrepare(Path root,byte[] media)throws Exception{
        Files.createDirectory(root);
        new Random(782).nextBytes(RECOVERY);
        KeyPairGenerator keygen=KeyPairGenerator.getInstance("EC");keygen.initialize(256);
        KeyPair writer=keygen.generateKeyPair(),owner=keygen.generateKeyPair(),reader=keygen.generateKeyPair();
        byte[] raw=CloudRoster.sign(V,EPOCH,SHARE,Arrays.asList(new CloudRoster.Member(A,"Fixture author",writer.getPublic(),SHARE),
            new CloudRoster.Member(R,"Fixture viewer",reader.getPublic(),0)),owner.getPrivate());
        writeStage(root.resolve("owner-fixture"),owner.getPublic().getEncoded());
        writeStage(root.resolve("author-fixture-pk8"),writer.getPrivate().getEncoded());
        writeStage(root.resolve("signed-roster"),raw);
        CloudRoster.Verified roster=CloudRoster.verify(V,EPOCH,owner.getPublic(),raw);
        Originals originals=new Originals(media);Path census=root.resolve("signed-census");
        Freeze freeze=Freeze.capture(originals,roster,writer,census);
        Planned members=androidMembers(freeze);
        Prepared stage=Prepared.create(freeze,originals,members,writer,roster,root.resolve("first-pending"));
        Store store=new Store(root.resolve("fake-s3"));
        store.interruptAfterFirstV2=()->originals.paused=true;
        BooleanSupplier live=()->freeze.permits(originals);
        reject(()->transaction(root.resolve("ledger"),store,live,()->stage.upload(store,live)));
        must(store.unresolved!=null&&store.puts==1&&store.roots==0&&cold(store,roster,0)==null,
            "interrupted unverified staged packet became visible");
        meter(store);
    }
    private static Planned androidMembers(Freeze freeze)throws IOException{
        List<Planned> groups=groups(freeze,Arrays.asList("clip","middle","short"));
        need(groups.size()==1&&groups.get(0).ids.size()==3);return groups.get(0);
    }
    /** Optional consumer of opaque routes; Android fixture supplies an independent MediaDataSource. */
    public interface MemberCheck {void verify(BoundFixtureMember member)throws Exception;}
    public static final class BoundFixtureMember {
        private final BundleReadV2.Member member;
        private final Store remote;
        private BoundFixtureMember(BundleReadV2.Member member,Store remote){this.member=member;this.remote=remote;}
        public BundleReadV2.Member member(){return member;}
        public BundleReadV2.Session open(BooleanSupplier live)throws IOException{
            return member.open(RECOVERY,strictReadStore(remote),live);
        }
        public int ranges(){return remote.ranges;}
        public long rangeBytes(){return remote.rangeBytes;}
        public int fullPackGets(){return remote.fullV2PackGets;}
        public void afterNextRange(Runnable action){remote.afterRange=action;}
    }
    private static BundleReadV2.ReadStore strictReadStore(Store store){
        return new BundleReadV2.ReadStore(){
            private volatile boolean closed;
            private void open()throws IOException{need(!closed);}
            public byte[] get(String exactAddress,int max)throws IOException{open();return store.get(exactAddress,max);}
            public byte[] exactRange(String exactAddress,long offset,int count,long total)throws IOException{
                open();Reply reply=store.reply(exactAddress,offset,count,total);open();
                need(reply.status==206&&contentRange(offset,count,total).equals(reply.contentRange)&&reply.bytes.length==count);
                return reply.bytes;
            }
            public void close(){closed=true;}
        };
    }
    private interface TableCheck {void verify(BundleReadV2.VerifiedIndex index)throws Exception;}
    private static void withSyntheticTable(Store store,Toc table,CloudRoster.Verified roster,KeyPair signer,
                                           BundleReadV2.ReadStore transport,TableCheck check)throws Exception{
        byte[] tableWire=table.encodeSigned(roster,signer.getPrivate());
        String tableKey=addressed("table",tableWire);
        byte[] rootWire=new Head(1,table.frames.size(),table.frames.size(),table.frozen,"","",
            Collections.singletonList(tableKey)).encodeSigned(roster,signer.getPrivate());
        String rootKey=addressed("head",rootWire);
        must(store.objects.put(tableKey,tableWire)==null&&store.objects.put(rootKey,rootWire)==null,"fixture map collision");
        try{check.verify(BundleReadV2.pinnedFixtureIndex(roster,A,1,hex(hash(rootWire)),transport,()->true));}
        finally{store.objects.remove(tableKey);store.objects.remove(rootKey);}
    }
    private static void verifyStageA(Store store,String first,Prepared stage,CloudRoster.Verified roster,KeyPair signer,
                                     Originals originals,MemberCheck nativeCheck)throws Exception{
        int rangeBefore=store.ranges,beforeFull=store.fullV2PackGets,requests=store.requests();
        String exactDigest=first.substring(first.lastIndexOf('/')+1);
        java.util.concurrent.atomic.AtomicBoolean lease=new java.util.concurrent.atomic.AtomicBoolean(false);
        try(BundleReadV2.ReadStore connection=strictReadStore(store)){
            reject(()->BundleReadV2.pinnedFixtureIndex(roster,A,1,exactDigest,connection,lease::get));
            reject(()->BundleReadV2.pinnedFixtureIndex(roster,R,1,exactDigest,connection,()->true));
            must(requests==store.requests(),"V2 reader issued requests without a lease or for a viewer author");
            reject(()->BundleReadV2.pinnedFixtureIndex(roster,A,2,exactDigest,connection,()->true));
            reject(()->BundleReadV2.pinnedFixtureIndex(roster,A,1,hex(hash(text("unknown-head"))),connection,()->true));
            byte[] empty=new Head(1,1,0,stage.toc.frozen,"","",Collections.emptyList()).encodeSigned(roster,signer.getPrivate());
            String emptyAddress=addressed("head",empty);store.objects.put(emptyAddress,empty);
            try{reject(()->BundleReadV2.pinnedFixtureIndex(roster,A,1,hex(hash(empty)),connection,()->true));}
            finally{store.objects.remove(emptyAddress);}
            BundleReadV2.VerifiedIndex known=BundleReadV2.pinnedFixtureIndex(roster,A,1,exactDigest,connection,()->true);
            must(known.tableCount()==1,"unexpected pinned table count");
            reject(()->known.tableAt(1,RECOVERY,connection,()->true));
            byte[] wrong=RECOVERY.clone();wrong[0]^=1;
            try{reject(()->known.tableAt(0,wrong,connection,()->true));}finally{Arrays.fill(wrong,(byte)0);}
            store.corruptGet=addressed("table",stage.table);
            reject(()->known.tableAt(0,RECOVERY,connection,()->true));
            BundleReadV2.VerifiedTable table=known.tableAt(0,RECOVERY,connection,()->true);
            reject(()->table.member("unknown"));
            Toc positive=stage.toc;
            Entry firstMember=positive.frames.get(0),neighbor=positive.frames.get(1);
            List<Entry> overflow=new ArrayList<>(positive.frames);
            overflow.set(0,new Entry(firstMember.id,Long.MAX_VALUE,firstMember.cipher,firstMember.clear,
                firstMember.plainHash,firstMember.cipherHash));
            List<Entry> duplicate=new ArrayList<>(positive.frames);
            duplicate.set(1,new Entry(firstMember.id,neighbor.offset,neighbor.cipher,neighbor.clear,
                neighbor.plainHash,neighbor.cipherHash));
            for(List<Entry> invalid:Arrays.asList(overflow,duplicate)){
                withSyntheticTable(store,new Toc(positive.bundle,positive.frozen,positive.object,positive.total,invalid),
                    roster,signer,connection,pinned->reject(()->pinned.tableAt(0,RECOVERY,connection,()->true)));
            }
            must(store.ranges==rangeBefore,"invalid root/table reached payload");
            // Pass the cipher hash check for substituted ciphertext. The independently
            // authenticated frame slot/ID/AAD must reject it regardless.
            List<Entry> substituted=new ArrayList<>(positive.frames);
            substituted.set(0,new Entry(firstMember.id,firstMember.offset,firstMember.cipher,firstMember.clear,
                firstMember.plainHash,neighbor.cipherHash));
            withSyntheticTable(store,new Toc(positive.bundle,positive.frozen,positive.object,positive.total,substituted),
                roster,signer,connection,pinned->{
                    BundleReadV2.Member malicious=pinned.tableAt(0,RECOVERY,connection,()->true).member(firstMember.id);
                    try(BundleReadV2.Session request=malicious.open(RECOVERY,strictReadStore(store),()->true)){
                        store.fault=Fault.NEIGHBOR;store.neighbor=neighbor.offset;
                        reject(()->request.read(0,1));
                    }
                });
            BundleReadV2.Member clip=table.member("clip");
            LeaseAccess.check(store,stage,clip,originals.files.get("clip"));
            if(nativeCheck!=null)nativeCheck.verify(new BoundFixtureMember(clip,store));
        }
        must(store.fullV2PackGets==beforeFull,"V2 reader used whole-packet fallback");
        System.out.println("PASS Stage A pinned index/table, cached seek, lease rejection and exact selected frame");
    }
    private static final class LeaseAccess {
        static void check(Store store,Prepared stage,BundleReadV2.Member clip,VirtualFile witness)throws Exception{
            java.util.concurrent.atomic.AtomicBoolean active=new java.util.concurrent.atomic.AtomicBoolean(true);
            int before=store.ranges;
            long downloaded=store.rangeBytes;
            try(BundleReadV2.Session read=clip.open(RECOVERY,strictReadStore(store),active::get)){
                must(read.forMember(clip)&&clip.size()==witness.size&&clip.id().equals("clip")&&clip.author().equals(A)
                     &&MessageDigest.isEqual(clip.expectedHash(),hash(witness.slice(0,witness.size))),"wrong selected identity/hash");
                must(Arrays.equals(read.read(witness.size-17,17),witness.slice(witness.size-17,17))
                    &&Arrays.equals(read.read(22,31),witness.slice(22,31))
                    &&read.read(witness.size,0).length==0,"random seeks returned wrong bytes");
                must(store.ranges==before+1&&store.rangeBytes-downloaded==witness.size+TAG_LEN,"selected frame was downloaded repeatedly");
                active.set(false);reject(()->read.read(0,1));
                active.set(true);reject(()->read.read(0,1)); // This lost lease permanently closed the session.
            }
            for(Fault fault:Arrays.asList(Fault.CONTENT_RANGE,Fault.NO_CONTENT_RANGE,Fault.STATUS,Fault.FRAME,Fault.NEIGHBOR,Fault.SHORT)){
                try(BundleReadV2.Session read=clip.open(RECOVERY,strictReadStore(store),()->true)){
                    store.fault=fault;store.neighbor=stage.toc.frames.get(1).offset;
                    reject(()->read.read(0,1));reject(()->read.read(0,1));
                }
            }
            try(BundleReadV2.Session read=clip.open(RECOVERY,strictReadStore(store),active::get)){
                store.afterRange=()->active.set(false);reject(()->read.read(0,1));
            }
            try(BundleReadV2.Session read=clip.open(RECOVERY,strictReadStore(store),()->true)){
                before=store.ranges;
                reject(()->read.read(Long.MAX_VALUE,1));
                must(store.ranges==before,"invalid local offset went to store");
            }
        }
    }
    public static byte[] androidResume(Path root,byte[] media)throws Exception{return androidResume(root,media,null);}
    public static byte[] androidResume(Path root,byte[] media,MemberCheck nativeCheck)throws Exception{
        new Random(782).nextBytes(RECOVERY);
        PublicKey owner=CloudGrant.publicKey(Files.readAllBytes(root.resolve("owner-fixture")));
        CloudRoster.Verified roster=CloudRoster.verify(V,EPOCH,owner,Files.readAllBytes(root.resolve("signed-roster")));
        byte[] pk8=Files.readAllBytes(root.resolve("author-fixture-pk8"));
        KeyPair signer;
        try{
            PrivateKey fixture=KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(pk8));
            signer=new KeyPair(writer(roster),fixture);
        }finally{Arrays.fill(pk8,(byte)0);}
        Originals originals=new Originals(media);
        Freeze frozen=Freeze.restore(roster,root.resolve("signed-census"));
        Store store=new Store(root.resolve("fake-s3"));
        must(store.objects.size()==1&&cold(store,roster,0)==null,"unexpected pre-restart objects or head");
        store.unresolved=store.objects.keySet().iterator().next();
        Prepared stage=Prepared.restore(frozen,androidMembers(frozen),root.resolve("first-pending"),roster);
        must(stage.toc.object.equals(store.unresolved),"restarted packet identity changed");
        Path ledger=root.resolve("ledger");
        BooleanSupplier live=()->frozen.permits(originals);
        List<VerifiedTable> tables=new ArrayList<>();
        tables.add(transaction(ledger,store,live,()->stage.upload(store,live)));
        String first=transaction(ledger,store,live,()->publish(store,frozen,"",tables,null,roster,signer,live));
        must(store.unknownGets==1&&store.puts==2&&store.roots==1,"restart repeated packet PUT or skipped exact readback");

        originals.paused=true; // No original source for the colder separate reader.
        Head early=cold(store,roster,1);
        must(early.sequence==1&&early.smallVisible==3&&early.frozenCount==4&&early.legacy.isEmpty(),"false completeness");
        CloudIndex plainIndex=new CloudIndex(V,RECOVERY,store);
        CloudMilestones oldHigh=CloudMilestones.admitted(root.resolve("v1-cold-empty"),roster,true);
        must(CloudArchiveProjection.read(plainIndex,roster,oldHigh,()->true).items.isEmpty(),"V1 reader saw V2 rows");
        int before=store.fullV2PackGets,ranges=store.ranges;
        long bodyBytes=store.rangeBytes;
        byte[] clip=null;
        for(String id:Arrays.asList("short","middle","clip")){
            byte[] member=selected(store,early,tables.get(0).key,id,roster,()->true);
            VirtualFile spec=originals.files.get(id);
            int from=spec.size/3,tail=Math.min(17,spec.size);
            must(Arrays.equals(Arrays.copyOfRange(member,from,from+tail),spec.slice(from,tail))
                &&Arrays.equals(Arrays.copyOfRange(member,spec.size-tail,spec.size),spec.slice(spec.size-tail,tail)),
                "selected frame random plaintext read differed");
            if(id.equals("clip"))clip=member;else Arrays.fill(member,(byte)0);
        }
        must(clip!=null&&store.fullV2PackGets==before&&store.ranges-ranges==3
            &&store.rangeBytes-bodyBytes==197+2L*media.length+3*TAG_LEN,"cold frame read fetched another frame or whole bundle");
        store.fault=Fault.NEIGHBOR;store.neighbor=stage.toc.frames.get(1).offset;
        reject(()->selected(store,early,tables.get(0).key,"clip",roster,()->true));
        java.util.concurrent.atomic.AtomicBoolean readerLease=new java.util.concurrent.atomic.AtomicBoolean(true);
        store.afterRange=()->readerLease.set(false);
        reject(()->selected(store,early,tables.get(0).key,"clip",roster,readerLease::get));
        must(store.fullV2PackGets==before,"denied selected frame fell back to the full packet");
        verifyStageA(store,first,stage,roster,signer,originals,nativeCheck);

        originals.paused=false;
        CloudWriter.Result big=null;int legacySlices=0;
        for(int slice=0;slice<4;slice++){
            legacySlices++;
            big=transaction(ledger,store,live,()->legacy(store,frozen,originals,Arrays.asList(originals.files.get("big")),
                root.resolve("old-writer"),roster,signer,live,1));
            if(big.complete)break;
            must(cold(store,roster,1).sequence==1,"unfinished legacy upload advanced V2 head");
        }
        must(big!=null&&legacySlices==3&&big.complete&&big.verified.rows.size()==1,"legacy writer did not resume");
        CloudIndex.Head legacy=big.verified;
        transaction(ledger,store,live,()->publish(store,frozen,first,tables,legacy,roster,signer,live));
        originals.paused=true;
        Head complete=cold(store,roster,2);
        must(complete.smallVisible==3&&complete.frozenCount==4&&complete.legacy.equals(legacy.object),"V2 lost prior or legacy row");
        CloudMilestones oldVisible=CloudMilestones.admitted(root.resolve("v1-cold-large-only"),roster,true);
        CloudArchiveProjection v1=CloudArchiveProjection.read(plainIndex,roster,oldVisible,()->true);
        must(v1.items.size()==1&&v1.items.get(0).row.id.equals("big"),"legacy and V2 namespaces were mixed");
        VirtualFile bigSource=originals.files.get("big");
        try(CloudRoute route=CloudRoute.open(new PackedFiles(V,RECOVERY,store),plainIndex,v1.items.get(0).row,null,()->true)){
            long boundary=8L*BLOCK-7;
            must(Arrays.equals(route.read(boundary,24),bigSource.slice(boundary,24))
                &&Arrays.equals(route.read(BLOCK+11,127),bigSource.slice(BLOCK+11,127)),"legacy random seek / pack boundary differed");
        }
        meter(store);
        return clip;
    }

    private static final String WRITER_PROOF=DOMAIN+"writer-proof/";
    private interface RootAccepted {void receive(String key)throws IOException;}
    /** Synthetic server separated from the coordinator and its exact V1 journal. */
    private static final class WriterRemote implements BundleWriteV2.Store {
        final Store data;final String identity;
        String lost,corrupt;boolean haltAfterRoot,forbidPut;
        RootAccepted accepted;
        WriterRemote(String identity,Map<String,byte[]> legacy){this.identity=identity;data=new Store();data.objects.putAll(legacy);}
        WriterRemote(String identity,Path disk)throws IOException{this.identity=identity;data=new Store(disk);}
        public String fixtureIdentity(){return identity;}
        public byte[] get(String exactAddress,int max)throws IOException{
            if(corrupt!=null&&objectKey(exactAddress,corrupt)&&data.objects.containsKey(exactAddress)){
                data.corruptGet=exactAddress;corrupt=null;
            }
            return data.get(exactAddress,max);
        }
        public byte[] exactRange(String key,long at,int n,long size)throws IOException{
            return strictReadStore(data).exactRange(key,at,n,size);
        }
        public void putIfAbsent(String key,byte[] encrypted)throws IOException{
            must(!forbidPut&&key.startsWith(PREFIX)&&Store.validStoredKey(key,encrypted)&&!data.objects.containsKey(key),
                "conditional upload attempted duplicate or foreign V1 destination");
            if(data.durableFixtureObjects!=null){
                Path record=data.durableFixtureObjects.resolve(Store.storageName(key));need(!Files.exists(record));
                writeStage(record,encode(out->{out.writeUTF(key);out.writeInt(encrypted.length);out.write(encrypted);}));
            }
            data.objects.put(key,encrypted.clone());data.puts++;
            if(objectKey(key,"head")){
                data.roots++;
                if(haltAfterRoot)Runtime.getRuntime().halt(73); // child VM only, after synthetic server fsync
                if(accepted!=null)accepted.receive(key);
            }
            if(lost!=null&&objectKey(key,lost)){lost=null;throw new IOException("Synthetic accepted response loss");}
        }
        public void close(){}
    }
    private static byte[] censusReceipt(Freeze freeze,Originals originals,BundleWriteV2.Admission admission,PrivateKey signer,
                                        String invalid)throws IOException{
        return BundleWriteV2.signFixture(BundleWriteV2.wire(out->{
            out.writeUTF(WRITER_PROOF+"full-census/"+admission.scopeId);
            out.writeUTF(freeze.id);out.writeInt(freeze.selected.size());
            for(VirtualFile f:originals.files.values()){
                out.writeUTF(f.id);out.writeLong(f.size);
                byte[] clear=f.slice(0,f.size);
                try{byte[] digest=hash(clear);if(f.id.equals(invalid))digest[0]^=1;out.write(digest);}
                finally{Arrays.fill(clear,(byte)0);}
            }
        }),signer);
    }
    private static Originals nativeWriterFiles(byte[] media)throws IOException{
        Originals files=new Originals(media);
        files.files.put("big",new VirtualFile("big",384*1024+17,42));
        files.files.put("old-tiny",new VirtualFile("old-tiny",1,15));
        return files;
    }
    /** Pre-seed and independently open V1 before any V2 preparation.
     * This is Stage D fixture code, never on an installed profile. */
    public static void androidWriterCrash(Path root,byte[] media,int pid,Runnable crash)throws Exception{
        Files.createDirectory(root);rng.nextBytes(RECOVERY);
        byte[] journalKey=new byte[32],backendId=new byte[32];rng.nextBytes(journalKey);rng.nextBytes(backendId);
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(256);
        KeyPair owner=gen.generateKeyPair(),writer=gen.generateKeyPair(),peer=gen.generateKeyPair();
        byte[] rosterWire=CloudRoster.sign(V,EPOCH,SHARE,Arrays.asList(new CloudRoster.Member(A,"Native fixture writer",writer.getPublic(),SHARE),
            new CloudRoster.Member(R,"Native fixture reader",peer.getPublic(),0)),owner.getPrivate());
        CloudRoster.Verified roster=CloudRoster.verify(V,EPOCH,owner.getPublic(),rosterWire);
        Originals originals=nativeWriterFiles(media);
        Freeze frozen=Freeze.capture(originals,roster,writer,root.resolve("trusted-full-census"));
        String backend="fixture/"+hex(backendId);
        WriterRemote remote=new WriterRemote(backend,root.resolve("fake-s3"));
        Path journal=root.resolve("writer-state"),ledger=root.resolve("budget-v1.log");
        CloudWriter.Result initial=transaction(ledger,remote.data,()->frozen.permits(originals),()->legacy(remote.data,frozen,originals,
            Arrays.asList(originals.files.get("big"),originals.files.get("old-tiny")),root.resolve("seed-v1"),roster,writer,()->frozen.permits(originals)));
        must(initial.complete&&initial.verified.rows.size()==2&&remote.data.roots==0,"legacy prerequisite not seeded first");
        originals.paused=true; // Original source is off for the first independent V1 open.
        byte[] oldWitness=nativeLegacyWitness(root,remote.data,roster,originals,initial.verified.object);
        writeStage(root.resolve("old-v1-before-v2"),oldWitness);
        originals.paused=false;
        String scope=V+"/"+EPOCH+"/"+roster.fingerprint+"/"+backend;
        long expires=System.currentTimeMillis()+1800000;
        byte[] ack=BundleWriteV2.signFixture(BundleWriteV2.wire(out->out.writeUTF(
            WRITER_PROOF+"reads-v2/"+scope+"/"+A+"/"+R+"/"+expires)),peer.getPrivate());
        byte[] permit=BundleWriteV2.signFixture(BundleWriteV2.wire(out->{
            out.writeUTF(WRITER_PROOF+"permit/"+scope);out.writeUTF(A);out.writeUTF(R);out.writeLong(SHARE);out.writeLong(expires);
            out.writeUTF(initial.verified.object);out.writeUTF(hex(hash(ack)));
        }),owner.getPrivate());
        BundleWriteV2.Admission admission=BundleWriteV2.authorizeFixture(V,EPOCH,owner.getPublic(),rosterWire,backend,permit,ack);
        byte[] censusReceipt=censusReceipt(frozen,originals,admission,writer.getPrivate(),"");
        BundleWriteV2.Census census=BundleWriteV2.authorizedCensus(admission,censusReceipt);
        Prepared stage=Prepared.create(frozen,originals,groups(frozen,Arrays.asList("clip","short")).get(0),writer,roster,root.resolve("first-frame"));
        writeStage(root.resolve("synthetic-writer-keys"),encode(out->{
            out.writeUTF(backend);
            for(byte[] b:Arrays.asList(owner.getPublic().getEncoded(),writer.getPrivate().getEncoded(),rosterWire,permit,ack,censusReceipt,RECOVERY,journalKey)){
                out.writeInt(b.length);out.write(b);
            }
        }));
        BundleWriteV2.Pin genesis=new BundleWriteV2.Pin(0,"");
        BooleanSupplier live=()->frozen.permits(originals);
        BundleWriteV2.stageFixture(journal,ledger,admission,census,genesis,true,RECOVERY,journalKey,stage.packet,stage.table,live,null);
        int seeded=remote.data.puts;
        remote.accepted=key->{
            must(remote.data.roots==1&&remote.data.puts==seeded+3&&remote.data.objects.containsKey(key),"early process cut");
            writeStage(root.resolve("accepted-before-ack"),encode(out->{out.writeInt(pid);out.writeUTF(key);}));
            crash.run();throw new AssertionError("Fixture process did not terminate");
        };
        BundleWriteV2.finishFixture(journal,ledger,admission,census,genesis,RECOVERY,journalKey,writer.getPrivate(),remote,live,null);
        throw new AssertionError("Fixture returned from root acceptance before process termination");
    }

    /** New process proves exact positive reconciliation with all PUTs forbidden,
     * then appends a separately authorized batch and reopens old V1 bytes. */
    public static void androidWriterResume(Path root,byte[] media,int pid,MemberCheck clipCheck)throws Exception{
        String expectedRoot;
        try(DataInputStream in=new DataInputStream(Files.newInputStream(root.resolve("accepted-before-ack")))){
            int first=in.readInt();expectedRoot=in.readUTF();
            must(first>0&&first!=pid&&objectKey(expectedRoot,"head")&&in.read()==-1,"fixture did not restart from accepted root");
        }
        byte[][] keys=new byte[8][];String backend;
        try(DataInputStream in=new DataInputStream(Files.newInputStream(root.resolve("synthetic-writer-keys")))){
            backend=in.readUTF();
            for(int i=0;i<keys.length;i++){
                int length=in.readInt();need(length>0&&length<=128*1024);keys[i]=new byte[length];in.readFully(keys[i]);
            }
            need(in.read()==-1&&keys[6].length==32&&keys[7].length==32);
        }
        try{
            System.arraycopy(keys[6],0,RECOVERY,0,32);byte[] journalKey=keys[7];
            PublicKey owner=CloudGrant.publicKey(keys[0]);
            BundleWriteV2.Admission admission=BundleWriteV2.authorizeFixture(V,EPOCH,owner,keys[2],backend,keys[3],keys[4]);
            CloudRoster.Verified roster=admission.roster;
            PrivateKey writer=KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(keys[1]));
            KeyPair signer=new KeyPair(roster.members.get(A).signingKey,writer);
            BundleWriteV2.Census census=BundleWriteV2.authorizedCensus(admission,keys[5]);
            Originals originals=nativeWriterFiles(media);
            Freeze frozen=Freeze.restore(roster,root.resolve("trusted-full-census"));
            WriterRemote remote=new WriterRemote(backend,root.resolve("fake-s3"));
            originals.paused=true;
            must(Arrays.equals(Files.readAllBytes(root.resolve("old-v1-before-v2")),
                nativeLegacyWitness(root,remote.data,roster,originals,admission.legacy)),"V1 exact snapshot changed across process cut");
            byte[] accepted=remote.data.objects.get(expectedRoot);
            must(accepted!=null&&remote.data.objects.keySet().stream().filter(k->k.startsWith(PREFIX)).count()==3,
                "accepted V2 root not durably restored");
            Path journal=root.resolve("writer-state"),ledger=root.resolve("budget-v1.log");
            BundleWriteV2.Pin genesis=new BundleWriteV2.Pin(0,"");
            remote.forbidPut=true;int before=remote.data.requests();
            reject(()->BundleWriteV2.finishFixture(journal,ledger,admission,census,genesis,RECOVERY,journalKey,writer,remote,
                ()->frozen.permits(originals),null));
            must(remote.data.requests()==before,"paused writer made calls");
            originals.paused=false;
            before=remote.data.gets;
            BundleWriteV2.Pin first=BundleWriteV2.finishFixture(journal,ledger,admission,census,genesis,RECOVERY,journalKey,writer,remote,
                ()->frozen.permits(originals),null);
            must(first.sequence==1&&expectedRoot.equals(PREFIX+"head/"+first.hash)&&remote.data.puts==0&&remote.data.gets>=before+3
                 &&Arrays.equals(accepted,remote.data.objects.get(expectedRoot)),"Native restart did not prove exact independent root+object readback");
            originals.paused=true;
            BundleReadV2.VerifiedIndex known=BundleReadV2.pinnedFixtureIndex(roster,A,first.sequence,first.hash,remote,()->true);
            BundleReadV2.Member clip=known.tableAt(0,RECOVERY,remote,()->true).member("clip");
            clipCheck.verify(new BoundFixtureMember(clip,remote.data)); // Actual SpaceFile source on Android.
            originals.paused=false;
            originals.files.put("new-native",new VirtualFile("new-native",817,5));
            Freeze fresh=Freeze.capture(originals,roster,signer,root.resolve("new-frozen-census"));
            BundleWriteV2.Census approved=BundleWriteV2.authorizedCensus(admission,censusReceipt(fresh,originals,admission,writer,""));
            Planned next=groups(fresh,Arrays.asList("middle","new-native")).get(0);
            Prepared stage=Prepared.create(fresh,originals,next,signer,roster,root.resolve("next-frame"));
            BooleanSupplier live=()->fresh.permits(originals);
            BundleWriteV2.stageFixture(journal,ledger,admission,approved,first,false,RECOVERY,journalKey,stage.packet,stage.table,live,null);
            remote.forbidPut=false;
            BundleWriteV2.Pin second=BundleWriteV2.finishFixture(journal,ledger,admission,approved,first,RECOVERY,journalKey,writer,remote,live,null);
            must(second.sequence==2&&remote.data.puts==3&&remote.data.roots==1&&Arrays.equals(accepted,remote.data.objects.get(expectedRoot)),
                "Native append rewrote or duplicated a previously verified root");
            originals.paused=true;
            verifyCoordinatorReader(remote,roster,first,originals,0,"clip");
            verifyCoordinatorReader(remote,roster,second,originals,0,"clip");
            verifyCoordinatorReader(remote,roster,second,originals,1,"new-native");
            must(Arrays.equals(Files.readAllBytes(root.resolve("old-v1-before-v2")),
                nativeLegacyWitness(root,remote.data,roster,originals,admission.legacy)),"V2 append touched the exact V1 archive");
        }finally{
            for(byte[] key:keys)Arrays.fill(key,(byte)0);
            Arrays.fill(RECOVERY,(byte)0);
        }
    }

    private static byte[] nativeLegacyWitness(Path root,Store store,CloudRoster.Verified roster,Originals source,String expectedHead)throws Exception{
        must(source.paused,"legacy source must not be used by cold reader");
        CloudIndex index=new CloudIndex(V,RECOVERY,store);Path file=root.resolve("pinned-v1-reader");
        CloudMilestones trusted=CloudMilestones.admitted(file,roster,!Files.exists(file));
        CloudArchiveProjection archive=CloudArchiveProjection.read(index,roster,trusted,()->true);
        CloudIndex.Checkpoint head=trusted.get(A);
        must(head!=null&&head.object.equals(expectedHead)&&archive.items.size()==2,"V1 root or visible IDs changed");
        Map<String,String> rows=new TreeMap<>();
        for(CloudArchiveProjection.Entry e:archive.items){
            must(e.author.equals(A)&&(e.row.id.equals("old-tiny")||e.row.id.equals("big")),"wrong V1 visible row");
            VirtualFile witness=source.files.get(e.row.id);
            must(witness.size==e.row.size,"V1 row length changed");
            try(CloudRoute open=CloudRoute.open(new PackedFiles(V,RECOVERY,store),index,e.row,null,()->true)){
                byte[] original=witness.slice(0,witness.size),copy=open.read(0,witness.size);
                try{
                    byte[] digest=hash(copy);must(Arrays.equals(copy,original)&&MessageDigest.isEqual(digest,open.expectedHash()),"V1 old bytes changed");
                    must(rows.put(e.row.id,hex(digest))==null,"duplicate V1 row");
                }finally{Arrays.fill(original,(byte)0);Arrays.fill(copy,(byte)0);}
            }
        }
        return encode(out->{
            out.writeUTF(head.object);out.writeLong(head.sequence);out.writeInt(rows.size());
            for(Map.Entry<String,String> e:rows.entrySet()){out.writeUTF(e.getKey());out.writeUTF(e.getValue());}
            for(Map.Entry<String,byte[]> e:store.objects.entrySet())if(e.getKey().startsWith("space-v1/")){
                out.writeUTF(e.getKey());out.writeUTF(hex(hash(e.getValue())));
            }
        });
    }

    /** This object is synthetic/writer-owned; no service credentials. */
    static final class TlsBundle {
        final BundleWriteV2.Admission admission;
        final BundleWriteV2.Census census;
        final Path journal,ledger;
        final String pack;
        final int packLength;
        private final PrivateKey writer;
        private final byte[] recovery,journalKey,expected;
        private TlsBundle(BundleWriteV2.Admission admission,BundleWriteV2.Census census,Path journal,Path ledger,PrivateKey writer,
                          Prepared stage,byte[] journalKey,byte[] expected){
            this.admission=admission;this.census=census;this.journal=journal;this.ledger=ledger;
            this.writer=writer;this.journalKey=journalKey;this.expected=expected;recovery=RECOVERY.clone();
            pack=stage.toc.object;packLength=stage.packet.length;
        }
        BundleWriteV2.Pin finish(BundleWriteV2.Store remote)throws IOException{
            return BundleWriteV2.finishFixture(journal,ledger,admission,census,new BundleWriteV2.Pin(0,""),recovery,
                journalKey,writer,remote,()->true,null);
        }
        void verifySelected(BundleWriteV2.Pin pin,BundleReadV2.ReadStore transport)throws IOException{
            BundleReadV2.VerifiedIndex rows=BundleReadV2.pinnedFixtureIndex(admission.roster,A,pin.sequence,pin.hash,transport,()->true);
            BundleReadV2.Member member=rows.tableAt(0,recovery,transport,()->true).member("clip");
            try(BundleReadV2.Session selected=member.open(recovery,transport,()->true)){
                must(Arrays.equals(selected.read(0,expected.length),expected)&&
                    Arrays.equals(selected.read(11,17),Arrays.copyOfRange(expected,11,28)),"TLS-selected bytes differ");
            }
        }
        int expectedFrameLength(){return expected.length+TAG_LEN;}
    }
    static TlsBundle tlsFixture(Path root,String backend)throws Exception{
        Files.createDirectory(root);rng.nextBytes(RECOVERY);
        byte[] journalKey=new byte[32],media=new byte[4096];rng.nextBytes(journalKey);rng.nextBytes(media);
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(256);
        KeyPair owner=gen.generateKeyPair(),writer=gen.generateKeyPair(),peer=gen.generateKeyPair();
        byte[] rosterWire=CloudRoster.sign(V,EPOCH,SHARE,Arrays.asList(new CloudRoster.Member(A,"TLS fixture writer",writer.getPublic(),SHARE),
            new CloudRoster.Member(R,"TLS fixture reader",peer.getPublic(),0)),owner.getPrivate());
        CloudRoster.Verified roster=CloudRoster.verify(V,EPOCH,owner.getPublic(),rosterWire);
        String scope=V+"/"+EPOCH+"/"+roster.fingerprint+"/"+backend;
        long expires=System.currentTimeMillis()+1800000;
        byte[] ack=BundleWriteV2.signFixture(BundleWriteV2.wire(out->out.writeUTF(
            WRITER_PROOF+"reads-v2/"+scope+"/"+A+"/"+R+"/"+expires)),peer.getPrivate());
        byte[] permit=BundleWriteV2.signFixture(BundleWriteV2.wire(out->{
            out.writeUTF(WRITER_PROOF+"permit/"+scope);out.writeUTF(A);out.writeUTF(R);out.writeLong(SHARE);out.writeLong(expires);
            out.writeUTF("");out.writeUTF(hex(hash(ack)));
        }),owner.getPrivate());
        BundleWriteV2.Admission admission=BundleWriteV2.authorizeFixture(V,EPOCH,owner.getPublic(),rosterWire,backend,permit,ack);
        Originals originals=new Originals(media);originals.files.remove("big");
        Freeze freeze=Freeze.capture(originals,roster,writer,root.resolve("trusted-full-census"));
        BundleWriteV2.Census census=BundleWriteV2.authorizedCensus(admission,censusReceipt(freeze,originals,admission,writer.getPrivate(),""));
        Planned members=groups(freeze,Arrays.asList("clip","middle","short")).get(0);
        Prepared stage=Prepared.create(freeze,originals,members,writer,roster,root.resolve("framed"));
        Path journal=root.resolve("writer-state"),ledger=root.resolve("budget-v1.log");
        try(CloudLedger initialized=new CloudLedger(ledger.toFile(),SHARE,true)){
            must(initialized.accounted()==0,"fixture must start with an empty ledger");
        }
        BundleWriteV2.stageFixture(journal,ledger,admission,census,new BundleWriteV2.Pin(0,""),true,RECOVERY,journalKey,
            stage.packet,stage.table,()->true,null);
        return new TlsBundle(admission,census,journal,ledger,writer.getPrivate(),stage,journalKey,media);
    }

    private static void stageBWriter(Path root)throws Exception{
        new Random(88).nextBytes(RECOVERY);
        byte[] journalKey=new byte[32];rng.nextBytes(journalKey);
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(256);
        KeyPair owner=gen.generateKeyPair(),writer=gen.generateKeyPair(),peer=gen.generateKeyPair();
        byte[] rosterWire=CloudRoster.sign(V,EPOCH,SHARE,Arrays.asList(new CloudRoster.Member(A,"Writer",writer.getPublic(),SHARE),
            new CloudRoster.Member(R,"Reader",peer.getPublic(),0)),owner.getPrivate());
        CloudRoster.Verified roster=CloudRoster.verify(V,EPOCH,owner.getPublic(),rosterWire);
        byte[] media=new byte[4096];new Random(111).nextBytes(media);
        Originals originals=new Originals(media);originals.files.put("big",new VirtualFile("big",140*1024+17,42));
        Freeze frozen=Freeze.capture(originals,roster,writer,root.resolve("frozen-census"));
        Store old=new Store();Path ledgerBase=root.resolve("legacy-ledger");
        CloudWriter.Result v1=transaction(ledgerBase,old,()->true,()->legacy(old,frozen,originals,
            Collections.singletonList(originals.files.get("big")),root.resolve("legacy"),roster,writer,()->true));
        must(v1.complete,"legacy fixture not pinned");String legacyHead=v1.verified.object;long baseline=old.accounted;
        String backend="fixture/"+hex(hash(text("independent-staged-writer-backend")));
        String scope=V+"/"+EPOCH+"/"+roster.fingerprint+"/"+backend;
        long expires=System.currentTimeMillis()+3600000;
        byte[] ack=BundleWriteV2.signFixture(BundleWriteV2.wire(out->out.writeUTF(
            WRITER_PROOF+"reads-v2/"+scope+"/"+A+"/"+R+"/"+expires)),peer.getPrivate());
        byte[] permit=BundleWriteV2.signFixture(BundleWriteV2.wire(out->{
            out.writeUTF(WRITER_PROOF+"permit/"+scope);out.writeUTF(A);out.writeUTF(R);out.writeLong(SHARE);out.writeLong(expires);
            out.writeUTF(legacyHead);out.writeUTF(hex(hash(ack)));
        }),owner.getPrivate());
        reject(()->BundleWriteV2.authorizeFixture(V,EPOCH,owner.getPublic(),rosterWire,backend,permit,null));
        reject(()->BundleWriteV2.authorizeFixture(V,EPOCH,peer.getPublic(),rosterWire,backend,permit,ack));
        reject(()->BundleWriteV2.authorizeFixture(V,EPOCH+1,owner.getPublic(),rosterWire,backend,permit,ack));
        BundleWriteV2.Admission admitted=BundleWriteV2.authorizeFixture(V,EPOCH,owner.getPublic(),rosterWire,backend,permit,ack);
        byte[] censusWire=censusReceipt(frozen,originals,admitted,writer.getPrivate(),"");
        BundleWriteV2.Census census=BundleWriteV2.authorizedCensus(admitted,censusWire);
        BundleWriteV2.Census changed=BundleWriteV2.authorizedCensus(admitted,censusReceipt(frozen,originals,admitted,writer.getPrivate(),"clip"));
        Prepared batch=Prepared.create(frozen,originals,groups(frozen,Arrays.asList("clip","short")).get(0),writer,roster,root.resolve("first-wires"));
        BundleWriteV2.Pin genesis=new BundleWriteV2.Pin(0,"");
        Path process=Files.createDirectory(root.resolve("actual-jvm-restart"));
        Path processLedger=Files.copy(ledgerBase,process.resolve("budget"));
        writeStage(process.resolve("keys"),encode(out->{
            out.writeUTF(backend);
            for(byte[] b:Arrays.asList(owner.getPublic().getEncoded(),writer.getPrivate().getEncoded(),rosterWire,permit,ack,censusWire,journalKey,RECOVERY)){
                out.writeInt(b.length);out.write(b);
            }
        }));
        BundleWriteV2.stageFixture(process.resolve("batch"),processLedger,admitted,census,genesis,true,RECOVERY,journalKey,
            batch.packet,batch.table,()->true,null);
        must(stageBProcess(process,"accepted-before-reply")==73,"fault did not halt child after accepted root");
        WriterRemote disk=new WriterRemote(backend,process.resolve("remote"));
        must(disk.data.objects.size()==3,"accepted root not durable on fake provider");
        String retained=disk.data.objects.keySet().stream().filter(k->objectKey(k,"head")).findFirst().orElseThrow(AssertionError::new);
        must(stageBProcess(process,"reconcile-exact")==0,"new JVM did not finish exact acknowledge");
        byte[] ackPin=Files.readAllBytes(process.resolve("ack"));
        must(retained.endsWith(new String(ackPin,java.nio.charset.StandardCharsets.UTF_8)),"new process changed the accepted root digest");
        System.out.println("PASS Stage B separate JVMs: abrupt halt after accepted root, durable restart and zero replay PUTs");
        for(BundleWriteV2.Phase phase:BundleWriteV2.Phase.values())for(boolean after:new boolean[]{false,true}){
            Path directory=Files.createDirectory(root.resolve(phase.name()+"-"+after));
            Path ledger=Files.copy(ledgerBase,directory.resolve("budget-v1.log")),journal=directory.resolve("batch");
            WriterRemote remote=new WriterRemote(backend,old.objects);
            BundleWriteV2.Fault crash=(state,durable)->{
                if(state==phase&&durable==after)throw new IOException("Synthetic process boundary");
            };
            // Every resume reopens and verifies the on-disk checkpoint and shared ledger.
            if(phase==BundleWriteV2.Phase.STAGE){
                reject(()->BundleWriteV2.stageFixture(journal,ledger,admitted,census,genesis,true,RECOVERY,journalKey,batch.packet,batch.table,()->true,crash));
                must(Files.exists(journal)==after&&remote.data.puts==0,"stage crash contacted provider");
                if(!after)BundleWriteV2.stageFixture(journal,ledger,admitted,census,genesis,true,RECOVERY,journalKey,batch.packet,batch.table,()->true,null);
            }else{
                BundleWriteV2.stageFixture(journal,ledger,admitted,census,genesis,true,RECOVERY,journalKey,batch.packet,batch.table,()->true,null);
                reject(()->BundleWriteV2.finishFixture(journal,ledger,admitted,census,genesis,RECOVERY,journalKey,writer.getPrivate(),remote,()->true,crash));
                must(remote.data.roots==(phase==BundleWriteV2.Phase.PUBLISHED?1:0),"root visibility crossed wrong durability boundary");
            }
            BundleWriteV2.Pin pin=BundleWriteV2.finishFixture(journal,ledger,admitted,census,genesis,RECOVERY,journalKey,writer.getPrivate(),remote,()->true,null);
            must(pin.sequence==1&&remote.data.puts==3&&remote.data.roots==1,"restarted clock duplicated object or root");
            must(BundleWriteV2.finishFixture(journal,ledger,admitted,census,genesis,RECOVERY,journalKey,writer.getPrivate(),remote,()->true,null).same(pin),
                "durable published witness was not idempotent");
            verifyCoordinatorReader(remote,roster,pin,originals,0,"clip");
        }

        for(String kind:Arrays.asList("pack","table","head")){
            Path directory=Files.createDirectory(root.resolve("lost-"+kind));
            Path ledger=Files.copy(ledgerBase,directory.resolve("budget-v1.log")),journal=directory.resolve("batch");
            WriterRemote remote=new WriterRemote(backend,old.objects);remote.lost=kind;
            BundleWriteV2.stageFixture(journal,ledger,admitted,census,genesis,true,RECOVERY,journalKey,batch.packet,batch.table,()->true,null);
            reject(()->BundleWriteV2.finishFixture(journal,ledger,admitted,census,genesis,RECOVERY,journalKey,writer.getPrivate(),remote,()->true,null));
            int stopped=remote.data.requests();
            reject(()->BundleWriteV2.finishFixture(journal,ledger,admitted,census,genesis,RECOVERY,journalKey,writer.getPrivate(),remote,()->false,null));
            must(remote.data.requests()==stopped,"revoked epoch resumed a pending response");
            BundleWriteV2.Pin pin=BundleWriteV2.finishFixture(journal,ledger,admitted,census,genesis,RECOVERY,journalKey,writer.getPrivate(),remote,()->true,null);
            must(remote.data.puts==3&&remote.data.roots==1,"lost response produced duplicate PUT");
            verifyCoordinatorReader(remote,roster,pin,originals,0,"clip");
        }

        Path noRoom=Files.createDirectory(root.resolve("old-ledger-at-cap"));
        Path capLedger=Files.copy(ledgerBase,noRoom.resolve("budget")),capJournal=noRoom.resolve("batch");
        try(CloudLedger ledger=new CloudLedger(capLedger.toFile(),SHARE,false)){
            for(int i=1;ledger.accounted()<SHARE;i++){
                int length=(int)Math.min(SHARE-ledger.accounted(),8*1024*1024);
                ledger.reserve("space-v1/"+V+"/pack/"+hex(hash(text("cap-fill-"+i))),length);
            }
        }
        WriterRemote blocked=new WriterRemote(backend,old.objects);
        BundleWriteV2.stageFixture(capJournal,capLedger,admitted,census,genesis,true,RECOVERY,journalKey,
            batch.packet,batch.table,()->true,null);
        try{
            BundleWriteV2.finishFixture(capJournal,capLedger,admitted,census,genesis,RECOVERY,journalKey,writer.getPrivate(),blocked,()->true,null);
            throw new AssertionError("V2 escaped the previous ledger cap");
        }catch(CloudLedger.Limit expected){}
        must(blocked.data.requests()==0,"over-limit V2 operation reached provider");

        Path missing=Files.createDirectory(root.resolve("pending-then-pruned"));
        Path missingLedger=Files.copy(ledgerBase,missing.resolve("budget")),missingJournal=missing.resolve("batch");
        WriterRemote pruned=new WriterRemote(backend,old.objects);
        BundleWriteV2.stageFixture(missingJournal,missingLedger,admitted,census,genesis,true,RECOVERY,journalKey,
            batch.packet,batch.table,()->true,null);
        reject(()->BundleWriteV2.finishFixture(missingJournal,missingLedger,admitted,census,genesis,RECOVERY,journalKey,writer.getPrivate(),pruned,()->true,
            (phase,durable)->{if(phase==BundleWriteV2.Phase.ROOT_PENDING&&durable)throw new IOException("Synthetic checkpoint cut");}));
        pruned.data.objects.remove(addressed("table",batch.table));
        reject(()->BundleWriteV2.finishFixture(missingJournal,missingLedger,admitted,census,genesis,RECOVERY,journalKey,writer.getPrivate(),pruned,()->true,null));
        must(pruned.data.puts==2&&pruned.data.roots==0,"missing previously verified table was silently recreated/published");

        Path ledger=Files.copy(ledgerBase,root.resolve("budget-v1.log")),journal=root.resolve("batch");
        WriterRemote remote=new WriterRemote(backend,old.objects);
        reject(()->BundleWriteV2.stageFixture(journal,ledger,admitted,changed,genesis,true,RECOVERY,journalKey,batch.packet,batch.table,()->true,null));
        BundleWriteV2.stageFixture(journal,ledger,admitted,census,genesis,true,RECOVERY,journalKey,batch.packet,batch.table,()->true,null);
        int untouched=remote.data.requests();
        reject(()->BundleWriteV2.finishFixture(journal,ledger,admitted,census,genesis,RECOVERY,RECOVERY,writer.getPrivate(),remote,()->true,null));
        reject(()->BundleWriteV2.finishFixture(journal,ledger,admitted,census,genesis,RECOVERY,journalKey,peer.getPrivate(),remote,()->true,null));
        reject(()->BundleWriteV2.finishFixture(journal,ledger,admitted,census,genesis,RECOVERY,journalKey,writer.getPrivate(),
            new WriterRemote("fixture/"+hex(hash(text("foreign"))),old.objects),()->true,null));
        try(CloudLedger lock=new CloudLedger(ledger.toFile(),SHARE,false)){
            reject(()->BundleWriteV2.finishFixture(journal,ledger,admitted,census,genesis,RECOVERY,journalKey,writer.getPrivate(),remote,()->true,null));
        }
        must(remote.data.requests()==untouched,"wrong writer, backend, or concurrent guard contacted provider");
        byte[] saved=Files.readAllBytes(journal),bad=saved.clone();bad[bad.length-1]^=1;writeStage(journal,bad);
        reject(()->BundleWriteV2.finishFixture(journal,ledger,admitted,census,genesis,RECOVERY,journalKey,writer.getPrivate(),remote,()->true,null));
        must(remote.data.requests()==untouched,"damaged checkpoint contacted provider");writeStage(journal,saved);
        remote.corrupt="table";
        reject(()->BundleWriteV2.finishFixture(journal,ledger,admitted,census,genesis,RECOVERY,journalKey,writer.getPrivate(),remote,()->true,null));
        must(remote.data.puts==2&&remote.data.roots==0,"root from unverified table");
        BundleWriteV2.Pin first=BundleWriteV2.finishFixture(journal,ledger,admitted,census,genesis,RECOVERY,journalKey,writer.getPrivate(),remote,()->true,null);
        originals.files.put("new-small",new VirtualFile("new-small",83,43));
        Freeze appended=Freeze.capture(originals,roster,writer,root.resolve("appended-census"));
        BundleWriteV2.Census fresh=BundleWriteV2.authorizedCensus(admitted,censusReceipt(appended,originals,admitted,writer.getPrivate(),""));
        Planned changedCensusPlan=groups(appended,Arrays.asList("middle","new-small")).get(0);
        Prepared next=Prepared.create(appended,originals,changedCensusPlan,writer,roster,root.resolve("second-wires"));
        BundleWriteV2.stageFixture(journal,ledger,admitted,fresh,first,false,RECOVERY,journalKey,next.packet,next.table,()->true,null);
        int stopped=remote.data.requests();
        reject(()->BundleWriteV2.finishFixture(journal,ledger,admitted,census,first,RECOVERY,journalKey,writer.getPrivate(),remote,()->true,null));
        reject(()->BundleWriteV2.finishFixture(journal,ledger,admitted,fresh,genesis,RECOVERY,journalKey,writer.getPrivate(),remote,()->true,null));
        must(remote.data.requests()==stopped,"stale predecessor queried provider");
        String firstAddress=PREFIX+"head/"+first.hash;
        byte[] prior=remote.data.objects.remove(firstAddress);
        reject(()->BundleWriteV2.finishFixture(journal,ledger,admitted,fresh,first,RECOVERY,journalKey,writer.getPrivate(),remote,()->true,null));
        must(remote.data.puts==3&&remote.data.roots==1,"missing pinned predecessor changed archive");
        remote.data.objects.put(firstAddress,prior);
        BundleWriteV2.Pin second=BundleWriteV2.finishFixture(journal,ledger,admitted,fresh,first,RECOVERY,journalKey,writer.getPrivate(),remote,()->true,null);
        must(remote.data.puts==6&&remote.data.roots==2&&Arrays.equals(prior,remote.data.objects.get(firstAddress)),"prior immutable root changed");
        verifyCoordinatorReader(remote,roster,first,originals,0,"clip");
        verifyCoordinatorReader(remote,roster,second,originals,0,"clip");
        verifyCoordinatorReader(remote,roster,second,originals,1,"middle");
        verifyCoordinatorReader(remote,roster,second,originals,1,"new-small");
        CloudIndex index=new CloudIndex(V,RECOVERY,remote.data);
        CloudMilestones high=CloudMilestones.admitted(root.resolve("old-reader"),roster,true);
        CloudArchiveProjection projection=CloudArchiveProjection.read(index,roster,high,()->true);
        must(projection.items.size()==1&&projection.items.get(0).row.id.equals("big"),"old V1 archive changed");
        try(CloudRoute route=CloudRoute.open(new PackedFiles(V,RECOVERY,remote.data),index,projection.items.get(0).row,null,()->true)){
            must(Arrays.equals(route.read(140*1024,17),originals.files.get("big").slice(140*1024,17)),"V1 tail changed");
        }
        long billed=remote.data.objects.entrySet().stream().filter(e->e.getKey().startsWith(PREFIX))
            .mapToLong(e->BucketCost.objectBillableBytes(e.getValue().length)).sum();
        try(CloudLedger budget=new CloudLedger(ledger.toFile(),SHARE,false)){
            must(budget.accounted()==baseline+billed,"second format escaped the old per-device ledger");
        }
        System.out.println("PASS Stage B: both sides of 3 durable boundaries; lost pack/TOC/root replies; exact V1/V2 reads, shared ledger and revoke");
    }
    private static int stageBProcess(Path disk,String phase)throws Exception{
        return new ProcessBuilder(Paths.get(System.getProperty("java.home"),"bin","java").toString(),"-ea",
            "-cp",System.getProperty("java.class.path"),BundleRangesV2Test.class.getName(),disk.toString(),
            "--writer-subprocess",phase).inheritIO().start().waitFor();
    }
    private static void stageBSubprocess(Path root,String phase)throws Exception{
        String backend;byte[][] entries=new byte[8][];
        try(DataInputStream in=new DataInputStream(Files.newInputStream(root.resolve("keys")))){
            backend=in.readUTF();
            for(int i=0;i<entries.length;i++){
                int size=in.readInt();need(size>0&&size<=128*1024);entries[i]=new byte[size];in.readFully(entries[i]);
            }
            need(in.read()==-1);
        }
        PublicKey owner=CloudGrant.publicKey(entries[0]);
        PrivateKey writer=KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(entries[1]));
        BundleWriteV2.Admission scope=BundleWriteV2.authorizeFixture(V,EPOCH,owner,entries[2],backend,entries[3],entries[4]);
        BundleWriteV2.Census census=BundleWriteV2.authorizedCensus(scope,entries[5]);
        WriterRemote remote=new WriterRemote(backend,root.resolve("remote"));
        remote.haltAfterRoot=phase.equals("accepted-before-reply");
        remote.forbidPut=phase.equals("reconcile-exact");
        must(remote.haltAfterRoot||remote.forbidPut,"not an explicit child test phase");
        BundleWriteV2.Pin recovered=BundleWriteV2.finishFixture(root.resolve("batch"),root.resolve("budget"),
            scope,census,new BundleWriteV2.Pin(0,""),entries[7],entries[6],writer,remote,()->true,null);
        must(remote.forbidPut&&remote.data.puts==0&&recovered.sequence==1,"positive acknowledgement replayed an unknown root");
        writeStage(root.resolve("ack"),text(recovered.hash));
    }
    private static void verifyCoordinatorReader(WriterRemote remote,CloudRoster.Verified roster,BundleWriteV2.Pin pin,Originals originals,
                                                int table,String id)throws Exception{
        BundleReadV2.VerifiedIndex rows=BundleReadV2.pinnedFixtureIndex(roster,A,pin.sequence,pin.hash,remote,()->true);
        BundleReadV2.Member member=rows.tableAt(table,RECOVERY,remote,()->true).member(id);
        try(BundleReadV2.Session selected=member.open(RECOVERY,remote,()->true)){
            must(Arrays.equals(selected.read(0,(int)member.size()),originals.files.get(id).slice(0,(int)member.size())),
                "cold receiver opened wrong exact archived bytes");
        }
    }

    public static void main(String[] args)throws Exception{
        Path root=Paths.get(args[0]);
        if(args.length==2&&args[1].equals("--writer")){stageBWriter(root);return;}
        if(args.length==3&&args[1].equals("--writer-subprocess")){stageBSubprocess(root,args[2]);return;}
        new Random(10).nextBytes(RECOVERY);
        KeyPairGenerator kg=KeyPairGenerator.getInstance("EC");kg.initialize(256);
        KeyPair signer=kg.generateKeyPair();KeyPair owner=kg.generateKeyPair();KeyPair reader=kg.generateKeyPair();
        byte[] signed=CloudRoster.sign(V,EPOCH,SHARE,Arrays.asList(new CloudRoster.Member(A,"Author",signer.getPublic(),SHARE),
            new CloudRoster.Member(R,"Cold viewer",reader.getPublic(),0)),owner.getPrivate());
        CloudRoster.Verified roster=CloudRoster.verify(V,1,owner.getPublic(),signed);
        Originals originals=new Originals();Path frozenFile=root.resolve("frozen-state");
        Freeze inventory=Freeze.capture(originals,roster,signer,frozenFile);
        long logical=inventory.selected.values().stream().mapToLong(x->x.size).sum();
        BooleanSupplier live=()->inventory.permits(originals);
        Store control=new Store();int legacySlices=0;
        while(true){
            legacySlices++;must(legacySlices<=20,"legacy writer stalled");
            if(transaction(root.resolve("legacy-ledger"),control,live,()->legacy(control,inventory,originals,
                new ArrayList<>(inventory.selected.values()),root.resolve("legacy-all"),roster,signer,live)).complete)break;
            must(control.objects.keySet().stream().noneMatch(k->k.contains("/catalog/")),"unexpected legacy early catalogue");
        }
        meter(control);
        System.out.printf("V1 control files=%d logical=%d requests=%d PUT=%d network-up=%d object-GET-down=%d first-open-slice=%d%n",
            inventory.selected.size(),logical,control.requests(),control.puts,control.wireUp,control.wireDown,legacySlices);
        control.objects.clear();

        Store store=new Store();Path ledger=root.resolve("v2-and-legacy-ledger"),stage=root.resolve("small-first-stage");
        List<String> small=new ArrayList<>(inventory.selected.keySet());small.remove("big");
        List<Planned> plan=groups(inventory,small);Planned firstGroup=plan.get(0);
        Prepared original=Prepared.create(inventory,originals,firstGroup,signer,roster,stage);
        store.interruptAfterFirstV2=()->originals.paused=true;int before=store.requests();
        reject(()->transaction(ledger,store,live,()->original.upload(store,live)));
        int retryTraffic=store.requests()-before;
        must(store.puts==1&&store.roots==0&&cold(store,roster,0)==null,"published interrupted, unverified pack");
        before=store.requests();
        originals.append();originals.paused=false;
        Freeze resumed=Freeze.restore(roster,frozenFile);
        must(resumed.permits(originals)&&resumed.selected.size()==768&&!resumed.selected.containsKey("s0767"),"append widened frozen inventory");
        BooleanSupplier resumedLive=()->resumed.permits(originals);
        Prepared recovered=Prepared.restore(resumed,firstGroup,stage,roster);
        List<VerifiedTable> tables=new ArrayList<>();
        tables.add(transaction(ledger,store,resumedLive,()->recovered.upload(store,resumedLive)));
        String first=transaction(ledger,store,resumedLive,()->publish(store,resumed,"",tables,null,roster,signer,resumedLive));
        int firstWriter=retryTraffic+store.requests()-before;
        must(store.unknownGets==1&&store.puts==3&&store.roots==1,"did not dedup accepted unknown pack or publish exactly one early head");
        meter(store);

        String wanted=firstGroup.ids.get(0);
        int readerStart=store.requests(),fullGetsBeforeCold=store.fullV2PackGets;
        long readRangeStart=store.rangeBytes,readDown=store.wireDown;
        originals.paused=true;
        Head early=cold(store,roster,1);
        must(early.sequence==1&&early.frozenCount==768&&early.smallVisible==firstGroup.ids.size()&&early.legacy.isEmpty(),"false early completeness");
        String earlyTable=tables.get(0).key;
        byte[] exact=selected(store,early,earlyTable,wanted,roster,()->true);
        must(Arrays.equals(exact,originals.files.get(wanted).slice(0,65536)),"cold reader opened wrong clear bytes");
        must(store.rangeBytes-readRangeStart==65536+TAG_LEN&&store.fullV2PackGets==fullGetsBeforeCold,
            "selected read fetched neighbor frames or requested full object");
        System.out.printf("V2 early visible=%d/%d writer-requests-with-interrupt=%d cold-reader-requests=%d selected-clear=%d range-object-bytes=%d reader-total-object-bytes=%d aggregate-bytes=%d%n",
            early.smallVisible,early.frozenCount,firstWriter,store.requests()-readerStart,exact.length,store.rangeBytes-readRangeStart,
            store.wireDown-readDown,recovered.toc.total);
        originals.paused=false;

        for(Fault f:new Fault[]{Fault.OFFSET,Fault.CONTENT_RANGE,Fault.NO_CONTENT_RANGE,Fault.FRAME,Fault.NEIGHBOR,Fault.STATUS,Fault.SHORT}){
            store.fault=f;store.neighbor=recovered.toc.frames.get(1).offset;
            int queries=store.ranges;
            reject(()->selected(store,early,earlyTable,wanted,roster,()->true));
            must(store.ranges==queries+1&&store.fullV2PackGets==fullGetsBeforeCold,"invalid range fell back to the full packet");
        }
        int rangesBeforeBadTable=store.ranges;store.corruptGet=earlyTable;
        reject(()->selected(store,early,earlyTable,wanted,roster,()->true));
        must(store.ranges==rangesBeforeBadTable,"tampered table reached Range");
        java.util.concurrent.atomic.AtomicBoolean readerLive=new java.util.concurrent.atomic.AtomicBoolean(true);
        store.afterRange=()->readerLive.set(false);
        reject(()->selected(store,early,earlyTable,wanted,roster,readerLive::get));
        byte[] corrupted=recovered.table.clone();corrupted[corrupted.length-1]^=1;
        reject(()->Toc.open(corrupted,roster));
        List<Entry> unsafe=new ArrayList<>(recovered.toc.frames);Entry same=unsafe.get(0);
        unsafe.set(0,new Entry(same.id,Long.MAX_VALUE,same.cipher,same.clear,same.plainHash,same.cipherHash));
        Toc bad=new Toc(recovered.toc.bundle,recovered.toc.frozen,recovered.toc.object,recovered.toc.total,unsafe);
        reject(()->Toc.open(bad.encodeSigned(roster,signer.getPrivate()),roster));
        int stopped=store.requests();
        // Independent denied states, not a way for a revoked installation to
        // restore its epoch or keep using the known-authorized fixture lease.
        Originals revoked=new Originals();revoked.epoch=2;
        BooleanSupplier revokedLease=()->resumed.permits(revoked);
        reject(()->transaction(ledger,store,revokedLease,()->recovered.upload(store,revokedLease)));
        Originals incomplete=new Originals();incomplete.full=false;
        BooleanSupplier incompleteLease=()->resumed.permits(incomplete);
        reject(()->transaction(ledger,store,incompleteLease,()->recovered.upload(store,incompleteLease)));
        Originals changed=new Originals();VirtualFile unchanged=changed.files.get(wanted);
        changed.files.put(wanted,new VirtualFile(wanted,unchanged.size,unchanged.revision+1));
        BooleanSupplier changedLease=()->resumed.permits(changed);
        reject(()->transaction(ledger,store,changedLease,()->recovered.upload(store,changedLease)));
        must(store.requests()==stopped&&store.roots==1,"revoked/incomplete/changed census changed the head or objects");
        System.out.println("PASS wrong offset/206/Content-Range/frame/neighbor/status/short, signed offset overflow and tampered table; no write on revoked lease");

        before=store.requests();
        for(int i=1;i<plan.size();i++){
            Prepared next=Prepared.create(resumed,originals,plan.get(i),signer,roster,root.resolve("small-stage-"+i));
            tables.add(transaction(ledger,store,resumedLive,()->next.upload(store,resumedLive)));
        }
        CloudWriter.Result big=transaction(ledger,store,resumedLive,()->legacy(store,resumed,originals,
            Arrays.asList(resumed.selected.get("big")),root.resolve("large-unchanged"),roster,signer,resumedLive));
        must(big.complete&&big.verified.rows.size()==1,"legacy large-file descriptor not fully verified");
        String full=transaction(ledger,store,resumedLive,()->publish(store,resumed,first,tables,big.verified,roster,signer,resumedLive));
        int totalWriter=firstWriter+store.requests()-before;meter(store);
        Head all=cold(store,roster,2);
        must(all.sequence==2&&all.smallVisible==767&&all.smallVisible+1==all.frozenCount&&
            all.legacy.equals(big.verified.object)&&all.previous.equals(first),"full head lost authorized data or advanced append");
        CloudIndex oldIndex=new CloudIndex(V,RECOVERY,store);
        CloudMilestones oldHigh=CloudMilestones.admitted(root.resolve("cold-v1-large"),roster,true);
        CloudArchiveProjection oldView=CloudArchiveProjection.read(oldIndex,roster,oldHigh,()->true);
        must(oldView.items.size()==1&&oldView.items.get(0).row.id.equals("big"),"legacy large reference wrong");
        try(CloudRoute route=CloudRoute.open(new PackedFiles(V,RECOVERY,store),oldIndex,oldView.items.get(0).row,null,()->true)){
            long end=originals.files.get("big").size-17;
            must(Arrays.equals(route.read(end,17),originals.files.get("big").slice(end,17)),"large final range was not exact");
        }
        System.out.printf("V2 frozen full files=%d bundles=%d writer-requests-with-interrupt=%d ordered-heads=%d duplicate-PUT=0%n",
            all.frozenCount,tables.size(),totalWriter,store.roots);
        // Discovery has a metadata cost even though member reads fetch no
        // neighbor frames. This test model has no global ID-to-table index.
        int discoverStart=store.requests(),fullGetsBeforeDiscovery=store.fullV2PackGets;
        long beforeDiscovery=store.wireDown;
        Map<String,String> locations=new TreeMap<>();
        for(String tableKey:all.tables){
            Toc t=Toc.open(exact(store,tableKey,"table",DOC),roster);
            for(Entry entry:t.frames)must(locations.put(entry.id,tableKey)==null,"ambiguous authenticated member route");
        }
        must(locations.size()==all.smallVisible&&store.fullV2PackGets==fullGetsBeforeDiscovery,"catalogue discovery read payload");
        System.out.printf("V2 full metadata discovery: authenticated=%d table-GETs=%d table-bytes=%d aggregate-GETs=0%n",
            locations.size(),store.requests()-discoverStart,store.wireDown-beforeDiscovery);
        originals.paused=true;
        for(String id:Arrays.asList(small.get(0),small.get(small.size()/2),small.get(small.size()-1))){
            VirtualFile check=originals.files.get(id);
            long priorRange=store.rangeBytes;
            must(Arrays.equals(selected(store,all,locations.get(id),id,roster,()->true),check.slice(0,check.size))
                &&store.rangeBytes-priorRange==check.size+TAG_LEN&&store.fullV2PackGets==fullGetsBeforeDiscovery,
                "cold first/middle/last member was inexact or downloaded a neighbor");
        }
        originals.paused=false;

        Freeze nextInventory=Freeze.capture(originals,roster,signer,root.resolve("next-frozen"));
        List<String> appended=new ArrayList<>(nextInventory.selected.keySet());appended.removeAll(resumed.selected.keySet());
        must(appended.size()==4,"appended originals were accidentally included earlier");
        BooleanSupplier nextLive=()->nextInventory.permits(originals);
        for(Planned addition:groups(nextInventory,appended)){
            Prepared next=Prepared.create(nextInventory,originals,addition,signer,roster,root.resolve("append-stage"));
            tables.add(transaction(ledger,store,nextLive,()->next.upload(store,nextLive)));
        }
        String last=transaction(ledger,store,nextLive,()->publish(store,nextInventory,full,tables,big.verified,roster,signer,nextLive));
        Head updated=cold(store,roster,3);meter(store);
        must(updated.sequence==3&&updated.frozenCount==772&&updated.smallVisible==771&&
            last.startsWith(PREFIX)&&updated.previous.equals(full)&&updated.tables.containsAll(all.tables),"append removed or replaced earlier proof");
        String added=appended.get(0);
        must(Arrays.equals(selected(store,updated,tables.get(tables.size()-1).key,added,roster,()->true),
            originals.files.get(added).slice(0,originals.files.get(added).size)),"appended frame unreadable");
        System.out.println("PASS new approved append wave; old tables and exact previous heads retained; ledger reconciles");
    }
}
