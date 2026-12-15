package pro.veor.notes.cloudlab;

import java.io.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECKey;
import java.security.spec.*;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.security.auth.DestroyFailedException;

import static pro.veor.notes.cloudlab.PackedFiles.test;

/** Portable, one-vault owner-signing custody. No S3 credential or content key. */
public final class CloudOwnerRecovery {
    private static final int MAGIC=0x4e4f5231, BODY=0x4e4f5341;
    public static final int MAX_KIT=4096, MAX_ROSTER=CloudRoster.MAX;
    private static final int SALT=32, IV=12, HEADER=4+SALT+IV;
    private static final SecureRandom RANDOM=new SecureRandom();
    private static final byte[] KDF="Notes owner recovery key v1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SIGN="Notes owner recovery proof v1\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PAIR="Notes owner key possession v1".getBytes(StandardCharsets.US_ASCII);
    private CloudOwnerRecovery(){}

    /** Keep this code out of the kit and save it separately. The arrays are caller-owned copies. */
    public static final class Prepared implements AutoCloseable {
        public final String fingerprint;
        private final byte[] kit,code;
        private boolean closed;
        private Prepared(byte[] kit,byte[] code,String fingerprint){this.kit=kit;this.code=code;this.fingerprint=fingerprint;}
        public byte[] kit(){if(closed)throw new IllegalStateException();return kit.clone();}
        public byte[] code(){if(closed)throw new IllegalStateException();return code.clone();}
        @Override public void close(){closed=true;wipe(kit,code);}
    }
    public static final class Opened implements AutoCloseable {
        public final String fingerprint;
        private final KeyPair owner;
        private final String vault,bucket;
        private boolean closed;
        private Opened(KeyPair owner,String vault,String bucket,String fingerprint){
            this.owner=owner;this.vault=vault;this.bucket=bucket;this.fingerprint=fingerprint;
        }
        /** Only use after a new-vault custody commit or successful verifyCheckpoint. Never persist PKCS8 unsealed. */
        public KeyPair owner(){if(closed)throw new IllegalStateException();return owner;}
        public boolean forArchive(String vault,String bucket){return !closed&&this.vault.equals(vault)&&this.bucket.equals(bucket);}
        public CloudRoster.Verified verifyCheckpoint(byte[] latestSignedRoster,long expectedEpoch,String expectedRosterPin)
                throws IOException{
            test(!closed&&latestSignedRoster!=null&&expectedEpoch>0&&pin(expectedRosterPin),"Missing trusted roster checkpoint");
            CloudRoster.Verified verified=CloudRoster.verify(vault,expectedEpoch,owner.getPublic(),latestSignedRoster);
            test(verified.epoch==expectedEpoch&&verified.fingerprint.equals(expectedRosterPin),"Roster checkpoint is not the expected version");
            return verified;
        }
        @Override public void close(){closed=true;destroy(owner.getPrivate());}
    }
    static boolean pin(String x){return x!=null&&x.matches("[0-9a-f]{64}");}
    private static void scope(String vault,String bucket)throws IOException{
        test(vault!=null&&vault.matches("[0-9a-f]{32}")&&bucket!=null&&bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")
                &&!bucket.contains("..")&&!bucket.matches("[0-9.]+"),"Invalid owner scope");
    }
    private static final class Wipe extends ByteArrayOutputStream {
        @Override public void close(){Arrays.fill(buf,(byte)0);reset();}
    }
    private static void wipe(byte[]... values){for(byte[] value:values)if(value!=null)Arrays.fill(value,(byte)0);}
    private static void destroy(PrivateKey key){if(key!=null)try{key.destroy();}catch(DestroyFailedException|RuntimeException ignored){}}
    private static byte[] random(int n){byte[] a=new byte[n];RANDOM.nextBytes(a);return a;}
    private static void bytes(DataOutputStream out,byte[] data)throws IOException{out.writeShort(data.length);out.write(data);}
    private static byte[] bytes(DataInputStream in,int max)throws IOException{
        int n=in.readUnsignedShort();test(n>0&&n<=max&&n<=in.available(),"Invalid owner kit field");
        byte[] raw=new byte[n];in.readFully(raw);return raw;
    }
    private static byte[] hkdf(byte[] code,byte[] salt)throws GeneralSecurityException{
        Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(salt,"HmacSHA256"));byte[] prk=mac.doFinal(code);
        try{mac.init(new SecretKeySpec(prk,"HmacSHA256"));mac.update(KDF);mac.update((byte)1);return mac.doFinal();}
        finally{wipe(prk);}
    }
    private static Signature signature()throws GeneralSecurityException{return Signature.getInstance("SHA256withECDSA");}
    private static byte[] sign(PrivateKey key,byte[] context,byte[] data)throws GeneralSecurityException{
        Signature s=signature();s.initSign(key,RANDOM);s.update(context);s.update(data);return s.sign();
    }
    private static boolean verify(PublicKey key,byte[] context,byte[] data,byte[] proof)throws GeneralSecurityException{
        Signature s=signature();s.initVerify(key);s.update(context);s.update(data);return s.verify(proof);
    }
    private static boolean p256(Key k)throws GeneralSecurityException{
        if(!(k instanceof ECKey))return false;
        AlgorithmParameters supported=AlgorithmParameters.getInstance("EC");supported.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec a=((ECKey)k).getParams(), b=supported.getParameterSpec(ECParameterSpec.class);
        return a!=null&&a.getCurve().equals(b.getCurve())&&a.getGenerator().equals(b.getGenerator())
                &&a.getOrder().equals(b.getOrder())&&a.getCofactor()==b.getCofactor();
    }
    public static String codeText(byte[] code){
        if(code.length!=32)throw new IllegalArgumentException("Invalid recovery code");
        return Base64.getUrlEncoder().withoutPadding().encodeToString(code);
    }
    public static byte[] parseCode(String code)throws IOException{
        test(code!=null&&code.matches("[a-zA-Z0-9_-]{43}"),"Invalid recovery code");
        byte[] raw;
        try{raw=Base64.getUrlDecoder().decode(code);}catch(IllegalArgumentException invalid){throw new IOException("Invalid recovery code");}
        if(raw.length!=32||!codeText(raw).equals(code)){wipe(raw);throw new IOException("Invalid recovery code");}
        return raw;
    }
    public static Prepared provision(String vault,String bucket)throws IOException{
        scope(vault,bucket);
        byte[] code=random(32),encoded=null,body=null,plain=null,key=null;
        KeyPair owner=null;boolean success=false;
        try{
            KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(new ECGenParameterSpec("secp256r1"),RANDOM);
            owner=gen.generateKeyPair();encoded=owner.getPrivate().getEncoded();
            try(Wipe buffer=new Wipe();DataOutputStream out=new DataOutputStream(buffer)){
                out.writeInt(BODY);out.writeUTF(vault);out.writeUTF(bucket);
                bytes(out,owner.getPublic().getEncoded());bytes(out,encoded);out.flush();body=buffer.toByteArray();
            }
            byte[] proof=sign(owner.getPrivate(),SIGN,body);
            try(Wipe buffer=new Wipe();DataOutputStream out=new DataOutputStream(buffer)){
                bytes(out,proof);out.write(body);out.flush();plain=buffer.toByteArray();
            }
            byte[] salt=random(SALT), iv=random(IV),header;
            try(ByteArrayOutputStream buffer=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(buffer)){
                out.writeInt(MAGIC);out.write(salt);out.write(iv);out.flush();header=buffer.toByteArray();
            }
            key=hkdf(code,salt);Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));cipher.updateAAD(header);
            byte[] encrypted=cipher.doFinal(plain),kit=join(header,encrypted);
            test(kit.length<=MAX_KIT,"Invalid generated kit");
            Prepared ready=new Prepared(kit,code,CloudGrant.fingerprint(owner.getPublic()));success=true;return ready;
        }catch(GeneralSecurityException|RuntimeException fail){throw new IOException("Owner recovery kit unavailable");}
        finally{if(!success)wipe(code);wipe(encoded,body,plain,key);if(owner!=null)destroy(owner.getPrivate());}
    }
    public static Opened open(byte[] kit,byte[] code,String vault,String bucket,String ownerPin)throws IOException{
        scope(vault,bucket);
        test(kit!=null&&kit.length>HEADER+16&&kit.length<=MAX_KIT&&code!=null&&code.length==32&&pin(ownerPin),"Invalid owner recovery input");
        byte[] clear=null,body=null,privateEc=null,key=null;PrivateKey candidate=null;boolean success=false;
        try(DataInputStream wire=new DataInputStream(new ByteArrayInputStream(kit))){
            test(wire.readInt()==MAGIC,"Unrecognized owner kit");
            byte[] salt=new byte[SALT],iv=new byte[IV];wire.readFully(salt);wire.readFully(iv);key=hkdf(code,salt);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));cipher.updateAAD(kit,0,HEADER);
            clear=cipher.doFinal(kit,HEADER,kit.length-HEADER);
            try(DataInputStream signed=new DataInputStream(new ByteArrayInputStream(clear))){
                byte[] proof=bytes(signed,128);body=new byte[signed.available()];signed.readFully(body);
                try(DataInputStream data=new DataInputStream(new ByteArrayInputStream(body))){
                    test(data.readInt()==BODY&&vault.equals(data.readUTF())&&bucket.equals(data.readUTF()),"Owner kit is for a different vault");
                    PublicKey owner=CloudGrant.publicKey(bytes(data,256));
                    test(p256(owner)&&ownerPin.equals(CloudGrant.fingerprint(owner))&&verify(owner,SIGN,body,proof),"Owner signature is not the pinned signer");
                    privateEc=bytes(data,512);test(data.read()==-1,"Trailing owner kit data");
                    candidate=KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(privateEc));
                    test(p256(candidate)&&verify(owner,PAIR,body,sign(candidate,PAIR,body)),"Recovered private key does not match owner");
                    Opened opened=new Opened(new KeyPair(owner,candidate),vault,bucket,ownerPin);success=true;return opened;
                }
            }
        }catch(GeneralSecurityException|RuntimeException invalid){throw new IOException("Owner kit authentication failed");}
        finally{wipe(clear,body,privateEc,key);if(!success)destroy(candidate);}
    }

    // AndroidKeyStore imports a signing key through a PrivateKeyEntry with a certificate.
    // This self-signed bridge supplies its public key only; it is not a trusted CA.
    public static X509Certificate certificate(KeyPair owner)throws IOException{
        try{
            test(p256(owner.getPublic()),"Invalid certificate signer");
            byte[] oid=der(6,new byte[]{42,(byte)134,72,(byte)206,61,4,3,2}); // ECDSA with SHA-256
            byte[] alg=der(48,oid),cn=der(48,der(6,new byte[]{85,4,3}),
                der(12,"Notes Cloud Owner".getBytes(StandardCharsets.US_ASCII)));
            byte[] name=der(48,der(49,cn)),serial=der(2,new BigInteger(1,random(16)).add(BigInteger.ONE).toByteArray());
            byte[] dates=der(48,der(24,"20200101000000Z".getBytes(StandardCharsets.US_ASCII)),
                der(24,"20990101000000Z".getBytes(StandardCharsets.US_ASCII)));
            byte[] tbs=der(48,der(160,der(2,new byte[]{2})),serial,alg,name,dates,name,owner.getPublic().getEncoded());
            byte[] outer=der(48,tbs,alg,der(3,new byte[]{0},sign(owner.getPrivate(),new byte[0],tbs)));
            X509Certificate cert=(X509Certificate)CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(outer));
            cert.verify(owner.getPublic());return cert;
        }catch(GeneralSecurityException|RuntimeException invalid){throw new IOException("Owner certificate unavailable");}
    }
    private static byte[] der(int tag,byte[]... values)throws IOException{
        byte[] body=join(values);int n=body.length;
        test(n<=65535,"Certificate field too large");
        if(n<128)return join(new byte[]{(byte)tag,(byte)n},body);
        return n<256?join(new byte[]{(byte)tag,(byte)129,(byte)n},body):
                      join(new byte[]{(byte)tag,(byte)130,(byte)(n>>>8),(byte)n},body);
    }
    private static byte[] join(byte[]... values)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();for(byte[] v:values)out.write(v);return out.toByteArray();
    }
}
