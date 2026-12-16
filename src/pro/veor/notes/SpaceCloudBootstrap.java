package pro.veor.notes;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.*;
import java.security.*;
import pro.veor.notes.cloudlab.CloudEnrollment;

/** One transient Android Keystore recipient per installation. All imports
 * reverify the opaque card, even after permission and confirmation screens. */
final class SpaceCloudBootstrap {
    private static final String RSA="Notes.HF.Enroll.RSA.v1";
    private SpaceCloudBootstrap(){}
    static boolean writerAllowed(Context c){
        return Build.VERSION.SDK_INT>=30&&
           (c.getResources().getConfiguration().uiMode&Configuration.UI_MODE_TYPE_MASK)!=Configuration.UI_MODE_TYPE_TELEVISION&&
           !c.getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)&&
           c.getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN);
    }
    private static KeyStore store()throws GeneralSecurityException,IOException{
        KeyStore s=KeyStore.getInstance("AndroidKeyStore");s.load(null);return s;
    }
    private static KeyPair recipient(boolean create)throws IOException{
        try{
            KeyStore.Entry entry=store().getEntry(RSA,null);
            if(entry instanceof KeyStore.PrivateKeyEntry){
                KeyStore.PrivateKeyEntry pair=(KeyStore.PrivateKeyEntry)entry;
                return new KeyPair(pair.getCertificate().getPublicKey(),pair.getPrivateKey());
            }
            if(!create)throw new IOException("No open enrollment");
            KeyPairGenerator gen=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA,"AndroidKeyStore");
            gen.initialize(new KeyGenParameterSpec.Builder(RSA,KeyProperties.PURPOSE_DECRYPT).setKeySize(2048)
               .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
               .setDigests(KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_SHA1).build());
            return gen.generateKeyPair();
        }catch(GeneralSecurityException|RuntimeException ex){throw new IOException("Keystore unavailable");}
    }
    static synchronized String request(Context app)throws IOException{
        return CloudEnrollment.request(SpaceHub.get(app).self(),SpaceCloudOwnership.deviceKey(true),recipient(true).getPublic());
    }
    static synchronized void cancel()throws IOException{
        try{
            KeyStore keys=store();
            if(keys.containsAlias(RSA))keys.deleteEntry(RSA);
            if(keys.containsAlias(RSA))throw new IOException("Recipient still active");
        }catch(GeneralSecurityException|RuntimeException ex){throw new IOException("Cannot close enrollment");}
    }
    private static CloudEnrollment.Opened open(Context app,String card)throws IOException{
        return CloudEnrollment.open(card,SpaceHub.get(app).self(),SpaceCloudOwnership.deviceKey(false).getPublic(),
                recipient(false),SpaceCloudEvidence.issuer(),System.currentTimeMillis());
    }
    static final class Preview {
        final long allocation,expiresAt;
        Preview(CloudEnrollment.Opened packet){allocation=packet.allocation;expiresAt=packet.expiresAt;}
    }
    static synchronized Preview preview(Context app,String card)throws IOException{
        try(CloudEnrollment.Opened packet=open(app,card)){
            if(packet.allocation>0&&!writerAllowed(app))throw new IOException("Reader only");
            return new Preview(packet);
        }
    }
    static synchronized void importCard(Context app,String card,SpaceCloudConfig.State expected)throws IOException{
        try(CloudEnrollment.Opened packet=open(app,card);
            SpaceCloudRuntime.Profile data=new SpaceCloudRuntime.Profile(packet.namespace,packet.bucket,packet.access,packet.secret,
                packet.seed,packet.allocation>0,true,0,"",packet.expiresAt)){
            if(!SpaceCloudConfig.same(app,expected)||data.writer&&(!writerAllowed(app)||!SpaceAuto.allowed(app)))
                throw new IOException("Permission or profile changed");
            SpaceHub hub=SpaceHub.get(app);
            if(!hub.code().isEmpty()&&!hub.enabled())throw new IOException("Group paused");
            // Consume before committing anything. A power loss can require a new
            // card, never permission to replay or an unintended upload.
            cancel();
            SpaceCloudConfig.save(app,data);
            hub.prepareCloud(data.writer);
            try(SpaceCloudRuntime.Profile fresh=SpaceCloudConfig.open(app,SpaceCloudConfig.state(app),false)){
                SpaceCloudOwnership.accept(app,fresh,packet.invite,packet.ownerPin);
                SpaceCloudEvidence.install(app,fresh,SpaceCloudOwnership.read(app,fresh),new ByteArrayInputStream(packet.proof));
            }
        }
    }
}
