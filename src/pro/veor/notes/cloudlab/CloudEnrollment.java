package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Offline, per-device bootstrap. Neither the device request nor the sealed
 * response carries usable bearer credentials. The signing and wrapping keys
 * are independent; the latter is destroyed by the device on consumption. */
public final class CloudEnrollment {
    public static final String REQUEST="NOTES-PASSPORT-1:", CARD="NOTES-CARD-1:";
    private static final int MAGIC=0x4e424331,MAX=57344;
    private static final Base64.Encoder OUT=Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder IN=Base64.getUrlDecoder();
    // Android Keystore before API 35 uses MGF1-SHA1 for RSA OAEP regardless of the primary digest.
    private static final OAEPParameterSpec OAEP=new OAEPParameterSpec("SHA-256","MGF1",MGF1ParameterSpec.SHA1,PSource.PSpecified.DEFAULT);
    private CloudEnrollment(){}
    public static final class Passport {
        public final String id;
        public final PublicKey signing,wrapping;
        Passport(String id,PublicKey signing,PublicKey wrapping){this.id=id;this.signing=signing;this.wrapping=wrapping;}
        public String mark(){return hex(hash(wrapping.getEncoded())).substring(0,12);}
    }
    public static String vaultId(byte[] seed) {
        MessageDigest sha=sha();sha.update(text("notes-bucket-vault-v1:"));
        return hex(Arrays.copyOf(sha.digest(seed),16));
    }
    private static void write(DataOutputStream out,byte[] field)throws IOException{
        test(field.length>0&&field.length<=MAX,"Invalid field");out.writeShort(field.length);out.write(field);
    }
    private static byte[] read(DataInputStream in,int max)throws IOException{
        int n=in.readUnsignedShort();test(n>0&&n<=max&&n<=in.available(),"Invalid length");
        byte[] value=new byte[n];in.readFully(value);return value;
    }
    private static byte[] signed(byte[] message,PrivateKey key)throws IOException,GeneralSecurityException{
        Signature sig=Signature.getInstance("SHA256withECDSA");sig.initSign(key);sig.update(message);
        ByteArrayOutputStream buf=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(buf)){write(out,message);write(out,sig.sign());}
        return buf.toByteArray();
    }
    private static byte[] unpack(String wire,String prefix,int cap,PublicKey signer)throws IOException,GeneralSecurityException{
        test(wire!=null&&wire.startsWith(prefix)&&wire.length()<=cap,"Invalid packet");
        byte[] bytes=IN.decode(wire.substring(prefix.length()));
        test(wire.equals(prefix+OUT.encodeToString(bytes)),"Non-canonical packet");
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(bytes))){
            byte[] body=read(in,MAX),signature=read(in,128);
            test(in.read()==-1,"Trailing data");
            if(signer==null){
                try(DataInputStream req=new DataInputStream(new ByteArrayInputStream(body))){
                    test(req.readInt()==MAGIC,"Wrong version");req.readUTF();signer=CloudGrant.publicKey(read(req,256));
                }
            }
            Signature sig=Signature.getInstance("SHA256withECDSA");sig.initVerify(signer);sig.update(body);
            test(sig.verify(signature),"Untrusted packet");return body;
        }
    }
    public static String request(String id,KeyPair signing,PublicKey wrapping)throws IOException{
        test(id.matches("[0-9a-f]{32}"),"Invalid device");
        ByteArrayOutputStream buf=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(buf)){
            out.writeInt(MAGIC);out.writeUTF(id);write(out,signing.getPublic().getEncoded());write(out,wrapping.getEncoded());
            return REQUEST+OUT.encodeToString(signed(buf.toByteArray(),signing.getPrivate()));
        }catch(GeneralSecurityException invalid){throw new IOException("Cannot sign request");}
    }
    public static Passport verifyRequest(String request)throws IOException{
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(unpack(request,REQUEST,2048,null)))){
            test(in.readInt()==MAGIC,"Invalid request");
            String id=in.readUTF();PublicKey signer=CloudGrant.publicKey(read(in,256));
            PublicKey wrapping=KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(read(in,512)));
            test(id.matches("[0-9a-f]{32}")&&in.read()==-1&&wrapping instanceof RSAPublicKey&&
                ((RSAPublicKey)wrapping).getModulus().bitLength()==2048&&
                RSAKeyGenParameterSpec.F4.equals(((RSAPublicKey)wrapping).getPublicExponent()),"Invalid recipient");
            return new Passport(id,signer,wrapping);
        }catch(GeneralSecurityException|IllegalArgumentException ex){throw new IOException("Invalid device request");}
    }
    private static Cipher rsa(int mode,Key key)throws GeneralSecurityException{
        Cipher cipher=Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        cipher.init(mode,key,OAEP);return cipher;
    }
    private static Cipher aes(int mode,byte[] key,byte[] iv,byte[] recipient)throws GeneralSecurityException{
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));
        cipher.updateAAD(text(CARD));cipher.updateAAD(recipient);return cipher;
    }
    private static final class Buffer extends ByteArrayOutputStream{
        public void close(){Arrays.fill(buf,(byte)0);reset();}
    }
    /** Issuing tool only. Both independently signed proofs are required at use. */
    public static String seal(Passport recipient,String namespace,String bucket,String access,byte[] secret,
                              byte[] seed,String ownerPin,byte[] invite,byte[] proof,long issued,long expires,
                              PrivateKey issuer)throws IOException{
        byte[] raw=null,key=new byte[32],iv=new byte[12],who=hash(recipient.wrapping.getEncoded());
        SecureRandom rng=new SecureRandom();rng.nextBytes(key);rng.nextBytes(iv);
        try(Buffer p=new Buffer();DataOutputStream out=new DataOutputStream(p)){
            out.writeInt(MAGIC);out.writeLong(issued);out.writeLong(expires);out.writeUTF(recipient.id);
            out.writeUTF(namespace);out.writeUTF(bucket);out.writeUTF(access);write(out,secret);write(out,seed);
            out.writeUTF(ownerPin);write(out,invite);write(out,proof);out.flush();raw=p.toByteArray();
            ByteArrayOutputStream packet=new ByteArrayOutputStream();
            try(DataOutputStream data=new DataOutputStream(packet)){
                data.writeInt(MAGIC);data.write(who);data.write(iv);
                write(data,rsa(Cipher.ENCRYPT_MODE,recipient.wrapping).doFinal(key));
                write(data,aes(Cipher.ENCRYPT_MODE,key,iv,who).doFinal(raw));
                return CARD+OUT.encodeToString(signed(packet.toByteArray(),issuer));
            }
        }catch(GeneralSecurityException|IllegalArgumentException ex){throw new IOException("Cannot issue card");}
        finally{Arrays.fill(key,(byte)0);if(raw!=null)Arrays.fill(raw,(byte)0);}
    }
    public static final class Opened implements AutoCloseable {
        public final String namespace,bucket,access,ownerPin;
        public final byte[] secret,seed,invite,proof;
        public final long expiresAt,allocation;
        private Opened(String ns,String bucket,String access,byte[] secret,byte[] seed,String owner,byte[] invite,byte[] proof,long until,long allocation){
            namespace=ns;this.bucket=bucket;this.access=access;this.secret=secret;this.seed=seed;ownerPin=owner;
            this.invite=invite;this.proof=proof;expiresAt=until;this.allocation=allocation;
        }
        @Override public void close(){Arrays.fill(seed,(byte)0);Arrays.fill(secret,(byte)0);}
    }
    public static Opened open(String wire,String self,PublicKey device,KeyPair wrapping,PublicKey issuer,long now)throws IOException{
        test(issuer!=null&&wrapping!=null&&device!=null,"Missing trust anchor");
        byte[] key=null,raw=null,secret=null,seed=null;
        try(DataInputStream data=new DataInputStream(new ByteArrayInputStream(unpack(wire,CARD,80000,issuer)))){
            test(data.readInt()==MAGIC,"Wrong card version");
            byte[] who=new byte[32],iv=new byte[12];data.readFully(who);data.readFully(iv);
            test(MessageDigest.isEqual(who,hash(wrapping.getPublic().getEncoded())),"Card for another device");
            key=rsa(Cipher.DECRYPT_MODE,wrapping.getPrivate()).doFinal(read(data,256));
            test(key.length==32,"Invalid wrap");
            raw=aes(Cipher.DECRYPT_MODE,key,iv,who).doFinal(read(data,MAX));test(data.read()==-1,"Trailing data");
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
                test(in.readInt()==MAGIC,"Wrong card version");long issued=in.readLong(),expires=in.readLong();
                test(issued>=0&&issued<=now&&now<expires&&expires-issued<=CloudGrant.DEFAULT_TTL_MS&&self.equals(in.readUTF()),
                     "Expired or unrelated card");
                String ns=in.readUTF(),bucket=in.readUTF(),access=in.readUTF();HfScope.origin(ns);
                secret=read(in,256);seed=read(in,32);
                test(seed.length==32&&secret.length>=16&&access.matches("HFAK[A-Za-z0-9_-]{4,124}"),"Invalid credential");
                for(byte b:secret)test(b>=33&&b<=126,"Invalid secret");
                String owner=in.readUTF();byte[] invite=read(in,36*1024),proof=read(in,4096);test(in.read()==-1,"Invalid card");
                String vault=vaultId(seed);
                CloudGrant.Verified group=CloudGrant.verify(invite,vault,bucket,self,device,owner,1,now);
                test(group.roster.limit<=80L*1024*1024*1024,"Personal archive budget exceeded");
                long allocation=group.roster.members.get(self).reservedBytes;
                CloudAdmission.Scope scope=new CloudAdmission.Scope(ns,bucket,vault,access,group.roster.fingerprint,
                        allocation>0?CloudAdmission.PROTECTED_WRITER:CloudAdmission.READ_ONLY);
                CloudAdmission.Proof accepted=CloudAdmission.verify(proof,scope,issuer,now);
                CloudAdmission.checkPolicy(group,accepted);
                test(!accepted.providerManaged||issued==accepted.issuedAt&&expires-issued<=CloudGrant.MANAGED_CARD_MS
                     &&expires<=accepted.quoteExpires,"Invalid managed card lifetime");
                test(allocation==0||accepted.protectedWriter&&CloudAdmission.freshQuote(accepted.quoteExpires,now),
                        "Writer protection unverified");
                long until=Math.min(accepted.generationExpires,group.expiresAt);
                Opened result=new Opened(ns,bucket,access,secret,seed,owner,invite,proof,until,allocation);
                seed=secret=null;return result;
            }
        }catch(GeneralSecurityException|IllegalArgumentException ex){throw new IOException("Cannot open enrollment");}
        finally{for(byte[] b:new byte[][]{key,raw,secret,seed})if(b!=null)Arrays.fill(b,(byte)0);}
    }
}
