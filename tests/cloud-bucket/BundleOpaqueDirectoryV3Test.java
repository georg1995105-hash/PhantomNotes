package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Metadata-only synthetic compatibility proof. No app, V2 conversion, or real provider. */
public final class BundleOpaqueDirectoryV3Test {
    private static final String V="00112233445566778899aabbccddeeff", A="00000000000000000000000000000001",
        R="00000000000000000000000000000002", ARCHIVE=hex(hash(text("independent archive commitment for opaque index fixture")));
    private static final long EPOCH=4;
    private static final String PREFIX="proto-v3-opaque/"+V+"/"+A+"/e"+EPOCH+"/";
    private static final byte[] RECOVERY=hash(text("inert V3 fixture key"));
    private static final int CAP=BundleOpaqueDirectoryV3.WIRE_LIMIT;
    private static final Random ORACLE=new Random(710);
    private interface Checked {void run()throws Exception;}
    private static void must(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    private static void reject(Checked action)throws Exception{
        try{action.run();throw new AssertionError("Unexpected opaque lookup success");}catch(IOException expected){}
    }
    private static final class Storage implements BundleOpaqueDirectoryV3.FixtureStore {
        final Map<String,byte[]> objects=new HashMap<>();
        int gets,puts,maxWire;
        public byte[] get(String exactAddress,int max)throws IOException{
            must(exactAddress.startsWith(PREFIX)&&max<=CAP,"out of fixture scope");
            gets++;byte[] encoded=objects.get(exactAddress);
            return encoded==null?null:encoded.clone();
        }
        public void putIfAbsent(String exactAddress,byte[] encrypted)throws IOException{
            must(exactAddress.startsWith(PREFIX)&&encrypted.length<=CAP&&exactAddress.endsWith(hex(hash(encrypted))),
                "writer exceeded exact encoded budget or left scope");
            must(objects.putIfAbsent(exactAddress,encrypted.clone())==null,"unexpected duplicate in immutable fixture store");
            maxWire=Math.max(maxWire,encrypted.length);puts++;
        }
    }
    private static final class Cold implements BundleOpaqueDirectoryV3.Reader {
        final Map<String,byte[]> objects;
        final List<String> addresses=new ArrayList<>();
        long bytes;
        boolean oversized,corrupt;
        Runnable after;
        Cold(Storage source){objects=Collections.unmodifiableMap(source.objects);}
        public byte[] get(String key,int max){
            must(max==CAP&&key.startsWith(PREFIX),"reader requested unauthorized address or cap");
            addresses.add(key);
            byte[] picked=objects.get(key);
            if(picked!=null){
                picked=picked.clone();
                if(oversized)picked=Arrays.copyOf(picked,CAP+1);
                if(corrupt)picked[picked.length-1]^=1;
                bytes+=picked.length;
            }
            if(after!=null){Runnable hook=after;after=null;hook.run();}
            return picked;
        }
    }
    private static final class Fixture {
        final CloudRoster.Verified roster;
        final KeyPair signer;
        Fixture()throws Exception{
            KeyPairGenerator keys=KeyPairGenerator.getInstance("EC");keys.initialize(256);
            KeyPair owner=keys.generateKeyPair(),viewer=keys.generateKeyPair();signer=keys.generateKeyPair();
            long share=64*1024L;
            byte[] wire=CloudRoster.sign(V,EPOCH,share,Arrays.asList(new CloudRoster.Member(A,"Opaque test writer",signer.getPublic(),share),
                new CloudRoster.Member(R,"Opaque test reader",viewer.getPublic(),0)),owner.getPrivate());
            roster=CloudRoster.verify(V,EPOCH,owner.getPublic(),wire);
        }
        BundleOpaqueDirectoryV3.Pin publish(Storage store,Collection<BundleOpaqueDirectoryV3.Locator> source)throws Exception{
            return BundleOpaqueDirectoryV3.publishFixture(roster,A,ARCHIVE,source,store,signer.getPrivate(),RECOVERY,()->true);
        }
        BundleOpaqueDirectoryV3.View open(BundleOpaqueDirectoryV3.Pin pin,Cold remote)throws IOException{
            return BundleOpaqueDirectoryV3.openFixture(roster,A,pin,remote,RECOVERY,()->true);
        }
        String context(){return "notes/local-prototype/v3/opaque-directory/"+V+"/"+A+"/e"+EPOCH+"/"+roster.fingerprint+"/"+ARCHIVE+"/";}
    }
    private static final class Witness {
        final String id;
        final int slot;
        final byte[] table,content;
        Witness(String id,int ordinal,byte[] clear)throws IOException{
            this.id=id;this.slot=ordinal;this.content=clear;
            table=BundleWriteV2.wire(out->{out.writeUTF(id);out.writeByte(slot);out.writeInt(clear.length);out.write(hash(clear));});
        }
        BundleOpaqueDirectoryV3.Locator receipt()throws IOException{
            return new BundleOpaqueDirectoryV3.Locator(id,hex(hash(table)),slot,content.length,hash(content));
        }
        void verify(BundleOpaqueDirectoryV3.Locator located)throws Exception{
            // Independent fixture-side member receipt. Neither V1 nor V2 frame
            // formats/processes are reinterpreted; this witness is test-only.
            must(located.table.equals(hex(hash(table))),"located wrong opaque receipt address");
            try(DataInputStream signedProof=new DataInputStream(new ByteArrayInputStream(table))){
                must(signedProof.readUTF().equals(located.id)&&signedProof.readUnsignedByte()==located.ordinal&&
                    signedProof.readInt()==located.size&&located.size==content.length,"located wrong ID, source index, or size");
                byte[] expected=new byte[32];signedProof.readFully(expected);
                must(signedProof.read()==-1&&MessageDigest.isEqual(expected,located.expectedHash())&&
                    MessageDigest.isEqual(hash(content),expected),"clear witness or locator hash differs");
            }
        }
    }
    private static Witness witness(int i)throws IOException{
        // Pairs deliberately share the exact same 64-byte prefix and differ
        // only by the opaque suffix. Both must stay distinct and selectable.
        String base=hex(hash(text("physical row "+(i/2))));
        String id=(i&1)==0?base:base+"_"+hex(hash(text("storage incarnation "+i))).substring(0,24);
        byte[] content=new byte[37+i%101];new Random(i*771L+23).nextBytes(content);
        return new Witness(id,i%24,content);
    }
    private static void compatibility(Fixture keys,Storage saved,BundleOpaqueDirectoryV3.Pin pin,Map<String,Witness> expected)throws Exception{
        List<String> ids=new ArrayList<>(expected.keySet());Collections.sort(ids);
        List<String> checks=new ArrayList<>(Arrays.asList(ids.get(0),ids.get(ids.size()/2),ids.get(ids.size()-1),
            witness(0).id,witness(1).id));
        for(int i=0;i<80;i++)checks.add(ids.get(ORACLE.nextInt(ids.size())));
        int worst=0;long read=0;
        for(String id:checks){
            Cold cold=new Cold(saved);
            BundleOpaqueDirectoryV3.View index=keys.open(pin,cold);
            BundleOpaqueDirectoryV3.Locator row=index.lookup(id,RECOVERY,()->true).orElseThrow(AssertionError::new);
            expected.get(id).verify(row);
            must(cold.addresses.size()==pin.level+1&&cold.bytes<=((long)pin.level+1)*CAP,
                "cold lookup scanned unrelated nodes/bytes");
            worst=Math.max(worst,cold.addresses.size());read=Math.max(read,cold.bytes);
        }
        Cold sweep=new Cold(saved);BundleOpaqueDirectoryV3.View view=keys.open(pin,sweep);
        for(String id:ids)expected.get(id).verify(view.lookup(id,RECOVERY,()->true).orElseThrow(AssertionError::new));
        must(sweep.addresses.size()==1+pin.level*ids.size(),"full mixed sweep exceeded one bounded path per member");
        must(!view.lookup(repeat('0',64),RECOVERY,()->true).isPresent(),"unknown valid-looking ID matched");
        System.out.printf("Stage G mixed %d: both real ID byte shapes, %d independent cold witnesses, %d bounded metadata GETs max, %d bytes max, largest object %d B%n",
            ids.size(),checks.size(),worst,read,saved.maxWire);
    }
    private static String repeat(char c,int n){char[] b=new char[n];Arrays.fill(b,c);return new String(b);}
    private static final class TestFence {
        final String first,last;
        final int rows;
        final byte[] digest;
        TestFence(String first,String last,int rows,byte[] digest){this.first=first;this.last=last;this.rows=rows;this.digest=digest;}
    }
    private static byte[] oracle(boolean seal,Fixture keys,int level,byte[] wire)throws Exception{
        Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(RECOVERY,"HmacSHA256"));
        byte[] key=mac.doFinal(text(keys.context()+"cipher/"+level)),iv=new byte[12],data;
        if(seal){new SecureRandom().nextBytes(iv);data=wire;}else{System.arraycopy(wire,0,iv,0,12);data=Arrays.copyOfRange(wire,12,wire.length);}
        try{
            Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(seal?Cipher.ENCRYPT_MODE:Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));
            aes.updateAAD(text(keys.context()+"metadata/"+level));
            byte[] transformed=aes.doFinal(data);
            return seal?BundleWriteV2.wire(out->{out.write(iv);out.write(transformed);}):transformed;
        }finally{Arrays.fill(key,(byte)0);}
    }
    private static BundleOpaqueDirectoryV3.Pin authoredFault(Storage store,Fixture keys,BundleOpaqueDirectoryV3.Pin base,
                                                            String first,String last,List<TestFence> children,boolean signed)throws Exception{
        byte[] content=BundleWriteV2.wire(out->{
            out.writeUTF(keys.context());out.writeByte(base.level);out.writeUTF(first);out.writeUTF(last);
            out.writeInt(base.rows);out.writeShort(children.size());
            for(TestFence child:children){
                out.writeUTF(child.first);out.writeUTF(child.last);out.writeInt(child.rows);out.write(child.digest);
            }
        });
        byte[] wire=oracle(true,keys,base.level,signed?BundleWriteV2.signFixture(content,keys.signer.getPrivate()):content);
        String digest=hex(hash(wire));store.objects.put(PREFIX+"fence/"+digest,wire);
        return new BundleOpaqueDirectoryV3.Pin(ARCHIVE,digest,base.level,base.rows);
    }
    private static void hostile(Fixture keys,Storage stored,BundleOpaqueDirectoryV3.Pin pin,List<BundleOpaqueDirectoryV3.Locator> rows)throws Exception{
        Witness fixed=witness(0);
        for(String bad:Arrays.asList(fixed.id.toUpperCase(Locale.ROOT),fixed.id+"_",fixed.id+"_123",fixed.id.substring(1),
            fixed.id.substring(0,63)+"/",fixed.id.substring(0,63)+"\u0000",repeat('a',90),repeat('a',128),
            fixed.id.substring(0,63)+"é"," "+fixed.id,fixed.id+"_/"+repeat('a',23))){
            reject(()->new BundleOpaqueDirectoryV3.Locator(bad,repeat('a',64),0,1,new byte[32]));
        }
        Storage rejected=new Storage();
        reject(()->keys.publish(rejected,Arrays.asList(rows.get(0),rows.get(0))));
        reject(()->keys.publish(rejected,Collections.nCopies(BundleOpaqueDirectoryV3.ROW_CAP+1,rows.get(0))));
        must(rejected.puts==0&&rejected.gets==0,"invalid/over-cap catalogue touched storage");
        reject(()->BundleOpaqueDirectoryV3.openFixture(keys.roster,R,pin,new Cold(stored),RECOVERY,()->true));

        String root=PREFIX+"fence/"+pin.root;
        byte[] signed=oracle(false,keys,pin.level,stored.objects.get(root));
        byte[] raw=BundleReadV2.verify(signed,keys.signer.getPublic());
        List<TestFence> children=new ArrayList<>();
        String low,high;
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            must(in.readUTF().equals(keys.context())&&in.readUnsignedByte()==pin.level,"oracle read wrong root");
            low=in.readUTF();high=in.readUTF();must(in.readInt()==pin.rows,"oracle count");
            int count=in.readUnsignedShort();
            for(int i=0;i<count;i++){
                String first=in.readUTF(),last=in.readUTF();int n=in.readInt();byte[] digest=new byte[32];in.readFully(digest);
                children.add(new TestFence(first,last,n,digest));
            }
            must(in.read()==-1&&children.size()>1,"expected a sparse tier");
        }
        TestFence first=children.get(0),second=children.get(1);
        for(String fault:Arrays.asList("overlap","overflow","duplicate-digest")){
            List<TestFence> damaged=new ArrayList<>(children);
            if(fault.equals("overlap"))damaged.set(1,new TestFence(first.last,second.last,second.rows,second.digest));
            if(fault.equals("overflow"))damaged.set(0,new TestFence(first.first,first.last,Integer.MAX_VALUE,first.digest));
            if(fault.equals("duplicate-digest"))damaged.set(1,new TestFence(second.first,second.last,second.rows,first.digest));
            BundleOpaqueDirectoryV3.Pin changed=authoredFault(stored,keys,pin,low,high,damaged,true);
            Cold cold=new Cold(stored);reject(()->keys.open(changed,cold));must(cold.addresses.size()==1,"invalid sparse root accessed child");
        }
        BundleOpaqueDirectoryV3.Pin unsigned=authoredFault(stored,keys,pin,low,high,children,false);
        reject(()->keys.open(unsigned,new Cold(stored)));
        List<TestFence> lied=new ArrayList<>(children);String wrongFence=repeat('0',64);
        must(wrongFence.compareTo(first.first)<0,"unexpected test identity");
        lied.set(0,new TestFence(wrongFence,first.last,first.rows,first.digest));
        BundleOpaqueDirectoryV3.Pin mixed=authoredFault(stored,keys,pin,wrongFence,high,lied,true);
        Cold coldMixed=new Cold(stored);BundleOpaqueDirectoryV3.View index=keys.open(mixed,coldMixed);
        reject(()->index.lookup(first.first,RECOVERY,()->true));must(coldMixed.addresses.size()==2,"wrong fence advanced past a child");
        String alias=fixed.id.toUpperCase(Locale.ROOT);
        byte[] noncanonical=BundleWriteV2.wire(out->{
            out.writeUTF(keys.context());out.writeByte(0);out.writeUTF(alias);out.writeUTF(alias);
            out.writeInt(1);out.writeShort(1);out.writeUTF(alias);out.write(hash(fixed.table));
            out.writeByte(fixed.slot);out.writeInt(fixed.content.length);out.write(hash(fixed.content));
        });
        byte[] signedAlias=oracle(true,keys,0,BundleWriteV2.signFixture(noncanonical,keys.signer.getPrivate()));
        String aliasHash=hex(hash(signedAlias));stored.objects.put(PREFIX+"page/"+aliasHash,signedAlias);
        reject(()->keys.open(new BundleOpaqueDirectoryV3.Pin(ARCHIVE,aliasHash,0,1),new Cold(stored)));
        Cold oversized=new Cold(stored);oversized.oversized=true;reject(()->keys.open(pin,oversized));
        Cold corrupted=new Cold(stored);corrupted.corrupt=true;reject(()->keys.open(pin,corrupted));
        reject(()->keys.open(new BundleOpaqueDirectoryV3.Pin(repeat('a',64),pin.root,pin.level,pin.rows),new Cold(stored)));
        Cold canceled=new Cold(stored);AtomicBoolean active=new AtomicBoolean(true);
        BundleOpaqueDirectoryV3.View leased=BundleOpaqueDirectoryV3.openFixture(keys.roster,A,pin,canceled,RECOVERY,active::get);
        canceled.after=()->active.set(false);
        reject(()->leased.lookup(first.first,RECOVERY,()->true));
        reject(()->leased.lookup(first.first,RECOVERY,()->true));
        must(canceled.addresses.size()==2,"revoked index retried or returned stale payload");
    }
    private static int maxRowsOfWidth(Fixture keys,boolean longIds)throws Exception{
        Storage store=new Storage();List<BundleOpaqueDirectoryV3.Locator> rows=new ArrayList<>();
        for(int i=0;i<200;i++)rows.add(witness(2*i+(longIds?1:0)).receipt());
        keys.publish(store,rows);
        int largest=0;
        for(Map.Entry<String,byte[]> page:store.objects.entrySet())if(page.getKey().startsWith(PREFIX+"page/")){
            byte[] raw=BundleReadV2.verify(oracle(false,keys,0,page.getValue()),keys.signer.getPublic());
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
                must(in.readUTF().equals(keys.context())&&in.readUnsignedByte()==0,"budget oracle read wrong leaf");
                in.readUTF();in.readUTF();int count=in.readInt();
                must(count==in.readUnsignedShort()&&page.getValue().length<=CAP,"encoded budget overrun");
                largest=Math.max(largest,count);
            }
        }
        return largest;
    }
    public static void main(String[] args)throws Exception{
        Fixture keys=new Fixture();
        int shortRows=maxRowsOfWidth(keys,false),longRows=maxRowsOfWidth(keys,true);
        must(shortRows>longRows&&longRows>0,"page sizing looked like fixed row limits");
        System.out.printf("Stage G byte-based leaf capacity: %d rows at 64 bytes, %d rows at 89 bytes (same 8 KiB bound)%n",shortRows,longRows);
        Map<String,Witness> small=new HashMap<>();List<BundleOpaqueDirectoryV3.Locator> rows=new ArrayList<>();
        for(int i=0;i<1537;i++){
            Witness exact=witness(i);must(small.put(exact.id,exact)==null,"unexpected witness collision");rows.add(exact.receipt());
        }
        Collections.shuffle(rows,new Random(28));Storage first=new Storage();
        BundleOpaqueDirectoryV3.Pin smallPin=keys.publish(first,rows);
        must(smallPin.rows==1537&&smallPin.level>=1&&first.maxWire<=CAP,"mixed page budget and sparse index");
        compatibility(keys,first,smallPin,small);hostile(keys,first,smallPin,rows);

        Storage limit=new Storage();List<BundleOpaqueDirectoryV3.Locator> maximum=new ArrayList<>();
        for(int i=0;i<BundleOpaqueDirectoryV3.ROW_CAP;i++){
            // Worst supported 89-byte shape for every row, payload-free scale test.
            String id=hex(hash(text("50k-scale "+i)))+"_"+hex(hash(text("opaque version "+i))).substring(0,24);
            String locator=hex(hash(text("frame table "+i)));
            maximum.add(new BundleOpaqueDirectoryV3.Locator(id,locator,i%24,1024+i%100,hash(text("payload commitment "+i))));
        }
        BundleOpaqueDirectoryV3.Pin large=keys.publish(limit,maximum);
        must(large.rows==50_000&&large.level>=2&&large.level<=BundleOpaqueDirectoryV3.MAX_LEVEL&&limit.maxWire<=CAP,
            "50k longest IDs exceeded bounded depth/byte budget");
        int worst=0;
        for(int i:new int[]{0,250,1024,32768,49999}){
            BundleOpaqueDirectoryV3.Locator expected=maximum.get(i);Cold cold=new Cold(limit);
            BundleOpaqueDirectoryV3.Locator found=keys.open(large,cold).lookup(expected.id,RECOVERY,()->true).orElseThrow(AssertionError::new);
            must(found.id.equals(expected.id)&&found.table.equals(expected.table)&&found.size==expected.size&&found.ordinal==expected.ordinal&&
                MessageDigest.isEqual(found.expectedHash(),expected.expectedHash())&&cold.addresses.size()==large.level+1,
                "50k cold selected incorrect slot or exceeded bounded sparse path");
            worst=Math.max(worst,cold.addresses.size());
        }
        System.out.printf("Stage G stress %d longest IDs: %d immutable nodes, %d cold reads max, largest encoded node %d B%n",
            large.rows,limit.puts,worst,limit.maxWire);
        System.out.println("PASS Stage G exact 64/89 lowercase opaque IDs, actual byte-budgeted pages, encrypted sparse index, strict failure/revoke and 50k stress");
    }
}
