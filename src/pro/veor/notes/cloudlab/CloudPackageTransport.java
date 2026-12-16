package pro.veor.notes.cloudlab;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import javax.net.SocketFactory;
import okhttp3.Dns;

/** Actual HF transport for independently admitted package objects. Does not
 * choose a catalogue, issue capabilities, or create a writer job. The Android
 * caller owns the current profile/network/job lease and closes it on cancel. */
public final class CloudPackageTransport implements AutoCloseable {
    private final S3Https https;
    private final CloudPackages.Permit permit;
    private final BooleanSupplier active,mayWrite;
    private final CloudLedger budget;
    private final LongSupplier now;
    private final AtomicBoolean closed=new AtomicBoolean();

    /** Only the quota-reserving admitted wrapper can create a scoped PUT ticket. */
    static final class WriteLease {
        private final CloudPackageTransport owner;
        private final CloudPackages.Address address;
        private WriteLease(CloudPackageTransport owner,CloudPackages.Address address){this.owner=owner;this.address=address;}
        void check(CloudPackages.Address exact)throws IOException{
            CloudPackages.require(address==exact);owner.writeGate(address);
        }
        boolean current(){return owner.writing();}
    }

    public static CloudPackageTransport connect(CloudPackages.Permit permit,String access,byte[] secret,
                                                SocketFactory network,Dns dns,CloudLedger budget,
                                                BooleanSupplier active,BooleanSupplier mayWrite)throws IOException{
        CloudPackages.require(active!=null&&mayWrite!=null&&permit!=null&&permit.active(System.currentTimeMillis()));
        CloudIndex.guard(active);
        return new CloudPackageTransport(permit,S3Https.packages(permit,access,secret,network,dns),
            budget,active,mayWrite,System::currentTimeMillis);
    }
    CloudPackageTransport(CloudPackages.Permit permit,S3Https https,CloudLedger budget,
                          BooleanSupplier active,BooleanSupplier mayWrite,LongSupplier now)throws IOException{
        CloudPackages.require(https!=null&&https.packageScope(permit)&&active!=null&&mayWrite!=null&&now!=null);
        this.https=https;this.permit=permit;this.budget=budget;this.active=active;this.mayWrite=mayWrite;this.now=now;
    }
    private boolean live(){return !closed.get()&&!Thread.currentThread().isInterrupted()&&active.getAsBoolean()&&permit.active(now.getAsLong());}
    private void readGate(CloudPackages.Address object)throws IOException{
        CloudPackages.require(object!=null&&object.permit==permit);
        CloudIndex.guard(this::live);
    }
    private boolean writing(){return live()&&mayWrite.getAsBoolean();}
    private void writeGate(CloudPackages.Address object)throws IOException{
        readGate(object);
        CloudPackages.require(permit.writes&&budget!=null&&mayWrite.getAsBoolean());
        CloudIndex.guard(this::live);
    }

    static final class Heads {
        final java.util.List<CloudPackages.Address> entries;
        final boolean more;
        Heads(java.util.List<CloudPackages.Address> entries,boolean more){this.entries=entries;this.more=more;}
    }
    Heads discoverHeads(long floor,int max)throws IOException{
        CloudPackages.require(floor>=0&&max>=2&&max<=256);
        CloudIndex.guard(this::live);
        java.util.List<CloudPackages.Address> found=new java.util.ArrayList<>();
        java.util.Set<String> cursors=new java.util.HashSet<>();
        java.util.Set<Long> sequences=new java.util.HashSet<>();
        String token=null,previous="";
        int pages=0;
        do{
            S3Store.Page page=https.listPackageHeads(permit,floor,token,Math.min(128,max+1-found.size()),this::live);
            for(String key:page.keys){
                CloudPackages.Address address=permit.headFromListing(key);
                // Only monotonically ordered provider results permit a
                // bounded lookahead to rule out unseen same-sequence forks.
                CloudPackages.require(address.sequence>=floor&&previous.compareTo(key)<0&&
                    sequences.add(address.sequence)&&found.size()<=max);
                found.add(address);previous=key;
            }
            token=page.truncated?page.next:null;
            CloudPackages.require(token==null||cursors.add(token));
        }while(token!=null&&++pages<4&&found.size()<=max);
        boolean more=token!=null||found.size()>max;
        if(more){
            CloudPackages.require(!found.isEmpty());
            // The final hint might have a later same-sequence sibling. Keep
            // it for the next window; do not make a floor from that boundary.
            found.remove(found.size()-1);
            CloudPackages.require(!found.isEmpty()&&found.get(found.size()-1).sequence>floor);
        }
        CloudIndex.guard(this::live);return new Heads(found,more);
    }

    /** Signed/AEAD metadata is content-address validated here and must still
     * be authenticated by the format reader against an accepted author pin. */
    public byte[] readMetadata(CloudPackages.Address object)throws IOException{
        readGate(object);CloudPackages.require(!object.data());
        byte[] sealed=exactBody(object,object.limit(),this::live);
        CloudPackages.require(sealed!=null);
        return sealed;
    }

    /** Only independent encrypted frames; the caller must verify frame AAD,
     * hash and AEAD before allowing any clear bytes to reach the reader. */
    public byte[] readFrame(CloudPackages.Address packet,long first,int length,long objectBytes)throws IOException{
        readGate(packet);CloudPackages.require(packet.data());
        byte[] frame=https.rangePackage(packet,first,length,objectBytes,this::live);
        if(!live()){Arrays.fill(frame,(byte)0);throw new InterruptedIOException("Cloud work paused");}
        return frame;
    }

    /** One quota, one current writer, conditional create and positive exact
     * readback. A PACK full GET is private to this path, never a reader fallback. */
    public void admit(CloudPackages.Address object,byte[] encrypted)throws IOException{
        writeGate(object);
        CloudPackages.require(encrypted!=null&&encrypted.length>=object.minimum()&&encrypted.length<=object.limit());
        byte[] sealed=encrypted.clone();
        try{
            CloudPackages.require(object.digest.equals(S3SigV4.sha256(sealed)));
            writeGate(object);budget.reserve(object.budgetKey(),sealed.length);
            CloudIndex.guard(this::writing);
            WriteLease scoped=new WriteLease(this,object);
            ImmutablePut.admit(object.key,sealed,(ignored,limit)->exactBody(object,limit,this::writing),
                (ignored,bytes)->https.putPackage(object,bytes,scoped),this::writing);
        }finally{Arrays.fill(sealed,(byte)0);}
    }
    /** Shared with the verified codecs: this primitive may only be invoked
     * within an immutable reserve/compare/create/readback coordinator. */
    void stageConditional(CloudPackages.Address object,byte[] encrypted)throws IOException{
        writeGate(object);
        CloudPackages.require(encrypted!=null&&encrypted.length>=object.minimum()&&encrypted.length<=object.limit()&&
            object.digest.equals(S3SigV4.sha256(encrypted)));
        budget.reserve(object.budgetKey(),encrypted.length);
        https.putPackage(object,encrypted,new WriteLease(this,object));
    }
    byte[] readStored(CloudPackages.Address object,int max)throws IOException{
        if(object.data()){
            writeGate(object);return exactBody(object,max,this::writing);
        }
        return exactBody(object,max,this::live);
    }

    private byte[] exactBody(CloudPackages.Address object,int maximum,BooleanSupplier lease)throws IOException{
        readGate(object);CloudIndex.guard(lease);
        byte[] body;
        try{body=https.getPackage(object,maximum,lease);}
        catch(S3Https.Status status){
            if(status.code!=404)throw status;
            readGate(object);CloudIndex.guard(lease);
            return null; // Only the scoped direct S3 response, never a CDN 404.
        }
        try{
            readGate(object);
            CloudPackages.require(body.length>=object.minimum()&&object.digest.equals(S3SigV4.sha256(body)));
            readGate(object);CloudIndex.guard(lease);return body;
        }catch(IOException canceled){Arrays.fill(body,(byte)0);throw canceled;}
    }
    @Override public void close(){if(closed.compareAndSet(false,true))https.close();}
}
