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
import java.util.function.BooleanSupplier;
import javax.net.ssl.*;
import pro.veor.notes.BucketCost;

/** Separate bounded-lane candidate: real loopback TLS, no provider or user data. */
final class TinyBurstTest {
    private static final String V="00112233445566778899aabbccddeeff", A="00000000000000000000000000000001";
    private static final String BUCKET="private-fixture";
    private static final long CAP=64L<<20;
    private static final byte[] seed=new byte[32];
    private final Map<String,byte[]> saved=new ConcurrentHashMap<>();
    private final AtomicBoolean throttleNext=new AtomicBoolean(), throttled=new AtomicBoolean();
    private final AtomicInteger active=new AtomicInteger(), peak=new AtomicInteger();
    private final AtomicReference<Throwable> error=new AtomicReference<>();
    private static void must(boolean condition,String failure){if(!condition)throw new AssertionError(failure);}
    private static byte[] small(int i){
        byte[] b=new byte[64*1024];new Random(i).nextBytes(b);return b;
    }
    private void serve(HttpExchange x){
        peak.accumulateAndGet(active.incrementAndGet(),Math::max);
        try{
            String key=x.getRequestURI().getQuery()!=null?"":x.getRequestURI().getPath().substring(BUCKET.length()+2);
            byte[] data=null;
            int code=200;
            Thread.sleep(55);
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
                // Accept the body before a throttled response. A later wave
                // still has to verify it and must not overwrite/charge twice.
                if(throttleNext.compareAndSet(true,false)){throttled.set(true);code=429;}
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
        finally{active.decrementAndGet();x.close();}
    }
    private static PackedFiles.Source source(byte[] b){
        return new PackedFiles.Source(){
            public byte[] read(long pos,int n){return Arrays.copyOfRange(b,(int)pos,(int)pos+n);}
            public InputStream open(){return new ByteArrayInputStream(b);}
        };
    }
    static void run(SSLContext service,SSLContext client,X509TrustManager trust,InetAddress local,Path dir)throws Exception{
        var test=new TinyBurstTest();
        var pool=Executors.newFixedThreadPool(8);
        var server=HttpsServer.create(new InetSocketAddress(local,0),0);
        try{
            server.setHttpsConfigurator(new HttpsConfigurator(service));server.setExecutor(pool);
            server.createContext("/"+BUCKET,test::serve);server.start();
            test.check(client,trust,local,server.getAddress().getPort(),dir);
        }finally{server.stop(0);pool.shutdownNow();}
        if(test.error.get()!=null)throw new AssertionError(test.error.get());
    }
    private void check(SSLContext ssl,X509TrustManager trust,InetAddress local,int port,Path dir)throws Exception{
        var keys=KeyPairGenerator.getInstance("EC");keys.initialize(256);
        KeyPair owner=keys.generateKeyPair(),device=keys.generateKeyPair();
        var roster=CloudRoster.verify(V,1,owner.getPublic(),CloudRoster.sign(V,1,CAP,
            List.of(new CloudRoster.Member(A,"Phone",device.getPublic(),CAP)),owner.getPrivate()));
        var files=new ArrayList<CloudBatch.FileEntry>();
        var originals=new HashMap<String,byte[]>();
        for(int i=0;i<32;i++){
            // First 16 are distinct to verify eight truly concurrent lanes.
            // Shared keys later must remain deduplicated and charged once.
            String id=String.format(Locale.ROOT,"i%04d",i);
            byte[] b=small(i<16?i:i/4+16);
            originals.put(id,b);
            files.add(new CloudBatch.FileEntry(id,id+".bin","application/octet-stream","",b.length,42));
        }
        try(S3Https api=client(ssl,trust,local,port)){
            byte[] big=new byte[S3Https.TINY_PAYLOAD_MAX+1];var prefix="space-v1/"+V+"/pack/";
            int before=peak.get();
            try{api.putObject(BUCKET,prefix+S3SigV4.sha256(big),big,true);throw new AssertionError("oversized tiny PUT");}
            catch(IOException expected){must(expected.getMessage().contains("bounds"),"wrong cap error");}
            try{api.getBounded(BUCKET,prefix+S3SigV4.sha256(big),big.length,true);throw new AssertionError("oversized tiny GET");}
            catch(IOException expected){must(expected.getMessage().contains("bounds"),"wrong cap error");}
            must(peak.get()==before&&saved.isEmpty(),"tiny cap went on wire");
        }
        AtomicBoolean valid=new AtomicBoolean(true);
        var canceled=Files.createTempDirectory(dir,"tiny-cancel-");
        try{
            work(canceled,roster,device,client(ssl,trust,local,port),files,originals,true,valid::get,
                (checked,total)->{if(checked==8)valid.set(false);});
            throw new AssertionError("invalid wave after revocation");
        }catch(InterruptedIOException stopped){
            must(!valid.get()&&peak.get()==4&&saved.size()==16&&roots()==0,"revocation started an extra wave");
        }
        saved.clear();peak.set(0);
        var fault=Files.createTempDirectory(dir,"tiny-throttle-");
        var maxima=new ArrayList<Integer>();
        try{
            work(fault,roster,device,client(ssl,trust,local,port),files,originals,true,()->true,
                (checked,total)->{maxima.add(peak.get());if(checked==8)throttleNext.set(true);});
            throw new AssertionError("missing throttled reply");
        }catch(S3Https.Status expected){
            must(expected.code==429&&throttled.get()&&roots()==0&&maxima.equals(List.of(1,4,4)),"early burst or false commit");
        }
        peak.set(0);
        var resumed=work(fault,roster,device,client(ssl,trust,local,port),files,originals,false,()->true,(n,total)->{});
        must(resumed.complete&&resumed.checked==32&&peak.get()==4&&roots()==1,"cooldown or recovery failed");
        try(var t=new CloudTransport(BUCKET,V,client(ssl,trust,local,port),null,()->true,()->false)){
            var packs=new PackedFiles(V,seed,t);var ix=new CloudIndex(V,seed,t);
            var head=ix.latest(A,device.getPublic(),null,()->true);
            for(CloudIndex.Row row:head.rows)try(var view=CloudRoute.open(packs,ix,row,null,()->true)){
                must(Arrays.equals(view.read(0,65536),originals.get(row.id)),"cold range differs");
            }
        }
        saved.clear();peak.set(0);
        var cold=Files.createTempDirectory(dir,"tiny-cold-");
        var progress=new ArrayList<Integer>();
        var report=work(cold,roster,device,client(ssl,trust,local,port),files,originals,true,()->true,(n,total)->progress.add(n));
        must(report.complete&&peak.get()==8&&progress.equals(List.of(0,4,8,16,24,32))&&roots()==1,"missing bounded adaptive window");
        System.out.println("PASS: optional 4→8 only after two healthy tiny waves, body caps, revoke zero additional writes, 429 after PUT, cooldown 4, no duplicate billing/write, exact cold bytes");
    }
    private long roots(){return saved.keySet().stream().filter(k->k.contains("/catalog/")).count();}
    private static S3Https client(SSLContext ssl,X509TrustManager trust,InetAddress local,int port){
        return new S3Https("https://s3.fixture.test:"+port,"us-east-1",BUCKET,V,"INERTTESTKEY",PackedFiles.text("synthetic-local-test"),
            null,name->List.of(local),ssl.getSocketFactory(),trust,12,Instant::now);
    }
    private CloudWriter.Result work(Path dir,CloudRoster.Verified trust,KeyPair signer,S3Https api,List<CloudBatch.FileEntry> files,
          Map<String,byte[]> originals,boolean enable,BooleanSupplier live,CloudWriter.Reports reports)throws IOException{
        try(CloudLedger ledger=new CloudLedger(dir.resolve("budget").toFile(),CAP,true);
            CloudTransport t=new CloudTransport(BUCKET,V,api,ledger,live,live)){
            var packs=new PackedFiles(V,seed,t);var ix=new CloudIndex(V,seed,t);
            var high=CloudMilestones.admitted(dir.resolve("heads"),trust,true);
            var writer=new CloudWriter(dir.resolve("queue"),A,signer,trust,seed,packs,ix,high,false,true,false,enable);
            var out=writer.step(files,id->source(originals.get(id)),64,8,live,live,reports);
            must(saved.values().stream().mapToLong(body->BucketCost.objectBillableBytes(body.length)).sum()==ledger.accounted(),
                "Duplicate billing or upload not journaled");
            return out;
        }
    }
}
