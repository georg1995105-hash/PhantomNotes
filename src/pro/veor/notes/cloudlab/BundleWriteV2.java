package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import static pro.veor.notes.cloudlab.CloudIndex.guard;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Isolated proto-v2 coordinator; no installed profile can authorize it.
 * The caller holds the trusted expected predecessor, current consent and exact provider scope. */
final class BundleWriteV2 {
    private static final String DOMAIN="notes/local-prototype/v2/", PROOF=DOMAIN+"writer-proof/";
    private static final int STAGED=1,PENDING=2,PUBLISHED=3, DOC=32768, GROUP=1024*1024, CENSUS=128*1024;
    private static final int BUFFER=GROUP+2*DOC+4096, MAGIC=0x4e573232, COMPOSITE_MAGIC=0x4e574631;
    private static final int WHOLE_BUFFER=BUFFER+BundleCompositeV2.PARTS*(BundleCompositeV2.PART_CAP+256)+BundleCompositeV2.CAP;
    private BundleWriteV2(){}
    interface Store extends BundleReadV2.ReadStore {
        String fixtureIdentity();
        void putIfAbsent(String key,byte[] encrypted)throws IOException;
    }
    enum Phase { STAGE, ROOT_PENDING, DIRECTORY_PENDING, COMMIT_PENDING, PUBLISHED }
    interface Fault {void at(Phase phase,boolean durable)throws IOException;}
    private static final Fault NONE=(p,d)->{};
    interface Wire {void write(DataOutputStream out)throws IOException;}

    static final class Admission {
        final CloudRoster.Verified roster;
        final CloudRoster.Member author;
        final String prefix,scope,scopeId,provider,legacy;
        final long expires;
        private Admission(CloudRoster.Verified roster,CloudRoster.Member author,String scope,String provider,
                          String legacy,long expires,String scopeId){
            this.roster=roster;this.author=author;this.scope=scope;this.scopeId=scopeId;
            this.provider=provider;this.legacy=legacy;this.expires=expires;
            prefix="proto-v2/"+roster.vault+"/"+author.device+"/e"+roster.epoch+"/";
        }
    }

    /** Exact syntax is intentionally fixture-only; no endpoint/token/URL is accepted.
     * Both attestation records are signed by independently pinned keys. */
    static Admission authorizeFixture(String vault,long epoch,PublicKey owner,byte[] signedRoster,String provider,
                                      byte[] policy,byte[] peerAck)throws IOException{
        need(provider!=null&&provider.matches("fixture/[0-9a-f]{64}"));
        CloudRoster.Verified roster=CloudRoster.verify(vault,epoch,owner,signedRoster);
        need(epoch>0&&roster.epoch==epoch);
        byte[] raw=verify(policy,owner,DOC);
        try(DataInputStream in=input(raw)){
            String scope=roster.vault+"/"+roster.epoch+"/"+roster.fingerprint+"/"+provider;
            need(in.readUTF().equals(PROOF+"permit/"+scope));
            String writer=in.readUTF(),peer=in.readUTF();long max=in.readLong(),expiry=in.readLong();
            String legacy=in.readUTF(),ackDigest=in.readUTF();
            CloudRoster.Member author=roster.members.get(writer),partner=roster.members.get(peer);
            long now=System.currentTimeMillis();
            need(author!=null&&partner!=null&&!writer.equals(peer)&&author.reservedBytes>0&&max==author.reservedBytes
                &&expiry>now&&expiry-now<=3_600_000L&&in.read()==-1
                &&(legacy.isEmpty()||legacy.matches("space-v1/"+vault+"/catalog/"+CloudIndex.pin(author.signingKey)+
                    "/[0-9]{19}-[0-9a-f]{64}")));
            byte[] expected=wire(ack->ack.writeUTF(PROOF+"reads-v2/"+scope+"/"+writer+"/"+peer+"/"+expiry));
            need(peerAck!=null&&peerAck.length<=DOC&&ackDigest.equals(hex(hash(peerAck)))&&MessageDigest.isEqual(expected,verify(peerAck,partner.signingKey,DOC)));
            return new Admission(roster,author,scope,provider,legacy,expiry,hex(hash(policy)));
        }
    }

    static final class Census {
        final String permit,frozen,fingerprint;
        final Map<String,Original> rows;
        private Census(String permit,String frozen,String fingerprint,Map<String,Original> rows){
            this.permit=permit;this.frozen=frozen;this.fingerprint=fingerprint;this.rows=Collections.unmodifiableMap(rows);
        }
    }
    private static final class Original {
        final long length;
        final byte[] digest;
        Original(long length,byte[] digest){this.length=length;this.digest=digest;}
        boolean is(BundleReadV2.Member member){
            return length==member.size()&&MessageDigest.isEqual(digest,member.expectedHash());
        }
    }
    /** A signed *complete* authorized census from the current source, not a scan of cloud/device copies.
     * The caller still enforces the live external census/permission lease. */
    static Census authorizedCensus(Admission scope,byte[] signed)throws IOException{
        byte[] raw=verify(signed,scope.author.signingKey,CENSUS);
        try(DataInputStream in=input(raw)){
            need(in.readUTF().equals(PROOF+"full-census/"+scope.scopeId));
            String frozen=in.readUTF();int count=in.readInt();
            need(digest(frozen)&&count>0&&count<=1024);
            Map<String,Original> rows=new TreeMap<>();
            for(int i=0;i<count;i++){
                String id=in.readUTF();long len=in.readLong();byte[] fingerprint=bytes(in,32);
                need(id.matches("[a-z0-9-]{1,48}")&&len>=0&&rows.put(id,new Original(len,fingerprint))==null);
            }
            need(in.read()==-1);
            return new Census(scope.scopeId,frozen,hex(hash(signed)),rows);
        }
    }

    static final class Pin {
        final int sequence;
        final String hash;
        Pin(int sequence,String hash)throws IOException{
            need(sequence>=0&&(sequence==0?"".equals(hash):digest(hash)));
            this.sequence=sequence;this.hash=hash;
        }
        boolean same(Pin other){return other!=null&&sequence==other.sequence&&hash.equals(other.hash);}
    }
    private static final class Overlay {
        final String base;
        final List<BundleDirectoryV2.Part> parts;
        final byte[] commit;
        Overlay(String base,List<BundleDirectoryV2.Part> parts,byte[] commit){
            this.base=base;this.parts=parts;this.commit=commit;
        }
    }
    private static final class Record {
        final int phase;
        final Pin base;
        final String census;
        final byte[] packet,table,root;
        final Overlay overlay;
        Record(int phase,Pin base,String census,byte[] packet,byte[] table,byte[] root,Overlay overlay){
            this.phase=phase;this.base=base;this.census=census;this.packet=packet;this.table=table;this.root=root;this.overlay=overlay;
        }
        Pin published()throws IOException{need(phase==PUBLISHED);return new Pin(base.sequence+1,hex(hash(root)));}
        BundleCompositeV2.Pin composite()throws IOException{
            need(phase==PUBLISHED&&overlay!=null&&overlay.commit.length>0);
            Pin content=published();return new BundleCompositeV2.Pin(content.sequence,content.hash,hex(hash(overlay.commit)));
        }
        BundleCompositeV2.Pin activeComposite()throws IOException{
            need(overlay!=null);
            return phase==PUBLISHED?composite():new BundleCompositeV2.Pin(base.sequence,base.hash,overlay.base);
        }
        Record with(Overlay updated){return new Record(phase,base,census,packet,table,root,updated);}
    }

    /** prepareFresh is only for a knowingly new isolated synthetic namespace.
     * Never infer new state from a missing file during retry/recovery. */
    static void stageFixture(Path journal,Path v1Ledger,Admission scope,Census census,Pin previous,boolean prepareFresh,
                             byte[] recovery,byte[] journalKey,byte[] packet,byte[] table,BooleanSupplier authorized,Fault fault)throws IOException{
        stage(journal,v1Ledger,scope,census,previous,null,prepareFresh,recovery,journalKey,packet,table,authorized,fault);
    }

    static void stageCompositeFixture(Path journal,Path v1Ledger,Admission scope,Census census,BundleCompositeV2.Pin previous,boolean prepareFresh,
                                      byte[] recovery,byte[] journalKey,byte[] packet,byte[] table,BooleanSupplier authorized,Fault fault)throws IOException{
        need(previous!=null);
        stage(journal,v1Ledger,scope,census,previous.archive,previous,prepareFresh,recovery,journalKey,packet,table,authorized,fault);
    }

    private static void stage(Path journal,Path v1Ledger,Admission scope,Census census,Pin previous,BundleCompositeV2.Pin compound,
                              boolean prepareFresh,byte[] recovery,byte[] journalKey,byte[] packet,byte[] table,
                              BooleanSupplier authorized,Fault fault)throws IOException{
        BooleanSupplier live=lease(scope,census,authorized);
        guard(live);need(previous!=null&&previous.sequence<128);
        try(CloudLedger exclusive=new CloudLedger(v1Ledger.toFile(),scope.author.reservedBytes,false)){
            guard(live);
            if(prepareFresh)need(previous.sequence==0&&Files.notExists(journal,LinkOption.NOFOLLOW_LINKS));
            else{
                Record old=load(journal,scope,journalKey);
                need((old.overlay==null)==(compound==null)&&old.published().same(previous));
                if(compound!=null)need(old.composite().commit.equals(compound.commit));
            }
            byte[] pack=boundedClone(packet,GROUP),toc=boundedClone(table,DOC);
            localBatch(scope,census,recovery,pack,toc,live);
            Overlay branch=compound==null?null:new Overlay(compound.commit,Collections.emptyList(),new byte[0]);
            mark(journal,scope,journalKey,new Record(STAGED,previous,census.fingerprint,pack,toc,new byte[0],branch),live,fault,Phase.STAGE);
        }
    }

    /** Resume exactly a known batch. Never regenerate a prepared root or allow a
     * second batch until the pending root has been independently read and acknowledged. */
    static Pin finishFixture(Path journal,Path v1Ledger,Admission scope,Census census,Pin previous,
                             byte[] recovery,byte[] journalKey,PrivateKey writer,Store remote,BooleanSupplier authorized,Fault fault)throws IOException{
        return finish(journal,v1Ledger,scope,census,previous,null,recovery,journalKey,writer,remote,authorized,fault).published();
    }

    static BundleCompositeV2.Pin finishCompositeFixture(Path journal,Path v1Ledger,Admission scope,Census census,
                                                       BundleCompositeV2.Pin previous,byte[] recovery,byte[] journalKey,PrivateKey writer,
                                                       BundleCompositeV2.Store remote,BooleanSupplier authorized,Fault fault)throws IOException{
        need(previous!=null);
        return finish(journal,v1Ledger,scope,census,previous.archive,previous,recovery,journalKey,
            writer,remote,authorized,fault).composite();
    }

    /** Active remains the previous durable trusted composite during a new pending
     * stage; this never consults remote objects or interprets a detached head. */
    static BundleCompositeV2.Pin localCompositeFixture(Path journal,Admission scope,byte[] journalKey,BooleanSupplier authorized)throws IOException{
        need(scope!=null&&authorized!=null);
        BooleanSupplier live=()->authorized.getAsBoolean()&&System.currentTimeMillis()<scope.expires;
        guard(live);Record record=load(journal,scope,journalKey);
        BundleCompositeV2.Pin active=record.activeComposite();
        if(record.phase==PUBLISHED){
            BundleCompositeV2.inspect(scope,active,record.overlay.commit,
                new BundleCompositeV2.Pin(record.base.sequence,record.base.hash,record.overlay.base),null,record.census);
            stabilize(journal);
        }
        guard(live);return active;
    }

    private static Record finish(Path journal,Path v1Ledger,Admission scope,Census census,Pin previous,BundleCompositeV2.Pin compound,
                                 byte[] recovery,byte[] journalKey,PrivateKey writer,Store remote,BooleanSupplier authorized,Fault fault)throws IOException{
        BooleanSupplier initial=lease(scope,census,authorized);
        guard(initial);need(previous!=null&&previous.sequence<128&&remote!=null&&scope.provider.equals(remote.fixtureIdentity()));
        BooleanSupplier live=compound==null?initial:()->initial.getAsBoolean()&&scope.provider.equals(remote.fixtureIdentity());
        try(CloudLedger ledger=new CloudLedger(v1Ledger.toFile(),scope.author.reservedBytes,false)){
            Record next=load(journal,scope,journalKey);
            need(next.base.same(previous)&&next.census.equals(census.fingerprint)&&(next.overlay==null)==(compound==null));
            if(compound!=null)need(compound.commit.equals(next.overlay.base));
            String base=previous.sequence==0?"":scope.prefix+"head/"+previous.hash;
            if(next.phase==PUBLISHED){
                confirmHead(scope,census,previous,base,next.root,null,0,live);
                if(compound!=null)BundleCompositeV2.inspect(scope,next.composite(),next.overlay.commit,compound,null,census.fingerprint);
                stabilize(journal);guard(live);return next;
            }
            guard(live);
            verify(signFixture(text(PROOF+"active-writer/"+scope.scopeId),writer),scope.author.signingKey,DOC);
            BundleReadV2.StagedTableProof batch=localBatch(scope,census,recovery,next.packet,next.table,live);
            if(compound!=null)confirmParents(scope,compound,(BundleCompositeV2.Store)remote,recovery,live);
            List<String> all=new ArrayList<>();
            Set<String> ids=new HashSet<>();
            if(previous.sequence>0){
                BundleReadV2.VerifiedIndex old=BundleReadV2.pinnedFixtureIndex(scope.roster,scope.author.device,
                    previous.sequence,previous.hash,remote,live);
                all.addAll(old.tableAddresses());
                for(int i=0;i<old.tableCount();i++){
                    for(BundleReadV2.Member earlier:old.tableAt(i,recovery,remote,live).members()){
                        Original still=census.rows.get(earlier.id());
                        need(still!=null&&still.is(earlier)&&ids.add(earlier.id()));
                    }
                }
            }
            for(BundleReadV2.StagedFrame frame:batch.frames)need(ids.add(frame.id));
            need(!all.contains(batch.address)&&all.size()<128&&ids.size()<=census.rows.size());
            all.add(batch.address);
            if(next.phase==STAGED){
                admit(scope,ledger,remote,batch.packet,next.packet,live);
                admit(scope,ledger,remote,batch.address,next.table,live);
                guard(live);
                byte[] root=signFixture(wire(out->{
                    out.writeUTF(DOMAIN+"head/"+scope.roster.vault+"/"+scope.author.device+"/"+scope.roster.epoch+"/");
                    out.writeUTF(scope.roster.fingerprint);out.writeInt(previous.sequence+1);out.writeInt(census.rows.size());
                    out.writeInt(ids.size());out.writeUTF(census.frozen);
                    out.writeUTF(base);out.writeUTF(scope.legacy);
                    out.writeShort(all.size());for(String key:all)out.writeUTF(key);
                }),writer);
                // Reject mismatched keys/lab codec before persisting or publishing any root.
                confirmHead(scope,census,previous,base,root,all,ids.size(),live);
                next=new Record(PENDING,previous,census.fingerprint,next.packet,next.table,root,next.overlay);
                mark(journal,scope,journalKey,next,live,fault,Phase.ROOT_PENDING);
            }else{
                // Previously verified referenced bytes going missing is not ordinary retry.
                // Only exact positive reads are allowed before replay of a prepared root.
                confirmHead(scope,census,previous,base,next.root,all,ids.size(),live);
                // A failed previous directory force can leave a visible but
                // unsynced atomic move. Re-stabilize before using the exact root.
                stabilize(journal);
                exact(remote,batch.packet,next.packet,live);
                exact(remote,batch.address,next.table,live);
            }
            Overlay accepted=null;
            if(compound==null)admit(scope,ledger,remote,scope.prefix+"head/"+hex(hash(next.root)),next.root,live);
            else accepted=finishComposite(journal,ledger,scope,census,compound,next,ids,recovery,journalKey,writer,
                (BundleCompositeV2.Store)remote,live,fault);
            Record committed=new Record(PUBLISHED,previous,census.fingerprint,new byte[0],new byte[0],next.root,accepted);
            mark(journal,scope,journalKey,committed,live,fault,Phase.PUBLISHED);
            return committed;
        }
    }

    private static void confirmParents(Admission scope,BundleCompositeV2.Pin previous,BundleCompositeV2.Store remote,
                                       byte[] recovery,BooleanSupplier live)throws IOException{
        if(previous.archive.sequence>0)
            BundleCompositeV2.openFixture(scope,previous,remote,recovery,live).verifyEveryPage(recovery,live);
        if(!scope.legacy.isEmpty()){
            // This exact old V1 witness was already admitted by the old reader and
            // named in owner policy. Never list or write the old namespace here.
            guard(live);byte[] legacy=remote.get(scope.legacy,CloudIndex.ROOT_MAX);guard(live);
            need(legacy!=null&&legacy.length>0&&legacy.length<=CloudIndex.ROOT_MAX&&scope.legacy.endsWith(hex(hash(legacy))));
        }
    }

    private static Overlay finishComposite(Path journal,CloudLedger ledger,Admission scope,Census census,
                                           BundleCompositeV2.Pin previous,Record record,Set<String> ids,byte[] recovery,byte[] journalKey,
                                           PrivateKey writer,BundleCompositeV2.Store remote,BooleanSupplier live,Fault fault)throws IOException{
        int sequence=previous.archive.sequence+1;
        String content=hex(hash(record.root)),head=scope.prefix+"head/"+content;
        if(record.overlay.parts.isEmpty()){
            // Validate the detached prepared head against the actual signed codec.
            // Every referenced table is still read from the admitted backend.
            BundleDirectoryV2.Draft draft=BundleDirectoryV2.stageFixture(scope.roster,scope.author.device,sequence,content,ids,
                preparedRead(remote,head,record.root,Collections.emptyMap()),writer,recovery,live);
            record=record.with(new Overlay(previous.commit,draft.parts,new byte[0]));
            mark(journal,scope,journalKey,record,live,fault,Phase.DIRECTORY_PENDING);
        }
        BundleDirectoryV2.Pin directory=validateDirectoryPlan(scope,previous,sequence,content,head,record,remote,recovery,live);
        if(record.overlay.commit.length==0){
            for(BundleDirectoryV2.Part part:record.overlay.parts)admit(scope,ledger,remote,part.key,part.body,live);
            admit(scope,ledger,remote,head,record.root,live);
            // Only here can a composite be signed. All children and the exact
            // parent have been independently read with a still-valid lease.
            guard(live);byte[] commit=BundleCompositeV2.seal(scope,previous,directory,census.fingerprint,writer);
            BundleCompositeV2.inspect(scope,new BundleCompositeV2.Pin(sequence,content,hex(hash(commit))),
                commit,previous,directory.dirDigest,census.fingerprint);
            record=record.with(new Overlay(previous.commit,record.overlay.parts,commit));
            mark(journal,scope,journalKey,record,live,fault,Phase.COMMIT_PENDING);
        }else{
            // After the commit is prepared, no missing child is recreated.
            // This also confirms exact positive readback after an unknown PUT.
            for(BundleDirectoryV2.Part part:record.overlay.parts)exact(remote,part.key,part.body,live);
            exact(remote,head,record.root,live);
        }
        byte[] commit=record.overlay.commit;
        String digest=hex(hash(commit));
        BundleCompositeV2.inspect(scope,new BundleCompositeV2.Pin(sequence,content,digest),commit,
            previous,directory.dirDigest,census.fingerprint);
        admit(scope,ledger,remote,BundleCompositeV2.key(scope,digest),commit,live);
        return new Overlay(previous.commit,Collections.emptyList(),commit);
    }

    private static BundleDirectoryV2.Pin validateDirectoryPlan(Admission scope,BundleCompositeV2.Pin previous,int sequence,String content,
                                                               String head,Record record,BundleCompositeV2.Store remote,byte[] recovery,
                                                               BooleanSupplier live)throws IOException{
        int count=record.overlay.parts.size();need(count>=2&&count<=BundleCompositeV2.PARTS);
        Map<String,byte[]> prepared=new HashMap<>();
        for(int i=0;i<count;i++){
            BundleDirectoryV2.Part part=record.overlay.parts.get(i);
            need(BundleCompositeV2.part(scope,part.key,i==count-1?"root":"page")&&prepared.put(part.key,part.body)==null);
        }
        BundleDirectoryV2.Part root=record.overlay.parts.get(count-1);
        BundleDirectoryV2.Pin directory=new BundleDirectoryV2.Pin(sequence,content,hex(hash(root.body)));
        BundleReadV2.ReadStore local=preparedRead(remote,head,record.root,prepared);
        BundleDirectoryV2.View view=BundleDirectoryV2.openFixture(scope.roster,scope.author.device,directory,local,recovery,live);
        view.requireArchiveLinks(previous.archive.sequence==0?"":scope.prefix+"head/"+previous.archive.hash,scope.legacy);
        view.verifyEveryPage(local,recovery,live);
        need(prepared.isEmpty()); // Every staged directory object was proven and actually referenced exactly once.
        return directory;
    }

    private static BundleReadV2.ReadStore preparedRead(Store remote,String head,byte[] headBytes,Map<String,byte[]> local){
        return new BundleReadV2.ReadStore(){
            public byte[] get(String exact,int max)throws IOException{
                byte[] staged=exact.equals(head)?headBytes:local.get(exact);
                if(staged!=null&&!exact.equals(head))local.remove(exact);
                if(staged==null){
                    // Once in a local directory plan, do not replace a missing
                    // candidate page with unjournaled remote data.
                    if(exact.startsWith("proto-v2-directory/"))throw new IOException("Missing prepared directory object");
                    return remote.get(exact,max);
                }
                need(staged.length<=max);return staged.clone();
            }
            public byte[] exactRange(String exact,long offset,int count,long total)throws IOException{
                throw new IOException("Prepared directory has no payload route");
            }
            public void close(){}
        };
    }

    private static void confirmHead(Admission scope,Census census,Pin previous,String base,byte[] root,List<String> tables,
                                    int visible,BooleanSupplier live)throws IOException{
        BundleReadV2.validatePreparedHead(scope.roster,scope.author.device,previous.sequence+1,root,base,scope.legacy,
            census.frozen,census.rows.size(),tables,visible,live);
    }

    private static BundleReadV2.StagedTableProof localBatch(Admission scope,Census census,byte[] recovery,byte[] pack,byte[] table,
                                                            BooleanSupplier live)throws IOException{
        BundleReadV2.StagedTableProof checked=BundleReadV2.verifyStagedFixture(scope.roster,scope.author.device,pack,table,recovery,live);
        need(checked.frozen.equals(census.frozen));
        for(BundleReadV2.StagedFrame frame:checked.frames){
            Original proved=census.rows.get(frame.id);
            need(proved!=null&&proved.length==frame.size&&frame.digestMatches(proved.digest));
        }
        guard(live);return checked;
    }
    private static BooleanSupplier lease(Admission scope,Census census,BooleanSupplier current)throws IOException{
        need(scope!=null&&census!=null&&census.permit.equals(scope.scopeId)&&current!=null);
        return ()->current.getAsBoolean()&&System.currentTimeMillis()<scope.expires;
    }
    private static void admit(Admission scope,CloudLedger ledger,Store store,String key,byte[] exact,BooleanSupplier live)throws IOException{
        guard(live);
        // Stable physical backend then fully scoped object. The V1 alias is
        // only a reservation key. Reserve even for already-present candidate
        // bytes, so adopting objects cannot circumvent the local ledger cap.
        String alias="space-v1/"+scope.roster.vault+"/blob/"+hex(hash(text(PROOF+"reserve/"+scope.provider+"/"+key)));
        ledger.reserve(alias,exact.length);
        guard(live);
        ImmutablePut.admit(key,exact,store::get,(object,body)->{
            guard(live);store.putIfAbsent(object,body);
        },live);
    }

    private static void exact(Store store,String key,byte[] expected,BooleanSupplier live)throws IOException{
        guard(live);byte[] reply=store.get(key,expected.length);guard(live);
        need(reply!=null&&MessageDigest.isEqual(expected,reply));
    }
    private static void mark(Path path,Admission scope,byte[] journalKey,Record record,BooleanSupplier live,Fault fault,Phase phase)throws IOException{
        fault=(fault==null?NONE:fault);
        fault.at(phase,false);guard(live);
        byte[] raw=wire(out->{
            out.writeInt(record.overlay==null?MAGIC:COMPOSITE_MAGIC);out.writeUTF(scope.scopeId);out.writeByte(record.phase);
            out.writeInt(record.base.sequence);out.writeUTF(record.base.hash);out.writeUTF(record.census);
            blob(out,record.packet);blob(out,record.table);blob(out,record.root);
            if(record.overlay!=null){
                out.writeUTF(record.overlay.base);out.writeShort(record.overlay.parts.size());
                for(BundleDirectoryV2.Part part:record.overlay.parts){out.writeUTF(part.key);blob(out,part.body);}
                blob(out,record.overlay.commit);
            }
        });
        byte[] auth=mac(scope,journalKey,raw);
        Path parent=path.toAbsolutePath().getParent();
        Path tmp=Files.createTempFile(parent,"prototype-batch-", ".tmp");
        try{
            try(FileOutputStream file=new FileOutputStream(tmp.toFile())){
                file.write(raw);file.write(auth);file.getFD().sync();
            }
            guard(live);Files.move(tmp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            try(FileChannel directory=FileChannel.open(parent,StandardOpenOption.READ)){directory.force(true);}
        }finally{Files.deleteIfExists(tmp);}
        fault.at(phase,true);guard(live);
    }
    private static void stabilize(Path path)throws IOException{
        try(FileChannel record=FileChannel.open(path,StandardOpenOption.WRITE)){record.force(true);}
        try(FileChannel parent=FileChannel.open(path.toAbsolutePath().getParent(),StandardOpenOption.READ)){parent.force(true);}
    }
    private static Record load(Path path,Admission scope,byte[] journalKey)throws IOException{
        need(Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS));
        try(FileChannel opened=FileChannel.open(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);
            DataInputStream file=new DataInputStream(java.nio.channels.Channels.newInputStream(opened))){
            // An atomic replacement may occur during a reader's unlocked load.
            // Size and bytes must always refer to the same opened inode.
            long length=opened.size();need(length>32&&length<=WHOLE_BUFFER);
            byte[] raw=bytes(file,(int)length-32),auth=bytes(file,32);
            need(file.read()==-1&&MessageDigest.isEqual(mac(scope,journalKey,raw),auth));
            try(DataInputStream in=input(raw)){
                int format=in.readInt();
                need((format==COMPOSITE_MAGIC||format==MAGIC&&length<=BUFFER)&&in.readUTF().equals(scope.scopeId));
                int phase=in.readUnsignedByte();
                Pin base=new Pin(in.readInt(),in.readUTF());
                String census=in.readUTF();
                byte[] pack=blob(in,GROUP),table=blob(in,DOC),root=blob(in,DOC);
                need((phase==STAGED||phase==PENDING||phase==PUBLISHED)&&digest(census)&&base.sequence<128&&
                    ((phase==PUBLISHED)?pack.length==0&&table.length==0:pack.length>0&&table.length>0)&&
                    ((phase==STAGED)?root.length==0:root.length>0));
                if(root.length>0)verify(root,scope.author.signingKey,DOC);
                Overlay overlay=null;
                if(format==COMPOSITE_MAGIC){
                    String previous=in.readUTF();int count=in.readUnsignedShort();
                    need((base.sequence==0?previous.isEmpty():digest(previous))&&count<=BundleCompositeV2.PARTS);
                    List<BundleDirectoryV2.Part> parts=new ArrayList<>(count);
                    for(int i=0;i<count;i++)parts.add(new BundleDirectoryV2.Part(in.readUTF(),blob(in,BundleCompositeV2.PART_CAP)));
                    byte[] commit=blob(in,BundleCompositeV2.CAP);
                    need(phase==STAGED?count==0&&commit.length==0:phase==PUBLISHED?
                        count==0&&commit.length>0:commit.length==0||count>=2);
                    overlay=new Overlay(previous,parts,commit);
                }
                need(in.read()==-1);return new Record(phase,base,census,pack,table,root,overlay);
            }
        }
    }
    private static byte[] mac(Admission scope,byte[] journalKey,byte[] raw)throws IOException{
        need(journalKey!=null&&journalKey.length==32);
        try{
            Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(journalKey,"HmacSHA256"));
            mac.update(text(PROOF+"durable/"+scope.scopeId));return mac.doFinal(raw);
        }catch(GeneralSecurityException denied){throw new IOException("Invalid durable bundle key");}
    }
    static byte[] signFixture(byte[] raw,PrivateKey author)throws IOException{
        try{
            Signature sig=Signature.getInstance("SHA256withECDSA");
            sig.initSign(author);sig.update(raw);byte[] proof=sig.sign();
            return wire(out->{out.writeShort(proof.length);out.write(proof);out.write(raw);});
        }catch(GeneralSecurityException denied){throw new IOException("Invalid bundle signing key");}
    }
    private static byte[] verify(byte[] signed,PublicKey author,int max)throws IOException{
        need(signed!=null&&signed.length<=max);
        try(DataInputStream in=input(signed)){
            int length=in.readUnsignedShort();need(length>=8&&length<=128&&length<in.available());
            byte[] sig=bytes(in,length),raw=bytes(in,in.available());
            Signature verifier=Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(author);verifier.update(raw);need(verifier.verify(sig));return raw;
        }catch(GeneralSecurityException denied){throw new IOException("Invalid bundle signer");}
    }
    static byte[] wire(Wire f)throws IOException{
        ByteArrayOutputStream buf=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(buf)){f.write(out);}
        return buf.toByteArray();
    }
    private static byte[] boundedClone(byte[] a,int max)throws IOException{
        need(a!=null&&a.length>0&&a.length<=max);return a.clone();
    }
    private static byte[] blob(DataInputStream in,int max)throws IOException{
        int len=in.readInt();need(len>=0&&len<=max&&len<=in.available());return bytes(in,len);
    }
    private static void blob(DataOutputStream out,byte[] bytes)throws IOException{out.writeInt(bytes.length);out.write(bytes);}
    private static byte[] bytes(DataInputStream in,int len)throws IOException{byte[] a=new byte[len];in.readFully(a);return a;}
    private static DataInputStream input(byte[] raw){return new DataInputStream(new ByteArrayInputStream(raw));}
    private static boolean digest(String s){return s!=null&&s.matches("[0-9a-f]{64}");}
    private static void need(boolean ok)throws IOException{if(!ok)throw new IOException("Bundle write not admitted");}
}
