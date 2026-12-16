package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import static pro.veor.notes.cloudlab.BundleSegmentedV3.*;
import static pro.veor.notes.cloudlab.PackedFiles.hash;
import static pro.veor.notes.cloudlab.PackedFiles.hex;
import static pro.veor.notes.cloudlab.PackedFiles.sha;
import static pro.veor.notes.cloudlab.PackedFiles.text;

/** Fixture-only bounded body outbox, using the existing segmented I wire and one quota.
 * Files must be in an already-created app-private directory. No S3 or Android entry point. */
final class BundleBodyOutboxV3 {
    private static final String MODE="segmented-body-j1/";
    private static final int CAP=GROUP+64*1024, PROOF=16*1024, ITEMS=8;
    private static final SecureRandom RNG=new SecureRandom();
    private BundleBodyOutboxV3(){}

    /** Already allocated by the fixture census owner: never derived from a pathname.
     * Same scope can hold multiple restartable jobs without interchangeable state. */
    static final class Slot {
        final String job,id;
        Slot(String job,String id)throws IOException{
            need(digest(job)&&BundleOpaqueDirectoryV3.accepts(id));this.job=job;this.id=id;
        }
    }
    static final class ReceiptRequest {
        final String id,digest;
        private ReceiptRequest(String id,String digest){this.id=id;this.digest=digest;}
    }

    private static final class Plan {
        final Recipe shape;
        final List<byte[]> clear;
        final byte[] signed;
        Plan(Recipe shape,List<byte[]> clear,byte[] signed){this.shape=shape;this.clear=clear;this.signed=signed;}
    }
    private static final class Accepted {
        final String digest;
        final List<byte[]> cipher;
        Accepted(String digest,List<byte[]> cipher){this.digest=digest;this.cipher=cipher;}
    }
    private static final class State {
        final Plan plan;
        final List<Accepted> accepted=new ArrayList<>();
        byte[] pending=new byte[0];
        String finished="";
        State(Plan plan){this.plan=plan;}
        int first(){return accepted.size()*IN_PACK;}
        boolean hasBody(){return first()<plan.clear.size();}
        boolean done(){return !finished.isEmpty();}
    }
    static final class Wave {
        final int items,bytes;
        final boolean complete;
        private Wave(int items,int bytes,boolean complete){this.items=items;this.bytes=bytes;this.complete=complete;}
    }

    /** One initial, bounded-memory full scan. No encryption of a source
     * frame until the owner-signed ordered clear digests and fresh batch
     * nonce are persistent, tied to the exact whole hash and archive pins. */
    static void prepare(Path file,Scope scope,BundleOpaqueDirectoryV3.Pin grouped,Slot slot,BundleOpaqueTableV3.Metadata metadata,
                        long size,byte[] expected,Source source,Store store,byte[] recovery,byte[] privateState,PrivateKey writer,
                        BooleanSupplier live)throws IOException{
        scope.active(store,live); context(scope,grouped,slot);
        need(metadata!=null&&metadata.id.equals(slot.id)&&size>=0&&size<=FILE_CAP&&expected!=null&&expected.length==32&&(size==0||source!=null));
        try(FileChannel ignored=lock(file)){
            validateTemporary(file);
            need(Files.notExists(file,LinkOption.NOFOLLOW_LINKS));
            // Fail a wrong signer before reading the producer or provider.
            proveWriter(scope,writer);
            if(grouped!=null)BundleOpaqueTableV3.openFixture(scope.roster,scope.author.device,grouped,scope.oldV1,scope.backend,store,
                recovery,()->scope.owns(store)&&live.getAsBoolean());
            MessageDigest full=sha();List<byte[]> blocks=new ArrayList<>();byte[] fingerprint=expected.clone();
            for(long offset=0;offset<size;offset+=BLOCK){
                scope.active(store,live);
                int n=(int)Math.min(BLOCK,size-offset);
                byte[] raw=source.read(offset,n);
                try{scope.active(store,live);need(raw!=null&&raw.length==n);full.update(raw);blocks.add(hash(raw));}
                finally{if(raw!=null)Arrays.fill(raw,(byte)0);}
            }
            need(MessageDigest.isEqual(full.digest(),fingerprint));
            byte[] batch=new byte[16];RNG.nextBytes(batch);
            byte[] plain=BundleWriteV2.wire(out->{
                out.writeUTF(context(scope,grouped,slot)+"plan");metadata.write(out);out.writeLong(size);out.write(fingerprint);
                out.write(batch);out.writeShort(blocks.size());for(byte[] exact:blocks)out.write(exact);
            });
            byte[] signed;
            try{signed=BundleWriteV2.signFixture(plain,writer);}finally{Arrays.fill(plain,(byte)0);}
            Plan plan=plan(scope,grouped,slot,signed);
            save(file,scope,grouped,slot,recovery,privateState,new State(plan),()->scope.owns(store)&&live.getAsBoolean());
        }
    }

    /** Each wave budgets exact candidate ciphertext bytes and attempted objects
     * (including pending reconciliation); quotas are reserved independently
     * and durably. A just-accepted but unacknowledged body remains the only
     * pending object, never generated or signed again from source on retry. */
    static Wave step(Path file,Scope scope,BundleOpaqueDirectoryV3.Pin grouped,Slot slot,Source source,Store store,CloudLedger quota,
                     int maxItems,int maxBytes,byte[] recovery,byte[] privateState,PrivateKey writer,BooleanSupplier live)throws IOException{
        need(quota!=null&&maxItems>=1&&maxItems<=ITEMS&&maxBytes>=0&&maxBytes<=ITEMS*GROUP);
        scope.active(store,live);BooleanSupplier bound=()->scope.owns(store)&&live.getAsBoolean();
        try(FileChannel ignored=lock(file)){
            validateTemporary(file);
            State state=load(file,scope,grouped,slot,recovery,privateState);
            int items=0,budgeted=0;
            while(!state.done()&&items<maxItems){
                CloudIndex.guard(bound);
                boolean body=state.hasBody();
                if(state.pending.length==0){
                    if(maxBytes==budgeted)break;
                    if(body){
                        if(bodyBytes(state)>maxBytes-budgeted)break; // No reads or reservation over a wave limit.
                        proveWriter(scope,writer);
                        state.pending=packet(state,scope,source,recovery,bound);
                    }else{
                        proveWriter(scope,writer);
                        Recipe manifest=new Recipe(state.plan.shape.metadata,state.plan.shape.size,state.plan.shape.expected,
                            state.plan.shape.batch,frames(state));
                        state.pending=encode(scope,manifest,writer,recovery);
                        verifyDescriptor(scope,state,recovery);
                    }
                    save(file,scope,grouped,slot,recovery,privateState,state,bound);
                }
                int bytes=state.pending.length;
                if(bytes>maxBytes-budgeted)break;
                if(!body)verifyDescriptor(scope,state,recovery);
                forceDirectory(file.toAbsolutePath().getParent()); // Re-establish a previous uncertain rename before touching the provider.
                String digest=hex(hash(state.pending)),address=scope.prefix+(body?"pack/":"member/")+digest;
                ImmutablePut.admit(address,state.pending,store::get,store::putIfAbsent,bound,present->{
                    if(!present)proveWriter(scope,writer);
                    CloudIndex.guard(bound);quota.reserve(reservation(scope.fixtureIdentity,address),bytes);
                });
                need(digest.equals(hex(hash(state.pending))));CloudIndex.guard(bound);
                if(body)state.accepted.add(accept(state,digest));
                else state.finished=digest;
                state.pending=new byte[0];
                save(file,scope,grouped,slot,recovery,privateState,state,bound);
                items++;budgeted+=bytes;
            }
            CloudIndex.guard(bound);return new Wave(items,budgeted,state.done());
        }
    }

    /** Not an archive publication. The unchanged I coordinator still validates
     * descendants and admits the exact final commit; H/V1 are never fallback. */
    static Produced receipt(Path file,Scope scope,BundleOpaqueDirectoryV3.Pin grouped,Slot slot,Store store,byte[] recovery,byte[] privateState,
                            BooleanSupplier live)throws IOException{
        scope.active(store,live);
        try(FileChannel ignored=lock(file)){
            validateTemporary(file);
            State state=load(file,scope,grouped,slot,recovery,privateState);
            need(state.done());forceDirectory(file.toAbsolutePath().getParent());
            return exactReceipt(scope,store,new ReceiptRequest(state.plan.shape.metadata.id,state.finished),recovery,live);
        }
    }

    static String reservation(String backend,String address)throws IOException{
        need(backend!=null&&backend.matches("fixture/[0-9a-f]{64}")&&address!=null&&
            address.matches("proto-v3-segmented/[0-9a-f]{32}/[0-9a-f]{32}/e[0-9]+/(pack|member|commit)/[0-9a-f]{64}"));
        String vault=address.split("/",4)[1];
        // Same per-profile journal and key for every attempt to that physical
        // typed object. This is a local alias, never an S3 address.
        return "space-v1/"+vault+"/blob/"+hex(hash(text("fixture-reservation/segmented/"+backend+"/"+address)));
    }
    private static String context(Scope scope,BundleOpaqueDirectoryV3.Pin grouped,Slot slot)throws IOException{
        need(scope!=null&&slot!=null);
        if(grouped!=null)need(digest(grouped.archive)&&digest(grouped.root));
        return scope.context+MODE+slot.job+"/"+slot.id+"/"+scope.oldV1+"/"+(grouped==null?"none":
            grouped.archive+"/"+grouped.root+"/"+grouped.level+"/"+grouped.rows)+"/";
    }
    private static Plan plan(Scope scope,BundleOpaqueDirectoryV3.Pin grouped,Slot slot,byte[] signed)throws IOException{
        byte[] raw=BundleReadV2.verify(signed,scope.author.signingKey);
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            need(in.readUTF().equals(context(scope,grouped,slot)+"plan"));
            BundleOpaqueTableV3.Metadata metadata=BundleOpaqueTableV3.Metadata.read(in);
            need(metadata.id.equals(slot.id));
            long size=in.readLong();byte[] expected=take(in,32),batch=take(in,16);
            need(size>=0&&size<=FILE_CAP&&(size>0||MessageDigest.isEqual(expected,hash(new byte[0]))));
            int n=in.readUnsignedShort();need(n==(size+BLOCK-1)/BLOCK);
            List<byte[]> hashes=new ArrayList<>(n);
            for(int i=0;i<n;i++)hashes.add(take(in,32));
            need(in.read()==-1);return new Plan(new Recipe(metadata,size,expected,batch,Collections.emptyList()),hashes,signed);
        }finally{Arrays.fill(raw,(byte)0);}
    }
    private static void proveWriter(Scope scope,PrivateKey writer)throws IOException{
        need(writer!=null);
        BundleReadV2.verify(BundleWriteV2.signFixture(text(scope.context+MODE+"writer"),writer),scope.author.signingKey);
    }
    private static int blocks(State state,int from){return Math.min(IN_PACK,state.plan.clear.size()-from);}
    private static int clear(State state,int i){return (int)Math.min(BLOCK,state.plan.shape.size-(long)i*BLOCK);}
    private static int bodyBytes(State state){return bodyBytes(state,state.first());}
    private static int bodyBytes(State state,int start){
        int count=blocks(state,start),len=0;
        for(int i=0;i<count;i++)len+=clear(state,start+i)+TAG;
        return len;
    }
    private static byte[] packet(State state,Scope scope,Source source,byte[] recovery,BooleanSupplier live)throws IOException{
        need(source!=null);
        ByteArrayOutputStream body=new ByteArrayOutputStream(bodyBytes(state));
        int from=state.first();
        for(int i=from;i<from+blocks(state,from);i++){
            CloudIndex.guard(live);
            byte[] raw=source.read((long)i*BLOCK,clear(state,i));
            try{
                CloudIndex.guard(live);
                body.write(encryptChecked(scope,state.plan.shape,i,raw,state.plan.clear.get(i),recovery));
            }finally{if(raw!=null)Arrays.fill(raw,(byte)0);}
        }
        byte[] exact=body.toByteArray();need(exact.length==bodyBytes(state));return exact;
    }
    private static Accepted accept(State state,String digest)throws IOException{
        int pos=0,first=state.first();List<byte[]> hashes=new ArrayList<>();
        for(int i=first;i<first+blocks(state,first);i++){
            int length=clear(state,i)+TAG;need(length<=state.pending.length-pos);
            hashes.add(sha().digest(Arrays.copyOfRange(state.pending,pos,pos+length)));pos+=length;
        }
        need(pos==state.pending.length);return new Accepted(digest,hashes);
    }
    private static List<Frame> frames(State state)throws IOException{
        List<Frame> frames=new ArrayList<>();
        for(int group=0;group<state.accepted.size();group++){
            Accepted pack=state.accepted.get(group);int start=group*IN_PACK,pos=0,total=bodyBytes(state,start);
            for(byte[] cipher:pack.cipher){
                int ordinal=frames.size(),clear=clear(state,ordinal);
                frames.add(new Frame(pack.digest,pos,clear,total,state.plan.clear.get(ordinal),cipher));pos+=clear+TAG;
            }
            need(pos==total);
        }
        need(frames.size()==state.plan.clear.size());return frames;
    }
    private static void verifyDescriptor(Scope scope,State state,byte[] recovery)throws IOException{
        Recipe actual=decode(scope,state.pending,recovery),expected=state.plan.shape;
        need(actual.size==expected.size&&Arrays.equals(actual.expected,expected.expected)&&Arrays.equals(actual.batch,expected.batch));
        need(Arrays.equals(BundleWriteV2.wire(actual.metadata::write),BundleWriteV2.wire(expected.metadata::write)));
        List<Frame> exact=frames(state);need(actual.frames.size()==exact.size());
        for(int i=0;i<exact.size();i++){
            Frame a=actual.frames.get(i),b=exact.get(i);
            need(a.pack.equals(b.pack)&&a.offset==b.offset&&a.clear==b.clear&&a.total==b.total&&
                Arrays.equals(a.plain,b.plain)&&Arrays.equals(a.cipher,b.cipher));
        }
    }

    private static FileChannel lock(Path file)throws IOException{
        FileChannel channel=FileChannel.open(sibling(file,".writer.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
        boolean owned=false;
        try{
            try{owned=channel.tryLock()!=null;}
            catch(OverlappingFileLockException busy){throw new IOException("Fixture body outbox already owned");}
            if(!owned)throw new IOException("Fixture body outbox already owned");
            return channel;
        }finally{if(!owned)channel.close();}
    }
    private static void validateTemporary(Path file)throws IOException{
        Path candidate=sibling(file,".pending.tmp");
        need(Files.notExists(candidate,LinkOption.NOFOLLOW_LINKS)||Files.isRegularFile(candidate,LinkOption.NOFOLLOW_LINKS));
    }
    private static Path sibling(Path file,String suffix){return file.toAbsolutePath().resolveSibling(file.getFileName()+suffix);}
    private static void forceDirectory(Path folder)throws IOException{
        try(FileChannel parent=FileChannel.open(folder,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){parent.force(true);}
    }
    private static State load(Path file,Scope scope,BundleOpaqueDirectoryV3.Pin grouped,Slot slot,byte[] recovery,byte[] key)throws IOException{
        byte[] stored;
        try(FileChannel opened=FileChannel.open(file,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);
            DataInputStream disk=new DataInputStream(Channels.newInputStream(opened))){
            long n=opened.size();need(n>28&&n<=CAP);
            stored=take(disk,(int)n);need(disk.read()==-1);
        }
        byte[] decoded=crypt(Cipher.DECRYPT_MODE,context(scope,grouped,slot),recovery,key,Arrays.copyOf(stored,12),Arrays.copyOfRange(stored,12,stored.length));
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(decoded))){
            int n=in.readInt();need(n>0&&n<=PROOF);State state=new State(plan(scope,grouped,slot,take(in,n)));
            int groups=in.readUnsignedShort(),max=(state.plan.clear.size()+IN_PACK-1)/IN_PACK;need(groups<=max);
            Set<String> digests=new HashSet<>();
            for(int i=0;i<groups;i++){
                String packet=in.readUTF();need(digest(packet)&&digests.add(packet));
                List<byte[]> hashes=new ArrayList<>();
                for(int j=0;j<blocks(state,i*IN_PACK);j++)hashes.add(take(in,32));
                state.accepted.add(new Accepted(packet,hashes));
            }
            state.finished=in.readUTF();
            int len=in.readInt();
            need((state.finished.isEmpty()||digest(state.finished)&&groups==max&&len==0)&&len>=0&&
                (len==0||(state.hasBody()?len==bodyBytes(state):len<=DOC)));
            state.pending=take(in,len);need(in.read()==-1);return state;
        }finally{Arrays.fill(decoded,(byte)0);}
    }
    private static void save(Path file,Scope scope,BundleOpaqueDirectoryV3.Pin grouped,Slot slot,byte[] recovery,byte[] key,State state,
                             BooleanSupplier live)throws IOException{
        byte[] plain=BundleWriteV2.wire(out->{
            out.writeInt(state.plan.signed.length);out.write(state.plan.signed);out.writeShort(state.accepted.size());
            for(Accepted packet:state.accepted){out.writeUTF(packet.digest);for(byte[] sha:packet.cipher)out.write(sha);}
            out.writeUTF(state.finished);out.writeInt(state.pending.length);out.write(state.pending);
        });
        byte[] iv=new byte[12],cipher;RNG.nextBytes(iv);
        try{cipher=crypt(Cipher.ENCRYPT_MODE,context(scope,grouped,slot),recovery,key,iv,plain);}
        finally{Arrays.fill(plain,(byte)0);}
        need(iv.length+cipher.length<=CAP);CloudIndex.guard(live);
        Path temporary=sibling(file,".pending.tmp");
        // Only this locked journal may use the temp name. An abandoned regular
        // temp has encrypted bytes only; no following or deleting a symlink.
        if(!Files.notExists(temporary,LinkOption.NOFOLLOW_LINKS)){
            need(Files.isRegularFile(temporary,LinkOption.NOFOLLOW_LINKS));Files.delete(temporary);
        }
        try(FileChannel opened=FileChannel.open(temporary,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
            write(opened,iv);write(opened,cipher);opened.force(true);
        }
        CloudIndex.guard(live);
        Files.move(temporary,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        forceDirectory(file.toAbsolutePath().getParent());CloudIndex.guard(live);
    }
    private static byte[] crypt(int mode,String context,byte[] recovery,byte[] secret,byte[] iv,byte[] value)throws IOException{
        need(recovery!=null&&recovery.length==32&&secret!=null&&secret.length==32&&!MessageDigest.isEqual(secret,recovery));
        byte[] derived=null;
        try{
            Mac h=Mac.getInstance("HmacSHA256");h.init(new SecretKeySpec(secret,"HmacSHA256"));h.update(text(context+"journal key"));
            derived=h.doFinal(recovery);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode,new SecretKeySpec(derived,"AES"),new GCMParameterSpec(128,iv));cipher.updateAAD(text(context+"journal envelope"));
            return cipher.doFinal(value);
        }catch(GeneralSecurityException denied){throw new IOException("Invalid segmented body outbox envelope");}
        finally{if(derived!=null)Arrays.fill(derived,(byte)0);}
    }
    private static void write(FileChannel to,byte[] raw)throws IOException{
        ByteBuffer b=ByteBuffer.wrap(raw);while(b.hasRemaining())to.write(b);
    }
    private static byte[] take(DataInputStream in,int n)throws IOException{byte[] bytes=new byte[n];in.readFully(bytes);return bytes;}
}
