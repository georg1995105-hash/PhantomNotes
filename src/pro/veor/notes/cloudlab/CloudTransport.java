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
    private static final String ENDPOINT="https://s3.buckets.ru/", REGION="ru-1";
    private final String bucket;
    private final S3Https api;
    private final S3Store listing;
    private final CloudLedger budget;
    private final BooleanSupplier active,mayWrite;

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
        this(bucket,vaultId,client(hfNamespace,bucket,vaultId,key,secret,trafficRoute,boundDns),
            budget,active,mayWrite);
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
        this.bucket=bucket;this.api=api;
        this.budget=budget;this.active=active;this.mayWrite=mayWrite;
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
    void admit(String key,byte[] encrypted,BooleanSupplier live)throws IOException{
        synchronized(stripe(key)){ImmutablePut.admit(key,encrypted,this::get,this::put,live);}
    }
    private void requireActive()throws InterruptedIOException{
        if(!active.getAsBoolean())throw new InterruptedIOException("Cloud work paused");
    }
    private void requireWriteLease()throws IOException{
        requireActive();
        if(!mayWrite.getAsBoolean()){
            requireActive(); // The same lease can have just reached its soft cutoff.
            throw new IOException("Uploads disabled");
        }
    }
    @Override public byte[] get(String object,int max)throws IOException{
        requireActive();
        try{
            byte[] data=api.getBounded(bucket,object,max);
            requireActive();
            return data;
        }catch(S3Https.Status failure){
            if(failure.code==404)return null;
            throw failure;
        }
    }
    @Override public byte[] range(String object,long offset,int count,long total)throws IOException{
        requireActive();
        byte[] result=api.getRange(bucket,object,offset,count,total);
        requireActive();
        return result;
    }
    @Override public void put(String object,byte[] body)throws IOException{
        if(budget==null)throw new IOException("Uploads disabled");
        requireWriteLease();
        budget.reserve(object,body.length);
        requireWriteLease();
        api.putObject(bucket,object,body);
    }
    @Override public List<String> list(String prefix,int max)throws IOException{
        requireActive();
        List<String> result=listing.list(prefix,max);
        requireActive();
        return result;
    }
    /** Recheck a cached projection on the assigned network. Signed request,
     * validated TLS response. No key, object data or cursor is retained. */
    public void requireAccess(java.security.PublicKey signer)throws IOException{
        requireActive();
        api.listObjectsV2(bucket,listing.namespace+"catalog/"+CloudIndex.pin(signer)+"/",null,1);
        requireActive();
    }
    public enum TemporaryFailure { SERVER, THROTTLED, TIMEOUT }
    public static TemporaryFailure temporaryFailure(Exception fail){
        if(fail instanceof S3Https.Timeout)return TemporaryFailure.TIMEOUT;
        if(fail instanceof S3Https.Status){
            int code=((S3Https.Status)fail).code;
            if(code==429)return TemporaryFailure.THROTTLED;
            if(code>=500&&code<=599)return TemporaryFailure.SERVER;
        }
        return null;
    }
    public static boolean invalidAccess(IOException fail){
        return fail instanceof S3Https.Status&&(((S3Https.Status)fail).code==401||((S3Https.Status)fail).code==403);
    }
    @Override public void close(){api.close();}
}
