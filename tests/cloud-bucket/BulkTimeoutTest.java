package pro.veor.notes.cloudlab;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.net.ssl.*;
import pro.veor.notes.BucketCost;
import static pro.veor.notes.cloudlab.CloudTransport.*;

/** The real TLS transport, with scaled deadlines and a slowly draining socket. */
final class BulkTimeoutTest {
    private static final String V="00112233445566778899aabbccddeeff", BUCKET="private-fixture";
    private final Map<String,byte[]> saved=new ConcurrentHashMap<>();
    private final AtomicBoolean loseAck=new AtomicBoolean();
    private final AtomicInteger writes=new AtomicInteger(), bulkReads=new AtomicInteger();
    private final AtomicReference<Runnable> crossing=new AtomicReference<>();
    private final AtomicReference<Throwable> broken=new AtomicReference<>();
    private static void must(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    private static String key(byte[] body){return "space-v1/"+V+"/pack/"+S3SigV4.sha256(body);}
    private void serve(HttpExchange x){
        try{
            String query=x.getRequestURI().getQuery();
            if(query!=null){
                String prefix=Arrays.stream(query.split("&")).filter(t->t.startsWith("prefix=")).findFirst().orElseThrow().substring(7);
                StringBuilder list=new StringBuilder("<ListBucketResult><IsTruncated>false</IsTruncated>");
                for(String path:saved.keySet())if(path.startsWith(prefix))
                    list.append("<Contents><Key>").append(path).append("</Key></Contents>");
                byte[] xml=PackedFiles.text(list.append("</ListBucketResult>").toString());
                x.sendResponseHeaders(200,xml.length);x.getResponseBody().write(xml);return;
            }
            String key=x.getRequestURI().getPath().substring(BUCKET.length()+2);
            if(x.getRequestMethod().equals("PUT")){
                byte[] body=x.getRequestBody().readAllBytes();
                must("*".equals(x.getRequestHeaders().getFirst("If-None-Match"))&&key.endsWith(S3SigV4.sha256(body)),"wrong conditional write");
                must(saved.putIfAbsent(key,body)==null,"immutable PUT was replayed");
                writes.incrementAndGet();
                if(loseAck.compareAndSet(true,false)){
                    // Accept the bytes, but exceed the client's write-call wall cap.
                    Thread.sleep(4700);
                }else if(body.length>=2*PackedFiles.BLOCK)Thread.sleep(1300);
                x.sendResponseHeaders(200,-1);return;
            }
            byte[] body=saved.get(key);
            if(body==null){x.sendResponseHeaders(404,-1);return;}
            boolean bulk=body.length>=2*PackedFiles.BLOCK;
            if(bulk)bulkReads.incrementAndGet();
            x.sendResponseHeaders(200,body.length);
            try(OutputStream out=x.getResponseBody()){
                for(int at=0;at<body.length;at+=128*1024){
                    int n=Math.min(128*1024,body.length-at);
                    out.write(body,at,n);out.flush();
                    if(bulk){
                        Runnable cutoff=crossing.getAndSet(null);
                        if(cutoff!=null)cutoff.run();
                        if(at+n<body.length)Thread.sleep(140);
                    }
                }
            }
        }catch(IOException canceled){
            // Deliberate scaled wall caps cancel a verified socket mid-body.
            // A mismatch, duplicate or interrupted live transfer still fails below.
        }catch(Throwable failure){broken.compareAndSet(null,failure);}
        finally{x.close();}
    }
    private static S3Https client(SSLContext tls,X509TrustManager trust,InetAddress local,int port,int bulk){
        return new S3Https("https://s3.fixture.test:"+port,"us-east-1",BUCKET,V,"INERTTESTKEY",
            PackedFiles.text("synthetic-local-test"),null,host->List.of(local),tls.getSocketFactory(),
            trust,1,bulk,Instant::now);
    }
    static void run(SSLContext service,SSLContext tls,X509TrustManager trust,InetAddress local,Path dir)throws Exception{
        BulkTimeoutTest test=new BulkTimeoutTest();
        HttpsServer server=HttpsServer.create(new InetSocketAddress(local,0),0);
        ExecutorService threads=Executors.newFixedThreadPool(3);
        try{
            server.setHttpsConfigurator(new HttpsConfigurator(service));server.setExecutor(threads);
            server.createContext("/"+BUCKET,test::serve);server.start();
            test.check(tls,trust,local,server.getAddress().getPort(),dir);
            test.verifyContinuation(tls,trust,local,server.getAddress().getPort());
            for(boolean wave:new boolean[]{false,true})
                test.verifyLateReceipt(tls,trust,local,server.getAddress().getPort(),Files.createTempDirectory(dir,"cutoff-"),wave);
        }finally{server.stop(0);threads.shutdownNow();}
        if(test.broken.get()!=null)throw new AssertionError(test.broken.get());
        System.out.println("PASS: progressing bulk TLS, three slow readbacks and exact lost ACK recovery; solo and parallel files keep receipts across soft cutoff");
    }
    private void check(SSLContext tls,X509TrustManager trust,InetAddress local,int port,Path dir)throws Exception{
        byte[] first=new byte[2*PackedFiles.BLOCK+19], second=new byte[2*PackedFiles.BLOCK+23];
        new Random(476).nextBytes(first);new Random(574).nextBytes(second);
        String existing=key(first),next=key(second);
        saved.put(existing,first);
        try(S3Https old=client(tls,trust,local,port,1)){
            try{old.getBounded(BUCKET,existing,first.length);throw new AssertionError("old total call cap did not fire");}
            catch(S3Https.Timeout timed){
                TimeoutInfo info=timeoutInfo(timed);
                must(info.request==TimeoutRequest.VERIFY_PACK&&info.phase==TimeoutPhase.RECEIVE_BODY
                    &&info.kind==TimeoutKind.TOTAL_BUDGET&&info.eligibleForProgressingBulkRetry(),
                    "actively progressing bulk read must allow bounded recovery");
            }
        }
        try(S3Https updated=client(tls,trust,local,port,4)){
            long then=System.nanoTime();
            must(Arrays.equals(first,updated.getBounded(BUCKET,existing,first.length)),"slow exact readback lost bytes");
            must(System.nanoTime()-then>TimeUnit.SECONDS.toNanos(1),"bulk fixture was not slower than control deadline");
        }
        try(S3Https retry=client(tls,trust,local,port,1)){
            AtomicInteger admitted=new AtomicInteger(),used=new AtomicInteger();
            retry.enableProgressingBulkRecovery(()->{
                admitted.incrementAndGet();
                return (spent,digest)->{if(spent)used.incrementAndGet();};
            },4);
            try{retry.getBounded(BUCKET,next,second.length);throw new AssertionError("missing pack was returned");}
            catch(S3Https.Status absent){must(absent.code==404,"wrong missing-pack status");}
            must(admitted.get()==1&&used.get()==0,"quick GET probe spent a recovery allowance");
            must(Arrays.equals(first,retry.getBounded(BUCKET,existing,first.length)),
                "bounded recovery lost last confirmed pack bytes");
            must(admitted.get()==2&&used.get()==1,"only the actual extended transfer may spend an allowance");
        }
        try(CloudLedger ledger=new CloudLedger(dir.resolve("bulk-ledger").toFile(),16L*PackedFiles.BLOCK,true);
            CloudTransport updated=new CloudTransport(BUCKET,V,client(tls,trust,local,port,4),ledger,()->true,()->true)){
            loseAck.set(true);
            updated.admit(next,second,()->true);
            must(writes.get()==1&&Arrays.equals(second,saved.get(next))&&ledger.accounted()==BucketCost.objectBillableBytes(second.length),
                "accepted bulk upload charged or sent twice when its acknowledgement was lost");
            updated.admit(next,second,()->true);
            must(writes.get()==1&&ledger.accounted()==BucketCost.objectBillableBytes(second.length),"recovery replayed a PUT");
        }
    }
    private void verifyContinuation(SSLContext tls,X509TrustManager trust,InetAddress local,int port)throws Exception{
        AtomicLong clock=new AtomicLong();
        BulkWindow continuity=new BulkWindow(100,clock::get);
        // App writer jobs never share transport, only the eligible time window.
        int before=writes.get();
        for(int i=0;i<3;i++){
            byte[] body=new byte[2*PackedFiles.BLOCK+7];
            new Random(900+i).nextBytes(body);
            String key=key(body);
            saved.put(key,body);
            clock.addAndGet(90);
            must(continuity.available(),"verified slow pack did not earn a new bounded window");
            S3Https api=client(tls,trust,local,port,1);
            try(CloudTransport writer=new CloudTransport(BUCKET,V,api,null,()->true,()->false)){
                try(TransferWindow single=new TransferWindow(writer,false,false)){
                    long edge=2L*(PackedFiles.BLOCK-PackedFiles.TAG);
                    CloudBatch.FileEntry below=new CloudBatch.FileEntry("i0","a","a","",edge-1,11);
                    CloudBatch.FileEntry bulk=new CloudBatch.FileEntry("i1","b","b","",edge,11);
                    must(single.files(List.of(below,bulk),0,2)==1
                        &&single.files(List.of(below,below),0,2)==2,"single-lane sealed size boundary");
                }
                api.enableProgressingBulkRecovery(continuity,5);
                writer.admit(key,body,()->true);
            }
        }
        must(writes.get()==before,"readback copied an already accepted payload");
        // Failed attempts cannot refresh, and only the same object can confirm
        // a slow PUT whose readback was deferred to a different writer job.
        BulkRecovery.Ticket taken=continuity.acquire();
        must(taken!=null&&continuity.acquire()==null,"concurrent extension");
        taken.finished(true,"a");
        continuity.verified("b");
        BulkRecovery.Ticket last=continuity.acquire();
        taken.finished(false,null);
        must(last!=null&&!continuity.available(),"old ticket released a new one");
        last.finished(true,null);
        continuity.verified("a");
        must(!continuity.available(),"failed/unrelated object restored extended calls");
        BulkWindow split=new BulkWindow(100,clock::get);
        split.acquire().finished(true,"c");
        clock.addAndGet(80);
        split.acquire().finished(false,"c"); // next job, fast exact GET
        split.verified("c");
        clock.addAndGet(80);
        must(split.available(),"confirmed upload did not renew window");
        split.verified("c");
        clock.addAndGet(20);
        must(!split.available(),"stale receipt extended the lifetime");
        BulkWindow busy=new BulkWindow(100,clock::get);
        clock.addAndGet(90);
        BulkRecovery.Ticket started=busy.acquire();
        clock.addAndGet(20);
        must(!busy.current()&&busy.acquire()==null,"admitted call lost exclusivity at expiry");
        started.finished(true,"d"); // admitted before the deadline, completed after
        busy.verified("d");
        must(busy.available(),"fresh proof from admitted call was lost");
        clock.addAndGet(90);
        busy.acquire().finished(true,"e"); // ACK alone does not extend lifetime
        clock.addAndGet(20);
        busy.verified("e");
        must(!busy.current(),"proof from an old window appeared after expiry");
        must(busy.acquire()==null,"expired route granted another recovery");
        busy.verified("e");
        must(!busy.available(),"expired acknowledgement revived a route");
        String hash="a".repeat(64),path="/test/pack/"+hash;
        must(hash.equals(S3Https.packDigest(path))&&S3Https.packDigest("/pack/")==null
            &&S3Https.packDigest(path+"0")==null&&S3Https.packDigest(path+"\n")==null
            &&S3Https.packDigest("/pack/space-v1/"+V+"/meta/"+hash)==null,"invalid pack granted an extension");
    }
    private void verifyLateReceipt(SSLContext tls,X509TrustManager trust,InetAddress local,int port,Path dir,boolean wave)throws Exception{
        byte[] recovery=new byte[32], body=new byte[2*PackedFiles.BLOCK+7], tail=PackedFiles.text("later small file");
        new Random(wave?127:177).nextBytes(body);
        KeyPairGenerator keys=KeyPairGenerator.getInstance("EC");keys.initialize(256);
        KeyPair writer=keys.generateKeyPair(),owner=keys.generateKeyPair();
        String id="aaaabbbbccccddddeeeeffff00000000";
        long limit=32L*PackedFiles.BLOCK;
        CloudRoster.Verified roster=CloudRoster.verify(V,1,owner.getPublic(),CloudRoster.sign(V,1,limit,
            List.of(new CloudRoster.Member(id,"Owner",writer.getPublic(),limit)),owner.getPrivate()));
        List<CloudBatch.FileEntry> files=new ArrayList<>();
        files.add(new CloudBatch.FileEntry("i0","a.bin","application/octet-stream","",body.length,11));
        if(wave)files.add(new CloudBatch.FileEntry("i1","b.bin","application/octet-stream","",tail.length,11));
        CloudWriter.Source assets=entry->{
            byte[] data=entry.equals("i0")?body:tail;
            return new PackedFiles.Source(){
                public InputStream open(){return new ByteArrayInputStream(data);}
                public byte[] read(long offset,int count){return Arrays.copyOfRange(data,(int)offset,(int)offset+count);}
            };
        };
        AtomicBoolean soft=new AtomicBoolean(true);
        int start=bulkReads.get();
        crossing.set(()->soft.set(false)); // after first verified TLS body starts, before it completes
        for(int pass=0;pass<2;pass++){
            soft.set(true);
            try(CloudLedger ledger=new CloudLedger(dir.resolve("ledger").toFile(),limit,pass==0);
                CloudTransport transport=new CloudTransport(BUCKET,V,client(tls,trust,local,port,4),ledger,()->true,soft::get,()->true)){
                CloudIndex ix=new CloudIndex(V,recovery,transport);
                PackedFiles packs=new PackedFiles(V,recovery,transport);
                CloudMilestones high=CloudMilestones.admitted(dir.resolve("heads"),roster,pass==0);
                CloudWriter work=new CloudWriter(dir.resolve("queue"),id,writer,roster,recovery,packs,ix,high);
                CloudWriter.Result done;
                try{done=work.step(files,assets,64,8,()->true,soft::get);}
                catch(InterruptedIOException stopped){
                    if(pass!=0)throw stopped;
                    must(!soft.get()&&bulkReads.get()==start+1&&high.get(id)==null,
                        "soft cutoff allowed a new request or published an unverified root");
                    continue;
                }
                must(pass==1&&done.complete&&done.verified.rows.size()==files.size()&&bulkReads.get()==start+1,
                    "exact verified pack was downloaded again after crossing cutoff");
                CloudIndex.Row first=done.verified.rows.get(0);
                must(packs.decode(ix.readDescriptor(first,()->true)).sha256().equals(PackedFiles.hex(PackedFiles.hash(body))),
                    "resumed archive lost the original SHA");
            }
        }
    }

}
