package pro.veor.notes.cloudlab;

import java.io.IOException;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Counts request operations against the real signed V3 directory/member codecs.
 * Synthetic local ciphertext only: not a request latency or provider benchmark. */
public final class BundleSegmentedTraversalTest {
    private static void must(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static final class ExactStore implements BundleSegmentedV3.Store {
        final Map<String,byte[]> objects=new HashMap<>();
        final BundleOpaqueTableV3.Backend identity=BundleOpaqueTableV3.Backend.fixture();
        final Set<String> nodes=new HashSet<>();
        int nodeGets,descriptors;
        public String fixtureIdentity(){return "fixture/"+hex(hash(text("independent traversal harness")));}
        public BundleOpaqueTableV3.Backend backend(){return identity;}
        public byte[] get(String exact,int max)throws IOException{
            byte[] body=objects.get(exact);
            if(body==null)return null;
            if(exact.contains("/page/")||exact.contains("/fence/")){nodeGets++;nodes.add(exact);}
            else if(exact.contains("/member/"))descriptors++;
            else throw new AssertionError("directory fetched payload or V1");
            if(body.length>max)throw new IOException("Fixture size exceeds envelope");
            return body.clone();
        }
        public void putIfAbsent(String key,byte[] wire){must(objects.putIfAbsent(key,wire.clone())==null,"duplicate PUT");}
        public BundleOpaqueTableV3.RangeLease openRange(BundleOpaqueTableV3.Target ignored,BooleanSupplier live){
            throw new AssertionError("metadata projection opened payload");
        }
        void reset(){nodes.clear();nodeGets=descriptors=0;}
    }
    public static void main(String[] args)throws Exception{
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(256);
        KeyPair owner=gen.generateKeyPair(),author=gen.generateKeyPair();
        String vault="f".repeat(32),device="0".repeat(32),story=hex(hash(text("traversal cohort")));
        long quota=16L*1024*1024;
        byte[] roster=CloudRoster.sign(vault,5,quota,Collections.singletonList(new CloudRoster.Member(device,"Author",author.getPublic(),quota)),
            owner.getPrivate()),recovery=hash(text("traversal-only crypto key")),empty=hash(new byte[0]);
        CloudRoster.Verified trust=CloudRoster.verify(vault,5,owner.getPublic(),roster);
        ExactStore store=new ExactStore();
        BundleSegmentedV3.Scope scope=new BundleSegmentedV3.Scope(trust,device,story,"",store.backend(),store.fixtureIdentity());
        List<BundleSegmentedV3.Produced> staged=new ArrayList<>();
        List<String> ids=new ArrayList<>();
        for(int i=1;i<=128;i++){
            String base=String.format(Locale.ROOT,"%064x",i);
            String id=i%2==0?base:base+"_"+"b".repeat(24);ids.add(id);
            BundleOpaqueTableV3.Metadata metadata=new BundleOpaqueTableV3.Metadata(id,"fixture-"+i,"text/plain","Download",0);
            staged.add(BundleSegmentedV3.stageFixture(scope,metadata,0,empty,(at,n)->{throw new AssertionError("zero-size source read");},
                store,recovery,author.getPrivate(),()->true));
        }
        BundleSegmentedV3.Snapshot snapshot=BundleSegmentedV3.indexFixture(scope,staged,store,recovery,author.getPrivate(),()->true);
        store.reset();
        BundleSegmentedV3.View previously=BundleSegmentedV3.open(scope,snapshot.index,snapshot.members,store,recovery,()->true);
        for(String id:ids)must(Arrays.equals(previously.lookup(id,recovery,()->true).orElseThrow().expectedHash(),empty),"old membership/auth mismatch");
        int before=store.nodeGets,unique=store.nodes.size();must(store.descriptors==128&&before>unique,"old oracle did not repeat node checks");
        store.reset();
        BundleSegmentedV3.View candidate=BundleSegmentedV3.open(scope,snapshot.index,snapshot.members,store,recovery,()->true);
        List<BundleSegmentedV3.Member> rows=candidate.members(recovery,()->true);
        must(rows.size()==128&&store.descriptors==128&&store.nodeGets==unique&&store.nodes.size()==unique,
            "projection repeated a directory fetch or lost exact metadata");
        for(int i=0;i<ids.size();i++)must(rows.get(i).metadata.id.equals(ids.get(i))&&Arrays.equals(rows.get(i).expectedHash(),empty),
            "candidate changed id/fingerprint");
        store.reset();
        Map<String,String> wrong=new TreeMap<>(snapshot.members);wrong.remove(ids.get(0));
        wrong.put("c".repeat(64),snapshot.members.get(ids.get(0)));
        try{
            BundleSegmentedV3.open(scope,snapshot.index,wrong,store,recovery,()->true).members(recovery,()->true);
            throw new AssertionError("same-count wrong id accepted");
        }catch(IOException rejected){must(store.descriptors==0,"wrong membership fetched descriptor");}
        System.out.printf("PASS: 128 exact I members, %d→%d authenticated directory GETs; same 128 descriptor GETs, no payload%n",
            before,unique);
    }
}
