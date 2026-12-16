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
    private static final int LANES=4; // same bound as S3Https
    private final boolean enabled,parallelPacks;
    private ExecutorService workers;
    TransferWindow(boolean enabled,boolean parallelPacks){this.enabled=enabled;this.parallelPacks=parallelPacks;}

    // Leave room for plaintext, sealed frames, OkHttp and readback copies.
    // On small heaps the original one-at-a-time path stays available.
    private long allowance(){
        Runtime r=Runtime.getRuntime();
        return Math.min(2L*PER_PACK*BLOCK,(r.maxMemory()-r.totalMemory()+r.freeMemory())/9);
    }
    boolean pair(){return enabled&&parallelPacks&&allowance()>=2L*PER_PACK*BLOCK;}
    int files(List<CloudBatch.FileEntry> items,int first,int end){
        if(!enabled)return 1;
        long remaining=allowance();
        int n=0;
        while(first+n<end&&n<LANES){
            long bytes=items.get(first+n).size;
            // After a timeout, do not contend two bulk transfers, even when
            // they happen to be smaller whole files in the same window.
            if(bytes<0||bytes>PER_PACK*BLOCK||!parallelPacks&&bytes>=2L*BLOCK
                    ||(remaining-=Math.max(64*1024,bytes))<0)break;
            n++;
        }
        return Math.max(n,1);
    }
    interface Part<T> {T run(int index,BooleanSupplier live)throws IOException;}
    <T> List<T> transfer(int count,BooleanSupplier live,Part<T> part)throws IOException{
        if(!enabled||count<2||count>LANES)throw new IllegalArgumentException("Invalid transfer window");
        if(workers==null)workers=Executors.newFixedThreadPool(LANES,r->new Thread(r,"Notes cloud transfer"));
        AtomicReference<Throwable> failed=new AtomicReference<>();
        Thread owner=Thread.currentThread();
        BooleanSupplier active=()->failed.get()==null&&!owner.isInterrupted()&&live.getAsBoolean();
        List<Future<T>> work=new ArrayList<>(count);
        for(int i=0;i<count;i++){
            int slot=i;
            work.add(workers.submit(()->{
                try{guard(active);return part.run(slot,active);}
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
