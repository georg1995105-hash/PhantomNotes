package pro.veor.notes.cloudlab;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import javax.net.ssl.*;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Real TLS and exact SigV4 shape against only a disposable local provider. */
public final class BundleS3HttpsTest {
    private static final String KEY="LOCALFIXTUREEXAMPLE", TOKEN="stage-c/local-fixture";
    private static final byte[] SECRET=text("OnlyAnInertSyntheticFixtureKey-NoProvider");
    private static final Instant CLOCK=Instant.parse("2025-01-02T03:04:05Z");
    private static final byte[] LEGACY=text("Synthetic old V1 ciphertext then a content digest");
    private static final String VAULT="00112233445566778899aabbccddeeff", OLD="space-v1/"+VAULT+"/blob/"+hex(hash(LEGACY));
    private static final String HOST=BundleS3Scope.HOST, BUCKET=BundleS3Scope.BUCKET;
    private static final byte[] NONE=new byte[0];

    private interface Checked {void run()throws Exception;}
    private static void require(boolean good,String reason){if(!good)throw new AssertionError(reason);}
    private static void deny(Checked call)throws Exception{
        try{call.run();throw new AssertionError("Unexpected transport success");}
        catch(IOException expected){
            String message=expected.getMessage();
            require(message!=null&&!message.contains(HOST)&&!message.contains(KEY)&&!message.contains("untrusted-from-server")
                &&expected.getCause()==null,"Error included raw request or response");
        }
    }
    private static final class Reply {
        final int status;
        final byte[] body;
        String ranges,secondRange,encoding,location;
        boolean chunked,duplicateLength;
        Runnable before,afterBody;
        Reply(int status,byte[] body){this.status=status;this.body=body;}
    }

    private static final class Server implements AutoCloseable {
        final HttpsServer local;
        final ExecutorService executor;
        final X509Certificate certificate;
        final Map<String,byte[]> objects=new LinkedHashMap<>();
        final List<String> operations=Collections.synchronizedList(new ArrayList<>());
        final AtomicReference<Throwable> handlerFailure=new AtomicReference<>();
        final AtomicReference<Reply> next=new AtomicReference<>();
        final AtomicBoolean failAcceptedRoot=new AtomicBoolean();
        final AtomicReference<String> concurrentWinner=new AtomicReference<>();
        final BundleS3Scope.Backend backend;
        final String authority;
        volatile String v2Prefix;
        Server(Path keystore)throws Exception{
            KeyStore store=load(keystore);certificate=(X509Certificate)store.getCertificate("fixture");
            KeyManagerFactory keys=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(store,password());
            SSLContext tls=SSLContext.getInstance("TLS");tls.init(keys.getKeyManagers(),null,new SecureRandom());
            local=HttpsServer.create(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127,0,0,1}),0),0);
            local.setHttpsConfigurator(new HttpsConfigurator(tls));
            executor=Executors.newCachedThreadPool();local.setExecutor(executor);
            byte[] identity=new byte[32];new SecureRandom().nextBytes(identity);
            backend=BundleS3Scope.backend(local.getAddress().getPort(),identity);
            authority=HOST+":"+local.getAddress().getPort();
            local.createContext("/",raw->handle((HttpsExchange)raw));local.start();
        }
        void arm(Reply response){require(next.compareAndSet(null,response),"Unconsumed response fixture");}
        int count(){return operations.size();}
        void clean(){
            require(next.get()==null&&concurrentWinner.get()==null&&handlerFailure.get()==null,
                "TLS receipt handler failed: "+handlerFailure.get());
        }
        private void handle(HttpsExchange req){
            try{
                require(req.getRemoteAddress().getAddress().isLoopbackAddress(),"not loopback");
                String path=req.getRequestURI().getRawPath(),method=req.getRequestMethod(),goal="/"+BUCKET+"/";
                require(req.getRequestURI().getRawQuery()==null&&path.startsWith(goal),"unexpected path or query");
                String address=path.substring(goal.length());
                require(OLD.equals(address)||v2Prefix!=null&&address.startsWith(v2Prefix)&&
                    address.substring(v2Prefix.length()).matches("(?:pack|table|head)/[0-9a-f]{64}"),"invalid format reached server");
                require(method.equals("GET")||method.equals("PUT"),"unexpected HTTP operation");
                Headers headers=req.getRequestHeaders();
                String range=headers.getFirst("Range");
                byte[] body;
                try(InputStream in=req.getRequestBody()){
                    ByteArrayOutputStream incoming=new ByteArrayOutputStream();byte[] part=new byte[4096];
                    for(int n;(n=in.read(part))!=-1;){require(incoming.size()+n<=1024*1024,"oversized request");incoming.write(part,0,n);}
                    body=incoming.toByteArray();
                }
                boolean writing=method.equals("PUT");
                require(writing?range==null&&"*".equals(headers.getFirst("If-None-Match"))&&address.endsWith(hex(hash(body))):
                    body.length==0&&headers.getFirst("If-None-Match")==null,"body/conditional create mismatch");
                require("identity".equals(headers.getFirst("Accept-Encoding"))&&headers.get("Host").size()==1,"unexpected HTTP headers");
                Map<String,String> proof=S3SigV4.sign(method,path,"",authority,BundleS3Scope.REGION,KEY,SECRET,TOKEN,range,writing?body:null,CLOCK);
                for(Map.Entry<String,String> header:proof.entrySet())
                    require(Collections.singletonList(header.getValue()).equals(headers.get(header.getKey())),"invalid wire auth: "+header.getKey());
                operations.add(method+" "+address+(range==null?"":" "+range));
                Reply reply=next.getAndSet(null);
                if(reply==null){
                    synchronized(objects){
                        byte[] stored=objects.get(address);
                        if(writing){
                            require(stored==null,"unexpected duplicate PUT reached real TLS");
                            String race=concurrentWinner.get();
                            if(address.equals(race)&&concurrentWinner.compareAndSet(race,null)){
                                // An independent same-content owner won after our GET404 but before this conditional create.
                                objects.put(address,body.clone());reply=new Reply(412,NONE);
                            }else{
                                objects.put(address,body);
                                reply=new Reply(address.contains("/head/")&&failAcceptedRoot.compareAndSet(true,false)?503:200,NONE);
                            }
                        }else if(stored==null)reply=new Reply(404,NONE);
                        else if(range==null)reply=new Reply(200,stored);
                        else{
                            String[] parts=range.substring("bytes=".length()).split("-");
                            int first=Integer.parseInt(parts[0]),end=Integer.parseInt(parts[1]);
                            require(first>=0&&end>=first&&end<stored.length,"range beyond stored object");
                            reply=new Reply(206,Arrays.copyOfRange(stored,first,end+1));
                            reply.ranges="bytes "+first+"-"+end+"/"+stored.length;
                        }
                    }
                }
                Headers response=req.getResponseHeaders();
                if(reply.ranges!=null)response.add("Content-Range",reply.ranges);
                if(reply.secondRange!=null)response.add("Content-Range",reply.secondRange);
                if(reply.encoding!=null)response.add("Content-Encoding",reply.encoding);
                if(reply.location!=null)response.add("Location",reply.location);
                if(reply.status==503)response.add("Retry-After","0");
                if(reply.duplicateLength){response.add("Content-Length",Integer.toString(reply.body.length));response.add("Content-Length","1");}
                if(reply.before!=null)reply.before.run();
                req.sendResponseHeaders(reply.status,reply.chunked?0:reply.body.length==0?-1:reply.body.length);
                if(reply.body.length>0)try(OutputStream out=req.getResponseBody()){
                    out.write(reply.body);
                    if(reply.afterBody!=null){out.flush();reply.afterBody.run();}
                }
            }catch(IOException canceled){/* Expected when the test closes blocked I/O. */}
            catch(Throwable failure){handlerFailure.compareAndSet(null,failure);}
            finally{req.close();}
        }
        @Override public void close(){local.stop(0);executor.shutdownNow();}
    }

    private static char[] password(){return "test-only-fixture-key".toCharArray();}
    private static KeyStore load(Path path)throws Exception{
        KeyStore ks=KeyStore.getInstance("PKCS12");
        try(InputStream in=Files.newInputStream(path)){ks.load(in,password());}
        return ks;
    }
    private static S3Https legacy(Server srv,boolean trusted)throws Exception{
        KeyStore store=KeyStore.getInstance(KeyStore.getDefaultType());store.load(null,null);
        if(trusted)store.setCertificateEntry("fixture",srv.certificate);
        TrustManagerFactory factory=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());factory.init(store);
        TrustManager[] trust=factory.getTrustManagers();SSLContext tls=SSLContext.getInstance("TLS");tls.init(null,trust,null);
        InetAddress loopback=InetAddress.getByAddress(new byte[]{127,0,0,1});
        return new S3Https("https://"+srv.authority,BundleS3Scope.REGION,BUCKET,VAULT,KEY,SECRET,TOKEN,
            name->Collections.singletonList(loopback),tls.getSocketFactory(),(X509TrustManager)trust[0],8,()->CLOCK);
    }
    private static BundleS3Gateway.Reader reader(Server server,BundleRangesV2Test.TlsBundle b,X509Certificate cert,BooleanSupplier live)throws IOException{
        return BundleS3Gateway.readFixture(server.backend,b.admission,KEY,SECRET,TOKEN,cert,8,()->CLOCK,live);
    }
    private static BundleS3Gateway.Writer writer(Server server,BundleRangesV2Test.TlsBundle b,BooleanSupplier canWrite)throws IOException{
        return BundleS3Gateway.writeFixture(server.backend,b.admission,KEY,SECRET,TOKEN,server.certificate,8,()->CLOCK,()->true,canWrite);
    }
    private static void scopedDenials(Server srv,BundleRangesV2Test.TlsBundle b,S3Https v1,BundleS3Gateway.Reader v2)throws Exception{
        int untouched=srv.count(),port=srv.local.getAddress().getPort();
        String suffix=b.pack.substring(b.pack.lastIndexOf('/')+1);
        String bad="/table/"+suffix;
        deny(()->v1.getBounded(BUCKET,b.pack,b.packLength));
        deny(()->v2.get(OLD,LEGACY.length));
        deny(()->v2.get("space-v1/"+VAULT+"/pack/"+suffix,b.packLength)); // same vault and same digest, only wrong protocol
        deny(()->v2.get(b.pack+bad,32*1024)); // both tags in one textual key
        deny(()->v2.get(b.admission.prefix+"table/%2e%2e/"+suffix,32*1024));
        deny(()->v2.get(b.admission.prefix+"head/"+suffix+"/",32*1024));
        deny(()->v2.get(b.admission.prefix.replace("/e1/","/e2/")+"head/"+suffix,32*1024));
        deny(()->v2.get(b.admission.prefix.replace("/"+b.admission.author.device+"/","/"+new String(new char[32]).replace('\0','f')+"/")+"head/"+suffix,32*1024));
        deny(()->v2.get(b.pack,b.packLength)); // reader cannot fetch a whole bundle
        deny(()->v2.exactRange(b.admission.prefix+"table/"+suffix,0,17,b.packLength));
        deny(()->v2.exactRange(b.pack,Long.MAX_VALUE,17,Long.MAX_VALUE));
        deny(()->v2.exactRange(b.pack,0,16,b.packLength));
        deny(()->v2.exactRange(b.pack,0,256*1024,256*1024));
        deny(()->BundleS3Gateway.readFixture(BundleS3Scope.backend(port,new byte[32]),b.admission,KEY,SECRET,TOKEN,
            srv.certificate,4,()->CLOCK,()->true));
        deny(()->BundleS3Gateway.readFixture(srv.backend,null,KEY,SECRET,TOKEN,srv.certificate,4,()->CLOCK,()->true));
        deny(()->reader(srv,b,srv.certificate,()->false));
        deny(()->writer(srv,b,()->false));
        BundleS3Scope mine=BundleS3Scope.readFixture(srv.backend,b.admission,()->true);
        BundleS3Scope other=BundleS3Scope.readFixture(srv.backend,b.admission,()->true);
        try(S3Https direct=S3Https.loopbackBundle(mine,KEY,SECRET,TOKEN,srv.certificate,4,()->CLOCK)){
            deny(()->direct.getBounded(BUCKET,OLD,LEGACY.length));
            deny(()->direct.listObjectsV2(BUCKET,"space-v1/"+VAULT+"/catalog/"+hex(hash(LEGACY))+"/",null,10));
            deny(()->direct.rangeBundle(other.address(b.pack),0,17,b.packLength));
            deny(()->direct.putBundle(mine.address(b.pack),new byte[128]));
        }
        AtomicBoolean writeLease=new AtomicBoolean(true);
        BundleS3Scope writing=BundleS3Scope.writeFixture(srv.backend,b.admission,()->true,writeLease::get);
        try(S3Https direct=S3Https.loopbackBundle(writing,KEY,SECRET,TOKEN,srv.certificate,4,()->CLOCK)){
            byte[] fake=new byte[50];String candidate=b.admission.prefix+"table/"+hex(hash(fake));writeLease.set(false);
            deny(()->direct.putBundle(writing.address(candidate),fake)); // cannot sidestep writer lease at raw API
        }
        require(srv.count()==untouched,"invalid scope/op/lease reached HTTP");
    }
    private static void httpDenials(Server srv,BundleRangesV2Test.TlsBundle b)throws Exception{
        String head=b.admission.prefix+"head/"+hex(hash(text("fresh-unseen")));
        try(BundleS3Gateway.Reader v2=reader(srv,b,srv.certificate,()->true)){
            int untouched=srv.count();
            require(v2.get(head,32*1024)==null&&srv.count()==untouched+1,"origin 404 did not mean absence");
            for(int status:new int[]{401,403,429,503}){
                srv.arm(new Reply(status,text("untrusted-from-server")));
                int prior=srv.count();
                try{v2.get(head,32*1024);throw new AssertionError("status mistaken for absence");}
                catch(S3Https.Status same){require(same.code==status,"Incorrect HTTP status");}
                require(srv.count()==prior+1,"HTTP auth/error resent request");
            }
            for(int code:new int[]{302,307})for(String location:Arrays.asList(
                    "https://"+srv.authority+"/never-follow","https://fake.s3.hf.co/never-follow","http://"+srv.authority+"/never-follow")){
                Reply redirect=new Reply(code,NONE);redirect.location=location;srv.arm(redirect);
                int prior=srv.count();deny(()->v2.get(head,32*1024));
                require(srv.count()==prior+1,"Redirect forwarded an authenticated request");
            }
            srv.arm(new Reply(200,new byte[32]));deny(()->v2.get(head,32*1024)); // incorrect content address
            int n=b.expectedFrameLength(),total=b.packLength;
            byte[] ciphertext;
            synchronized(srv.objects){ciphertext=Arrays.copyOf(srv.objects.get(b.pack),n);}
            String exact="bytes 0-"+(n-1)+"/"+total;
            for(String value:Arrays.asList(null,"bytes 1-"+n+"/"+total,"bytes 0-"+(n-2)+"/"+total,"bytes 0-"+(n-1)+"/"+(total+1))){
                Reply wrong=new Reply(206,ciphertext);wrong.ranges=value;srv.arm(wrong);
                deny(()->v2.exactRange(b.pack,0,n,total));
            }
            Reply duplicate=new Reply(206,ciphertext);duplicate.ranges=exact;duplicate.secondRange=exact;
            srv.arm(duplicate);deny(()->v2.exactRange(b.pack,0,n,total));
            Reply gzip=new Reply(206,ciphertext);gzip.ranges=exact;gzip.encoding="gzip";
            srv.arm(gzip);deny(()->v2.exactRange(b.pack,0,n,total));
            Reply repeatedLength=new Reply(206,ciphertext);repeatedLength.ranges=exact;repeatedLength.duplicateLength=true;repeatedLength.chunked=true;
            srv.arm(repeatedLength);deny(()->v2.exactRange(b.pack,0,n,total));
            for(int delta:new int[]{-1,1}){
                Reply wrong=new Reply(206,Arrays.copyOf(ciphertext,n+delta));wrong.ranges=exact;wrong.chunked=true;srv.arm(wrong);
                deny(()->v2.exactRange(b.pack,0,n,total));
            }
            srv.arm(new Reply(200,ciphertext));deny(()->v2.exactRange(b.pack,0,n,total));
            srv.arm(new Reply(404,NONE));deny(()->v2.exactRange(b.pack,0,n,total));
            require(Arrays.equals(ciphertext,v2.exactRange(b.pack,0,n,total)),"valid 206 rejected");
        }
    }

    private static void cancellation(Server srv,BundleRangesV2Test.TlsBundle b)throws Exception{
        int n=b.expectedFrameLength(),total=b.packLength;
        byte[] ciphertext;
        synchronized(srv.objects){ciphertext=Arrays.copyOf(srv.objects.get(b.pack),n);}
        String exact="bytes 0-"+(n-1)+"/"+total;
        AtomicBoolean live=new AtomicBoolean(true);
        BundleS3Scope directScope=BundleS3Scope.readFixture(srv.backend,b.admission,live::get);
        try(S3Https direct=S3Https.loopbackBundle(directScope,KEY,SECRET,TOKEN,srv.certificate,8,()->CLOCK)){
            // Send real chunks first. Revoke before the terminating chunk; the wire reader must not return the body.
            Reply revoked=new Reply(206,ciphertext);revoked.ranges=exact;revoked.chunked=true;revoked.afterBody=()->live.set(false);
            srv.arm(revoked);int before=srv.count();
            deny(()->direct.rangeBundle(directScope.address(b.pack),0,n,total));
            deny(()->direct.rangeBundle(directScope.address(b.pack),0,n,total));
            require(srv.count()==before+1,"previously revoked connection retried");
        }
        CountDownLatch sent=new CountDownLatch(1),release=new CountDownLatch(1);
        try(BundleS3Gateway.Reader v2=reader(srv,b,srv.certificate,()->true)){
            Reply blocked=new Reply(206,ciphertext);blocked.ranges=exact;
            blocked.before=()->{
                sent.countDown();
                try{require(release.await(5,TimeUnit.SECONDS),"cleanup stalled");}
                catch(InterruptedException stopped){Thread.currentThread().interrupt();}
            };
            srv.arm(blocked);
            CompletableFuture<Boolean> result=CompletableFuture.supplyAsync(()->{
                try{v2.exactRange(b.pack,0,n,total);return false;}
                catch(IOException canceled){return true;}
            });
            try{
                require(sent.await(3,TimeUnit.SECONDS),"client never reached blocked TLS");
                v2.close();
                require(result.get(2,TimeUnit.SECONDS),"close returned stale body");
            }finally{release.countDown();}
        }
    }

    public static void main(String[] args)throws Exception{
        Path root=Files.createDirectory(Paths.get(args[0]).resolve("gateway-fixture"));
        try(Server srv=new Server(Paths.get(args[1]));S3Https v1=legacy(srv,true)){
            BundleRangesV2Test.TlsBundle b=BundleRangesV2Test.tlsFixture(root.resolve("writer"),srv.backend.identity);
            srv.v2Prefix=b.admission.prefix;
            v1.putObject(BUCKET,OLD,LEGACY);
            require(Arrays.equals(v1.getBounded(BUCKET,OLD,LEGACY.length),LEGACY),"old V1 route broke before V2");
            try(BundleS3Gateway.Reader v2=reader(srv,b,srv.certificate,()->true)){scopedDenials(srv,b,v1,v2);}
            int first=srv.count();
            srv.failAcceptedRoot.set(true);
            try(BundleS3Gateway.Writer writer=writer(srv,b,()->true)){
                // The local server accepts the exact signed root but its reply
                // is ambiguous. Not 404, never an invitation to duplicate PUT.
                try{b.finish(writer);throw new AssertionError("ambiguous root was silently accepted");}
                catch(S3Https.Status error){require(error.code==503,"wrong accepted-root result");}
            }
            BundleWriteV2.Pin pin;
            try(BundleS3Gateway.Writer writer=writer(srv,b,()->true)){pin=b.finish(writer);}
            List<String> calls=new ArrayList<>(srv.operations.subList(first,srv.count()));
            require(calls.size()==11&&calls.stream().filter(s->s.startsWith("PUT ")).count()==3,
                "immutable evidence replay was not exact: "+calls);
            for(String kind:Arrays.asList("pack","table","head")){
                String put=calls.stream().filter(s->s.startsWith("PUT ")&&s.contains("/"+kind+"/")).findFirst().orElseThrow(AssertionError::new);
                int at=calls.indexOf(put);String get="GET "+put.substring(4);
                require(at>0&&calls.get(at-1).equals(get)&&calls.subList(at+1,calls.size()).contains(get),"missing exact positive independent readback");
            }
            int before=srv.count();
            try(BundleS3Gateway.Reader v2=reader(srv,b,srv.certificate,()->true)){b.verifySelected(pin,v2);}
            List<String> selected=new ArrayList<>(srv.operations.subList(before,srv.count()));
            require(selected.size()==3&&selected.get(2).equals("GET "+b.pack+" bytes=0-"+(b.expectedFrameLength()-1)),
                "cold read downloaded more than one exact frame");
            byte[] declaredRace=new byte[81];Arrays.fill(declaredRace,(byte)3);
            String candidate=b.admission.prefix+"table/"+hex(hash(declaredRace));
            int raceStart=srv.count();srv.concurrentWinner.set(candidate);
            try(BundleS3Gateway.Writer raw=writer(srv,b,()->true)){
                ImmutablePut.admit(candidate,declaredRace,raw::get,raw::putIfAbsent,()->true);
            }
            require(new ArrayList<>(srv.operations.subList(raceStart,srv.count())).equals(
                Arrays.asList("GET "+candidate,"PUT "+candidate,"GET "+candidate)),
                "conditional precondition recovery did not require a separate exact read");
            httpDenials(srv,b);cancellation(srv,b);
            int after=srv.count();
            X509Certificate alien=(X509Certificate)load(Paths.get(args[2])).getCertificate("fixture");
            try(BundleS3Gateway.Reader untrusted=reader(srv,b,alien,()->true)){
                deny(()->untrusted.get(b.admission.prefix+"head/"+pin.hash,32*1024));
            }
            require(srv.count()==after,"untrusted TLS passed auth to server");
            require(Arrays.equals(v1.getBounded(BUCKET,OLD,LEGACY.length),LEGACY),"old V1 route broke after V2");
            srv.clean();
        }
        try(Server wrong=new Server(Paths.get(args[3]))){
            BundleRangesV2Test.TlsBundle b=BundleRangesV2Test.tlsFixture(root.resolve("wrong-san"),wrong.backend.identity);
            try(BundleS3Gateway.Reader client=reader(wrong,b,wrong.certificate,()->true)){
                deny(()->client.get(b.admission.prefix+"head/"+hex(hash(text("must not send"))),32*1024));
            }
            require(wrong.count()==0,"wrong trusted SAN got credentials");
            wrong.clean();
        }
        System.out.println("PASS Stage C: scoped HTTPS V2, conditional signed PUT + positive exact recovery, bounded cold Range, deny cross-format, bad trust/SAN, cancel; V1 before/after");
    }
}
