package pro.veor.notes;

import android.content.Context;
import java.io.*;
import java.security.PublicKey;
import java.util.Base64;
import pro.veor.notes.cloudlab.CloudAdmission;
import pro.veor.notes.cloudlab.CloudGrant;

/** Offline deployment public key only. Neither this pin nor knowing a bucket
 * is authority; the device must unwrap a fresh signed, scoped card. */
final class SpaceCloudEvidence {
    private static final String RELEASE_ISSUER="MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEEx1twJB8SR5LTv9blhaS1qz2txi3W6Uvpb_d6hdjQcAb2nD5PrCIk3zxKh7snF83bnqmJTLzPQprec7YMWsnlw";
    static boolean configured(){return !RELEASE_ISSUER.isEmpty();}
    static PublicKey issuer()throws IOException{return CloudGrant.publicKey(Base64.getUrlDecoder().decode(RELEASE_ISSUER));}
    private SpaceCloudEvidence(){}
    static final class Receipt {
        final byte[] bytes;
        final CloudAdmission.Proof proof;
        Receipt(byte[] bytes,CloudAdmission.Proof proof){this.bytes=bytes;this.proof=proof;}
    }
    static CloudAdmission.Proof read(Context c,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust)throws IOException {
        return receipt(c,p,trust).proof;
    }
    static Receipt receipt(Context c,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust)throws IOException {
        if(!configured())throw new SpaceCloudRuntime.Blocked(SpaceCloudRuntime.Blocked.Reason.TRUST);
        try(InputStream in=new android.util.AtomicFile(target(c,p)).openRead()){
            byte[] raw=bounded(in);
            return new Receipt(raw,check(new ByteArrayInputStream(raw),p,trust));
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
        SpaceCloudConfig.invalidateProof(c);SpaceCloudJobs.cancel(c);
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
        final CloudAdmission.Scope scope=new CloudAdmission.Scope(p.hf,p.bucket,p.vaultId,p.accessKey,
            trust.grant.roster.fingerprint,p.writer?CloudAdmission.PROTECTED_WRITER:CloudAdmission.READ_ONLY);
        final PublicKey signer=issuer();
        CloudAdmission.Proof proof=CloudAdmission.verify(bounded(in),scope,signer,System.currentTimeMillis());
        CloudAdmission.checkPolicy(trust.grant,proof);
        if(proof.providerManaged&&proof.generationExpires!=p.expiresAt)throw new IOException("Inconsistent grant policy");
        return proof;
    }
    private static byte[] bounded(InputStream in)throws IOException{
        byte[] raw=new byte[4096];int bytes=0;
        for(int n;bytes<raw.length&&(n=in.read(raw,bytes,raw.length-bytes))>0;)bytes+=n;
        if(in.read()!=-1)throw new IOException("Provider proof too large");
        return java.util.Arrays.copyOf(raw,bytes);
    }
}
