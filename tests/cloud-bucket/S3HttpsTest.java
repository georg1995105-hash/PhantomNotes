package pro.veor.notes.cloudlab;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/** Only localhost and ephemeral, generated TLS credentials. No provider account. */
public final class S3HttpsTest {
    private static final String ID="AKIAIOSFODNN7EXAMPLE";
    // Public, inert AWS sample secret; not a provider credential.
    private static final byte[] SECRET=bytes("wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY");
    private static final String HOST="s3.fixture.test", REGION="ru-central-1", BUCKET="private-fixture";
    private static final String VID=repeat("a",32), NS="space-v1/"+VID+"/";
    private static final String PREFIX=NS+"catalog/"+repeat("b",64)+"/";
    private static final Instant CLOCK=Instant.parse("2013-05-24T00:00:00Z");
    private static final String CURSOR="a/= +&%♥", KEY1=PREFIX+repeat("0",18)+"1-"+repeat("f",64);
    private static final byte[] SEALED=bytes("immutable ciphertext test fixture, no real contents");
    private static final String BLOB=NS+"blob/"+S3SigV4.sha256(SEALED);
    private static final String LIST_XML="http://s3.amazonaws.com/doc/2006-03-01/";
    private static String authority;
    private static final AtomicInteger count=new AtomicInteger();
    private static final AtomicReference<Operation> expectation=new AtomicReference<>();
    private static final AtomicReference<Throwable> handlerFailure=new AtomicReference<>();

    private static final class Operation {
        final String method,target,range;
        final int code;
        final byte[] body;
        byte[] upload=SEALED;
        String contentRange,encoding,location;
        boolean chunked,linger,closeConnection;
        Operation(String method,String target,String range,int code,byte[] body){
            this.method=method;this.target=target;this.range=range;this.code=code;this.body=body;
        }
    }

    private static final byte[] bytes(String s){return s.getBytes(StandardCharsets.UTF_8);}
    private static String repeat(String c,int n){return String.join("",Collections.nCopies(n,c));}
    private static void check(boolean yes,String reason){if(!yes)throw new AssertionError(reason);}
    private interface Test{void run()throws Exception;}
    private static void reject(Test test,String kind)throws Exception{
        try{test.run();throw new AssertionError("Unexpected success: "+kind);}
        catch(IOException redacted){
            String message=redacted.getMessage();
            check(message!=null&&!message.contains(HOST)&&!message.contains(BUCKET)&&!message.contains(ID)
                &&!message.contains("secret-untrusted")&&redacted.getCause()==null,"exposed request or untrusted error");
        }
    }
    private static void credentialsInvalid(String endpoint){
        try(S3Https ignored=new S3Https(endpoint,REGION,BUCKET,VID,ID,SECRET,null)){
            throw new AssertionError("Accepted invalid HTTPS origin");
        }catch(IllegalArgumentException expected){}
    }
    private static void fixture(HttpsExchange req){
        try{
            count.incrementAndGet();
            Operation job=expectation.getAndSet(null);
            check(job!=null,"Unexpected follow-up/retry");
            check(req.getRequestMethod().equals(job.method)&&req.getRequestURI().toASCIIString().equals(job.target),"wrong wire target");
            check(req.getRequestHeaders().getFirst("Accept-Encoding").equals("identity"),"implicit decompressor");
            check(req.getRequestHeaders().getFirst("Host").equals(authority),"wire authority mismatch");
            byte[] incoming;
            try(InputStream in=req.getRequestBody()){incoming=readAll(in);}
            byte[] payload=job.method.equals("PUT")?incoming:null;
            if(payload!=null){
                check(Arrays.equals(job.upload,payload),"PUT was not staged");
                check("*".equals(req.getRequestHeaders().getFirst("If-None-Match"))&&
                    req.getRequestHeaders().getFirst("Authorization").contains("host;if-none-match;"),"unsigned overwrite");
            }
            else check(incoming.length==0,"unexpected GET payload");
            String path=req.getRequestURI().getRawPath(),query=req.getRequestURI().getRawQuery();
            Map<String,String> headers=S3SigV4.sign(job.method,path,query==null?"":query,authority,REGION,ID,SECRET,
                    "test/session+token",job.range,payload,CLOCK);
            for(Map.Entry<String,String> h:headers.entrySet())check(h.getValue().equals(req.getRequestHeaders().getFirst(h.getKey())),"wrong "+h.getKey());
            Headers response=req.getResponseHeaders();
            if(job.contentRange!=null)response.set("Content-Range",job.contentRange);
            if(job.encoding!=null)response.set("Content-Encoding",job.encoding);
            if(job.location!=null)response.set("Location",job.location);
            if(job.code==503)response.set("Retry-After","0");
            if(job.closeConnection)response.set("Connection","close");
            if(job.linger)TimeUnit.SECONDS.sleep(3);
            req.sendResponseHeaders(job.code,job.chunked?0:job.body.length==0?-1:job.body.length);
            if(job.body.length>0)try(OutputStream out=req.getResponseBody()){out.write(job.body);}
        }catch(IOException e){/* Expected when the bounded reader closes early. */}
        catch(Throwable failure){handlerFailure.compareAndSet(null,failure);}
        finally{req.close();}
    }
    private static byte[] readAll(InputStream in)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] buf=new byte[4096];
        for(int n;(n=in.read(buf))>=0;)out.write(buf,0,n);
        return out.toByteArray();
    }
    private static void arm(Operation operation){
        check(handlerFailure.get()==null,"Fixture failed: "+handlerFailure.get());
        check(expectation.compareAndSet(null,operation),"Unused expected request");
    }
    private static String object(){return "/"+BUCKET+"/"+BLOB;}
    private static Operation list(String continuation,String content){
        String query=(continuation==null?"":"continuation-token=a%2F%3D%20%2B%26%25%E2%99%A5&")
                +"list-type=2&max-keys=7&prefix=space-v1%2F"+VID+"%2Fcatalog%2F"+repeat("b",64)+"%2F";
        return new Operation("GET","/"+BUCKET+"?"+query,null,200,bytes(content));
    }
    private static String listXml(String interior){
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListBucketResult xmlns=\""+LIST_XML+"\">"
            +"<Name>"+BUCKET+"</Name><Prefix>"+PREFIX+"</Prefix>"+interior+"</ListBucketResult>";
    }
    private static void vectors(){
        Map<String,String> vector=S3SigV4.sign("GET","/test.txt","","examplebucket.s3.amazonaws.com","us-east-1",
                ID,SECRET,null,"bytes=0-9",null,CLOCK);
        check(vector.get("Authorization").endsWith(
                "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date, Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41"),
                "AWS published signature vector mismatch");
        check(S3SigV4.encode("/a b/$+%/?~汉",true).equals("/a%20b/%24%2B%25/%3F~%E6%B1%89"),"AWS URI byte escaping");
        Map<String,String> order=new HashMap<>();
        order.put("a","x");order.put("ü","√");order.put("!","!");
        check(S3SigV4.query(order).equals("%21=%21&%C3%BC=%E2%88%9A&a=x"),"encoded sort order");
    }

    private static void lateLease(S3Https api)throws Exception{
        // At entry the locally admitted slice is live; expire it when a
        // successful GET returns or when a PUT reservation has been fsynced.
        AtomicInteger checks=new AtomicInteger();
        CloudTransport transport=new CloudTransport(BUCKET,VID,api,null,()->checks.getAndIncrement()==0,()->false);
        int before=count.get();
        arm(new Operation("GET",object(),null,200,SEALED));
        try{transport.get(BLOB,SEALED.length);throw new AssertionError("late response escaped a stopped lease");}
        catch(InterruptedIOException stopped){check(count.get()==before+1,"late yield happened before GET");}
        checks.set(0);
        arm(new Operation("GET",object(),null,403,bytes("secret-untrusted")));
        try{transport.get(BLOB,SEALED.length);throw new AssertionError("provider denial suppressed");}
        catch(IOException denied){check(CloudTransport.invalidAccess(denied),"provider denial mistaken for lease pause");}
        checks.set(0);
        arm(new Operation("GET",object(),null,503,bytes("secret-untrusted")));
        try{transport.get(BLOB,SEALED.length);throw new AssertionError("provider error suppressed");}
        catch(IOException denied){check(CloudTransport.temporaryFailure(denied)==CloudTransport.TemporaryFailure.SERVER,
            "provider error mistaken for lease pause");}
        java.nio.file.Path journal=Files.createTempFile("notes-lease-quota-",".log");
        Files.delete(journal);
        try(CloudLedger budget=new CloudLedger(journal.toFile(),512*1024,true)){
            checks.set(0);before=count.get();
            CloudTransport writing=new CloudTransport(BUCKET,VID,api,budget,()->checks.getAndIncrement()==0,()->true);
            try{writing.put(BLOB,SEALED);throw new AssertionError("PUT passed a stopped lease");}
            catch(InterruptedIOException stopped){
                check(count.get()==before&&budget.accounted()>0,"lease pause sent bytes or discarded reservation");
            }
        }finally{Files.deleteIfExists(journal);}
        System.out.println("PASS: soft lease loss after verified GET or reserved PUT is a pause; actual HTTP errors stay errors");
    }
    private static void tests(S3Https api)throws Exception{
        check("https://fixture-name.s3.hf.co/".equals(HfScope.origin("fixture-name")),"namespace");
        okhttp3.Request cdn=HfScope.download("https://cas-bridge.xethub.hf.co/path?part=1%2F2","bytes=1-2");
        check(cdn.headers().size()==2&&"bytes=1-2".equals(cdn.header("Range"))&&cdn.header("Authorization")==null&&
              cdn.header("x-amz-security-token")==null&&cdn.header("Cookie")==null,"credential forwarding");
        for(String bad:new String[]{"https://abc.hf.co.example.org/a","http://example.hf.co/a","https://abc@hf.co/a",
            "https://abc.hf.co:9443/a","https://hf.co/a#fragment","https://unrelated.example.org/",
            "https://hf.co/../evil","//hf.co/resource","https://abc.hf.co/a\\b"})
            reject(()->HfScope.download(bad,null),"unsafe CDN redirect");
        int untouched=count.get();
        reject(()->api.getObject("other",BLOB),"other bucket");
        reject(()->api.getObject(BUCKET,NS+"blob/../"+repeat("1",64)),"escaping key");
        reject(()->api.getObject(BUCKET,NS+"blob/%2E%2E/"+repeat("1",64)),"escaped escaping key");
        reject(()->api.putObject(BUCKET,BLOB,new byte[38]),"mismatched staged digest");
        byte[] emptyFrame=new byte[PackedFiles.TAG];
        reject(()->api.putObject(BUCKET,NS+"pack/"+S3SigV4.sha256(emptyFrame),emptyFrame),"tag without a plaintext byte");
        byte[] oneByteFrame=new byte[PackedFiles.TAG+1];
        reject(()->api.putObject(BUCKET,NS+"blob/"+S3SigV4.sha256(oneByteFrame),oneByteFrame),"ordinary object still requires nonce");
        reject(()->api.listObjectsV2(BUCKET,NS,null,12),"unbounded namespace list");
        reject(()->api.getRange(BUCKET,BLOB,Long.MAX_VALUE,100,Long.MAX_VALUE),"overflow range");
        check(count.get()==untouched,"invalid operation reached network");
        String shortPack=NS+"pack/"+S3SigV4.sha256(oneByteFrame);
        Operation tinyUpload=new Operation("PUT","/"+BUCKET+"/"+shortPack,null,200,new byte[0]);
        tinyUpload.upload=oneByteFrame;
        arm(tinyUpload);
        api.putObject(BUCKET,shortPack,oneByteFrame);
        arm(new Operation("PUT",object(),null,200,new byte[0]));
        api.putObject(BUCKET,BLOB,SEALED);
        arm(new Operation("GET",object(),null,200,SEALED));
        check(Arrays.equals(SEALED,readAll(api.getObject(BUCKET,BLOB))),"wrong object");
        Operation range=new Operation("GET",object(),"bytes=2-6",206,Arrays.copyOfRange(SEALED,2,7));
        range.contentRange="bytes 2-6/"+SEALED.length;
        arm(range);
        check(Arrays.equals(range.body,api.getRange(BUCKET,BLOB,2,5,SEALED.length)),"range body");
        range.contentRange="bytes 1-5/"+SEALED.length;arm(range);
        reject(()->api.getRange(BUCKET,BLOB,2,5,SEALED.length),"wrong offset");
        range.contentRange="bytes 2-6/900";arm(range);
        reject(()->api.getRange(BUCKET,BLOB,2,5,SEALED.length),"wrong total");
        Operation shortBody=new Operation("GET",object(),"bytes=2-6",206,new byte[]{1,2});
        shortBody.contentRange="bytes 2-6/"+SEALED.length;shortBody.chunked=true;arm(shortBody);
        reject(()->api.getRange(BUCKET,BLOB,2,5,SEALED.length),"wrong chunked length");
        arm(new Operation("GET",object(),"bytes=2-6",200,SEALED));
        reject(()->api.getRange(BUCKET,BLOB,2,5,SEALED.length),"200 not 206");

        arm(list(null,listXml("<NextContinuationToken>a/= +&amp;%♥</NextContinuationToken><IsTruncated>true</IsTruncated>"
            +"<Contents><Key>"+KEY1+"</Key><Size>12</Size></Contents>")));
        S3Store.Page page=api.listObjectsV2(BUCKET,PREFIX,null,7);
        check(page.truncated&&CURSOR.equals(page.next)&&page.keys.equals(Collections.singletonList(KEY1)),"LIST continuation");
        arm(list(CURSOR,listXml("<IsTruncated>false</IsTruncated>")));
        page=api.listObjectsV2(BUCKET,PREFIX,page.next,7);
        check(!page.truncated&&page.next==null&&page.keys.isEmpty(),"LIST next page");

        String one=list(null,"").target.replace("max-keys=7","max-keys=1");
        arm(new Operation("GET",one,null,200,bytes(listXml("<IsTruncated>false</IsTruncated>"))));
        check(api.listObjectsV2(BUCKET,PREFIX,null,1).keys.isEmpty(),"Empty writer denied");
        for(int code:new int[]{401,403,408,429,503,422}){
            arm(new Operation("GET",one,null,code,bytes("secret-untrusted")));
            try{api.listObjectsV2(BUCKET,PREFIX,null,1);throw new AssertionError("Reused cached admission");}
            catch(IOException denied){
                check(CloudTransport.invalidAccess(denied)==(code==401||code==403),"Revocation confused with outage");
                CloudTransport.TemporaryFailure reason=CloudTransport.temporaryFailure(denied);
                check(reason==(code==429?CloudTransport.TemporaryFailure.THROTTLED:
                    code==503?CloudTransport.TemporaryFailure.SERVER:code==408?CloudTransport.TemporaryFailure.TIMEOUT:
                    code==422?CloudTransport.TemporaryFailure.HTTP_REJECTED:null),"Wrong S3 diagnostic category");
                check(denied.getCause()==null&&!denied.getMessage().contains("secret-untrusted"),"S3 response leaked");
            }
        }
        List<String> bad=new ArrayList<>(Arrays.asList(
            "<!DOCTYPE ListBucketResult [<!ENTITY x 'test'>]><ListBucketResult/>",
            listXml("<IsTruncated>true</IsTruncated>"),
            listXml("<IsTruncated>false</IsTruncated><NextContinuationToken>extra</NextContinuationToken>"),
            listXml("<IsTruncated>false</IsTruncated><Contents><Key>other/path</Key></Contents>"),
            listXml("<IsTruncated>false</IsTruncated><Contents><Key>"+KEY1+"</Key><Key>"+KEY1+"</Key></Contents>"),
            listXml("<IsTruncated>false</IsTruncated><Contents><Size>12</Size></Contents>"),
            listXml("<IsTruncated>false</IsTruncated>"+repeat("<Contents><Key>"+KEY1+"</Key></Contents>",8)),
            listXml("<IsTruncated>false</IsTruncated>"+repeat(" ",1024*1024))));
        for(String xml:bad){
            Operation invalid=list(null,xml);invalid.chunked=true;arm(invalid);
            classify(()->api.listObjectsV2(BUCKET,PREFIX,null,7),CloudTransport.TemporaryFailure.RESPONSE);
        }

        Operation compressed=new Operation("GET",object(),null,200,SEALED);compressed.encoding="gzip";arm(compressed);
        classify(()->api.getObject(BUCKET,BLOB),CloudTransport.TemporaryFailure.RESPONSE);
        Operation oversized=new Operation("GET",object(),null,200,new byte[Vault.MANIFEST_LIMIT+1024]);
        oversized.chunked=true;arm(oversized);
        reject(()->api.getObject(BUCKET,BLOB),"object exceeds body limit");
        int before=count.get();
        for(int code:new int[]{307,503,403}){
            Operation error=new Operation("PUT",object(),null,code,bytes("secret-untrusted"));
            if(code==307)error.location="https://"+authority+"/dont-follow";
            arm(error);reject(()->api.putObject(BUCKET,BLOB,SEALED),"error status");
        }
        check(count.get()==before+3,"unsafe PUT replay");
        Operation redirect=new Operation("GET",object(),null,302,bytes("secret-untrusted"));
        redirect.location="https://"+authority+"/dont-follow";arm(redirect);
        reject(()->api.getObject(BUCKET,BLOB),"GET redirect");
        check(count.get()==before+4&&handlerFailure.get()==null,"unexpected request");
        api.close();
        reject(()->api.getObject(BUCKET,BLOB),"closed token/key");
        check(count.get()==before+4,"closed client sent request");
    }

    private static void classify(Test action,CloudTransport.TemporaryFailure expected)throws Exception {
        try{action.run();}
        catch(IOException failure){
            check(CloudTransport.temporaryFailure(failure)==expected,"Wrong safe HTTPS category: "+expected);
            check(failure.getCause()==null&&failure.getSuppressed().length==0&&
                !failure.getMessage().contains("fixture.test")&&!failure.getMessage().contains("private-name"),
                "Private transport detail leaked");
            return;
        }
        throw new AssertionError("Expected HTTPS failure: "+expected);
    }

    private static void headerFence(InetAddress local,SSLContext tls,X509TrustManager trust)throws Exception{
        AtomicInteger dns=new AtomicInteger(),flags=new AtomicInteger(),cleared=new AtomicInteger();
        CloudTransport.SendFence fence=new CloudTransport.SendFence(){
            public void beforeSend(){flags.incrementAndGet();}
            public void unsent(){cleared.incrementAndGet();}
        };
        java.nio.file.Path journal=Files.createTempDirectory("notes-header-fence-");
        try(CloudLedger ledger=new CloudLedger(journal.resolve("budget").toFile(),512*1024,true)){
            int before=count.get();
            Operation miss=new Operation("GET",object(),null,404,new byte[0]);miss.closeConnection=true;arm(miss);
            try(CloudTransport fail=new CloudTransport(BUCKET,VID,new S3Https("https://"+authority,REGION,BUCKET,VID,ID,SECRET,
                    "test/session+token",host->{
                        if(dns.incrementAndGet()>1)throw new java.net.UnknownHostException("synthetic-no-route");
                        return List.of(local);
                    },tls.getSocketFactory(),trust,5,()->CLOCK),ledger,()->true,()->true)){
                reject(()->fail.admit(BLOB,SEALED,()->true,fence),"proven pre-header DNS failure");
            }
            check(dns.get()>=2&&flags.get()==1&&cleared.get()==1&&count.get()==before+1,
                "a failed connection before headers retained a checkpoint fence or unexpectedly sent a PUT");
            // If headers reached the server, keep the fence on any failed response.
            Operation nextMiss=new Operation("GET",object(),null,404,new byte[0]);arm(nextMiss);
            try(CloudTransport fail=new CloudTransport(BUCKET,VID,new S3Https("https://"+authority,REGION,BUCKET,VID,ID,SECRET,
                    "test/session+token",host->List.of(local),tls.getSocketFactory(),trust,5,()->CLOCK),ledger,()->true,()->true)){
                CloudTransport.SendFence ordered=new CloudTransport.SendFence(){
                    public void beforeSend()throws IOException{
                        fence.beforeSend();
                        arm(new Operation("PUT",object(),null,503,new byte[0]));
                    }
                    public void unsent()throws IOException{fence.unsent();}
                };
                reject(()->fail.admit(BLOB,SEALED,()->true,ordered),"written request with failed response");
            }
            check(flags.get()==2&&cleared.get()==1&&count.get()==before+3&&ledger.accounted()>0,
                "a possibly accepted request lost its fence, retried or lost its quota");
        }finally{Files.deleteIfExists(journal.resolve("budget"));Files.deleteIfExists(journal);}
        System.out.println("PASS: pre-header DNS abort retracts only its fence; actual sent failure keeps it");
    }

    public static void main(String[] args)throws Exception{
        vectors();
        for(String invalid:new String[]{"http://x.test","https://x.test/x","https://x.test//","https://x.test?","https://evil@x.test",
            "https://x.test/#","https://x.test%2Fevil.test","https://x.test:0","https://x.test:","https://x.test:99999",
            "https://127.0.0.1","https://[::1]","https://x.local","https://localhost","https://example.test.\r\n"})
            credentialsInvalid(invalid);
        char[] password="test-only-fixture-key".toCharArray();
        KeyStore ks=KeyStore.getInstance("PKCS12");
        try(InputStream in=Files.newInputStream(Paths.get(args[0]))){ks.load(in,password);}
        KeyManagerFactory keys=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(ks,password);
        TrustManagerFactory trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(ks);
        TrustManager[] managers=trust.getTrustManagers();
        X509TrustManager validator=(X509TrustManager)managers[0];
        SSLContext ssl=SSLContext.getInstance("TLS");
        ssl.init(keys.getKeyManagers(),managers,new SecureRandom());
        SSLContext tls=SSLContext.getInstance("TLS");
        tls.init(null,managers,new SecureRandom());
        InetAddress loopback=InetAddress.getByAddress(new byte[]{127,0,0,1});
        HttpsServer test=HttpsServer.create(new InetSocketAddress(loopback,0),0);
        test.setHttpsConfigurator(new HttpsConfigurator(ssl));
        test.createContext("/",x->fixture((HttpsExchange)x));
        test.start();
        authority=HOST+":"+test.getAddress().getPort();
        okhttp3.Dns local=hostname->Collections.singletonList(loopback);
        try(S3Https api=new S3Https("https://"+authority,REGION,BUCKET,VID,ID,SECRET,
            "test/session+token",local,tls.getSocketFactory(),validator,10,()->CLOCK)){
            lateLease(api);
            tests(api);
            headerFence(loopback,tls,validator);
            int before=count.get();
            try(S3Https wrongHost=new S3Https("https://wrong.fixture.test:"+test.getAddress().getPort(),REGION,BUCKET,VID,ID,
                    SECRET,null,local,tls.getSocketFactory(),validator,5,()->CLOCK)){
                classify(()->wrongHost.getObject(BUCKET,BLOB),CloudTransport.TemporaryFailure.SECURE_CONNECTION);
            }
            try(S3Https untrusted=new S3Https("https://"+authority,REGION,BUCKET,VID,ID,SECRET,
                    null,local,null,null,5,()->CLOCK)){
                classify(()->untrusted.getObject(BUCKET,BLOB),CloudTransport.TemporaryFailure.SECURE_CONNECTION);
            }
            try(S3Https missing=new S3Https("https://"+authority,REGION,BUCKET,VID,ID,SECRET,
                    null,host->{throw new java.net.UnknownHostException("private-name");},
                    tls.getSocketFactory(),validator,5,()->CLOCK)){
                classify(()->missing.getObject(BUCKET,BLOB),CloudTransport.TemporaryFailure.HOST_LOOKUP);
            }
            check(before==count.get(),"DNS or TLS rejection sent credentials");
            try(S3Https timed=new S3Https("https://"+authority,REGION,BUCKET,VID,ID,SECRET,
                    "test/session+token",local,tls.getSocketFactory(),validator,1,()->CLOCK)){
                Operation slow=new Operation("GET",object(),null,200,SEALED);slow.linger=true;arm(slow);
                long started=System.nanoTime();
                reject(()->{
                    try{timed.getObject(BUCKET,BLOB);}
                    catch(IOException timeout){
                        check(CloudTransport.temporaryFailure(timeout)==CloudTransport.TemporaryFailure.TIMEOUT,"Wrong timeout category");
                        throw timeout;
                    }
                },"response deadline");
                check(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started)<2800,"call exceeded limit");
            }
        }finally{test.stop(0);}
        check(expectation.get()==null&&handlerFailure.get()==null,"fixture failure");
        SingleShardResumeTest.run(ssl,tls,validator,loopback,Files.createTempDirectory(Paths.get(args[0]).toAbsolutePath().getParent(),"singleton-"));
        CloudDiagnosticTest.run(ssl,tls,validator,loopback);
        TransferWindowTest.run(ssl,tls,validator,loopback,Files.createTempDirectory(Paths.get(args[0]).toAbsolutePath().getParent(),"window-"));
        BulkTimeoutTest.run(ssl,tls,validator,loopback,Files.createTempDirectory(Paths.get(args[0]).toAbsolutePath().getParent(),"bulk-"));
        TinyBurstTest.run(ssl,tls,validator,loopback,Files.createTempDirectory(Paths.get(args[0]).toAbsolutePath().getParent(),"bulk-"));
        System.out.println("PASS: public AWS SigV4 vector; HTTPS PUT/GET/206/list; scope/encoding/XML/range/size bounds; no redirects or retries; TLS hostname/trust, timeout and close");
    }
}
