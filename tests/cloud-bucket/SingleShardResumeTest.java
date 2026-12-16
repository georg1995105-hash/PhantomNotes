package pro.veor.notes.cloudlab;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsServer;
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
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Real loopback HTTPS and the actual writer boundary. No provider or real file. */
final class SingleShardResumeTest {
    private static final String V="00112233445566778899aabbccddeeff",
        A="00000000000000000000000000000001", HOST="s3.fixture.test", BUCKET="private-fixture", REGION="ru-1";
    private static final byte[] RECOVERY=new byte[32], KEY=text("local-inactive-signed-fixture"), EMPTY=new byte[0];
    private static final String ACCESS="INERTFIXTUREACCESS";
    private static final long SHARE=64L*BLOCK;
    private static final Instant CLOCK=Instant.parse("2026-01-01T00:00:00Z");
    private static final CloudBatch.FileEntry OLD=new CloudBatch.FileEntry("z-old","old.bin","application/octet-stream","Data",32,1),
        NEW=new CloudBatch.FileEntry("a-new","new.bin","application/octet-stream","Data",BLOCK,2);
    private static final List<CloudBatch.FileEntry> BOTH=List.of(OLD,NEW);

    private static void must(boolean yes,String what){if(!yes)throw new AssertionError(what);}
    private static PackedFiles.Source source(String id){
        byte[] bytes=new byte[id.equals(OLD.id)?32:BLOCK];
        new Random(id.hashCode()).nextBytes(bytes);
        return new PackedFiles.Source(){
            public InputStream open(){return new ByteArrayInputStream(bytes);}
            public byte[] read(long offset,int count){return Arrays.copyOfRange(bytes,(int)offset,(int)offset+count);}
        };
    }

    private static final class Fixture implements AutoCloseable {
        final HttpsServer server;
        final ExecutorService executor=Executors.newCachedThreadPool();
        final SSLContext client;
        final X509TrustManager trust;
        final InetAddress local;
        final String authority;
        final Map<String,byte[]> saved=new ConcurrentHashMap<>();
        final Map<String,AtomicInteger> gets=new ConcurrentHashMap<>();
        final AtomicInteger lists=new AtomicInteger(),puts=new AtomicInteger(),oldPageReads=new AtomicInteger();
        final AtomicReference<Throwable> failed=new AtomicReference<>();
        volatile String oldPage;
        volatile AtomicBoolean closeAdmissionBeforeReply;
        Fixture(SSLContext tls,SSLContext client,X509TrustManager trust,InetAddress local)throws IOException{
            this.client=client;this.trust=trust;this.local=local;
            server=HttpsServer.create(new InetSocketAddress(local,0),0);
            authority=HOST+":"+server.getAddress().getPort();
            server.setHttpsConfigurator(new HttpsConfigurator(tls));server.setExecutor(executor);
            server.createContext("/",raw->handle((HttpsExchange)raw));server.start();
        }
        S3Https api(){
            return new S3Https("https://"+authority,REGION,BUCKET,V,ACCESS,KEY,null,
                host->{must(host.equals(HOST),"unexpected DNS target");return List.of(local);},
                client.getSocketFactory(),trust,10,()->CLOCK);
        }
        void handle(HttpsExchange x){
            try{
                must(x.getRemoteAddress().getAddress().isLoopbackAddress(),"unexpected external route");
                String verb=x.getRequestMethod(),url=x.getRequestURI().getRawPath(),query=x.getRequestURI().getRawQuery();
                String range=x.getRequestHeaders().getFirst("Range");boolean write=verb.equals("PUT");
                byte[] request=x.getRequestBody().readAllBytes();
                for(var signed:S3SigV4.sign(verb,url,query==null?"":query,authority,REGION,ACCESS,KEY,null,range,
                        write?request:null,CLOCK).entrySet())
                    must(signed.getValue().equals(x.getRequestHeaders().getFirst(signed.getKey())),"signature mismatch");
                if(query!=null){
                    must(verb.equals("GET")&&url.equals("/"+BUCKET)&&request.length==0,"invalid LIST");
                    String prefix=null;
                    for(String item:query.split("&"))if(item.startsWith("prefix="))
                        prefix=URLDecoder.decode(item.substring(7),java.nio.charset.StandardCharsets.UTF_8);
                    must(prefix!=null&&prefix.startsWith("space-v1/"+V+"/catalog/"),"bad list prefix");
                    StringBuilder xml=new StringBuilder("<ListBucketResult><Name>"+BUCKET+"</Name><Prefix>"+prefix+
                        "</Prefix><IsTruncated>false</IsTruncated>");
                    for(String key:new TreeSet<>(saved.keySet()))if(key.startsWith(prefix))
                        xml.append("<Contents><Key>").append(key).append("</Key></Contents>");
                    lists.incrementAndGet();
                    reply(x,200,text(xml.append("</ListBucketResult>").toString()));return;
                }
                must(url.startsWith("/"+BUCKET+"/space-v1/"+V+"/"),"escaped storage");
                String object=url.substring(BUCKET.length()+2);
                if(write){
                    must("*".equals(x.getRequestHeaders().getFirst("If-None-Match"))&&
                        object.endsWith(hex(hash(request)))&&saved.putIfAbsent(object,request)==null,"not an immutable create");
                    puts.incrementAndGet();reply(x,200,EMPTY);return;
                }
                must(verb.equals("GET")&&request.length==0,"bad read");
                gets.computeIfAbsent(object,ignored->new AtomicInteger()).incrementAndGet();
                byte[] found=saved.get(object);
                if(object.equals(oldPage)){
                    oldPageReads.incrementAndGet();
                    AtomicBoolean stop=closeAdmissionBeforeReply;
                    if(stop!=null)stop.set(false); // request was admitted, TLS and return remain live
                }
                if(found==null){must(range==null,"missing range");reply(x,404,EMPTY);return;}
                if(range==null){reply(x,200,found);return;}
                String[] pair=range.substring("bytes=".length()).split("-");
                int first=Integer.parseInt(pair[0]),last=Integer.parseInt(pair[1]);
                x.getResponseHeaders().set("Content-Range","bytes "+first+"-"+last+"/"+found.length);
                reply(x,206,Arrays.copyOfRange(found,first,last+1));
            }catch(Throwable bad){
                failed.compareAndSet(null,bad);
                try{reply(x,500,EMPTY);}catch(IOException ignored){}
            }finally{x.close();}
        }
        private void reply(HttpsExchange x,int status,byte[] content)throws IOException{
            x.sendResponseHeaders(status,content.length==0?-1:content.length);
            if(content.length>0)x.getResponseBody().write(content);
        }
        @Override public void close(){server.stop(0);executor.shutdown();}
    }

    private static CloudWriter.Result slice(Path path,Fixture server,CloudRoster.Verified trust,KeyPair signer,
            List<CloudBatch.FileEntry> files,BooleanSupplier admit)throws IOException{
        try(CloudLedger ledger=new CloudLedger(path.resolve("ledger.log").toFile(),SHARE,true);
            CloudTransport t=new CloudTransport(BUCKET,V,server.api(),ledger,()->true,admit,()->true)){
            CloudWriter w=new CloudWriter(path.resolve("queue"),A,signer,trust,RECOVERY,new PackedFiles(V,RECOVERY,t),
                new CloudIndex(V,RECOVERY,t),CloudMilestones.admitted(path.resolve("heads"),trust,true),
                false,false,false,false,false);
            return w.drain(files,SingleShardResumeTest::source,64,8,8,()->true,admit,(n,total)->{});
        }
    }

    @FunctionalInterface private interface Check{void run()throws IOException;}
    private static void deny(Check task)throws IOException {
        try{task.run();}catch(IOException denied){return;}
        throw new AssertionError("Invalid old root or receipt was accepted");
    }

    static void run(SSLContext tls,SSLContext client,X509TrustManager validator,InetAddress localhost,Path path)throws Exception{
        KeyPairGenerator kg=KeyPairGenerator.getInstance("EC");kg.initialize(256);
        KeyPair signer=kg.generateKeyPair(),owner=kg.generateKeyPair();
        CloudRoster.Member grant=new CloudRoster.Member(A,"A",signer.getPublic(),SHARE);
        CloudRoster.Verified trust=CloudRoster.verify(V,1,owner.getPublic(),CloudRoster.sign(V,1,SHARE,List.of(grant),owner.getPrivate()));
        try(Fixture server=new Fixture(tls,client,validator,localhost)){
            CloudWriter.Result seed=slice(path,server,trust,signer,List.of(OLD),()->true);
            must(seed.complete&&seed.verified.sequence==1&&seed.verified.rows.size()==1,"missing old root");
            String descriptor="/meta/"+seed.verified.rows.get(0).descriptor;
            server.oldPage=server.saved.keySet().stream().filter(k->k.contains("/meta/")&&!k.endsWith(descriptor))
                .findFirst().orElseThrow();
            int puts=server.puts.get();
            CloudOutbox queue=new CloudOutbox(path.resolve("queue"),V,A,RECOVERY);
            byte[] oldPage=server.saved.remove(server.oldPage);
            deny(()->slice(path,server,trust,signer,BOTH,()->true));
            must(!queue.has("replay-0")&&server.puts.get()==puts,"missing first page granted write");
            byte[] changed=oldPage.clone();changed[changed.length-1]^=1;server.saved.put(server.oldPage,changed);
            deny(()->slice(path,server,trust,signer,BOTH,()->true));
            server.saved.put(server.oldPage,oldPage);
            must(!queue.has("replay-0")&&server.puts.get()==puts,"changed first page granted write");
            AtomicBoolean start=new AtomicBoolean(true);
            server.closeAdmissionBeforeReply=start;
            try{slice(path,server,trust,signer,BOTH,start::get);throw new AssertionError("soft cutoff ignored");}
            catch(InterruptedIOException stopped){}
            server.closeAdmissionBeforeReply=null;
            byte[] exactReceipt=queue.load("replay-0");
            must(!start.get()&&exactReceipt!=null&&server.puts.get()==puts,"verified prior page lost on yield");
            int pageReads=server.oldPageReads.get();
            int beforeRevoked=server.lists.get();
            deny(()->slice(path,server,trust,signer,BOTH,()->false));
            must(server.lists.get()==beforeRevoked&&server.puts.get()==puts,"local receipt bypassed a revoked lease");

            String root=seed.verified.object;
            byte[] oldRoot=server.saved.get(root),changedRoot=oldRoot.clone();
            changedRoot[changedRoot.length-1]^=1;server.saved.put(root,changedRoot);
            deny(()->slice(path,server,trust,signer,BOTH,()->true));
            server.saved.put(root,oldRoot);
            must(server.puts.get()==puts&&server.oldPageReads.get()==pageReads,"valid receipt concealed a corrupt remote root");

            // A valid but different root for the very same writer/sequence must still fail closed.
            try(CloudTransport t=new CloudTransport(BUCKET,V,server.api(),null,()->true,()->false)){
                CloudIndex ix=new CloudIndex(V,RECOVERY,t);
                CloudIndex.Head trusted=ix.recoverOwn(A,signer,new CloudIndex.Checkpoint(seed.verified.sequence,seed.verified.object),()->true);
                CloudIndex.Row original=trusted.rows.get(0);
                CloudIndex.Commit fork=ix.stage(A,signer,1,List.of(),()->true);
                must(!fork.key.equals(root)&&original.id.equals(OLD.id),"fixture failed to create signed fork");
                server.saved.put(fork.key,fork.staged());
                deny(()->slice(path,server,trust,signer,BOTH,()->true));
                server.saved.remove(fork.key);
            }
            byte[] forged=exactReceipt.clone();forged[forged.length-1]^=1;queue.save("replay-0",forged);
            deny(()->slice(path,server,trust,signer,BOTH,()->true));
            queue.save("replay-0",exactReceipt);
            must(server.puts.get()==puts,"signed fork or forged receipt granted write");

            // Cold readers still require the page physically present. The writer
            // can reconstruct that exact already-pinned metadata from its receipt.
            server.saved.remove(server.oldPage);
            try(CloudTransport t=new CloudTransport(BUCKET,V,server.api(),null,()->true,()->false)){
                deny(()->new CloudIndex(V,RECOVERY,t).latest(A,signer.getPublic(),new CloudIndex.Checkpoint(seed.verified.sequence,seed.verified.object),()->true));
            }
            pageReads=server.oldPageReads.get();
            int listBefore=server.lists.get(),rootBefore=server.gets.get(root).get();
            CloudWriter.Result done=slice(path,server,trust,signer,BOTH,()->true);
            must(done.complete&&done.verified.sequence==2&&done.verified.rows.size()==2&&
                server.oldPageReads.get()==pageReads&&server.lists.get()>listBefore&&server.gets.get(root).get()>rootBefore,
                "starved again or skipped a fresh LIST/pinned root");
            must(server.puts.get()==puts+4&&!queue.has("replay-0"),"duplicate upload/root or stale receipt");
            Set<String> descriptors=new HashSet<>();
            for(CloudIndex.Row row:done.verified.rows)descriptors.add("/meta/"+row.descriptor);
            String newPage=server.saved.keySet().stream().filter(k->k.contains("/meta/")&&
                descriptors.stream().noneMatch(k::endsWith)).findFirst().orElseThrow();
            must(server.gets.get(newPage).get()>=2,"new root accepted without a fresh page readback");
            try(CloudTransport t=new CloudTransport(BUCKET,V,server.api(),null,()->true,()->false)){
                CloudIndex ix=new CloudIndex(V,RECOVERY,t);
                CloudIndex.Head cold=ix.latest(A,signer.getPublic(),null,()->true);
                must(cold.sequence==2,"cold reader did not see fresh root");
                try(CloudRoute file=CloudRoute.open(new PackedFiles(V,RECOVERY,t),ix,cold.rows.get(0),null,()->true)){
                    must(Arrays.equals(file.read(0,BLOCK),source(NEW.id).read(0,BLOCK)),"wrong new file bytes");
                }
            }
            must(server.failed.get()==null,"fixture failure");
            System.out.println("PASS: cold singleton catalogue yields once, resumes pinned signed page on next lease; fresh LIST/root, prior missing/corrupt, fork and forged receipt, unique PUT and exact 1 MiB cold read");
        }
    }
}
