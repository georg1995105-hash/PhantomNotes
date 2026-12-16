package pro.veor.notes.cloudlab;

import java.io.IOException;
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
        this.bucket=bucket;
        this.budget=budget;this.active=active;this.mayWrite=mayWrite;
        if(boundDns==null)throw new IllegalArgumentException("DNS required");
        api=new S3Https(hfNamespace.isEmpty()?ENDPOINT:HfScope.origin(hfNamespace),
            hfNamespace.isEmpty()?REGION:HfScope.REGION,bucket,vaultId,key,secret,trafficRoute,boundDns);
        listing=new S3Store(api,bucket,vaultId);
    }
    @Override public byte[] get(String object,int max)throws IOException{
        if(!active.getAsBoolean())throw new IOException("Cloud is disabled");
        try{
            byte[] data=api.getBounded(bucket,object,max);
            if(!active.getAsBoolean())throw new IOException("Cloud is disabled");
            return data;
        }catch(S3Https.Status failure){
            if(failure.code==404)return null;
            throw failure;
        }
    }
    @Override public byte[] range(String object,long offset,int count,long total)throws IOException{
        if(!active.getAsBoolean())throw new IOException("Cloud is disabled");
        byte[] result=api.getRange(bucket,object,offset,count,total);
        if(!active.getAsBoolean())throw new IOException("Cloud is disabled");
        return result;
    }
    @Override public void put(String object,byte[] body)throws IOException{
        if(budget==null||!active.getAsBoolean()||!mayWrite.getAsBoolean())throw new IOException("Uploads disabled");
        budget.reserve(object,body.length);
        if(!active.getAsBoolean()||!mayWrite.getAsBoolean())throw new IOException("Uploads paused");
        api.putObject(bucket,object,body);
    }
    @Override public List<String> list(String prefix,int max)throws IOException{
        if(!active.getAsBoolean())throw new IOException("Cloud is disabled");
        List<String> result=listing.list(prefix,max);
        if(!active.getAsBoolean())throw new IOException("Cloud is disabled");
        return result;
    }
    /** Recheck a cached projection on the assigned network. Signed request,
     * validated TLS response. No key, object data or cursor is retained. */
    public void requireAccess(java.security.PublicKey signer)throws IOException{
        if(!active.getAsBoolean())throw new IOException("Cloud is disabled");
        api.listObjectsV2(bucket,listing.namespace+"catalog/"+CloudIndex.pin(signer)+"/",null,1);
        if(!active.getAsBoolean())throw new IOException("Cloud is disabled");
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
