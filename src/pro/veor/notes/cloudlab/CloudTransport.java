package pro.veor.notes.cloudlab;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;
import javax.net.SocketFactory;
import okhttp3.Dns;
import java.util.function.BooleanSupplier;

/** One authenticated S3 scope with no destructive verbs. A reader never gets a
 * PUT permission through this API even if a misconfigured key could write. */
public final class CloudTransport implements PackedFiles.Store,CloudIndex.Store,AutoCloseable {
    public static final int BULK_CALL_SECONDS=75, PROGRESSING_BULK_CALL_SECONDS=165;
    public enum TimeoutRequest { LIST, UPLOAD, VERIFY_PACK, GET_OBJECT, GET_RANGE, CDN_READ }
    public enum TimeoutPhase { DNS, CONNECT, TLS, SEND_BODY, RESPONSE_HEADERS, RECEIVE_BODY }
    public enum TimeoutKind { IO_STALL, TOTAL_BUDGET }
    public static final class TimeoutInfo {
        public final TimeoutRequest request;
        public final TimeoutPhase phase;
        public final TimeoutKind kind;
        public final boolean bulk,progressingBody;
        private final boolean bodyStarted;
        TimeoutInfo(TimeoutRequest request,TimeoutPhase phase,TimeoutKind kind,boolean bulk,boolean progressingBody,boolean bodyStarted){
            this.request=request;this.phase=phase;this.kind=kind;this.bulk=bulk;
            this.progressingBody=progressingBody;this.bodyStarted=bodyStarted;
        }
        public boolean eligibleForBufferedWriteProbe(){
            return bulk&&bodyStarted&&request==TimeoutRequest.UPLOAD&&phase==TimeoutPhase.SEND_BODY&&kind==TimeoutKind.IO_STALL;
        }
        public boolean eligibleForProgressingBulkRetry(){
            return bulk&&progressingBody&&kind==TimeoutKind.TOTAL_BUDGET&&
                (request==TimeoutRequest.UPLOAD&&phase==TimeoutPhase.SEND_BODY||
                 (request==TimeoutRequest.VERIFY_PACK||request==TimeoutRequest.CDN_READ)&&phase==TimeoutPhase.RECEIVE_BODY);
        }
    }
    public static TimeoutInfo timeoutInfo(Exception fail){
        return fail instanceof S3Https.Timeout?((S3Https.Timeout)fail).info:null;
    }

    public static CloudDiagnostic.Sample requestDiagnostic(Exception fail){
        return fail instanceof S3Https.Observed?((S3Https.Observed)fail).diagnostic:null;
    }
    public void observe(CloudDiagnostic observer){api.observe(observer);}

    private static final String ENDPOINT="https://s3.buckets.ru/", REGION="ru-1";
    private final String bucket;
    private final S3Https api;
    private final S3Store listing;
    private final CloudLedger budget;
    private final BooleanSupplier active,start,mayWrite;
    private final ThreadLocal<Boolean> tinyWave=new ThreadLocal<>();
    <T> T inTinyWave(TransferWindow.Part<T> part,int slot,BooleanSupplier live)throws IOException{
        tinyWave.set(Boolean.TRUE);
        try{return part.run(slot,live);}
        finally{tinyWave.remove();}
    }

    public CloudTransport(String bucket,String vaultId,String key,byte[] secret,
                          CloudLedger budget,BooleanSupplier active,BooleanSupplier mayWrite){
        this(bucket,vaultId,key,secret,budget,active,mayWrite,null,Dns.SYSTEM);
    }
    public CloudTransport(String bucket,String vaultId,String key,byte[] secret,
                          CloudLedger budget,BooleanSupplier active,BooleanSupplier mayWrite,
                          SocketFactory trafficRoute,Dns boundDns){
        this("",bucket,vaultId,key,secret,budget,active,mayWrite,trafficRoute,boundDns);
    }
    public CloudTransport(String hfNamespace,String bucket,String vaultId,String key,byte[] secret,
                          CloudLedger budget,BooleanSupplier active,BooleanSupplier mayWrite,
                          SocketFactory trafficRoute,Dns boundDns){
        this(hfNamespace,bucket,vaultId,key,secret,budget,active,active,mayWrite,trafficRoute,boundDns);
    }
    public CloudTransport(String hfNamespace,String bucket,String vaultId,String key,byte[] secret,
                          CloudLedger budget,BooleanSupplier active,BooleanSupplier start,BooleanSupplier mayWrite,
                          SocketFactory trafficRoute,Dns boundDns){
        this(bucket,vaultId,client(hfNamespace,bucket,vaultId,key,secret,trafficRoute,boundDns),
            budget,active,start,mayWrite);
    }
    private static S3Https client(String hfNamespace,String bucket,String vaultId,String key,byte[] secret,
                                  SocketFactory trafficRoute,Dns boundDns){
        if(boundDns==null)throw new IllegalArgumentException("DNS required");
        return new S3Https(hfNamespace.isEmpty()?ENDPOINT:HfScope.origin(hfNamespace),
            hfNamespace.isEmpty()?REGION:HfScope.REGION,bucket,vaultId,key,secret,trafficRoute,boundDns);
    }
    // Testable with the existing isolated TLS fixture. Only the private
    // package can provide an already scoped transport client.
    CloudTransport(String bucket,String vaultId,S3Https api,CloudLedger budget,
                   BooleanSupplier active,BooleanSupplier mayWrite){
        this(bucket,vaultId,api,budget,active,active,mayWrite);
    }
    CloudTransport(String bucket,String vaultId,S3Https api,CloudLedger budget,
                   BooleanSupplier active,BooleanSupplier start,BooleanSupplier mayWrite){
        this.bucket=bucket;this.api=api;
        this.budget=budget;this.active=active;this.start=start;this.mayWrite=mayWrite;
        listing=new S3Store(api,bucket,vaultId);
    }
    // Two files with identical bytes can arrive in the same window. Serialize
    // the whole probe/create/confirm transaction for a shared address, not the
    // transport (which already tracks and cancels four independent calls).
    private final Object[] stripes=new Object[128];
    private synchronized Object stripe(String key){
        int i=key.hashCode()&(stripes.length-1);
        if(stripes[i]==null)stripes[i]=new Object();
        return stripes[i];
    }
    interface SendFence {
        void beforeSend()throws IOException;
        void unsent()throws IOException;
    }
    void admit(String key,byte[] encrypted,BooleanSupplier live)throws IOException{
        admit(key,encrypted,live,null);
    }
    void admit(String key,byte[] encrypted,BooleanSupplier live,SendFence fence)throws IOException{
        final boolean tiny=fence==null&&Boolean.TRUE.equals(tinyWave.get());
        synchronized(stripe(key)){
            boolean written=ImmutablePut.admit(key,encrypted,(object,max)->get(object,max,tiny),
                (object,body)->put(object,body,fence,tiny),live,active);
            if(!tiny&&key.contains("/pack/")){
                requireActive();
                api.verifiedPack(key,encrypted.length);
            }
            if(written&&key.startsWith("space-v1/")&&key.startsWith("pack/",key.indexOf('/',9)+1))
                api.confirmedCopy(encrypted.length);
        }
    }
    void requireActive()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted()||!active.getAsBoolean())throw new InterruptedIOException("Cloud work paused");
    }
    private void requireStart()throws InterruptedIOException{
        requireActive();
        if(start!=active&&!start.getAsBoolean())throw new InterruptedIOException("Cloud work window ended");
    }
    private void requireWriteLease()throws IOException{
        requireStart();
        if(!mayWrite.getAsBoolean()){
            requireStart(); // The same lease can have just reached its soft cutoff.
            throw new IOException("Uploads disabled");
        }
    }
    @Override public byte[] get(String object,int max)throws IOException{return get(object,max,false);}
    private byte[] get(String object,int max,boolean tiny)throws IOException{
        requireStart();
        try{
            byte[] data=api.getBounded(bucket,object,max,tiny);
            requireActive();
            return data;
        }catch(S3Https.Status failure){
            if(failure.code==404){requireActive();return null;}
            throw failure;
        }
    }
    @Override public byte[] range(String object,long offset,int count,long total)throws IOException{
        requireStart();
        byte[] result=api.getRange(bucket,object,offset,count,total);
        requireActive();
        return result;
    }
    @Override public void put(String object,byte[] body)throws IOException{put(object,body,null,false);}
    private void put(String object,byte[] body,SendFence fence,boolean tiny)throws IOException{
        if(tiny&&body.length>S3Https.TINY_PAYLOAD_MAX)throw new IOException("S3 small wave out of bounds");
        if(budget==null)throw new IOException("Uploads disabled");
        requireWriteLease();
        budget.reserve(object,body.length);
        requireWriteLease();
        if(fence!=null){
            try{fence.beforeSend();requireWriteLease();}
            catch(IOException notSent){
                try{fence.unsent();}catch(IOException durable){notSent.addSuppressed(durable);}
                throw notSent;
            }
        }
        if(tiny)api.putObject(bucket,object,body,true);
        else api.putObject(bucket,object,body,fence);
        requireActive();
    }
    @Override public List<String> list(String prefix,int max)throws IOException{
        List<String> result=listing.list(prefix,max,this::requireStart);
        requireActive();
        return result;
    }
    /** Recheck a cached projection on the assigned network. Signed request,
     * validated TLS response. No key, object data or cursor is retained. */
    public void requireAccess(java.security.PublicKey signer)throws IOException{
        requireStart();
        api.listObjectsV2(bucket,listing.namespace+"catalog/"+CloudIndex.pin(signer)+"/",null,1);
        requireActive();
    }
    public enum TemporaryFailure {
        SERVER, THROTTLED, TIMEOUT, HOST_LOOKUP, CONNECTION, SECURE_CONNECTION, TRANSFER, RESPONSE, HTTP_REJECTED
    }
    public static TemporaryFailure temporaryFailure(Exception fail){
        if(fail instanceof S3Https.Timeout)return TemporaryFailure.TIMEOUT;
        if(fail instanceof S3Https.RequestFailure)return ((S3Https.RequestFailure)fail).kind;
        if(fail instanceof S3Https.Status){
            int code=((S3Https.Status)fail).code;
            if(code==429)return TemporaryFailure.THROTTLED;
            if(code>=500&&code<=599)return TemporaryFailure.SERVER;
            if(code==408)return TemporaryFailure.TIMEOUT;
            if(code>=400&&code<500&&code!=401&&code!=403&&code!=404)
                return TemporaryFailure.HTTP_REJECTED;
        }
        return null;
    }
    public static boolean invalidAccess(IOException fail){
        return fail instanceof S3Https.Status&&(((S3Https.Status)fail).code==401||((S3Https.Status)fail).code==403);
    }
    /** One exclusive allowance, debited only if the request uses extra time. */
    public interface BulkRecovery {
        interface Ticket {void finished(boolean usedExtraTime,String completedDigest);}
        Ticket acquire();
        default void verified(String digest){}
    }
    /** Bounded PUT + full readback. A slow acknowledged PUT can cross a job
     * boundary before it is verified. Remember only its sealed digest in RAM. */
    public static final class BulkWindow implements BulkRecovery {
        private final long lifetime;
        private final java.util.function.LongSupplier clock;
        private long at,proofAt;
        private int remaining=2;
        private String pending;
        private Ticket active;
        public BulkWindow(long lifetime){this(lifetime,System::nanoTime);}
        BulkWindow(long lifetime,java.util.function.LongSupplier clock){
            this.lifetime=lifetime;this.clock=clock;this.at=clock.getAsLong();
        }
        public synchronized boolean current(){return clock.getAsLong()-at<lifetime;}
        public synchronized boolean available(){return current()&&remaining>0&&active==null;}
        @Override public synchronized Ticket acquire(){
            if(active!=null)return null;
            // Do not let an ordinary request after expiry confirm an old ACK.
            if(!available()){pending=null;return null;}
            return active=new Ticket(){
                @Override public void finished(boolean used,String completedDigest){
                    synchronized(BulkWindow.this){
                        if(active!=this)return;
                        active=null;
                        if(used){remaining--;pending=completedDigest;}
                        if(pending!=null&&pending.equals(completedDigest))proofAt=clock.getAsLong();
                    }
                }
            };
        }
        @Override public synchronized void verified(String digest){
            // Only ImmutablePut's exact comparison can confirm the same bulk
            // object. A fast probe, error, ACK or unrelated file cannot renew.
            // An admitted call may itself cross the old deadline. Only its
            // fresh result may earn time, never an old ACK replayed later.
            long now=clock.getAsLong();
            boolean fresh=now-at<lifetime||(proofAt-at>=lifetime&&now-proofAt<lifetime);
            if(fresh&&active==null&&pending!=null&&pending.equals(digest)){
                pending=null;remaining=2;at=now;
            }
        }
    }
    /** Enable only inside an already admitted single-lane writer retry lease. */
    public void enableProgressingBulkRecovery(BulkRecovery allowance){api.enableProgressingBulkRecovery(allowance);}
    public void enableBufferedWriteProbe(BooleanSupplier allowance){api.enableBufferedWriteProbe(allowance);}
    @Override public void close(){api.close();}
}
