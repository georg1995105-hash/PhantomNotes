package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Owner-authenticated invitation for one independently verified device.
 * No cloud access or decryption keys are carried in invitations.
 * Device code identifies a nonexportable signer, not a cloud credential. */
public final class CloudGrant {
    private static final int MAGIC=0x42474931, MANAGED=0x42474932, MAX=36*1024;
    public static final long DEFAULT_TTL_MS=24*60*60*1000L, ROSTER_TTL_MS=30*DEFAULT_TTL_MS;
    public static final long MANAGED_CARD_MS=30*60*1000L;
    public static final class Verified {
        public final boolean providerManaged;
        public final PublicKey owner;
        public final CloudRoster.Verified roster;
        public final String bucket,member;
        public final long expiresAt;
        public final Map<String,CloudIndex.Checkpoint> witnesses;
        private final byte[] rawRoster;
        private Verified(PublicKey owner,CloudRoster.Verified roster,String bucket,String member,long expiresAt,byte[] rawRoster,
                         Map<String,CloudIndex.Checkpoint> witnesses){
            this.owner=owner;this.roster=roster;this.bucket=bucket;this.member=member;this.expiresAt=expiresAt;
            providerManaged=expiresAt==Long.MAX_VALUE;
            this.rawRoster=rawRoster.clone();
            this.witnesses=Collections.unmodifiableMap(new TreeMap<>(witnesses));
        }
        public byte[] signedRoster(){return rawRoster.clone();}
    }
    private CloudGrant(){}
    public static String fingerprint(PublicKey owner){return hex(hash(owner.getEncoded()));}
    public static PublicKey publicKey(byte[] encoded)throws IOException{
        test(encoded.length>0&&encoded.length<=256,"Invalid signer encoding");
        try{
            PublicKey result=KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(encoded));
            test(result instanceof java.security.interfaces.ECPublicKey&&
                 ((java.security.interfaces.ECPublicKey)result).getParams().getCurve().getField().getFieldSize()==256,
                 "Expected P-256 signer");
            return result;
        }catch(GeneralSecurityException failed){throw new IOException("Cannot decode signer",failed);}
    }
    public static byte[] make(String vault,String bucket,String device,long expires,long now,KeyPair owner,byte[] roster)throws IOException {
        return make(vault,bucket,device,expires,now,owner,roster,Collections.emptyMap());
    }
    public static byte[] make(String vault,String bucket,String device,long expires,long now,KeyPair owner,byte[] roster,
                              Map<String,CloudIndex.Checkpoint> witnesses)throws IOException {
        return make(vault,bucket,device,expires,now,owner,roster,witnesses,false);
    }
    /** Explicit v2 owner membership until superseded by a signed epoch or
     * revoked at the provider. This never confers provider access on its own. */
    public static byte[] makeManaged(String vault,String bucket,String device,long expires,long now,
            KeyPair owner,byte[] roster,Map<String,CloudIndex.Checkpoint> witnesses)throws IOException {
        return make(vault,bucket,device,expires,now,owner,roster,witnesses,true);
    }
    private static byte[] make(String vault,String bucket,String device,long expires,long now,KeyPair owner,byte[] roster,
                              Map<String,CloudIndex.Checkpoint> witnesses,boolean managed)throws IOException {
        test(now>=0&&expires>now&&expires-now<=(managed?MANAGED_CARD_MS:DEFAULT_TTL_MS)&&bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]"),
             "Invalid invitation scope");
        CloudRoster.Verified members=CloudRoster.verify(vault,1,owner.getPublic(),roster);
        test(members.members.containsKey(device),"Device is not admitted");
        if(managed)test(hasWriter(members),"No archive writer");
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(data)){
            byte[] pk=owner.getPublic().getEncoded();
            out.writeInt(managed?MANAGED:MAGIC);out.writeInt(pk.length);out.write(pk);out.writeUTF(vault);out.writeUTF(bucket);
            out.writeUTF(device);out.writeLong(expires);out.writeLong(managed?0:Math.addExact(now,ROSTER_TTL_MS));
            out.writeInt(roster.length);out.write(roster);
            test(witnesses.size()<=16,"Too many owner checkpoints");
            out.writeInt(witnesses.size());
            for(Map.Entry<String,CloudIndex.Checkpoint> mark:witnesses.entrySet()){
                checkWitness(vault,members,mark.getKey(),mark.getValue());
                out.writeUTF(mark.getKey());out.writeLong(mark.getValue().sequence);out.writeUTF(mark.getValue().object);
            }
        }
        byte[] raw=data.toByteArray();data.reset();
        try{
            Signature sig=Signature.getInstance("SHA256withECDSA");
            sig.initSign(owner.getPrivate());sig.update(raw);byte[] proof=sig.sign();
            try(DataOutputStream out=new DataOutputStream(data)){
                out.writeShort(proof.length);out.write(proof);out.write(raw);
            }
            return data.toByteArray();
        }catch(GeneralSecurityException error){throw new IOException("Cannot sign invitation",error);}
    }
    public static Verified verify(byte[] packet,String vault,String bucket,String device,PublicKey deviceKey,
                                  String pin,long minEpoch,long now)throws IOException {
        return verify(packet,vault,bucket,device,deviceKey,pin,minEpoch,now,true);
    }
    public static Verified restore(byte[] packet,String vault,String bucket,String device,PublicKey deviceKey,
                                   String pin,long minEpoch,long now)throws IOException {
        return verify(packet,vault,bucket,device,deviceKey,pin,minEpoch,now,false);
    }
    private static boolean hasWriter(CloudRoster.Verified roster){
        for(CloudRoster.Member m:roster.members.values())if(m.reservedBytes>0)return true;
        return false;
    }
    private static void checkWitness(String vault,CloudRoster.Verified roster,String source,CloudIndex.Checkpoint mark)throws IOException{
        CloudRoster.Member author=roster.members.get(source);
        test(author!=null&&mark.sequence>0&&mark.object.matches("space-v1/"+vault+"/catalog/"+CloudIndex.pin(author.signingKey)+
            "/"+String.format(Locale.ROOT,"%019d",mark.sequence)+"-[0-9a-f]{64}"),"Wrong owner checkpoint scope");
    }
    private static Verified verify(byte[] packet,String vault,String bucket,String device,PublicKey deviceKey,
                                   String pin,long minEpoch,long now,boolean firstAccept)throws IOException {
        test(packet.length<=MAX&&pin.matches("[0-9a-f]{64}"),"Invitation or owner pin invalid");
        try(DataInputStream outer=new DataInputStream(new ByteArrayInputStream(packet))){
            int n=outer.readUnsignedShort();
            test(n>=8&&n<outer.available()&&n<=128,"Invalid invitation signature");
            byte[] proof=new byte[n];outer.readFully(proof);byte[] body=new byte[outer.available()];outer.readFully(body);
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(body))){
                int version=in.readInt();boolean managed=version==MANAGED;
                test(managed||version==MAGIC,"Unknown invitation");
                int keyLen=in.readInt();test(keyLen>=1&&keyLen<=256,"Invitation signer unavailable");
                byte[] key=new byte[keyLen];in.readFully(key);PublicKey owner=publicKey(key);
                test(fingerprint(owner).equals(pin),"Owner fingerprint does not match");
                try{
                    Signature sig=Signature.getInstance("SHA256withECDSA");
                    sig.initVerify(owner);sig.update(body);test(sig.verify(proof),"Invalid owner invitation");
                }catch(GeneralSecurityException failed){throw new IOException("Invitation not signed",failed);}
                test(vault.equals(in.readUTF())&&bucket.equals(in.readUTF())&&device.equals(in.readUTF()),
                     "Invitation is for a different vault, bucket or device");
                long expires=in.readLong(),validUntil=in.readLong();int len=in.readInt();
                boolean membership=managed?validUntil==0:
                    validUntil>now&&validUntil<Long.MAX_VALUE&&validUntil-now<=ROSTER_TTL_MS&&expires<validUntil;
                test(now>=0&&expires>0&&(!firstAccept||expires>now&&expires-now<=(managed?MANAGED_CARD_MS:DEFAULT_TTL_MS))
                      &&membership&&len>=1&&len<=CloudRoster.MAX&&in.available()>=len+4,
                      "Invitation has expired or is invalid");
                byte[] roster=new byte[len];in.readFully(roster);
                CloudRoster.Verified admitted=CloudRoster.verify(vault,minEpoch,owner,roster);
                if(managed)test(hasWriter(admitted),"No archive writer");
                int count=in.readInt();test(count>=0&&count<=16,"Invalid owner checkpoint count");
                Map<String,CloudIndex.Checkpoint> witnessed=new TreeMap<>();
                for(int i=0;i<count;i++){
                    String source=in.readUTF();CloudIndex.Checkpoint mark=new CloudIndex.Checkpoint(in.readLong(),in.readUTF());
                    checkWitness(vault,admitted,source,mark);test(witnessed.put(source,mark)==null,"Duplicate owner checkpoint");
                }
                test(in.read()==-1,"Unrecognized invitation data");
                CloudRoster.Member our=admitted.members.get(device);
                test(our!=null&&MessageDigest.isEqual(our.signingKey.getEncoded(),deviceKey.getEncoded()),"Wrong local signer or revoked");
                return new Verified(owner,admitted,bucket,device,managed?Long.MAX_VALUE:validUntil,roster,witnessed);
            }
        }
    }
}
