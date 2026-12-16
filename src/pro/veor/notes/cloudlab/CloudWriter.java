package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.PackedFiles.*;
import static pro.veor.notes.cloudlab.CloudIndex.guard;

/** Bounded file work and an append-only per-writer cloud catalogue.
 * No cloud tombstone is inferred from filesystem absence or a partial census.
 * Archive files never pass through an upload source. */
public final class CloudWriter {
    // At most one extra signed head for the first-ever files under this writer.
    // Avoid a new full snapshot every slice: v1 catalogue history is bounded.
    private static final int FIRST_VISIBLE_ROWS=4, MIN_FIRST_VISIBLE_CENSUS=8;
    private static final int HINT_LIMIT=128*8; // maxFiles * steps
    public static boolean roomForFirstSnapshot(int files,long cap,long reserved,long ordinary){
        long preview=CloudIndex.PAGE_MAX+128L+64L*1024;
        return files>=MIN_FIRST_VISIBLE_CENSUS&&cap>=0&&reserved>=0&&ordinary>=0&&reserved<=cap
            &&ordinary<=cap-reserved&&preview<=cap-reserved-ordinary;
    }
    public interface Source {
        // With the shared CloudTransport the Android source supports independent
        // opens and concurrent positional reads, never a shared stream cursor.
        PackedFiles.Source open(String id)throws IOException;
    }
    public static final class Result {
        public final boolean complete;
        public final int checked,total;
        public final CloudIndex.Head verified;
        Result(boolean complete,int checked,int total,CloudIndex.Head verified){
            this.complete=complete;this.checked=checked;this.total=total;this.verified=verified;
        }
    }
    private final String author,note;
    private final boolean allowFirstVisibility,parallelPacks;
    private final CloudRoster.Verified trust;
    private final KeyPair signer;
    private final PackedFiles packs;
    private final CloudIndex index;
    private final CloudMilestones high;
    private final CloudOutbox state;
    private final Path folder;
    private final byte[] recovery;
    public CloudWriter(Path folder,String author,KeyPair signer,CloudRoster.Verified trust,byte[] recovery,
                       PackedFiles packs,CloudIndex index,CloudMilestones high)throws IOException{
        this(folder,author,signer,trust,recovery,packs,index,high,false);
    }
    public CloudWriter(Path folder,String author,KeyPair signer,CloudRoster.Verified trust,byte[] recovery,
                       PackedFiles packs,CloudIndex index,CloudMilestones high,boolean allowFirstVisibility)throws IOException{
        this(folder,author,signer,trust,recovery,packs,index,high,allowFirstVisibility,true);
    }
    public CloudWriter(Path folder,String author,KeyPair signer,CloudRoster.Verified trust,byte[] recovery,
                       PackedFiles packs,CloudIndex index,CloudMilestones high,boolean allowFirstVisibility,
                       boolean parallelPacks)throws IOException{
        this.parallelPacks=parallelPacks;
        CloudRoster.Member allocation=trust.members.get(author);
        test(allocation!=null&&allocation.reservedBytes>0&&
            MessageDigest.isEqual(allocation.signingKey.getEncoded(),signer.getPublic().getEncoded()),"Writer is not admitted");
        this.folder=folder;this.author=author;this.signer=signer;this.trust=trust;this.packs=packs;this.index=index;this.high=high;
        this.note=trust.fingerprint;this.recovery=recovery;this.allowFirstVisibility=allowFirstVisibility;
        this.state=new CloudOutbox(folder,trust.vault,author,recovery);
    }
    private static final class Cursor {
        final String cycle,census;
        final int complete;
        Cursor(String cycle,String census,int complete){this.cycle=cycle;this.census=census;this.complete=complete;}
    }
    private Cursor readCursor()throws IOException {
        byte[] raw=state.load("cursor");
        if(raw==null)return null;
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            String cycle=in.readUTF(),census=in.readUTF();int n=in.readInt();
            test(cycle.matches("[0-9a-f]{32}")&&census.matches("[0-9a-f]{64}")&&n>=0&&n<=50_000&&in.read()==-1,"Invalid cloud work cursor");
            return new Cursor(cycle,census,n);
        }finally{Arrays.fill(raw,(byte)0);}
    }
    private void saveCursor(Cursor c)throws IOException{
        try(ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(bytes)){
            out.writeUTF(c.cycle);out.writeUTF(c.census);out.writeInt(c.complete);out.flush();state.save("cursor",bytes.toByteArray());
        }
    }
    private CloudBatch batch(Cursor c)throws IOException{
        return batch(c,Collections.emptyMap());
    }
    private CloudBatch batch(Cursor c,Map<String,CloudIndex.Row> hints)throws IOException{
        return new CloudBatch(new CloudOutbox(folder.resolve(c.cycle),trust.vault,author,recovery),packs,index,author,signer,hints);
    }
    private static boolean same(CloudIndex.Row old,CloudIndex.Row next){
        return old!=null&&old.id.equals(next.id)&&old.descriptor.equals(next.descriptor)&&old.name.equals(next.name)&&
            old.path.equals(next.path)&&old.mime.equals(next.mime)&&old.size==next.size&&old.date==next.date;
    }
    private static void matches(CloudBatch.FileEntry file,CloudIndex.Row row)throws IOException{
        test(row!=null&&file.id.equals(row.id)&&file.name.equals(row.name)&&file.mime.equals(row.mime)
            &&file.path.equals(row.path)&&file.size==row.size&&file.date==row.date,"Staged row does not match the census");
    }
    private static List<CloudBatch.FileEntry> order(List<CloudBatch.FileEntry> census)throws IOException {
        test(census.size()<=50_000,"Local archive census is incomplete");
        List<CloudBatch.FileEntry> files=new ArrayList<>(census);
        files.sort(Comparator.comparing(f->f.id));
        for(int i=1;i<files.size();i++)test(!files.get(i-1).id.equals(files.get(i).id),"Duplicate original ID");
        return files;
    }
    private String censusKey(List<CloudBatch.FileEntry> ordered)throws IOException{
        MessageDigest hash=sha();
        hash.update(text(note));
        for(CloudBatch.FileEntry file:ordered){
            try(ByteArrayOutputStream key=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(key)){
                out.writeUTF(file.id);out.writeUTF(file.name);out.writeUTF(file.mime);out.writeUTF(file.path);
                out.writeLong(file.size);out.writeLong(file.date);out.flush();hash.update(key.toByteArray());
            }
        }
        return hex(hash.digest());
    }
    public interface Reports {void known(int checked,int total);}
    /** Continue successful, checkpointed steps until the existing live lease
     * ends. Still a single writer, census and transport. */
    public Result drain(List<CloudBatch.FileEntry> census,Source source,int maxFiles,int maxPacks,int steps,
                        BooleanSupplier completeCensus,BooleanSupplier live,Reports reports)throws IOException {
        test(steps>=1&&steps<=8,"Invalid lease work budget");
        Result update=null;
        Map<String,CloudIndex.Row> hints=new HashMap<>();
        for(int i=0;i<steps;i++){
            // Surface a single early publication rather than burying it in a later result.
            if(update!=null&&(update.complete||update.verified!=null||!live.getAsBoolean()))break;
            guard(live);
            update=step(census,source,maxFiles,maxPacks,completeCensus,live,reports,hints);
        }
        return update;
    }
    public Result step(List<CloudBatch.FileEntry> census,Source source,int maxFiles,int maxPacks,
                       BooleanSupplier completeCensus,BooleanSupplier live)throws IOException {
        return step(census,source,maxFiles,maxPacks,completeCensus,live,(checked,total)->{});
    }
    public Result step(List<CloudBatch.FileEntry> census,Source source,int maxFiles,int maxPacks,
                       BooleanSupplier completeCensus,BooleanSupplier live,Reports reports)throws IOException {
        return step(census,source,maxFiles,maxPacks,completeCensus,live,reports,new HashMap<>());
    }
    private Result step(List<CloudBatch.FileEntry> census,Source source,int maxFiles,int maxPacks,
                        BooleanSupplier completeCensus,BooleanSupplier live,Reports reports,
                        Map<String,CloudIndex.Row> hints)throws IOException {
        guard(live);
        // Caller still provides a snapshot for progress. A partial replacement
        // cannot cause any cloud PUT; only confirmation of an already stored
        // staged root can be done without it.
        test(maxFiles>=1&&maxFiles<=128,"Invalid job size");
        List<CloudBatch.FileEntry> files=order(census);String measured=censusKey(files);
        CloudIndex.Progress recovery=index.new Progress(state,author,signer,"published");
        CloudIndex.Head prior=index.recoverOwn(author,signer,high.get(author),live,recovery);
        if(prior!=null)high.acceptHead(trust,prior);
        Cursor c=readCursor();
        if(c!=null){
            CloudBatch stale=batch(c);
            // After an accepted PUT/lost response, LIST may lag. Verify the
            // exact signed first-visible key before dropping a stale census
            // or changing an optional high-water under an unchanged grant.
            if(prior==null&&stale.hasFirstVisible()){
                prior=stale.recoverFirstVisible(live);
                if(prior!=null)high.acceptHead(trust,prior);
            }
            CloudIndex.Commit pending=stale.pending(live);
            if(pending!=null&&prior!=null&&prior.object.equals(pending.key)){
                // Reconcile an already stored immutable root without writing.
                // This covers process death/response loss after the accepted PUT.
                stale.acknowledge(prior,live);finish(c);
                return new Result(true,c.complete,files.size(),prior);
            }
            if(!measured.equals(c.census)){
                // Scope includes signed roster fingerprint. New trust or census
                // does not acquire permission to replay a previous draft PUT.
                // Quarantine an unpublished root and begin a new measured cycle.
                hints.clear();
                if(pending==null&&!stale.hasFirstVisible()&&c.complete>0&&completeCensus.getAsBoolean()
                        &&(prior==null||prior.rows.size()<=CloudIndex.ROW_CAP-HINT_LIMIT)){
                    // Signed rows from this writer and vault are only lookup
                    // hints. Never carry the cursor, a draft, or any rows into
                    // the new catalogue. CloudBatch.unchanged must hash the
                    // current authorized bytes and authenticate the remote
                    // descriptor before reusing a pack. Bound to one lease.
                    CloudIndex.Progress old=stale.progress(c.cycle+"/"+c.census);
                    for(int i=0;i<c.complete&&i<=HINT_LIMIT-128;){
                        guard(live);
                        List<CloudIndex.Row> rows;
                        try{rows=old.restore(i);}
                        catch(InterruptedIOException stopped){throw stopped;}
                        catch(IOException damaged){
                            // Only optional LOCAL proofs from an abandoned
                            // cycle. An active cycle still fails closed.
                            guard(live);hints.clear();break;
                        }
                        if(rows==null||rows.size()>c.complete-i)break;
                        for(CloudIndex.Row row:rows)hints.put(row.id,row);
                        i+=rows.size();
                    }
                }
                if(pending!=null)state.remove("cursor");else finish(c);
                c=null;
            }else if(pending!=null){
                test(completeCensus.getAsBoolean(),"Partial census cannot resume publication");
                CloudIndex.Head sealed=stale.publish(high.get(author),live,recovery);
                high.acceptHead(trust,sealed);stale.acknowledge(sealed,live);
                finish(c);return new Result(true,c.complete,files.size(),sealed);
            }else if(stale.hasFirstVisible()){
                if(prior!=null||!allowFirstVisibility){
                    // Old clients ignore this new LOCAL staging slot. They can
                    // finish a complete V1 head under the same writer. Never
                    // replace any recovered trusted head with a stale prefix.
                    boolean alreadyVisible=prior!=null&&stale.isFirstVisible(prior,live);
                    stale.discardFirstVisible();
                    if(alreadyVisible)return new Result(false,c.complete,files.size(),prior);
                }else return publishFirst(c,files,stale,()->live.getAsBoolean()&&completeCensus.getAsBoolean());
            }
        }
        test(completeCensus.getAsBoolean(),"Partial census cannot upload");
        if(c==null){
            c=new Cursor(UUID.randomUUID().toString().replace("-",""),measured,0);saveCursor(c);
        }
        test(c.complete<=files.size(),"Invalid source cursor");
        CloudBatch job=batch(c,hints);
        if(allowFirstVisibility&&prior==null&&files.size()>=MIN_FIRST_VISIBLE_CENSUS){
            BooleanSupplier firstLive=()->live.getAsBoolean()&&completeCensus.getAsBoolean();
            if(c.complete>0&&c.complete<files.size())
                return stageFirst(c,files,job,firstLive);
            if(c.complete==0&&files.get(0).size>(long)BLOCK*PER_PACK){
                // If the first ID is a large file, stage one independent
                // small file from the same authorized full census. The index
                // cursor/order and large-file work are unchanged.
                for(int i=1;i<files.size();i++){
                    guard(firstLive);
                    CloudBatch.FileEntry file=files.get(i);
                    if(file.size<0||file.size>BLOCK)continue;
                    CloudIndex.Row item=job.completed(file.id,firstLive);
                    if(item==null)item=job.single(file,source.open(file.id),null,firstLive);
                    matches(file,item);
                    job.stageFirstVisible(Collections.singletonList(item),firstLive);
                    return publishFirst(c,files,job,firstLive);
                }
            }
        }
        Map<String,CloudIndex.Row> existing=new TreeMap<>();
        if(prior!=null)for(CloudIndex.Row row:prior.rows)existing.put(row.id,row);
        CloudIndex.Progress progress=job.progress(c.cycle+"/"+c.census);
        int start=c.complete;
        reports.known(start,files.size());
        List<CloudIndex.Row> checked=new ArrayList<>(maxFiles);
        test(maxPacks>=1&&maxPacks<=16,"Invalid work budget");
        int end=Math.min(files.size(),start+maxFiles);
        if(allowFirstVisibility&&prior==null&&files.size()>=MIN_FIRST_VISIBLE_CENSUS&&start==0)end=Math.min(end,FIRST_VISIBLE_ROWS);
        try(TransferWindow window=new TransferWindow(packs.parallelWith(index),parallelPacks)){
            while(c.complete<end){
                guard(live);test(completeCensus.getAsBoolean(),"Census changed before upload");
                int first=c.complete,count=window.files(files,first,end);
                if(count>1&&!job.scanning()){
                    List<CloudIndex.Row> rows=window.transfer(count,live,(slot,current)->{
                        test(completeCensus.getAsBoolean(),"Census changed before upload");
                        CloudBatch.FileEntry file=files.get(first+slot);
                        CloudIndex.Row known=job.completed(file.id,current);
                        return known!=null?known:job.single(file,source.open(file.id),existing.get(file.id),current);
                    });
                    for(int i=0;i<count;i++)matches(files.get(first+i),rows.get(i));
                    checked.addAll(rows);
                }else{
                    count=1;
                    CloudBatch.FileEntry next=files.get(first);
                    CloudIndex.Row ready=job.completed(next.id,live);
                    if(ready==null)ready=job.item(next,source.open(next.id),maxPacks,existing.get(next.id),live,window);
                    if(ready==null)break;
                    matches(next,ready);checked.add(ready);
                }
                // A failed wave leaves only its individually confirmed items.
                // Cursor, progress, manifest and high-water marks remain ordered.
                c=new Cursor(c.cycle,c.census,first+count);saveCursor(c);
                reports.known(c.complete,files.size());
            }
        }finally{
            // A soft yield may persist already verified local rows but can never PUT.
            progress.remember(start,checked);
        }
        if(c.complete!=files.size()){
            if(allowFirstVisibility&&prior==null&&files.size()>=MIN_FIRST_VISIBLE_CENSUS&&c.complete>0)
                return stageFirst(c,files,job,()->live.getAsBoolean()&&completeCensus.getAsBoolean());
            return new Result(false,c.complete,files.size(),null);
        }
        boolean changed=false;
        for(int first=0;first<files.size();){
            guard(live);
            List<CloudIndex.Row> rows=progress.restore(first);
            if(rows==null){
                // Old queue or hard kill after cursor fsync: recover through the
                // original authenticated descriptor GET, never the cursor alone.
                rows=new ArrayList<>();
                try{
                    for(int i=first;i<Math.min(first+64,files.size());i++){
                        if(i>first&&progress.saved(i))break;
                        CloudBatch.FileEntry file=files.get(i);
                        CloudIndex.Row row=job.completed(file.id,live);
                        matches(file,row);rows.add(row);
                    }
                }finally{progress.remember(first,rows);}
            }
            test(rows.size()<=files.size()-first,"Progress exceeds census");
            for(CloudIndex.Row row:rows){
                matches(files.get(first++),row);
                changed|=!same(existing.put(row.id,row),row);
            }
        }
        if(!changed){finish(c);return new Result(true,files.size(),files.size(),prior);}
        guard(live);
        test(completeCensus.getAsBoolean(),"Census changed before publication");
        job.stage(prior==null?1:Math.addExact(prior.sequence,1),new ArrayList<>(existing.values()),true,live,progress);
        CloudIndex.Head sealed=job.publish(high.get(author),live,recovery);
        high.acceptHead(trust,sealed);job.acknowledge(sealed,live);
        finish(c);return new Result(true,files.size(),files.size(),sealed);
    }
    private Result stageFirst(Cursor c,List<CloudBatch.FileEntry> files,CloudBatch job,BooleanSupplier live)throws IOException{
        List<CloudIndex.Row> rows=new ArrayList<>(FIRST_VISIBLE_ROWS);
        for(int i=0;i<Math.min(c.complete,FIRST_VISIBLE_ROWS);i++){
            guard(live);
            CloudBatch.FileEntry file=files.get(i);
            CloudIndex.Row row=job.completed(file.id,live);
            matches(file,row);rows.add(row);
        }
        job.stageFirstVisible(rows,live);
        return publishFirst(c,files,job,live);
    }
    private Result publishFirst(Cursor c,List<CloudBatch.FileEntry> files,CloudBatch job,BooleanSupplier live)throws IOException{
        CloudIndex.Head sealed=job.publishFirstVisible(live);
        high.acceptHead(trust,sealed);
        job.discardFirstVisible();
        return new Result(false,c.complete,files.size(),sealed);
    }
    private void finish(Cursor c)throws IOException{
        state.remove("cursor");
        // Keep only transient readback metadata, never a permanent offline
        // catalogue. A later sync must recheck the published root and pages.
        try(DirectoryStream<Path> pages=Files.newDirectoryStream(folder,"replay-*.bin")){
            for(Path page:pages)if(Files.isRegularFile(page,LinkOption.NOFOLLOW_LINKS))Files.deleteIfExists(page);
        }
        // Random per-round child under the private vault, not S3 and not original
        // storage. An interrupted cleanup can leave harmless encrypted state.
        Path work=folder.resolve(c.cycle);
        if(Files.isDirectory(work,LinkOption.NOFOLLOW_LINKS)){
            try(DirectoryStream<Path> contents=Files.newDirectoryStream(work)){
                for(Path f:contents)if(Files.isRegularFile(f,LinkOption.NOFOLLOW_LINKS))Files.deleteIfExists(f);
            }
            Files.deleteIfExists(work);
        }
    }
}
