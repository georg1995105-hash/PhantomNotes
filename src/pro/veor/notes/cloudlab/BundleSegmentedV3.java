package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import static pro.veor.notes.cloudlab.CloudIndex.guard;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Fixture-only segmented V3 member format. No existing app S3 scope accepts its addresses. */
final class BundleSegmentedV3 {
    static final int BLOCK=128*1024, DOC=32*1024, PAGE=1024*1024, MAX_BLOCKS=256;
    static final long FILE_CAP=(long)BLOCK*MAX_BLOCKS;
    static final int TAG=16, IN_PACK=4, GROUP=IN_PACK*(BLOCK+TAG);
    private static final SecureRandom RNG=new SecureRandom();
    interface Store extends BundleOpaqueTableV3.FixtureStore {
        String fixtureIdentity();
        default String reservationKey(String exact)throws IOException{return BundleBodyOutboxV3.reservation(fixtureIdentity(),exact);}
    }
    interface Source {byte[] read(long offset,int count)throws IOException;}
    private BundleSegmentedV3(){}

    static final class Scope {
        final CloudRoster.Verified roster;
        final CloudRoster.Member author;
        final String prefix,story,context,oldV1,fixtureIdentity;
        final BundleOpaqueTableV3.Backend backend;
        Scope(CloudRoster.Verified roster,String author,String reason,String oldV1,BundleOpaqueTableV3.Backend backend,String fixtureIdentity)
              throws IOException{
            need(roster!=null&&author!=null&&digest(reason)&&oldV1!=null&&backend!=null&&
                fixtureIdentity!=null&&fixtureIdentity.matches("(?:fixture|hf)/[0-9a-f]{64}"));
            this.roster=roster;this.author=roster.members.get(author);
            need(this.author!=null&&this.author.reservedBytes>0&&(oldV1.isEmpty()||oldV1.matches(
                "space-v1/"+roster.vault+"/catalog/"+CloudIndex.pin(this.author.signingKey)+"/[0-9]{19}-[0-9a-f]{64}")));
            this.backend=backend;this.oldV1=oldV1;this.fixtureIdentity=fixtureIdentity;
            String folder=roster.vault+"/"+author+"/e"+roster.epoch+"/";
            prefix="proto-v3-segmented/"+folder;
            story=reason;
            context="notes/local-prototype/v3/segmented-v1/"+folder+roster.fingerprint+"/"+fixtureIdentity+"/"+reason+"/";
        }
        byte[] exact(Store store,String kind,String sha,int max,BooleanSupplier live)throws IOException{
            need(digest(sha));active(store,live);byte[] body=store.get(prefix+kind+"/"+sha,max);active(store,live);
            need(body!=null&&body.length>0&&body.length<=max&&sha.equals(hex(hash(body))));return body;
        }
        String put(Store store,String kind,byte[] content,BooleanSupplier live)throws IOException{
            active(store,live);String address=prefix+kind+"/"+hex(hash(content));
            store.admit(address,content,()->owns(store)&&live.getAsBoolean());
            active(store,live);return hex(hash(content));
        }
        boolean owns(Store store){return store!=null&&store.backend()==backend&&fixtureIdentity.equals(store.fixtureIdentity());}
        void active(Store store,BooleanSupplier live)throws IOException{
            need(live!=null);guard(()->owns(store)&&live.getAsBoolean());
        }
    }

    static final class Frame {
        final String pack;
        final int offset,clear,total;
        final byte[] plain,cipher;
        Frame(String pack,int offset,int clear,int total,byte[] plain,byte[] cipher){
            this.pack=pack;this.offset=offset;this.clear=clear;this.total=total;this.plain=plain;this.cipher=cipher;
        }
    }
    static final class Recipe {
        final BundleOpaqueTableV3.Metadata metadata;
        final long size;
        final byte[] expected,batch;
        final List<Frame> frames;
        Recipe(BundleOpaqueTableV3.Metadata metadata,long size,byte[] expected,byte[] batch,List<Frame> frames){
            this.metadata=metadata;this.size=size;this.expected=expected;this.batch=batch;this.frames=frames;
        }
    }
    static final class Produced {
        final BundleOpaqueDirectoryV3.Locator descriptor;
        private final Scope scope;
        private final Store remote;
        private Produced(BundleOpaqueDirectoryV3.Locator descriptor,Scope scope,Store remote){
            this.descriptor=descriptor;this.scope=scope;this.remote=remote;
        }
    }

    /** Source is bounded exact reads from a synthetic already-authorized census.
     * The supplied whole SHA is established by that census, not by remote rows.
     * No descriptor is produced before all frames and the whole digest match. */
    static Produced stageFixture(Scope scope,BundleOpaqueTableV3.Metadata metadata,long size,byte[] expected,Source source,
                                 Store remote,byte[] recovery,PrivateKey writer,BooleanSupplier current)throws IOException{
        need(metadata!=null&&size>=0&&size<=FILE_CAP&&expected!=null&&expected.length==32&&source!=null);
        scope.active(remote,current);
        PackageWire.verify(PackageWire.sign(text(scope.context+"writer-proof"),writer),scope.author.signingKey);
        List<Frame> frames=new ArrayList<>();Recipe shape=new Recipe(metadata,size,expected.clone(),random(16),frames);
        MessageDigest measured=sha();
        for(long at=0;at<size;){
            List<Frame> checked=new ArrayList<>();ByteArrayOutputStream pack=new ByteArrayOutputStream();
            for(int i=0;i<IN_PACK&&at<size;i++){
                scope.active(remote,current);
                int n=(int)Math.min(BLOCK,size-at),ordinal=(int)(at/BLOCK);
                byte[] clear=source.read(at,n);
                try{
                    need(clear!=null&&clear.length==n);
                    scope.active(remote,current);measured.update(clear);byte[] plainHash=hash(clear);
                    int offset=pack.size();
                    byte[] encrypted=crypt(Cipher.ENCRYPT_MODE,scope,"frame",shape.batch,recovery,nonce(ordinal),
                        aad(scope,shape,ordinal,n,plainHash),clear);
                    pack.write(encrypted);checked.add(new Frame("",offset,n,0,plainHash,hash(encrypted)));at+=n;
                }finally{if(clear!=null)Arrays.fill(clear,(byte)0);}
            }
            byte[] stored=pack.toByteArray();String digest=scope.put(remote,"pack",stored,current);
            for(Frame f:checked)frames.add(new Frame(digest,f.offset,f.clear,stored.length,f.plain,f.cipher));
        }
        need(MessageDigest.isEqual(shape.expected,measured.digest()));scope.active(remote,current);
        byte[] descriptor=encode(scope,shape,writer,recovery);
        Recipe validated=decode(scope,descriptor,recovery);
        need(validated.size==size&&validated.metadata.id.equals(metadata.id));
        String digest=scope.put(remote,"member",descriptor,current);
        return receipt(scope,remote,metadata.id,digest,descriptor);
    }

    /** J verifies the same signed I descriptor and exact remote bytes before minting this opaque receipt. */
    static Produced exactReceipt(Scope scope,Store remote,BundleBodyOutboxV3.ReceiptRequest verified,
                                 byte[] recovery,BooleanSupplier live)throws IOException{
        need(verified!=null);
        byte[] descriptor=scope.exact(remote,"member",verified.digest,DOC,live);
        need(decode(scope,descriptor,recovery).metadata.id.equals(verified.id));
        scope.active(remote,live);return receipt(scope,remote,verified.id,verified.digest,descriptor);
    }
    private static Produced receipt(Scope scope,Store remote,String id,String digest,byte[] checked)throws IOException{
        // G indexes an I descriptor here, never a grouped H frame locator.
        return new Produced(new BundleOpaqueDirectoryV3.Locator(id,digest,0,checked.length,hash(checked)),scope,remote);
    }
    static byte[] encryptChecked(Scope scope,Recipe shape,int ordinal,byte[] clear,byte[] frozenHash,byte[] recovery)throws IOException{
        long remaining=shape.size-(long)ordinal*BLOCK;
        need(ordinal>=0&&remaining>0);
        int wanted=(int)Math.min(BLOCK,remaining);
        need(clear!=null&&clear.length==wanted&&MessageDigest.isEqual(hash(clear),frozenHash));
        return crypt(Cipher.ENCRYPT_MODE,scope,"frame",shape.batch,recovery,nonce(ordinal),
            aad(scope,shape,ordinal,wanted,frozenHash),clear);
    }

    static final class Snapshot {
        final BundleOpaqueDirectoryV3.Pin index;
        final SortedMap<String,String> members;
        private Snapshot(BundleOpaqueDirectoryV3.Pin index,SortedMap<String,String> members){
            this.index=index;this.members=Collections.unmodifiableSortedMap(members);
        }
    }
    static Snapshot retained(CloudMixedHead.State previous){
        return previous==null||previous.segmented==null?null:new Snapshot(previous.segmented,previous.members);
    }
    static Snapshot indexFixture(Scope scope,Collection<Produced> accepted,Store remote,byte[] recovery,
                                 PrivateKey writer,BooleanSupplier current)throws IOException{
        return append(scope,null,accepted,remote,recovery,writer,current);
    }
    static Snapshot append(Scope scope,CloudMixedHead.State previous,Collection<Produced> accepted,Store remote,byte[] recovery,
                           PrivateKey writer,BooleanSupplier current)throws IOException{
        scope.active(remote,current);need(accepted!=null&&accepted.size()>0&&accepted.size()<=128);
        List<BundleOpaqueDirectoryV3.Locator> candidates=new ArrayList<>();
        SortedMap<String,String> pinned=new TreeMap<>();
        if(previous!=null&&previous.segmented!=null){
            need(scope.story.equals(previous.story)&&scope.oldV1.equals(previous.legacy));
            BundleOpaqueDirectoryV3.View prior=BundleOpaqueDirectoryV3.openFixture(scope.roster,scope.author.device,
                previous.segmented,remote,recovery,current);
            for(BundleOpaqueDirectoryV3.Locator old:prior.rows(recovery,current)){
                need(old.ordinal==0&&old.table.equals(previous.members.get(old.id))&&pinned.put(old.id,old.table)==null);
                candidates.add(old);
            }
            need(pinned.equals(previous.members));
        }
        int before=pinned.size();
        for(Produced row:accepted){
            need(row!=null&&row.scope==scope&&row.remote==remote&&candidates.size()<128);
            need(pinned.put(row.descriptor.id,row.descriptor.table)==null);
            // Preserve H's independent packet readback again before the
            // candidate catalogue, not just the first post-create receipt.
            Recipe checked=decode(scope,scope.exact(remote,"member",row.descriptor.table,DOC,current),recovery);
            need(checked.metadata.id.equals(row.descriptor.id));
            Set<String> packs=new HashSet<>();
            for(Frame frame:checked.frames)if(packs.add(frame.pack))
                need(scope.exact(remote,"pack",frame.pack,frame.total,current).length==frame.total);
            candidates.add(row.descriptor);
        }
        need(candidates.size()==before+accepted.size());
        BundleOpaqueDirectoryV3.Pin pin=BundleOpaqueDirectoryV3.publishFixture(scope.roster,scope.author.device,scope.story,candidates,remote,
            writer,recovery,()->scope.owns(remote)&&current.getAsBoolean());
        return new Snapshot(pin,pinned);
    }

    /** Only the durable ACK reader can call this using the exact signed member map. */
    static View open(Scope scope,BundleOpaqueDirectoryV3.Pin known,Map<String,String> members,Store remote,byte[] recovery,
                     BooleanSupplier lease)throws IOException{
        need(known!=null&&scope.story.equals(known.archive)&&members.size()==known.rows);scope.active(remote,lease);
        BooleanSupplier bound=()->scope.owns(remote)&&lease.getAsBoolean();
        return new View(scope,BundleOpaqueDirectoryV3.openFixture(scope.roster,scope.author.device,known,remote,recovery,bound),members,remote,bound);
    }
    static final class View {
        private final Scope scope;
        private final BundleOpaqueDirectoryV3.View index;
        private final Map<String,String> members;
        private final Store remote;
        private final BooleanSupplier lease;
        private View(Scope scope,BundleOpaqueDirectoryV3.View index,Map<String,String> members,Store remote,BooleanSupplier lease){
            this.scope=scope;this.index=index;this.members=members;this.remote=remote;this.lease=lease;
        }
        Optional<Member> lookup(String id,byte[] recovery,BooleanSupplier current)throws IOException{
            need(current!=null);BooleanSupplier live=()->lease.getAsBoolean()&&current.getAsBoolean();
            Optional<BundleOpaqueDirectoryV3.Locator> located=pointer(id,recovery,live);
            return located.isPresent()?Optional.of(member(located.get(),recovery,live)):Optional.empty();
        }
        private Optional<BundleOpaqueDirectoryV3.Locator> pointer(String id,byte[] recovery,BooleanSupplier live)throws IOException{
            Optional<BundleOpaqueDirectoryV3.Locator> location=index.lookup(id,recovery,live);
            String expected=members.get(id);
            if(!location.isPresent()){need(expected==null);return Optional.empty();}
            BundleOpaqueDirectoryV3.Locator pointer=location.get();
            need(expected!=null&&expected.equals(pointer.table)&&pointer.ordinal==0&&pointer.id.equals(id));
            return location;
        }
        // A complete directory is one authenticated traversal, not a series
        // of independent cold path lookups. The exact signed member map stays
        // the authority for each descriptor and omission is never inferred.
        private List<BundleOpaqueDirectoryV3.Locator> allPointers(byte[] recovery,BooleanSupplier live)throws IOException{
            List<BundleOpaqueDirectoryV3.Locator> indexed=index.rows(recovery,live);
            need(indexed.size()==members.size());
            Set<String> seen=new HashSet<>();
            for(BundleOpaqueDirectoryV3.Locator row:indexed)
                need(seen.add(row.id)&&row.ordinal==0&&row.table.equals(members.get(row.id)));
            guard(live);return indexed;
        }
        List<Member> members(byte[] recovery,BooleanSupplier current)throws IOException{
            need(current!=null);BooleanSupplier live=()->lease.getAsBoolean()&&current.getAsBoolean();
            guard(live);List<Member> checked=new ArrayList<>(members.size());
            for(BundleOpaqueDirectoryV3.Locator row:allPointers(recovery,live))checked.add(member(row,recovery,live));
            guard(live);return checked;
        }
        private Member member(BundleOpaqueDirectoryV3.Locator pointer,byte[] recovery,BooleanSupplier live)throws IOException{
            byte[] wire=scope.exact(remote,"member",pointer.table,DOC,live);
            need(wire.length==pointer.size&&MessageDigest.isEqual(hash(wire),pointer.expectedHash()));
            Recipe selected=decode(scope,wire,recovery);
            need(selected.metadata.id.equals(pointer.id));guard(live);
            return new Member(scope,selected,remote,live);
        }
        /** All paths in the new bounded index must resolve, including old IDs
         * on newly encrypted pages. Only NEW descriptors/PACKs need full GET;
         * historical immutable payloads retain the previous positive ACK. */
        void verifyAdded(Set<String> prior,byte[] recovery,BooleanSupplier live)throws IOException{
            Map<String,Integer> seen=new HashMap<>();
            for(BundleOpaqueDirectoryV3.Locator row:allPointers(recovery,live)){
                if(prior.contains(row.id))continue;
                Member proof=member(row,recovery,live);
                for(Frame frame:proof.recipe.frames){
                    Integer already=seen.putIfAbsent(frame.pack,frame.total);
                    if(already==null)need(scope.exact(remote,"pack",frame.pack,frame.total,live).length==frame.total);
                    else need(already==frame.total);
                }
            }
        }
    }
    static final class Member {
        final BundleOpaqueTableV3.Metadata metadata;
        final long size;
        private final Scope scope;
        private final Recipe recipe;
        private final Store remote;
        private final BooleanSupplier lease;
        private Member(Scope scope,Recipe recipe,Store remote,BooleanSupplier lease){
            this.scope=scope;this.recipe=recipe;this.remote=remote;this.lease=lease;metadata=recipe.metadata;size=recipe.size;
        }
        byte[] expectedHash()throws IOException{guard(lease);byte[] proof=recipe.expected.clone();guard(lease);return proof;}
        Session open(byte[] recovery,BooleanSupplier live)throws IOException{
            need(live!=null);BooleanSupplier combined=()->lease.getAsBoolean()&&live.getAsBoolean();
            guard(combined);return new Session(this,key(scope,"frame",recovery,recipe.batch),combined);
        }
    }
    static final class Session implements AutoCloseable {
        private final Member member;
        private final byte[] key;
        private final BooleanSupplier current;
        private final AtomicBoolean closed=new AtomicBoolean();
        private final AtomicReference<BundleOpaqueTableV3.RangeLease> inFlight=new AtomicReference<>();
        private int cached=-1;
        private byte[] page;
        private Session(Member member,byte[] key,BooleanSupplier current){this.member=member;this.key=key;this.current=current;}
        private boolean live(){return !closed.get()&&current.getAsBoolean()&&member.scope.owns(member.remote);}
        synchronized byte[] read(long at,int count)throws IOException{
            byte[] out=null;boolean ok=false;
            try{
                guard(this::live);need(at>=0&&count>=0&&count<=PAGE&&at<=member.size-count);
                out=new byte[count];
                int wrote=0;
                while(wrote<count){
                    long cursor=at+wrote;int ordinal=(int)(cursor/BLOCK),inside=(int)(cursor%BLOCK);
                    if(cached!=ordinal)fill(ordinal);
                    int piece=Math.min(count-wrote,page.length-inside);need(piece>0);
                    System.arraycopy(page,inside,out,wrote,piece);wrote+=piece;
                }
                guard(this::live);ok=true;return out;
            }finally{if(!ok){if(out!=null)Arrays.fill(out,(byte)0);close();}}
        }
        private void fill(int ordinal)throws IOException{
            guard(this::live);erasePage();
            Frame frame=member.recipe.frames.get(ordinal);Scope scope=member.scope;
            BundleOpaqueTableV3.Target target=new BundleOpaqueTableV3.Target(scope.backend,scope.prefix+"pack/"+frame.pack,frame.offset,
                frame.clear+TAG,frame.total);
            BundleOpaqueTableV3.RangeLease range=member.remote.openRange(target,this::live);
            need(range!=null&&range.claim()); // On false this is not our lease to cancel.
            inFlight.set(range);
            try{
                guard(this::live);need(range.backend()==scope.backend&&range.target()==target);
                byte[] cipher=range.readExact();
                guard(this::live);need(cipher!=null&&cipher.length==frame.clear+TAG&&MessageDigest.isEqual(hash(cipher),frame.cipher));
                page=aes(Cipher.DECRYPT_MODE,key,nonce(ordinal),aad(scope,member.recipe,ordinal,frame.clear,frame.plain),cipher);
                guard(this::live);need(page.length==frame.clear&&MessageDigest.isEqual(hash(page),frame.plain));
                cached=ordinal;
            }finally{if(inFlight.compareAndSet(range,null))range.close();}
        }
        private void erasePage(){if(page!=null){Arrays.fill(page,(byte)0);page=null;}cached=-1;}
        @Override public void close(){
            if(!closed.compareAndSet(false,true))return;
            BundleOpaqueTableV3.RangeLease pending=inFlight.getAndSet(null);
            try{if(pending!=null)pending.close();}
            finally{synchronized(this){erasePage();Arrays.fill(key,(byte)0);}}
        }
    }

    static byte[] encode(Scope scope,Recipe recipe,PrivateKey writer,byte[] recovery)throws IOException{
        byte[] raw=PackageWire.wire(out->{
            out.writeUTF(scope.context+"member");recipe.metadata.write(out);out.writeLong(recipe.size);out.write(recipe.expected);
            out.write(recipe.batch);out.writeShort(recipe.frames.size());
            for(Frame frame:recipe.frames){
                out.write(unhex(frame.pack));out.writeInt(frame.offset);out.writeInt(frame.clear);out.writeInt(frame.total);
                out.write(frame.plain);out.write(frame.cipher);
            }
        });
        byte[] signed=null;
        try{
            signed=PackageWire.sign(raw,writer);
            byte[] iv=random(12),wire=crypt(Cipher.ENCRYPT_MODE,scope,"manifest",recipe.batch,recovery,iv,text(scope.context+"envelope"),signed);
            need(wire.length+28<=DOC);
            return PackageWire.wire(out->{out.write(recipe.batch);out.write(iv);out.write(wire);});
        }finally{Arrays.fill(raw,(byte)0);if(signed!=null)Arrays.fill(signed,(byte)0);}
    }
    static Recipe decode(Scope scope,byte[] wire,byte[] recovery)throws IOException{
        need(wire.length>28+TAG&&wire.length<=DOC);
        byte[] batch=Arrays.copyOf(wire,16),iv=Arrays.copyOfRange(wire,16,28);
        byte[] signed=crypt(Cipher.DECRYPT_MODE,scope,"manifest",batch,recovery,iv,text(scope.context+"envelope"),
            Arrays.copyOfRange(wire,28,wire.length));
        byte[] raw;
        try{raw=PackageWire.verify(signed,scope.author.signingKey);}finally{Arrays.fill(signed,(byte)0);}
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            need(in.readUTF().equals(scope.context+"member"));
            BundleOpaqueTableV3.Metadata metadata=BundleOpaqueTableV3.Metadata.read(in);
            long size=in.readLong();byte[] expected=bytes(in,32);
            need(size>=0&&size<=FILE_CAP&&MessageDigest.isEqual(bytes(in,16),batch));
            int n=in.readUnsignedShort();
            need(n==(size+BLOCK-1)/BLOCK&&(size>0||MessageDigest.isEqual(expected,hash(new byte[0]))));
            List<Frame> frames=new ArrayList<>();
            Set<String> packs=new HashSet<>();
            String prior=null;int at=0,group=0;
            for(int i=0;i<n;i++){
                String pack=hex(bytes(in,32));int offset=in.readInt(),clear=in.readInt(),total=in.readInt();
                if(i%IN_PACK==0){
                    need(prior==null||at==group);need(packs.add(pack));prior=pack;at=0;group=total;
                }
                need(pack.equals(prior)&&group==total&&total>0&&total<=GROUP&&offset==at&&
                    clear==Math.min((long)BLOCK,size-(long)i*BLOCK)&&clear+TAG<=total-at);
                at+=clear+TAG;frames.add(new Frame(pack,offset,clear,total,bytes(in,32),bytes(in,32)));
            }
            need(at==group&&in.read()==-1);return new Recipe(metadata,size,expected,batch,frames);
        }finally{Arrays.fill(raw,(byte)0);}
    }
    private static byte[] aad(Scope scope,Recipe r,int ordinal,int clear,byte[] hash)throws IOException{
        return PackageWire.wire(out->{
            out.writeUTF(scope.context+"frame");r.metadata.write(out);out.writeLong(r.size);out.write(r.expected);
            out.writeInt(ordinal);out.writeLong((long)ordinal*BLOCK);out.writeInt(clear);out.write(hash);
        });
    }
    private static byte[] crypt(int mode,Scope s,String purpose,byte[] batch,byte[] recovery,byte[] iv,byte[] aad,byte[] body)throws IOException{
        byte[] key=key(s,purpose,recovery,batch);
        try{return aes(mode,key,iv,aad,body);}finally{Arrays.fill(key,(byte)0);}
    }
    private static byte[] key(Scope s,String purpose,byte[] recovery,byte[] batch)throws IOException{
        need(recovery!=null&&recovery.length==32);
        try{Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(recovery,"HmacSHA256"));
            m.update(text(s.context+purpose));return m.doFinal(batch);
        }catch(GeneralSecurityException denied){throw new IOException("Invalid segmented fixture key");}
    }
    private static byte[] aes(int mode,byte[] key,byte[] iv,byte[] aad,byte[] body)throws IOException{
        try{Cipher a=Cipher.getInstance("AES/GCM/NoPadding");
            a.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));a.updateAAD(aad);return a.doFinal(body);
        }catch(GeneralSecurityException denied){throw new IOException("Invalid segmented frame authentication");}
    }
    private static byte[] nonce(int ordinal){return ByteBuffer.allocate(12).putLong(0).putInt(ordinal).array();}
    private static byte[] random(int n){byte[] b=new byte[n];RNG.nextBytes(b);return b;}
    private static byte[] bytes(DataInputStream in,int n)throws IOException{byte[] b=new byte[n];in.readFully(b);return b;}
    private static byte[] unhex(String hex){
        byte[] raw=new byte[32];for(int i=0;i<32;i++)raw[i]=(byte)(Character.digit(hex.charAt(2*i),16)*16+Character.digit(hex.charAt(2*i+1),16));
        return raw;
    }
    static boolean digest(String s){return s!=null&&s.matches("[0-9a-f]{64}");}
    static void need(boolean valid)throws IOException{if(!valid)throw new IOException("Invalid segmented V3 fixture proof");}
}
