package pro.veor.notes.cloudlab;

import java.io.*;
import java.util.*;
import java.nio.file.*;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import static pro.veor.notes.cloudlab.PackedFiles.*;

public final class BucketEngineTest {
    private static final String VAULT="88998899889988998899889988998899";
    private static final String PHONE="22112211221122112211221122112211";
    private static final String TABLET="44334433443344334433443344334433";
    private static final byte[] seed=new byte[32];
    private static boolean yes(){return true;}
    private static final class Fake implements CloudIndex.Store,PackedFiles.Store {
        final Map<String,byte[]> objects=new HashMap<>();
        boolean lost,stale;
        int rangeCalls,bytes,puts;
        Runnable midRead;
        public byte[] get(String object,int max)throws IOException{
            byte[] b=objects.get(object);
            if(b!=null&&b.length>max)throw new IOException("Oversized object");
            return b==null?null:b.clone();
        }
        public void put(String object,byte[] encrypted)throws IOException {
            byte[] old=objects.putIfAbsent(object,encrypted.clone());
            assert old==null||Arrays.equals(old,encrypted);
            puts++;
            if(lost){lost=false;throw new IOException("Response lost after write");}
        }
        public byte[] range(String object,long offset,int count,long total)throws IOException{
            byte[] b=objects.get(object);rangeCalls++;bytes+=count;
            assert b.length==total&&count<=BLOCK+TAG&&offset+count<=total;
            Runnable hook=midRead;midRead=null;if(hook!=null)hook.run();
            return Arrays.copyOfRange(b,(int)offset,(int)offset+count);
        }
        public List<String> list(String prefix,int max){
            List<String> k=new ArrayList<>();
            if(!stale)for(String key:objects.keySet())if(key.startsWith(prefix))k.add(key);
            assert k.size()<=max;return k;
        }
    }
    private static final class Original implements Source{
        final byte[] data;
        Original(byte[] data){this.data=data;}
        public InputStream open(){return new ByteArrayInputStream(data);}
        public byte[] read(long offset,int length){return Arrays.copyOfRange(data,(int)offset,(int)offset+length);}
    }
    static void fileAndIndex()throws Exception{
        Fake bucket=new Fake();
        PackedFiles writer=new PackedFiles(VAULT,seed,bucket);
        byte[] raw=new byte[17*BLOCK+333];new Random(73).nextBytes(raw);
        Original fromPhone=new Original(raw);
        Scan scan=writer.scan(fromPhone,raw.length,BucketEngineTest::yes);
        assert scan.packs()==3;
        raw[BLOCK]^=1;denied(()->writer.sendPack(fromPhone,scan,0,BucketEngineTest::yes));assert bucket.puts==0;raw[BLOCK]^=1;
        bucket.lost=true;denied(()->writer.sendPack(fromPhone,scan,0,BucketEngineTest::yes));
        int putCount=bucket.puts;
        Pack p0=writer.sendPack(fromPhone,scan,0,BucketEngineTest::yes);
        assert putCount==bucket.puts;
        byte[] receipt=writer.encodeReceipt(scan,0,p0);
        // Same receiver process context can reopen durable outbox and include
        // exactly the previously verified bytes without uploading again.
        PackedFiles afterCrash=new PackedFiles(VAULT,seed,bucket);
        Pack p1=afterCrash.sendPack(fromPhone,scan,1,BucketEngineTest::yes);
        Pack p2=afterCrash.sendPack(fromPhone,scan,2,BucketEngineTest::yes);
        denied(()->afterCrash.decodeReceipt(scan,1,receipt));
        denied(()->afterCrash.complete(scan,Arrays.asList(p1,p0,p2)));
        receipt[13]^=1;denied(()->afterCrash.decodeReceipt(scan,0,receipt));receipt[13]^=1;
        Pack resumed=afterCrash.decodeReceipt(scan,0,receipt);
        FileVersion f=afterCrash.complete(scan,Arrays.asList(resumed,p1,p2));
        String expected=f.sha256();assert expected.equals(hex(hash(raw)));
        CloudIndex phoneIndex=new CloudIndex(VAULT,seed,bucket);
        String pdf=phoneIndex.descriptor(afterCrash,f,BucketEngineTest::yes);
        byte[] another=new byte[101];new Random(87).nextBytes(another);
        Original fromTablet=new Original(another);
        Scan bs=writer.scan(fromTablet,another.length,BucketEngineTest::yes);
        FileVersion bf=writer.complete(bs,Collections.singletonList(writer.sendPack(fromTablet,bs,0,BucketEngineTest::yes)));
        CloudIndex tabletIndex=new CloudIndex(VAULT,seed,bucket);
        String note=tabletIndex.descriptor(writer,bf,BucketEngineTest::yes);
        CloudIndex.Row first=new CloudIndex.Row("same","private camera.MP4","video/mp4","DCIM/Камера",pdf,raw.length,1712340000000L);
        CloudIndex.Row second=new CloudIndex.Row("same","private scan.pdf","application/pdf","Download",note,another.length,1712350000000L);
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair pk=gen.generateKeyPair(),tk=gen.generateKeyPair();
        denied(()->phoneIndex.stage(PHONE,pk,1,Collections.singletonList(second),BucketEngineTest::yes)); // unadmitted reference
        CloudIndex.Commit x=phoneIndex.stage(PHONE,pk,1,Collections.singletonList(first),BucketEngineTest::yes);
        bucket.lost=true;denied(()->phoneIndex.publish(x,BucketEngineTest::yes));
        CloudIndex.Commit retry=phoneIndex.resume(PHONE,pk.getPublic(),x.key,x.staged(),BucketEngineTest::yes);
        int before=bucket.puts;phoneIndex.publish(retry,BucketEngineTest::yes);assert before==bucket.puts;
        tabletIndex.publish(tabletIndex.stage(TABLET,tk,1,Collections.singletonList(second),BucketEngineTest::yes),BucketEngineTest::yes);
        CloudIndex read=new CloudIndex(VAULT,seed,bucket);
        CloudIndex.Head a=read.latest(PHONE,pk.getPublic(),null,BucketEngineTest::yes);
        CloudIndex.Head b=read.latest(TABLET,tk.getPublic(),null,BucketEngineTest::yes);
        assert a.rows.size()==1&&b.rows.size()==1&&a.rows.get(0).id.equals(b.rows.get(0).id);
        assert a.rows.get(0).path.equals(first.path)&&a.rows.get(0).date==first.date;
        denied(()->read.latest(PHONE,tk.getPublic(),null,BucketEngineTest::yes));
        read.latest(TABLET,tk.getPublic(),null,BucketEngineTest::yes);
        PackedFiles reader=new PackedFiles(VAULT,seed,bucket);
        FileVersion extracted=reader.decode(read.readDescriptor(a.rows.get(0),BucketEngineTest::yes));
        denied(()->read.descriptor(reader,extracted,BucketEngineTest::yes)); // reader cannot mint upload receipts
        long at=8L*BLOCK-17;
        byte[] crossing=reader.read(extracted,at,43,BucketEngineTest::yes);
        assert bucket.rangeCalls==2&&bucket.bytes==2*(BLOCK+TAG);
        assert Arrays.equals(crossing,Arrays.copyOfRange(raw,(int)at,(int)at+43));
        ByteArrayOutputStream staging=new ByteArrayOutputStream();
        reader.copyVerified(extracted,staging,BucketEngineTest::yes);
        assert expected.equals(hex(hash(staging.toByteArray())));
        final boolean[] revoked={false};bucket.midRead=()->revoked[0]=true;
        denied(()->reader.read(extracted,0,88,()->!revoked[0]));
        String damaged=bucket.objects.entrySet().stream().filter(e->e.getKey().contains("/pack/")&&e.getValue().length==OBJECT_MAX)
                .map(Map.Entry::getKey).findFirst().get();
        byte[] pack=bucket.objects.get(damaged);pack[0]^=1;
        denied(()->reader.copyVerified(extracted,new ByteArrayOutputStream(),BucketEngineTest::yes));pack[0]^=1;
        for(byte[] bytes:bucket.objects.values())
            assert !new String(bytes,java.nio.charset.StandardCharsets.ISO_8859_1).contains("private camera");
        System.out.println("PASS two encrypted sources, first open with original offline, exact seek across packs, SHA-256, corruption, interruption, durable receipts and canceled read");

        CloudIndex.Checkpoint prior=new CloudIndex.Checkpoint(a.sequence,a.object);
        tabletIndex.latest(TABLET,tk.getPublic(),null,BucketEngineTest::yes);
        bucket.stale=true;assert read.latest(PHONE,pk.getPublic(),prior,BucketEngineTest::yes).object.equals(prior.object);
        bucket.stale=false;
        List<CloudIndex.Row> many=new ArrayList<>();
        char[] path=new char[1920];Arrays.fill(path,'ю');
        for(int i=0;i<190;i++)many.add(new CloudIndex.Row("doc"+i,"Копия.pdf","application/pdf",new String(path),pdf,raw.length,1+i));
        CloudIndex.Commit large=phoneIndex.stage(PHONE,pk,2,many,BucketEngineTest::yes);
        phoneIndex.publish(large,BucketEngineTest::yes);
        assert read.latest(PHONE,pk.getPublic(),prior,BucketEngineTest::yes).rows.size()==190;
        System.out.println("PASS robust sharding for long Unicode folders, old listing retention, revoked writer signature and device identity separated");
    }
    static void ledger(File location)throws Exception{
        String a="space-v1/"+VAULT+"/meta/"+hex(hash(new byte[]{1}));
        String b="space-v1/"+VAULT+"/meta/"+hex(hash(new byte[]{2}));
        denied(()->new CloudLedger(location,65536,false));
        try(CloudLedger first=new CloudLedger(location,65536,true)){
            denied(()->new CloudLedger(location,65536,false));
            first.reserve(a,283);
            first.reserve(a,283);
            denied(()->first.reserve(b,1));
            assert first.accounted()==65536;
        }
        try(CloudLedger again=new CloudLedger(location,65536,false)){
            assert again.accounted()==65536;
            denied(()->again.reserve(b,5));
        }
        try(RandomAccessFile out=new RandomAccessFile(location,"rw")){out.seek(out.length());out.writeByte(0);}
        denied(()->new CloudLedger(location,65536,false));
        System.out.println("PASS exclusive durable writer, 64 KiB floor, restart, duplicate admission, torn journal fail closed");
    }
    static void budgetsAndOwnerRecovery(Path root)throws Exception{
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair owner=gen.generateKeyPair(),a=gen.generateKeyPair(),b=gen.generateKeyPair();
        long MiB=1024L*1024, common=1024*MiB;
        CloudRoster.Member tooMuchA=new CloudRoster.Member(PHONE,"A",a.getPublic(),800*MiB);
        CloudRoster.Member tooMuchB=new CloudRoster.Member(TABLET,"B",b.getPublic(),800*MiB);
        denied(()->CloudRoster.sign(VAULT,1,common,Arrays.asList(tooMuchA,tooMuchB),owner.getPrivate()));
        CloudRoster.Member halfA=new CloudRoster.Member(PHONE,"A",a.getPublic(),common/2);
        CloudRoster.Member halfB=new CloudRoster.Member(TABLET,"B",b.getPublic(),common/2);
        byte[] roster=CloudRoster.sign(VAULT,1,common,Arrays.asList(halfA,halfB),owner.getPrivate());
        denied(()->CloudRoster.verify(VAULT,1,a.getPublic(),roster));
        CloudRoster.Verified trust=CloudRoster.verify(VAULT,1,owner.getPublic(),roster);
        byte[] tampered=roster.clone();tampered[tampered.length-1]^=1;
        denied(()->CloudRoster.verify(VAULT,1,owner.getPublic(),tampered));
        Files.createDirectory(root.resolve("gate"));
        Path durable=root.resolve("gate/checkpoint");
        CloudMilestones marks=new CloudMilestones(durable,VAULT,1,trust.fingerprint,true);
        marks.acceptRoster(trust);
        Fake bucket=new Fake();CloudIndex provider=new CloudIndex(VAULT,seed,bucket);
        CloudIndex.Commit empty=provider.stage(PHONE,a,1,Collections.emptyList(),BucketEngineTest::yes);
        provider.publish(empty,BucketEngineTest::yes);
        marks.acceptHead(trust,provider.latest(PHONE,a.getPublic(),null,BucketEngineTest::yes));
        CloudMilestones reboot=new CloudMilestones(durable,VAULT,1,trust.fingerprint,false);
        assert reboot.get(PHONE).sequence==1;
        byte[] after=CloudRoster.sign(VAULT,2,common,Collections.singletonList(halfB),owner.getPrivate());
        CloudRoster.Verified next=CloudRoster.verify(VAULT,2,owner.getPublic(),after);
        reboot.acceptRoster(next);assert reboot.get(PHONE)==null;
        denied(()->reboot.acceptRoster(trust));
        denied(()->reboot.acceptHead(next,provider.latest(PHONE,a.getPublic(),null,BucketEngineTest::yes)));
        assert new CloudMilestones(durable,VAULT,2,next.fingerprint,false).epoch()==2;
        long total=0;
        for(CloudRoster.Member writer:trust.members.values()){
            try(CloudLedger ledger=new CloudLedger(root.resolve("gate/writer-"+writer.device).toFile(),writer.reservedBytes,true)){
                for(int p=0;p<100;p++){ // each source attempts to reserve 800 MiB
                    String object="space-v1/"+VAULT+"/pack/"+hex(hash(text(writer.device+":"+p)));
                    try{ledger.reserve(object,8*(int)MiB);}
                    catch(IOException full){assert p==64;break;}
                }
                total+=ledger.accounted();
            }
        }
        assert total==common;
        System.out.println("PASS two writers 800+800 rejected under signed 1 GiB cap, valid non-overlapping shares, owner-only roster, revoke persists across reboot");
    }

    @FunctionalInterface interface Operation{void run()throws IOException;}
    private static void denied(Operation x)throws IOException{
        try{x.run();}catch(IOException expected){return;}throw new AssertionError("Unexpected success");
    }
    public static void main(String[] args)throws Exception{
        new SecureRandom().nextBytes(seed);
        Path d=Files.createTempDirectory("notes-bucket-fixture-");
        try{fileAndIndex();ledger(d.resolve("budget").toFile());budgetsAndOwnerRecovery(d);}
        finally{
            try(java.util.stream.Stream<Path> list=Files.walk(d)){
                for(Iterator<Path> i=list.sorted(Comparator.reverseOrder()).iterator();i.hasNext();)Files.delete(i.next());
            }
        }
    }
}
