package pro.veor.notes.cloudlab;

import java.io.IOException;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.CloudIndex.guard;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Closed loopback-only transport scope. No production service/origin can be
 * supplied and no V1 object, prefix, LIST, URL or untyped key escapes it. */
final class BundleS3Scope {
    static final String HOST="s3.fixture.test", REGION="ru-central-1", BUCKET="private-fixture";
    static final int MAX_FRAME=128*1024+16;
    enum Kind {
        PACK("pack",17,1024*1024),TABLE("table",45,32*1024),HEAD("head",11,32*1024);
        final String path;
        final int min,max;
        Kind(String path,int min,int max){this.path=path;this.min=min;this.max=max;}
    }
    static final class Address {
        final BundleS3Scope scope;
        final Kind kind;
        final String value,digest;
        private Address(BundleS3Scope scope,Kind kind,String value,String digest){
            this.scope=scope;this.kind=kind;this.value=value;this.digest=digest;
        }
    }
    static final class Backend {
        final String origin,identity;
        private Backend(int port,byte[] stableStoreId){
            origin="https://"+HOST+":"+port;
            identity="fixture/"+hex(hash(text("notes/local-prototype/v2/physical/"+origin+"/"+REGION+"/"+BUCKET+"/"+hex(stableStoreId))));
        }
    }
    /** Stable synthetic store identity is chosen independently of a token/permit and
     * stays fixed for the local server. A new endpoint/store requires a new permit. */
    static Backend backend(int port,byte[] stableStoreId)throws IOException{
        if(port<1024||port>65535||stableStoreId==null||stableStoreId.length!=32)
            throw new IOException("Invalid bundle fixture origin");
        return new Backend(port,stableStoreId);
    }
    final String origin,identity,vault;
    final boolean writable;
    private final String prefix;
    private final long expires;
    private final BooleanSupplier lease,writeLease;
    private BundleS3Scope(Backend backend,BundleWriteV2.Admission admission,BooleanSupplier lease,BooleanSupplier writeLease)throws IOException{
        if(backend==null||admission==null||lease==null||!backend.identity.equals(admission.provider))
            throw new IOException("Bundle transport not admitted");
        identity=backend.identity;origin=backend.origin;vault=admission.roster.vault;prefix=admission.prefix;
        this.lease=lease;this.writeLease=writeLease;writable=writeLease!=null;
        expires=admission.expires;if(writable)writing();else active();
    }
    static BundleS3Scope readFixture(Backend backend,BundleWriteV2.Admission admission,BooleanSupplier lease)throws IOException{
        return new BundleS3Scope(backend,admission,lease,null);
    }
    static BundleS3Scope writeFixture(Backend backend,BundleWriteV2.Admission admission,
                                     BooleanSupplier lease,BooleanSupplier writeLease)throws IOException{
        if(writeLease==null)throw new IOException("Bundle write not admitted");
        return new BundleS3Scope(backend,admission,lease,writeLease);
    }
    void active()throws IOException{
        guard(lease);
        if(System.currentTimeMillis()>=expires)throw new IOException("Bundle transport expired");
    }
    void writing()throws IOException{
        active();
        if(!writable)throw new IOException("Bundle write not admitted");
        guard(writeLease);
    }
    Address address(String exact)throws IOException{
        if(exact!=null&&exact.length()<=192&&exact.startsWith(prefix)){
            for(Kind kind:Kind.values()){
                String start=prefix+kind.path+"/";
                if(exact.startsWith(start)){
                    String digest=exact.substring(start.length());
                    if(digest.matches("[0-9a-f]{64}"))return new Address(this,kind,exact,digest);
                }
            }
        }
        throw new IOException("Bundle object outside scope");
    }
}
