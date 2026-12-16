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

/** Real V1 writer, ledger and S3 transport. Temporary loopback TLS only. */
final class TransferWindowTest {
    private static final String V="00112233445566778899aabbccddeeff", A="00000000000000000000000000000001";
    private static final long CAP=64L<<20;
    private static final byte[] seed=new byte[32];
    private final Map<String,byte[]> saved=new ConcurrentHashMap<>();
    private final AtomicBoolean lost=new AtomicBoolean();
    private final AtomicReference<Throwable> error=new AtomicReference<>();
    private static void must(boolean condition,String failure){if(!condition)throw new AssertionError(failure);}
    private void serve(HttpExchange x){
        try{
            String key=x.getRequestURI().getQuery()!=null?"":x.getRequestURI().getPath().substring("/fixture/".length());
            byte[] data=null;
            int code=200;
            if(x.getRequestURI().getQuery()!=null){
                StringBuilder list=new StringBuilder("<ListBucketResult><IsTruncated>false</IsTruncated>");
                for(String path:saved.keySet())if(path.contains("/catalog/"))
                    list.append("<Contents><Key>").append(path).append("</Key></Contents>");
                data=PackedFiles.text(list.append("</ListBucketResult>").toString());
            }else if(x.getRequestMethod().equals("PUT")){
                byte[] body=x.getRequestBody().readAllBytes();
                must("*".equals(x.getRequestHeaders().getFirst("If-None-Match"))&&key.endsWith(S3SigV4.sha256(body)),
                    "Unsafe immutable transfer");
                must(saved.putIfAbsent(key,body)==null,"Duplicate immutable PUT");
                // Accept the full pack before losing the response. A cold
                // restart must recover it, not upload or charge it again.
                if(body.length>PackedFiles.BLOCK&&lost.compareAndSet(false,true))code=503;
            }else{
                data=saved.get(key);
                if(data==null)code=404;
                String range=x.getRequestHeaders().getFirst("Range");
                if(data!=null&&range!=null){
                    String[] bounds=range.substring(6).split("-");
                    x.getResponseHeaders().set("Content-Range","bytes "+range.substring(6)+"/"+data.length);
                    data=Arrays.copyOfRange(data,Integer.parseInt(bounds[0]),Integer.parseInt(bounds[1])+1);
                    code=206;
                }
            }
            x.sendResponseHeaders(code,data==null?-1:data.length);
            if(data!=null)x.getResponseBody().write(data);
        }catch(Throwable failure){error.compareAndSet(null,failure);}
        finally{x.close();}
    }
    private static PackedFiles.Source source(byte[] data){
        return new PackedFiles.Source(){
            public InputStream open(){return new ByteArrayInputStream(data);}
            public byte[] read(long offset,int count){return Arrays.copyOfRange(data,(int)offset,(int)offset+count);}
        };
    }
    private static void budgetBounds(){
        long m=PackedFiles.BLOCK;
        for(long free:new long[]{0,72*m,144*m,192*m,256*m,288*m-1,288*m,384*m,2_048*m}){
            long old=Math.min(16*m,free/9);
            must(TransferWindow.fileBudget(free,false)==old,"cooldown budget changed");
            must(TransferWindow.fileBudget(free,true)==(free>=288*m?32*m:old),"unsafe heap threshold");
        }
    }
    static void run(SSLContext service,SSLContext client,X509TrustManager trust,InetAddress local,Path dir)throws Exception{
        TransferWindowTest test=new TransferWindowTest();
        HttpsServer server=HttpsServer.create(new InetSocketAddress(local,0),0);
        ExecutorService pool=Executors.newFixedThreadPool(4);
        try{
            server.setHttpsConfigurator(new HttpsConfigurator(service));
            server.setExecutor(pool);server.createContext("/fixture",test::serve);server.start();
            budgetBounds();
            test.check(client,trust,local,server.getAddress().getPort(),dir,false);
            Runtime heap=Runtime.getRuntime();
            if(heap.maxMemory()-heap.totalMemory()+heap.freeMemory()>=400L*PackedFiles.BLOCK){
                test.saved.clear();test.lost.set(false);
                test.check(client,trust,local,server.getAddress().getPort(),Files.createTempDirectory(dir,"large-"),true);
                System.out.println("PASS: four 8 MiB inputs overlap, lost ACK resumes with no duplicate write or quota, cold restore");
            }
        }finally{server.stop(0);pool.shutdownNow();}
        if(test.error.get()!=null)throw new AssertionError(test.error.get());
        System.out.println("PASS: parallel V1 window, shared-key dedup, full pack lost after PUT, exact quota, cold resume, unchanged no-op and verified restore");
    }
    private void check(SSLContext ssl,X509TrustManager trust,InetAddress local,int port,Path dir,boolean full)throws Exception{
        KeyPairGenerator keys=KeyPairGenerator.getInstance("EC");keys.initialize(256);
        KeyPair owner=keys.generateKeyPair(),device=keys.generateKeyPair();
        CloudRoster.Member me=new CloudRoster.Member(A,"Phone",device.getPublic(),CAP);
        CloudRoster.Verified roster=CloudRoster.verify(V,1,owner.getPublic(),CloudRoster.sign(V,1,CAP,List.of(me),owner.getPrivate()));
        Map<String,byte[]> originals=new TreeMap<>();
        for(int i=0;i<4;i++){
            byte[] data=full?new byte[PackedFiles.BLOCK*PackedFiles.PER_PACK]:PackedFiles.text("same contents");
            if(full)new Random(10+i).nextBytes(data);
            originals.put("a"+i,data);
        }
        byte[] large=new byte[8*PackedFiles.BLOCK+19];new Random(328).nextBytes(large);
        originals.put("b",large);
        List<CloudBatch.FileEntry> files=new ArrayList<>();
        originals.forEach((id,data)->files.add(new CloudBatch.FileEntry(id,id+".bin","application/octet-stream","",data.length,100)));
        CountDownLatch started=new CountDownLatch(4);
        for(int pass=0;pass<3;pass++){
            try(CloudLedger ledger=new CloudLedger(dir.resolve("window-ledger").toFile(),CAP,pass==0);
                CloudTransport transport=new CloudTransport("fixture",V,new S3Https("https://s3.fixture.test:"+port,
                    "us-east-1","fixture",V,"INERTTESTKEY",PackedFiles.text("synthetic-local-test"),null,
                    host->List.of(local),ssl.getSocketFactory(),trust,15,Instant::now),ledger,()->true,()->true)){
                CloudIndex index=new CloudIndex(V,seed,transport);
                PackedFiles packs=new PackedFiles(V,seed,transport);
                CloudMilestones high=CloudMilestones.admitted(dir.resolve("window-heads"),roster,pass==0);
                CloudWriter writer=new CloudWriter(dir.resolve("window-queue"),A,device,roster,seed,packs,index,high);
                CloudWriter.Result work;
                try{
                    work=writer.step(files,id->{
                        if(id.startsWith("a")){
                            started.countDown();
                            try{must(started.await(5,TimeUnit.SECONDS),"File transfers were serialized");}
                            catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new InterruptedIOException();}
                        }
                        return source(originals.get(id));
                    },64,8,()->true,()->true);
                }catch(IOException trouble){
                    if(pass!=0||!lost.get()||CloudTransport.temporaryFailure(trouble)!=CloudTransport.TemporaryFailure.SERVER)throw trouble;
                    must(saved.keySet().stream().noneMatch(k->k.contains("/catalog/")),"Partial head published");
                    continue;
                }
                must(pass>0&&work.complete&&work.verified.sequence==1&&work.verified.rows.size()==files.size(),"Wrong catalogue");
                must(saved.keySet().stream().filter(k->k.contains("/pack/")).count()==(full?6:3),"Missing or duplicate pack");
                must(saved.values().stream().mapToLong(data->BucketCost.objectBillableBytes(data.length)).sum()==ledger.accounted(),
                    "Duplicate reservation or uncharged object");
                if(pass==2)for(CloudIndex.Row row:work.verified.rows){
                    try(ByteArrayOutputStream restored=new ByteArrayOutputStream()){
                        packs.copyVerified(packs.decode(index.readDescriptor(row,()->true)),restored,()->true);
                        must(Arrays.equals(originals.get(row.id),restored.toByteArray()),"Cold restore differs");
                    }
                }
            }
        }
    }
}
