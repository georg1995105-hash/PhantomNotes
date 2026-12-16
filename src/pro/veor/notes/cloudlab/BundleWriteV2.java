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
    private static final int BUFFER=GROUP+2*DOC+4096, MAGIC=0x4e573232;
    private BundleWriteV2(){}
    interface Store extends BundleReadV2.ReadStore {
        String fixtureIdentity();
        void putIfAbsent(String key,byte[] encrypted)throws IOException;
    }
    enum Phase { STAGE, ROOT_PENDING, PUBLISHED }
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
    private static final class Record {
        final int phase;
        final Pin base;
        final String census;
        final byte[] packet,table,root;
        Record(int phase,Pin base,String census,byte[] packet,byte[] table,byte[] root){
            this.phase=phase;this.base=base;this.census=census;this.packet=packet;this.table=table;this.root=root;
        }
        Pin published()throws IOException{need(phase==PUBLISHED);return new Pin(base.sequence+1,hex(hash(root)));}
    }

    /** prepareFresh is only for a knowingly new isolated synthetic namespace.
     * Never infer new state from a missing file during retry/recovery. */
    static void stageFixture(Path journal,Path v1Ledger,Admission scope,Census census,Pin previous,boolean prepareFresh,
                             byte[] recovery,byte[] journalKey,byte[] packet,byte[] table,BooleanSupplier authorized,Fault fault)throws IOException{
        BooleanSupplier live=lease(scope,census,authorized);
        guard(live);need(previous!=null&&previous.sequence<128);
        try(CloudLedger exclusive=new CloudLedger(v1Ledger.toFile(),scope.author.reservedBytes,false)){
            guard(live);
            if(prepareFresh)need(previous.sequence==0&&Files.notExists(journal,LinkOption.NOFOLLOW_LINKS));
            else need(load(journal,scope,journalKey).published().same(previous));
            byte[] pack=boundedClone(packet,GROUP),toc=boundedClone(table,DOC);
            localBatch(scope,census,recovery,pack,toc,live);
            mark(journal,scope,journalKey,new Record(STAGED,previous,census.fingerprint,pack,toc,new byte[0]),live,fault,Phase.STAGE);
        }
    }

    /** Resume exactly a known batch. Never regenerate a prepared root or allow a
     * second batch until the pending root has been independently read and acknowledged. */
    static Pin finishFixture(Path journal,Path v1Ledger,Admission scope,Census census,Pin previous,
                             byte[] recovery,byte[] journalKey,PrivateKey writer,Store remote,BooleanSupplier authorized,Fault fault)throws IOException{
        BooleanSupplier live=lease(scope,census,authorized);
        guard(live);need(previous!=null&&previous.sequence<128&&remote!=null&&scope.provider.equals(remote.fixtureIdentity()));
        try(CloudLedger ledger=new CloudLedger(v1Ledger.toFile(),scope.author.reservedBytes,false)){
            Record next=load(journal,scope,journalKey);
            need(next.base.same(previous)&&next.census.equals(census.fingerprint));
            String base=previous.sequence==0?"":scope.prefix+"head/"+previous.hash;
            if(next.phase==PUBLISHED){
                confirmHead(scope,census,previous,base,next.root,null,0,live);
                stabilize(journal);guard(live);return next.published();
            }
            guard(live);
            verify(signFixture(text(PROOF+"active-writer/"+scope.scopeId),writer),scope.author.signingKey,DOC);
            BundleReadV2.StagedTableProof batch=localBatch(scope,census,recovery,next.packet,next.table,live);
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
                next=new Record(PENDING,previous,census.fingerprint,next.packet,next.table,root);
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
            admit(scope,ledger,remote,scope.prefix+"head/"+hex(hash(next.root)),next.root,live);
            Record committed=new Record(PUBLISHED,previous,census.fingerprint,new byte[0],new byte[0],next.root);
            mark(journal,scope,journalKey,committed,live,fault,Phase.PUBLISHED);
            return committed.published();
        }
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
            out.writeInt(MAGIC);out.writeUTF(scope.scopeId);out.writeByte(record.phase);
            out.writeInt(record.base.sequence);out.writeUTF(record.base.hash);out.writeUTF(record.census);
            blob(out,record.packet);blob(out,record.table);blob(out,record.root);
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
        try(DataInputStream file=new DataInputStream(Files.newInputStream(path))){
            long length=Files.size(path);need(length>32&&length<=BUFFER);
            byte[] raw=bytes(file,(int)length-32),auth=bytes(file,32);
            need(file.read()==-1&&MessageDigest.isEqual(mac(scope,journalKey,raw),auth));
            try(DataInputStream in=input(raw)){
                need(in.readInt()==MAGIC&&in.readUTF().equals(scope.scopeId));
                int phase=in.readUnsignedByte();
                Pin base=new Pin(in.readInt(),in.readUTF());
                String census=in.readUTF();
                byte[] pack=blob(in,GROUP),table=blob(in,DOC),root=blob(in,DOC);
                need((phase==STAGED||phase==PENDING||phase==PUBLISHED)&&digest(census)&&base.sequence<128&&in.read()==-1&&
                    ((phase==PUBLISHED)?pack.length==0&&table.length==0:pack.length>0&&table.length>0)&&
                    ((phase==STAGED)?root.length==0:root.length>0));
                if(root.length>0)verify(root,scope.author.signingKey,DOC);
                return new Record(phase,base,census,pack,table,root);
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
