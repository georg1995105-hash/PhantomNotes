package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import pro.veor.notes.BoundedSourceRead;
import static pro.veor.notes.BoundedSourceRead.readSliced;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Actual writer/reader at the transport seam, with only synthetic local files
 * and a hermetic store. Recreate queue, codec and index at every Android-sized
 * work slice; simulate response loss after the immutable manifest PUT. */
public final class CloudWriterRestartTest {
    private static final String VAULT="00112233445566778899aabbccddeeff",
        A="aaaabbbbccccddddeeeeffff00001111",B="11112222333344445555666677778888",
        C="88887777666655554444333322221111",BUCKET="synthetic-bucket";
    private static final byte[] RECOVERY=new byte[32];
    private interface Step{void run()throws IOException;}
    private static final class S3 implements PackedFiles.Store,CloudIndex.Store {
        final NavigableMap<String,byte[]> values=new TreeMap<>();
        boolean lose;
        int packPuts,packGets,rootPuts,rangeBytes,ops;
        public byte[] get(String object,int max)throws IOException {
            ops++;
            byte[] body=values.get(object);
            if(body==null)return null;
            if(body.length>max)throw new IOException("Bound violated");
            if(object.contains("/pack/"))packGets++;
            return body.clone();
        }
        public void put(String object,byte[] encrypted)throws IOException {
            ops++;
            if(values.putIfAbsent(object,encrypted.clone())!=null)throw new AssertionError("Unexpected retry PUT");
            if(object.contains("/pack/"))packPuts++;
            if(object.contains("/catalog/")){
                rootPuts++;
                if(lose){lose=false;throw new IOException("synthetic response lost");}
            }
        }
        public byte[] range(String object,long offset,int count,long total)throws IOException{
            byte[] bytes=values.get(object);
            if(bytes==null||bytes.length!=total||offset<0||offset+count>bytes.length)throw new IOException();
            rangeBytes+=count;
            return Arrays.copyOfRange(bytes,(int)offset,(int)offset+count);
        }
        public List<String> list(String prefix,int max){
            ops++;
            List<String> keys=new ArrayList<>();
            for(String key:values.tailMap(prefix).keySet()){
                if(!key.startsWith(prefix))break;
                keys.add(key);if(keys.size()>=max)break;
            }
            return keys;
        }
    }
    private static final class Original implements PackedFiles.Source {
        final byte[] asset;
        long visits;
        Original(byte[] bytes){this.asset=bytes;}
        public InputStream open(){return new ByteArrayInputStream(asset);}
        public byte[] read(long offset,int count){visits+=count;return Arrays.copyOfRange(asset,(int)offset,(int)offset+count);}
    }
    private static KeyPair key()throws Exception{
        KeyPairGenerator kg=KeyPairGenerator.getInstance("EC");kg.initialize(256);return kg.generateKeyPair();
    }
    private static void must(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    private static void denied(Step operation)throws Exception {try{operation.run();}catch(IOException reject){return;}throw new AssertionError("Invalid operation accepted");}
    private static CloudWriter writer(Path root,S3 store,String id,KeyPair principal,CloudRoster.Verified trust)throws IOException {
        Files.createDirectories(root);
        PackedFiles files=new PackedFiles(VAULT,RECOVERY,store);CloudIndex index=new CloudIndex(VAULT,RECOVERY,store);
        CloudMilestones marks=CloudMilestones.admitted(root.resolve("heads"),trust,true);
        return new CloudWriter(root.resolve("queued"),id,principal,trust,RECOVERY,files,index,marks);
    }
    private static void tamper(Path dir,S3 store,KeyPair principal,KeyPair other,CloudRoster.Verified trust,
                               List<CloudBatch.FileEntry> files,Path cycle)throws Exception{
        CloudOutbox records=new CloudOutbox(cycle,VAULT,A,RECOVERY);
        byte[] receipt=records.load("checked-0"),page=records.load("page-0");
        must(receipt!=null&&page!=null,"Missing verification receipts");
        Step resume=()->writer(dir,store,A,principal,trust).step(files,id->{throw new AssertionError("Reopened original");},
                                                               64,1,()->true,()->true);
        // Attacker has the shared recovery key and can re-encrypt an outbox
        // entry. This must not be enough to forge writer authorization.
        byte[] forged=receipt.clone();forged[forged.length-1]^=1;
        records.save("checked-0",forged);denied(resume);
        records.save("checked-0",records.load("checked-64"));denied(resume);
        records.save("checked-0",receipt);
        byte[] draft=new CloudOutbox(dir.resolve("queued"),VAULT,A,RECOVERY).load("cursor");
        String scope;
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(draft))){scope=in.readUTF()+"/"+in.readUTF();}
        CloudIndex cold=new CloudIndex(VAULT,RECOVERY,store);
        CloudIndex.Progress proof=cold.new Progress(records,A,principal,scope);
        denied(()->proof.remember(0,List.of(new CloudIndex.Row("i0","0.jpg","image/jpeg","Camera",
                                      hex(hash(text("unknown"))),32,50))));
        CloudIndex.Row known=new CloudBatch(records,new PackedFiles(VAULT,RECOVERY,store),cold,A,principal)
                .completed("i0",()->true);
        cold.new Progress(records,A,other,scope).remember(0,List.of(known));denied(resume);
        cold.new Progress(records,A,principal,scope+"0").remember(0,List.of(known));denied(resume);
        records.save("checked-0",receipt);
        byte[] broken=page.clone();broken[broken.length-1]^=1;
        records.save("page-0",broken);denied(resume);
        records.save("page-0",page);
        must(store.rootPuts==0,"Invalid progress published a root");
        // Crash before a receipt reaches disk: the original 64 authenticated
        // item records survive, so remote descriptor verification must resume.
        records.remove("checked-0");
    }
    private static void largeLibrary(Path dir,KeyPair principal,KeyPair other,CloudRoster.Verified trust)throws Exception{
        S3 store=new S3();List<CloudBatch.FileEntry> files=new ArrayList<>();
        // Simulate 100 ms per remote operation and a 600 ms job. Even seven
        // pages cannot all be read in one slice, let alone written. No sleeping.
        final int count=1001,deadlineMs=600,latencyMs=100;
        for(int i=0;i<count;i++)files.add(new CloudBatch.FileEntry("i"+i,i+".jpg","image/jpeg","Camera",32,50));
        CloudWriter.Source assets=id->new Original(hash(text(id)));
        for(int i=0;i<count/64;i++){
            CloudWriter.Result work=writer(dir,store,A,principal,trust).step(files,assets,64,1,()->true,()->true);
            must(!work.complete&&work.checked==(i+1)*64&&store.rootPuts==0,"Incomplete library published");
        }
        // Stop just short of finalization. Each retry below recreates the index,
        // queue, milestones, signer checks and codecs (no in-memory progress).
        writer(dir,store,A,principal,trust).step(files,assets,count%64-1,1,()->true,()->true);
        Path queue=dir.resolve("queued"),cycle;
        try(java.util.stream.Stream<Path> list=Files.list(queue)){cycle=list.filter(Files::isDirectory).findFirst().get();}
        CloudOutbox state=new CloudOutbox(queue,VAULT,A,RECOVERY);
        CloudWriter.Result complete=null;int jobs=0;
        boolean attacked=false,replayChecked=false,restored=false;
        for(;jobs<100&&complete==null;jobs++){
            final int start=store.ops;
            try{
                CloudWriter.Result work=writer(dir,store,A,principal,trust).step(files,assets,64,1,()->true,
                        ()->(store.ops-start)*latencyMs<deadlineMs);
                if(work.complete)complete=work;
            }catch(InterruptedIOException deadline){
                must((store.ops-start)*latencyMs>=deadlineMs,"Unexpected stop");
            }
            must((store.ops-start)*latencyMs<=deadlineMs,"Operation exceeded synthetic budget");
            if(!attacked&&Files.exists(cycle.resolve("page-0.bin"))){
                tamper(dir,store,principal,other,trust,files,cycle);attacked=true;
            }else if(attacked&&!restored){
                must(store.ops-start==deadlineMs/latencyMs&&Files.exists(cycle.resolve("checked-0.bin"))&&
                    store.rootPuts==0,"Missing proof bypassed remote verification or progress was lost");
                restored=true;
            }
            if(!replayChecked&&state.has("replay-0")){
                byte[] original=state.load("replay-0"),altered=original.clone();altered[altered.length-1]^=1;
                state.save("replay-0",altered);
                denied(()->writer(dir,store,A,principal,trust).step(files,assets,64,1,()->true,()->true));
                must(CloudMilestones.admitted(dir.resolve("heads"),trust,false).get(A)==null,
                    "Unverified readback advanced the high-water mark");
                state.save("replay-0",original);replayChecked=true;
            }
        }
        must(attacked&&restored&&replayChecked&&jobs<40,"No bounded recovery of missing proof");
        must(!state.has("replay-0")&&!Files.exists(cycle),"Successful sync retained transient metadata");
        must(complete!=null&&jobs>1,"Large catalog never crossed the finalization deadline in "+jobs+" cold jobs");
        must(complete.verified!=null&&complete.verified.rows.size()==count&&store.rootPuts==1&&
            store.packPuts==count&&store.packGets==count,"Replayed payload or unverified catalog");
        CloudIndex read=new CloudIndex(VAULT,RECOVERY,store);
        CloudIndex.Head head=read.latest(A,principal.getPublic(),null,()->true);
        must(head.object.equals(complete.verified.object)&&head.rows.size()==count,"Wrong cold root");
        for(CloudIndex.Row row:head.rows)try(CloudRoute stream=CloudRoute.open(new PackedFiles(VAULT,RECOVERY,store),read,row,null,()->true)){
            must(Arrays.equals(stream.read(0,32),hash(text(row.id))),"Broken descriptor or identity");
        }
        System.out.println("PASS: "+count+" exact originals, "+jobs+" short cold jobs including loss of 64 proofs, rejected wrong writer/scope/offset, tamper, one signed head");
    }
    private static void drainHealthyLease(Path dir,KeyPair principal,CloudRoster.Verified trust)throws Exception{
        S3 store=new S3();AtomicBoolean active=new AtomicBoolean(true);
        List<CloudBatch.FileEntry> files=List.of(new CloudBatch.FileEntry("i0","a","application/octet-stream","",32,50),
            new CloudBatch.FileEntry("i1","b","application/octet-stream","",32,50),
            new CloudBatch.FileEntry("i2","c","application/octet-stream","",32,50));
        CloudWriter.Source assets=id->new Original(hash(text(id)));
        List<Integer> shown=new ArrayList<>();
        CloudWriter.Result first=writer(dir,store,A,principal,trust).drain(files,assets,1,1,8,()->true,active::get,
            (count,total)->{must(total==3,"wrong progress scope");shown.add(count);if(count==1)active.set(false);});
        must(!first.complete&&first.checked==1&&shown.equals(List.of(0,1))&&store.packPuts==1&&store.rootPuts==0,
            "soft cut discarded or sent past durable progress");
        CloudWriter.Result resumed=writer(dir,store,A,principal,trust).drain(files,assets,1,1,8,()->true,()->true,
            (count,total)->shown.add(count));
        must(resumed.complete&&resumed.checked==3&&shown.equals(List.of(0,1,1,2,2,3))&&store.packPuts==3&&store.rootPuts==1,
            "healthy continuation waited for extra Android jobs or duplicated prior progress");
        System.out.println("PASS: live progress follows durable cursor, soft cutoff stops lease, two healthy waves resume in one lease");
    }

    private static void storageRangeRegression(Path dir,KeyPair principal,CloudRoster.Verified trust)throws Exception{
        final int storageCap=256*1024;
        byte[] bytes=new byte[BLOCK+37];new Random(59).nextBytes(bytes);
        List<CloudBatch.FileEntry> files=List.of(new CloudBatch.FileEntry("source","Large.bin","application/octet-stream","Download",bytes.length,42));
        S3 store=new S3();int[] requests={0};
        BoundedSourceRead.Slice protectedRead=(offset,length)->{
            if(length>storageCap)throw new IOException("Invalid range");
            must(offset>=0&&offset+length<=bytes.length,"subread escaped file bounds");
            requests[0]++;
            return Arrays.copyOfRange(bytes,(int)offset,(int)offset+length);
        };
        PackedFiles.Source previous=new PackedFiles.Source(){
            public InputStream open(){return new ByteArrayInputStream(bytes);}
            public byte[] read(long offset,int count)throws IOException{return protectedRead.read(offset,count);}
        };
        // Same pending queue and owner scope as a device that failed before
        // upgrading. Bypassing the bridge reproduces the old COPY failure.
        denied(()->writer(dir,store,A,principal,trust).step(files,id->previous,1,1,()->true,()->true));
        must(store.values.isEmpty()&&requests[0]==0&&new CloudOutbox(dir.resolve("queued"),VAULT,A,RECOVERY).has("cursor"),
            "old adapter did not fail before the first PUT");
        PackedFiles.Source repaired=new PackedFiles.Source(){
            public InputStream open()throws IOException{return previous.open();}
            public byte[] read(long offset,int count)throws IOException{
                return readSliced(offset,count,storageCap,protectedRead,()->true);
            }
        };
        CloudWriter.Result done=writer(dir,store,A,principal,trust).step(files,id->repaired,1,1,()->true,()->true);
        must(done.complete&&done.verified.rows.size()==1&&requests[0]==10&&store.packPuts==1&&store.rootPuts==1,
            "upgraded writer did not resume and publish the exact 4+1 slices on both scan and copy");
        PackedFiles codec=new PackedFiles(VAULT,RECOVERY,store);CloudIndex index=new CloudIndex(VAULT,RECOVERY,store);
        try(CloudRoute route=CloudRoute.open(codec,index,done.verified.rows.get(0),null,()->true)){
            must(Arrays.equals(route.expectedHash(),hash(bytes))
                &&Arrays.equals(route.read(0,BLOCK),Arrays.copyOf(bytes,BLOCK))
                &&Arrays.equals(route.read(BLOCK,37),Arrays.copyOfRange(bytes,BLOCK,bytes.length)),"archive readback differed");
        }

        final long boundary=1L<<31,largeOffset=boundary-storageCap,tenGiB=10L*1024*1024*1024;
        List<byte[]> owned=new ArrayList<>();List<Long> positions=new ArrayList<>();
        byte[] assembled=readSliced(largeOffset,storageCap+1,storageCap,(offset,count)->{
            positions.add(offset);byte[] part=new byte[count];Arrays.fill(part,(byte)93);owned.add(part);return part;
        },()->true);
        must(positions.equals(List.of(largeOffset,boundary))&&assembled[0]==93&&assembled[storageCap]==93
            &&owned.get(0).length==storageCap&&owned.get(1).length==1&&owned.stream().allMatch(p->Arrays.equals(p,new byte[p.length])),
            "wrong offset crossing 2^31, one-byte tail or plaintext cleanup");
        long tailStart=tenGiB-storageCap-37;
        positions.clear();
        byte[] tail=readSliced(tailStart,storageCap+37,storageCap,(offset,count)->{
            must(offset>=tailStart&&offset+count<=tenGiB,"read escaped synthetic 10 GiB boundary");
            positions.add(offset);
            byte[] part=new byte[count];Arrays.fill(part,(byte)(offset==tenGiB-37?37:11));return part;
        },()->true);
        must(positions.equals(List.of(tailStart,tenGiB-37))&&tail.length==storageCap+37
            &&tail[storageCap-1]==11&&tail[storageCap]==37&&tail[tail.length-1]==37,
            "wrong offset or final tail near 10 GiB");
        Arrays.fill(assembled,(byte)0);Arrays.fill(tail,(byte)0);owned.clear();
        denied(()->readSliced(largeOffset,BLOCK,storageCap,(offset,count)->{
            byte[] part=new byte[count];Arrays.fill(part,(byte)93);owned.add(part);return part;
        },()->owned.size()<2));
        must(owned.size()==2&&owned.stream().allMatch(p->Arrays.equals(p,new byte[p.length])),
            "storage continued after revocation or returned unwiped intermediate bytes");
        byte[] shortPart=new byte[]{93};
        denied(()->readSliced(0,2,storageCap,(off,count)->shortPart,()->true));
        must(shortPart[0]==0,"short local read retained plaintext");
        denied(()->readSliced(Long.MAX_VALUE,2,storageCap,(off,count)->{throw new AssertionError("overflow touched storage");},()->true));
        denied(()->readSliced(0,BLOCK+1,storageCap,(off,count)->{throw new AssertionError("oversized cloud range touched storage");},()->true));
        must(readSliced(0,0,storageCap,(off,count)->{throw new AssertionError("zero read touched storage");},()->true).length==0,
            "zero length changed");
        System.out.println("PASS: prior writer failure before PUT recovered in-place; 1 MiB + tail scanned and copied through 256 KiB cap; exact readback, long offsets, short read and revocation");
    }
    public static void main(String[] args)throws Exception{
        new Random(28).nextBytes(RECOVERY);
        KeyPair admin=key(),ka=key(),kb=key(),kc=key();
        byte[] roster=CloudRoster.sign(VAULT,1,1L<<30,List.of(new CloudRoster.Member(A,"A",ka.getPublic(),1L<<29),
               new CloudRoster.Member(B,"B",kb.getPublic(),1L<<29),new CloudRoster.Member(C,"C",kc.getPublic(),0)),admin.getPrivate());
        CloudRoster.Verified trust=CloudRoster.verify(VAULT,1,admin.getPublic(),roster);
        Path dir=Files.createTempDirectory("notes-bucket-writer-");
        try{
            drainHealthyLease(dir.resolve("protected-lease"),ka,trust);
            storageRangeRegression(dir.resolve("protected-range"),ka,trust);
            largeLibrary(dir.resolve("large"),ka,kb,trust);
            Path aw=dir.resolve("aw"),bw=dir.resolve("bw");S3 store=new S3();
            byte[] asset=new byte[3*PER_PACK*BLOCK+37],other=new byte[79];new Random(7).nextBytes(asset);
            new Random(8).nextBytes(other);
            CloudBatch.FileEntry file=new CloudBatch.FileEntry("movie","Проверка.mp4","video/mp4","DCIM/Camera",asset.length,38);
            CloudBatch.FileEntry extra=new CloudBatch.FileEntry("movie","Проверка.mp4","video/mp4","DCIM/Camera",other.length,38);
            List<CloudBatch.FileEntry> originals=List.of(file);
            Original a=new Original(asset),b=new Original(other);
            for(int stage=0;stage<3;stage++){
                CloudWriter.Result work=writer(aw,store,A,ka,trust).step(originals,id->a,1,1,()->true,()->true);
                must(!work.complete&&store.values.isEmpty(),"Nothing publishable before full SHA");
                must(a.visits==(long)(stage+1)*PER_PACK*BLOCK,"Hash offset restarted instead of resumed");
            }
            int draft=0;
            while(store.packPuts<3){
                CloudWriter.Result work=writer(aw,store,A,ka,trust).step(originals,id->a,1,1,()->true,()->true);
                must(!work.complete&&store.rootPuts==0,"Incomplete draft must not be visible");
                if(++draft>8)throw new AssertionError("No durable progress");
            }
            store.lose=true;
            denied(()->writer(aw,store,A,ka,trust).step(originals,id->a,1,1,()->true,()->true));
            must(!store.lose&&store.rootPuts==1&&store.packPuts==4,"Lost reply after exact root PUT");
            long noRead=a.visits;
            CloudWriter.Result restored=writer(aw,store,A,ka,trust).step(originals,id->{throw new AssertionError("Original reopened after manifest response loss");},1,1,()->true,()->true);
            must(restored.complete&&restored.verified!=null&&a.visits==noRead&&store.rootPuts==1,"Exact manifest recovered");
            int checkedPacks=store.packGets;boolean done=false;
            for(int attempt=0;attempt<7&&!done;attempt++)
                done=writer(aw,store,A,ka,trust).step(originals,id->a,1,1,()->true,()->true).complete;
            must(done&&store.packPuts==4&&store.packGets==checkedPacks&&store.rootPuts==1,"Duplicate sync reread pack or PUT");
            denied(()->writer(aw,store,A,ka,trust).step(List.of(),id->a,1,1,()->false,()->true));
            must(store.rootPuts==1,"Incomplete scan published a tombstone");
            CloudWriter.Result member2=writer(bw,store,B,kb,trust).step(List.of(extra),id->b,1,1,()->true,()->true);
            must(member2.complete&&store.rootPuts==2,"Second author must stay independent");

            // A reuses same filename/size/date/id with changed contents. Do not treat it as original hash.
            byte[] changed=asset.clone();changed[15]^=1;
            Original newer=new Original(changed);
            CloudIndex.Head newest=null;
            for(int attempt=0;attempt<13&&newest==null;attempt++){
                CloudWriter.Result update=writer(aw,store,A,ka,trust).step(originals,id->newer,1,1,()->true,()->true);
                if(update.complete)newest=update.verified;
            }
            must(newest!=null&&newest.sequence==2&&store.rootPuts==3,"Same metadata hides new contents");
            final CloudIndex.Head authored=newest;
            Map<String,CloudIndex.Checkpoint> witnesses=Map.of(A,new CloudIndex.Checkpoint(authored.sequence,authored.object));
            final long now=System.currentTimeMillis();
            byte[] invite=CloudGrant.make(VAULT,BUCKET,C,now+CloudGrant.DEFAULT_TTL_MS,now,admin,roster,witnesses);
            String owner=CloudGrant.fingerprint(admin.getPublic());
            denied(()->CloudGrant.verify(invite,VAULT,BUCKET,C,kc.getPublic(),CloudGrant.fingerprint(kb.getPublic()),1,now));
            denied(()->CloudGrant.verify(invite,VAULT,BUCKET,C,kc.getPublic(),owner,1,now+2*CloudGrant.DEFAULT_TTL_MS));
            CloudGrant.Verified open=CloudGrant.restore(invite,VAULT,BUCKET,C,kc.getPublic(),owner,1,now+2*CloudGrant.DEFAULT_TTL_MS);
            CloudMilestones reader=CloudMilestones.admitted(dir.resolve("fresh-viewer"),trust,true);
            reader.acceptWitnesses(trust,open.witnesses);
            CloudIndex read=new CloudIndex(VAULT,RECOVERY,store);
            CloudIndex.Head ha=read.latest(A,ka.getPublic(),reader.get(A),()->true);
            CloudIndex.Head hb=read.latest(B,kb.getPublic(),reader.get(B),()->true);
            int writesBeforeProjection=store.rootPuts+store.packPuts;
            CloudArchiveProjection writerProjection=CloudArchiveProjection.read(read,trust,
                CloudMilestones.admitted(aw.resolve("heads"),trust,false),()->true);
            CloudArchiveProjection viewerProjection=CloudArchiveProjection.read(read,trust,reader,()->true);
            must(writerProjection.items.size()==2&&viewerProjection.items.size()==2&&
                writerProjection.logicalBytes==viewerProjection.logicalBytes&&viewerProjection.logicalBytes==changed.length+other.length&&
                store.rootPuts+store.packPuts==writesBeforeProjection,"Writer and viewer did not project every author independently");
            final PackedFiles codec=new PackedFiles(VAULT,RECOVERY,store);
            try(CloudRoute stream=CloudRoute.open(new PackedFiles(VAULT,RECOVERY,store),read,ha.rows.get(0),
                                                null,()->true)){
                must(Arrays.equals(stream.expectedHash(),hash(changed)),"Not the latest whole SHA");
                byte[] sample=stream.read(changed.length-37,37);
                must(Arrays.equals(sample,Arrays.copyOfRange(changed,changed.length-37,changed.length)),"Cold seek differs");
                must(store.rangeBytes==37+TAG,"Unexpected read amplification");
            }
            final int networkBefore=store.rangeBytes;
            try(CloudRoute exact=CloudRoute.open(codec,read,ha.rows.get(0),(off,n)->Arrays.copyOfRange(changed,(int)off,(int)off+n),()->true)){
                must(Arrays.equals(exact.read(8,16),Arrays.copyOfRange(changed,8,24))&&store.rangeBytes==networkBefore,
                    "Exact healthy LAN unnecessarily touched S3");
            }
            final java.util.concurrent.CountDownLatch stop=new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.atomic.AtomicInteger stalls=new java.util.concurrent.atomic.AtomicInteger();
            try(CloudRoute stalled=CloudRoute.open(codec,read,ha.rows.get(0),(off,n)->{
                stalls.incrementAndGet();
                try{new java.util.concurrent.CountDownLatch(1).await();throw new AssertionError();}
                catch(InterruptedException canceled){stop.countDown();throw new InterruptedIOException();}
            },()->true)){
                long start=System.nanoTime();
                must(Arrays.equals(stalled.read(0,16),Arrays.copyOfRange(changed,0,16)),"Cloud fallback returned another version");
                long millis=(System.nanoTime()-start)/1_000_000;
                must(millis>=1300&&millis<3200&&stop.await(1,java.util.concurrent.TimeUnit.SECONDS),
                    "LAN wait was not bounded/cancelled: "+millis);
                stalled.read(3L*BLOCK,16);
                must(stalls.get()==1&&stalled.cloudOnly(),"Stalled source delayed more than one range");
            }
            try(CloudRoute wrong=CloudRoute.open(codec,read,ha.rows.get(0),(off,n)->Arrays.copyOfRange(asset,(int)off,(int)off+n),()->true)){
                must(Arrays.equals(wrong.read(0,16),Arrays.copyOfRange(changed,0,16))&&wrong.cloudOnly(),
                    "Same-size different LAN data contaminated the archive");
            }
            must(hb.rows.get(0).id.equals(ha.rows.get(0).id)&&!hb.rows.get(0).descriptor.equals(ha.rows.get(0).descriptor),"Duplicate author lost");
            byte[] next=CloudRoster.sign(VAULT,2,1L<<29,List.of(new CloudRoster.Member(A,"A",ka.getPublic(),1L<<29),
                  new CloudRoster.Member(C,"C",kc.getPublic(),0)),admin.getPrivate());
            CloudRoster.Verified revoked=CloudRoster.verify(VAULT,2,admin.getPublic(),next);
            CloudMilestones second=CloudMilestones.admitted(dir.resolve("fresh-viewer"),revoked,false);
            must(second.epoch()==2&&second.get(A).object.equals(authored.object)&&second.get(B)==null,"Epoch disaster");
            denied(()->second.acceptHead(revoked,hb));
            CloudOutbox privateQueue=new CloudOutbox(dir.resolve("private"),VAULT,A,RECOVERY);
            privateQueue.save("pending",new byte[]{1,2,3});
            byte[] altered=Files.readAllBytes(dir.resolve("private/pending.bin"));altered[altered.length-1]^=1;
            Files.write(dir.resolve("private/pending.bin"),altered);denied(()->privateQueue.load("pending"));
            System.out.println("PASS: bounded SHA + receipt restarts, lost commit retained, no duplicate payload transfer, exact changed revision, owner witnesses, two-author projections, bounded exact LAN fallback, cold seek, epoch revocation and encrypted outbox tamper");
        }finally{
            try(java.util.stream.Stream<Path> files=Files.walk(dir)){
                for(Path item:(Iterable<Path>)files.sorted(Comparator.reverseOrder())::iterator)Files.deleteIfExists(item);
            }
        }
    }
}
