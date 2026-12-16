package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Synthetic end-to-end directory → table → exact payload + old V1 witness. */
public final class BundleOpaqueArchiveV3Test {
    private static final String V="00112233445566778899aabbccddeeff", A="00000000000000000000000000000001";
    private static final long EPOCH=4, BUDGET=64L*1024*1024;
    private static final String BASE=V+"/"+A+"/e"+EPOCH+"/", PREFIX="proto-v3-opaque/"+BASE, OLD="space-v1/"+V+"/",
        SEGMENTED="proto-v3-segmented/"+BASE;
    private static final String LABEL="Съёмка 01.mp4", PATH="Download/Архив", TYPE="video/mp4";
    private static final byte[] RECOVERY=hash(text("inert Stage H payload fixture key"));
    private static final String ID=hex(hash(text("fixture android base ID"))),
        SIBLING=ID+"_"+hex(hash(text("fixture android opaque suffix"))).substring(0,24);
    private interface Checked {void run()throws Exception;}
    public interface AndroidCheck {void verify(Clip clip)throws Exception;}
    private enum Fault { OFF, HEADER, SHORT, BAD_CIPHER }
    private static void must(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static void deny(Checked f)throws Exception{
        try{f.run();throw new AssertionError("Unexpected V3 operation success");}catch(IOException expected){}
    }

    private static final class BlockedRange {
        final CountDownLatch contacted=new CountDownLatch(1);
        final CountDownLatch released=new CountDownLatch(1);
    }
    private static final class Storage implements BundleSegmentedV3.Store,PackedFiles.Store,CloudIndex.Store {
        final Map<String,byte[]> objects=new TreeMap<>();
        final List<String> operations=new ArrayList<>();
        final BundleOpaqueTableV3.Backend identity=BundleOpaqueTableV3.Backend.fixture();
        final BundleOpaqueTableV3.Backend stranger=BundleOpaqueTableV3.Backend.fixture();
        String fixtureId="fixture/"+hex(hash(text("independent segmented fixture bucket")));
        BlockedRange blockNext;
        BundleOpaqueTableV3.Backend current=identity;
        BundleOpaqueTableV3.Target lastTarget;
        BundleOpaqueTableV3.RangeLease lastLease;
        int openedRanges,closedRanges;
        boolean wrongBackend,wrongTarget,borrowPrevious,segmentedAllowed,lostCommitAck,forbidRemotePut;
        String loseBodyReply;
        Runnable afterPositiveGet;
        Path acceptedOnDisk;
        int puts;
        CloudLedger quota;
        Fault fault=Fault.OFF;
        int ranges,legacyReads,wholePacks;
        long wireBytes,rangeBytes;
        Runnable afterRange;
        public byte[] get(String exact,int max)throws IOException{
            must(exact.startsWith(OLD)||exact.startsWith(PREFIX)||segmentedAllowed&&exact.startsWith(SEGMENTED),"request escaped fixture namespaces");
            byte[] present=objects.get(exact);operations.add("GET "+exact);
            if(exact.startsWith(OLD))legacyReads++;
            if(present==null)return null;
            if(present.length>max)throw new IOException("Fixture GET too large");
            if(exact.startsWith(PREFIX+"pack/")||exact.startsWith(SEGMENTED+"pack/"))wholePacks++;
            wireBytes+=present.length;
            if(afterPositiveGet!=null&&exact.startsWith(SEGMENTED+"pack/")){
                Runnable interrupt=afterPositiveGet;afterPositiveGet=null;interrupt.run();
            }
            return present.clone();
        }
        public List<String> list(String prefix,int max)throws IOException{
            must(prefix.startsWith(OLD),"fixture only lists legacy objects");
            List<String> out=new ArrayList<>();
            for(String key:objects.keySet())if(key.startsWith(prefix)){if(out.size()==max)throw new IOException("too many fixture objects");out.add(key);}
            return out;
        }
        public void put(String key,byte[] encrypted)throws IOException{
            must(key.startsWith(OLD)&&quota!=null,"legacy writes only during V1 seeding");
            quota.reserve(key,encrypted.length);store(key,encrypted);
        }
        public void putIfAbsent(String key,byte[] encrypted)throws IOException{
            must((key.startsWith(PREFIX)||segmentedAllowed&&key.startsWith(SEGMENTED))&&quota!=null&&!forbidRemotePut,
                "V3 writes only under isolated fixture cap");
            String alias=key.startsWith(SEGMENTED)?BundleBodyOutboxV3.reservation(fixtureIdentity(),key):
                OLD+"blob/"+hex(hash(text("isolated-lab-v3/"+key)));
            quota.reserve(alias,encrypted.length);store(key,encrypted);
            operations.add("PUT "+key);puts++;
            if(acceptedOnDisk!=null){
                try(FileOutputStream file=new FileOutputStream(acceptedOnDisk.toFile());DataOutputStream out=new DataOutputStream(file)){
                    out.writeUTF(key);out.writeInt(encrypted.length);out.write(encrypted);out.flush();file.getFD().sync();
                }
                try(java.nio.channels.FileChannel folder=java.nio.channels.FileChannel.open(acceptedOnDisk.getParent(),StandardOpenOption.READ)){
                    folder.force(true);
                }
                Runtime.getRuntime().halt(83);
            }
            if(loseBodyReply!=null&&key.startsWith(SEGMENTED+loseBodyReply+"/")){
                loseBodyReply=null;throw new IOException("Synthetic accepted body reply lost");
            }
            if(lostCommitAck&&key.startsWith(SEGMENTED+"commit/")){lostCommitAck=false;throw new IOException("Synthetic accepted commit reply lost");}
        }
        private void store(String address,byte[] encrypted){
            must(address.endsWith(hex(hash(encrypted)))&&objects.putIfAbsent(address,encrypted.clone())==null,
                "immutable fixture ciphertext mismatch or duplicate");
        }
        public BundleOpaqueTableV3.Backend backend(){return current;}
        public String fixtureIdentity(){return fixtureId;}
        public BundleOpaqueTableV3.RangeLease openRange(BundleOpaqueTableV3.Target wanted,BooleanSupplier live)throws IOException{
            if(!live.getAsBoolean()||wanted.backend!=identity)throw new IOException("Fixture Range lease denied");
            if(borrowPrevious)return lastLease;
            BundleOpaqueTableV3.Target bound=wrongTarget?lastTarget:wanted;
            BundleOpaqueTableV3.Backend actual=wrongBackend?stranger:identity;
            lastTarget=wanted;openedRanges++;
            AtomicBoolean closed=new AtomicBoolean();
            BlockedRange injected=blockNext;blockNext=null;
            lastLease=new BundleOpaqueTableV3.RangeLease(actual,bound){
                public byte[] readExact()throws IOException{
                    if(injected!=null){
                        injected.contacted.countDown();
                        try{if(!injected.released.await(5,TimeUnit.SECONDS))throw new IOException("Blocked Range timed out");}
                        catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new InterruptedIOException("Fixture Range canceled");}
                    }
                    if(closed.get()||!live.getAsBoolean())throw new IOException("Owned Range connection closed");
                    byte[] data=serveRange(bound.packet,bound.offset,bound.length,bound.total);
                    if(closed.get()||!live.getAsBoolean())throw new IOException("Owned Range response revoked");
                    return data;
                }
                public void close(){
                    if(closed.compareAndSet(false,true)){
                        closedRanges++;
                        if(injected!=null)injected.released.countDown();
                    }
                }
            };
            return lastLease;
        }
        public byte[] range(String key,long at,int count,long total)throws IOException{return serveRange(key,at,count,total);}
        private byte[] serveRange(String key,long at,int count,long total)throws IOException{
            boolean v3=key.startsWith(PREFIX+"pack/")||segmentedAllowed&&key.startsWith(SEGMENTED+"pack/");
            must(v3||key.startsWith(OLD+"pack/"),"range outside pack namespace");
            byte[] present=objects.get(key);
            if(present==null||present.length!=total||at<0||count<=0||at>total-count)throw new IOException("Incorrect exact Range");
            byte[] response=Arrays.copyOfRange(present,(int)at,(int)at+count);
            if(!v3){legacyReads++;return response;}
            ranges++;operations.add("RANGE "+key);Fault selected=fault;fault=Fault.OFF;
            String expected="bytes "+at+"-"+(at+count-1)+"/"+total;
            String contentRange=selected==Fault.HEADER?"bytes "+(at+1)+"-"+(at+count)+"/"+total:expected;
            if(selected==Fault.BAD_CIPHER)response[0]^=1;
            if(selected==Fault.SHORT)response=Arrays.copyOf(response,count-1);
            rangeBytes+=response.length;wireBytes+=response.length;
            if(afterRange!=null){Runnable hook=afterRange;afterRange=null;hook.run();}
            if(!expected.equals(contentRange)||response.length!=count)throw new IOException("Invalid Range response");
            return response;
        }
    }
    private static final class Witness {
        final BundleOpaqueTableV3.Metadata metadata;
        final byte[] body;
        Witness(String id,String name,String mime,String path,byte[] body)throws IOException{
            metadata=new BundleOpaqueTableV3.Metadata(id,name,mime,path,1234);this.body=body;
        }
        BundleOpaqueTableV3.Input input()throws IOException{return new BundleOpaqueTableV3.Input(metadata,body);}
    }
    public static final class Clip {
        private final BundleOpaqueTableV3.Member member;
        private final Storage remote;
        private Clip(BundleOpaqueTableV3.Member member,Storage remote){this.member=member;this.remote=remote;}
        public BundleOpaqueTableV3.Member member(){return member;}
        public BundleOpaqueTableV3.Session open(BooleanSupplier live)throws IOException{return member.open(RECOVERY,live);}
        public int ranges(){return remote.ranges;}
        public int wholePacks(){return remote.wholePacks;}
        public long rangeBytes(){return remote.rangeBytes;}
    }
    private static void exact(BundleOpaqueTableV3.Member member,Witness witness)throws IOException{
        BundleOpaqueTableV3.Metadata metadata=witness.metadata;
        must(member.id().equals(metadata.id)&&member.author().equals(A)&&member.name().equals(metadata.name)&&
            member.path().equals(metadata.path)&&member.mime().equals(metadata.mime)&&member.modified()==1234&&
            member.size()==witness.body.length&&MessageDigest.isEqual(member.expectedHash(),hash(witness.body)),"signed row metadata or identity changed");
        try(BundleOpaqueTableV3.Session read=member.open(RECOVERY,()->true)){
            must(Arrays.equals(read.read(0,witness.body.length),witness.body)&&Arrays.equals(read.read(3,5),Arrays.copyOfRange(witness.body,3,8)),
                "wrong selected bytes or random seek");
        }
    }

    private static String seedOld(Path file,Storage store,CloudRoster.Verified trust,KeyPair signer,byte[] before)throws Exception{
        CloudIndex index=new CloudIndex(V,RECOVERY,store);
        CloudWriter writer=new CloudWriter(file.resolve("old-writer"),A,signer,trust,RECOVERY,new PackedFiles(V,RECOVERY,store),
            index,CloudMilestones.admitted(file.resolve("old-head"),trust,true));
        CloudBatch.FileEntry old=new CloudBatch.FileEntry(ID,"Старый файл.bin","application/octet-stream","Download",before.length,1234);
        CloudWriter.Result done=writer.step(Collections.singletonList(old),ignored->new PackedFiles.Source(){
            public InputStream open(){return new ByteArrayInputStream(before);}
            public byte[] read(long offset,int count){return Arrays.copyOfRange(before,(int)offset,(int)offset+count);}
        },20,8,()->true,()->true);
        must(done.complete&&done.verified.rows.size()==1,"legacy witness incomplete");
        return done.verified.object;
    }
    private static byte[] oldWitness(Path path,Storage store,CloudRoster.Verified trust,String expectedHead,byte[] before)throws Exception{
        CloudIndex index=new CloudIndex(V,RECOVERY,store);Path p=path.resolve("known-old");
        CloudMilestones high=CloudMilestones.admitted(p,trust,!Files.exists(p));
        CloudArchiveProjection report=CloudArchiveProjection.read(index,trust,high,()->true);
        must(report.items.size()==1&&high.get(A).object.equals(expectedHead)&&report.items.get(0).row.id.equals(ID),"legacy head or ID changed");
        try(CloudRoute known=CloudRoute.open(new PackedFiles(V,RECOVERY,store),index,report.items.get(0).row,null,()->true)){
            must(Arrays.equals(known.read(0,before.length),before)&&MessageDigest.isEqual(hash(before),known.expectedHash()),
                "legacy immutable original changed");
        }
        return BundleWriteV2.wire(out->{
            out.writeUTF(expectedHead);out.write(hash(before));
            for(Map.Entry<String,byte[]> each:store.objects.entrySet())if(each.getKey().startsWith(OLD)){
                out.writeUTF(each.getKey());out.write(hash(each.getValue()));
            }
        });
    }
    private static BundleOpaqueDirectoryV3.Locator locator(Witness witness,String table,int ordinal)throws IOException{
        return new BundleOpaqueDirectoryV3.Locator(witness.metadata.id,table,ordinal,witness.body.length,hash(witness.body));
    }
    private static String kind(String key,String kind){return key.substring((PREFIX+kind+"/").length());}
    private static String tableOf(CloudRoster.Verified roster,BundleOpaqueDirectoryV3.Pin pin,Storage store,String id)throws Exception{
        BundleOpaqueDirectoryV3.View view=BundleOpaqueDirectoryV3.openFixture(roster,A,pin,store,RECOVERY,()->true);
        return view.lookup(id,RECOVERY,()->true).orElseThrow(AssertionError::new).table;
    }
    private static BundleOpaqueDirectoryV3.Pin rogue(CloudRoster.Verified roster,KeyPair writer,String ready,Witness wanted,
                                                    Storage remote,String table,int ordinal)throws IOException{
        return BundleOpaqueDirectoryV3.publishFixture(roster,A,ready,Collections.singletonList(locator(wanted,table,ordinal)),remote,
            writer.getPrivate(),RECOVERY,()->true);
    }
    private static void badMetadata(CloudRoster.Verified roster,KeyPair writer,String census,String oldHead,Storage store,
                                    Witness target,boolean signed,byte[] name,String mime,String path)throws Exception{
        // Independent laboratory encoder deliberately bypasses the valid display writer.
        String identity="notes/local-prototype/v3/table/"+BASE+roster.fingerprint+"/", scope=identity+census+"/";
        byte[] fakePacket=new byte[target.body.length+16], batch=new byte[16], iv=new byte[12];
        SecureRandom random=new SecureRandom();random.nextBytes(batch);random.nextBytes(iv);
        byte[] body=BundleWriteV2.wire(out->{
            out.writeUTF(scope+"table");out.write(batch);out.writeUTF(hex(hash(fakePacket)));out.writeInt(fakePacket.length);out.writeShort(1);
            rawField(out,text(target.metadata.id));rawField(out,name);rawField(out,text(mime));rawField(out,text(path));out.writeLong(1234);
            out.writeLong(0);out.writeInt(fakePacket.length);out.writeInt(target.body.length);out.write(hash(target.body));out.write(hash(fakePacket));
        });
        byte[] signature=signed?BundleWriteV2.signFixture(body,writer.getPrivate()):body;
        Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(RECOVERY,"HmacSHA256"));mac.update(text(scope+"table-key"));
        byte[] derived=mac.doFinal(batch);
        Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(derived,"AES"),new GCMParameterSpec(128,iv));aes.updateAAD(text(scope+"table-envelope"));
        byte[] cipher=aes.doFinal(signature);
        byte[] wire=BundleWriteV2.wire(out->{out.write(batch);out.write(iv);out.write(cipher);});
        String table=hex(hash(wire));store.putIfAbsent(PREFIX+"table/"+table,wire);
        byte[] readyWire=BundleWriteV2.signFixture(BundleWriteV2.wire(out->{
            out.writeUTF(identity+"ready");out.writeUTF(census);out.writeUTF(oldHead);out.writeShort(1);out.writeUTF(table);
        }),writer.getPrivate());
        String ready=hex(hash(readyWire));store.putIfAbsent(PREFIX+"ready/"+ready,readyWire);
        BundleOpaqueDirectoryV3.Pin pin=rogue(roster,writer,ready,target,store,table,0);
        BundleOpaqueTableV3.ActiveView malformed=BundleOpaqueTableV3.openFixture(roster,A,pin,oldHead,store.identity,store,RECOVERY,()->true);
        deny(()->malformed.lookup(ID,RECOVERY,()->true));
    }
    private static void changedValidName(CloudRoster.Verified roster,KeyPair writer,String census,String oldHead,Storage store,
                                         Witness target,String originalTable)throws Exception{
        String identity="notes/local-prototype/v3/table/"+BASE+roster.fingerprint+"/",scope=identity+census+"/";
        byte[] untouched=store.objects.get(PREFIX+"table/"+originalTable);
        byte[] token=Arrays.copyOf(untouched,16),priorIv=Arrays.copyOfRange(untouched,16,28),newIv=new byte[12];
        new SecureRandom().nextBytes(newIv);
        Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(RECOVERY,"HmacSHA256"));mac.update(text(scope+"table-key"));
        byte[] key=mac.doFinal(token);
        Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,priorIv));aes.updateAAD(text(scope+"table-envelope"));
        byte[] raw=BundleReadV2.verify(aes.doFinal(Arrays.copyOfRange(untouched,28,untouched.length)),writer.getPublic());
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            in.readUTF();in.readFully(new byte[16]);in.readUTF();in.readInt();in.readUnsignedShort();
            byte[] id=new byte[in.readUnsignedShort()];in.readFully(id);
            must(new String(id,StandardCharsets.UTF_8).equals(ID),"wrong AAD witness row");
            int length=in.readUnsignedShort(),offset=raw.length-in.available();
            int found=0;
            for(int i=offset;i<offset+length;i++)if(raw[i]=='1'){raw[i]='2';found++;}
            must(found==1,"missing fixture name witness");
        }
        byte[] signed=BundleWriteV2.signFixture(raw,writer.getPrivate());
        aes.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,newIv));aes.updateAAD(text(scope+"table-envelope"));
        byte[] encrypted=aes.doFinal(signed);
        byte[] replacement=BundleWriteV2.wire(out->{out.write(token);out.write(newIv);out.write(encrypted);});
        String table=hex(hash(replacement));store.putIfAbsent(PREFIX+"table/"+table,replacement);
        byte[] readyWire=BundleWriteV2.signFixture(BundleWriteV2.wire(out->{
            out.writeUTF(identity+"ready");out.writeUTF(census);out.writeUTF(oldHead);out.writeShort(1);out.writeUTF(table);
        }),writer.getPrivate());
        String ready=hex(hash(readyWire));store.putIfAbsent(PREFIX+"ready/"+ready,readyWire);
        BundleOpaqueDirectoryV3.Pin wrong=rogue(roster,writer,ready,target,store,table,0);
        BundleOpaqueTableV3.Member row=BundleOpaqueTableV3.openFixture(roster,A,wrong,oldHead,store.identity,store,RECOVERY,()->true)
            .lookup(ID,RECOVERY,()->true).orElseThrow(AssertionError::new);
        must(row.name().equals("Съёмка 02.mp4"),"new valid signed metadata did not reach authenticated table result");
        int before=store.ranges;
        try(BundleOpaqueTableV3.Session s=row.open(RECOVERY,()->true)){deny(()->s.read(0,1));}
        must(store.ranges==before+1,"name-only AAD mismatch did not reach exact old ciphertext frame");
    }
    private static void rawField(DataOutputStream out,byte[] b)throws IOException{out.writeShort(b.length);out.write(b);}

    private static void ownership(CloudRoster.Verified trust,BundleOpaqueDirectoryV3.Pin pin,String old,Storage remote,
                                  byte[] expected)throws Exception{
        int untouched=remote.operations.size();
        deny(()->BundleOpaqueTableV3.openFixture(trust,A,pin,old,remote.stranger,remote,RECOVERY,()->true));
        must(remote.operations.size()==untouched,"foreign physical store reached metadata");
        AtomicBoolean parent=new AtomicBoolean(true);
        BundleOpaqueTableV3.ActiveView view=BundleOpaqueTableV3.openFixture(trust,A,pin,old,remote.identity,remote,RECOVERY,parent::get);
        BundleOpaqueTableV3.Member left=view.lookup(ID,RECOVERY,()->true).orElseThrow(AssertionError::new);
        BundleOpaqueTableV3.Member right=view.lookup(SIBLING,RECOVERY,()->true).orElseThrow(AssertionError::new);
        int startRanges=remote.ranges,startOpen=remote.openedRanges,startClose=remote.closedRanges;
        try(BundleOpaqueTableV3.Session first=left.open(RECOVERY,()->true);BundleOpaqueTableV3.Session second=right.open(RECOVERY,()->true)){
            must(Arrays.equals(first.read(0,9),Arrays.copyOf(expected,9))&&remote.ranges==startRanges+1,
                "first independent preview bytes differ");
            first.close();first.close();
            deny(()->first.read(0,1));
            // The second lease was opened before close, but no bytes are cached yet.
            must(remote.closedRanges==startClose+1&&sameTail(second,expected)&&remote.ranges==startRanges+2,
                "closing one preview closed the other independent Range");
            BundleOpaqueTableV3.Member again=view.lookup(ID,RECOVERY,()->true).orElseThrow(AssertionError::new);
            // Metadata Reader remains available; this is a fresh independent Range lease.
            try(BundleOpaqueTableV3.Session third=again.open(RECOVERY,()->true)){
                must(sameTail(third,expected)&&remote.ranges==startRanges+3,"fresh Range after close was unavailable");
                remote.borrowPrevious=true;
                try{deny(()->again.open(RECOVERY,()->true));}finally{remote.borrowPrevious=false;}
                must(remote.closedRanges==startClose+1&&sameTail(third,expected),"rejected borrowed lease closed the legitimate owner");
                // Stale target from the same Member has matching numeric
                // range and packet; it still cannot be reused by another open.
                remote.wrongTarget=true;
                try{deny(()->again.open(RECOVERY,()->true));}finally{remote.wrongTarget=false;}
                remote.wrongBackend=true;
                try{deny(()->right.open(RECOVERY,()->true));}finally{remote.wrongBackend=false;}
                must(remote.ranges==startRanges+3&&remote.closedRanges==startClose+3,
                    "foreign target emitted a Range or leaked its dedicated connection");
                parent.set(false);
                int stopped=remote.operations.size();
                deny(()->second.read(0,1));deny(()->third.read(0,1));
                deny(()->view.lookup(ID,RECOVERY,()->true));deny(()->again.open(RECOVERY,()->true));
                must(remote.operations.size()==stopped,"parent revoke allowed cached/read/new transport path");
            }
        }
        must(remote.openedRanges==startOpen+5&&remote.closedRanges==startClose+5,"independent Range leases did not balance after close/revoke");
    }

    private static boolean sameTail(BundleOpaqueTableV3.Session read,byte[] bytes)throws IOException{
        int offset=bytes.length-17;
        return Arrays.equals(read.read(offset,17),Arrays.copyOfRange(bytes,offset,bytes.length));
    }

    public static void verify(Path root,byte[] media,AndroidCheck android)throws Exception{
        Files.createDirectory(root);
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(256);
        KeyPair signer=gen.generateKeyPair(),owner=gen.generateKeyPair();
        byte[] roster=CloudRoster.sign(V,EPOCH,BUDGET,Collections.singletonList(new CloudRoster.Member(A,"Fixture author",signer.getPublic(),BUDGET)),
            owner.getPrivate());
        CloudRoster.Verified trust=CloudRoster.verify(V,EPOCH,owner.getPublic(),roster);
        Storage store=new Storage();byte[] before=new byte[320*1024+17];new Random(7).nextBytes(before);
        Witness clip=new Witness(ID,LABEL,TYPE,PATH,media);
        List<Witness> source=new ArrayList<>();source.add(clip);
        source.add(new Witness(SIBLING,"Копия 01.mp4",TYPE,"",media)); // identical size/hash, genuinely distinct IDs and metadata.
        for(int i=2;i<73;i++){
            String id=hex(hash(text("opaque file fixture "+i)));
            if((i&1)!=0)id+="_"+hex(hash(text("source incarnation "+i))).substring(0,24);
            byte[] data=new byte[1024+i*17];new Random(i).nextBytes(data);
            source.add(new Witness(id,"Отчёт "+i+".bin","application/octet-stream","Разное/Папка",data));
        }
        try(CloudLedger budget=new CloudLedger(root.resolve("budget-v1.log").toFile(),BUDGET,true)){
            store.quota=budget;
            String old=seedOld(root,store,trust,signer,before);
            byte[] witnessV1=oldWitness(root,store,trust,old,before);
            byte[] frozen=BundleWriteV2.signFixture(BundleWriteV2.wire(out->{
                out.writeUTF(old);out.writeInt(source.size());
                for(Witness file:source){
                    out.writeUTF(file.metadata.id);out.writeUTF(file.metadata.name);out.writeUTF(file.metadata.mime);
                    out.writeUTF(file.metadata.path);out.write(hash(file.body));
                }
            }),signer.getPrivate());
            String census=hex(hash(frozen));
            List<BundleOpaqueTableV3.AcceptedTable> ready=new ArrayList<>();
            for(int i=0;i<source.size();i+=24){
                List<BundleOpaqueTableV3.Input> group=new ArrayList<>();
                for(int j=i;j<Math.min(source.size(),i+24);j++)group.add(source.get(j).input());
                ready.add(BundleOpaqueTableV3.putFixture(trust,A,census,group,store,signer.getPrivate(),RECOVERY,()->true));
            }
            BundleOpaqueDirectoryV3.Pin pin=BundleOpaqueTableV3.publishFixture(trust,A,census,old,ready,store,signer.getPrivate(),RECOVERY,()->true);
            int start=store.operations.size(),whole=store.wholePacks,oldGets=store.legacyReads;
            long transferred=store.wireBytes,selectedBytes=store.rangeBytes;
            BundleOpaqueTableV3.ActiveView cold=BundleOpaqueTableV3.openFixture(trust,A,pin,old,store.identity,store,RECOVERY,()->true);
            BundleOpaqueTableV3.Member picked=cold.lookup(ID,RECOVERY,()->true).orElseThrow(AssertionError::new);
            exact(picked,clip);
            must(store.operations.size()==start+5&&store.rangeBytes-selectedBytes==media.length+16&&store.wholePacks==whole&&
                store.legacyReads==oldGets,"cold V3 path visited more than READY/dir/page/table/one Range");
            System.out.printf("Stage H 73-payload archive: 4 metadata GETs + 1 exact Range; %d selected clear, %d range, %d total B%n",
                media.length,store.rangeBytes-selectedBytes,store.wireBytes-transferred);
            if(android!=null)android.verify(new Clip(picked,store));
            for(Witness file:source)exact(cold.lookup(file.metadata.id,RECOVERY,()->true).orElseThrow(AssertionError::new),file);

            int deniedBefore=store.ranges,currentOld=store.legacyReads;
            for(String path:Arrays.asList("/Разное","Разное//Папка","Разное/../Личное","Разное/./A","Разное\\Личное",
                "C:/bad","Разное/%2e%2e/A","Разное/%252e/A","Разное/A\u202e")) {
                deny(()->new BundleOpaqueTableV3.Metadata(ID,LABEL,TYPE,path,1234));
            }
            for(String name:Arrays.asList("../file","dot/other","..","документ\n.pdf","bad\ud800")) {
                deny(()->new BundleOpaqueTableV3.Metadata(ID,name,TYPE,"",1234));
            }
            deny(()->new BundleOpaqueTableV3.Metadata(ID,LABEL,"video/mp4; ignored=value",PATH,1234));
            deny(()->new BundleOpaqueTableV3.Metadata(ID,LABEL,"video/*",PATH,1234));

            String table=tableOf(trust,pin,store,ID);
            BundleOpaqueDirectoryV3.Pin cross=rogue(trust,signer,pin.archive,clip,store,table,1);
            BundleOpaqueTableV3.ActiveView switched=BundleOpaqueTableV3.openFixture(trust,A,cross,old,store.identity,store,RECOVERY,()->true);
            deny(()->switched.lookup(ID,RECOVERY,()->true)); // same clear size/hash, wrong physical member ID
            Set<String> prior=new HashSet<>(store.objects.keySet());
            BundleOpaqueTableV3.putFixture(trust,A,census,Collections.singletonList(clip.input()),store,signer.getPrivate(),RECOVERY,()->true);
            String outsider=store.objects.keySet().stream().filter(k->k.startsWith(PREFIX+"table/")&&!prior.contains(k)).findFirst().orElseThrow(AssertionError::new);
            BundleOpaqueDirectoryV3.Pin mixed=rogue(trust,signer,pin.archive,clip,store,kind(outsider,"table"),0);
            BundleOpaqueTableV3.ActiveView outsiderView=BundleOpaqueTableV3.openFixture(trust,A,mixed,old,store.identity,store,RECOVERY,()->true);
            int ops=store.operations.size();deny(()->outsiderView.lookup(ID,RECOVERY,()->true));
            must(!store.operations.subList(ops,store.operations.size()).contains("GET "+outsider),"unadmitted table even reached metadata GET");
            badMetadata(trust,signer,census,old,store,clip,false,text(LABEL),TYPE,PATH);
            badMetadata(trust,signer,census,old,store,clip,true,text(LABEL),TYPE,"Архив/../Секрет");
            badMetadata(trust,signer,census,old,store,clip,true,text(LABEL),"video/mp4; sneaky=1",PATH);
            badMetadata(trust,signer,census,old,store,clip,true,new byte[]{(byte)0xc0,(byte)0xaf},TYPE,PATH);
            deny(()->BundleOpaqueTableV3.openFixture(trust,A,pin,"",store.identity,store,RECOVERY,()->true));
            must(store.ranges==deniedBefore&&store.legacyReads==currentOld,"unverified metadata opened payload or legacy fallback");
            changedValidName(trust,signer,census,old,store,clip,table);

            for(Fault f:new Fault[]{Fault.HEADER,Fault.SHORT,Fault.BAD_CIPHER}){
                try(BundleOpaqueTableV3.Session read=picked.open(RECOVERY,()->true)){
                    store.fault=f;deny(()->read.read(0,1));deny(()->read.read(0,1));
                }
            }
            AtomicBoolean usable=new AtomicBoolean(true);
            BundleOpaqueTableV3.ActiveView leased=BundleOpaqueTableV3.openFixture(trust,A,pin,old,store.identity,store,RECOVERY,usable::get);
            BundleOpaqueTableV3.Member once=leased.lookup(ID,RECOVERY,()->true).orElseThrow(AssertionError::new);
            try(BundleOpaqueTableV3.Session read=once.open(RECOVERY,()->true)){
                store.afterRange=()->usable.set(false);deny(()->read.read(0,1));
            }
            int stopped=store.operations.size();deny(()->leased.lookup(ID,RECOVERY,()->true));deny(()->once.open(RECOVERY,()->true));
            must(store.operations.size()==stopped&&store.ranges==deniedBefore+5&&store.legacyReads==currentOld&&store.wholePacks==whole+1,
                "bad or revoked read retried, read whole pack, or fell back");
            ownership(trust,pin,old,store,media);
            must(Arrays.equals(witnessV1,oldWitness(root,store,trust,old,before)),"immutable V1 witness not preserved");
        }
        System.out.println("PASS Stage H actual 73 V3 payloads, signed exact metadata, cold ranges, ready membership, malformed signed traversal/UTF, independent closeable Range leases, revoked reads, unchanged V1");
    }
    private static void segmented(Path root)throws Exception{
        Files.createDirectory(root);
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(256);
        KeyPair signer=gen.generateKeyPair(),owner=gen.generateKeyPair();
        byte[] roster=CloudRoster.sign(V,EPOCH,BUDGET,Collections.singletonList(new CloudRoster.Member(A,"Segmented fixture author",signer.getPublic(),BUDGET)),
            owner.getPrivate());
        CloudRoster.Verified trust=CloudRoster.verify(V,EPOCH,owner.getPublic(),roster);
        Storage store=new Storage();store.segmentedAllowed=true;
        byte[] before=new byte[320*1024+17],whole=new byte[9*BundleSegmentedV3.BLOCK+37],added=new byte[8191];
        new Random(11).nextBytes(before);new Random(27).nextBytes(whole);new Random(37).nextBytes(added);
        String extra=hex(hash(text("segmented stable extra synthetic ID")));
        BundleOpaqueTableV3.Metadata big=new BundleOpaqueTableV3.Metadata(ID,"Старый файл.bin","application/octet-stream","Download",1234);
        BundleOpaqueTableV3.Metadata empty=new BundleOpaqueTableV3.Metadata(SIBLING,"Пустой.txt","text/plain","Документы",0);
        BundleOpaqueTableV3.Metadata addition=new BundleOpaqueTableV3.Metadata(extra,"Новый.bin","application/octet-stream","",0);
        byte[] privateState=hash(text("distinct segmented fixture journal secret"));
        Path marker=root.resolve("segmented-private-state");
        try(CloudLedger budget=new CloudLedger(root.resolve("budget-v1.log").toFile(),BUDGET,true)){
            store.quota=budget;
            String old=seedOld(root,store,trust,signer,before);
            byte[] baseline=oldWitness(root,store,trust,old,before);
            BundleSegmentedV3.Scope scope=new BundleSegmentedV3.Scope(trust,A,hex(hash(text("authorized segmented test cohort"))),old,store.identity,store.fixtureIdentity());
            int start=store.operations.size(),doubleReadBefore=store.wholePacks;
            BundleSegmentedV3.Produced encoded=BundleSegmentedV3.stageFixture(scope,big,whole.length,hash(whole),
                (at,n)->{
                    must(n<=128*1024&&at>=0&&at<=whole.length-n,"source read became unbounded");
                    return Arrays.copyOfRange(whole,(int)at,(int)at+n);
                },store,RECOVERY,signer.getPrivate(),()->true);
            int beforeEmpty=store.puts;
            deny(()->BundleSegmentedV3.stageFixture(scope,empty,0,hash(text("not-empty")),
                (at,n)->{throw new AssertionError("Empty source requested file bytes");},store,RECOVERY,signer.getPrivate(),()->true));
            must(store.puts==beforeEmpty,"dishonest signed empty candidate wrote a child");
            BundleSegmentedV3.Produced zero=BundleSegmentedV3.stageFixture(scope,empty,0,hash(new byte[0]),
                (at,n)->{throw new AssertionError("Empty source requested file bytes");},store,RECOVERY,signer.getPrivate(),()->true);
            BundleSegmentedV3.Snapshot snapshot=BundleSegmentedV3.indexFixture(scope,Arrays.asList(encoded,zero),store,RECOVERY,signer.getPrivate(),()->true);
            List<String> writerTrace=new ArrayList<>(store.operations.subList(start,store.operations.size()));
            long writerPacks=writerTrace.stream().filter(s->s.startsWith("PUT "+SEGMENTED+"pack/")).count();
            long fullGets=store.wholePacks-doubleReadBefore;
            must(writerPacks==3&&fullGets==6,"expected exact per-pack positive readback and repeat pre-publication verification");
            BundleSegmentedPinV3.Pin genesis=new BundleSegmentedPinV3.Pin(0,"");
            BundleSegmentedPinV3.prepare(marker,scope,genesis,true,snapshot,store,signer.getPrivate(),RECOVERY,privateState,()->true);
            int pendingTraffic=store.operations.size();
            try(java.nio.channels.FileChannel owned=java.nio.channels.FileChannel.open(root.resolve("segmented-private-state.writer.lock"),
                    StandardOpenOption.WRITE);java.nio.channels.FileLock held=owned.lock()){
                deny(()->BundleSegmentedPinV3.finish(marker,scope,genesis,store,RECOVERY,privateState,()->true));
            }
            must(store.operations.size()==pendingTraffic,"parallel marker owner touched fixture storage");
            BundleSegmentedPinV3.Pin first=BundleSegmentedPinV3.finish(marker,scope,genesis,store,RECOVERY,privateState,()->true);
            must(first.sequence==1&&BundleSegmentedPinV3.active(marker,scope,RECOVERY,privateState,()->true).digest.equals(first.digest),
                "segmented active pin not independently confirmed");
            long withFinalAck=store.wholePacks-doubleReadBefore;
            must(withFinalAck==9,"initial candidate and final ACK must independently confirm all new packs");
            int cold=store.operations.size(),range=store.ranges,copies=store.wholePacks,legacyGets=store.legacyReads;
            BundleSegmentedV3.View view=BundleSegmentedPinV3.open(scope,first,store,RECOVERY,()->true);
            BundleSegmentedV3.Member selected=view.lookup(ID,RECOVERY,()->true).orElseThrow(AssertionError::new);
            must(selected.size==whole.length&&selected.metadata.id.equals(ID)&&selected.metadata.name.equals(big.name)&&
                MessageDigest.isEqual(selected.expectedHash(),hash(whole)),"large joined metadata or fingerprint differs");
            int boundary=4*BundleSegmentedV3.BLOCK-7;
            try(BundleSegmentedV3.Session open=selected.open(RECOVERY,()->true)){
                must(Arrays.equals(open.read(boundary,37),Arrays.copyOfRange(whole,boundary,boundary+37)),
                    "straddling true pack boundary returned wrong clear bytes");
            }
            must(store.ranges==range+2&&store.operations.size()==cold+5&&store.wholePacks==copies&&store.legacyReads==legacyGets,
                "cold large seek read whole groups or looked up legacy fallback");
            try(BundleSegmentedV3.Session open=selected.open(RECOVERY,()->true)){
                MessageDigest measured=sha();
                for(int at=0;at<whole.length;at+=BundleSegmentedV3.PAGE){
                    int n=Math.min(BundleSegmentedV3.PAGE,whole.length-at);measured.update(open.read(at,n));
                }
                must(MessageDigest.isEqual(measured.digest(),hash(whole)),"multi-pack copied archive bytes differ");
            }
            int noPayload=store.ranges;
            BundleSegmentedV3.Member zeroResult=view.lookup(SIBLING,RECOVERY,()->true).orElseThrow(AssertionError::new);
            try(BundleSegmentedV3.Session open=zeroResult.open(RECOVERY,()->true)){
                must(zeroResult.size==0&&Arrays.equals(zeroResult.expectedHash(),hash(new byte[0]))&&open.read(0,0).length==0,
                    "empty file was not a signed zero-byte result");
            }
            must(store.ranges==noPayload,"empty member made a payload request");
            BlockedRange blocked=new BlockedRange();store.blockNext=blocked;
            try(BundleSegmentedV3.Session cancel=selected.open(RECOVERY,()->true)){
                FutureTask<Boolean> waiting=new FutureTask<>(()->{
                    try{cancel.read(0,1);return false;}catch(IOException canceled){return true;}
                });
                Thread background=new Thread(waiting,"segmented-fixture-range");background.setDaemon(true);background.start();
                must(blocked.contacted.await(3,TimeUnit.SECONDS),"no in-flight Range to cancel");
                cancel.close();must(waiting.get(2,TimeUnit.SECONDS),"closing did not abort the owned exact Range");
            }
            must(store.ranges==noPayload,"canceled transport still returned payload");
            String actualStore=store.fixtureIdentity();
            store.fixtureId="fixture/"+hex(hash(text("wrong stable simulated backend")));
            int noForeign=store.operations.size();
            try{deny(()->BundleSegmentedPinV3.open(scope,first,store,RECOVERY,()->true));}
            finally{store.fixtureId=actualStore;}
            must(store.operations.size()==noForeign,"wrong stable backend reached fixture storage");
            store.fault=Fault.HEADER;
            try(BundleSegmentedV3.Session fail=selected.open(RECOVERY,()->true)){deny(()->fail.read(boundary,37));}
            must(store.legacyReads==legacyGets,"bad segmented range fell through to same-ID V1");
            AtomicBoolean live=new AtomicBoolean(true);
            BundleSegmentedV3.Member revocable=BundleSegmentedPinV3.open(scope,first,store,RECOVERY,live::get)
                .lookup(ID,RECOVERY,()->true).orElseThrow(AssertionError::new);
            try(BundleSegmentedV3.Session fail=revocable.open(RECOVERY,()->true)){
                store.afterRange=()->live.set(false);deny(()->fail.read(0,1));deny(()->fail.read(0,1));
            }

            // Even the same exact opaque ID/name may not silently replace the
            // previous signed content in this additive-only integration.
            byte[] altered=whole.clone();altered[55]^=1;
            BundleSegmentedV3.Produced replacement=BundleSegmentedV3.stageFixture(scope,big,altered.length,hash(altered),
                (at,n)->Arrays.copyOfRange(altered,(int)at,(int)at+n),store,RECOVERY,signer.getPrivate(),()->true);
            BundleSegmentedV3.Snapshot bad=BundleSegmentedV3.indexFixture(scope,Arrays.asList(replacement,zero),store,RECOVERY,signer.getPrivate(),()->true);
            int writes=store.puts;
            deny(()->BundleSegmentedPinV3.prepare(marker,scope,first,false,bad,store,signer.getPrivate(),RECOVERY,privateState,()->true));
            must(store.puts==writes&&BundleSegmentedPinV3.active(marker,scope,RECOVERY,privateState,()->true).digest.equals(first.digest),
                "same-ID input silently replaced a known visible row");

            Set<String> alreadyPresent=new HashSet<>(store.objects.keySet());
            BundleSegmentedV3.Produced extraFile=BundleSegmentedV3.stageFixture(scope,addition,added.length,hash(added),
                (at,n)->Arrays.copyOfRange(added,(int)at,(int)at+n),store,RECOVERY,signer.getPrivate(),()->true);
            BundleSegmentedV3.Snapshot extended=BundleSegmentedV3.indexFixture(scope,Arrays.asList(encoded,zero,extraFile),store,RECOVERY,
                signer.getPrivate(),()->true);
            BundleSegmentedPinV3.prepare(marker,scope,first,false,extended,store,signer.getPrivate(),RECOVERY,privateState,()->true);
            store.lostCommitAck=true;
            deny(()->BundleSegmentedPinV3.finish(marker,scope,first,store,RECOVERY,privateState,()->true));
            must(BundleSegmentedPinV3.active(marker,scope,RECOVERY,privateState,()->true).digest.equals(first.digest)&&
                !BundleSegmentedPinV3.open(scope,first,store,RECOVERY,()->true).lookup(extra,RECOVERY,()->true).isPresent(),
                "ambiguous accepted response prematurely activated new archive");
            int attempts=store.puts;
            // Lose a newly referenced child between accepted commit and ACK.
            // Neither recreating the pack nor trusting the detached signed pin is allowed.
            String newPack=store.objects.keySet().stream().filter(k->k.startsWith(SEGMENTED+"pack/")&&!alreadyPresent.contains(k))
                .findFirst().orElseThrow(AssertionError::new);
            byte[] missing=store.objects.remove(newPack);
            store.forbidRemotePut=true; // Positive readback of *already existing* pin only.
            deny(()->BundleSegmentedPinV3.finish(marker,scope,first,store,RECOVERY,privateState,()->true));
            must(BundleSegmentedPinV3.active(marker,scope,RECOVERY,privateState,()->true).digest.equals(first.digest)&&store.puts==attempts,
                "pruned new object let final ACK advance old pin");
            store.objects.put(newPack,missing);
            BundleSegmentedPinV3.Pin second=BundleSegmentedPinV3.finish(marker,scope,first,store,RECOVERY,privateState,()->true);
            byte[] encryptedCommit=store.objects.get(SEGMENTED+"commit/"+second.digest);
            must(!new String(encryptedCommit,StandardCharsets.ISO_8859_1).contains(ID)&&
                 !new String(encryptedCommit,StandardCharsets.ISO_8859_1).contains(SIBLING),"raw opaque IDs leaked into encrypted commit");
            must(second.sequence==2&&store.puts==attempts&&
                BundleSegmentedPinV3.active(marker,scope,RECOVERY,privateState,()->true).digest.equals(second.digest),"pending ack replayed charge or write");
            BundleSegmentedV3.View newView=BundleSegmentedPinV3.open(scope,second,store,RECOVERY,()->true);
            try(BundleSegmentedV3.Session file=newView.lookup(extra,RECOVERY,()->true).orElseThrow(AssertionError::new).open(RECOVERY,()->true)){
                must(Arrays.equals(file.read(0,added.length),added),"appended signed member differs");
            }
            store.forbidRemotePut=false;
            List<BundleSegmentedV3.Produced> broader=new ArrayList<>(Arrays.asList(encoded,zero,extraFile));
            for(int i=1;i<=58;i++){
                String retained=String.format(Locale.ROOT,"%064x",i);
                BundleOpaqueTableV3.Metadata item=new BundleOpaqueTableV3.Metadata(retained,"Сохранённый.txt","text/plain","",0);
                broader.add(BundleSegmentedV3.stageFixture(scope,item,0,hash(new byte[0]),
                    (at,n)->{throw new AssertionError("Empty retained source fetched bytes");},store,RECOVERY,signer.getPrivate(),()->true));
            }
            BundleSegmentedV3.Snapshot many=BundleSegmentedV3.indexFixture(scope,broader,store,RECOVERY,signer.getPrivate(),()->true);
            BundleSegmentedPinV3.prepare(marker,scope,second,false,many,store,signer.getPrivate(),RECOVERY,privateState,()->true);
            BundleSegmentedPinV3.Pin third=BundleSegmentedPinV3.finish(marker,scope,second,store,RECOVERY,privateState,()->true);
            // Exact lowercase lexicographic maximum comes after every old ID.
            BundleOpaqueTableV3.Metadata last=new BundleOpaqueTableV3.Metadata(
                new String(new char[64]).replace('\0','f'),"Последний.txt","text/plain","",0);
            broader.add(BundleSegmentedV3.stageFixture(scope,last,0,hash(new byte[0]),
                (at,n)->{throw new AssertionError("Empty append fetched bytes");},store,RECOVERY,signer.getPrivate(),()->true));
            int traceStart=store.operations.size();
            BundleSegmentedV3.Snapshot paged=BundleSegmentedV3.indexFixture(scope,broader,store,RECOVERY,signer.getPrivate(),()->true);
            List<String> leaves=new ArrayList<>();
            for(String event:store.operations.subList(traceStart,store.operations.size()))if(event.startsWith("PUT "+PREFIX+"page/"))
                leaves.add(event.substring(4));
            must(leaves.size()>=2,"need old-only encrypted leaf in new directory");
            BundleSegmentedPinV3.prepare(marker,scope,third,false,paged,store,signer.getPrivate(),RECOVERY,privateState,()->true);
            byte[] oldOnly=store.objects.remove(leaves.get(0));int untouchedWrites=store.puts,previousCopies=store.wholePacks;
            deny(()->BundleSegmentedPinV3.finish(marker,scope,third,store,RECOVERY,privateState,()->true));
            must(BundleSegmentedPinV3.active(marker,scope,RECOVERY,privateState,()->true).digest.equals(third.digest)&&
                untouchedWrites==store.puts,"missing regenerated old-only leaf let new ACK through");
            store.objects.put(leaves.get(0),oldOnly);
            BundleSegmentedPinV3.Pin fourth=BundleSegmentedPinV3.finish(marker,scope,third,store,RECOVERY,privateState,()->true);
            must(fourth.sequence==4&&store.wholePacks==previousCopies,"positive append reread historical payload packs");
            must(Arrays.equals(baseline,oldWitness(root,store,trust,old,before)),"immutable old V1 digest/body changed");
            long wire=store.objects.values().stream().mapToLong(body->pro.veor.notes.BucketCost.objectBillableBytes(body.length)).sum();
            must(budget.accounted()==wire,"more than one reservation per exact known committed object");
            System.out.printf("Stage I: %d packs, %d full positive pack GETs pre-marker / %d incl ACK; cold 3 metadata GETs + 2 bounded Ranges across a pack boundary%n",
                writerPacks,fullGets,withFinalAck);
        }
        System.out.println("PASS Stage I streamed 1,179,685 bytes and signed empty; exact old V1, additive-only, canceled Range, exclusive journal, pruned new PACK/old-only leaf denied, lost pin without replay");
    }

    private static final byte[] JKEY=hash(text("private Stage J synthetic outbox context"));
    private static final int JPACK=BundleSegmentedV3.GROUP;
    private static byte[] bodyFixture(int n){
        byte[] raw=new byte[n];new Random(901).nextBytes(raw);
        byte[] marker=text("PRIVATE_SOURCE_SENTINEL_FOR_STAGE_J_4839027628");
        System.arraycopy(marker,0,raw,0,marker.length);
        return raw;
    }
    private static BundleSegmentedV3.Source jSource(byte[] whole){
        return (at,n)->{
            must(n<=BundleSegmentedV3.BLOCK&&at>=0&&at<=whole.length-n,"outbox source read exceeds frozen bounds");
            return Arrays.copyOfRange(whole,(int)at,(int)at+n);
        };
    }
    private static void noClear(Path path)throws Exception{
        byte[] raw=Files.readAllBytes(path);
        String wire=new String(raw,StandardCharsets.ISO_8859_1);
        for(String victim:Arrays.asList(ID,"Owner-only Journal Name","PRIVATE_SOURCE_SENTINEL_FOR_STAGE_J_4839027628")){
            must(!wire.contains(victim),"outbox stored plaintext source, name or ID");
            must(!wire.contains(new String(victim.getBytes(StandardCharsets.UTF_16LE),StandardCharsets.ISO_8859_1)),"outbox stored UTF-16 metadata");
        }
        must(raw.length<=JPACK+64*1024,"outbox exceeds single body + bounded proof limit");
    }
    private static CloudRoster.Verified jTrust(KeyPair writer,KeyPair owner)throws Exception{
        byte[] roster=CloudRoster.sign(V,EPOCH,BUDGET,Collections.singletonList(new CloudRoster.Member(A,"Outbox fixture author",writer.getPublic(),BUDGET)),
            owner.getPrivate());
        return CloudRoster.verify(V,EPOCH,owner.getPublic(),roster);
    }
    private static BundleBodyOutboxV3.Slot jSlot(String label)throws IOException{
        return new BundleBodyOutboxV3.Slot(hex(hash(text("independent census job "+label))),ID);
    }
    private static BundleOpaqueTableV3.Metadata jMetadata()throws IOException{
        return new BundleOpaqueTableV3.Metadata(ID,"Owner-only Journal Name.bin","application/octet-stream","Download/Тест",1234);
    }
    private static BundleBodyOutboxV3.Wave jWave(Path path,BundleSegmentedV3.Scope scope,BundleOpaqueDirectoryV3.Pin grouped,
                                               BundleSegmentedV3.Source source,Storage store,int budget,PrivateKey writer,
                                               BooleanSupplier live)throws IOException{
        return BundleBodyOutboxV3.step(path,scope,grouped,jSlot("fixed-job"),source,store,store.quota,1,budget,RECOVERY,JKEY,writer,live);
    }
    private static void outbox(Path root)throws Exception{
        Files.createDirectory(root);
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(256);
        KeyPair writer=gen.generateKeyPair(),owner=gen.generateKeyPair();
        CloudRoster.Verified trust=jTrust(writer,owner);
        Storage store=new Storage();store.segmentedAllowed=true;
        Path journal=root.resolve("large-body");
        Path ledger=root.resolve("budget-v1.log");
        byte[] whole=bodyFixture(9*BundleSegmentedV3.BLOCK+37),v1=bodyFixture(571);
        Witness small=new Witness(ID,"Pinned grouped name","text/plain","Download",text("known old grouped bytes"));
        BundleSegmentedV3.Source read=jSource(whole),noSource=(at,n)->{throw new AssertionError("cold pending retry reread source");};
        try(CloudLedger quota=new CloudLedger(ledger.toFile(),BUDGET,true)){
            store.quota=quota;
            String old=seedOld(root,store,trust,writer,v1);byte[] v1Pin=oldWitness(root,store,trust,old,v1);
            String hCensus=hex(hash(text("true old grouped fixture census")));
            BundleOpaqueTableV3.AcceptedTable oldSmall=BundleOpaqueTableV3.putFixture(trust,A,hCensus,Collections.singletonList(small.input()),
                store,writer.getPrivate(),RECOVERY,()->true);
            BundleOpaqueDirectoryV3.Pin grouped=BundleOpaqueTableV3.publishFixture(trust,A,hCensus,old,Collections.singletonList(oldSmall),
                store,writer.getPrivate(),RECOVERY,()->true);
            exact(BundleOpaqueTableV3.openFixture(trust,A,grouped,old,store.identity,store,RECOVERY,()->true)
                .lookup(ID,RECOVERY,()->true).orElseThrow(AssertionError::new),small);
            BundleSegmentedV3.Scope scope=new BundleSegmentedV3.Scope(trust,A,hex(hash(text("new complete segmented census"))),
                old,store.identity,store.fixtureIdentity());
            BundleBodyOutboxV3.prepare(journal,scope,grouped,jSlot("fixed-job"),jMetadata(),whole.length,hash(whole),read,store,RECOVERY,JKEY,writer.getPrivate(),()->true);
            noClear(journal);
            Path other=root.resolve("other-job");
            BundleBodyOutboxV3.prepare(other,scope,grouped,jSlot("other-job"),jMetadata(),whole.length,hash(whole),read,store,
                RECOVERY,JKEY,writer.getPrivate(),()->true);
            byte[] pristine=Files.readAllBytes(journal);
            int start=store.operations.size();long already=quota.accounted();
            Files.copy(other,journal,StandardCopyOption.REPLACE_EXISTING);
            deny(()->jWave(journal,scope,grouped,noSource,store,JPACK,writer.getPrivate(),()->true));
            Files.write(journal,pristine);
            must(jWave(journal,scope,grouped,noSource,store,JPACK-1,writer.getPrivate(),()->true).items==0&&start==store.operations.size(),
                "one byte below wave limit caused traffic or source read");
            deny(()->jWave(journal,scope,null,noSource,store,JPACK,writer.getPrivate(),()->true));
            deny(()->BundleBodyOutboxV3.step(journal,scope,grouped,jSlot("fixed-job"),noSource,store,quota,1,JPACK,hash(text("wrong-recovery")),JKEY,
                writer.getPrivate(),()->true));
            byte[] bad=pristine.clone();bad[bad.length-1]^=1;Files.write(journal,bad);
            deny(()->jWave(journal,scope,grouped,noSource,store,JPACK,writer.getPrivate(),()->true));Files.write(journal,pristine);
            deny(()->jWave(journal,scope,grouped,(at,n)->{
                byte[] changed=read.read(at,n);changed[0]^=1;return changed;
            },store,JPACK,writer.getPrivate(),()->true));
            Path sentinel=Files.write(root.resolve("must-not-mutate"),text("outside journal sentinel")),temp=root.resolve("large-body.pending.tmp");
            Files.createSymbolicLink(temp,sentinel);
            deny(()->jWave(journal,scope,grouped,read,store,JPACK,writer.getPrivate(),()->true));
            must(Arrays.equals(Files.readAllBytes(sentinel),text("outside journal sentinel"))&&Files.isSymbolicLink(temp),"followed or removed foreign temp symlink");
            Files.delete(temp);
            deny(()->jWave(journal,scope,grouped,read,store,JPACK,writer.getPrivate(),
                ()->Files.notExists(temp,LinkOption.NOFOLLOW_LINKS)));
            noClear(temp);
            must(Arrays.equals(pristine,Files.readAllBytes(journal)),"pre-rename loss changed prior slot");
            must(store.operations.size()==start&&quota.accounted()==already,"wrong parent/key, changed source or private storage touched remote");
            // Accept the exact packet, then drop the response. No subsequent stage can reread source or change the address.
            store.loseBodyReply="pack";
            deny(()->jWave(journal,scope,grouped,read,store,JPACK,writer.getPrivate(),()->true));
            int puts=store.puts;long billed=quota.accounted();
            noClear(journal);must(billed==already+pro.veor.notes.BucketCost.objectBillableBytes(JPACK),"lost packet under- or over-reserved");
            deny(()->BundleBodyOutboxV3.receipt(journal,scope,grouped,jSlot("fixed-job"),store,RECOVERY,JKEY,()->true));
            exact(BundleOpaqueTableV3.openFixture(trust,A,grouped,old,store.identity,store,RECOVERY,()->true)
                .lookup(ID,RECOVERY,()->true).orElseThrow(AssertionError::new),small);
            must(Arrays.equals(v1Pin,oldWitness(root,store,trust,old,v1)),"lost body changed existing trusted views");
            String accepted=store.objects.keySet().stream().filter(key->key.startsWith(SEGMENTED+"pack/")).findFirst().orElseThrow(AssertionError::new);
            byte[] physicalPacket=store.objects.remove(accepted);
            int beforeAbsence=store.operations.size();
            deny(()->jWave(journal,scope,grouped,noSource,store,JPACK,null,()->true));
            deny(()->jWave(journal,scope,grouped,noSource,store,JPACK,owner.getPrivate(),()->true));
            must(store.operations.subList(beforeAbsence,store.operations.size()).equals(Arrays.asList("GET "+accepted,"GET "+accepted))&&
                store.puts==puts&&quota.accounted()==billed,"null or wrong signer created/reserved a pending absent body");
            store.objects.put(accepted,physicalPacket);
            byte[] pendingBefore=Files.readAllBytes(journal);
            try(CloudLedger noReservation=new CloudLedger(root.resolve("isolated-unreserved-budget").toFile(),
                    pro.veor.notes.BucketCost.objectBillableBytes(JPACK)-1,true)){
                deny(()->BundleBodyOutboxV3.step(journal,scope,grouped,jSlot("fixed-job"),noSource,store,noReservation,1,JPACK,
                    RECOVERY,JKEY,null,()->true));
                must(noReservation.accounted()==0&&store.puts==puts&&Arrays.equals(pendingBefore,Files.readAllBytes(journal)),
                    "existing but unreserved exact body bypassed exhausted cap");
            }
            Files.createSymbolicLink(temp,sentinel);
            int beforeBadSidecar=store.operations.size();
            deny(()->jWave(journal,scope,grouped,noSource,store,JPACK,null,()->true));
            must(store.operations.size()==beforeBadSidecar,"invalid pending temp reached exact backend");
            Files.delete(temp);
            AtomicBoolean usable=new AtomicBoolean(true);
            store.forbidRemotePut=true;store.afterPositiveGet=()->usable.set(false);
            byte[] pending=Files.readAllBytes(journal);
            deny(()->jWave(journal,scope,grouped,noSource,store,JPACK,null,usable::get));
            must(Arrays.equals(Files.readAllBytes(journal),pending)&&store.puts==puts&&quota.accounted()==billed,
                "revoked positive GET moved the durable ACK or billed/PUT again");
            must(jWave(journal,scope,grouped,noSource,store,JPACK,null,()->true).bytes==JPACK&&store.puts==puts&&quota.accounted()==billed,
                "exact pending already-accepted body was regenerated, recharged or lost");
            store.forbidRemotePut=false;
            must(jWave(journal,scope,grouped,read,store,JPACK,writer.getPrivate(),()->true).items==1,"second wave did not advance");
            must(jWave(journal,scope,grouped,read,store,JPACK,writer.getPrivate(),()->true).items==1,"tail wave did not advance");
            store.loseBodyReply="member";
            deny(()->jWave(journal,scope,grouped,noSource,store,JPACK,writer.getPrivate(),()->true));
            int descriptorPuts=store.puts;long descriptorBill=quota.accounted();
            store.forbidRemotePut=true;
            must(jWave(journal,scope,grouped,noSource,store,JPACK,null,()->true).complete&&store.puts==descriptorPuts&&quota.accounted()==descriptorBill,
                "descriptor reply loss regenerated its signed bytes or charge");
            BundleSegmentedV3.Produced produced=BundleBodyOutboxV3.receipt(journal,scope,grouped,jSlot("fixed-job"),store,RECOVERY,JKEY,()->true);
            store.forbidRemotePut=false;
            BundleSegmentedV3.Snapshot snapshot=BundleSegmentedV3.indexFixture(scope,Collections.singletonList(produced),store,RECOVERY,
                writer.getPrivate(),()->true);
            Path marker=root.resolve("exact-previous-publication");
            BundleSegmentedPinV3.Pin genesis=new BundleSegmentedPinV3.Pin(0,"");
            BundleSegmentedPinV3.prepare(marker,scope,genesis,true,snapshot,store,writer.getPrivate(),RECOVERY,JKEY,()->true);
            BundleSegmentedPinV3.Pin pin=BundleSegmentedPinV3.finish(marker,scope,genesis,store,RECOVERY,JKEY,()->true);
            BundleSegmentedV3.Member selected=BundleSegmentedPinV3.open(scope,pin,store,RECOVERY,()->true)
                .lookup(ID,RECOVERY,()->true).orElseThrow(AssertionError::new);
            try(BundleSegmentedV3.Session open=selected.open(RECOVERY,()->true)){
                MessageDigest measured=sha();
                for(int at=0;at<whole.length;at+=BundleSegmentedV3.PAGE)measured.update(open.read(at,Math.min(whole.length-at,BundleSegmentedV3.PAGE)));
                must(Arrays.equals(hash(whole),measured.digest())&&selected.metadata.name.equals(jMetadata().name),"changed whole bytes or frozen metadata");
            }
            exact(BundleOpaqueTableV3.openFixture(trust,A,grouped,old,store.identity,store,RECOVERY,()->true)
                .lookup(ID,RECOVERY,()->true).orElseThrow(AssertionError::new),small);
            must(Arrays.equals(v1Pin,oldWitness(root,store,trust,old,v1)),"same-ID V1 copy or head changed");
            long physical=store.objects.values().stream().mapToLong(body->pro.veor.notes.BucketCost.objectBillableBytes(body.length)).sum();
            must(quota.accounted()==physical&&store.operations.stream().filter(x->x.startsWith("PUT "+SEGMENTED+"pack/")).count()==3,
                "one physical object did not equal one shared reservation");
            System.out.printf("Stage J %d exact payload bytes, one slot at a time; accepted-lost PACK and descriptor used 0 repeat PUT, grouped H and V1 separately intact%n",whole.length);
        }
    }

    private static void outboxProcess(Path root,boolean first)throws Exception{
        if(first)Files.createDirectory(root);
        KeyPair signing=null;
        Path rosterFile=root.resolve("signed-roster"),ownerFile=root.resolve("owner-pub");
        if(first){
            KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(256);
            signing=gen.generateKeyPair();KeyPair owner=gen.generateKeyPair();
            Files.write(ownerFile,owner.getPublic().getEncoded());
            Files.write(rosterFile,CloudRoster.sign(V,EPOCH,BUDGET,Collections.singletonList(new CloudRoster.Member(A,"Process writer",
                signing.getPublic(),BUDGET)),owner.getPrivate()));
        }
        KeyFactory ec=KeyFactory.getInstance("EC");
        PublicKey owner=ec.generatePublic(new java.security.spec.X509EncodedKeySpec(Files.readAllBytes(ownerFile)));
        CloudRoster.Verified trust=CloudRoster.verify(V,EPOCH,owner,Files.readAllBytes(rosterFile));
        Storage store=new Storage();store.segmentedAllowed=true;
        Path journal=root.resolve("body-state"),remote=root.resolve("simulated-accepted-body");
        BundleSegmentedV3.Scope scope=new BundleSegmentedV3.Scope(trust,A,hex(hash(text("J restart cohort"))),"",store.identity,store.fixtureIdentity());
        long packetShare=pro.veor.notes.BucketCost.objectBillableBytes(JPACK);
        try(CloudLedger ledger=new CloudLedger(root.resolve("same-budget").toFile(),packetShare,first)){
            store.quota=ledger;
            if(first){
                PrivateKey writer=signing.getPrivate();
                byte[] source=bodyFixture(5*BundleSegmentedV3.BLOCK);
                BundleBodyOutboxV3.prepare(journal,scope,null,jSlot("fixed-job"),jMetadata(),source.length,hash(source),jSource(source),store,RECOVERY,JKEY,writer,()->true);
                store.acceptedOnDisk=remote;
                jWave(journal,scope,null,jSource(source),store,JPACK,writer,()->true);
                throw new AssertionError("fake durable acceptance did not halt the writer");
            }
            try(DataInputStream from=new DataInputStream(Files.newInputStream(remote))){
                String key=from.readUTF();int n=from.readInt();must(n==JPACK,"remote body bound after process loss");
                byte[] encrypted=new byte[n];from.readFully(encrypted);
                must(from.read()==-1&&key.startsWith(SEGMENTED+"pack/"),"remote simulator did not persist exact packet");
                store.store(key,encrypted);
            }
            noClear(journal);store.forbidRemotePut=true;
            BundleBodyOutboxV3.Wave wave=jWave(journal,scope,null,(at,n)->{throw new AssertionError("cold process used the source");},
                store,JPACK,null,()->true);
            must(wave.items==1&&wave.bytes==JPACK&&!wave.complete&&store.operations.size()==1&&store.puts==0&&ledger.accounted()==packetShare,
                "second JVM at exact quota did not ACK the existing body with one positive GET");
            System.out.println("PASS Stage J second JVM: one positive GET, no source/signature/PUT, exact quota unchanged after accepted-body halt(83)");
        }
    }

    /** Called by the no-INTERNET full Android fixture only. Source function
     * is the exact Android V1 writer adapter, not an array-backed substitute. */
    public static final class NativeOriginal {
        final BundleOpaqueTableV3.Metadata metadata;
        final long size;
        final byte[] expected;
        final PackedFiles.Source source;
        public NativeOriginal(String id,String name,String mime,String path,long size,long date,byte[] expected,PackedFiles.Source source)
                throws IOException{
            must(id.matches("[0-9a-f]{64}_[0-9a-f]{24}")&&size>=0&&expected.length==32&&source!=null,"synthetic actual Android row");
            this.metadata=new BundleOpaqueTableV3.Metadata(id,name,mime,path,date);
            this.size=size;this.expected=expected.clone();this.source=source;
        }
    }

    public static void androidIntake(Path root,List<NativeOriginal> census,BooleanSupplier live)throws Exception{
        Files.createDirectory(root);
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(256);
        KeyPair writer=gen.generateKeyPair(),owner=gen.generateKeyPair();
        CloudRoster.Verified trust=jTrust(writer,owner);
        Storage store=new Storage();store.segmentedAllowed=true;
        byte[] previous=bodyFixture(371);
        String fence=hex(hash(BundleWriteV2.wire(out->{
            List<NativeOriginal> marked=new ArrayList<>(census);marked.sort(Comparator.comparing(row->row.metadata.id));
            for(NativeOriginal row:marked){row.metadata.write(out);out.writeLong(row.size);out.write(row.expected);}
        })));
        try(CloudLedger ledger=new CloudLedger(root.resolve("one-fixture-cap").toFile(),BUDGET,true)){
            store.quota=ledger;
            String v1=seedOld(root,store,trust,writer,previous);
            byte[] baseline=oldWitness(root,store,trust,v1,previous);
            List<BundleOpaqueTableV3.Input> group=new ArrayList<>();
            Map<String,NativeOriginal> groupedInput=new TreeMap<>(),segmentedInput=new TreeMap<>();
            for(NativeOriginal row:census){
                must(live.getAsBoolean(),"approved Android census changed");
                // Disjoint mode: only non-empty short files go in a grouped
                // H packet. Empty files have a signed I descriptor and no Range.
                if(row.size>0&&row.size<=BundleOpaqueTableV3.FRAME){
                    byte[] clear=row.source.read(0,(int)row.size);
                    try{
                        must(MessageDigest.isEqual(row.expected,hash(clear)),"actual short Android source changed");
                        group.add(new BundleOpaqueTableV3.Input(row.metadata,clear));
                        must(groupedInput.put(row.metadata.id,row)==null,"duplicate grouped census identity");
                    }finally{Arrays.fill(clear,(byte)0);}
                }else must(segmentedInput.put(row.metadata.id,row)==null,"duplicate segmented census identity");
            }
            must(group.size()==2&&segmentedInput.size()==2,"wrong measured mode split");
            BundleOpaqueTableV3.AcceptedTable packet=BundleOpaqueTableV3.putFixture(trust,A,fence,group,store,writer.getPrivate(),RECOVERY,live);
            BundleOpaqueDirectoryV3.Pin shortPin=BundleOpaqueTableV3.publishFixture(trust,A,fence,v1,Collections.singletonList(packet),
                store,writer.getPrivate(),RECOVERY,live);
            BundleOpaqueTableV3.ActiveView groups=BundleOpaqueTableV3.openFixture(trust,A,shortPin,v1,store.identity,store,RECOVERY,live);
            int beforeLong=store.operations.size();
            for(NativeOriginal expected:groupedInput.values()){
                BundleOpaqueTableV3.Member row=groups.lookup(expected.metadata.id,RECOVERY,live).orElseThrow(AssertionError::new);
                try(BundleOpaqueTableV3.Session data=row.open(RECOVERY,live)){
                    must(MessageDigest.isEqual(hash(data.read(0,(int)expected.size)),expected.expected),"grouped Android whole hash differs");
                }
            }
            must(store.ranges==2&&store.operations.size()>beforeLong&&
                store.operations.stream().filter(event->event.startsWith("PUT "+PREFIX+"pack/")).count()==1,
                "two short files were not in one verified packet, before large write");
            BundleSegmentedV3.Scope scope=new BundleSegmentedV3.Scope(trust,A,fence,v1,store.identity,store.fixtureIdentity());
            List<BundleSegmentedV3.Produced> pending=new ArrayList<>();
            for(NativeOriginal row:segmentedInput.values()){
                BundleBodyOutboxV3.Slot slot=new BundleBodyOutboxV3.Slot(hex(hash(text(fence+row.metadata.id))),row.metadata.id);
                Path state=root.resolve("outbox-"+slot.job);
                BundleSegmentedV3.Source raw=row.size==0?(at,n)->{throw new AssertionError("zero file requested Android ranges");}:row.source::read;
                BundleBodyOutboxV3.prepare(state,scope,shortPin,slot,row.metadata,row.size,row.expected,raw,store,RECOVERY,JKEY,writer.getPrivate(),live);
                BundleBodyOutboxV3.Wave wave;
                int count=0;
                do{
                    must(++count<=5,"finite synthetic file did not complete");
                    wave=BundleBodyOutboxV3.step(state,scope,shortPin,slot,raw,store,ledger,1,JPACK,RECOVERY,JKEY,writer.getPrivate(),live);
                }while(!wave.complete);
                pending.add(BundleBodyOutboxV3.receipt(state,scope,shortPin,slot,store,RECOVERY,JKEY,live));
            }
            BundleSegmentedV3.Snapshot snapshot=BundleSegmentedV3.indexFixture(scope,pending,store,RECOVERY,writer.getPrivate(),live);
            Path marker=root.resolve("segmented-active");
            BundleSegmentedPinV3.Pin genesis=new BundleSegmentedPinV3.Pin(0,"");
            BundleSegmentedPinV3.prepare(marker,scope,genesis,true,snapshot,store,writer.getPrivate(),RECOVERY,JKEY,live);
            BundleSegmentedPinV3.Pin longPin=BundleSegmentedPinV3.finish(marker,scope,genesis,store,RECOVERY,JKEY,live);
            BundleSegmentedV3.View longer=BundleSegmentedPinV3.open(scope,longPin,store,RECOVERY,live);
            for(NativeOriginal expected:segmentedInput.values()){
                BundleSegmentedV3.Member exact=longer.lookup(expected.metadata.id,RECOVERY,live).orElseThrow(AssertionError::new);
                must(exact.size==expected.size&&exact.metadata.name.equals(expected.metadata.name)&&
                    Arrays.equals(exact.expectedHash(),expected.expected),"segmented signed Android metadata differs");
                int inbound=store.ranges;
                try(BundleSegmentedV3.Session data=exact.open(RECOVERY,live)){
                    MessageDigest full=sha();
                    for(long offset=0;offset<expected.size;offset+=BundleSegmentedV3.PAGE)
                        full.update(data.read(offset,(int)Math.min(BundleSegmentedV3.PAGE,expected.size-offset)));
                    must(Arrays.equals(full.digest(),expected.expected),"segmented Android whole hash differs");
                    if(expected.size==0)must(data.read(0,0).length==0&&inbound==store.ranges,"signed empty body used Range");
                }
                must(!groups.lookup(expected.metadata.id,RECOVERY,live).isPresent(),"segmented member crossed into H mode");
            }
            for(String id:groupedInput.keySet())must(!longer.lookup(id,RECOVERY,live).isPresent(),"grouped mode fell through into I");
            int ranges=store.ranges;
            deny(()->BundleSegmentedPinV3.open(scope,new BundleSegmentedPinV3.Pin(1,shortPin.root),store,RECOVERY,live));
            deny(()->BundleOpaqueTableV3.openFixture(trust,A,snapshot.index,v1,store.identity,store,RECOVERY,live));
            must(store.ranges==ranges&&Arrays.equals(baseline,oldWitness(root,store,trust,v1,previous)),
                "wrong signed mode fetched payload or changed the old V1 archive");
            must(store.operations.stream().filter(event->event.startsWith("PUT "+SEGMENTED+"pack/")).count()==3,
                "empty written as a payload or large file did not use three immutable packs");
            BundleOpaqueTableV3.ActiveView oldGroups=BundleOpaqueTableV3.openFixture(trust,A,shortPin,v1,store.identity,store,RECOVERY,live);
            for(NativeOriginal expected:groupedInput.values()){
                BundleOpaqueTableV3.Member row=oldGroups.lookup(expected.metadata.id,RECOVERY,live).orElseThrow(AssertionError::new);
                try(BundleOpaqueTableV3.Session data=row.open(RECOVERY,live)){
                    must(MessageDigest.isEqual(hash(data.read(0,(int)expected.size)),expected.expected),"old cold H pin changed after I ACK");
                }
            }
        }
    }

    private static void intakeProtocolOnly(Path root)throws Exception{
        List<NativeOriginal> inputs=new ArrayList<>();
        int[] sizes={159,11497,9*128*1024+37,0};
        for(int i=0;i<sizes.length;i++){
            byte[] expected=new byte[sizes[i]];new Random(i).nextBytes(expected);
            String base=hex(hash(text("independent test-only Android-shaped intake "+i)));
            inputs.add(new NativeOriginal(base+"_"+base.substring(0,24),"Intake-"+i,"application/octet-stream","Sample",
                expected.length,101,hash(expected),new PackedFiles.Source(){
                    public InputStream open(){throw new AssertionError("Unexpected direct source stream");}
                    public byte[] read(long at,int count){return Arrays.copyOfRange(expected,(int)at,(int)at+count);}
                }));
        }
        androidIntake(root,inputs,()->true);
        System.out.println("PASS Stage K protocol oracle only: H early, segmented/empty, separate cold H and V1 pins; Android scanner not exercised");
    }

    public static void main(String[] args)throws Exception{
        if(args[1].equals("--segmented"))segmented(Paths.get(args[0]));
        else if(args[1].equals("--outbox"))outbox(Paths.get(args[0]));
        else if(args[1].equals("--intake-protocol"))intakeProtocolOnly(Paths.get(args[0]));
        else if(args[1].startsWith("--outbox-process-"))outboxProcess(Paths.get(args[0]),args[1].endsWith("-prepare"));
        else verify(Paths.get(args[0]),Files.readAllBytes(Paths.get(args[1])),null);
    }
}
