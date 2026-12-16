package pro.veor.notes.cloudlab;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.UnknownHostException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.net.SocketFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.X509TrustManager;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import pro.veor.notes.cloudlab.CloudDiagnostic.Stage;
import pro.veor.notes.cloudlab.CloudDiagnostic.Target;
import pro.veor.notes.cloudlab.CloudTransport.TimeoutRequest;

final class CloudDiagnosticTest {
    private static final String S3="test-fixture.s3.hf.co", CDN="test-fixture.xethub.hf.co";
    private static final String BUCKET="private-fixture", VID="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String SECRET="inert-fixture-secret-for-tests";
    private static final String SIGNED_URL="https://"+CDN+"/private-fixture-path?secret=synthetic-token";
    private static final byte[] PAYLOAD=new byte[20*1024];
    private static final String PACK="space-v1/"+VID+"/pack/"+S3SigV4.sha256(PAYLOAD);

    private static void must(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    private static CloudDiagnostic.Sample sample(IOException e,Target target,Stage stage,TimeoutRequest operation,int http){
        CloudDiagnostic.Sample s=CloudTransport.requestDiagnostic(e);
        must(s!=null,"missing diagnostic");
        must(s.target==target&&s.stage==stage&&s.operation==operation&&s.http==http,
            "wrong diagnostic "+s.target+"/"+s.stage+"/"+s.operation+"/"+s.http);
        must(e.getCause()==null&&!e.getMessage().contains(SECRET)&&!e.getMessage().contains(CDN)
            &&!e.getMessage().contains(PACK)&&!e.getMessage().contains("synthetic-token"),"private request escaped");
        return s;
    }

    private static SocketFactory remap(InetAddress local,int port){
        return new SocketFactory(){
            @Override public Socket createSocket(){
                return new Socket(){
                    @Override public void connect(SocketAddress endpoint,int timeout)throws IOException{
                        must(((InetSocketAddress)endpoint).getAddress().equals(local),"external connect blocked");
                        super.connect(new InetSocketAddress(local,port),timeout);
                    }
                };
            }
            @Override public Socket createSocket(String ignored,int p){throw new AssertionError("Unexpected route");}
            @Override public Socket createSocket(String ignored,int p,InetAddress local,int lp){throw new AssertionError("Unexpected route");}
            @Override public Socket createSocket(InetAddress host,int p){throw new AssertionError("Unexpected route");}
            @Override public Socket createSocket(InetAddress host,int p,InetAddress local,int lp){throw new AssertionError("Unexpected route");}
        };
    }

    // Reuse the production client and constructor, injecting only the socket
    // entry point from this test. Original Host, DNS gating, TLS and redirect
    // validation remain intact. Every connection goes to the loopback fixture.
    private static S3Https api(InetAddress local,int port,Dns dns,SSLContext client,
            X509TrustManager trust,CloudDiagnostic watch)throws Exception{
        var build=S3Https.class.getDeclaredMethod("newClient",Dns.class,SocketFactory.class,
            SSLSocketFactory.class,X509TrustManager.class);
        build.setAccessible(true);
        var make=S3Https.class.getDeclaredConstructor(String.class,String.class,String.class,String.class,
            String.class,byte[].class,String.class,OkHttpClient.class,int.class,int.class,
            java.util.function.Supplier.class);
        make.setAccessible(true);
        OkHttpClient connector=(OkHttpClient)build.invoke(null,dns,remap(local,port),client.getSocketFactory(),trust);
        S3Https result=make.newInstance("https://"+S3+"/",HfScope.REGION,BUCKET,VID,"FAKEKEYDIAGNOSTIC",
            SECRET.getBytes(java.nio.charset.StandardCharsets.US_ASCII),null,connector,3,3,
            (java.util.function.Supplier<Instant>)Instant::now);
        result.observe(watch);
        return result;
    }

    private static void reply(HttpsExchange x,int status)throws IOException{x.sendResponseHeaders(status,-1);}

    static void run(SSLContext server,SSLContext client,X509TrustManager trust,InetAddress local)throws Exception{
        for(var f:CloudDiagnostic.Sample.class.getDeclaredFields())
            must(f.getType().isPrimitive()||f.getType().isEnum(),"unbounded data in safe observation");
        CloudDiagnostic watch=new CloudDiagnostic();
        var pre=watch.start(TimeoutRequest.UPLOAD,true,CloudDiagnostic.ObjectKind.DATA);
        var other=watch.start(TimeoutRequest.LIST,false,CloudDiagnostic.ObjectKind.INDEX);
        must(watch.active().stage==Stage.BEFORE_REQUEST&&watch.active().operation==TimeoutRequest.UPLOAD,
            "pre-request wasn't exposed or was overwritten by a list");
        watch.finish(pre);
        must(watch.active().operation==TimeoutRequest.LIST,"active request lost");
        watch.finish(other);
        must(watch.active()==null,"finished request still counted");

        HttpsServer test=HttpsServer.create(new InetSocketAddress(local,0),0);
        test.setHttpsConfigurator(new HttpsConfigurator(server));
        ExecutorService workers=Executors.newCachedThreadPool(),reader=Executors.newSingleThreadExecutor();
        test.setExecutor(workers);
        var phase=new AtomicReference<>("malformed");
        var bad=new AtomicReference<Throwable>();
        var requests=new AtomicInteger();
        var committed=new AtomicReference<byte[]>();
        var half=new CountDownLatch(1);
        var finish=new CountDownLatch(1);
        test.createContext("/",raw->{
            HttpsExchange x=(HttpsExchange)raw;
            requests.incrementAndGet();
            try{
                String host=x.getRequestHeaders().getFirst("Host"),op=phase.get();
                if(S3.equals(host)){
                    must(x.getRequestHeaders().getFirst("Authorization")!=null,"unsigned gateway request");
                    if(op.startsWith("admit-")){
                        if("PUT".equals(x.getRequestMethod())){
                            byte[] body=x.getRequestBody().readAllBytes();
                            must(Arrays.equals(body,PAYLOAD)&&"*".equals(x.getRequestHeaders().getFirst("If-None-Match")),
                                "test write lost payload or protection");
                            if("admit-wrong".equals(op))body[0]^=1;
                            must(committed.compareAndSet(null,body),"duplicate PUT");
                            reply(x,"admit-peer".equals(op)?412:200);
                        }else{
                            must("GET".equals(x.getRequestMethod()),"unexpected probe verb");
                            byte[] body=committed.get();
                            if(body==null)reply(x,404);
                            else{
                                x.sendResponseHeaders(200,body.length);
                                x.getResponseBody().write(body);
                            }
                        }
                    }else if("put".equals(op)){
                        must("PUT".equals(x.getRequestMethod())&&Arrays.equals(x.getRequestBody().readAllBytes(),PAYLOAD),
                            "unexpected PUT data");
                        reply(x,503);
                    }else{
                        must("GET".equals(x.getRequestMethod()),"unexpected gateway verb");
                        x.getResponseHeaders().set("Location","malformed".equals(op)?"https://outside.test/private":SIGNED_URL);
                        reply(x,302);
                    }
                }else if(CDN.equals(host)){
                    must(x.getRequestHeaders().getFirst("Authorization")==null&&
                        x.getRequestURI().toASCIIString().equals("/private-fixture-path?secret=synthetic-token"),"unsafe redirect");
                    if("http".equals(op))reply(x,503);
                    else if("no-body".equals(op)){
                        x.sendResponseHeaders(200,PAYLOAD.length);
                        Thread.sleep(3700);
                    }else{
                        x.sendResponseHeaders(200,PAYLOAD.length);
                        var out=x.getResponseBody();
                        out.write(PAYLOAD,0,PAYLOAD.length/2);out.flush();half.countDown();
                        must(finish.await(4,TimeUnit.SECONDS),"client failed to observe active bytes");
                        out.write(PAYLOAD,PAYLOAD.length/2,PAYLOAD.length/2);
                    }
                }else throw new AssertionError("Unknown fixture host");
            }catch(Throwable failure){bad.compareAndSet(null,failure);}
            finally{x.close();}
        });
        test.start();
        int port=test.getAddress().getPort();
        Dns dns=host->{must(S3.equals(host)||CDN.equals(host),"external DNS blocked");return List.of(local);};
        try{
            try(S3Https api=api(local,port,dns,client,trust,watch)){
                try{api.getBounded(BUCKET,PACK,PAYLOAD.length);throw new AssertionError("malformed redirect accepted");}
                catch(IOException rejected){sample(rejected,Target.S3,Stage.REDIRECT,TimeoutRequest.VERIFY_PACK,0);}
                phase.set("http");
                try{api.getBounded(BUCKET,PACK,PAYLOAD.length);throw new AssertionError("HTTP 503 accepted");}
                catch(IOException rejected){sample(rejected,Target.CDN,Stage.RESPONSE,TimeoutRequest.VERIFY_PACK,503);}
                phase.set("put");
                try{api.putObject(BUCKET,PACK,PAYLOAD);throw new AssertionError("HTTP 503 accepted");}
                catch(IOException rejected){
                    must(sample(rejected,Target.S3,Stage.RESPONSE,TimeoutRequest.UPLOAD,503).bytes==PAYLOAD.length,
                        "sent body not attributed to PUT");
                }
                phase.set("partial");
                Future<byte[]> pending=reader.submit(()->api.getBounded(BUCKET,PACK,PAYLOAD.length));
                must(half.await(2,TimeUnit.SECONDS),"no partial read");
                long by=System.nanoTime()+TimeUnit.SECONDS.toNanos(1);
                boolean progress=false;
                while(System.nanoTime()<by){
                    var current=watch.active();
                    if(current!=null&&current.stage==Stage.RECEIVE&&current.target==Target.CDN&&
                        current.operation==TimeoutRequest.VERIFY_PACK&&current.bytes>=1024){progress=true;break;}
                    Thread.sleep(5);
                }
                must(progress,"active CDN readback byte progress missing");
                finish.countDown();
                must(Arrays.equals(pending.get(2,TimeUnit.SECONDS),PAYLOAD)&&watch.active()==null,
                    "observation altered payload or didn't clear");
                phase.set("no-body");
                try{api.getBounded(BUCKET,PACK,PAYLOAD.length);throw new AssertionError("CDN returned no body");}
                catch(IOException rejected){
                    must(sample(rejected,Target.CDN,Stage.RECEIVE,TimeoutRequest.VERIFY_PACK,0).bytes==0,
                        "empty readback advanced its counter");
                    must(CloudTransport.timeoutInfo(rejected).kind==CloudTransport.TimeoutKind.TOTAL_BUDGET,"wrong timeout category");
                }
            }finally{finish.countDown();}
            try(S3Https fail=api(local,port,host->{
                if(CDN.equals(host))throw new UnknownHostException("private-fixture-name");
                return dns.lookup(host);
            },client,trust,watch)){
                try{fail.getBounded(BUCKET,PACK,PAYLOAD.length);throw new AssertionError("CDN DNS accepted");}
                catch(IOException rejected){sample(rejected,Target.CDN,Stage.DNS,TimeoutRequest.VERIFY_PACK,0);}
            }
            try(S3Https fail=api(local,port,host->{throw new UnknownHostException("private-fixture-name");},client,trust,watch)){
                try{fail.putObject(BUCKET,PACK,PAYLOAD);throw new AssertionError("S3 DNS accepted");}
                catch(IOException rejected){
                    must(sample(rejected,Target.S3,Stage.DNS,TimeoutRequest.UPLOAD,0).bytes==0,"DNS failure showed sent bytes");
                }
            }
            SSLContext unknownTrust=SSLContext.getInstance("TLS");
            unknownTrust.init(null,null,null);
            try(S3Https fail=api(local,port,dns,unknownTrust,trust,watch)){
                try{fail.putObject(BUCKET,PACK,PAYLOAD);throw new AssertionError("untrusted TLS accepted");}
                catch(IOException rejected){sample(rejected,Target.S3,Stage.TLS,TimeoutRequest.UPLOAD,0);}
            }
            try(ServerSocket closed=new ServerSocket(0,1,local)){
                int refusedPort=closed.getLocalPort();closed.close();
                try(S3Https fail=api(local,refusedPort,dns,client,trust,watch)){
                    try{fail.putObject(BUCKET,PACK,PAYLOAD);throw new AssertionError("connection accepted");}
                    catch(IOException rejected){sample(rejected,Target.S3,Stage.CONNECT,TimeoutRequest.UPLOAD,0);}
                }
            }
            must(watch.active()==null&&bad.get()==null&&requests.get()==9,
                 "Unexpected extra network requests/fixture failure: "+requests.get()+"/"+bad.get());
            must(watch.verifiedCopyBytes()==0,"standalone transport bytes counted as confirmed writes");
            CloudDiagnostic confirms=new CloudDiagnostic();
            java.nio.file.Path ledgerPath=java.nio.file.Files.createTempFile("verified-copy-count",".log");
            java.nio.file.Files.delete(ledgerPath);
            try(CloudLedger ledger=new CloudLedger(ledgerPath.toFile(),1L<<30,true);
                CloudTransport transport=new CloudTransport(BUCKET,VID,api(local,port,dns,client,trust,confirms),
                    ledger,()->true,()->true)){
                phase.set("admit-exact");
                transport.admit(PACK,PAYLOAD,()->true);
                must(confirms.verifiedCopyBytes()==PAYLOAD.length,"confirmed ciphertext count missing");
                transport.admit(PACK,PAYLOAD,()->true);
                must(confirms.verifiedCopyBytes()==PAYLOAD.length,"existing object counted again");
                committed.set(null);phase.set("admit-wrong");
                try{
                    transport.admit(PACK,PAYLOAD,()->true);
                    throw new AssertionError("unverified bytes admitted");
                }catch(IOException expected){
                    must(confirms.verifiedCopyBytes()==PAYLOAD.length,"body with wrong hash counted");
                }
                committed.set(null);phase.set("admit-peer");
                transport.admit(PACK,PAYLOAD,()->true);
                must(confirms.verifiedCopyBytes()==PAYLOAD.length,"peer's confirmed object counted");
                must(bad.get()==null&&requests.get()==19,"observation changed the network protocol");
            }finally{java.nio.file.Files.deleteIfExists(ledgerPath);}
            must(CloudDiagnostic.classify("/fixture/space-v1/"+VID+"/catalog/no",false)==CloudDiagnostic.ObjectKind.INDEX
                &&CloudDiagnostic.classify("/fixture/space-v1/"+VID+"/meta/no",false)==CloudDiagnostic.ObjectKind.METADATA
                &&CloudDiagnostic.classify("/fixture/pack",false)==CloudDiagnostic.ObjectKind.OTHER,
                "catalog metadata stage classification");
        }finally{finish.countDown();test.stop(0);reader.shutdownNow();workers.shutdown();}
        System.out.println("PASS: before request; PUT DNS/connect/TLS with no payload, one-shot PUT response; S3→CDN redirect/DNS/HTTP, partial and silent readback, cleanup, closed data, exact confirmed ciphertext, and no existing/false/peer writes counted");
    }
}
