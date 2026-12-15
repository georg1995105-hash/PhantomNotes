package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Owner-authenticated membership and non-overlapping storage reservations.
 * The pinned administrator key and expected epoch come from separate trusted enrollment;
 * knowing a viewer recovery key is not enrollment authority. */
public final class CloudRoster {
    public static final class Member {
        public final String device,name;
        public final PublicKey signingKey;
        public final long reservedBytes; // zero is read-only
        public Member(String device,String name,PublicKey signingKey,long reservedBytes){
            this.device=device;this.name=name;this.signingKey=signingKey;this.reservedBytes=reservedBytes;
        }
    }
    public static final class Verified {
        public final String vault;
        public final long epoch,limit;
        public final Map<String,Member> members;
        public final String fingerprint;
        private Verified(String vault,long epoch,long limit,Map<String,Member> members,String fingerprint){
            this.vault=vault;this.epoch=epoch;this.limit=limit;
            this.members=Collections.unmodifiableMap(members);this.fingerprint=fingerprint;
        }
    }
    static final int MAGIC=0x424b5231, MAX=32*1024, MEMBERS=16;
    static final long INITIAL_FLOOR=64L*1024;
    private CloudRoster(){}
    public static byte[] sign(String vault,long epoch,long limit,List<Member> members,PrivateKey administrator)throws IOException{
        ByteArrayOutputStream buf=new ByteArrayOutputStream();
        try(DataOutputStream body=new DataOutputStream(buf)){
            body.writeInt(MAGIC);body.writeUTF(vault);body.writeLong(epoch);body.writeLong(limit);body.writeInt(members.size());
            for(Member m:members){
                body.writeUTF(m.device);body.writeUTF(m.name);
                byte[] key=m.signingKey.getEncoded();body.writeInt(key.length);body.write(key);body.writeLong(m.reservedBytes);
            }
        }
        byte[] raw=buf.toByteArray();parse(vault,epoch,raw);
        byte[] signature=sign(administrator,raw);
        ByteArrayOutputStream encoded=new ByteArrayOutputStream(raw.length+signature.length+4);
        try(DataOutputStream record=new DataOutputStream(encoded)){
            record.writeInt(signature.length);record.write(signature);record.write(raw);
        }
        return encoded.toByteArray();
    }
    public static Verified verify(String vault,long oldest,PublicKey trustedOwner,byte[] record)throws IOException{
        test(record.length<=MAX,"Roster is too large");
        requireEC(trustedOwner);
        try(DataInputStream bounded=new DataInputStream(new ByteArrayInputStream(record))){
            int n=bounded.readInt();test(n>=8&&n<=128&&n<bounded.available(),"Invalid roster signature length");
            byte[] sig=new byte[n];bounded.readFully(sig);
            byte[] raw=new byte[bounded.available()];bounded.readFully(raw);
            try{
                Signature s=Signature.getInstance("SHA256withECDSA");
                s.initVerify(trustedOwner);s.update(raw);test(s.verify(sig),"Roster signer not trusted");
            }catch(GeneralSecurityException ex){throw new IOException("Roster signature invalid",ex);}
            return parse(vault,oldest,raw);
        }
    }
    private static Verified parse(String vault,long oldest,byte[] raw)throws IOException{
        test(raw.length<=MAX&&vault!=null&&vault.matches("[0-9a-f]{32}"),"Invalid roster scope");
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            test(in.readInt()==MAGIC&&in.readUTF().equals(vault),"Roster scope mismatch");
            long epoch=in.readLong(),limit=in.readLong(),remaining=limit;int total=in.readInt();
            test(epoch>=oldest&&epoch>0&&limit>=0&&total>=0&&total<=MEMBERS,"Unknown or revoked roster");
            Map<String,Member> directory=new TreeMap<>();Set<String> keys=new HashSet<>();
            for(int p=0;p<total;p++){
                String id=in.readUTF(),name=in.readUTF();
                test(id.matches("[0-9a-f]{32}")&&name.length()>=1&&name.length()<=128&&!name.matches("(?s).*\\p{Cntrl}.*"),"Invalid member");
                int n=in.readInt();test(n>=1&&n<=256,"Invalid signer length");
                byte[] encoded=new byte[n];in.readFully(encoded);long assigned=in.readLong();
                test(assigned>=0&&assigned<=remaining&&(assigned==0||assigned>=INITIAL_FLOOR),"Exceeds assigned shared budget");
                remaining-=assigned;
                test(keys.add(hex(hash(encoded))),"Signer admitted more than once");
                PublicKey key;
                try{key=KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(encoded));}
                catch(GeneralSecurityException malformed){throw new IOException("Unusable writer key",malformed);}
                requireEC(key);
                test(directory.put(id,new Member(id,name,key,assigned))==null,"Duplicate source ID");
            }
            test(in.read()==-1,"Trailing member bytes");
            return new Verified(vault,epoch,limit,directory,hex(hash(raw)));
        }
    }
    private static void requireEC(PublicKey key)throws IOException{
        test(key instanceof java.security.interfaces.ECPublicKey&&
             ((java.security.interfaces.ECPublicKey)key).getParams().getCurve().getField().getFieldSize()==256,
             "Signer must be an EC P-256 key");
    }
    private static byte[] sign(PrivateKey owner,byte[] raw)throws IOException{
        try{Signature s=Signature.getInstance("SHA256withECDSA");s.initSign(owner);s.update(raw);return s.sign();}
        catch(GeneralSecurityException ex){throw new IOException("Cannot sign owner roster",ex);}
    }
}
