package pro.veor.notes;

import android.content.Context;
import android.net.Network;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Least-privilege boundary between Android scheduling and the cloud engine. */
final class SpaceCloudRuntime {
    static final String ENDPOINT="https://s3.buckets.ru/", REGION="ru-1";
    interface Backend {
        // Explicit read-only verification and estimate. Never start a PUT here.
        Plan inspect(Context app,Profile profile,Cancel cancel)throws IOException;
        // May upload only while the profile gate, cancel and budget remain valid.
        Result sync(Context app,Profile profile,Cancel cancel,boolean mayUpload,long budgetNanos)throws IOException;
    }
    private static volatile Backend provider;
    static synchronized void install(Backend engine){
        if(provider==null&&engine!=null)provider=engine;
    }
    static Backend backend()throws IOException{
        Backend now=provider;
        if(now==null)throw new IOException("Cloud backend unavailable");
        return now;
    }
    private SpaceCloudRuntime(){}

    static final class Profile implements AutoCloseable {
        final String endpoint,region,hf;
        final String bucket,accessKey,vaultId,generation;
        final byte[] secret,recovery;
        final boolean writer,unmetered;
        final long maxBytes,expiresAt;
        Profile(String bucket,String accessKey,byte[] secret,byte[] recovery,boolean writer,boolean unmetered,
                long maxBytes,String generation){
            this(bucket,accessKey,secret,recovery,writer,unmetered,maxBytes,generation,0);
        }
        Profile(String bucket,String accessKey,byte[] secret,byte[] recovery,boolean writer,boolean unmetered,
                long maxBytes,String generation,long expiresAt){
            this("",bucket,accessKey,secret,recovery,writer,unmetered,maxBytes,generation,expiresAt);
        }
        Profile(String hf,String bucket,String accessKey,byte[] secret,byte[] recovery,boolean writer,boolean unmetered,
                long maxBytes,String generation,long expiresAt){
            this.hf=hf;
            endpoint=hf.isEmpty()?ENDPOINT:pro.veor.notes.cloudlab.HfScope.origin(hf);
            region=hf.isEmpty()?REGION:pro.veor.notes.cloudlab.HfScope.REGION;
            if(bucket==null||!bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")||bucket.contains("..")
                ||bucket.matches("[0-9.]+")||accessKey==null||!accessKey.matches("[a-zA-Z0-9_-]{8,128}")
                ||secret==null||secret.length<16||secret.length>256||recovery==null||recovery.length!=32)
                throw new IllegalArgumentException("Invalid cloud profile");
            for(byte b:secret)if(b<33||b>126)throw new IllegalArgumentException("Invalid cloud profile");
            this.bucket=bucket;this.accessKey=accessKey;
            this.secret=secret.clone();this.recovery=recovery.clone();
            this.writer=writer;this.unmetered=unmetered;this.maxBytes=maxBytes;this.generation=generation;
            this.expiresAt=expiresAt;
            vaultId=vaultId(this.recovery);
        }
        static String vaultId(byte[] key){
            try{
                MessageDigest digest=MessageDigest.getInstance("SHA-256");
                digest.update("notes-bucket-vault-v1:".getBytes(StandardCharsets.US_ASCII));
                byte[] hash=digest.digest(key);
                try{return SpaceCode.hex(Arrays.copyOf(hash,16));}
                finally{Arrays.fill(hash,(byte)0);}
            }catch(NoSuchAlgorithmException impossible){throw new AssertionError();}
        }
        @Override public void close(){Arrays.fill(secret,(byte)0);Arrays.fill(recovery,(byte)0);}
    }
    static final class Plan {
        final int localFiles,verified;
        final long localBytes,remoteBytes,retainedBillable,additionalCeiling,allocation,readyUntil,deviceReserved,deviceMinimum;
        final String proof;
        final boolean canWrite,exact;
        Plan(int localFiles,long localBytes,long remoteBytes,int verified,boolean canWrite,boolean exact){
            // Compatibility for observations/jobs; never mint write consent.
            this(localFiles,localBytes,remoteBytes,verified,null);
        }
        Plan(int localFiles,long localBytes,long remoteBytes,int verified,pro.veor.notes.cloudlab.CloudAdmission.Plan attested){
            this.localFiles=Math.max(0,localFiles);this.verified=Math.max(0,verified);
            this.localBytes=Math.max(-1,localBytes);this.remoteBytes=Math.max(-1,remoteBytes);
            retainedBillable=attested==null?-1:attested.retainedBillable;
            additionalCeiling=attested==null?-1:attested.additionalCeiling;
            allocation=attested==null?0:attested.allocation;
            readyUntil=attested==null?0:attested.checkedUntil;
            deviceReserved=attested==null?-1:attested.deviceReserved;
            deviceMinimum=attested==null?-1:attested.deviceMinimum;
            proof=attested==null?"":attested.proof;
            exact=retainedBillable>=0&&additionalCeiling>=0&&deviceMinimum>=0&&this.localBytes>=0&&this.remoteBytes>=0;
            canWrite=exact&&attested!=null&&attested.ready&&attested.originalBytes==this.localBytes;
        }
    }
    enum Outcome { DONE,CONTINUE,LOW_SPACE,OVER_LIMIT,WAIT,BLOCKED }
    // Closed list only: never store exceptions, provider responses, paths
    // or network/credential identifiers in a user-facing diagnostic.
    enum WaitReason {
        GENERAL,SYSTEM,NETWORK,DEADLINE,CATALOG,ORIGINALS,COPY,SERVER,THROTTLED,TIMEOUT,
        HOST_LOOKUP,CONNECTION,SECURE_CONNECTION,TRANSFER,RESPONSE,HTTP_REJECTED,
        TIMEOUT_OPEN,TIMEOUT_UPLOAD,TIMEOUT_VERIFY,TIMEOUT_CATALOG,TIMEOUT_READ,TIMEOUT_HTTP
    }
    static final class Result {
        final Outcome outcome;
        final Plan plan; // Optional latest verified metrics; never optimistic.
        Result(Outcome outcome,Plan plan){this.outcome=outcome;this.plan=plan;}
    }

    /** Non-transient result, never copied from server error text. */
    static final class Blocked extends IOException{
        enum Reason { ACCESS,TRUST }
        final Reason reason;
        Blocked(Reason reason){super("Cloud work not authorized");this.reason=reason;}
    }
    static final class Progress {
        final int complete,total;
        final long operationBytes;
        Progress(int complete,int total,long operationBytes){
            this.complete=Math.max(0,complete);this.total=Math.max(this.complete,total);
            this.operationBytes=Math.max(0,operationBytes);
        }
    }

    static final class Cancel implements BooleanSupplier,AutoCloseable {
        final Network network; // Bind S3 socket factory AND DNS to this Android route.
        final pro.veor.notes.cloudlab.CloudDiagnostic diagnostic=new pro.veor.notes.cloudlab.CloudDiagnostic();
        private volatile WaitReason phase=WaitReason.GENERAL;
        private boolean refreshCatalog;
        private boolean singleBulkTransfer,tinyBursts,bulkLookahead;
        private pro.veor.notes.cloudlab.CloudTransport.BulkRecovery progressingBulkRecovery;
        private java.util.function.BooleanSupplier bufferedWriteProbe;
        void enableBufferedWriteProbe(java.util.function.BooleanSupplier allowance){bufferedWriteProbe=allowance;singleBulkTransfer();}
        java.util.function.BooleanSupplier bufferedWriteProbe(){return bufferedWriteProbe;}
        void enableProgressingBulkRecovery(pro.veor.notes.cloudlab.CloudTransport.BulkRecovery allowance){
            progressingBulkRecovery=allowance;singleBulkTransfer();
        }
        pro.veor.notes.cloudlab.CloudTransport.BulkRecovery progressingBulkRecovery(){return progressingBulkRecovery;}
        boolean useProgressingBulkRecovery(){return progressingBulkRecovery!=null;}
        void singleBulkTransfer(){singleBulkTransfer=true;}
        boolean useSingleBulkTransfer(){return singleBulkTransfer;}
        void enableTinyBursts(){tinyBursts=true;}
        boolean useTinyBursts(){return tinyBursts&&!singleBulkTransfer;}
        void enableBulkLookahead(){bulkLookahead=true;}
        boolean useBulkLookahead(){return bulkLookahead;}
        void requireFreshCatalog(){refreshCatalog=true;}
        boolean refreshCatalog(){return refreshCatalog;}
        void phase(WaitReason reason){phase=reason;}
        WaitReason phase(){return phase;}
        private final AtomicBoolean stopped=new AtomicBoolean();
        private final BooleanSupplier admitted,jobRoute;
        private final boolean jobUnmetered;
        private final Consumer<Progress> progress;
        private final Set<Runnable> watchers=ConcurrentHashMap.newKeySet();
        Cancel(BooleanSupplier admitted){this(admitted,ignored->{});}
        Cancel(BooleanSupplier admitted,Consumer<Progress> progress){this(admitted,progress,null);}
        Cancel(BooleanSupplier admitted,Consumer<Progress> progress,Network network){
            this(admitted,progress,network,false,null);
        }
        Cancel(BooleanSupplier admitted,Consumer<Progress> progress,Network network,
               boolean jobUnmetered,BooleanSupplier jobRoute){
            this.admitted=admitted;this.progress=progress;this.network=network;
            this.jobUnmetered=jobUnmetered;this.jobRoute=jobRoute;
        }
        void report(Progress item){if(item!=null&&getAsBoolean())progress.accept(item);}
        private boolean running(){return !stopped.get()&&!Thread.currentThread().isInterrupted();}
        @Override public boolean getAsBoolean(){
            return running()&&admitted.getAsBoolean()&&(jobRoute==null||jobRoute.getAsBoolean());
        }
        // The job's route is always checked live, after local writer checks.
        // For a different metering policy, retain BOTH guards. A plain Cancel
        // does not claim a route check; it still needs the engine fallback.
        boolean writerAllowed(boolean unmetered,BooleanSupplier scope,BooleanSupplier fallback){
            if(jobRoute==null||jobUnmetered!=unmetered)
                return getAsBoolean()&&scope.getAsBoolean()&&running()&&fallback.getAsBoolean()&&running();
            return running()&&admitted.getAsBoolean()&&scope.getAsBoolean()&&running()&&jobRoute.getAsBoolean()&&running();
        }
        boolean stopped(){return stopped.get();}
        boolean isCancelled(){return !getAsBoolean();}
        void throwIfCancelled()throws InterruptedIOException{
            if(isCancelled())throw new InterruptedIOException("Cloud work paused");
        }
        // Expose an immediate cancellation hook (register client::close before
        // opening a response). Drop the hook when the operation has finished.
        Runnable watch(Runnable onCancel){
            if(stopped.get()){safely(onCancel);return ()->{};}
            watchers.add(onCancel);
            if(stopped.get()&&watchers.remove(onCancel))safely(onCancel);
            return ()->watchers.remove(onCancel);
        }
        private static void safely(Runnable r){try{r.run();}catch(RuntimeException ignored){}}
        @Override public void close(){
            if(!stopped.compareAndSet(false,true))return;
            for(Runnable r:watchers)if(watchers.remove(r))safely(r);
        }
    }
}
