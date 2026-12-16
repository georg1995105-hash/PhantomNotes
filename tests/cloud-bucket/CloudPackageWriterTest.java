package pro.veor.notes.cloudlab;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.*;
import javax.net.ssl.*;
import pro.veor.notes.BucketCost;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Real package TLS transport, generated owners, loopback object storage.
 * Run with -Dnotes.large=true for a >500 MiB streaming acceptance pass. */
public final class CloudPackageWriterTest {
    static final String V="a".repeat(32),A="b".repeat(32),R="c".repeat(32),B="private-fixture";
    static final String BASE="space-v3/"+V+"/"+A+"/e7/",HEAD=BASE+"segmented/commit/";
    static final String WRITE="HFAK_sample-writer",READ="HFAK_sample-reader";
    static final byte[] KEY=new byte[32],SECRET=text("loopback-test-only-test-only-test-only-abcde");
    static final long NOW=1700010000000L,LIMIT=1024L*BLOCK;
    static final long BIG=(Boolean.getBoolean("notes.large")?501L:9L)*BLOCK+127;
    static final AtomicBoolean live=new AtomicBoolean(true);
    static final AtomicReference<Throwable> failure=new AtomicReference<>();
    static final SortedMap<String,Path> objects=new TreeMap<>();
    static volatile int committed,blocks,total,requests,earlyReads;
    static volatile boolean pauseBefore,late;
    static volatile Path delayed;
    static volatile int hiddenMisses,revision;
    static volatile String awaiting="";
    static volatile String stop;
    static Path folder;
    static SSLContext tls;
    static X509TrustManager validator;
    static String endpoint;
    static final InetAddress local=InetAddress.getLoopbackAddress();
    static KeyPair writer;
    static CloudGrant.Verified grant,watching;
    static CloudPackages.Permit publisher,viewer;
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    static void ok() {if(failure.get()!=null)throw new AssertionError(failure.get());}
    static void reply(HttpsExchange x,int status,byte[] body)throws IOException{
        x.sendResponseHeaders(status,body.length==0?-1:body.length);
        if(body.length>0)x.getResponseBody().write(body);
    }
    static void serve(HttpExchange raw){
        HttpsExchange x=(HttpsExchange)raw;
        try{
            requests++;
            String path=x.getRequestURI().getPath(),method=x.getRequestMethod();
            String auth=x.getRequestHeaders().getFirst("Authorization");
            boolean read=auth.contains(READ);
            check(auth.contains(WRITE)||read,"missing credentials");
            if(path.equals("/"+B)){
                String query=URLDecoder.decode(x.getRequestURI().getRawQuery(),"UTF-8");
                check(method.equals("GET")&&query.contains("prefix="+HEAD),"unknown list");
                String after=query.contains("start-after=")?query.split("start-after=")[1]:"";
                StringBuilder body=new StringBuilder("<ListBucketResult><Name>"+B+"</Name><Prefix>"+HEAD+
                    "</Prefix><IsTruncated>false</IsTruncated>");
                for(String key:objects.keySet())if(key.startsWith(HEAD)&&key.compareTo(after)>0)
                    body.append("<Contents><Key>").append(key).append("</Key></Contents>");
                reply(x,200,text(body+"</ListBucketResult>"));return;
            }
            check(path.startsWith("/"+B+"/"+BASE),"V1 or foreign address");
            String key=path.substring(B.length()+2);
            if(method.equals("PUT")){
                check(!read&&!objects.containsKey(key)&&"*".equals(x.getRequestHeaders().getFirst("If-None-Match")),"overwrite");
                if(late&&key.startsWith(HEAD)){
                    late=false;awaiting=key;
                    delayed=Files.createTempFile(folder,"late-",".bin");
                    Files.copy(x.getRequestBody(),delayed,StandardCopyOption.REPLACE_EXISTING);
                    check(key.endsWith(hex(hash(Files.readAllBytes(delayed)))),"delayed wire mismatch");
                    live.set(false);reply(x,503,new byte[0]);return;
                }
                if(pauseBefore&&key.startsWith(HEAD)){
                    pauseBefore=false;awaiting=key;live.set(false);
                    reply(x,503,new byte[0]);return;
                }
                if(key.startsWith(HEAD)&&!awaiting.isEmpty()){
                    check(awaiting.equals(key),"different mixed root after unrelated addition");awaiting="";
                }
                Path object=Files.createTempFile(folder,"remote-",".bin");
                Files.copy(x.getRequestBody(),object,StandardCopyOption.REPLACE_EXISTING);
                check(key.endsWith(hex(hash(Files.readAllBytes(object)))),"wrong immutable digest");
                objects.put(key,object);
                total+=BucketCost.objectBillableBytes(Files.size(object));
                if(key.startsWith(HEAD))committed++;
                if(key.contains("/block/"))blocks++;
                if(stop!=null&&key.contains(stop)&&(!stop.equals("/block/")||blocks==(BIG>100L*BLOCK?32:1))){
                    live.set(false);stop=null;
                }
                reply(x,200,new byte[0]);return;
            }
            check(method.equals("GET"),"not a GET");
            Path object=objects.get(key);
            if(object==null){
                if(delayed!=null&&key.equals(awaiting))hiddenMisses++;
                reply(x,404,new byte[0]);return;
            }
            String range=x.getRequestHeaders().getFirst("Range");
            if(range==null){
                check(!read||!key.contains("/block/")&&!key.contains("/pack/"),"reader downloaded complete packet");
                reply(x,200,Files.readAllBytes(object));return;
            }
            String[] ends=range.substring("bytes=".length()).split("-");
            int off=Integer.parseInt(ends[0]),n=Integer.parseInt(ends[1])-off+1;
            check(n>0&&n<=BLOCK+16,"range cap");
            byte[] data=new byte[n];
            try(RandomAccessFile f=new RandomAccessFile(object.toFile(),"r")){f.seek(off);f.readFully(data);}
            x.getResponseHeaders().set("Content-Range","bytes "+range.substring(6)+"/"+Files.size(object));
            reply(x,206,data);
        }catch(Throwable bad){failure.compareAndSet(null,bad);}
        finally{x.close();}
    }
    static CloudPackages.Permit permit(CloudGrant.Verified g,boolean write,KeyPair issuer)throws Exception{
        CloudAdmission.Scope scope=new CloudAdmission.Scope("package-fixture",B,V,write?WRITE:READ,g.roster.fingerprint,
            write?CloudAdmission.PROTECTED_WRITER:CloudAdmission.READ_ONLY);
        CloudAdmission.Proof original=CloudAdmission.verify(CloudAdmission.signedManaged(scope,NOW,0,NOW,0,write,issuer.getPrivate()),
            scope,issuer.getPublic(),NOW);
        byte[] auth=PackageWire.sign(PackageWire.wire(out->{
            out.writeUTF("notes/hf/shared-package-archive/v3");out.writeUTF(original.identity);out.writeUTF(CloudGrant.fingerprint(g.owner));
            out.writeUTF(g.member);out.writeUTF(A);out.writeLong(g.roster.epoch);
            out.writeByte(3);out.writeByte(write?2:1);out.writeLong(NOW);out.writeLong(NOW+20000);
        }),issuer.getPrivate());
        return CloudPackages.verify(auth,original,g,A,issuer.getPublic(),NOW);
    }
    static CloudPackageTransport connect(boolean write,CloudLedger ledger)throws IOException{
        CloudPackages.Permit permit=write?publisher:viewer;
        S3Https https=new S3Https(endpoint,write?WRITE:READ,SECRET,permit,host->Collections.singletonList(local),
            tls.getSocketFactory(),validator,10,()->Instant.ofEpochMilli(NOW));
        return new CloudPackageTransport(permit,https,ledger,live::get,()->write&&live.get(),()->NOW);
    }
    static final class Legacy implements PackedFiles.Store,CloudIndex.Store {
        public byte[] get(String key,int max){throw new AssertionError("unexpected legacy GET");}
        public void put(String key,byte[] data){throw new AssertionError("legacy PUT");}
        public List<String> list(String prefix,int max){return Collections.emptyList();}
        public byte[] range(String key,long at,int n,long size){throw new AssertionError("legacy range");}
    }
    static CloudBatch.FileEntry file(String seed,long size){
        return new CloudBatch.FileEntry(seed.repeat(64),"f"+seed+".bin","application/octet-stream","Download",size,15L);
    }
    static byte[] bytes(String id,long first,int n){
        check(n<=BLOCK,"unbounded original read");
        byte[] data=new byte[n];
        for(int i=0;i<n;i++)data[i]=(byte)(id.charAt(0)+(first+i)*13+((first+i)>>>16));
        return data;
    }
    static PackedFiles.Source original(String id){
        return new PackedFiles.Source(){
            public InputStream open(){throw new AssertionError("full source stream");}
            public byte[] read(long offset,int count){
                byte[] raw=bytes(id,offset,count);
                if(id.charAt(0)=='1'){earlyReads++;if(revision==1)raw[0]^=1;}
                return raw;
            }
        };
    }
    static CloudMixedHead.Checkpoint floor;
    static CloudPackageWriter.Result run(List<CloudBatch.FileEntry> files,boolean complete)throws Exception{
        Legacy v1=new Legacy();
        try(CloudLedger budget=new CloudLedger(folder.resolve("ledger").toFile(),LIMIT,!Files.exists(folder.resolve("ledger")));
            CloudPackageTransport client=connect(true,budget)){
            CloudPackageWriter.Result result=CloudPackageWriter.step(folder,publisher,grant,writer,KEY,client,budget,
                new CloudIndex(V,KEY,v1),new PackedFiles(V,KEY,v1),CloudMilestones.admitted(folder.resolve("floor"),grant.roster,true),
                floor,files,CloudPackageWriterTest::original,
                id->hex(hash(text(id+"/"+(id.charAt(0)=='1'?revision:0)))),()->complete,live::get);
            check(budget.accounted()==total,"quota mismatch "+budget.accounted()+"/"+total);
            floor=result.acknowledged;CloudPackageWriter.finish(folder,grant,KEY,floor);ok();return result;
        }
    }
    static CloudMixedProjection latest(CloudPackageTransport metadata,CloudMixedHead.Checkpoint checkpoint)throws IOException{
        return CloudMixedProjection.latest(viewer,watching,checkpoint,metadata,KEY,
            (author,legacy)->check(A.equals(author)&&legacy.isEmpty(),"legacy changed"),live::get);
    }
    static void retentionAttack(CloudMixedProjection before)throws Exception{
        CloudMixedHead.Checkpoint added;
        try(CloudLedger budget=new CloudLedger(folder.resolve("ledger").toFile(),LIMIT,false);
            CloudPackageTransport sending=connect(true,budget)){
            CloudMixedHead.State base=CloudMixedHead.open(publisher,grant,before.head,sending,KEY);
            CloudPackageStore store=new CloudPackageStore(publisher,CloudPackages.Format.GROUPED,sending,null,
                new CloudOutbox(folder.resolve("test-bad-author"),V,A,KEY));
            BundleOpaqueTableV3.ActiveView known=BundleOpaqueTableV3.openFixture(grant.roster,A,base.grouped,base.legacy,
                store.backend(),store,KEY,live::get);
            BundleOpaqueDirectoryV3.Pin withX=appendTestGroup(base,known,store,"8");
            BundleOpaqueDirectoryV3.Pin withoutX=appendTestGroup(base,known,store,"9");
            check(withX.rows==withoutX.rows,"replacement must preserve row count");
            CloudMixedHead.Sealed c1=CloudMixedHead.seal(publisher,grant,base.pin.sequence+1,base.pin.digest,base.legacy,base.story,
                withX,BundleSegmentedV3.retained(base),base.largeSequence,base.largeDigest,KEY,writer.getPrivate());
            sending.admit(c1.address,c1.wire);
            added=new CloudMixedHead.Checkpoint(c1.address.sequence,c1.address.digest);
            CloudMixedHead.Sealed c2=CloudMixedHead.seal(publisher,grant,added.sequence+1,added.digest,base.legacy,base.story,
                withoutX,BundleSegmentedV3.retained(base),base.largeSequence,base.largeDigest,KEY,writer.getPrivate());
            sending.admit(c2.address,c2.wire);
            // The final signed head restores X. Terminal-only additive checks
            // would miss a real removal midway through this honest-looking chain.
            CloudMixedHead.Sealed c3=CloudMixedHead.seal(publisher,grant,c2.address.sequence+1,c2.address.digest,base.legacy,base.story,
                withX,BundleSegmentedV3.retained(base),base.largeSequence,base.largeDigest,KEY,writer.getPrivate());
            sending.admit(c3.address,c3.wire);
        }
        try(CloudPackageTransport peer=connect(false,null)){
            try{latest(peer,added);throw new AssertionError("ahead peer accepted loss of X");}
            catch(IOException rejected){ok();}
            CloudMixedHead.Checkpoint cached=new CloudMixedHead.Checkpoint(0,"");
            boolean denied=false;
            for(int i=0;i<8;i++){
                try{
                    CloudMixedProjection window=latest(peer,cached);
                    check(window.head.sequence>cached.sequence&&window.head.sequence<=added.sequence,"cold peer accepted silently removed X");
                    cached=window.head;
                }catch(IOException rejected){ok();denied=true;break;}
            }
            check(denied&&cached.sequence>=before.head.sequence,"cold peer did not preserve old floor before rejecting bad intermediate");
            CloudMixedProjection.Row row=before.rows.stream().filter(r->r.id.charAt(0)=='1').findFirst().orElseThrow(AssertionError::new);
            try(CloudMixedProjection.Session old=CloudMixedProjection.open(viewer,watching,before.head,row,peer,
                    current->connect(false,null),KEY,live::get)){
                check(Arrays.equals(old.read(0,7),bytes(row.id,0,7)),"old accepted floor lost original after rejected branch");
            }
        }
        System.out.println("PASS: cold and ahead projections reject same-count intermediate deletion despite terminal restoration; old exact floor still opens");
    }
    static BundleOpaqueDirectoryV3.Pin appendTestGroup(CloudMixedHead.State base,BundleOpaqueTableV3.ActiveView known,
                                                       CloudPackageStore store,String digit)throws IOException{
        CloudBatch.FileEntry expected=file(digit,19);
        BundleOpaqueTableV3.Metadata metadata=new BundleOpaqueTableV3.Metadata(expected.id,expected.name,expected.mime,
            expected.path,expected.date);
        BundleOpaqueTableV3.AcceptedTable entry=BundleOpaqueTableV3.putFixture(grant.roster,A,base.story,
            Collections.singletonList(new BundleOpaqueTableV3.Input(metadata,bytes(expected.id,0,(int)expected.size))),
            store,writer.getPrivate(),KEY,live::get);
        return BundleOpaqueTableV3.append(grant.roster,A,base.story,base.legacy,known,Collections.singletonList(entry),
            store,writer.getPrivate(),KEY,live::get);
    }
    static void exercise()throws Exception{
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(256);
        KeyPair owner=gen.generateKeyPair(),issuer=gen.generateKeyPair(),reader=gen.generateKeyPair();
        writer=gen.generateKeyPair();new SecureRandom().nextBytes(KEY);
        byte[] roster=CloudRoster.sign(V,7,LIMIT,Arrays.asList(new CloudRoster.Member(A,"A",writer.getPublic(),LIMIT),
            new CloudRoster.Member(R,"R",reader.getPublic(),0)),owner.getPrivate());
        grant=CloudGrant.verify(CloudGrant.makeManaged(V,B,A,NOW+60000,NOW,owner,roster,Collections.emptyMap()),V,B,A,
            writer.getPublic(),CloudGrant.fingerprint(owner.getPublic()),7,NOW);
        watching=CloudGrant.verify(CloudGrant.makeManaged(V,B,R,NOW+60000,NOW,owner,roster,Collections.emptyMap()),V,B,R,
            reader.getPublic(),CloudGrant.fingerprint(owner.getPublic()),7,NOW);
        publisher=permit(grant,true,issuer);viewer=permit(watching,false,issuer);
        floor=new CloudMixedHead.Checkpoint(0,"");
        List<CloudBatch.FileEntry> files=new ArrayList<>(Arrays.asList(file("1",1024),file("2",456789),file("3",BIG)));
        try{run(files,false);throw new AssertionError("partial census");}catch(InterruptedIOException rejected){}
        check(requests==0,"partial census sent requests");
        check(!run(files,true).complete&&floor.sequence==1&&committed==1&&blocks==0,
            "first small group waited for large original");
        stop="/block/";
        boolean resumed=false;
        for(int i=0;i<30;i++){
            try{if(run(files,true).complete)break;}
            catch(IOException stopped){
                ok();if(live.get())throw stopped;
                check(!resumed&&committed==1&&floor.sequence==1,"advanced pre-commit");
                System.out.println("Restart at "+blocks+" exact encrypted packets");
                resumed=true;live.set(true);
                int stored=objects.size();revision=1;
                try{run(files,true);throw new AssertionError("same metadata retained stale comparison");}
                catch(IOException changed){ok();check(objects.size()==stored&&floor.sequence==1,"changed original accepted");}
                revision=2;
            }
        }
        check(resumed&&committed==2&&floor.sequence==2&&blocks==(BIG+8L*BLOCK-1)/(8L*BLOCK),"restart or root count");
        check(earlyReads==4,"previous group repeatedly rehashed: "+earlyReads);
        System.out.println("Mixed H/I/large head accepted: "+BIG+" streamed bytes; "+blocks+" unique large packets");
        files=Collections.singletonList(file("4",13));
        stop="/grouped/pack/";
        try{run(files,true);throw new AssertionError("revocation ignored");}catch(IOException expected){
            ok();check(!live.get()&&committed==2&&floor.sequence==2,"group cancellation");live.set(true);
        }
        check(run(files,true).complete&&committed==3,"H-only append");
        files=Collections.singletonList(file("5",153679));
        stop="/commit/";
        try{run(files,true);throw new AssertionError("unverified commit accepted");}catch(IOException expected){
            ok();check(!live.get()&&committed==4&&floor.sequence==3,"post-commit cancellation");live.set(true);
        }
        run(files,true);check(floor.sequence==4&&run(files,true).complete&&committed==4,"root replay fork");
        files=Collections.singletonList(file("6",5L*BLOCK+3));
        check(run(files,true).complete&&floor.sequence==5&&committed==5,"second DIRECT with H and I gap");
        String unicode="Отчёт 12:30 %20 👩‍💻.txt";
        CloudBatch.FileEntry unusual=new CloudBatch.FileEntry("7".repeat(64),unicode,"text/plain","Download",667,15L);
        pauseBefore=true;
        try{run(Collections.singletonList(unusual),true);throw new AssertionError("unaccepted root acknowledged");}
        catch(IOException expected){ok();check(!live.get()&&floor.sequence==5&&committed==5,"before commit");live.set(true);}
        files=Arrays.asList(file("0",33),unusual);
        check(!run(files,true).complete&&floor.sequence==6&&awaiting.isEmpty(),"resume subset ahead of new file");
        check(run(files,true).complete&&floor.sequence==7&&committed==7,"new file never admitted");
        // The server received the signed PUT but reports an absent object
        // while it is still processing. With a different source selected the
        // app must neither publish the old file nor create a conflicting head.
        late=true;
        try{run(Collections.singletonList(file("a",333)),true);throw new AssertionError("late response accepted");}
        catch(IOException expected){ok();check(!live.get()&&delayed!=null&&floor.sequence==7,"missing delayed PUT");live.set(true);}
        int before=objects.size();
        try{run(Collections.singletonList(file("d",333)),true);throw new AssertionError("fork after false 404");}
        catch(CloudPackageWriter.PendingPublication held){
            ok();check(hiddenMisses==1&&before==objects.size()&&floor.sequence==7,"unfenced write escaped");
        }
        check(objects.put(awaiting,delayed)==null,"late commit collision");
        committed++;total+=BucketCost.objectBillableBytes(Files.size(delayed));awaiting="";delayed=null;
        run(Collections.emptyList(),true);
        check(floor.sequence==8&&committed==8,"late ACK not reconciled");
        System.out.println("PASS: delayed PUT, false 404, changed selection held, no fork; unchanged size/mtime revision mismatch rejected");
        CloudMixedProjection stored;
        try(CloudPackageTransport metadata=connect(false,null)){
            CloudMixedHead.Checkpoint readFloor=new CloudMixedHead.Checkpoint(0,"");
            do{
                stored=latest(metadata,readFloor);
                check(stored.head.sequence>readFloor.sequence,"cold metadata catchup stalled");
                readFloor=stored.head;
            }while(stored.more);
            check(stored.head.sequence==8&&stored.rows.size()==9,"cold viewer projection");
            for(CloudMixedProjection.Row entry:stored.rows){
                if(entry.id.charAt(0)=='7')check(entry.name.equals(unicode),"DIRECT changed display metadata");
                try(CloudPackageTransport route=connect(false,null);
                    CloudMixedProjection.Session session=CloudMixedProjection.open(viewer,watching,stored.head,entry,route,
                        current->connect(false,null),KEY,live::get)){
                    MessageDigest full=sha();
                    for(long at=0;at<entry.size;){
                        int n=(int)Math.min(entry.size-at,entry.size>4L*BLOCK?BLOCK:128*1024);
                        byte[] raw=session.read(at,n);
                        check(Arrays.equals(raw,bytes(entry.id,at,n)),"playback mismatch");
                        full.update(raw);at+=n;
                    }
                    check(MessageDigest.isEqual(full.digest(),session.expectedHash()),"whole digest mismatch");
                }
            }
        }
        retentionAttack(stored);
        ok();System.out.println("PASS: "+BIG+" bytes, cold independent viewer, whole SHA-256, restart, mixed appends, cancellation, exact ledger, no V1 writes");
    }
    public static void main(String[] args)throws Exception{
        KeyStore ks=KeyStore.getInstance("PKCS12");char[] pass="test-only-fixture-key".toCharArray();
        try(InputStream in=Files.newInputStream(Paths.get(args[0]))){ks.load(in,pass);}
        KeyManagerFactory keys=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());keys.init(ks,pass);
        TrustManagerFactory trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());trust.init(ks);
        validator=(X509TrustManager)trust.getTrustManagers()[0];
        SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(keys.getKeyManagers(),trust.getTrustManagers(),new SecureRandom());
        tls=SSLContext.getInstance("TLS");tls.init(null,trust.getTrustManagers(),new SecureRandom());
        HttpsServer test=HttpsServer.create(new InetSocketAddress(local,0),0);
        test.setHttpsConfigurator(new HttpsConfigurator(ssl));test.createContext("/",CloudPackageWriterTest::serve);
        endpoint="https://s3.fixture.test:"+test.getAddress().getPort();
        folder=Files.createTempDirectory("pkg-stream-");test.start();
        try{exercise();}finally{
            test.stop(0);
            try(java.util.stream.Stream<Path> paths=Files.walk(folder)){
                for(Path p:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(p);
            }
        }
    }
}
