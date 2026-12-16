package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.util.*;
import static pro.veor.notes.cloudlab.CloudPackages.require;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Small binary signed supplement file. No credential, recovery material,
 * unverified provider URL, catalogue data or user filenames. */
public final class CloudPackageCohort {
    public static final int CAP=40*1024;
    private static final String PURPOSE="notes/android/package-owner-cohort/v3";
    private static final String DELIVERY="notes/android/package-owner-cohort/managed-delivery/v3";
    private CloudPackageCohort(){}

    public static final class Owner {
        public final String identity;
        final String deliveryProof;
        public final SortedMap<String,CloudMixedHead.Checkpoint> authors;
        private Owner(String identity,String deliveryProof,SortedMap<String,CloudMixedHead.Checkpoint> authors){
            this.identity=identity;this.deliveryProof=deliveryProof;this.authors=Collections.unmodifiableSortedMap(authors);
        }
    }
    public static final class Verified {
        public final Owner owner;
        public final String revision;
        final CloudAdmission.Proof existing;
        final CloudGrant.Verified grant;
        public final SortedMap<String,CloudPackages.Permit> permits;
        private Verified(Owner owner,String revision,CloudAdmission.Proof existing,CloudGrant.Verified grant,
                         SortedMap<String,CloudPackages.Permit> permits){
            this.owner=owner;this.revision=revision;this.existing=existing;this.grant=grant;this.permits=Collections.unmodifiableSortedMap(permits);
        }
    }

    /** Offline issuer tool only. No package activation or application writes. */
    public static byte[] signOwner(String namespace,CloudGrant.Verified grant,Map<String,CloudMixedHead.Checkpoint> allowed,
                                   KeyPair owner)throws IOException{
        return signOwner(namespace,grant,allowed,owner,"");
    }

    /** Opt in only after a trusted issuer has a tested delivery path. The
     * independent provider proof, credential scope and owner policy stay fixed. */
    public static byte[] signOwnerForDelivery(String namespace,CloudGrant.Verified grant,Map<String,CloudMixedHead.Checkpoint> allowed,
                                              KeyPair owner,CloudAdmission.Proof existing)throws IOException{
        require(existing!=null&&existing.providerManaged&&existing.scope.hf&&existing.scope.namespace.equals(namespace)&&grant!=null&&
            existing.scope.vault.equals(grant.roster.vault)&&existing.scope.bucket.equals(grant.bucket)&&
            existing.scope.roster.equals(grant.roster.fingerprint));
        CloudAdmission.checkPolicy(grant,existing);
        return signOwner(namespace,grant,allowed,owner,existing.identity);
    }

    private static byte[] signOwner(String namespace,CloudGrant.Verified grant,Map<String,CloudMixedHead.Checkpoint> allowed,
                                    KeyPair owner,String deliveryProof)throws IOException{
        require(grant!=null&&grant.providerManaged&&owner!=null&&allowed!=null&&allowed.size()>=1&&allowed.size()<=16&&
            CloudGrant.fingerprint(owner.getPublic()).equals(CloudGrant.fingerprint(grant.owner)));
        HfScope.origin(namespace);
        byte[] raw=PackageWire.wire(out->{
            out.writeUTF(deliveryProof.isEmpty()?PURPOSE:DELIVERY);out.writeUTF(namespace);out.writeUTF(grant.roster.vault);out.writeUTF(grant.bucket);out.writeUTF(grant.member);
            out.writeUTF(grant.roster.fingerprint);out.writeLong(grant.roster.epoch);
            if(!deliveryProof.isEmpty())out.writeUTF(deliveryProof);
            out.writeByte(allowed.size());
            for(Map.Entry<String,CloudMixedHead.Checkpoint> item:new TreeMap<>(allowed).entrySet()){
                require(item.getValue()!=null);out.writeUTF(item.getKey());
                out.writeLong(item.getValue().sequence);out.writeUTF(item.getValue().digest);
            }
        });
        byte[] signed=PackageWire.sign(raw,owner.getPrivate());
        try(DataInputStream input=new DataInputStream(new ByteArrayInputStream(signed))){
            int n=input.readUnsignedShort();byte[] sig=take(input,n);
            byte[] policy=PackageWire.wire(out->{out.writeShort(n);out.write(sig);out.writeShort(raw.length);out.write(raw);});
            verifyOwner(policy,namespace,grant);return policy;
        }
    }

    public static Owner verifyOwner(byte[] wire,String namespace,CloudGrant.Verified grant)throws IOException{
        require(wire!=null&&wire.length>=64&&wire.length<=4228&&grant!=null&&grant.providerManaged);
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(wire))){
            Owner verified=owner(in,namespace,grant);require(in.read()==-1);return verified;
        }catch(IOException invalid){throw new IOException("Package owner policy not admitted");}
    }

    /** The owner body is unchanged across issuer supplement renewals. */
    public static byte[] assemble(byte[] ownerPolicy,Map<String,byte[]> provider)throws IOException{
        require(ownerPolicy!=null&&ownerPolicy.length>=64&&ownerPolicy.length<=4228&&provider!=null&&provider.size()>=1&&provider.size()<=16);
        byte[] wire=PackageWire.wire(out->{
            out.write(ownerPolicy);out.writeByte(provider.size());
            for(Map.Entry<String,byte[]> row:new TreeMap<>(provider).entrySet()){
                byte[] proof=row.getValue();require(proof!=null&&proof.length>=64&&proof.length<=2048);
                out.writeUTF(row.getKey());out.writeShort(proof.length);out.write(proof);
            }
        });
        require(wire.length<=CAP);return wire;
    }

    public static Verified verify(byte[] wire,String namespace,CloudGrant.Verified grant,CloudAdmission.Proof existing,
                                  PublicKey provider,long now)throws IOException{
        require(wire!=null&&wire.length>=64&&wire.length<=CAP&&existing!=null&&grant!=null&&grant.providerManaged&&
            namespace!=null&&namespace.equals(existing.scope.namespace));
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(wire))){
            Owner allowed=owner(in,namespace,grant);
            require(allowed.deliveryProof.isEmpty()||allowed.deliveryProof.equals(existing.identity));
            int count=in.readUnsignedByte();
            require(count==allowed.authors.size());
            SortedMap<String,CloudPackages.Permit> packages=new TreeMap<>();
            for(int i=0;i<count;i++){
                String author=in.readUTF();require(allowed.authors.containsKey(author)&&!packages.containsKey(author));
                int len=in.readUnsignedShort();require(len>=64&&len<=2048&&len<=in.available());
                CloudPackages.Permit permit=CloudPackages.verify(take(in,len),existing,grant,author,provider,now);
                require(permit.mixedAllowed());packages.put(author,permit);
            }
            require(in.read()==-1);return new Verified(allowed,hex(hash(wire)),existing,grant,packages);
        }catch(IOException invalid){throw new IOException("Package evidence not admitted");}
    }

    private static Owner owner(DataInputStream wrapped,String namespace,CloudGrant.Verified grant)throws IOException{
        int n=wrapped.readUnsignedShort();require(n>=8&&n<=128&&n<wrapped.available());
        byte[] sig=take(wrapped,n);int length=wrapped.readUnsignedShort();
        require(length>=1&&length<=4096&&length<=wrapped.available());byte[] message=take(wrapped,length);
        try{
            Signature check=Signature.getInstance("SHA256withECDSA");
            check.initVerify(grant.owner);check.update(message);require(check.verify(sig));
        }catch(GeneralSecurityException denied){throw new IOException("Package owner proof not admitted");}
        try(DataInputStream body=new DataInputStream(new ByteArrayInputStream(message))){
            String purpose=body.readUTF();
            require((PURPOSE.equals(purpose)||DELIVERY.equals(purpose))&&namespace.equals(body.readUTF())&&grant.roster.vault.equals(body.readUTF())&&
                grant.bucket.equals(body.readUTF())&&grant.member.equals(body.readUTF())&&grant.roster.fingerprint.equals(body.readUTF())&&
                grant.roster.epoch==body.readLong());
            String deliveryProof=DELIVERY.equals(purpose)?body.readUTF():"";
            require(!DELIVERY.equals(purpose)||deliveryProof.matches("[0-9a-f]{64}"));
            int count=body.readUnsignedByte();require(count>=1&&count<=16);
            SortedMap<String,CloudMixedHead.Checkpoint> authors=new TreeMap<>();
            for(int i=0;i<count;i++){
                String author=body.readUTF();CloudRoster.Member writer=grant.roster.members.get(author);
                require(writer!=null&&writer.reservedBytes>0&&!authors.containsKey(author));
                authors.put(author,new CloudMixedHead.Checkpoint(body.readLong(),body.readUTF()));
            }
            require(body.read()==-1);return new Owner(hex(hash(message)),deliveryProof,authors);
        }
    }

    private static byte[] take(DataInputStream in,int length)throws IOException{
        byte[] data=new byte[length];in.readFully(data);return data;
    }
}
