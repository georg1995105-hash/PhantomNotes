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
    private final Map<String,CloudIndex.Row> hints;
    public CloudBatch(CloudOutbox outbox,PackedFiles packs,CloudIndex index,String author,KeyPair signer){
        this(outbox,packs,index,author,signer,Collections.emptyMap());
    }
    CloudBatch(CloudOutbox outbox,PackedFiles packs,CloudIndex index,String author,KeyPair signer,
               Map<String,CloudIndex.Row> hints){
        this.hints=hints;
        this.outbox=outbox;this.packs=packs;this.index=index;this.author=author;this.signer=signer;
    }
    // Process up to maxNewPacks. Metadata alone never admits an existing descriptor.
    // Once a block hash was scanned, later reads must still match it before encrypting.
    public CloudIndex.Row item(FileEntry entry,PackedFiles.Source original,int maxNewPacks,BooleanSupplier live)throws IOException {
        return item(entry,original,maxNewPacks,null,live);
    }
    public CloudIndex.Row item(FileEntry entry,PackedFiles.Source original,int maxNewPacks,CloudIndex.Row prior,
                               BooleanSupplier live)throws IOException {
        return item(entry,original,maxNewPacks,prior,live,null);
    }
    CloudIndex.Row item(FileEntry entry,PackedFiles.Source original,int maxNewPacks,CloudIndex.Row prior,
                        BooleanSupplier live,TransferWindow window)throws IOException{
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
        CloudIndex.Row same=unchanged(entry,prior,scan,live);
        if(same!=null){discardScan(scan.packs());return same;}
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
            try{
                if(window!=null&&window.pair()&&written+1<maxNewPacks&&p+1<scan.packs()&&!outbox.has("receipt-"+(p+1))){
                    // Distinct immutable indices. A partially completed pair
                    // leaves independent, authenticated receipts for restart.
                    int first=p;Scan exact=scan;
                    confirmed.addAll(window.transfer(2,live,(slot,current)->send(original,exact,first+slot,current)));
                    written+=2;p++;
                }else{confirmed.add(send(original,scan,p,live));written++;}
            }catch(PackedFiles.SourceChanged changed){
                discardScan(scan.packs()); // Rehash the revision; committed objects remain immutable.
                throw changed;
            }
        }
        guard(live);
        String ref=index.descriptor(packs,packs.complete(scan,confirmed),live);
        CloudIndex.Row row=new CloudIndex.Row(entry.id,entry.name,entry.mime,entry.path,ref,entry.size,entry.date);
        saveRow(row); // before scan cleanup, never "published" status
        discardScan(scan.packs());
        return row;
    }
    private Pack send(Source original,Scan scan,int p,BooleanSupplier live)throws IOException{
        Pack sent=packs.sendPack(original,scan,p,live);
        byte[] proof=packs.encodeReceipt(scan,p,sent);
        try{outbox.save("receipt-"+p,proof);}
        finally{Arrays.fill(proof,(byte)0);}
        return sent;
    }
    private CloudIndex.Row unchanged(FileEntry entry,CloudIndex.Row prior,Scan scan,BooleanSupplier live)throws IOException{
        boolean optional=prior==null;
        if(optional)prior=hints.get(entry.id);
        if(prior!=null&&prior.id.equals(entry.id)&&prior.size==entry.size){
            byte[] descriptor;
            try{descriptor=index.readDescriptor(prior,live);}
            catch(CloudIndex.Missing absent){
                if(!optional)throw absent; // published references remain mandatory
                guard(live);return null;
            }
            try{
                if(packs.decode(descriptor).sha256().equals(scan.sha256())){
                    index.recoverStaged(prior,live);
                    CloudIndex.Row exact=new CloudIndex.Row(entry.id,entry.name,entry.mime,entry.path,
                                                           prior.descriptor,entry.size,entry.date);
                    saveRow(exact);return exact;
                }
            }finally{Arrays.fill(descriptor,(byte)0);}
        }
        return null;
    }
    boolean scanning()throws IOException{return outbox.has("scan")||outbox.has("scan-work");}
    // One pack per file. No shared scan/receipt slots are touched. On process
    // death, a deferred descriptor can reuse a per-file verified receipt.
    // No shared serial scan slots touched; always rehash the current original.
    CloudIndex.Row single(FileEntry entry,PackedFiles.Source source,CloudIndex.Row prior,BooleanSupplier live)throws IOException{
        test(entry.size>=0&&entry.size<=(long)PER_PACK*BLOCK,"Invalid one-pack file");
        Scan scan;
        if(entry.size==0)scan=packs.scan(source,0,live);
        else{
            List<byte[]> hashes=new ArrayList<>();
            MessageDigest whole=sha();
            for(long pos=0;pos<entry.size;pos+=BLOCK){
                guard(live);
                int n=(int)Math.min(BLOCK,entry.size-pos);
                byte[] sample=source.read(pos,n);
                try{
                    test(sample.length==n,"Source changed while scanning");
                    hashes.add(hash(sample));whole.update(sample);
                }finally{Arrays.fill(sample,(byte)0);}
            }
            scan=new Scan(entry.size,whole.digest(),hashes);
        }
        String receipt="single-"+hex(hash(text(entry.id)));
        CloudIndex.Row same=unchanged(entry,prior,scan,live);
        if(same!=null){outbox.remove(receipt);return same;}
        Pack sent=scan.packs()==0?null:singlePack(receipt,source,scan,live);
        try{
            String ref=index.descriptor(packs,packs.complete(scan,sent==null?Collections.emptyList():Collections.singletonList(sent)),live);
            CloudIndex.Row row=new CloudIndex.Row(entry.id,entry.name,entry.mime,entry.path,ref,entry.size,entry.date);
            saveRow(row);outbox.remove(receipt);return row;
        }catch(IOException deferred){
            // Preserve a verified pack if the next logical request cannot start
            // or its descriptor reply was lost. Healthy files do not fsync an
            // extra temporary receipt; a process death falls back to exact GET.
            if(sent!=null&&!Thread.currentThread().isInterrupted()){
                try{saveSingle(receipt,scan,sent);}
                catch(IOException local){deferred.addSuppressed(local);}
            }
            throw deferred;
        }
    }
    private Pack singlePack(String slot,Source source,Scan scan,BooleanSupplier live)throws IOException{
        byte[] record=outbox.load(slot);
        if(record!=null){
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(record))){
                if(scan.sha256().equals(in.readUTF())){
                    byte[] copy=new byte[in.available()];in.readFully(copy);
                    try{return packs.decodeReceipt(scan,0,copy);}
                    finally{Arrays.fill(copy,(byte)0);}
                }
            }finally{Arrays.fill(record,(byte)0);}
        }
        return packs.sendPack(source,scan,0,live);
    }
    private void saveSingle(String slot,Scan scan,Pack sent)throws IOException{
        byte[] receipt=packs.encodeReceipt(scan,0,sent);
        try(ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(bytes)){
            out.writeUTF(scan.sha256());out.write(receipt);out.flush();outbox.save(slot,bytes.toByteArray());
        }finally{Arrays.fill(receipt,(byte)0);}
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
    boolean hasCompleted(String id)throws IOException{return outbox.has(rowSlot(id));}
    public void forgetCompleted(String id)throws IOException{outbox.remove(rowSlot(id));}
    private void saveRow(CloudIndex.Row row)throws IOException{
        try(ByteArrayOutputStream raw=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(raw)){
            out.writeUTF(row.id);out.writeUTF(row.name);out.writeUTF(row.mime);out.writeUTF(row.path);
            out.writeUTF(row.descriptor);out.writeLong(row.size);out.writeLong(row.date);out.flush();
            outbox.save(rowSlot(row.id),raw.toByteArray());
        }
    }
    public CloudIndex.Commit pending(BooleanSupplier live)throws IOException{return pending("pending",live);}
    boolean hasFirstVisible()throws IOException{return outbox.has("first-visible");}
    CloudIndex.Head recoverFirstVisible(BooleanSupplier live)throws IOException{
        CloudIndex.Commit draft=pending("first-visible",live);
        if(draft==null||!index.storedRoot(draft,live))return null;
        // A successful exact GET must not become "absent" because LIST lags.
        return index.recoverOwn(author,signer,new CloudIndex.Checkpoint(1,draft.key),live);
    }
    boolean isFirstVisible(CloudIndex.Head verified,BooleanSupplier live)throws IOException{
        CloudIndex.Commit draft;
        try{draft=pending("first-visible",live);}
        catch(IOException unreadable){
            guard(live);
            return false; // Optional local draft cannot supersede the verified root.
        }
        return draft!=null&&verified.object.equals(draft.key);
    }
    private CloudIndex.Commit pending(String slot,BooleanSupplier live)throws IOException{
        byte[] record=outbox.load(slot);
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
        return stage("pending",sequence,authorized,completeCensus,live,progress);
    }
    void stageFirstVisible(List<CloudIndex.Row> authorized,BooleanSupplier live)throws IOException {
        stage("first-visible",1,authorized,true,live,null);
    }
    private CloudIndex.Commit stage(String slot,long sequence,List<CloudIndex.Row> authorized,boolean completeCensus,
                                    BooleanSupplier live,CloudIndex.Progress progress)throws IOException{
        guard(live);
        test(completeCensus,"Incomplete source census cannot publish changes");
        test(pending("pending",live)==null&&pending("first-visible",live)==null,
             "Resolve staged root before publishing another");
        CloudIndex.Commit exact=index.stage(author,signer,sequence,authorized,live,progress);
        if("pending".equals(slot)){outbox.remove("partial");outbox.remove("partial-attempted");}
        saveDraft(slot,exact);
        return exact; // No root PUT until exact staged bytes are durable.
    }
    private void saveDraft(String slot,CloudIndex.Commit exact)throws IOException{
        try(ByteArrayOutputStream raw=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(raw)){
            out.writeUTF(exact.key);out.write(exact.staged());out.flush();outbox.save(slot,raw.toByteArray());
        }
    }
    public CloudIndex.Head publish(CloudIndex.Checkpoint baseline,BooleanSupplier live)throws IOException{
        return publish(baseline,live,null);
    }
    CloudIndex.Head publish(CloudIndex.Checkpoint baseline,BooleanSupplier live,CloudIndex.Progress recovery)throws IOException{
        return publish("pending",baseline,live,recovery);
    }
    boolean partial(CloudIndex.Commit draft)throws IOException{
        return exactMarker("partial",draft);
    }
    boolean partialAttempted(CloudIndex.Commit draft)throws IOException{
        return exactMarker("partial-attempted",draft);
    }
    private boolean exactMarker(String slot,CloudIndex.Commit draft)throws IOException{
        byte[] record=outbox.load(slot);
        if(record==null)return false;
        try{
            test(MessageDigest.isEqual(record,text(draft.key)),"Staged checkpoint marker differs from signed root");
            return true;
        }finally{Arrays.fill(record,(byte)0);}
    }
    CloudIndex.Commit stagePartial(long sequence,List<CloudIndex.Row> authorized,BooleanSupplier live)throws IOException{
        guard(live);
        test(pending(live)==null&&!hasFirstVisible(),"Resolve staged root before a checkpoint");
        CloudIndex.Commit draft=index.stage(author,signer,sequence,authorized,live);
        // Keep the normal signed V1 pending slot. Older code will never
        // produce a second differing same-census root over this exact draft.
        outbox.remove("partial-attempted");
        outbox.save("partial",text(draft.key));
        saveDraft("pending",draft);
        return draft;
    }
    CloudIndex.Head resolvePartial(CloudIndex.Commit draft,boolean submit,BooleanSupplier live)throws IOException{
        guard(live);
        if(submit){
            // A mere failed existence check does not create an uncertain
            // write. Fence only when the immutable create is about to send.
            index.publish(draft,live,new CloudTransport.SendFence(){
                private boolean newlyMarked;
                public void beforeSend()throws IOException{
                    if(!partialAttempted(draft)){
                        newlyMarked=true;
                        outbox.save("partial-attempted",text(draft.key));
                    }
                }
                public void unsent()throws IOException{
                    if(newlyMarked)outbox.remove("partial-attempted");
                }
            });
        }else if(!index.storedRoot(draft,live))return null;
        long sequence=CloudIndex.commitSequence(draft);
        CloudIndex.Head head=index.recoverOwn(author,signer,new CloudIndex.Checkpoint(sequence,draft.key),live);
        test(head!=null&&head.object.equals(draft.key),"Unconfirmed or conflicting checkpoint root");
        return head;
    }
    void discardPartial()throws IOException{
        outbox.remove("pending");
        outbox.remove("partial");
        outbox.remove("partial-attempted");
    }
    CloudIndex.Head publishFirstVisible(BooleanSupplier live)throws IOException {
        CloudIndex.Head boot=publish("first-visible",null,live,null);
        test(boot!=null&&boot.sequence==1&&!boot.rows.isEmpty(),"Invalid first visible catalogue");
        return boot;
    }
    private CloudIndex.Head publish(String slot,CloudIndex.Checkpoint baseline,BooleanSupplier live,
                                    CloudIndex.Progress recovery)throws IOException{
        guard(live);
        CloudIndex.Commit exact=pending(slot,live);
        if(exact==null)return null;
        index.publish(exact,live);
        CloudIndex.Head accepted=index.recoverOwn(author,signer,baseline,live,recovery);
        test(accepted!=null&&accepted.object.equals(exact.key),"Unconfirmed or conflicting published root");
        return accepted; // First persist trusted milestone, then acknowledge().
    }
    public void acknowledge(CloudIndex.Head verified,BooleanSupplier live)throws IOException{
        acknowledge("pending",verified,live);
    }
    void discardFirstVisible()throws IOException{outbox.remove("first-visible");}
    private void acknowledge(String slot,CloudIndex.Head verified,BooleanSupplier live)throws IOException{
        CloudIndex.Commit exact=pending(slot,live);
        test(exact!=null&&verified!=null&&exact.key.equals(verified.object),"Cannot acknowledge unconfirmed root");
        outbox.remove(slot);
    }
}
