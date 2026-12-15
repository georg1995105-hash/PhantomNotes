package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Run the same projection->ledger->writer sequence as the Android backend
 * against virtual HTTPS delays. No APK, provider account or device is used. */
public final class SharedReadRestartTest {
    private static final String VAULT="00112233445566778899aabbccddeeff",
        A="00000000000000000000000000000001",B="00000000000000000000000000000002",
        W="00000000000000000000000000000003";
    private static final byte[] RECOVERY=new byte[32];
    private static final long SHARE=1L<<29, VIRTUAL_MARGIN=500, SOFT=1700, REMOTE_MS=100;
    private interface Step {void run()throws IOException;}
    private static void must(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    private static void denied(Step step)throws IOException{
        try{step.run();}catch(IOException safe){return;}
        throw new AssertionError("Unsafe state admitted");
    }
    private static KeyPair key()throws Exception{
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(256);return gen.generateKeyPair();
    }
    private static final class S3 implements CloudIndex.Store,PackedFiles.Store {
        final NavigableMap<String,byte[]> values=new TreeMap<>();
        long ms;
        int puts,pageReads;
        CloudLedger quota;
        public List<String> list(String prefix,int max){
            ms+=REMOTE_MS;
            List<String> found=new ArrayList<>();
            for(String key:values.tailMap(prefix).keySet()){
                if(!key.startsWith(prefix))break;
                found.add(key);if(found.size()==max)break;
            }
            return found;
        }
        public byte[] get(String object,int max)throws IOException{
            ms+=REMOTE_MS;
            byte[] data=values.get(object);
            if(data!=null)must(data.length<=max,"Oversized GET");
            if(object.contains("/meta/"))pageReads++;
            return data==null?null:data.clone();
        }
        public void put(String object,byte[] encrypted)throws IOException {
            ms+=REMOTE_MS;
            if(quota!=null)quota.reserve(object,encrypted.length);
            must(values.putIfAbsent(object,encrypted.clone())==null,"Duplicate PUT");
            puts++;
        }
        public byte[] range(String object,long offset,int count,long total){
            throw new AssertionError("Projection should not download originals");
        }
    }
    private static final class Original implements PackedFiles.Source {
        final byte[] data;
        Original(String id){data=hash(text(id));}
        public InputStream open(){return new ByteArrayInputStream(data);}
        public byte[] read(long offset,int count){return Arrays.copyOfRange(data,(int)offset,(int)offset+count);}
    }
    private static CloudIndex.Commit seed(S3 bucket,String id,KeyPair signer,int count)throws IOException{
        CloudIndex index=new CloudIndex(VAULT,RECOVERY,bucket);PackedFiles codec=new PackedFiles(VAULT,RECOVERY,bucket);
        Original original=new Original(id);Scan scan=codec.scan(original,32,()->true);
        String ref=index.descriptor(codec,codec.complete(scan,List.of(codec.sendPack(original,scan,0,()->true))),()->true);
        List<CloudIndex.Row> rows=new ArrayList<>();
        for(int i=0;i<count;i++)rows.add(new CloudIndex.Row("f"+i,"asset"+i,"image/jpeg","Camera",ref,32,1));
        CloudIndex.Commit root=index.stage(id,signer,1,rows,()->true);
        index.publish(root,()->true);return root;
    }
    private static CloudArchiveProjection cold(Path work,CloudRoster.Verified trust,S3 bucket,boolean resume,
                                               BooleanSupplier live)throws IOException{
        CloudIndex index=new CloudIndex(VAULT,RECOVERY,bucket);
        CloudMilestones high=CloudMilestones.admitted(work.resolve("heads"),trust,true);
        return resume?CloudArchiveProjection.readStaged(index,trust,high,work.resolve("stage"),RECOVERY,live):
                CloudArchiveProjection.read(index,trust,high,live);
    }
    public static void main(String[] args)throws Exception{
        Path work=Files.createTempDirectory("shared-read-");
        try {
            KeyPair a=key(),b=key(),w=key(),owner=key();S3 bucket=new S3();
            CloudRoster.Member am=new CloudRoster.Member(A,"A",a.getPublic(),SHARE),bm=new CloudRoster.Member(B,"B",b.getPublic(),SHARE),
                wm=new CloudRoster.Member(W,"Writer",w.getPublic(),SHARE);
            CloudRoster.Verified trust=CloudRoster.verify(VAULT,1,owner.getPublic(),
                CloudRoster.sign(VAULT,1,3*SHARE,List.of(am,bm,wm),owner.getPrivate()));
            CloudIndex.Commit first=seed(bucket,A,a,1001),second=seed(bucket,B,b,1201);
            final int baseline=bucket.puts;
            for(int job=0;job<12;job++){
                long start=bucket.ms;
                try {
                    // Previous Android ordering: writer is not reached until
                    // the memory-only whole projection leaves the HTTPS margin.
                    cold(work,trust,bucket,false,()->bucket.ms-start<SOFT+VIRTUAL_MARGIN);
                    must(bucket.ms-start>=SOFT,"Previous entry unexpectedly leaves write budget");
                }catch(InterruptedIOException interrupted){
                    must(bucket.ms-start>=SOFT+VIRTUAL_MARGIN,"Unexpected interruption");
                }
            }
            must(bucket.puts==baseline,"Read path wrote objects");
            int jobs=0,tamperReads=0;boolean done=false,tampered=false;
            Path ledgerFile=work.resolve("quota");
            for(;jobs<15&&!done;jobs++){
                long start=bucket.ms;
                try{
                    CloudArchiveProjection view=cold(work,trust,bucket,true,()->bucket.ms-start<SOFT);
                    must(view.items.size()==2202&&view.logicalBytes==2202*32,"Incomplete or wrong projection");
                    must(view.labels.size()==3,"Missing admitted identity");
                    // Before the first legitimate reservation, a tampered/unknown
                    // private quota journal must still prevent all data PUTs.
                    if(Files.notExists(ledgerFile))denied(()->new CloudLedger(ledgerFile.toFile(),SHARE,false).close());
                    try(CloudLedger quota=new CloudLedger(ledgerFile.toFile(),SHARE,true)){
                        bucket.quota=quota;
                        CloudWriter writer=new CloudWriter(work.resolve("writer"),W,w,trust,RECOVERY,
                            new PackedFiles(VAULT,RECOVERY,bucket),new CloudIndex(VAULT,RECOVERY,bucket),
                            CloudMilestones.admitted(work.resolve("heads"),trust,false));
                        CloudWriter.Result result=writer.step(List.of(new CloudBatch.FileEntry("local","local.jpg",
                            "image/jpeg","Camera",32,1)),Original::new,64,1,()->true,()->bucket.ms-start<SOFT);
                        done=result.complete;
                    }finally{bucket.quota=null;}
                }catch(InterruptedIOException interrupted){must(bucket.ms-start>=SOFT,"Unexpected interruption");}
                if(!tampered){
                    Path stage=work.resolve("stage");
                    CloudOutbox pages=new CloudOutbox(stage.resolve(A),VAULT,A,RECOVERY);
                    byte[] page=pages.load("replay-0");
                    must(page!=null&&bucket.puts==baseline,"First cold job failed to stage only verified bytes");
                    page[page.length-1]^=1;pages.save("replay-0",page);tampered=true;tamperReads=bucket.pageReads;
                    // Warm staging cannot cover for new root corruption. Cache
                    // still contains every page ever read from the first root.
                    byte[] header=bucket.values.get(first.key);header[header.length-1]^=1;
                    denied(()->cold(work,trust,bucket,true,()->true));
                    header[header.length-1]^=1;
                }
            }
            must(done&&jobs>1&&bucket.pageReads>tamperReads,"Writer never got time or reused corrupt page");
            CloudIndex.Head written=new CloudIndex(VAULT,RECOVERY,bucket).latest(W,w.getPublic(),null,()->true);
            must(written!=null&&written.rows.size()==1&&written.rows.get(0).id.equals("local"),"No exact signed new head");
            int writeEnd=bucket.puts;
            // The second author's namespace cannot authenticate bytes signed by A.
            byte[] secondBody=bucket.values.put(second.key,first.staged());
            denied(()->cold(work,trust,bucket,true,()->true));
            bucket.values.put(second.key,secondBody);
            CloudRoster.Verified revoked=CloudRoster.verify(VAULT,2,owner.getPublic(),
                CloudRoster.sign(VAULT,2,2*SHARE,List.of(am,wm),owner.getPrivate()));
            CloudArchiveProjection afterRevocation=cold(work,revoked,bucket,true,()->true);
            must(afterRevocation.items.size()==1002&&afterRevocation.items.stream().noneMatch(r->r.author.equals(B)),
                "Revoked author's staged metadata visible");
            denied(()->cold(work,trust,bucket,true,()->true));
            must(bucket.puts==writeEnd,"Forgery/revocation modified the bucket");
            System.out.println("PASS: 2202 prior rows, previous flow starved in 12 cold jobs, staged read + writer completed in "+
                jobs+" cold jobs; corrupted page refetched, corrupted/foreign root, unknown ledger and roster rollback denied, revoked author absent");
        }finally{
            try(java.util.stream.Stream<Path> files=Files.walk(work)){
                for(Path f:(Iterable<Path>)files.sorted(Comparator.reverseOrder())::iterator)Files.deleteIfExists(f);
            }
        }
    }
}
