package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.PackedFiles.*;
import static pro.veor.notes.cloudlab.CloudTransport.*;

/** Exercise the production writer, crypto, outbox, fencing and cold reader;
 * fault only the authenticated S3 seam. No real network or user files. */
final class BulkLookaheadTest {
    private static final String V="00112233445566778899aabbccddeeff", A="00000000000000000000000000000001";
    private static final byte[] seed=new byte[32];
    private static final long CAP=64L<<20;
    private static final int COUNT=740, BLOCKED=115, SMALL=2048;
    private static final byte[] BIG=new byte[8*BLOCK];
    private static final String ALWAYS="bulk verification is stalled";
    private static KeyPair device;private static CloudRoster.Verified trust;
    private static void must(boolean condition,String failure){if(!condition)throw new AssertionError(failure);}
    private static final class S3 implements PackedFiles.Store,CloudIndex.Store{
        final Map<String,byte[]> saved=new TreeMap<>();
        boolean loseRoot;
        int puts,packs,bigPuts,bigReads;
        IOException stalled;
        public List<String> list(String prefix,int max){
            return saved.keySet().stream().filter(k->k.startsWith(prefix)).limit(max).collect(java.util.stream.Collectors.toList());
        }
        public void put(String key,byte[] encrypted)throws IOException{
            must(key.endsWith(hex(hash(encrypted))),"wrong content address");
            must(saved.putIfAbsent(key,encrypted.clone())==null,"immutable object was sent twice");
            puts++;
            if(key.contains("/pack/")){packs++;if(encrypted.length==OBJECT_MAX)bigPuts++;}
            if(loseRoot&&key.contains("/catalog/")){
                loseRoot=false;
                throw new S3Https.Status(503);
            }
        }
        public byte[] get(String key,int max)throws IOException{
            byte[] data=saved.get(key);
            if(data!=null&&key.contains("/pack/")&&data.length==OBJECT_MAX){
                bigReads++;
                if(stalled!=null)throw stalled;
            }
            must(data==null||data.length<=max,"wrong bound");
            return data==null?null:data.clone();
        }
        public byte[] range(String key,long at,int n,long total){
            byte[] b=saved.get(key);
            must(b!=null&&b.length==total&&at+n<=total,"wrong range");
            return Arrays.copyOfRange(b,(int)at,(int)at+n);
        }
    }
    private static String id(int i){return String.format(Locale.ROOT,"i%04d",i);}
    private static List<CloudBatch.FileEntry> files(int count){
        var rows=new ArrayList<CloudBatch.FileEntry>();
        for(int i=0;i<count;i++)rows.add(new CloudBatch.FileEntry(id(i),id(i)+".dat","application/octet-stream","Download",
                               i==BLOCKED?BIG.length:SMALL,42));
        return rows;
    }
    private static byte[] bytes(String id){
        if(id.equals(id(BLOCKED)))return BIG;
        byte[] array=new byte[SMALL];new Random(id.hashCode()).nextBytes(array);return array;
    }
    private static PackedFiles.Source source(String id){
        byte[] b=bytes(id);
        return new PackedFiles.Source(){
            public byte[] read(long pos,int n){return Arrays.copyOfRange(b,(int)pos,(int)pos+n);}
            public InputStream open(){return new ByteArrayInputStream(b);}
        };
    }
    private static CloudWriter.Result work(Path path,S3 s,List<CloudBatch.FileEntry> files,int max,
                 boolean additive,CloudWriter.Source originals,BooleanSupplier complete,BooleanSupplier live)throws IOException{
        return work(path,s,files,max,additive,additive,originals,complete,live);
    }
    private static CloudWriter.Result work(Path path,S3 s,List<CloudBatch.FileEntry> files,int max,
                 boolean additive,boolean auto,CloudWriter.Source originals,BooleanSupplier complete,BooleanSupplier live)throws IOException{
        var high=CloudMilestones.admitted(path.resolve("heads"),trust,true);
        var packs=new PackedFiles(V,seed,s);var index=new CloudIndex(V,seed,s);
        var writer=new CloudWriter(path.resolve("queue"),A,device,trust,seed,packs,index,high,false,false,additive,false,auto);
        return writer.step(files,originals,max,8,complete,live);
    }
    private static CloudWriter.Result run(Path path,S3 s,List<CloudBatch.FileEntry> files,int max,boolean additive)throws IOException{
        return work(path,s,files,max,additive,BulkLookaheadTest::source,()->true,()->true);
    }
    private static CloudIndex.Head read(S3 s)throws IOException{
        return new CloudIndex(V,seed,s).latest(A,device.getPublic(),null,()->true);
    }
    private static long has(CloudIndex.Head h,int i){return h.rows.stream().filter(r->r.id.equals(id(i))).count();}
    private static void expectFault(Path path,S3 s,List<CloudBatch.FileEntry> files,IOException fault)throws Exception{
        s.stalled=fault;
        try{run(path,s,files,64,true);throw new AssertionError("typed failure did not propagate");}
        catch(IOException rejected){must(rejected==fault,ALWAYS);}
    }
    static void run(Path root)throws Exception{
        var kg=KeyPairGenerator.getInstance("EC");kg.initialize(256);
        var owner=kg.generateKeyPair();device=kg.generateKeyPair();
        trust=CloudRoster.verify(V,1,owner.getPublic(),CloudRoster.sign(V,1,CAP,
            List.of(new CloudRoster.Member(A,"Phone",device.getPublic(),CAP)),owner.getPrivate()));
        new Random(73).nextBytes(BIG);
        var path=Files.createTempDirectory(root,"lookahead-");
        var s=new S3();var old=files(73);var all=files(COUNT);
        must(run(path,s,old,64,false).checked==64&&run(path,s,old,64,false).complete,"prior 73");
        must(run(path,s,all,64,false).checked==64&&run(path,s,all,51,false).checked==115,"cursor 115");
        must(read(s).rows.size()==73&&s.packs==115,"exact prior 73/115 state expected");

        // Publish the real already-checked prefix first; later work must not
        // mask its established checkpoint or count it a second time.
        var prefix=run(path,s,all,64,true);
        must(prefix.checked==115&&prefix.verified.rows.size()==115,"confirmed prefix delayed");
        int before=s.packs;
        expectFault(path,s,all,new S3Https.Status(503));
        expectFault(path,s,all,new S3Https.Timeout(TimeoutRequest.VERIFY_PACK,TimeoutPhase.RECEIVE_BODY,TimeoutKind.TOTAL_BUDGET,false,false));
        must(s.bigPuts==1&&s.packs==before+1&&read(s).rows.size()==115,"non-bulk fault opened later originals");
        var timeout=new S3Https.Timeout(TimeoutRequest.VERIFY_PACK,TimeoutPhase.RECEIVE_BODY,TimeoutKind.TOTAL_BUDGET,true,true);
        expectFault(path,s,all,timeout);

        // A re-measured census may retain verified objects, but the old
        // typed timeout cannot authorize a different cursor or ordering.
        Path stale=Files.createTempDirectory(root,"lookahead-new-census-");
        try(var paths=Files.walk(path)){for(Path child:(Iterable<Path>)paths::iterator){
            Path next=stale.resolve(path.relativize(child));
            if(Files.isDirectory(child))Files.createDirectories(next);else Files.copy(child,next);
        }}
        var copied=new S3();copied.saved.putAll(s.saved);
        var reopened=new ArrayList<String>();
        var newCensus=work(stale,copied,files(COUNT+1),1,true,id->{reopened.add(id);return source(id);},()->true,()->true);
        must(newCensus.checked==1&&newCensus.verified==null&&copied.puts==0&&reopened.equals(List.of(id(0))),
             "typed hint survived an unrelated census");
        // Original exact cursor remains untouched by the alternative census.
        int written=s.puts,reads=s.bigReads;
        for(boolean complete:new boolean[]{false,true}){
            try{
                work(path,s,all,64,true,id->{throw new AssertionError("opened without valid census and lease");},
                     ()->complete,()->!complete);
                throw new AssertionError("invalid scope allowed");
            }catch(IOException expected){must(s.puts==written&&s.bigReads==reads,"invalid scope wrote");}
        }

        try{
            work(path,s,all,64,true,false,id->{
                must(id.equals(id(BLOCKED)),"a manually bounded scope used the automatic hint");
                return source(id);
            },()->true,()->true);
            throw new AssertionError("manual path skipped its typed failure");
        }catch(IOException expected){
            must(expected==timeout&&s.puts==written&&s.bigReads==reads+1,"manual path used or consumed the queue hint");
        }
        reads=s.bigReads;

        // Accept the additive root, then lose the acknowledgment. A cold
        // retry resolves exactly that signed root, not a second candidate.
        s.loseRoot=true;
        var opened=new ArrayList<String>();
        try{
            work(path,s,all,64,true,id->{opened.add(id);return source(id);},()->true,()->true);
            throw new AssertionError("missing lost root response");
        }catch(S3Https.Status expected){must(expected.code==503,"wrong response");}
        must(opened.equals(List.of(id(116),id(117),id(118),id(119)))&&s.bigReads==reads
             &&s.packs==before+5&&s.bigPuts==1,"lookahead changed blocked cursor or copied outside bound");
        int after=s.puts;
        var resume=run(path,s,all,64,true);
        var head=read(s);
        must(!resume.complete&&resume.checked==115&&resume.total==740&&head.rows.size()==119
             &&head.object.equals(resume.verified.object)&&s.puts==after&&has(head,115)==0,"additive root advanced the serial cursor");
        for(var row:prefix.verified.rows)
            must(head.rows.stream().anyMatch(found->found.id.equals(row.id)&&found.descriptor.equals(row.descriptor)),"old row replaced");
        var index=new CloudIndex(V,seed,s);
        try(var view=CloudRoute.open(new PackedFiles(V,seed,s),index,head.rows.get(115),null,()->true)){
            must(Arrays.equals(view.read(0,SMALL),bytes(id(116))),"cold viewer sees wrong later file");
        }
        expectFault(path,s,all,timeout);
        expectFault(path,s,all,timeout);
        must(s.puts==after&&s.bigReads==reads+2&&read(s).rows.size()==119,"same blocked file repeatedly borrowed a new wave");

        s.stalled=null;var finalState=resume;
        for(int step=0;step<40&&!finalState.complete;step++)finalState=run(path,s,all,64,true);
        must(finalState.complete&&finalState.checked==740&&read(s).rows.size()==740&&has(read(s),115)==1
             &&s.packs==COUNT&&s.bigPuts==1,"full exact archive did not eventually finish");
        System.out.println("PASS: typed bulk timeout adds only 4 later files after checked 115/740; signed cold restore, no cursor advance, old rows invariant, lost root ACK, repeated timeout retests large, full recovery without duplicate PUT");
    }
}
