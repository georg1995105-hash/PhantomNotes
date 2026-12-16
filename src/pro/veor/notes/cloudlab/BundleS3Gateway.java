package pro.veor.notes.cloudlab;

import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.security.cert.X509Certificate;
import static pro.veor.notes.cloudlab.CloudIndex.guard;

/** Test-only factory for the exact typed API. The caller must close the
 * individual connection on external revoke to abort already blocked I/O. */
final class BundleS3Gateway {
    private BundleS3Gateway(){}
    static Reader readFixture(BundleS3Scope.Backend backend,BundleWriteV2.Admission capability,String key,byte[] secret,String token,
                              X509Certificate fixtureCertificate,int timeout,Supplier<Instant> clock,
                              BooleanSupplier allowed)throws IOException{
        return new Reader(BundleS3Scope.readFixture(backend,capability,allowed),key,secret,token,fixtureCertificate,timeout,clock);
    }
    static Writer writeFixture(BundleS3Scope.Backend backend,BundleWriteV2.Admission capability,String key,byte[] secret,String token,
                               X509Certificate fixtureCertificate,int timeout,Supplier<Instant> clock,
                               BooleanSupplier allowed,BooleanSupplier writeLease)throws IOException{
        return new Writer(BundleS3Scope.writeFixture(backend,capability,allowed,writeLease),key,secret,token,fixtureCertificate,timeout,clock);
    }
    static class Reader implements BundleReadV2.ReadStore {
        private final BundleS3Scope scope;
        private final S3Https https;
        private final AtomicBoolean closed=new AtomicBoolean();
        private Reader(BundleS3Scope scope,String key,byte[] secret,String token,X509Certificate fixtureCertificate,
                       int timeout,Supplier<Instant> clock)throws IOException{
            this.scope=scope;
            https=S3Https.loopbackBundle(scope,key,secret,token,fixtureCertificate,timeout,clock);
        }
        private void live()throws IOException{
            guard(()->!closed.get());scope.active();
        }
        @Override public final byte[] get(String exactAddress,int max)throws IOException{
            live();BundleS3Scope.Address target=scope.address(exactAddress);
            try{
                byte[] result=https.getBundle(target,max);
                return stillLive(result);
            }catch(S3Https.Status status){
                live();
                if(status.code==404)return null; // Only the directly authenticated origin may assert absence.
                throw status;
            }
        }
        @Override public final byte[] exactRange(String exactAddress,long offset,int count,long objectSize)throws IOException{
            live();byte[] result=https.rangeBundle(scope.address(exactAddress),offset,count,objectSize);
            return stillLive(result);
        }
        private byte[] stillLive(byte[] received)throws IOException{
            try{live();return received;}
            catch(IOException denied){Arrays.fill(received,(byte)0);throw denied;}
        }
        @Override public final void close(){if(closed.compareAndSet(false,true))https.close();}
    }
    static final class Writer extends Reader implements BundleWriteV2.Store {
        private Writer(BundleS3Scope scope,String key,byte[] secret,String token,X509Certificate fixtureCertificate,
                       int timeout,Supplier<Instant> clock)throws IOException{
            super(scope,key,secret,token,fixtureCertificate,timeout,clock);
        }
        @Override public String fixtureIdentity(){return ((Reader)this).scope.identity;}
        @Override public void putIfAbsent(String exactAddress,byte[] body)throws IOException{
            Reader self=this;
            self.live();self.https.putBundle(self.scope.address(exactAddress),body);self.live();
        }
    }
}
