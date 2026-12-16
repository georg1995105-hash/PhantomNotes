package pro.veor.notes.cloudlab;

import java.io.*;
import java.math.BigInteger;
import java.security.*;
import java.util.*;
import pro.veor.notes.BucketCost;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Positive admission requires a dedicated signed provider scope. Owner consent,
 * a known bucket name, a successful GET, or a checkbox cannot create authority. */
public final class CloudAdmission {
    private static final int MAGIC=0x42434131, MANAGED=0x42434132, MAX=4096, FILE_LIMIT=50_000;
    private static final long MAX_SCOPE_MS=30L*24*60*60*1000, MAX_QUOTE_MS=30*60*1000L;
    public static final int READ_ONLY=1, PROTECTED_WRITER=2;
    private CloudAdmission(){}
    public static final class Scope {
        public final String bucket,vault,access,roster;
        public final int role;
        final boolean hf;
        final String namespace;
        public Scope(String bucket,String vault,String keyId,String roster,int role){
            this("",bucket,vault,keyId,roster,role);
        }
        public Scope(String namespace,String bucket,String vault,String keyId,String roster,int role){
            this(namespace,bucket,vault,keyId,roster,role,false);
        }
        private Scope(String namespace,String bucket,String vault,String keyId,String roster,int role,boolean committed){
            if(!bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")||bucket.contains("..")
                ||!vault.matches("[0-9a-f]{32}")||!keyId.matches("[a-zA-Z0-9_-]{8,128}")
                ||!roster.matches("[0-9a-f]{64}")||role!=READ_ONLY&&role!=PROTECTED_WRITER)
                throw new IllegalArgumentException("Invalid provider scope");
            hf=!namespace.isEmpty()&&(committed||keyId.startsWith("HFAK"));
            this.namespace=namespace;
            this.bucket=bucket;this.vault=vault;this.roster=roster;this.role=role;
            // Do not store or expose a raw access ID in signed policy/metrics.
            String domain=namespace.isEmpty()?"notes-bucket/credential-scope/v1/":
                    "notes-hf/credential-scope/v1/"+HfScope.origin(namespace);
            this.access=committed?keyId:hex(hash(text(domain+keyId)));
        }
        byte[] encode()throws IOException {
            try(ByteArrayOutputStream data=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(data)){
                out.writeUTF(bucket);out.writeUTF(vault);out.writeUTF(access);out.writeUTF(roster);out.writeInt(role);
                out.flush();return data.toByteArray();
            }
        }
    }
    public static final class Proof {
        public final long issuedAt,generationExpires,quoteExpires,billableRetained;
        public final boolean protectedWriter,providerManaged;
        public final String identity;
        final Scope scope;
        final String issuerIdentity;
        private Proof(long issued,long expires,long quoteExpires,long retained,boolean writer,String id,boolean managed,Scope scope,
                      PublicKey issuer){
            providerManaged=managed;this.scope=scope;issuerIdentity=CloudGrant.fingerprint(issuer);
            issuedAt=issued;generationExpires=expires;this.quoteExpires=quoteExpires;billableRetained=retained;protectedWriter=writer;identity=id;
        }
    }
    /** Local user consent to one exact authenticated scope and billed cap.
     * Elapsed quote time cannot mint or change this receipt. Its timestamp is
     * checked against the signed quote window, and the separately signed
     * credential/roster still has to be current for every upload. */
    public static final class Approval {
        private final String proof;
        private final long accepted,limit,allocation;
        public Approval(String proof,long accepted,long limit,long allocation){
            this.proof=proof;this.accepted=accepted;this.limit=limit;this.allocation=allocation;
        }
        public boolean permits(Proof live,long currentLimit,long signedAllocation,long now){
            return live!=null&&live.protectedWriter&&live.billableRetained>=0&&live.identity.equals(proof)&&
                accepted>=live.issuedAt&&accepted<=now&&freshQuote(live.quoteExpires,accepted)&&
                now<live.generationExpires&&limit>0&&limit==currentLimit&&
                allocation>0&&allocation==signedAllocation&&limit<=allocation;
        }
    }
    public static boolean freshQuote(long until,long now){return now>=0&&now<until;}
    public static final class Plan {
        public final boolean ready;
        public final long originalBytes,retainedBillable,additionalCeiling,allocation,checkedUntil,deviceReserved,deviceMinimum;
        public final String proof;
        private Plan(boolean ready,long original,long retained,long ceiling,long allocation,long until,String proof,long deviceReserved){
            this.ready=ready;originalBytes=original;retainedBillable=retained;additionalCeiling=ceiling;
            this.allocation=allocation;checkedUntil=until;this.proof=proof;this.deviceReserved=deviceReserved;
            deviceMinimum=deviceReserved<0||ceiling<0||deviceReserved>Long.MAX_VALUE-ceiling?-1:deviceReserved+ceiling;
        }
    }
    /** Creating an attestation requires the separate deployment authority. The app
     * only gets a pin after isolated role, overwrite and inventory tests pass.
     * Format never carries a private credential, plaintext name or local path. */
    public static byte[] signed(Scope scope,long issued,long validTo,long inventoryAt,long retained,
                                boolean exactInventory,boolean protectedStorage,PrivateKey authority)throws IOException {
        return sign(scope,issued,validTo,inventoryAt,retained,exactInventory,protectedStorage,authority,false);
    }
    /** V2 binds initial evidence and a policy of live authorization by HF.
     * Zero means no fixed credential deadline was issued, not that HF has
     * promised storage or a working credential forever. */
    public static byte[] signedManaged(Scope scope,long issued,long deadline,long inventoryAt,long retained,
                                      boolean protectedStorage,PrivateKey authority)throws IOException {
        test(scope.hf&&(deadline==0||deadline>issued&&deadline<Long.MAX_VALUE)&&
             inventoryAt>=0&&inventoryAt<=issued&&issued-inventoryAt<MAX_QUOTE_MS&&retained>=0&&
             protectedStorage==(scope.role==PROTECTED_WRITER),"Invalid managed provider grant");
        return sign(scope,issued,deadline,inventoryAt,retained,true,protectedStorage,authority,true);
    }
    private static byte[] sign(Scope scope,long issued,long validTo,long inventoryAt,long retained,
                                boolean exactInventory,boolean protectedStorage,PrivateKey authority,boolean managed)throws IOException {
        try(ByteArrayOutputStream body=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(body)){
            byte[] domain=scope.encode();
            out.writeInt(managed?MANAGED:MAGIC);out.writeInt(domain.length);out.write(domain);
            out.writeLong(issued);out.writeLong(validTo);out.writeLong(inventoryAt);out.writeLong(retained);
            out.writeBoolean(exactInventory);out.writeBoolean(protectedStorage);out.flush();
            byte[] message=body.toByteArray();Signature sig=Signature.getInstance("SHA256withECDSA");
            sig.initSign(authority);sig.update(message);byte[] proof=sig.sign();body.reset();
            out.writeShort(proof.length);out.write(proof);out.write(message);out.flush();return body.toByteArray();
        }catch(GeneralSecurityException denied){throw new IOException("Cannot sign provider proof",denied);}
    }
    public static Proof verify(byte[] packet,Scope scope,PublicKey issuer,long now)throws IOException {
        return verifiedBody(signedBody(packet,issuer),scope,issuer,now);
    }
    private static byte[] signedBody(byte[] packet,PublicKey issuer)throws IOException {
        test(issuer!=null&&packet!=null&&packet.length<=MAX,"Provider proof unavailable");
        try(DataInputStream outer=new DataInputStream(new ByteArrayInputStream(packet))){
            int n=outer.readUnsignedShort();
            test(n>=8&&n<outer.available()&&n<=128,"Provider proof malformed");
            byte[] proof=new byte[n];outer.readFully(proof);byte[] raw=new byte[outer.available()];outer.readFully(raw);
            Signature sig=Signature.getInstance("SHA256withECDSA");sig.initVerify(issuer);sig.update(raw);
            test(sig.verify(proof),"Provider proof signer mismatch");
            return raw;
        }catch(GeneralSecurityException denied){throw new IOException("Provider proof invalid",denied);}
    }
    /** Issuer recovery only: the exact signed proof commitment is taken from
     * the authenticated original; no caller supplies a credential ID or hash.
     * The old wire binds namespace inside that commitment, so the issuer must
     * independently pin the deployed namespace and the enrolled device must
     * authenticate its request under that same namespace. Never use as local
     * transport admission; that continues to rebind the actual credential. */
    static Proof recoverManaged(byte[] packet,String namespace,CloudGrant.Verified grant,
                                PublicKey issuer,String proofIdentity,long now)throws IOException {
        test(grant!=null&&grant.providerManaged&&proofIdentity!=null&&proofIdentity.matches("[0-9a-f]{64}")
            &&namespace!=null&&!namespace.isEmpty(),"Invalid recovery scope");
        byte[] raw=signedBody(packet,issuer);
        test(hex(hash(raw)).equals(proofIdentity),"Different installed provider proof");
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            test(in.readInt()==MANAGED,"No managed provider proof");
            int length=in.readInt();test(length>0&&length<=1024&&length<in.available(),"Invalid installed scope");
            byte[] domain=new byte[length];in.readFully(domain);
            try(DataInputStream scope=new DataInputStream(new ByteArrayInputStream(domain))){
                String bucket=scope.readUTF(),vault=scope.readUTF(),access=scope.readUTF(),roster=scope.readUTF();
                int role=scope.readInt();
                test(bucket.equals(grant.bucket)&&vault.equals(grant.roster.vault)&&roster.equals(grant.roster.fingerprint)
                    &&access.matches("[0-9a-f]{64}")&&scope.read()==-1
                    &&role==(grant.roster.members.get(grant.member).reservedBytes>0?PROTECTED_WRITER:READ_ONLY),
                    "Different installed scope");
                Proof recovered=verifiedBody(raw,new Scope(namespace,bucket,vault,access,roster,role,true),issuer,now);
                checkPolicy(grant,recovered);return recovered;
            }
        }catch(IllegalArgumentException denied){throw new IOException("Invalid recovery scope");}
    }
    private static Proof verifiedBody(byte[] raw,Scope scope,PublicKey issuer,long now)throws IOException {
        try{
            try(DataInputStream body=new DataInputStream(new ByteArrayInputStream(raw))){
                int version=body.readInt();boolean managed=version==MANAGED;
                test(managed||version==MAGIC,"Unknown provider proof");
                byte[] expected=scope.encode();
                int wire=body.readInt();
                test(wire==expected.length&&wire<=1024,"Unexpected provider scope");
                byte[] bound=new byte[wire];body.readFully(bound);
                test(MessageDigest.isEqual(bound,expected),"Wrong provider grant");
                long issued=body.readLong(),expires=body.readLong(),inventory=body.readLong(),retained=body.readLong();
                final boolean exact=body.readBoolean(),protectedStorage=body.readBoolean();
                test(body.read()==-1&&now>=0&&issued>=0&&issued<=now,"Invalid provider proof time");
                test(!exact||inventory>=0&&inventory<=issued&&retained>=0,"Invalid storage measurement");
                if(managed){
                    test(scope.hf&&exact&&issued-inventory<MAX_QUOTE_MS&&protectedStorage==(scope.role==PROTECTED_WRITER)
                            &&(expires==0||expires>now&&expires<Long.MAX_VALUE),"Invalid or expired managed grant");
                    if(expires==0)expires=Long.MAX_VALUE;
                }else test(expires>now&&expires-issued<=MAX_SCOPE_MS,"Provider proof expired");
                long until=exact?Math.min(expires,Math.addExact(inventory,MAX_QUOTE_MS)):-1;
                return new Proof(issued,expires,until,exact?retained:-1,
                                 protectedStorage&&scope.role==PROTECTED_WRITER,hex(hash(raw)),managed,scope,issuer);
            }
        }catch(ArithmeticException invalid){throw new IOException("Provider proof invalid",invalid);}
    }
    /** The deployment authority cannot assume that previously retained
     * objects will be charged against either of two fresh local ledgers.
     * Reserve those bytes separately at issue, never on every sync. */
    public static void checkCapacity(CloudRoster.Verified roster,long retained)throws IOException{
        test(retained>=0&&retained<=roster.limit&&roster.limit<=80L*1024*1024*1024,"Invalid retained quantity");
        long room=roster.limit-retained;
        for(CloudRoster.Member member:roster.members.values()){
            test(member.reservedBytes<=room,"Retained objects and new allocations exceed budget");
            room-=member.reservedBytes;
        }
    }
    public static void checkPolicy(CloudGrant.Verified group,Proof proof)throws IOException{
        test(group.providerManaged==proof.providerManaged,"Inconsistent grant policy");
        if(proof.providerManaged)checkCapacity(group.roster,proof.billableRetained);
    }
    /** Re-enrolling a previously full writer must not reserve its whole
     * historical archive twice. Nothing here declares local bytes unchanged.
     * With fresh signed evidence and our own authenticated prior snapshot,
     * allow reconciliation only inside the remaining non-overlapping share.
     * CloudBatch verifies SHA-256 before reusing a descriptor; CloudLedger
     * fsyncs each new immutable key before PUT. Changed bytes can exhaust the
     * remaining cap and stop the batch, never enlarge it. */
    public static Plan estimateEnrolled(Proof proof,boolean complete,List<Long> sizes,int verifiedRows,
                                      long ourSignedBytes,long share,long reserved,long account,long now)throws IOException {
        Plan full=estimate(proof,complete,sizes,verifiedRows,share,reserved,account,now);
        if(full.ready||!complete||!proof.protectedWriter||full.retainedBillable<=0||verifiedRows<=0||
            ourSignedBytes<=0||reserved<=0||reserved>=share||share>account||
            full.additionalCeiling<=0||full.additionalCeiling>share||full.originalBytes<0)return full;
        long room=share-reserved;
        if(full.additionalCeiling<=room||full.additionalCeiling-room>Math.min(reserved,ourSignedBytes)||
            !BucketCost.canAdd(BigInteger.valueOf(full.retainedBillable),BigInteger.valueOf(room),
                               BigInteger.valueOf(account)))return full;
        return new Plan(true,full.originalBytes,full.retainedBillable,room,share,proof.quoteExpires,proof.identity,reserved);
    }

    public static Plan estimate(Proof proof,boolean complete,List<Long> sizes,int previouslyVerifiedRows,
                                long deviceShare,long allBudget,long now)throws IOException {
        return estimate(proof,complete,sizes,previouslyVerifiedRows,deviceShare,0,allBudget,now);
    }
    public static Plan estimate(Proof proof,boolean complete,List<Long> sizes,int previouslyVerifiedRows,
                                long deviceShare,long deviceReserved,long allBudget,long now)throws IOException {
        test(proof!=null&&sizes!=null&&sizes.size()<=FILE_LIMIT&&
             previouslyVerifiedRows>=0&&previouslyVerifiedRows<=FILE_LIMIT&&now>=0,"Invalid archive estimate");
        if(!complete)return new Plan(false,-1,proof.billableRetained,-1,Math.max(0,deviceShare),proof.quoteExpires,proof.identity,deviceReserved);
        boolean supported=true;
        long local=0,ceiling=BucketCost.objectBillableBytes(64L*1024); // One source starts at one sealed root.
        for(long size:sizes){
            test(size>=0,"Unknown original length");
            try{local=Math.addExact(local,size);}catch(ArithmeticException overflow){return new Plan(false,-1,proof.billableRetained,-1,
                Math.max(0,deviceShare),proof.quoteExpires,proof.identity,deviceReserved);}
            if(size>FILE_MAX){supported=false;continue;}
            long n=(size+BLOCK-1)/BLOCK,m=(n+PER_PACK-1)/PER_PACK;
            long full=size/(PER_PACK*(long)BLOCK),remain=size%(PER_PACK*(long)BLOCK);
            ceiling=Math.addExact(ceiling,Math.multiplyExact(full,BucketCost.objectBillableBytes(OBJECT_MAX)));
            if(remain>0)ceiling=Math.addExact(ceiling,BucketCost.objectBillableBytes(remain+TAG*((remain+BLOCK-1)/BLOCK)));
            // Descriptor header + 2 hashes/block + 1/pack. Envelope is bounded by the meta codec.
            ceiling=Math.addExact(ceiling,BucketCost.objectBillableBytes(92+32*(2*n+m)));
        }
        // Worst case, a newly signed snapshot republishes the metadata of
        // earlier archive rows not in today's census. One billed floor per
        // row upper-bounds measured schema fields + bounded page overhead.
        ceiling=Math.addExact(ceiling,Math.multiplyExact(64L*1024,sizes.size()+(long)previouslyVerifiedRows));
        final boolean quoted=proof.billableRetained>=0&&freshQuote(proof.quoteExpires,now)&&now<proof.generationExpires;
        boolean can=supported&&proof.protectedWriter&&quoted&&deviceShare>=ceiling&&
            deviceReserved>=0&&deviceReserved<=deviceShare-ceiling&&allBudget>=deviceShare&&
            BucketCost.canAdd(BigInteger.valueOf(proof.billableRetained),BigInteger.valueOf(ceiling),BigInteger.valueOf(allBudget));
        return new Plan(can,local,quoted?proof.billableRetained:-1,supported?ceiling:-1,Math.max(0,deviceShare),
                        proof.quoteExpires,proof.identity,deviceReserved);
    }
}
