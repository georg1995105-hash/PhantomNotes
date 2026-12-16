package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import pro.veor.notes.cloudlab.CloudAdmission;

/** No passwords in preferences, intents, QR, process state bundles or backups. */
final class SpaceCloudConfig {
    private static final String METADATA="notes-cloud-state-v1";
    private static final String ALIAS="Notes.Cloud.Grant.v1";
    private static final String ANDROID="AndroidKeyStore";
    private static final int MAGIC=0x4e434c31, IV_LENGTH=12, MAX_PAYLOAD=4096;
    static final int MAX_RETRIES=4;
    static final long GIB=1024L*1024*1024,MAX_LIMIT=16384*GIB;
    enum Status { NEVER,READY,SCHEDULED,SYNCING,DONE,WAIT,LOW_SPACE,OVER_LIMIT,BLOCKED,UNAUTHORIZED,PAUSED }
    private SpaceCloudConfig(){}

    static final class State {
        final String id,generation,bucket,proof,approvedGeneration,automaticEpoch;
        final CloudAdmission.Approval approval;
        final boolean enabled,writer,unmetered,confirmed,writeReady,exact,held,viewerOnly,automatic;
        final long limit,localBytes,remoteBytes,checked,expiresAt,transferred;
        final long retainedBillable,additionalCeiling,allocation,readyUntil,deviceReserved,deviceMinimum;
        final int localFiles,verified,failures,completed,pendingTotal;
        final Status status;
        final SpaceCloudRuntime.WaitReason waitReason;
        State(SharedPreferences p){
            id=p.getString("profile","");
            generation=p.getString("generation","");
            automatic=p.getBoolean("automatic-sync",true);
            automaticEpoch=p.getString("automatic-epoch","");
            bucket=p.getString("bucket","");
            writer=p.getBoolean("writer",false);
            viewerOnly=p.getBoolean("viewer-only",false);
            unmetered=p.getBoolean("unmetered",true);
            confirmed=p.getBoolean("checked-access",false);
            retainedBillable=p.getLong("retained-billable",-1);
            additionalCeiling=p.getLong("additional-ceiling",-1);
            allocation=p.getLong("assigned-bytes",0);
            deviceReserved=p.getLong("writer-reserved",-1);
            deviceMinimum=p.getLong("writer-minimum",-1);
            readyUntil=p.getLong("quote-until",0);
            proof=p.getString("provider-proof","");
            writeReady=p.getBoolean("write-ready",false)&&CloudAdmission.freshQuote(readyUntil,System.currentTimeMillis())&&
                proof.matches("[0-9a-f]{64}");
            approvedGeneration=p.getString("approved-generation","");
            approval=new CloudAdmission.Approval(p.getString("approved-proof",""),p.getLong("approved-at",-1),
                p.getLong("approved-limit",-1),p.getLong("approved-allocation",-1));
            exact=p.getBoolean("plan-exact",false);
            limit=p.getLong("limit",0);
            localBytes=p.getLong("local-bytes",-1);remoteBytes=p.getLong("remote-bytes",-1);
            checked=p.getLong("checked-time",0);localFiles=p.getInt("local-files",0);
            verified=p.getInt("verified-count",0);
            expiresAt=p.getLong("expires-at",0);
            held=p.getBoolean("hold",false);failures=p.getInt("failure-count",0);
            completed=p.getInt("progress-complete",0);pendingTotal=p.getInt("progress-total",0);
            transferred=p.getLong("progress-bytes",0);
            enabled=hasProfile()&&confirmed&&p.getBoolean("enabled",false)
                    &&(!writer||viewerOnly&&limit==0||limit>0&&limit<=MAX_LIMIT);
            Status value;
            try{value=Status.valueOf(p.getString("status","NEVER"));}
            catch(IllegalArgumentException fail){value=Status.NEVER;}
            status=value;
            SpaceCloudRuntime.WaitReason reason=SpaceCloudRuntime.WaitReason.GENERAL;
            if(status==Status.WAIT||status==Status.BLOCKED)try{
                reason=SpaceCloudRuntime.WaitReason.valueOf(p.getString("wait-reason","GENERAL"));
            }catch(IllegalArgumentException ignored){}
            waitReason=reason;
        }
        boolean pausedWriter(){
            return !enabled&&status==Status.PAUSED&&confirmed&&writer&&!viewerOnly&&!held&&!expired()&&limit>0&&
                !approvedGeneration.isEmpty()&&!proof.isEmpty();
        }
        boolean expired(){return expiresAt<=System.currentTimeMillis();}
        boolean hasProfile(){return id.matches("[0-9a-f]{32}")&&generation.matches("[0-9a-f]{32}");}
    }
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences(METADATA,Context.MODE_PRIVATE);}
    static State state(Context c){return new State(prefs(c));}
    static void listen(Context c,SharedPreferences.OnSharedPreferenceChangeListener listener){
        prefs(c).registerOnSharedPreferenceChangeListener(listener);
    }
    static void unlisten(Context c,SharedPreferences.OnSharedPreferenceChangeListener listener){
        prefs(c).unregisterOnSharedPreferenceChangeListener(listener);
    }
    static boolean same(Context c,State expected){return state(c).generation.equals(expected.generation);}
    static boolean active(Context c,State expected){
        State now=state(c);
        return now.enabled&&!now.expired()&&now.generation.equals(expected.generation);
    }
    static boolean canBatch(Context c,State expected){return eligible(state(c),expected);}
    private static boolean eligible(State now,State expected){
        return now.enabled&&!now.expired()&&!now.held&&now.generation.equals(expected.generation);
    }
    private static boolean currentAutomatic(State now,State expected){
        return now.automatic&&now.automaticEpoch.equals(expected.automaticEpoch)&&now.generation.equals(expected.generation);
    }
    static boolean canAutomaticallyBatch(Context c,State expected){
        State now=state(c);
        return eligible(now,expected)&&currentAutomatic(now,expected);
    }
    static boolean canContinueVisible(Context c,State expected){
        State now=state(c);
        return !now.automatic&&now.automaticEpoch.equals(expected.automaticEpoch)&&eligible(now,expected);
    }
    static synchronized boolean setAutomatic(Context c,State expected,boolean enabled)throws IOException{
        State now=state(c);
        if(!now.hasProfile()||!now.generation.equals(expected.generation)||!now.automaticEpoch.equals(expected.automaticEpoch))
            return false;
        if(now.automatic!=enabled)
            commit(prefs(c).edit().putBoolean("automatic-sync",enabled).putString("automatic-epoch",SpaceCode.id()));
        SpaceCloudJobs.automaticChanged(c);
        return true;
    }
    private static SharedPreferences.Editor clearProfile(Context c){
        // This is a per-installation preference, not part of a provider grant.
        // Reconnecting later must never silently opt a manual-only user in.
        State old=state(c);
        return prefs(c).edit().clear().putBoolean("automatic-sync",old.automatic).putString("automatic-epoch",old.automaticEpoch);
    }
    static boolean writerApproved(State now,String generation,long limit,long allocation,CloudAdmission.Proof proof,long at){
        return now.enabled&&now.writer&&!now.viewerOnly&&!now.held&&at<now.expiresAt&&
            now.generation.equals(generation)&&now.approvedGeneration.equals(generation)&&now.limit==limit&&
            now.approval.permits(proof,limit,allocation,at);
    }
    private static void commit(SharedPreferences.Editor write)throws IOException{
        if(!write.commit())throw new IOException("Cloud settings not saved");
    }
    private static AtomicFile grant(Context c){
        return new AtomicFile(new File(c.getNoBackupFilesDir(),"notes-cloud-grant-v1"));
    }
    private static KeyStore keys()throws GeneralSecurityException,IOException{
        KeyStore ks=KeyStore.getInstance(ANDROID);ks.load(null);return ks;
    }
    private static SecretKey key(boolean create)throws GeneralSecurityException,IOException{
        java.security.Key value=keys().getKey(ALIAS,null);
        if(value instanceof SecretKey)return (SecretKey)value;
        if(!create)throw new GeneralSecurityException("Cloud key unavailable");
        KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,ANDROID);
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).setKeySize(256).build());
        return generator.generateKey();
    }
    private static byte[] aad(String id){
        return ("notes-cloud-credential-v1:"+id).getBytes(StandardCharsets.US_ASCII);
    }
    private static final class Wipe extends ByteArrayOutputStream {
        @Override public void close(){Arrays.fill(buf,(byte)0);reset();}
    }
    static synchronized void save(Context c,SpaceCloudRuntime.Profile supplied)throws IOException{
        // Revoke prior in-process authority before replacing anything; an app
        // crash here leaves the old profile paused, never secretly active.
        pause(c);
        SpaceCloudJobs.cancel(c);
        String id=SpaceCode.id();
        AtomicFile file=grant(c);FileOutputStream stream=null;
        byte[] raw=null;
        try(Wipe buffer=new Wipe();DataOutputStream out=new DataOutputStream(buffer)){
            if(supplied.expiresAt<=System.currentTimeMillis())throw new IOException("Cloud grant expired");
            out.writeUTF(supplied.bucket);out.writeUTF(supplied.accessKey);out.writeBoolean(supplied.writer);
            out.writeLong(supplied.expiresAt);out.writeShort(supplied.secret.length);out.write(supplied.secret);out.write(supplied.recovery);out.writeUTF(supplied.hf);
            out.flush();raw=buffer.toByteArray();
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key(true));cipher.updateAAD(aad(id));
            byte[] iv=cipher.getIV(),encrypted=cipher.doFinal(raw);
            if(iv.length!=IV_LENGTH||encrypted.length>MAX_PAYLOAD)throw new GeneralSecurityException();
            stream=file.startWrite();
            DataOutputStream data=new DataOutputStream(stream);
            data.writeInt(MAGIC);data.write(iv);data.writeInt(encrypted.length);data.write(encrypted);data.flush();
            file.finishWrite(stream);stream=null;
            commit(clearProfile(c).putString("profile",id).putString("generation",SpaceCode.id())
                    .putString("bucket",supplied.bucket).putBoolean("writer",supplied.writer)
                    .putLong("expires-at",supplied.expiresAt).putString("status",Status.NEVER.name()));
        }catch(GeneralSecurityException|RuntimeException e){throw new IOException("Cloud credential storage unavailable");}
        finally{
            if(raw!=null)Arrays.fill(raw,(byte)0);
            if(stream!=null)file.failWrite(stream);
        }
    }
    static synchronized SpaceCloudRuntime.Profile open(Context c,State expected,boolean mustBeEnabled)throws IOException{
        if(!expected.hasProfile()||expected.expired()||!same(c,expected)||mustBeEnabled&&!active(c,expected))
            throw new IOException("Cloud profile paused or changed");
        byte[] plaintext=null,secret=null,recovery=null;
        try(DataInputStream data=new DataInputStream(grant(c).openRead())){
            if(data.readInt()!=MAGIC)throw new IOException();
            byte[] iv=new byte[IV_LENGTH];data.readFully(iv);
            int length=data.readInt();
            if(length<16||length>MAX_PAYLOAD)throw new IOException();
            byte[] ciphertext=new byte[length];data.readFully(ciphertext);
            if(data.read()!=-1)throw new IOException();
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,iv));cipher.updateAAD(aad(expected.id));
            plaintext=cipher.doFinal(ciphertext);
            try(DataInputStream plain=new DataInputStream(new ByteArrayInputStream(plaintext))){
                String bucket=plain.readUTF(),access=plain.readUTF();
                boolean writer=plain.readBoolean();long expiresAt=plain.readLong();
                int n=plain.readUnsignedShort();
                if(n<16||n>256)throw new IOException();
                secret=new byte[n];plain.readFully(secret);
                recovery=new byte[32];plain.readFully(recovery);
                String hf=plain.available()==0?"":plain.readUTF();
                if(plain.read()!=-1||!expected.bucket.equals(bucket)||expected.writer!=writer||expiresAt!=expected.expiresAt)
                    throw new IOException();
                return new SpaceCloudRuntime.Profile(hf,bucket,access,secret,recovery,writer,expected.unmetered,
                    expected.limit,expected.generation,expiresAt);
            }
        }catch(GeneralSecurityException|IOException|RuntimeException e){
            throw new IOException("Stored cloud access unavailable");
        }finally{
            if(plaintext!=null)Arrays.fill(plaintext,(byte)0);
            if(secret!=null)Arrays.fill(secret,(byte)0);
            if(recovery!=null)Arrays.fill(recovery,(byte)0);
        }
    }
    private static SharedPreferences.Editor metrics(SharedPreferences.Editor e,SpaceCloudRuntime.Plan plan){
        if(plan==null)return e;
        if(plan.localBytes>=0)e.putInt("local-files",plan.localFiles).putLong("local-bytes",plan.localBytes);
        if(plan.remoteBytes>=0)e.putLong("remote-bytes",plan.remoteBytes).putInt("verified-count",plan.verified);
        return e;
    }
    static synchronized boolean recordCheck(Context c,State expected,SpaceCloudRuntime.Plan plan)throws IOException{
        if(plan==null||!same(c,expected)||!expected.hasProfile())return false;
        SharedPreferences.Editor e=metrics(prefs(c).edit().putBoolean("checked-access",true),plan)
            .putBoolean("plan-exact",plan.exact).putBoolean("write-ready",plan.canWrite)
            .putLong("checked-time",System.currentTimeMillis()).putLong("quote-until",plan.readyUntil)
            .putLong("retained-billable",plan.retainedBillable).putLong("additional-ceiling",plan.additionalCeiling)
            .putLong("assigned-bytes",plan.allocation).putString("provider-proof",plan.proof)
            .putLong("writer-reserved",plan.deviceReserved).putLong("writer-minimum",plan.deviceMinimum);
        if(!expected.enabled)e.putString("status",Status.READY.name());
        commit(e);return true;
    }
    static synchronized boolean enable(Context c,State expected,long limit,boolean unmetered,
                                       boolean acknowledgedTariff,boolean noExposedGrant)throws IOException{
        return approve(c,expected,limit,unmetered,false,acknowledgedTariff&&noExposedGrant);
    }
    static synchronized boolean enableEnrolled(Context c,State expected,long limit,boolean unmetered)throws IOException{
        // A free private HF deployment does not inherit legacy paid-provider
        // checkboxes. Check the actual signed account/role/identity again.
        try(SpaceCloudRuntime.Profile p=open(c,expected,false)){
            if(p.hf.isEmpty())return false;
            SpaceCloudOwnership.Trust trust=SpaceCloudOwnership.read(c,p);
            CloudAdmission.Proof proof=SpaceCloudEvidence.read(c,p,trust);
            if(SpacePackageEvidence.armed(c,p))SpacePackageEvidence.read(c,p,trust,proof);
            if(!proof.identity.equals(expected.proof)&&p.writer)return false;
            if(p.writer&&(!proof.protectedWriter||!SpaceCloudBootstrap.writerAllowed(c)||!SpaceAuto.allowed(c)||
                !SpaceHub.get(c).cloudOnly()||!SpaceHub.get(c).automatic()||
                limit!=trust.grant.roster.members.get(SpaceHub.get(c).self()).reservedBytes))return false;
            State paused=state(c);
            if(paused.pausedWriter()&&paused.generation.equals(expected.generation)&&paused.limit==limit&&
                paused.approval.permits(proof,limit,paused.allocation,System.currentTimeMillis())){
                // Resume the very same signed grant with its original approval
                // timestamp. Never mint first consent from a stale quote.
                String generation=SpaceCode.id();
                commit(prefs(c).edit().putBoolean("enabled",true).putBoolean("unmetered",unmetered)
                    .putString("generation",generation).putString("approved-generation",generation)
                    .putString("status",Status.SCHEDULED.name()));
                return true;
            }
            return approve(c,expected,limit,unmetered,true,false);
        }
    }
    private static boolean approve(Context c,State expected,long limit,boolean unmetered,
                                   boolean enrolled,boolean legacyConsent)throws IOException{
        State now=state(c);
        if(now.writer&&!SpaceCloudBootstrap.writerAllowed(c))return false;
        if(!now.generation.equals(expected.generation)||!now.hasProfile()||now.expired()||!now.confirmed
            ||now.writer&&(!enrolled&&!legacyConsent||!now.exact||!now.writeReady||limit<=0||limit>MAX_LIMIT||
                          limit>now.allocation||now.deviceMinimum<0||limit<now.deviceMinimum||now.checked!=expected.checked||
                          now.allocation!=expected.allocation||now.readyUntil!=expected.readyUntil||
                          !now.proof.equals(expected.proof)))
            return false;
        // Test the sealed credentials before allowing a persisted schedule.
        try(SpaceCloudRuntime.Profile ignored=open(c,now,false)){
            long approvedAt=System.currentTimeMillis();
            if(now.writer&&!CloudAdmission.freshQuote(now.readyUntil,approvedAt))return false;
            String generation=SpaceCode.id();
            SharedPreferences.Editor change=prefs(c).edit().putBoolean("enabled",true).putBoolean("unmetered",unmetered)
                .putBoolean("viewer-only",!now.writer)
                .putLong("limit",now.writer?limit:0).putString("generation",generation)
                .putBoolean("hold",false).putInt("failure-count",0)
                .putString("status",Status.SCHEDULED.name());
            if(now.writer)change.putString("approved-generation",generation).putString("approved-proof",now.proof)
                .putLong("approved-at",approvedAt).putLong("approved-limit",limit).putLong("approved-allocation",now.allocation);
            commit(change);
        }
        return true;
    }
    static boolean enableViewer(Context c,State expected,boolean unmetered)throws IOException{
        State candidate=state(c);
        if(!candidate.generation.equals(expected.generation)||!candidate.hasProfile()||candidate.expired()||!candidate.confirmed)return false;
        try(SpaceCloudRuntime.Profile p=open(c,candidate,false)){
            SpacePackageEvidence.Admission proof=null;
            if(SpacePackageEvidence.armed(c,p)){
                SpaceCloudOwnership.Trust trust=SpaceCloudOwnership.read(c,p);
                proof=SpacePackageEvidence.read(c,p,trust,SpaceCloudEvidence.read(c,p,trust));
            }
            // Do not grab the ownership lock while holding Config.
            synchronized(SpaceCloudConfig.class){
                if(!same(c,candidate)||candidate.expired()||
                   (proof==null?SpacePackageEvidence.armed(c,p):!SpacePackageEvidence.current(c,p,proof)))return false;
                commit(prefs(c).edit().putBoolean("enabled",true).putBoolean("viewer-only",true).putLong("limit",0)
                    .putBoolean("unmetered",unmetered).putString("generation",SpaceCode.id())
                    .putBoolean("hold",false).putInt("failure-count",0).putString("status",Status.SCHEDULED.name()));
            }
        }
        return true;
    }
    static synchronized void pause(Context c)throws IOException{
        State current=state(c);
        if(current.hasProfile())commit(prefs(c).edit().putBoolean("enabled",false)
            .putString("generation",SpaceCode.id()).putString("status",Status.PAUSED.name()));
    }
    static synchronized void invalidateProof(Context c)throws IOException{
        pause(c);
        commit(prefs(c).edit().remove("provider-proof").remove("approved-proof").remove("approved-generation")
            .remove("checked-access").remove("checked-time").remove("quote-until").remove("write-ready").remove("plan-exact"));
    }
    static synchronized void forget(Context c)throws IOException{
        pause(c);
        commit(clearProfile(c));
        grant(c).delete();
        try{keys().deleteEntry(ALIAS);}
        catch(GeneralSecurityException|RuntimeException e){throw new IOException("Cloud key could not be removed");}
    }
    static synchronized void mark(Context c,State expected,Status status,SpaceCloudRuntime.Plan plan){
        if(!active(c,expected))return;
        SharedPreferences.Editor e=metrics(prefs(c).edit().putString("status",status.name()).remove("wait-reason"),plan);
        if(status==Status.LOW_SPACE||status==Status.OVER_LIMIT){
            // A hold is a control decision, not just status telemetry.
            e.putBoolean("hold",true).commit();
        }else{
            if(status==Status.DONE||status==Status.SCHEDULED)e.putInt("failure-count",0);
            e.apply();
        }
    }
    static synchronized void progress(Context c,State expected,SpaceCloudRuntime.Progress item){
        if(!canBatch(c,expected))return;
        prefs(c).edit().putInt("progress-complete",item.complete).putInt("progress-total",item.total)
            .putLong("progress-bytes",item.operationBytes).apply();
    }
    static synchronized boolean interruptedBatch(Context c,State expected,SpaceCloudRuntime.WaitReason reason){
        if(!canBatch(c,expected))return false;
        return waiting(prefs(c).edit(),reason).commit();
    }
    private static SharedPreferences.Editor waiting(SharedPreferences.Editor editor,SpaceCloudRuntime.WaitReason reason){
        return editor.putString("status",Status.WAIT.name()).putString("wait-reason",reason.name());
    }
    static synchronized boolean transientFailure(Context c,State expected,SpaceCloudRuntime.WaitReason reason){
        if(!canBatch(c,expected))return false;
        int n=Math.min(MAX_RETRIES,state(c).failures+1);
        boolean retry=n<MAX_RETRIES;
        boolean saved=waiting(prefs(c).edit().putInt("failure-count",n).putBoolean("hold",!retry),reason).commit();
        return saved&&retry;
    }
    static synchronized void blocked(Context c,State expected,SpaceCloudRuntime.Blocked.Reason reason){
        if(!active(c,expected))return;
        // Don't keep attempting bad credentials/permission, even after reboot.
        boolean packages=reason==SpaceCloudRuntime.Blocked.Reason.PACKAGES;
        // A missing separate package supplement is not evidence that the
        // older credential or exact budget approval has changed.
        SharedPreferences.Editor blocked=prefs(c).edit().putBoolean("enabled",false)
            .putBoolean("hold",true).putString("generation",SpaceCode.id())
            .putString("status",(reason==SpaceCloudRuntime.Blocked.Reason.ACCESS?Status.UNAUTHORIZED:Status.BLOCKED).name())
            .putString("wait-reason",(packages?SpaceCloudRuntime.WaitReason.PACKAGE_ACCESS:
                SpaceCloudRuntime.WaitReason.GENERAL).name());
        if(!packages)blocked.putBoolean("checked-access",false);
        blocked.commit();
    }
    static synchronized void packageEvidenceRenewed(Context c,State expected){
        State now=state(c);
        if(!same(c,expected)||now.status!=Status.BLOCKED||now.waitReason!=SpaceCloudRuntime.WaitReason.PACKAGE_ACCESS)return;
        // This is local proof repair, not another online check and never
        // automatic resumption of a user-paused or provider-stopped writer.
        prefs(c).edit().putBoolean("hold",false).putInt("failure-count",0)
            .putString("status",Status.PAUSED.name()).remove("wait-reason").commit();
    }
    static synchronized boolean retry(Context c,State expected)throws IOException{
        State s=state(c);
        if(!active(c,expected)||s.status==Status.OVER_LIMIT||s.status==Status.BLOCKED)return false;
        if(!s.held)return true;
        commit(prefs(c).edit().putBoolean("hold",false).putInt("failure-count",0).putString("status",Status.SCHEDULED.name()));
        return true;
    }
}
