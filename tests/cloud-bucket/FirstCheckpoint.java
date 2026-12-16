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
        boolean failFirstExactProbe;
        Runnable expired=()->{};
        int puts,packs;
        public List<String> list(String prefix,int max){
            List<String> found=new ArrayList<>();
            for(String key:saved.tailMap(prefix).keySet()){
                if(!key.startsWith(prefix)||found.size()>=max) break;
                if(!omitFirstHead||!key.contains("/0000000000000000001-"))found.add(key);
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
    public static void main(String[] args)throws Exception{
        var kg=KeyPairGenerator.getInstance("EC");kg.initialize(256);
        var owner=kg.generateKeyPair();signer=kg.generateKeyPair();var tablet=kg.generateKeyPair();
        var signed=CloudRoster.sign(V,1,CAP,List.of(new CloudRoster.Member(A,"Phone",signer.getPublic(),CAP),
            new CloudRoster.Member("00000000000000000000000000000002","Tablet viewer",tablet.getPublic(),0)),owner.getPrivate());
        trust=CloudRoster.verify(V,1,owner.getPublic(),signed);
        var root=Paths.get(args[0]);Files.createDirectories(root);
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
