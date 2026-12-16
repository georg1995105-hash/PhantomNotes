package pro.veor.notes.cloudlab;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.CloudIndex.guard;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** A bounded data window inside one writer lease. Never runs a second
 * catalogue writer, signs a root or advances a shared cursor on a helper. */
final class TransferWindow implements AutoCloseable {
    private static final int LANES=S3Https.ORDINARY_CALLS, TINY_LANES=S3Https.TINY_CALLS;
    static final int TINY_BYTES=256*1024;
    private static final long HEALTHY_WAVE=TimeUnit.SECONDS.toNanos(8);
    private final boolean parallelPacks,tinyEnabled;
    private final CloudTransport transport;
    private int healthyTiny;
    private ExecutorService workers;
    TransferWindow(CloudTransport transport,boolean parallelPacks,boolean tinyEnabled){
        this.transport=transport;this.parallelPacks=parallelPacks;this.tinyEnabled=tinyEnabled&&parallelPacks;
    }
    boolean primingTiny(){return transport!=null&&tinyEnabled;}
    boolean widerTiny(){return primingTiny()&&healthyTiny>=2&&allowance()>=TINY_LANES*TINY_BYTES;}
    void finishedOrdinaryWave(boolean tiny,long nanos){
        healthyTiny=tiny&&nanos<=HEALTHY_WAVE?Math.min(healthyTiny+1,2):0;
    }

    // Leave room for plaintext, sealed frames, OkHttp and readback copies.
    // On small heaps the original one-at-a-time path stays available.
    static long fileBudget(long free,boolean parallel){
        long ordinary=2L*PER_PACK*BLOCK,full=(long)LANES*PER_PACK*BLOCK;
        // Only a heap with at least 288 MiB currently free may fit four
        // full-size independent files. Smaller heaps, cooldown and multi-pack
        // concurrency keep their existing limits. No extra HTTP lanes.
        return parallel&&free/9>=full?full:Math.min(ordinary,free/9);
    }
    private long allowance(){
        Runtime r=Runtime.getRuntime();
        return fileBudget(r.maxMemory()-r.totalMemory()+r.freeMemory(),parallelPacks);
    }
    boolean pair(){return transport!=null&&parallelPacks&&allowance()>=2L*PER_PACK*BLOCK;}
    int files(List<CloudBatch.FileEntry> items,int first,int end){
        if(transport==null)return 1;
        long remaining=allowance();
        int n=0;
        while(first+n<end&&n<LANES){
            long bytes=items.get(first+n).size;
            // After a timeout, do not contend two bulk transfers, even when
            // they happen to be smaller whole files in the same window.
            // The HTTPS 2 MiB threshold includes two sealed frame tags.
            if(bytes<0||bytes>PER_PACK*BLOCK||!parallelPacks&&bytes>=2L*(BLOCK-TAG)
                    ||(remaining-=Math.max(64*1024,bytes))<0)break;
            n++;
        }
        return Math.max(n,1);
    }
    interface Part<T> {T run(int index,BooleanSupplier live)throws IOException;}
    <T> List<T> transfer(int count,BooleanSupplier live,Part<T> part)throws IOException{
        return transfer(count,live,part,false);
    }
    <T> List<T> transfer(int count,BooleanSupplier live,Part<T> part,boolean tiny)throws IOException{
        if(transport==null||count<2||count>(tiny&&primingTiny()?TINY_LANES:LANES))
            throw new IllegalArgumentException("Invalid transfer window");
        if(workers==null)workers=Executors.newFixedThreadPool(tinyEnabled?TINY_LANES:LANES,r->new Thread(r,"Notes cloud transfer"));
        AtomicReference<Throwable> failed=new AtomicReference<>();
        Thread owner=Thread.currentThread();
        BooleanSupplier active=()->failed.get()==null&&!owner.isInterrupted()&&live.getAsBoolean();
        List<Future<T>> work=new ArrayList<>(count);
        for(int i=0;i<count;i++){
            int slot=i;
            work.add(workers.submit(()->{
                try{guard(active);return tiny?transport.inTinyWave(part,slot,active):part.run(slot,active);}
                catch(IOException|RuntimeException|Error e){failed.compareAndSet(null,e);throw e;}
            }));
        }
        // Never interrupt a quota fsync. Pause closes the transport through
        // the existing lease; drain all tasks before exposing any failure.
        List<T> result=new ArrayList<>(count);
        boolean interrupted=false;
        for(Future<T> f:work)for(;;){
            try{result.add(f.get());break;}
            catch(InterruptedException stopped){
                interrupted=true;
                failed.compareAndSet(null,new InterruptedIOException("Cloud work paused"));
            }catch(ExecutionException error){failed.compareAndSet(null,error.getCause());break;}
        }
        if(interrupted)Thread.currentThread().interrupt();
        Throwable first=failed.get();
        if(first instanceof IOException)throw (IOException)first;
        if(first instanceof RuntimeException)throw (RuntimeException)first;
        if(first instanceof Error)throw (Error)first;
        if(first!=null)throw new IOException("Cloud transfer failed",first);
        guard(live);
        return result;
    }
    @Override public void close(){
        if(workers==null)return;
        // Do not release credentials, quota or queue ownership until they stop.
        workers.shutdown();
        boolean interrupted=false;
        while(!workers.isTerminated()){
            try{workers.awaitTermination(1,TimeUnit.SECONDS);}
            catch(InterruptedException stopped){interrupted=true;}
        }
        if(interrupted)Thread.currentThread().interrupt();
    }
}
