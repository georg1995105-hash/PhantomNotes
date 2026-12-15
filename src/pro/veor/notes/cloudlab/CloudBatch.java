package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.PackedFiles.*;
import static pro.veor.notes.cloudlab.CloudIndex.guard;

/** Resumable single-writer transactions bound to a private per-vault state directory.
 * The caller holds its exclusive CloudLedger lock. The app supplies an authorized
 * census; partial scans are never passed to commit(), even when no rows remain. */
public final class CloudBatch {
    public static final class FileEntry {
        public final String id,name,mime,path;
        public final long size,date;
        public FileEntry(String id,String name,String mime,String path,long size,long date){
            this.id=id;this.name=name;this.mime=mime;this.path=path;this.size=size;this.date=date;
        }
    }
    private final CloudOutbox outbox;
    private final PackedFiles packs;
    private final CloudIndex index;
    private final String author;
    private final KeyPair signer;
    public CloudBatch(CloudOutbox outbox,PackedFiles packs,CloudIndex index,String author,KeyPair signer){
        this.outbox=outbox;this.packs=packs;this.index=index;this.author=author;this.signer=signer;
    }
    // Process up to maxNewPacks. Metadata alone never admits an existing descriptor.
    // Once a block hash was scanned, later reads must still match it before encrypting.
    public CloudIndex.Row item(FileEntry entry,PackedFiles.Source original,int maxNewPacks,BooleanSupplier live)throws IOException {
        return item(entry,original,maxNewPacks,null,live);
    }
    public CloudIndex.Row item(FileEntry entry,PackedFiles.Source original,int maxNewPacks,CloudIndex.Row prior,
                               BooleanSupplier live)throws IOException {
        guard(live);
        test(maxNewPacks>=1&&maxNewPacks<=16,"Invalid work budget");
        String identity=identity(entry);
        byte[] record=outbox.load("scan");
        Scan scan=null;String pinned=null;
        if(record!=null){
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(record))){
                pinned=in.readUTF();byte[] state=new byte[in.available()];in.readFully(state);
                try{scan=packs.thaw(state);}finally{Arrays.fill(state,(byte)0);}
            }finally{Arrays.fill(record,(byte)0);}
        }
        if(scan==null||!identity.equals(pinned)){
            if(scan!=null)discardScan(scan.packs());
            scan=scan(entry,identity,original,maxNewPacks,live);
            if(scan==null)return null; // Job budget exhausted before any PUT.
            byte[] state=packs.freeze(scan);
            try(ByteArrayOutputStream raw=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(raw)){
                out.writeUTF(identity);out.write(state);out.flush();outbox.save("scan",raw.toByteArray());
            }finally{Arrays.fill(state,(byte)0);}
            resetScanWork(scan.packs());
        }
        if(prior!=null&&prior.id.equals(entry.id)&&prior.size==entry.size){
            byte[] descriptor=index.readDescriptor(prior,live);
            try{
                if(packs.decode(descriptor).sha256().equals(scan.sha256())){
                    index.recoverStaged(prior,live);
                    CloudIndex.Row exact=new CloudIndex.Row(entry.id,entry.name,entry.mime,entry.path,
                                                           prior.descriptor,entry.size,entry.date);
                    saveRow(exact);discardScan(scan.packs());return exact;
                }
            }finally{Arrays.fill(descriptor,(byte)0);}
        }
        List<Pack> confirmed=new ArrayList<>(scan.packs());int written=0;
        for(int p=0;p<scan.packs();p++){
            guard(live);
            byte[] proof=outbox.load("receipt-"+p);
            if(proof!=null){
                try{confirmed.add(packs.decodeReceipt(scan,p,proof));}
                finally{Arrays.fill(proof,(byte)0);}
                continue;
            }
            if(written>=maxNewPacks)return null;
            Pack sent;
            try{sent=packs.sendPack(original,scan,p,live);}
            catch(PackedFiles.SourceChanged changed){
                discardScan(scan.packs()); // Rehash the revision; committed objects remain immutable.
                throw changed;
            }
            proof=packs.encodeReceipt(scan,p,sent);
            try{outbox.save("receipt-"+p,proof);}
            finally{Arrays.fill(proof,(byte)0);}
            confirmed.add(sent);written++;
        }
        guard(live);
        String ref=index.descriptor(packs,packs.complete(scan,confirmed),live);
        CloudIndex.Row row=new CloudIndex.Row(entry.id,entry.name,entry.mime,entry.path,ref,entry.size,entry.date);
        saveRow(row); // before scan cleanup, never "published" status
        discardScan(scan.packs());
        return row;
    }
    private Scan scan(FileEntry entry,String identity,Source original,int segments,BooleanSupplier live)throws IOException{
        test(entry.size>=0&&entry.size<=FILE_MAX,"File size not supported");
        if(entry.size==0)return packs.scan(original,0,live);
        int blocks=(int)((entry.size+BLOCK-1)/BLOCK);
        int count=(blocks+PER_PACK-1)/PER_PACK;
        int next=0;CheckpointSha256 sha=new CheckpointSha256();
        byte[] resume=outbox.load("scan-work");
        if(resume!=null){
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(resume))){
                if(identity.equals(in.readUTF())){
                    next=in.readInt();test(next>=0&&next<count,"Invalid scan cursor");
                    sha=CheckpointSha256.load(in,(long)next*PER_PACK*BLOCK);
                    test(in.read()==-1,"Invalid scan state");
                }
            }finally{Arrays.fill(resume,(byte)0);}
        }
        for(int group=next;group<count&&group<next+segments;group++){
            int begin=group*PER_PACK,end=Math.min(blocks,begin+PER_PACK);
            byte[] hashes=new byte[(end-begin)*32];
            for(int i=begin;i<end;i++){
                guard(live);
                long pos=(long)i*BLOCK;int n=(int)Math.min(BLOCK,entry.size-pos);
                byte[] sample=original.read(pos,n);
                try{
                    test(sample.length==n,"Source changed while scanning");
                    sha.update(sample);System.arraycopy(hash(sample),0,hashes,(i-begin)*32,32);
                }finally{Arrays.fill(sample,(byte)0);}
            }
            guard(live);
            // Merge only after exact remaining range verified. Each part's AAD
            // protects slot/index; store the revision identity INSIDE every part.
            try(ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(bytes)){
                out.writeUTF(identity);out.write(hashes);out.flush();outbox.save("scan-part-"+group,bytes.toByteArray());
            }
            if(group+1==count){
                List<byte[]> clear=new ArrayList<>(blocks);
                for(int p=0;p<count;p++){
                    guard(live);
                    byte[] piece=outbox.load("scan-part-"+p);
                    test(piece!=null,"Missing scan shard");
                    try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(piece))){
                        int items=Math.min(PER_PACK,blocks-p*PER_PACK);
                        test(identity.equals(in.readUTF())&&in.available()==items*32,"Scan shard belongs to a different revision");
                        for(int i=0;i<items;i++){byte[] h=new byte[32];in.readFully(h);clear.add(h);}
                    }finally{Arrays.fill(piece,(byte)0);}
                }
                return new Scan(entry.size,sha.finish(),clear);
            }
            try(ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(bytes)){
                out.writeUTF(identity);out.writeInt(group+1);sha.save(out);out.flush();outbox.save("scan-work",bytes.toByteArray());
            }
        }
        return null;
    }
    private void resetScanWork(int segments)throws IOException{
        // Clear cursor first; a resumed scan never trusts dangling old leaves.
        outbox.remove("scan-work");
        for(int i=0;i<segments;i++)outbox.remove("scan-part-"+i);
    }
    private void discardScan(int count)throws IOException{
        // Erase receipts first. If interrupted, the original scan remains exact
        // and missing receipts merely repeat the addressed verification.
        for(int p=0;p<count;p++)outbox.remove("receipt-"+p);
        outbox.remove("scan");
    }
    private static String identity(FileEntry e)throws IOException{
        try(ByteArrayOutputStream raw=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(raw)){
            out.writeUTF(e.id);out.writeUTF(e.name);out.writeUTF(e.mime);out.writeUTF(e.path);
            out.writeLong(e.size);out.writeLong(e.date);out.flush();
            return hex(hash(raw.toByteArray()));
        }
    }
    private static String rowSlot(String id){return "item-"+hex(hash(text(id)));}
    public CloudIndex.Row completed(String id,BooleanSupplier live)throws IOException{
        guard(live);
        byte[] row=outbox.load(rowSlot(id));
        if(row==null)return null;
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(row))){
            CloudIndex.Row found=new CloudIndex.Row(in.readUTF(),in.readUTF(),in.readUTF(),in.readUTF(),in.readUTF(),in.readLong(),in.readLong());
            test(id.equals(found.id)&&in.read()==-1,"Invalid staged row");
            index.recoverStaged(found,live);
            return found;
        }finally{Arrays.fill(row,(byte)0);}
    }
    public void forgetCompleted(String id)throws IOException{outbox.remove(rowSlot(id));}
    private void saveRow(CloudIndex.Row row)throws IOException{
        try(ByteArrayOutputStream raw=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(raw)){
            out.writeUTF(row.id);out.writeUTF(row.name);out.writeUTF(row.mime);out.writeUTF(row.path);
            out.writeUTF(row.descriptor);out.writeLong(row.size);out.writeLong(row.date);out.flush();
            outbox.save(rowSlot(row.id),raw.toByteArray());
        }
    }
    public CloudIndex.Commit pending(BooleanSupplier live)throws IOException{
        byte[] record=outbox.load("pending");
        if(record==null)return null;
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(record))){
            String key=in.readUTF();byte[] raw=new byte[in.available()];in.readFully(raw);
            try{return index.resume(author,signer.getPublic(),key,raw,live);}
            finally{Arrays.fill(raw,(byte)0);}
        }finally{Arrays.fill(record,(byte)0);}
    }
    public CloudIndex.Commit stage(long sequence,List<CloudIndex.Row> authorized,boolean completeCensus,
                                   BooleanSupplier live)throws IOException{
        return stage(sequence,authorized,completeCensus,live,null);
    }
    CloudIndex.Progress progress(String scope)throws IOException{
        return index.new Progress(outbox,author,signer,scope);
    }
    CloudIndex.Commit stage(long sequence,List<CloudIndex.Row> authorized,boolean completeCensus,
                            BooleanSupplier live,CloudIndex.Progress progress)throws IOException{
        guard(live);
        test(completeCensus,"Incomplete source census cannot publish changes");
        test(pending(live)==null,"Resolve staged root before publishing another");
        CloudIndex.Commit exact=index.stage(author,signer,sequence,authorized,live,progress);
        try(ByteArrayOutputStream raw=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(raw)){
            out.writeUTF(exact.key);out.write(exact.staged());out.flush();outbox.save("pending",raw.toByteArray());
        }
        return exact; // No root PUT until exact staged bytes are durable.
    }
    public CloudIndex.Head publish(CloudIndex.Checkpoint baseline,BooleanSupplier live)throws IOException{
        return publish(baseline,live,null);
    }
    CloudIndex.Head publish(CloudIndex.Checkpoint baseline,BooleanSupplier live,CloudIndex.Progress recovery)throws IOException{
        guard(live);
        CloudIndex.Commit exact=pending(live);
        if(exact==null)return null;
        index.publish(exact,live);
        CloudIndex.Head accepted=index.recoverOwn(author,signer,baseline,live,recovery);
        test(accepted!=null&&accepted.object.equals(exact.key),"Unconfirmed or conflicting published root");
        return accepted; // First persist trusted milestone, then acknowledge().
    }
    public void acknowledge(CloudIndex.Head verified,BooleanSupplier live)throws IOException{
        CloudIndex.Commit exact=pending(live);
        test(exact!=null&&verified!=null&&exact.key.equals(verified.object),"Cannot acknowledge unconfirmed root");
        outbox.remove("pending");
    }
}
