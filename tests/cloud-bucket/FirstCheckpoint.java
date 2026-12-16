package pro.veor.notes.cloudlab;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

public final class FirstCheckpoint {
    static final String V="00112233445566778899aabbccddeeff", A="00000000000000000000000000000001";
    static final byte[] seed=new byte[32];static final int N=773, MIB=1024*1024;
    static final long CAP=40L*1024*1024*1024;
    static KeyPair signer;static CloudRoster.Verified trust;
    static void must(boolean condition,String name){if(!condition)throw new AssertionError(name);}

    /** Synthetic transport seam. Stores only bytes generated in the same process;
     * no credentials, endpoints, service, network or real user files. */
    static final class Store implements PackedFiles.Store,CloudIndex.Store{
        final TreeMap<String,byte[]> saved=new TreeMap<>();
        boolean loseHead,dropHead,changeOnPage,omitFirstHead;
        boolean failFirstExactProbe,failSecondExactProbe,omitSecondHead;
        Runnable expired=()->{};
        int puts,packs,packGets;
        IOException failMeta;
        public List<String> list(String prefix,int max){
            List<String> found=new ArrayList<>();
            for(String key:saved.tailMap(prefix).keySet()){
                if(!key.startsWith(prefix)||found.size()>=max) break;
                if((!omitFirstHead||!key.contains("/0000000000000000001-"))&&
                   (!omitSecondHead||!key.contains("/0000000000000000002-")))found.add(key);
            }
            return found;
        }
        public void put(String key,byte[] encrypted)throws IOException{
            must(key.endsWith(S3SigV4.sha256(encrypted)),"content address mismatch");
            if(dropHead&&key.contains("/catalog/")){
                dropHead=false;
                throw new IOException("synthetic transport refusal before apply");
            }
            must(saved.putIfAbsent(key,encrypted.clone())==null,"duplicate PUT");
            puts++;
            if(key.contains("/pack/"))packs++;
            if(loseHead&&key.contains("/catalog/")){
                loseHead=false;
                throw new IOException("synthetic response lost");
            }
        }
        public byte[] get(String key,int max)throws IOException{
            if(failFirstExactProbe&&key.contains("/catalog/")&&key.contains("/0000000000000000001-")){
                failFirstExactProbe=false;throw new S3Https.Status(503);
            }
            if(failSecondExactProbe&&key.contains("/catalog/")&&key.contains("/0000000000000000002-")){
                failSecondExactProbe=false;throw new S3Https.Status(503);
            }
            if(key.contains("/pack/"))packGets++;
            if(failMeta!=null&&key.contains("/meta/"))throw failMeta;
            byte[] data=saved.get(key);must(data==null||data.length<=max,"bound exceeded");
            if(changeOnPage&&key.contains("/meta/")&&data!=null&&data.length>=400){
                changeOnPage=false;expired.run();
            }
            return data==null?null:data.clone();
        }
        public byte[] range(String key,long first,int n,long total){
            byte[] data=saved.get(key);
            must(data!=null&&data.length==total&&first>=0&&first+n<=total,"bad range");
            return Arrays.copyOfRange(data,(int)first,(int)first+n);
        }
    }
    static List<CloudBatch.FileEntry> files(long changed){
        List<CloudBatch.FileEntry> f=new ArrayList<>();
        long remaining=3_328_599_654L; // same reported 3.1 GiB rounded
        for(int i=0;i<N;i++){
            // Entries 0..73 each contain real distinct 1 KiB; #74's 73 MiB
            // crosses the 8-pack reader budget; later entries are never opened here.
            long size=i<74?1024:i==74?73L*MIB:i==N-1?remaining:4L*MIB;
            remaining-=size;
            f.add(new CloudBatch.FileEntry(String.format(Locale.ROOT,"item%03d",i),"file"+i+".bin",
                "application/octet-stream","Download",size,i==N-1?changed:10));
        }
        return f;
    }
    static byte[] small(String id){
        byte[] bytes=new byte[1024];new Random(id.hashCode()).nextBytes(bytes);return bytes;
    }
    static PackedFiles.Source source(String id){
        int n=Integer.parseInt(id.substring(4));
        if(n>74)throw new AssertionError("unnecessary access to later entry");
        return new PackedFiles.Source(){
            public InputStream open(){throw new AssertionError("needs positional source");}
            public byte[] read(long pos,int len){
                if(n<74){must(pos==0&&len==1024,"wrong small read");return small(id);}
                byte[] b=new byte[len];
                b[0]=(byte)(pos/MIB);
                b[len-1]=(byte)(pos/MIB+1);
                return b;
            }
        };
    }
    static CloudWriter.Result step(Path path,Store s,List<CloudBatch.FileEntry> f,int limit)throws IOException{
        Files.createDirectories(path);
        var high=CloudMilestones.admitted(path.resolve("heads"),trust,true);
        var packs=new PackedFiles(V,seed,s);var index=new CloudIndex(V,seed,s);
        return new CloudWriter(path.resolve("queue"),A,signer,trust,seed,packs,index,high)
            .step(f,FirstCheckpoint::source,limit,8,()->true,()->true);
    }
    private static PackedFiles.Source simple(String id){
        return new PackedFiles.Source(){
            final byte[] data=small(id);
            public InputStream open(){return new ByteArrayInputStream(data);}
            public byte[] read(long pos,int len){return Arrays.copyOfRange(data,(int)pos,(int)pos+len);}
        };
    }
    static List<CloudBatch.FileEntry> smalls(int count){
        List<CloudBatch.FileEntry> f=new ArrayList<>();
        for(int i=0;i<count;i++) f.add(new CloudBatch.FileEntry(String.format(Locale.ROOT,"item%03d",i),
            "file"+i+".bin","application/octet-stream","Download",1024,10));
        return f;
    }
    public static CloudWriter.Result work(Path path,Store s,List<CloudBatch.FileEntry> f,boolean optIn,
             CloudWriter.Source orig,java.util.function.BooleanSupplier complete,java.util.function.BooleanSupplier live)throws IOException{
        Files.createDirectories(path);
        var high=CloudMilestones.admitted(path.resolve("heads"),trust,true);
        var packs=new PackedFiles(V,seed,s);var index=new CloudIndex(V,seed,s);
        return new CloudWriter(path.resolve("queue"),A,signer,trust,seed,packs,index,high,optIn)
            .step(f,orig,64,8,complete,live);
    }
    static CloudWriter.Result work(Path path,Store s,List<CloudBatch.FileEntry> f,boolean optIn,
             CloudWriter.Source orig)throws IOException{return work(path,s,f,optIn,orig,()->true,()->true);}
    private static int projected(Path fresh,Store s,String expectedId)throws IOException{
        Files.createDirectories(fresh);
        var high=CloudMilestones.admitted(fresh.resolve("viewer-head"),trust,true);
        // Same engine's owned viewer projection, but no writer transport or signer.
        class Readonly implements PackedFiles.Store,CloudIndex.Store{
            public byte[] get(String key,int max)throws IOException{return s.get(key,max);}
            public List<String> list(String prefix,int max){return s.list(prefix,max);}
            public byte[] range(String key,long first,int n,long total){return s.range(key,first,n,total);}
            public void put(String key,byte[] encrypted){throw new AssertionError("viewer performed PUT");}
        }
        var remote=new Readonly();
        var index=new CloudIndex(V,seed,remote);
        var pack=new PackedFiles(V,seed,remote);
        var r=CloudArchiveProjection.readStaged(index,trust,high,fresh.resolve("viewer-stage"),seed,()->true);
        if(expectedId!=null){
            var row=r.items.stream().filter(it->it.author.equals(A)&&it.row.id.equals(expectedId)).findFirst().orElseThrow().row;
            try(var route=CloudRoute.open(pack,index,row,null,()->true)){
                byte[] original=small(row.id);
                must(Arrays.equals(route.expectedHash(),PackedFiles.hash(original))&&Arrays.equals(route.read(0,1024),original),
                     "different authenticated bytes in cold viewer");
            }
        }
        return r.items.size();
    }
    static void denied(Throwing t)throws Exception{
        try{t.run();}catch(IOException expected){return;}throw new AssertionError("ineligible checkpoint accepted");
    }
    interface Throwing{void run()throws Exception;}
    static long heads(Store s){return s.saved.keySet().stream().filter(k->k.contains("/catalog/")).count();}
    static void growth(Path root)throws Exception{
        var store=new Store();var path=root.resolve("growth");
        var old=smalls(773);
        must(step(path,store,old,64).checked==64&&step(path,store,old,10).checked==74,"old prefix");
        int puts=store.puts;var files=smalls(775);
        var revoked=new java.util.concurrent.atomic.AtomicBoolean();
        denied(()->work(path,store,files,false,id->{revoked.set(true);return simple(id);},()->true,()->!revoked.get()));
        must(store.puts==puts&&heads(store)==0,"revocation permitted publication");

        var fresh=root.resolve("growth-clean");var s=new Store();
        must(step(fresh,s,old,64).checked==64&&step(fresh,s,old,10).checked==74,"old prefix");
        int reads=s.packGets;puts=s.puts;
        var high=CloudMilestones.admitted(fresh.resolve("heads"),trust,true);
        var w=new CloudWriter(fresh.resolve("queue"),A,signer,trust,seed,new PackedFiles(V,seed,s),
            new CloudIndex(V,seed,s),high);
        var opened=new HashSet<String>();
        var r=w.drain(files,id->{opened.add(id);return simple(id);},37,8,2,()->true,()->true,(n,total)->{});
        must(r.checked==74&&r.total==775&&!r.complete&&opened.size()==74&&s.puts==puts&&s.packGets==reads,
             "census growth must check every live source without replaying payloads");
        System.out.println("PASS: 74/773 + 2 rechecks every source, no repeated pack GET or PUT, revocation blocks writes");

        var smaller=root.resolve("mixed");s=new Store();
        must(step(smaller,s,smalls(9),6).checked==6,"partial queue");
        var next=smalls(10);next.remove(2);
        byte[] replacement=small("item001");replacement[0]^=1;
        var end=work(smaller,s,next,false,id->{
            if(!id.equals("item001"))return simple(id);
            return new PackedFiles.Source(){
                public InputStream open(){return new ByteArrayInputStream(replacement);}
                public byte[] read(long pos,int len){return Arrays.copyOfRange(replacement,(int)pos,(int)pos+len);}
            };
        });
        var ix=new CloudIndex(V,seed,s);var latest=ix.latest(A,signer.getPublic(),null,()->true);
        must(end.complete&&latest.rows.size()==9&&latest.rows.stream().noneMatch(row->row.id.equals("item002"))
             &&latest.rows.stream().anyMatch(row->row.id.equals("item009"))&&s.packs==11,"stale rows or missing replacement");
        try(var route=CloudRoute.open(new PackedFiles(V,seed,s),ix,latest.rows.get(1),null,()->true)){
            must(Arrays.equals(route.read(0,1024),replacement),"old bytes reused at identical size/date/ID");
        }
        System.out.println("PASS: same ID, size and date with changed bytes published exactly; removed unpublished row stayed absent");
    }
    static void missingHints(Path root)throws Exception{
        var dir=root.resolve("missing");var s=new Store();
        must(step(dir,s,smalls(2),1).checked==1,"missing precondition");
        String meta=s.saved.keySet().stream().filter(k->k.contains("/meta/")).findFirst().orElseThrow();
        s.saved.remove(meta);int puts=s.puts,reads=s.packGets;
        must(step(dir,s,smalls(3),1).checked==1&&s.puts==puts+1&&s.saved.containsKey(meta)&&s.packGets==reads+1,
            "missing optional descriptor did not verify existing pack and restore descriptor");
        must(step(dir,s,smalls(3),3).complete,"ordinary publish failed");
        s.saved.remove(meta);puts=s.puts;
        denied(()->step(dir,s,smalls(4),1));
        must(s.puts==puts,"published descriptor absence treated as optional");

        var torn=root.resolve("torn");var t=new Store();step(torn,t,smalls(2),1);
        try(var folders=Files.list(torn.resolve("queue"))){
            var cycle=folders.filter(Files::isDirectory).findFirst().orElseThrow();
            Files.write(cycle.resolve("checked-0.bin"),new byte[]{1,2,3});
        }
        reads=t.packGets;puts=t.puts;
        must(step(torn,t,smalls(3),1).checked==1&&t.puts==puts&&t.packGets==reads+1,
            "damaged optional signature blocked fresh confirmation or admitted unchecked data");

        for(IOException failure:List.of(new S3Https.Status(401),new S3Https.Status(403),
                new S3Https.Status(503),new java.net.SocketTimeoutException(),new InterruptedIOException())){
            var path=Files.createTempDirectory(root,"fail-");var f=new Store();step(path,f,smalls(2),1);
            f.failMeta=failure;reads=f.packGets;puts=f.puts;
            try{step(path,f,smalls(3),1);throw new AssertionError("non-404 suppressed");}
            catch(IOException expected){must(expected==failure&&f.packGets==reads&&f.puts==puts,"wrong hint failure");}
        }
        System.out.println("PASS: missing optional descriptor and torn proof recover, mandatory descriptor and non-404 errors fail closed");
    }
    private static CloudWriter.Result additiveStep(Path path,Store store,List<CloudBatch.FileEntry> files,int max,
                                                    boolean checkpoints,CloudWriter.Source originals)throws IOException{
        Files.createDirectories(path);
        var high=CloudMilestones.admitted(path.resolve("heads"),trust,true);
        var p=new PackedFiles(V,seed,store);var ix=new CloudIndex(V,seed,store);
        return new CloudWriter(path.resolve("queue"),A,signer,trust,seed,p,ix,high,true,true,checkpoints)
            .step(files,originals,max,8,()->true,()->true);
    }
    private static void stage119(Path q,Store store,List<CloudBatch.FileEntry> files)throws IOException{
        must(additiveStep(q,store,files,64,false,FirstCheckpoint::simple).checked==4,"no deployed initial checkpoint");
        must(additiveStep(q,store,files,64,false,FirstCheckpoint::simple).checked==68,"no existing prefix after first slice");
        must(additiveStep(q,store,files,51,false,FirstCheckpoint::simple).checked==119,"no deployed 119-row queue");
        must(store.packs==119&&heads(store)==1,"incorrect durable/visible test starting point");
    }
    private static void intermediate(Path root)throws Exception{
        List<CloudBatch.FileEntry> files=smalls(776);
        CloudWriter.Source noReopen=id->{throw new AssertionError("checkpoint reopened an original");};
        must(!CloudWriter.roomForIntermediateSnapshot(776,5*MIB,0,4*MIB),"checkpoint can starve normal budget");
        must(CloudWriter.roomForIntermediateSnapshot(776,CAP,74L*MIB,4L*1024*MIB),"normal room for intermediate view");

        Path q=root.resolve("intermediate");
        Store store=new Store();
        stage119(q,store,files);
        must(projected(root.resolve("tablet-before119"),store,"item000")==4,"old 119-row gauge reported unproven visibility");
        store.loseHead=true;store.omitSecondHead=true;
        denied(()->additiveStep(q,store,files,64,true,noReopen));
        must(store.packs==119&&heads(store)==2,"checkpoint re-uploaded payload or failed to stage exactly one head");
        int writes=store.puts;
        CloudWriter.Result recovered=additiveStep(q,store,files,64,true,noReopen);
        must(!recovered.complete&&recovered.checked==119&&recovered.verified.sequence==2
            &&recovered.verified.rows.size()==119&&store.puts==writes,"lost acknowledgement repeated bytes or lost durable progress");
        store.omitSecondHead=false;
        must(projected(root.resolve("tablet-after119"),store,"item118")==119,"reader cannot open already verified file");
        must(projected(root.resolve("tablet-after119"),store,"item000")==119,"additive view dropped a previously published file");
        var following=additiveStep(q,store,files,48,true,FirstCheckpoint::simple);
        must(!following.complete&&following.checked==167&&following.verified.sequence==3&&heads(store)==3
              &&store.packs==167&&projected(root.resolve("tablet-after168"),store,"item166")==167,"subsequent wave stayed hidden");
        System.out.println("PASS: existing 119/776 visible 4→119, then 167; lost root ACK/LIST lag reconciled, no payload replay and previous reader rows retained");

        for(boolean attempted:new boolean[]{false,true}){
            Path other=root.resolve("checkpoint-change-"+attempted);
            Store change=new Store();
            stage119(other,change,files);
            if(attempted)change.dropHead=true;else change.failSecondExactProbe=true;
            denied(()->additiveStep(other,change,files,64,true,noReopen));
            List<CloudBatch.FileEntry> next=new ArrayList<>(files);
            next.remove(118); // exact staged census no longer authorized
            int previous=change.puts;
            if(attempted){
                denied(()->additiveStep(other,change,next,1,true,noReopen));
                must(change.puts==previous&&heads(change)==1,"changed census resent an uncertain signed root");
            }else{
                var clean=additiveStep(other,change,next,1,true,FirstCheckpoint::simple);
                must(clean.checked==1&&heads(change)==1,"failed read was mistaken for a sent root");
            }
        }
        System.out.println("PASS: failed pre-PUT probe cannot fence a changed census; attempted unknown root stays fail-closed");
    }
    public static void main(String[] args)throws Exception{
        var kg=KeyPairGenerator.getInstance("EC");kg.initialize(256);
        var owner=kg.generateKeyPair();signer=kg.generateKeyPair();var tablet=kg.generateKeyPair();
        var signed=CloudRoster.sign(V,1,CAP,List.of(new CloudRoster.Member(A,"Phone",signer.getPublic(),CAP),
            new CloudRoster.Member("00000000000000000000000000000002","Tablet viewer",tablet.getPublic(),0)),owner.getPrivate());
        trust=CloudRoster.verify(V,1,owner.getPublic(),signed);
        var root=Paths.get(args[0]);Files.createDirectories(root);
        growth(root);missingHints(root);
        BulkLookaheadTest.run(root);intermediate(root);
        must(!CloudWriter.roomForFirstSnapshot(2,CAP,0,MIB),"small catalogue added more history");
        must(!CloudWriter.roomForFirstSnapshot(773,3L*MIB,MIB,2L*MIB),"early checkpoint can starve normal quota");
        must(CloudWriter.roomForFirstSnapshot(773,CAP,74L*MIB,4L*1024*MIB),"ordinary free budget lost early view");

        var path=root.resolve("old74");var s=new Store();var f=files(10);
        must(work(path,s,f,false,FirstCheckpoint::source).checked==64,"legacy progress64");
        must(work(path,s,f,false,FirstCheckpoint::source).checked==74,"legacy progress74");
        must(heads(s)==0&&s.packs==74,"bad exact 74/773 precondition");
        s.loseHead=true;
        denied(()->work(path,s,f,true,FirstCheckpoint::source));
        must(s.packs==74&&heads(s)==1,"should only add verified new first V1 root");
        must(projected(root.resolve("tablet-old74"),s,"item000")==4,"old 74 not visible without writer");
        var resumed=work(path,s,f,true,FirstCheckpoint::source);
        must(!resumed.complete&&resumed.checked==74&&resumed.total==773,"first head marked census complete or lost cursor");
        System.out.println("PASS: existing 74/773 and 3.100 GiB, one signed prefix after accepted/lost response; fresh production viewer verifies four files and exact bytes; queue still at 74");
        var lagged=new Store();var lagDir=root.resolve("lagged-list");var exact=smalls(16);
        lagged.loseHead=true;
        denied(()->work(lagDir,lagged,exact,true,FirstCheckpoint::simple));
        lagged.omitFirstHead=true;
        // Change an unvisited file and lose optional budget; first exact head
        // is present but hidden from LIST. The final root must be sequence 2.
        exact.set(15,new CloudBatch.FileEntry("item015","file15.bin","application/octet-stream","Download",1024,111));
        lagged.failFirstExactProbe=true;
        int previousWrites=lagged.puts;
        denied(()->work(lagDir,lagged,exact,false,FirstCheckpoint::simple));
        must(!lagged.failFirstExactProbe&&lagged.puts==previousWrites&&heads(lagged)==1,"unknown exact root changed archive");
        var afterLag=work(lagDir,lagged,exact,false,FirstCheckpoint::simple);
        must(afterLag.complete&&afterLag.verified.sequence==2&&heads(lagged)==2,
            "stale LIST hid a successfully stored first head or made a sequence fork");
        must(projected(root.resolve("tablet-lag"),lagged,"item000")==16,"reader lost rows on recovery");
        System.out.println("PASS: exact stored prefix recovered even when LIST omits it, census changes and optional budget declines");


        var firstLarge=smalls(773);
        firstLarge.set(0,new CloudBatch.FileEntry("item000","file0.bin","application/octet-stream","Download",73L*MIB,10));
        var s2=new Store();
        var result=work(root.resolve("firstLarge"),s2,firstLarge,true,id->{
            if(!id.equals("item001"))throw new AssertionError("larger leading file blocked first small file: "+id);
            return simple(id);
        });
        must(!result.complete&&result.checked==0&&projected(root.resolve("tablet-large"),s2,"item001")==1,
             "large-first independent checkpoint invalid");
        System.out.println("PASS: with first ID 73 MiB, independent later small file is actually readable; serial cursor remains at 0");

        var fs=smalls(773);var clean=new Store();var cq=root.resolve("new-clean");
        var first=work(cq,clean,fs,true,FirstCheckpoint::simple);
        must(!first.complete&&first.checked==4&&first.verified.rows.size()==4&&heads(clean)==1,
             "first lease did too much or did not publish");
        must(projected(root.resolve("tablet-clean"),clean,"item000")==4,"first lease is not readable");
        var fresh=first;
        for(int i=0;i<15&&!fresh.complete;i++) fresh=work(cq,clean,fs,true,FirstCheckpoint::simple);
        must(fresh.complete&&fresh.checked==773&&fresh.verified.sequence==2&&heads(clean)==2&&clean.packs==773,
             "recurring partial roots, duplicate uploads, or uncompleted archive");
        must(projected(root.resolve("tablet-clean"),clean,"item000")==773,"final full root lost the initial file");
        System.out.println("PASS: 773 on eventually stable census: one early root with 4 files, one complete root, 773 unique packs");

        var expired=new Store();var eq=root.resolve("expired");
        work(eq,expired,fs,false,FirstCheckpoint::simple);
        int before=expired.puts;
        denied(()->work(eq,expired,fs,true,FirstCheckpoint::simple,()->false,()->true));
        denied(()->work(eq,expired,fs,true,FirstCheckpoint::simple,()->true,()->false));
        must(expired.puts==before&&heads(expired)==0,"ineligible prefix wrote");
        var expire=new java.util.concurrent.atomic.AtomicBoolean();
        expired.changeOnPage=true;expired.expired=()->expire.set(true);
        denied(()->work(eq,expired,fs,true,FirstCheckpoint::simple,()->true,()->!expire.get()));
        must(expired.puts==before+1&&heads(expired)==0,"put root after app lease expired");
        expire.set(false);
        var restored=work(eq,expired,fs,true,FirstCheckpoint::simple,()->true,()->!expire.get());
        must(!restored.complete&&restored.checked==64&&heads(expired)==1&&expired.puts==before+2,
             "expiry did not preserve cursor and exact metadata");
        System.out.println("PASS: incomplete census / paused lease do zero writes; lease flip after page blocks root; same authorized resume keeps 64 and avoids duplicate page");

        // Optional fresh loader checks old production code on the same queue.
        if(args.length>1) for(boolean accepted:new boolean[]{false,true}){
            var same=new Store();var queue=root.resolve("downgrade-"+accepted);
            List<CloudBatch.FileEntry> oldFiles=smalls(16);
            same.loseHead=accepted;same.dropHead=!accepted;
            denied(()->work(queue,same,oldFiles,true,FirstCheckpoint::simple));
            must(same.packs==4&&heads(same)==(accepted?1:0),"wrong downgrade starting state");
            var snapshot=new TreeMap<String,byte[]>(same.saved);
            Class<?> loader=Class.forName("pro.veor.notes.cloudlab.DowngradeHarness",
                true,new java.net.URLClassLoader(new java.net.URL[]{Paths.get(args[1]).toUri().toURL()},
                    ClassLoader.getPlatformClassLoader()));
            var check=loader.getMethod("finish",Path.class,Map.class,KeyPair.class,PublicKey.class,byte[].class);
            check.invoke(null,queue,snapshot,signer,owner.getPublic(),signed);
            same.saved.putAll(snapshot);
            must(projected(root.resolve("tablet-downgrade-"+accepted),same,"item000")==16&&heads(same)==(accepted?2:1),
                  "1.5.6 mistook early root for a complete draft");
            var after=work(queue,same,oldFiles,true,FirstCheckpoint::simple);
            must(after.complete&&heads(same)==(accepted?2:1),"stale draft could replace trusted newer root");
            System.out.printf("PASS: newer client -> exact 1.5.6 downgrade -> newer client, prefix accepted=%s, full readable archive with no extra root%n",accepted);
        }
    }
}
