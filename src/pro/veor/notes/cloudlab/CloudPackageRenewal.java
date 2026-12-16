package pro.veor.notes.cloudlab;

import java.io.IOException;
import java.security.PublicKey;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import javax.net.SocketFactory;
import okhttp3.Dns;
import static pro.veor.notes.cloudlab.CloudPackages.require;

/** One authenticated, read-only control object for the opted-in device.
 * This is not a storage permit, a new credential or publisher authority. */
public final class CloudPackageRenewal implements AutoCloseable {
    private static final long EARLY_MS=24L*60*60*1000;
    private static final String PREFIX="space-control/v3/package-renewal/";
    private final S3Https https;
    private final Request request;
    private final BooleanSupplier active;
    private final LongSupplier now;

    static final class Request {
        final CloudPackageCohort.Verified current;
        final CloudAdmission.Scope provider;
        final String key;
        final long expires;
        private Request(CloudPackageCohort.Verified current,String key){
            this.current=current;this.provider=current.existing.scope;this.key=key;
            long deadline=Math.min(current.existing.generationExpires,current.grant.expiresAt);
            for(CloudPackages.Permit p:current.permits.values())deadline=Math.min(p.expires,deadline);
            expires=deadline;
        }
        boolean due(long now){
            if(now<current.existing.issuedAt||now>=expires||expires-now>EARLY_MS)return false;
            long hardLimit=Math.min(current.existing.generationExpires,current.grant.expiresAt);
            for(CloudPackages.Permit permit:current.permits.values())
                if(!permit.active(now)||permit.expires>=hardLimit)return false;
            return true;
        }
        boolean credential(String access){
            if(access==null)return false;
            try{
                CloudAdmission.Scope candidate=new CloudAdmission.Scope(provider.namespace,provider.bucket,provider.vault,access,provider.roster,provider.role);
                return candidate.hf&&provider.access.equals(candidate.access);
            }catch(IllegalArgumentException denied){return false;}
        }
    }

    /** Provisioning metadata only. Null is deliberate legacy opt-out. This
     * address needs a separate trusted publisher using signed cohort bytes. */
    public static String publicationKey(CloudPackageCohort.Verified admitted)throws IOException{
        require(admitted!=null);
        if(admitted.owner.deliveryProof.isEmpty())return null;
        CloudAdmission.Scope scope=admitted.existing.scope;
        require(admitted.owner.deliveryProof.equals(admitted.existing.identity)&&scope.hf&&
            admitted.grant.member.matches("[0-9a-f]{32}"));
        return PREFIX+scope.vault+"/"+admitted.grant.member+"/"+admitted.existing.identity+"/"+admitted.owner.identity;
    }
    static Request due(CloudPackageCohort.Verified admitted,long now)throws IOException{
        String key=publicationKey(admitted);
        if(key==null)return null;
        Request next=new Request(admitted,key);
        return next.due(now)?next:null;
    }

    public static boolean dueAt(CloudPackageCohort.Verified admitted,long now)throws IOException{return due(admitted,now)!=null;}

    public static final class Update {
        private final CloudPackageCohort.Verified before,after;
        private final byte[] raw;
        private Update(CloudPackageCohort.Verified before,CloudPackageCohort.Verified after,byte[] raw){
            this.before=before;this.after=after;this.raw=raw;
        }
        public boolean replaces(CloudPackageCohort.Verified current,long now)throws IOException{
            return current!=null&&before.owner.identity.equals(current.owner.identity)&&before.revision.equals(current.revision)&&
                before.existing.identity.equals(current.existing.identity)&&due(current,now)!=null;
        }
        public String revision(){return after.revision;}
        public byte[] snapshot(){return raw.clone();}
    }

    /** No network on legacy, opted-out, not-yet-due or expired authorizations.
     * Caller still owns the Android route and cancellation lease. */
    public static CloudPackageRenewal connect(CloudPackageCohort.Verified admitted,String access,byte[] secret,
                                               SocketFactory route,Dns dns,BooleanSupplier active)throws IOException{
        require(active!=null);
        Request next=due(admitted,System.currentTimeMillis());
        if(next==null)return null;
        CloudIndex.guard(active);
        return new CloudPackageRenewal(S3Https.renewal(next,access,secret,route,dns),next,active,System::currentTimeMillis);
    }
    CloudPackageRenewal(S3Https https,Request request,BooleanSupplier active,LongSupplier now)throws IOException{
        require(https!=null&&https.renewalScope(request)&&active!=null&&now!=null);
        this.https=https;this.request=request;this.active=active;this.now=now;
    }
    private boolean live(){return !Thread.currentThread().isInterrupted()&&active.getAsBoolean()&&request.due(now.getAsLong());}

    /** Returns only a strictly newer complete same-cohort revision for local
     * commit. Missing or exact current revision is not a renewal. A caller
     * must still revalidate consent, generation, and durable local floors. */
    public Update fetch(PublicKey independentIssuer)throws IOException{
        CloudIndex.guard(this::live);
        byte[] raw;
        try{raw=https.getRenewal(request,this::live);}
        catch(S3Https.Status absent){
            if(absent.code!=404)throw absent;
            CloudIndex.guard(this::live);return null;
        }
        long checked=now.getAsLong();
        CloudIndex.guard(this::live);
        CloudPackageCohort.Verified next=CloudPackageCohort.verify(raw,request.provider.namespace,request.current.grant,
            request.current.existing,independentIssuer,checked);
        require(next.owner.identity.equals(request.current.owner.identity)&&
            next.permits.keySet().equals(request.current.permits.keySet()));
        if(next.revision.equals(request.current.revision))return null;
        for(Map.Entry<String,CloudPackages.Permit> item:next.permits.entrySet()){
            CloudPackages.Permit before=request.current.permits.get(item.getKey()),after=item.getValue();
            require(after.formats==before.formats&&after.writes==before.writes&&after.issued>before.issued&&after.expires>before.expires);
        }
        CloudIndex.guard(this::live);
        return new Update(request.current,next,raw);
    }
    @Override public void close(){https.close();}
}
