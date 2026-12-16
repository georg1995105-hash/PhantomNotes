package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import static pro.veor.notes.cloudlab.CloudIndex.guard;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Fixture-only actual V3 bundle data path, separate from V1/V2 and not activated in Notes. */
public final class BundleOpaqueTableV3 {
    private static final String DOMAIN="notes/local-prototype/v3/table/";
    static final int FRAME=128*1024, GROUP=1024*1024, DOC=32*1024;
    private static final int TAG=16, COUNT=24;
    private static final SecureRandom RNG=new SecureRandom();
    /** Local fixture binds one physical store. Not a real provider credential or admission proof. */
    static final class Backend {
        private Backend(){}
        static Backend fixture(){return new Backend();}
    }
    static final class Target {
        final Backend backend;
        final String packet;
        final long offset;
        final int length,total;
        Target(Backend backend,String packet,long offset,int length,int total){
            this.backend=backend;this.packet=packet;this.offset=offset;this.length=length;this.total=total;
        }
    }
    /** Owned by exactly one Session. readExact implements the existing strict
     * 206/Content-Range/length contract for this immutable target, no fallback. */
    abstract static class RangeLease implements AutoCloseable {
        private final Backend backend;
        private final Target target;
        private final AtomicBoolean claimed=new AtomicBoolean();
        RangeLease(Backend backend,Target target){this.backend=backend;this.target=target;}
        final Backend backend(){return backend;}
        final Target target(){return target;}
        final boolean claim(){return claimed.compareAndSet(false,true);}
        abstract byte[] readExact()throws IOException;
        @Override public abstract void close();
    }
    interface Reader extends BundleOpaqueDirectoryV3.Reader {
        Backend backend();
        RangeLease openRange(Target target,BooleanSupplier live)throws IOException;
    }
    interface FixtureStore extends Reader,BundleOpaqueDirectoryV3.FixtureStore {}
    private BundleOpaqueTableV3(){}

    static final class Metadata {
        final String id,name,mime,path;
        final long modified;
        Metadata(String id,String name,String mime,String path,long modified)throws IOException{
            need(BundleOpaqueDirectoryV3.accepts(id)&&segment(name)&&utf(name).length<=255&&mime!=null&&
                mime.matches("[a-z0-9][a-z0-9!#$&^_.+-]{0,62}/[a-z0-9][a-z0-9!#$&^_.+-]{0,94}")&&
                path!=null&&utf(path).length<=1024&&modified>=0);
            if(!path.isEmpty())for(String part:path.split("/",-1))need(segment(part)&&utf(part).length<=255);
            this.id=id;this.name=name;this.mime=mime;this.path=path;this.modified=modified;
        }
        void write(DataOutputStream out)throws IOException{
            field(out,id,89);field(out,name,255);field(out,mime,160);field(out,path,1024);out.writeLong(modified);
        }
        static Metadata read(DataInputStream input)throws IOException{
            return new Metadata(field(input,89),field(input,255),field(input,160),field(input,1024),input.readLong());
        }
    }
    private static boolean segment(String value){
        if(value==null||value.isEmpty()||value.equals(".")||value.equals("..")||value.contains("/")||
            value.contains("\\")||value.contains(":")||value.matches("(?s).*%[0-9a-fA-F]{2}.*"))return false;
        return value.codePoints().noneMatch(c->Character.isISOControl(c)||Character.getType(c)==Character.FORMAT||
            c>=0xd800&&c<=0xdfff||c==0x2028||c==0x2029);
    }
    private static byte[] utf(String value)throws IOException{
        need(value.length()<=1024);
        try{
            ByteBuffer encoded=StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(value));
            byte[] raw=new byte[encoded.remaining()];encoded.get(raw);return raw;
        }catch(CharacterCodingException invalid){throw new IOException("Invalid opaque metadata encoding");}
    }
    private static void field(DataOutputStream out,String value,int max)throws IOException{
        byte[] raw=utf(value);need(raw.length<=max);out.writeShort(raw.length);out.write(raw);
    }
    private static String field(DataInputStream in,int max)throws IOException{
        int length=in.readUnsignedShort();need(length<=max);
        try{return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes(in,length))).toString();}
        catch(CharacterCodingException invalid){throw new IOException("Invalid opaque metadata encoding");}
    }

    private static final class Domain {
        final String prefix,identity;
        final PublicKey signingKey;
        Domain(CloudRoster.Verified roster,String author)throws IOException{
            need(roster!=null&&author!=null);
            CloudRoster.Member verified=roster.members.get(author);need(verified!=null&&verified.reservedBytes>0);
            String base=roster.vault+"/"+author+"/e"+roster.epoch+"/";
            signingKey=verified.signingKey;prefix="proto-v3-opaque/"+base;identity=DOMAIN+base+roster.fingerprint+"/";
        }
        String exact(String kind,byte[] content){return prefix+kind+"/"+hex(hash(content));}
        byte[] get(Reader remote,String kind,String sha,BooleanSupplier live)throws IOException{
            need(digest(sha));guard(live);
            byte[] content=remote.get(prefix+kind+"/"+sha,DOC);guard(live);
            need(content!=null&&content.length>0&&content.length<=DOC&&sha.equals(hex(hash(content))));
            return content;
        }
    }
    static final class Input {
        final Metadata metadata;
        final byte[] clear;
        Input(Metadata metadata,byte[] clear)throws IOException{
            need(metadata!=null&&clear!=null&&clear.length>0&&clear.length<=FRAME);
            this.metadata=metadata;this.clear=clear.clone();
        }
    }
    private static final class Entry {
        final Metadata metadata;
        final long offset;
        final int length,clear;
        final byte[] plainHash,cipherHash;
        Entry(Metadata metadata,long offset,int length,int clear,byte[] plainHash,byte[] cipherHash){
            this.metadata=metadata;this.offset=offset;this.length=length;this.clear=clear;
            this.plainHash=plainHash;this.cipherHash=cipherHash;
        }
        byte[] aad(String scope,int slot)throws IOException{
            return PackageWire.wire(out->{
                out.writeUTF(scope+"frame");out.writeInt(slot);metadata.write(out);
                out.writeLong(offset);out.writeInt(length);out.writeInt(clear);out.write(plainHash);
            });
        }
    }
    private static final class Table {
        final byte[] batch;
        final String packet;
        final int total;
        final List<Entry> entries;
        Table(byte[] batch,String packet,int total,List<Entry> entries){
            this.batch=batch;this.packet=packet;this.total=total;this.entries=entries;
        }
    }
    static final class AcceptedTable {
        private final String scope,digest,packet;
        private final int length;
        private final FixtureStore acceptedBy;
        private final List<BundleOpaqueDirectoryV3.Locator> members;
        private AcceptedTable(String scope,String digest,Table table,FixtureStore acceptedBy,List<BundleOpaqueDirectoryV3.Locator> members){
            this.scope=scope;this.digest=digest;packet=table.packet;length=table.total;
            this.acceptedBy=acceptedBy;this.members=members;
        }
    }

    /** Test publisher: full positive immutable readback precedes any ready receipt. */
    static AcceptedTable putFixture(CloudRoster.Verified roster,String author,String census,Collection<Input> sources,FixtureStore remote,
                                    PrivateKey writer,byte[] recovery,BooleanSupplier live)throws IOException{
        need(digest(census)&&sources!=null&&sources.size()>0&&sources.size()<=COUNT);
        guard(live);Domain domain=new Domain(roster,author);String scope=domain.identity+census+"/";
        PackageWire.verify(PackageWire.sign(text(scope+"writer"),writer),domain.signingKey);
        List<Entry> rows=new ArrayList<>();Set<String> ids=new HashSet<>();
        ByteArrayOutputStream body=new ByteArrayOutputStream();
        // Nonce reuse is allowed only for a byte-for-byte identical frame plan.
        byte[] plan=PackageWire.wire(out->{
            out.writeUTF(scope);out.writeInt(sources.size());
            for(Input file:sources){need(file!=null);file.metadata.write(out);out.writeInt(file.clear.length);out.write(hash(file.clear));}
        });
        byte[] batch=remote.stable("batch",plan,()->random(16));need(batch.length==16);
        for(Input file:sources){
            guard(live);need(file!=null&&rows.size()<COUNT&&ids.add(file.metadata.id)&&file.clear.length+TAG<=GROUP-body.size());
            byte[] digest=hash(file.clear);
            Entry partial=new Entry(file.metadata,body.size(),file.clear.length+TAG,file.clear.length,digest,null);
            byte[] frame=crypt(Cipher.ENCRYPT_MODE,scope,"frame-key",recovery,batch,nonce(rows.size()),partial.aad(scope,rows.size()),file.clear);
            body.write(frame);
            rows.add(new Entry(file.metadata,partial.offset,partial.length,partial.clear,digest,hash(frame)));
        }
        need(rows.size()==sources.size());
        byte[] packet=body.toByteArray();String packetKey=domain.exact("pack",packet);
        Table info=new Table(batch,hex(hash(packet)),packet.length,rows);
        byte[] table=remote.stable("table",text(packetKey),()->encodeTable(scope,info,writer,recovery));
        Table exact=decodeTable(domain,scope,table,recovery); // normal parser before PUT
        need(exact.total==packet.length&&packetKey.equals(domain.prefix+"pack/"+exact.packet));
        String key=domain.exact("table",table);
        remote.admit(packetKey,packet,live);
        remote.admit(key,table,live);guard(live);
        String tableDigest=hex(hash(table));
        List<BundleOpaqueDirectoryV3.Locator> locators=new ArrayList<>();
        for(int i=0;i<exact.entries.size();i++){
            Entry entry=exact.entries.get(i);
            locators.add(new BundleOpaqueDirectoryV3.Locator(entry.metadata.id,tableDigest,i,entry.clear,entry.plainHash));
        }
        return new AcceptedTable(scope,tableDigest,exact,remote,Collections.unmodifiableList(locators));
    }

    private static byte[] encodeTable(String scope,Table table,PrivateKey writer,byte[] recovery)throws IOException{
        byte[] clear=PackageWire.wire(out->{
            out.writeUTF(scope+"table");out.write(table.batch);out.writeUTF(table.packet);out.writeInt(table.total);
            out.writeShort(table.entries.size());
            for(Entry entry:table.entries){
                entry.metadata.write(out);out.writeLong(entry.offset);out.writeInt(entry.length);out.writeInt(entry.clear);
                out.write(entry.plainHash);out.write(entry.cipherHash);
            }
        });
        byte[] signed=null;
        try{
            signed=PackageWire.sign(clear,writer);byte[] iv=random(12);
            byte[] sealed=crypt(Cipher.ENCRYPT_MODE,scope,"table-key",recovery,table.batch,iv,text(scope+"table-envelope"),signed);
            need(28+sealed.length<=DOC);
            return PackageWire.wire(out->{out.write(table.batch);out.write(iv);out.write(sealed);});
        }finally{Arrays.fill(clear,(byte)0);if(signed!=null)Arrays.fill(signed,(byte)0);}
    }
    private static Table decodeTable(Domain domain,String scope,byte[] wire,byte[] recovery)throws IOException{
        need(wire.length>28+TAG&&wire.length<=DOC);
        byte[] batch=Arrays.copyOf(wire,16),iv=Arrays.copyOfRange(wire,16,28);
        byte[] signed=crypt(Cipher.DECRYPT_MODE,scope,"table-key",recovery,batch,iv,text(scope+"table-envelope"),
            Arrays.copyOfRange(wire,28,wire.length));
        byte[] raw;
        try{raw=PackageWire.verify(signed,domain.signingKey);}finally{Arrays.fill(signed,(byte)0);}
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            need(in.readUTF().equals(scope+"table")&&MessageDigest.isEqual(bytes(in,16),batch));
            String pack=in.readUTF();int total=in.readInt(),count=in.readUnsignedShort();
            need(digest(pack)&&total>0&&total<=GROUP&&count>0&&count<=COUNT);
            Set<String> ids=new HashSet<>();List<Entry> entries=new ArrayList<>();long next=0;
            for(int i=0;i<count;i++){
                Metadata metadata=Metadata.read(in);long offset=in.readLong();int length=in.readInt(),clear=in.readInt();
                need(ids.add(metadata.id)&&offset==next&&clear>0&&clear<=FRAME&&length==clear+TAG&&length<=total-next);
                entries.add(new Entry(metadata,offset,length,clear,bytes(in,32),bytes(in,32)));next+=length;
            }
            need(next==total&&in.read()==-1);return new Table(batch,pack,total,entries);
        }finally{Arrays.fill(raw,(byte)0);}
    }

    static BundleOpaqueDirectoryV3.Pin publishFixture(CloudRoster.Verified roster,String author,String census,String knownV1,
                                                     Collection<AcceptedTable> accepted,FixtureStore remote,PrivateKey writer,
                                                     byte[] recovery,BooleanSupplier live)throws IOException{
        return append(roster,author,census,knownV1,null,accepted,remote,writer,recovery,live);
    }
    static BundleOpaqueDirectoryV3.Pin append(CloudRoster.Verified roster,String author,String census,String knownV1,
                                              ActiveView previous,Collection<AcceptedTable> accepted,FixtureStore remote,
                                              PrivateKey writer,byte[] recovery,BooleanSupplier live)throws IOException{
        need(digest(census)&&accepted!=null&&accepted.size()>0&&accepted.size()<=256);guard(live);
        Domain domain=new Domain(roster,author);need(legacy(roster,domain,knownV1));
        String scope=domain.identity+census+"/";
        List<BundleOpaqueDirectoryV3.Locator> locators=new ArrayList<>();Set<String> tableDigests=new TreeSet<>(),ids=new HashSet<>();
        if(previous!=null){
            need(previous.remote==remote&&scope.equals(previous.scope)&&previous.author.equals(author));
            tableDigests.addAll(previous.accepted);
            for(BundleOpaqueDirectoryV3.Locator row:previous.rows(recovery,live)){need(ids.add(row.id));locators.add(row);}
        }
        for(AcceptedTable proven:accepted){
            need(proven!=null&&proven.acceptedBy==remote&&proven.scope.equals(scope)&&tableDigests.size()<256&&tableDigests.add(proven.digest));
            byte[] table=domain.get(remote,"table",proven.digest,live);
            Table exact=decodeTable(domain,scope,table,recovery);
            need(exact.total==proven.length&&exact.packet.equals(proven.packet));
            guard(live);
            byte[] packet=remote.get(domain.prefix+"pack/"+proven.packet,proven.length);
            guard(live);need(packet!=null&&packet.length==proven.length&&proven.packet.equals(hex(hash(packet))));
            for(BundleOpaqueDirectoryV3.Locator row:proven.members){need(ids.add(row.id));locators.add(row);}
        }
        need(tableDigests.size()==accepted.size()+(previous==null?0:previous.accepted.size()));
        byte[] raw=PackageWire.wire(out->{
            out.writeUTF(domain.identity+"ready");out.writeUTF(census);out.writeUTF(knownV1);out.writeShort(tableDigests.size());
            for(String sha:tableDigests)out.writeUTF(sha);
        });
        byte[] ready=remote.stable("ready",raw,()->PackageWire.sign(raw,writer));
        need(ready.length<=DOC);
        PackageWire.verify(ready,domain.signingKey);guard(live);
        remote.admit(domain.exact("ready",ready),ready,live);
        return BundleOpaqueDirectoryV3.publishFixture(roster,author,hex(hash(ready)),locators,remote,writer,recovery,live);
    }

    /** Raw directories, stored tables and arbitrary locator tuples aren't a
     * media route. This opens only a pinned directory and exact READY membership. */
    static ActiveView openFixture(CloudRoster.Verified roster,String author,BundleOpaqueDirectoryV3.Pin pin,String knownV1,
                                  Backend backend,Reader remote,byte[] recovery,BooleanSupplier live)throws IOException{
        need(pin!=null&&backend!=null&&remote!=null&&live!=null&&remote.backend()==backend);
        BooleanSupplier bound=()->live.getAsBoolean()&&remote.backend()==backend;
        Domain domain=new Domain(roster,author);need(legacy(roster,domain,knownV1));
        byte[] raw=PackageWire.verify(domain.get(remote,"ready",pin.archive,bound),domain.signingKey);
        Set<String> accepted=new HashSet<>();String scope;
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            need(in.readUTF().equals(domain.identity+"ready"));
            String census=in.readUTF();need(digest(census)&&knownV1.equals(in.readUTF()));
            scope=domain.identity+census+"/";
            int n=in.readUnsignedShort();need(n>0&&n<=256);
            String previous="";
            for(int i=0;i<n;i++){
                String table=in.readUTF();need(digest(table)&&previous.compareTo(table)<0&&accepted.add(table));previous=table;
            }
            need(in.read()==-1);
        }finally{Arrays.fill(raw,(byte)0);}
        BundleOpaqueDirectoryV3.View view=BundleOpaqueDirectoryV3.openFixture(roster,author,pin,remote,recovery,bound);
        guard(bound);return new ActiveView(view,domain,author,scope,accepted,backend,remote,bound);
    }
    static final class ActiveView {
        private final BundleOpaqueDirectoryV3.View view;
        private final Domain domain;
        private final String author,scope;
        private final Set<String> accepted;
        private final Backend backend;
        private final Reader remote;
        private final BooleanSupplier lease;
        private ActiveView(BundleOpaqueDirectoryV3.View view,Domain domain,String author,String scope,Set<String> accepted,Backend backend,
                           Reader remote,BooleanSupplier lease){
            this.view=view;this.domain=domain;this.author=author;this.scope=scope;this.accepted=accepted;
            this.backend=backend;this.remote=remote;this.lease=lease;
        }
        int tableCount(){return accepted.size();}
        List<BundleOpaqueDirectoryV3.Locator> rows(byte[] recovery,BooleanSupplier current)throws IOException{
            List<BundleOpaqueDirectoryV3.Locator> rows=view.rows(recovery,current);
            Set<String> used=new HashSet<>();
            for(BundleOpaqueDirectoryV3.Locator row:rows){need(accepted.contains(row.table));used.add(row.table);}
            need(used.equals(accepted));return rows;
        }
        /** One authenticated read per table for a complete catalogue pass. */
        List<Member> members(byte[] recovery,BooleanSupplier current)throws IOException{
            BooleanSupplier live=()->lease.getAsBoolean()&&current.getAsBoolean();
            Map<String,Table> cache=new HashMap<>();
            List<Member> members=new ArrayList<>();
            for(BundleOpaqueDirectoryV3.Locator row:rows(recovery,live)){
                guard(live);
                Table table=cache.get(row.table);
                if(table==null){
                    table=decodeTable(domain,scope,domain.get(remote,"table",row.table,live),recovery);
                    cache.put(row.table,table);
                }
                members.add(verified(row,table,live));
            }
            int expected=0;
            for(Table table:cache.values())expected+=table.entries.size();
            need(expected==members.size());guard(live);
            return Collections.unmodifiableList(members);
        }
        Optional<Member> lookup(String id,byte[] recovery,BooleanSupplier current)throws IOException{
            need(current!=null);
            BooleanSupplier live=()->lease.getAsBoolean()&&current.getAsBoolean();
            guard(live);Optional<BundleOpaqueDirectoryV3.Locator> known=view.lookup(id,recovery,live);
            if(!known.isPresent())return Optional.empty();
            BundleOpaqueDirectoryV3.Locator row=known.get();
            need(accepted.contains(row.table)&&id.equals(row.id));
            Table table=decodeTable(domain,scope,domain.get(remote,"table",row.table,live),recovery);
            return Optional.of(verified(row,table,live));
        }
        private Member verified(BundleOpaqueDirectoryV3.Locator row,Table table,BooleanSupplier live)throws IOException{
            need(row.ordinal<table.entries.size());
            Entry exact=table.entries.get(row.ordinal);
            need(row.id.equals(exact.metadata.id)&&row.size==exact.clear&&MessageDigest.isEqual(row.expectedHash(),exact.plainHash));
            guard(live);return new Member(domain,author,scope,row.table,row.ordinal,table,exact,backend,remote,live);
        }
    }

    /** Only the pinned/authenticated directory + table admission can create a media row. */
    public static final class Member {
        private final Domain domain;
        private final String author,scope,tableDigest;
        private final int slot;
        private final Table table;
        private final Entry exact;
        private final Backend backend;
        private final Reader remote;
        private final BooleanSupplier lease;
        private Member(Domain domain,String author,String scope,String tableDigest,int slot,Table table,Entry exact,Backend backend,
                       Reader remote,BooleanSupplier lease){
            this.domain=domain;this.author=author;this.scope=scope;this.tableDigest=tableDigest;this.slot=slot;
            this.table=table;this.exact=exact;this.backend=backend;this.remote=remote;this.lease=lease;
        }
        private static boolean matches(Target target,RangeLease opened){
            return opened!=null&&opened.target()==target&&opened.backend()==target.backend;
        }
        public String id(){return exact.metadata.id;}
        public String author(){return author;}
        public String name(){return exact.metadata.name;}
        public String mime(){return exact.metadata.mime;}
        public String path(){return exact.metadata.path;}
        public long modified(){return exact.metadata.modified;}
        public long size(){return exact.clear;}
        public String token(){return domain.prefix+tableDigest+"/"+slot;}
        public boolean current(){return lease.getAsBoolean();}
        public byte[] expectedHash()throws IOException{guard(lease);byte[] known=exact.plainHash.clone();guard(lease);return known;}
        public Session open(byte[] recovery,BooleanSupplier current)throws IOException{
            need(current!=null);
            BooleanSupplier live=()->lease.getAsBoolean()&&current.getAsBoolean();
            guard(live);
            byte[] key=key(scope,"frame-key",recovery,table.batch);
            RangeLease opened=null;
            boolean owns=false;
            try{
                guard(live);
                // A fresh ticket even for two viewers of the same selected frame.
                // Never lend the archive's metadata Reader to either viewer.
                Target target=new Target(backend,domain.prefix+"pack/"+table.packet,exact.offset,exact.length,table.total);
                opened=remote.openRange(target,live);
                owns=opened!=null&&opened.claim();
                need(owns&&matches(target,opened));guard(live);
                return new Session(this,key,target,opened,live);
            }catch(IOException|RuntimeException denied){
                Arrays.fill(key,(byte)0);
                if(owns)opened.close(); // Never cancel another session's borrowed handle.
                throw denied;
            }
        }
    }
    public static final class Session implements AutoCloseable {
        private final Member member;
        private final byte[] key;
        private final Target target;
        private final RangeLease range;
        private final BooleanSupplier live;
        private final AtomicBoolean closed=new AtomicBoolean();
        private byte[] page;
        private Session(Member member,byte[] key,Target target,RangeLease range,BooleanSupplier live){
            this.member=member;this.key=key;this.target=target;this.range=range;this.live=live;
        }
        public boolean forMember(Member exact){return exact==member;}
        private void active()throws IOException{
            guard(()->!closed.get()&&live.getAsBoolean());need(Member.matches(target,range));
        }
        public synchronized byte[] read(long offset,int count)throws IOException{
            byte[] out=null;
            boolean ok=false;
            try{
                active();Entry entry=member.exact;
                need(offset>=0&&count>=0&&count<=entry.clear&&offset<=entry.clear-count);
                if(count>0&&page==null){
                    byte[] encrypted=range.readExact();
                    active();need(encrypted!=null&&encrypted.length==entry.length&&MessageDigest.isEqual(hash(encrypted),entry.cipherHash));
                    page=aes(Cipher.DECRYPT_MODE,key,nonce(member.slot),entry.aad(member.scope,member.slot),encrypted);
                    active();need(page.length==entry.clear&&MessageDigest.isEqual(hash(page),entry.plainHash));
                }
                out=count==0?new byte[0]:Arrays.copyOfRange(page,(int)offset,(int)offset+count);
                active();ok=true;return out;
            }finally{
                if(!ok){if(out!=null)Arrays.fill(out,(byte)0);close();}
            }
        }
        @Override public void close(){
            if(!closed.compareAndSet(false,true))return;
            try{range.close();}
            finally{synchronized(this){if(page!=null){Arrays.fill(page,(byte)0);page=null;}Arrays.fill(key,(byte)0);}}
        }
    }

    private static byte[] crypt(int mode,String scope,String purpose,byte[] recovery,byte[] batch,byte[] iv,byte[] aad,byte[] body)throws IOException{
        byte[] key=key(scope,purpose,recovery,batch);
        try{return aes(mode,key,iv,aad,body);}finally{Arrays.fill(key,(byte)0);}
    }
    private static byte[] key(String scope,String purpose,byte[] recovery,byte[] batch)throws IOException{
        need(recovery!=null&&recovery.length==32);
        try{
            Mac hmac=Mac.getInstance("HmacSHA256");hmac.init(new SecretKeySpec(recovery,"HmacSHA256"));
            hmac.update(text(scope+purpose));return hmac.doFinal(batch);
        }catch(GeneralSecurityException denied){throw new IOException("Invalid opaque bundle key");}
    }
    private static byte[] aes(int mode,byte[] key,byte[] iv,byte[] aad,byte[] body)throws IOException{
        try{
            Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));aes.updateAAD(aad);return aes.doFinal(body);
        }catch(GeneralSecurityException denied){throw new IOException("Invalid opaque bundle authentication");}
    }
    private static byte[] nonce(int slot){return ByteBuffer.allocate(12).putLong(0).putInt(slot).array();}
    private static byte[] random(int n){byte[] b=new byte[n];RNG.nextBytes(b);return b;}
    private static byte[] bytes(DataInputStream in,int n)throws IOException{byte[] b=new byte[n];in.readFully(b);return b;}
    private static boolean digest(String s){return s!=null&&s.matches("[0-9a-f]{64}");}
    private static boolean legacy(CloudRoster.Verified roster,Domain domain,String known)throws IOException{
        return known!=null&&(known.isEmpty()||known.matches("space-v1/"+roster.vault+"/catalog/"+CloudIndex.pin(domain.signingKey)+
            "/[0-9]{19}-[0-9a-f]{64}"));
    }
    private static void need(boolean valid)throws IOException{if(!valid)throw new IOException("Invalid opaque bundle receipt");}
}
