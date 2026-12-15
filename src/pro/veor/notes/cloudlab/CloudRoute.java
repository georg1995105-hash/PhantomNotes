package pro.veor.notes.cloudlab;

import java.io.*;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Seek session. Direct or local bytes must match the SAME authenticated
 * plaintext block; after a missing/slow/invalid direct response, use cloud
 * once for that session instead of repeating a network stall on every block. */
public final class CloudRoute implements AutoCloseable {
    private static final int DIRECT_WAIT_MS=1500;
    private static final ThreadPoolExecutor DIRECT=new ThreadPoolExecutor(0,4,10,TimeUnit.SECONDS,
        new SynchronousQueue<>(),r->{Thread t=new Thread(r,"Space direct bounded read");t.setDaemon(true);return t;});
    public interface Candidate {byte[] read(long offset,int count)throws IOException;}
    private final PackedFiles cloud;
    private final PackedFiles.FileVersion verified;
    private final Candidate exactLocalOrDirect;
    private final BooleanSupplier active;
    private volatile Future<byte[]> pending;
    private volatile boolean closed,cloudOnly;

    CloudRoute(PackedFiles cloud,PackedFiles.FileVersion verified,Candidate candidate,BooleanSupplier active){
        this.cloud=cloud;this.verified=verified;this.exactLocalOrDirect=candidate;this.active=active;
    }
    /** Authenticate descriptor reference and its source-signed row first.
     * Only the original stream from the authorized SpaceHub may be considered. */
    public static CloudRoute open(PackedFiles cloud,CloudIndex index,CloudIndex.Row row,
                                  Candidate original,BooleanSupplier active)throws IOException {
        byte[] descriptor=index.readDescriptor(row,active);
        try{
            PackedFiles.FileVersion version=cloud.decode(descriptor);
            test(version.size==row.size,"Archive descriptor size mismatch");
            return new CloudRoute(cloud,version,original,active);
        }finally{Arrays.fill(descriptor,(byte)0);}
    }
    public byte[] expectedHash()throws IOException{CloudIndex.guard(this::live);return verified.expectedHash();}
    public boolean cloudOnly(){return cloudOnly;}
    private boolean live(){return !closed&&active.getAsBoolean();}
    public synchronized byte[] read(long offset,int count)throws IOException{
        test(offset>=0&&offset<=verified.size&&count>=0&&count<=BLOCK,"Invalid logical range");
        CloudIndex.guard(this::live);
        byte[] result=new byte[(int)Math.min(count,verified.size-offset)];
        try{
            for(int n=0;n<result.length;){
                int index=(int)((offset+n)/BLOCK),position=(int)((offset+n)%BLOCK);
                byte[] block=aligned(index);
                try{
                    int take=Math.min(result.length-n,block.length-position);
                    System.arraycopy(block,position,result,n,take);n+=take;
                }finally{Arrays.fill(block,(byte)0);}
            }
            CloudIndex.guard(this::live);
            return result;
        }catch(IOException|RuntimeException failure){Arrays.fill(result,(byte)0);throw failure;}
    }
    private byte[] aligned(int index)throws IOException{
        long from=(long)index*BLOCK;
        int n=(int)Math.min(BLOCK,verified.size-from);
        if(exactLocalOrDirect!=null&&!cloudOnly){
            Future<byte[]> tm=null;
            try{
                tm=DIRECT.submit(()->exactLocalOrDirect.read(from,n));pending=tm;
                byte[] response=tm.get(DIRECT_WAIT_MS,TimeUnit.MILLISECONDS);
                if(live()&&cloud.exactBlock(verified,index,response))return response;
                if(response!=null)Arrays.fill(response,(byte)0);
            }catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new InterruptedIOException("Space viewing canceled");}
            catch(TimeoutException|ExecutionException|RejectedExecutionException|CancellationException ignored){}
            finally{pending=null;if(tm!=null&&!tm.isDone())tm.cancel(true);}
            cloudOnly=true;
        }
        CloudIndex.guard(this::live);
        return cloud.read(verified,from,n,this::live);
    }
    @Override public void close(){closed=true;Future<?> f=pending;if(f!=null)f.cancel(true);}
}
