package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Synthetic end-to-end directory → table → exact payload + old V1 witness. */
public final class BundleOpaqueArchiveV3Test {
    private static final String V="00112233445566778899aabbccddeeff", A="00000000000000000000000000000001";
    private static final long EPOCH=4, BUDGET=64L*1024*1024;
    private static final String BASE=V+"/"+A+"/e"+EPOCH+"/", PREFIX="proto-v3-opaque/"+BASE, OLD="space-v1/"+V+"/";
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

    private static final class Storage implements BundleOpaqueTableV3.FixtureStore,PackedFiles.Store,CloudIndex.Store {
        final Map<String,byte[]> objects=new TreeMap<>();
        final List<String> operations=new ArrayList<>();
        final BundleOpaqueTableV3.Backend identity=BundleOpaqueTableV3.Backend.fixture();
        final BundleOpaqueTableV3.Backend stranger=BundleOpaqueTableV3.Backend.fixture();
        BundleOpaqueTableV3.Backend current=identity;
        BundleOpaqueTableV3.Target lastTarget;
        BundleOpaqueTableV3.RangeLease lastLease;
        int openedRanges,closedRanges;
        boolean wrongBackend,wrongTarget,borrowPrevious;
        CloudLedger quota;
        Fault fault=Fault.OFF;
        int ranges,legacyReads,wholePacks;
        long wireBytes,rangeBytes;
        Runnable afterRange;
        public byte[] get(String exact,int max)throws IOException{
            must(exact.startsWith(OLD)||exact.startsWith(PREFIX),"request escaped fixture namespaces");
            byte[] present=objects.get(exact);operations.add("GET "+exact);
            if(exact.startsWith(OLD))legacyReads++;
            if(present==null)return null;
            if(present.length>max)throw new IOException("Fixture GET too large");
            if(exact.startsWith(PREFIX+"pack/"))wholePacks++;
            wireBytes+=present.length;return present.clone();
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
            must(key.startsWith(PREFIX)&&quota!=null,"V3 writes only under isolated fixture cap");
            String alias=OLD+"blob/"+hex(hash(text("isolated-stage-h/"+key)));
            quota.reserve(alias,encrypted.length);store(key,encrypted);
        }
        private void store(String address,byte[] encrypted){
            must(address.endsWith(hex(hash(encrypted)))&&objects.putIfAbsent(address,encrypted.clone())==null,
                "immutable fixture ciphertext mismatch or duplicate");
        }
        public BundleOpaqueTableV3.Backend backend(){return current;}
        public BundleOpaqueTableV3.RangeLease openRange(BundleOpaqueTableV3.Target wanted,BooleanSupplier live)throws IOException{
            if(!live.getAsBoolean()||wanted.backend!=identity)throw new IOException("Fixture Range lease denied");
            if(borrowPrevious)return lastLease;
            BundleOpaqueTableV3.Target bound=wrongTarget?lastTarget:wanted;
            BundleOpaqueTableV3.Backend actual=wrongBackend?stranger:identity;
            lastTarget=wanted;openedRanges++;
            AtomicBoolean closed=new AtomicBoolean();
            lastLease=new BundleOpaqueTableV3.RangeLease(actual,bound){
                public byte[] readExact()throws IOException{
                    if(closed.get()||!live.getAsBoolean())throw new IOException("Owned Range connection closed");
                    byte[] data=serveRange(bound.packet,bound.offset,bound.length,bound.total);
                    if(closed.get()||!live.getAsBoolean())throw new IOException("Owned Range response revoked");
                    return data;
                }
                public void close(){if(closed.compareAndSet(false,true))closedRanges++;}
            };
            return lastLease;
        }
        public byte[] range(String key,long at,int count,long total)throws IOException{return serveRange(key,at,count,total);}
        private byte[] serveRange(String key,long at,int count,long total)throws IOException{
            boolean v3=key.startsWith(PREFIX+"pack/");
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
    public static void main(String[] args)throws Exception{
        verify(Paths.get(args[0]),Files.readAllBytes(Paths.get(args[1])),null);
    }
}
