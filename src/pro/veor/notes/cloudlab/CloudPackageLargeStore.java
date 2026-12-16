package pro.veor.notes.cloudlab;

import java.io.IOException;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import static pro.veor.notes.cloudlab.CloudPackages.require;
import static pro.veor.notes.cloudlab.CloudPackages.Format.SEGMENTED;
import static pro.veor.notes.cloudlab.CloudPackages.Kind.*;
import static pro.veor.notes.cloudlab.PackedFiles.hash;
import static pro.veor.notes.cloudlab.PackedFiles.hex;
import static pro.veor.notes.cloudlab.PackedFiles.text;

/** Streaming large files reuse the proven bounded packed codec, but never
 * its V1 bucket namespace, V1 data key, or a separately published V1 head.
 * The detached encrypted index is only an authenticated mixed-head child. */
final class CloudPackageLargeStore implements PackedFiles.Store,CloudIndex.Store,ImmutablePut.Reservation {
    final PackedFiles packs;
    private final CloudIndex index;
    private final CloudPackages.Permit permit;
    private final CloudPackageTransport client;
    private final CloudLedger ledger;
    private final PublicKey signingKey;
    private final String block,meta;

    CloudPackageLargeStore(CloudPackages.Permit permit,CloudGrant.Verified grant,CloudPackageTransport client,
                           byte[] recovery)throws IOException{
        this(permit,grant,client,recovery,null);
    }
    CloudPackageLargeStore(CloudPackages.Permit permit,CloudGrant.Verified grant,CloudPackageTransport client,
                           byte[] recovery,CloudLedger ledger)throws IOException{
        require(permit!=null&&permit.mixedAllowed()&&grant!=null&&grant.providerManaged&&client!=null&&
            recovery!=null&&recovery.length==32&&permit.provider.vault.equals(grant.roster.vault)&&
            permit.provider.bucket.equals(grant.bucket)&&permit.provider.roster.equals(grant.roster.fingerprint)&&
            permit.epoch==grant.roster.epoch&&grant.roster.members.containsKey(permit.author)&&
            (ledger==null||permit.canWrite()&&permit.author.equals(grant.member)));
        this.permit=permit;this.client=client;this.ledger=ledger;
        signingKey=grant.roster.members.get(permit.author).signingKey;
        String vault=grant.roster.vault;
        block="space-v1/"+vault+"/pack/";meta="space-v1/"+vault+"/meta/";
        String domain="notes/hf/shared-package-archive/v3/direct/"+HfScope.origin(permit.provider.namespace)+
            grant.bucket+"/"+vault+"/"+CloudGrant.fingerprint(grant.owner)+"/"+grant.roster.fingerprint+"/"+
            permit.author+"/e"+permit.epoch;
        byte[] key=null;
        try{
            Mac hmac=Mac.getInstance("HmacSHA256");hmac.init(new SecretKeySpec(recovery,"HmacSHA256"));
            key=hmac.doFinal(text(domain));
            packs=new PackedFiles(vault,key,this);index=new CloudIndex(vault,key,this);
        }catch(GeneralSecurityException denied){throw new IOException("Package key not available");}
        finally{if(key!=null)Arrays.fill(key,(byte)0);}
    }

    private CloudPackages.Address address(String logical)throws IOException{
        require(logical!=null&&logical.length()<=200);
        if(logical.startsWith(block))return permit.object(SEGMENTED,BLOCK,logical.substring(block.length()));
        require(logical.startsWith(meta));return permit.object(SEGMENTED,DESCRIPTOR,logical.substring(meta.length()));
    }
    @Override public byte[] get(String logical,int maximum)throws IOException{
        CloudPackages.Address key=address(logical);
        require(key.kind!=BLOCK||ledger!=null);return client.readStored(key,maximum);
    }
    @Override public void reserve(String logical,int bytes)throws IOException{
        require(ledger!=null);ledger.reserve(address(logical).budgetKey(),bytes);
    }
    @Override public void put(String logical,byte[] encrypted)throws IOException{
        require(ledger!=null);client.stageConditional(address(logical),encrypted);
    }
    @Override public byte[] range(String logical,long first,int count,long total)throws IOException{
        CloudPackages.Address key=address(logical);
        require(key.kind==BLOCK);return client.readFrame(key,first,count,total);
    }
    @Override public List<String> list(String prefix,int max)throws IOException{
        throw new IOException("Detached index has no listing");
    }
    CloudIndex.Head read(long sequence,String digest,BooleanSupplier live)throws IOException{
        CloudIndex.guard(live);
        if(sequence==0){require("".equals(digest));return null;}
        require(sequence>0);
        byte[] exact=client.readMetadata(permit.object(SEGMENTED,DIRECT,digest));
        CloudIndex.Head head=index.detached(permit.author,signingKey,sequence,digest,exact,live);
        require(!head.rows.isEmpty());
        for(CloudIndex.Row row:head.rows)require(BundleOpaqueDirectoryV3.accepts(row.id));
        CloudIndex.guard(live);return head;
    }
    PackedFiles.FileVersion file(CloudIndex.Row row,BooleanSupplier live)throws IOException{
        byte[] raw=index.readDescriptor(row,live);
        try{
            PackedFiles.FileVersion verified=packs.decode(raw);
            require(verified.size==row.size);CloudIndex.guard(live);return verified;
        }finally{Arrays.fill(raw,(byte)0);}
    }
    CloudBatch transaction(CloudOutbox outbox,KeyPair signer)throws IOException{
        require(ledger!=null&&MessageDigest.isEqual(signer.getPublic().getEncoded(),signingKey.getEncoded()));
        return new CloudBatch(outbox,packs,index,permit.author,signer);
    }
    CloudMixedHead.Checkpoint stage(CloudBatch job,long sequence,List<CloudIndex.Row> authorized,
                                    BooleanSupplier live)throws IOException{
        require(ledger!=null&&sequence>0&&!authorized.isEmpty());CloudIndex.guard(live);
        CloudIndex.Commit staged=job.pending(live);
        if(staged==null)staged=job.stage(sequence,authorized,true,live);
        byte[] sealed=staged.staged();String digest=hex(hash(sealed));
        CloudIndex.Head decoded=index.detached(permit.author,signingKey,sequence,digest,sealed,live);
        require(decoded.rows.size()==authorized.size());
        for(int i=0;i<authorized.size();i++){
            CloudIndex.Row a=authorized.get(i),b=decoded.rows.get(i);
            require(a.id.equals(b.id)&&a.descriptor.equals(b.descriptor)&&a.name.equals(b.name)&&
                a.mime.equals(b.mime)&&a.path.equals(b.path)&&a.date==b.date&&a.size==b.size);
        }
        CloudIndex.guard(live);client.admit(permit.object(SEGMENTED,DIRECT,digest),sealed);
        CloudIndex.guard(live);return new CloudMixedHead.Checkpoint(sequence,digest);
    }
}
