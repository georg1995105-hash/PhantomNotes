package pro.veor.notes;

import android.security.keystore.KeyProperties;
import android.security.keystore.KeyProtection;
import java.io.IOException;
import java.security.*;
import java.security.cert.Certificate;
import pro.veor.notes.cloudlab.CloudGrant;
import pro.veor.notes.cloudlab.CloudOwnerRecovery;

/** A portable kit imports its signer into the app's AndroidKeyStore; production signs by handle. */
final class SpaceCloudOwnerCustody {
    private static final String STORE="AndroidKeyStore";
    private SpaceCloudOwnerCustody(){}
    static String alias(String vault){
        if(vault==null||!vault.matches("[0-9a-f]{32}"))throw new IllegalArgumentException("Invalid owner scope");
        return "Notes.Cloud.Owner.Portable.v1."+vault;
    }
    private static KeyStore keys()throws IOException,GeneralSecurityException{
        KeyStore store=KeyStore.getInstance(STORE);store.load(null);return store;
    }
    static boolean exists(String alias)throws IOException{
        try{return keys().containsAlias(alias);}
        catch(GeneralSecurityException|RuntimeException invalid){throw new IOException("Owner custody unavailable");}
    }
    private static KeyPair read(KeyStore store,String alias)throws IOException,GeneralSecurityException{
        KeyStore.Entry value=store.getEntry(alias,null);
        if(value==null)return null;
        if(!(value instanceof KeyStore.PrivateKeyEntry))throw new IOException("Unexpected owner custody entry");
        KeyStore.PrivateKeyEntry entry=(KeyStore.PrivateKeyEntry)value;
        byte[] export=entry.getPrivateKey().getEncoded();
        if(export!=null){java.util.Arrays.fill(export,(byte)0);throw new IOException("Owner key is exportable");}
        if(!"EC".equalsIgnoreCase(entry.getPrivateKey().getAlgorithm()))
            throw new IOException("Owner signer is not Keystore restricted");
        return new KeyPair(entry.getCertificate().getPublicKey(),entry.getPrivateKey());
    }
    static synchronized KeyPair find(String vault)throws IOException{
        try{return read(keys(),alias(vault));}
        catch(GeneralSecurityException|RuntimeException invalid){throw new IOException("Owner custody unavailable");}
    }
    static synchronized void install(String vault,CloudOwnerRecovery.Opened verified)throws IOException{
        String alias=alias(vault);
        try{
            KeyStore store=keys();KeyPair current=read(store,alias);
            if(current!=null){
                if(!CloudGrant.fingerprint(current.getPublic()).equals(verified.fingerprint))
                    throw new IOException("Cannot replace a different owner signer");
                return; // resume an interrupted metadata commit for this same signer only
            }
            KeyPair recovered=verified.owner();
            Certificate[] chain={CloudOwnerRecovery.certificate(recovered)};
            store.setEntry(alias,new KeyStore.PrivateKeyEntry(recovered.getPrivate(),chain),
                new KeyProtection.Builder(KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256).build());
            KeyPair check=read(store,alias);
            if(check==null||!CloudGrant.fingerprint(check.getPublic()).equals(verified.fingerprint))
                throw new IOException("Owner restore did not enter custody");
            byte[] challenge=new byte[32];new SecureRandom().nextBytes(challenge);
            Signature verify=Signature.getInstance("SHA256withECDSA");verify.initSign(check.getPrivate());verify.update(challenge);
            byte[] proof=verify.sign();verify.initVerify(recovered.getPublic());verify.update(challenge);
            if(!verify.verify(proof))throw new IOException("Keystore cannot sign with recovered owner key");
        }catch(GeneralSecurityException|RuntimeException invalid){throw new IOException("Owner key import unavailable on this device");}
    }
}
