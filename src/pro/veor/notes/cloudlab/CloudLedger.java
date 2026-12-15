package pro.veor.notes.cloudlab;

import java.io.*;
import java.util.*;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import pro.veor.notes.BucketCost;

/** Durable per-writer reservation, deliberately conservative: no expiration or
 * credit for orphan packs; a failed/ambiguous PUT remains reserved.
 * The owner must assign non-overlapping signed budgets whose sum <= the agreed
 * uploads cap. This ledger never claims to cap egress or third-party charges. */
public final class CloudLedger implements Closeable {
    private static final int MAGIC=0x424c4431, MAX_RECORDS=262_144;
    public static final class Limit extends IOException {
        Limit(){super("Budget exceeded");}
    }
    private final Map<String,Integer> reserved=new HashMap<>();
    private final RandomAccessFile journal;
    private final FileLock lock;
    private final long limit;
    private long accounted;
    private boolean closed;
    public CloudLedger(File path,long approvedShare,boolean initialize)throws IOException {
        if(approvedShare<=0)throw new IOException("Unknown budget");
        // Creation is explicit only for a newly allocated writer authorization.
        // An existing writer with missing state must be re-enrolled, not reset.
        final boolean created=initialize&&path.createNewFile();
        if(!path.isFile())throw new IOException("Missing quota journal");
        limit=approvedShare;
        journal=new RandomAccessFile(path,"rw");
        FileLock acquired=null;
        try{
            try{acquired=journal.getChannel().tryLock();}
            catch(OverlappingFileLockException concurrent){throw new IOException("Quota ledger already in use");}
            if(acquired==null)throw new IOException("Quota ledger already in use");
            if(created){journal.writeInt(MAGIC);journal.getFD().sync();journal.seek(0);}
            if(journal.readInt()!=MAGIC)throw new IOException("Invalid quota journal");
            while(journal.getFilePointer()<journal.length()){
                String key=journal.readUTF();int count=journal.readInt();int check=journal.readInt();
                insert(key,count,check);
            }
        }catch(IOException|RuntimeException unreadable){
            try{if(acquired!=null)acquired.release();}catch(IOException ignored){}
            try{journal.close();}catch(IOException ignored){}
            throw new IOException("Quota journal unavailable; uploads paused",unreadable);
        }
        lock=acquired;
    }
    private static void validate(String key,int size)throws IOException {
        if(key==null||key.length()>512||!key.matches(
           "space-v1/[0-9a-f]{32}/(?:(?:pack|meta|blob)/[0-9a-f]{64}|catalog/[0-9a-f]{64}/[0-9]{19}-[0-9a-f]{64})")
           ||size<=0||size>PackedFiles.OBJECT_MAX)
            throw new IOException("Invalid object reservation");
    }
    private static int check(String key,int count){
        byte[] bytes=PackedFiles.hash(PackedFiles.text(key+":"+count));
        return java.nio.ByteBuffer.wrap(bytes).getInt();
    }
    private void insert(String key,int count,int proof)throws IOException{
        validate(key,count);
        if(check(key,count)!=proof||reserved.size()>=MAX_RECORDS||reserved.put(key,count)!=null)
            throw new IOException("Quota journal damage");
        accounted=Math.addExact(accounted,BucketCost.objectBillableBytes(count));
    }
    public synchronized long accounted(){return accounted;}
    public synchronized void reserve(String key,int count)throws IOException{
        if(closed)throw new IOException("Quota journal closed");
        validate(key,count);
        Integer amount=reserved.get(key);
        if(amount!=null){
            if(amount!=count||accounted>limit)throw new Limit();
            return;
        }
        if(reserved.size()>=MAX_RECORDS||BucketCost.objectBillableBytes(count)>limit-accounted)throw new Limit();
        int proof=check(key,count);
        try{
            journal.writeUTF(key);journal.writeInt(count);journal.writeInt(proof);journal.getFD().sync();
            insert(key,count,proof);
        }catch(IOException|RuntimeException failure){
            try{close();}catch(IOException ignored){}
            throw new IOException("Budget reservation unavailable",failure);
        }
    }
    @Override public synchronized void close()throws IOException{
        if(!closed){closed=true;try{lock.release();}finally{journal.close();}}
    }
}
