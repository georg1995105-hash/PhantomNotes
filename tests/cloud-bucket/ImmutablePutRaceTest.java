package pro.veor.notes.cloudlab;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Fixed interleaving: two admitted clients observe 404 before either can PUT.
 * The loop-free protected store chooses a winner and rejects the other PUT. */
public final class ImmutablePutRaceTest {
    private static final String VAULT="00112233445566778899aabbccddeeff";
    private static final byte[] KEY=new byte[32], DATA=new byte[37];
    private interface Step {void run()throws IOException;}
    private static void must(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    private static IOException refused(Step step)throws IOException{
        try{step.run();}catch(IOException denied){return denied;}
        throw new AssertionError("Unsafe object was admitted");
    }
    private abstract static class Store implements CloudIndex.Store,PackedFiles.Store {
        @Override public byte[] range(String key,long first,int count,long total){throw new AssertionError("No RANGE expected");}
        @Override public List<String> list(String prefix,int max){throw new AssertionError("No LIST expected");}
    }
    private static final class RacingStore extends Store {
        final CyclicBarrier probes=new CyclicBarrier(2);
        final AtomicReference<byte[]> accepted=new AtomicReference<>();
        final AtomicInteger probes404=new AtomicInteger(),reads=new AtomicInteger(),puts=new AtomicInteger(),rejects=new AtomicInteger();
        final int conflict;
        RacingStore(int conflict){this.conflict=conflict;}
        @Override public byte[] get(String object,int max)throws IOException{
            byte[] stored=accepted.get();
            if(stored!=null){
                must(stored.length<=max&&object.endsWith(hex(hash(stored))),"Bad exact object address");
                reads.incrementAndGet();return stored.clone();
            }
            probes404.incrementAndGet();
            try{probes.await(4,TimeUnit.SECONDS);}
            catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new InterruptedIOException();}
            catch(BrokenBarrierException|TimeoutException failed){throw new IOException("Racing fixture lost one client",failed);}
            return null;
        }
        @Override public void put(String object,byte[] encrypted)throws IOException{
            puts.incrementAndGet();
            if(!accepted.compareAndSet(null,encrypted.clone())){
                rejects.incrementAndGet();throw new S3Https.Status(conflict);
            }
        }
    }
    private static final class RejectedStore extends Store {
        final int putStatus,readStatus;
        final AtomicBoolean live=new AtomicBoolean(true);
        final boolean cancelOnPut;
        byte[] attempted;int puts,gets;
        RejectedStore(int putStatus,int readStatus,boolean cancelOnPut){
            this.putStatus=putStatus;this.readStatus=readStatus;this.cancelOnPut=cancelOnPut;
        }
        @Override public byte[] get(String object,int max)throws IOException {
            if(++gets==1||readStatus==404)return null;
            if(readStatus!=200)throw new S3Https.Status(readStatus);
            byte[] other=attempted.clone();other[other.length-1]^=1;return other;
        }
        @Override public void put(String object,byte[] encrypted)throws IOException {
            puts++;attempted=encrypted.clone();
            if(cancelOnPut)live.set(false);
            throw new S3Https.Status(putStatus);
        }
    }
    private static String write(Store remote,BooleanSupplier live,boolean metadata)throws IOException{
        PackedFiles files=new PackedFiles(VAULT,KEY,remote);
        Source source=new Source(){
            public InputStream open(){return new ByteArrayInputStream(metadata?new byte[0]:DATA);}
            public byte[] read(long offset,int count){return Arrays.copyOfRange(DATA,(int)offset,(int)offset+count);}
        };
        if(!metadata)return files.sendPack(source,files.scan(source,DATA.length,live),0,live).hash;
        PackedFiles.FileVersion empty=files.complete(files.scan(source,0,live),List.of());
        return new CloudIndex(VAULT,KEY,remote).descriptor(files,empty,live);
    }
    private static void race(ExecutorService clients,RacingStore store,Callable<String> commit)throws Exception{
        Future<String> a=clients.submit(commit), b=clients.submit(commit);
        String x=a.get(5,TimeUnit.SECONDS), y=b.get(5,TimeUnit.SECONDS);
        must(x.equals(y)&&x.equals(hex(hash(store.accepted.get())))&&store.puts.get()==2&&
            store.rejects.get()==1&&store.probes404.get()==2&&store.reads.get()==2,"Unverified, redundant, or missing PUT");
    }
    private static void accounting()throws IOException {
        for(int code:new int[]{200,408,412,0}){
            AtomicInteger reads=new AtomicInteger(),puts=new AtomicInteger();
            boolean written=ImmutablePut.admit("synthetic",DATA,(key,max)->
                reads.incrementAndGet()==1&&code!=0?null:DATA.clone(),(key,body)->{
                    puts.incrementAndGet();
                    if(code==408)throw new S3Https.Timeout(CloudTransport.TimeoutRequest.UPLOAD,
                        CloudTransport.TimeoutPhase.DNS,CloudTransport.TimeoutKind.IO_STALL,false,false,false);
                    if(code==412)throw new S3Https.Status(412);
                },()->true,()->true);
            must(written==(code==200)&&puts.get()==(code==0?0:1)&&reads.get()==(code==0?1:2),
                "Existing, raced, or recovered pack counted as our confirmed write");
        }
    }
    public static void main(String[] args)throws Exception{
        new Random(11).nextBytes(DATA);accounting();
        java.security.KeyPairGenerator keys=java.security.KeyPairGenerator.getInstance("EC");keys.initialize(256);
        ExecutorService clients=Executors.newFixedThreadPool(2);
        try{
            for(int status:new int[]{403,409,412}){
                RacingStore packs=new RacingStore(status),metadata=new RacingStore(status),roots=new RacingStore(status);
                race(clients,packs,()->write(packs,()->true,false));
                race(clients,metadata,()->write(metadata,()->true,true));
                CloudIndex.Commit pending=new CloudIndex(VAULT,KEY,roots).stage(VAULT,keys.generateKeyPair(),1,List.of(),()->true);
                race(clients,roots,()->{
                    new CloudIndex(VAULT,KEY,roots).publish(pending,()->true);
                    return pending.key.substring(pending.key.length()-64);
                });
            }
        }finally{clients.shutdownNow();}
        for(int code:new int[]{403,409,412})for(int read:new int[]{200,401,403,404,503}){
            RejectedStore denied=new RejectedStore(code,read,false);
            IOException reject=refused(()->write(denied,denied.live::get,false));
            must(denied.puts==1&&denied.gets==2&&CloudTransport.invalidAccess(reject)==(code==403||read==401||read==403),
                "Changed denial or retried write");
        }
        RejectedStore revoked=new RejectedStore(401,200,false);
        must(CloudTransport.invalidAccess(refused(()->write(revoked,revoked.live::get,false)))&&revoked.gets==1,
            "Tried to recover explicit 401");
        RejectedStore canceled=new RejectedStore(403,200,true);
        must(refused(()->write(canceled,canceled.live::get,true)) instanceof InterruptedIOException&&canceled.gets==1,
            "Read after local authority was canceled");
        System.out.println("PASS: true two-client 404/PUT races for packs, metadata and staged signed roots (403/409/412), exact-only readback, mismatches and both kinds of revocation denied");
    }
}
