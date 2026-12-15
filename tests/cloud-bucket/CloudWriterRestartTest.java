package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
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
        int packPuts,packGets,rootPuts,rangeBytes;
        public byte[] get(String object,int max)throws IOException {
            byte[] body=values.get(object);
            if(body==null)return null;
            if(body.length>max)throw new IOException("Bound violated");
            if(object.contains("/pack/"))packGets++;
            return body.clone();
        }
        public void put(String object,byte[] encrypted)throws IOException {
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
    public static void main(String[] args)throws Exception{
        new Random(28).nextBytes(RECOVERY);
        KeyPair admin=key(),ka=key(),kb=key(),kc=key();
        byte[] roster=CloudRoster.sign(VAULT,1,1L<<30,List.of(new CloudRoster.Member(A,"A",ka.getPublic(),1L<<29),
               new CloudRoster.Member(B,"B",kb.getPublic(),1L<<29),new CloudRoster.Member(C,"C",kc.getPublic(),0)),admin.getPrivate());
        CloudRoster.Verified trust=CloudRoster.verify(VAULT,1,admin.getPublic(),roster);
        Path dir=Files.createTempDirectory("notes-bucket-writer-");
        try{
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
            try(CloudRoute stream=CloudRoute.open(new PackedFiles(VAULT,RECOVERY,store),read,ha.rows.get(0),
                                                null,()->true)){
                must(Arrays.equals(stream.expectedHash(),hash(changed)),"Not the latest whole SHA");
                byte[] sample=stream.read(changed.length-37,37);
                must(Arrays.equals(sample,Arrays.copyOfRange(changed,changed.length-37,changed.length)),"Cold seek differs");
                must(store.rangeBytes==37+TAG,"Unexpected read amplification");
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
            System.out.println("PASS: bounded SHA + receipt restarts, lost commit retained, no duplicate payload transfer, exact changed revision, owner witnesses, cold two-author seek, epoch revocation and encrypted outbox tamper");
        }finally{
            try(java.util.stream.Stream<Path> files=Files.walk(dir)){
                for(Path item:(Iterable<Path>)files.sorted(Comparator.reverseOrder())::iterator)Files.deleteIfExists(item);
            }
        }
    }
}
