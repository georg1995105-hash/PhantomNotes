package pro.veor.notes;

import android.content.Context;
import java.io.*;
import java.security.PublicKey;
import java.util.Base64;
import pro.veor.notes.cloudlab.CloudAdmission;
import pro.veor.notes.cloudlab.CloudGrant;

/** Installation-independent admission signer pin. There is deliberately no
 * acceptance pin/report or import UI in the unpublished candidate. The
 * approved deployment must provision a real signer and a signed scope. */
final class SpaceCloudEvidence {
    private static final String RELEASE_ISSUER="";
    static boolean configured(){return !RELEASE_ISSUER.isEmpty();}
    private SpaceCloudEvidence(){}
    static CloudAdmission.Proof read(Context c,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust)throws IOException {
        if(!configured())throw new SpaceCloudRuntime.Blocked(SpaceCloudRuntime.Blocked.Reason.TRUST);
        try(InputStream in=new android.util.AtomicFile(target(c,p)).openRead()){
            return check(in,p,trust);
        }catch(IOException invalid){throw new SpaceCloudRuntime.Blocked(SpaceCloudRuntime.Blocked.Reason.TRUST);}
    }
    static void install(Context c,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust,InputStream source)throws IOException{
        if(!SpaceCloudEngine.providerAccepted()||!configured()||source==null)throw new IOException("Provider not accepted");
        byte[] raw=bounded(source);
        check(new ByteArrayInputStream(raw),p,trust);
        SpaceCloudConfig.State expected=SpaceCloudConfig.state(c);
        if(!p.generation.equals(expected.generation)||!SpaceCloudOwnership.current(c,trust))throw new IOException("Profile changed");
        // An imported proof is not consent. Cancel the previous generation
        // before any new evidence is accepted by the next explicit check.
        SpaceCloudConfig.pause(c);SpaceCloudJobs.cancel(c);
        android.util.AtomicFile file=new android.util.AtomicFile(target(c,p));
        FileOutputStream out=null;
        try{
            out=file.startWrite();out.write(raw);file.finishWrite(out);out=null;
        }finally{if(out!=null)file.failWrite(out);}
    }
    private static File target(Context app,SpaceCloudRuntime.Profile p){
        return new File(SpaceCloudOwnership.folder(app,p.vaultId),"provider-evidence-v1.bin");
    }
    private static CloudAdmission.Proof check(InputStream in,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust)throws IOException{
        final CloudAdmission.Scope scope=new CloudAdmission.Scope(p.bucket,p.vaultId,p.accessKey,
            trust.grant.roster.fingerprint,p.writer?CloudAdmission.PROTECTED_WRITER:CloudAdmission.READ_ONLY);
        final PublicKey signer=CloudGrant.publicKey(Base64.getUrlDecoder().decode(RELEASE_ISSUER));
        return CloudAdmission.verify(bounded(in),scope,signer,System.currentTimeMillis());
    }
    private static byte[] bounded(InputStream in)throws IOException{
        byte[] raw=new byte[4096];int bytes=0;
        for(int n;bytes<raw.length&&(n=in.read(raw,bytes,raw.length-bytes))>0;)bytes+=n;
        if(in.read()!=-1)throw new IOException("Provider proof too large");
        return java.util.Arrays.copyOf(raw,bytes);
    }
}
