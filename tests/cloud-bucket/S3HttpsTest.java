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
        boolean chunked,linger;
        String signedRegion=REGION,signedAccess=ID,session="test/session+token";
        Operation next;
        Runnable beforeBody,finalBody;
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
            Map<String,String> headers=S3SigV4.sign(job.method,path,query==null?"":query,authority,job.signedRegion,job.signedAccess,SECRET,
                    job.session,job.range,payload,CLOCK);
            for(Map.Entry<String,String> h:headers.entrySet())check(h.getValue().equals(req.getRequestHeaders().getFirst(h.getKey())),"wrong "+h.getKey());
            Headers response=req.getResponseHeaders();
            if(job.contentRange!=null)response.set("Content-Range",job.contentRange);
            if(job.encoding!=null)response.set("Content-Encoding",job.encoding);
            if(job.location!=null)response.set("Location",job.location);
            if(job.code==503)response.set("Retry-After","0");
            if(job.linger)TimeUnit.SECONDS.sleep(3);
            if(job.next!=null)check(expectation.compareAndSet(null,job.next),"Unexpected pending continuation");
            req.sendResponseHeaders(job.code,job.chunked?0:job.body.length==0?-1:job.body.length);
            if(job.body.length>0)try(OutputStream out=req.getResponseBody()){
                if(job.beforeBody!=null)job.beforeBody.run();
                out.write(job.body);
                if(job.finalBody!=null){out.flush();job.finalBody.run();}
            }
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
        for(int code:new int[]{401,403,429,503}){
            arm(new Operation("GET",one,null,code,bytes("secret-untrusted")));
            try{api.listObjectsV2(BUCKET,PREFIX,null,1);throw new AssertionError("Reused cached admission");}
            catch(IOException denied){
                check(CloudTransport.invalidAccess(denied)==(code==401||code==403),"Revocation confused with outage");
                CloudTransport.TemporaryFailure reason=CloudTransport.temporaryFailure(denied);
                check(reason==(code==429?CloudTransport.TemporaryFailure.THROTTLED:
                    code==503?CloudTransport.TemporaryFailure.SERVER:null),"Wrong S3 diagnostic category");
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
            reject(()->api.listObjectsV2(BUCKET,PREFIX,null,7),"invalid XML listing");
        }

        Operation compressed=new Operation("GET",object(),null,200,SEALED);compressed.encoding="gzip";arm(compressed);
        reject(()->api.getObject(BUCKET,BLOB),"content encoding");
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

    private static final String PACKAGE_KEY="HFAK_sample-packages", PACKAGE_READER="HFAK_other-device-packages", PUBLISHER=repeat("1",32), READER=repeat("2",32);
    private static final long NOW=1700010000000L;
    private static byte[] supplement(CloudAdmission.Proof proof,CloudGrant.Verified owner,String author,int modes,int role,
                                     long until,java.security.PrivateKey issuer)throws Exception{
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        try(java.io.DataOutputStream out=new java.io.DataOutputStream(data)){
            out.writeUTF("notes/hf/shared-package-archive/v3");out.writeUTF(proof.identity);out.writeUTF(CloudGrant.fingerprint(owner.owner));
            out.writeUTF(owner.member);out.writeUTF(author);out.writeLong(owner.roster.epoch);
            out.writeByte(modes);out.writeByte(role);out.writeLong(NOW);out.writeLong(until);
        }
        byte[] raw=data.toByteArray();java.security.Signature signer=java.security.Signature.getInstance("SHA256withECDSA");
        signer.initSign(issuer);signer.update(raw);byte[] proofBytes=signer.sign();data.reset();
        try(java.io.DataOutputStream out=new java.io.DataOutputStream(data)){out.writeShort(proofBytes.length);out.write(proofBytes);out.write(raw);}
        return data.toByteArray();
    }
    private static Operation packageOp(String method,CloudPackages.Address entry,String range,int code,byte[] body){
        Operation op=new Operation(method,"/"+BUCKET+"/"+entry.key,range,code,body);
        op.signedAccess=entry.permit.provider.role==CloudAdmission.READ_ONLY?PACKAGE_READER:PACKAGE_KEY;op.signedRegion=HfScope.REGION;op.session=null;return op;
    }
    private static void packages(okhttp3.Dns local,SSLContext tls,X509TrustManager validator)throws Exception{
        java.security.KeyPairGenerator keys=java.security.KeyPairGenerator.getInstance("EC");keys.initialize(256);
        java.security.KeyPair owner=keys.generateKeyPair(),writer=keys.generateKeyPair(),reader=keys.generateKeyPair(),
            provider=keys.generateKeyPair(),wrong=keys.generateKeyPair();
        long share=16L*1024*1024;String hf="package-fixture";
        List<CloudRoster.Member> parties=Arrays.asList(new CloudRoster.Member(PUBLISHER,"Writer",writer.getPublic(),share),
            new CloudRoster.Member(READER,"Reader",reader.getPublic(),0));
        byte[] roster=CloudRoster.sign(VID,7,share,parties,owner.getPrivate());
        CloudGrant.Verified accepted=CloudGrant.verify(CloudGrant.makeManaged(VID,BUCKET,PUBLISHER,NOW+60_000,NOW,owner,roster,Collections.emptyMap()),
            VID,BUCKET,PUBLISHER,writer.getPublic(),CloudGrant.fingerprint(owner.getPublic()),7,NOW);
        CloudGrant.Verified watching=CloudGrant.verify(CloudGrant.makeManaged(VID,BUCKET,READER,NOW+60_000,NOW,owner,roster,Collections.emptyMap()),
            VID,BUCKET,READER,reader.getPublic(),CloudGrant.fingerprint(owner.getPublic()),7,NOW);
        CloudAdmission.Scope ws=new CloudAdmission.Scope(hf,BUCKET,VID,PACKAGE_KEY,accepted.roster.fingerprint,CloudAdmission.PROTECTED_WRITER);
        CloudAdmission.Scope rs=new CloudAdmission.Scope(hf,BUCKET,VID,PACKAGE_READER,accepted.roster.fingerprint,CloudAdmission.READ_ONLY);
        byte[] legacy=CloudAdmission.signedManaged(ws,NOW,0,NOW,0,true,provider.getPrivate());
        CloudAdmission.Proof prove=CloudAdmission.verify(legacy,ws,provider.getPublic(),NOW);
        CloudAdmission.Proof readonly=CloudAdmission.verify(CloudAdmission.signedManaged(rs,NOW,0,NOW,0,false,provider.getPrivate()),rs,provider.getPublic(),NOW);
        long expires=NOW+20_000;
        byte[] caps=supplement(prove,accepted,PUBLISHER,3,2,expires,provider.getPrivate());
        CloudPackages.Permit write=CloudPackages.verify(caps,prove,accepted,PUBLISHER,provider.getPublic(),NOW);
        CloudPackages.Permit read=CloudPackages.verify(supplement(readonly,watching,PUBLISHER,1,1,expires,provider.getPrivate()),
            readonly,watching,PUBLISHER,provider.getPublic(),NOW);
        int start=count.get();
        // An old managed card/evidence, even from the exact same issuer, never opens V3.
        reject(()->CloudPackages.verify(legacy,prove,accepted,PUBLISHER,provider.getPublic(),NOW),"legacy proof as package grant");
        reject(()->CloudPackages.verify(null,prove,accepted,PUBLISHER,provider.getPublic(),NOW),"missing package grant");
        reject(()->CloudPackages.verify(caps,prove,accepted,PUBLISHER,wrong.getPublic(),NOW),"untrusted package issuer");
        reject(()->CloudPackages.verify(caps,prove,accepted,PUBLISHER,provider.getPublic(),expires),"expired package grant");
        reject(()->CloudPackages.verify(supplement(prove,accepted,PUBLISHER,3,2,NOW+8L*24*60*60*1000,provider.getPrivate()),
            prove,accepted,PUBLISHER,provider.getPublic(),NOW),"pilot grant exceeded lifetime");
        reject(()->CloudPackages.verify(caps,prove,watching,PUBLISHER,provider.getPublic(),NOW),"grant replay on another device");
        reject(()->CloudPackages.verify(supplement(readonly,watching,PUBLISHER,1,2,expires,provider.getPrivate()),
            readonly,watching,PUBLISHER,provider.getPublic(),NOW),"viewer minted write scope");
        reject(()->CloudPackages.verify(supplement(prove,accepted,READER,1,2,expires,provider.getPrivate()),
            prove,accepted,READER,provider.getPublic(),NOW),"writer requested another author");
        byte[] tampered=caps.clone();tampered[tampered.length-1]^=1;
        reject(()->CloudPackages.verify(tampered,prove,accepted,PUBLISHER,provider.getPublic(),NOW),"tampered package descriptor");
        reject(()->read.object(CloudPackages.Format.SEGMENTED,CloudPackages.Kind.PACK,S3SigV4.sha256(SEALED)),"unsigned mode");
        reject(()->write.object(CloudPackages.Format.GROUPED,CloudPackages.Kind.COMMIT,S3SigV4.sha256(SEALED)),"wrong role for mode");
        reject(()->write.object(CloudPackages.Format.GROUPED,CloudPackages.Kind.PACK,"../unsafe"),"untyped path");
        reject(()->S3Https.packages(write,"HFAK_wrong-bound-id",SECRET,javax.net.SocketFactory.getDefault(),local),"other credential");
        check(count.get()==start,"invalid evidence reached HTTPS");

        CloudPackages.Address metadata=read.object(CloudPackages.Format.GROUPED,CloudPackages.Kind.TABLE,S3SigV4.sha256(SEALED));
        CloudPackages.Address readPacket=read.object(CloudPackages.Format.GROUPED,CloudPackages.Kind.PACK,S3SigV4.sha256(SEALED));
        CloudPackages.Address writePacket=write.object(CloudPackages.Format.SEGMENTED,CloudPackages.Kind.PACK,S3SigV4.sha256(SEALED));
        java.util.concurrent.atomic.AtomicBoolean live=new java.util.concurrent.atomic.AtomicBoolean(true),mayWrite=new java.util.concurrent.atomic.AtomicBoolean(true);
        java.util.concurrent.atomic.AtomicLong clock=new java.util.concurrent.atomic.AtomicLong(NOW);
        java.nio.file.Path journal=Files.createTempFile("notes-package-cap-",".bin");Files.delete(journal);
        try(CloudLedger quota=new CloudLedger(journal.toFile(),share,true);
            S3Https readApi=new S3Https("https://"+authority,PACKAGE_READER,SECRET,read,local,tls.getSocketFactory(),validator,5,()->CLOCK);
            S3Https writeApi=new S3Https("https://"+authority,PACKAGE_KEY,SECRET,write,local,tls.getSocketFactory(),validator,5,()->CLOCK);
            CloudPackageTransport readerRoute=new CloudPackageTransport(read,readApi,quota,live::get,mayWrite::get,clock::get);
            CloudPackageTransport writerRoute=new CloudPackageTransport(write,writeApi,quota,live::get,mayWrite::get,clock::get)){
            start=count.get();
            reject(()->readerRoute.admit(readPacket,SEALED),"reader PUT");
            reject(()->writerRoute.readMetadata(metadata),"other permission object");
            reject(()->readerRoute.readMetadata(readPacket),"reader full PACK GET");
            reject(()->readerRoute.readFrame(metadata,0,17,SEALED.length),"metadata Range");
            reject(()->readerRoute.readFrame(readPacket,Long.MAX_VALUE,17,SEALED.length),"overflow");
            reject(()->readApi.getObject(BUCKET,BLOB),"legacy object crossed into package API");
            reject(()->readApi.getPackage(readPacket,SEALED.length,()->true),"raw reader full PACK GET");
            reject(()->writeApi.putPackage(writePacket,SEALED,null),"raw PUT without shared-ledger ticket");
            try(S3Https old=new S3Https("https://"+authority,REGION,BUCKET,VID,ID,SECRET,
                    "test/session+token",local,tls.getSocketFactory(),validator,5,()->CLOCK)){
                reject(()->old.getPackage(metadata,SEALED.length,()->true),"package object crossed into legacy API");
                arm(new Operation("GET",object(),null,200,SEALED));
                check(Arrays.equals(SEALED,readAll(old.getObject(BUCKET,BLOB))),"unchanged V1 body");
            }
            check(count.get()==start+1&&quota.accounted()==0,"forbidden operation hit HTTPS or budget");

            arm(packageOp("GET",metadata,null,200,SEALED));
            check(Arrays.equals(readerRoute.readMetadata(metadata),SEALED),"digest-checked metadata");
            byte[] wrongBody=SEALED.clone();wrongBody[0]^=1;
            arm(packageOp("GET",metadata,null,200,wrongBody));
            reject(()->readerRoute.readMetadata(metadata),"different ciphertext body");
            Operation range=packageOp("GET",readPacket,"bytes=2-18",206,Arrays.copyOfRange(SEALED,2,19));
            range.contentRange="bytes 2-18/"+SEALED.length;arm(range);
            check(Arrays.equals(range.body,readerRoute.readFrame(readPacket,2,17,SEALED.length)),"signed exact package frame request");
            range.contentRange="bytes 1-17/"+SEALED.length;arm(range);
            reject(()->readerRoute.readFrame(readPacket,2,17,SEALED.length),"wrong Content-Range offset");
            range.contentRange="bytes 2-18/"+SEALED.length;
            range.chunked=true;range.finalBody=()->live.set(false);arm(range);
            reject(()->readerRoute.readFrame(readPacket,2,17,SEALED.length),"revoked package read after remote body");
            live.set(true);
            clock.set(expires);start=count.get();
            reject(()->readerRoute.readMetadata(metadata),"expired open client");
            check(count.get()==start,"expired scope reached network");
            clock.set(NOW);
            mayWrite.set(false);reject(()->writerRoute.admit(writePacket,SEALED),"no new signed-format consent");
            check(quota.accounted()==0&&count.get()==start,"no consent caused traffic or reservation");
            mayWrite.set(true);

            Operation absent=packageOp("GET",writePacket,null,404,new byte[0]);
            Operation create=packageOp("PUT",writePacket,null,200,new byte[0]);
            Operation confirm=packageOp("GET",writePacket,null,200,SEALED);
            absent.next=create;create.next=confirm;arm(absent);writerRoute.admit(writePacket,SEALED);
            long once=quota.accounted();
            check(count.get()==start+3&&once==pro.veor.notes.BucketCost.objectBillableBytes(SEALED.length),"PUT, readback or shared quota missing");
            arm(confirm);writerRoute.admit(writePacket,SEALED);
            check(count.get()==start+4&&quota.accounted()==once,"positive recovery repeated PUT/budget");
            arm(packageOp("GET",writePacket,null,403,bytes("secret-untrusted")));
            reject(()->writerRoute.admit(writePacket,SEALED),"provider refusal is not absence");
            check(count.get()==start+5&&quota.accounted()==once,"denial caused another PUT");
            java.util.concurrent.CountDownLatch contacted=new java.util.concurrent.CountDownLatch(1),proceed=new java.util.concurrent.CountDownLatch(1);
            Operation waiting=packageOp("GET",metadata,null,200,SEALED);
            waiting.chunked=true;waiting.beforeBody=()->{
                contacted.countDown();try{proceed.await(5,TimeUnit.SECONDS);}
                catch(InterruptedException stopped){Thread.currentThread().interrupt();}
            };
            arm(waiting);
            java.util.concurrent.FutureTask<Boolean> aborted=new java.util.concurrent.FutureTask<>(()->{
                try{readerRoute.readMetadata(metadata);return false;}catch(IOException canceled){return true;}
            });
            Thread task=new Thread(aborted,"close-active-package-https");task.setDaemon(true);task.start();
            try{
                check(contacted.await(3,TimeUnit.SECONDS),"pending package read did not reach TLS before cancellation");
                readerRoute.close();check(aborted.get(2,TimeUnit.SECONDS),"close left an in-flight package read");
            }finally{proceed.countDown();}
            reject(()->readerRoute.readMetadata(metadata),"closed package transport");
            check(count.get()==start+6&&expectation.get()==null,"closed package read reached wire");
        }finally{Files.deleteIfExists(journal);}
        CloudPackages.Permit both=CloudPackages.verify(supplement(readonly,watching,PUBLISHER,3,1,expires,provider.getPrivate()),
            readonly,watching,PUBLISHER,provider.getPublic(),NOW);
        mixedDiscovery(write,both,accepted,watching,writer.getPrivate(),local,tls,validator);
        renewal(hf,accepted,watching,prove,readonly,owner,provider,wrong,local,tls,validator);
        System.out.println("PASS: explicit signed package admission, old card denied, scoped real TLS, strict Range/cancel, one conditional write and positive readback, V1 untouched");
    }

    private static byte[] renewalBody(byte[] policy,CloudAdmission.Proof existing,CloudGrant.Verified device,
                                      boolean mayWrite,long issued,long expiry,java.security.KeyPair signer)throws Exception{
        return CloudPackageCohort.assemble(policy,Collections.singletonMap(PUBLISHER,
            CloudPackages.signSupplement(existing,device,PUBLISHER,mayWrite,issued,expiry,signer)));
    }
    private static Operation renewalOp(CloudPackageRenewal.Request request,int code,byte[] body){
        Operation op=new Operation("GET","/"+BUCKET+"/"+request.key,null,code,body);
        op.signedAccess=PACKAGE_KEY;op.signedRegion=HfScope.REGION;op.session=null;return op;
    }
    private static void renewal(String namespace,CloudGrant.Verified member,CloudGrant.Verified viewer,
                                CloudAdmission.Proof existing,CloudAdmission.Proof other,
                                java.security.KeyPair owner,java.security.KeyPair issuer,java.security.KeyPair wrong,
                                okhttp3.Dns local,SSLContext tls,X509TrustManager validator)throws Exception{
        Map<String,CloudMixedHead.Checkpoint> authors=Collections.singletonMap(PUBLISHER,new CloudMixedHead.Checkpoint(0,""));
        byte[] manual=CloudPackageCohort.signOwner(namespace,member,authors,owner);
        byte[] active=CloudPackageCohort.signOwnerForDelivery(namespace,member,authors,owner,existing);
        long expiry=NOW+20_000,when=NOW+10_000;
        byte[] original=renewalBody(active,existing,member,true,NOW+1_000,expiry,issuer);
        byte[] originalManual=renewalBody(manual,existing,member,true,NOW+1_000,expiry,issuer);
        CloudPackageCohort.Verified old=CloudPackageCohort.verify(originalManual,namespace,member,existing,issuer.getPublic(),when);
        CloudPackageCohort.Verified admitted=CloudPackageCohort.verify(original,namespace,member,existing,issuer.getPublic(),when);
        check(CloudPackageRenewal.due(old,when)==null&&CloudPackageRenewal.publicationKey(old)==null&&
            CloudPackageRenewal.due(admitted,expiry)==null&&CloudPackageRenewal.due(admitted,NOW)==null,"no GET before consent or validity");
        CloudPackageRenewal.Request request=CloudPackageRenewal.due(admitted,when);
        String exact="space-control/v3/package-renewal/"+VID+"/"+PUBLISHER+"/"+existing.identity+"/"+admitted.owner.identity;
        check(request!=null&&request.key.equals(exact)&&!request.key.contains(PACKAGE_KEY),"exact scoped key or credential leakage");
        byte[] valid=renewalBody(active,existing,member,true,when,expiry+20_000,issuer);
        byte[] stale=renewalBody(active,existing,member,true,NOW,expiry+20_000,issuer);
        byte[] sameEnd=renewalBody(active,existing,member,true,when,expiry,issuer);
        byte[] changedRole=renewalBody(active,existing,member,false,when,expiry+20_000,issuer);
        byte[] otherBody=renewalBody(manual,existing,member,true,when,expiry+20_000,issuer);
        byte[] unsigned=valid.clone();unsigned[unsigned.length-1]^=1;
        byte[] incomplete=Arrays.copyOf(valid,valid.length-16);
        byte[] otherPolicy=CloudPackageCohort.signOwnerForDelivery(namespace,viewer,authors,owner,other);
        byte[] otherRecipient=renewalBody(otherPolicy,other,viewer,false,when,expiry+20_000,issuer);
        int start=count.get();
        reject(()->S3Https.renewalFixture("https://"+authority,request,PACKAGE_READER,SECRET,local,tls.getSocketFactory(),validator,()->CLOCK),
            "renewal credential from another device");
        AtomicInteger lease=new AtomicInteger(1);
        java.util.concurrent.atomic.AtomicLong clock=new java.util.concurrent.atomic.AtomicLong(when);
        try(S3Https api=S3Https.renewalFixture("https://"+authority,request,PACKAGE_KEY,SECRET,local,tls.getSocketFactory(),validator,()->CLOCK);
            CloudPackageRenewal reader=new CloudPackageRenewal(api,request,()->lease.get()==1,clock::get)){
            reject(()->api.getObject(BUCKET,BLOB),"renewal transport accessed old data");
            reject(()->api.putObject(BUCKET,BLOB,SEALED),"renewal transport wrote archive");
            reject(()->api.listObjectsV2(BUCKET,PREFIX,null,1),"renewal transport listed archive");
            lease.set(0);reject(()->reader.fetch(issuer.getPublic()),"manual pause");lease.set(1);
            clock.set(expiry);reject(()->reader.fetch(issuer.getPublic()),"no request after package expiry");clock.set(when);
            check(count.get()==start,"forbidden renewal request reached network");
            arm(renewalOp(request,404,new byte[0]));check(reader.fetch(issuer.getPublic())==null,"missing renewal became active");
            arm(renewalOp(request,200,original));check(reader.fetch(issuer.getPublic())==null,"duplicate renewal became active");
            for(byte[] rejected:new byte[][]{stale,sameEnd,changedRole,otherBody,unsigned,incomplete,otherRecipient,new byte[CloudPackageCohort.CAP+1]}){
                arm(renewalOp(request,200,rejected));reject(()->reader.fetch(issuer.getPublic()),"untrusted, partial or wider renewal");
            }
            Operation redirect=renewalOp(request,307,new byte[0]);
            redirect.location="https://"+authority+"/unapproved-control";arm(redirect);
            reject(()->reader.fetch(issuer.getPublic()),"unapproved renewal redirect");
            arm(renewalOp(request,200,valid));reject(()->reader.fetch(wrong.getPublic()),"different issuer");
            arm(renewalOp(request,200,valid));CloudPackageRenewal.Update renewal=reader.fetch(issuer.getPublic());
            check(Arrays.equals(renewal.snapshot(),valid)&&renewal.replaces(admitted,when)&&!renewal.replaces(old,when)&&
                !renewal.replaces(admitted,expiry),"live exact renewal not bound to prior approved revision");
            Operation paused=renewalOp(request,200,valid);paused.chunked=true;paused.finalBody=()->lease.set(0);arm(paused);
            reject(()->reader.fetch(issuer.getPublic()),"paused during renewal response");
        }
        check(expectation.get()==null&&count.get()==start+14,"renewal performed secondary/retried request");
        System.out.println("PASS: fixed read-only HTTPS renewal, no old-card/manual-pause/expired query, rejects partial, replay, role-change and different-device proof");
    }

    private static Operation listHeads(CloudPackages.Permit permit,long floor,CloudPackages.Address... addresses)throws Exception{
        return listHeads(permit,floor,false,addresses);
    }
    private static Operation listHeads(CloudPackages.Permit permit,long floor,boolean more,CloudPackages.Address... addresses)throws Exception{
        String prefix=permit.headPrefix();
        Map<String,String> params=new HashMap<>();
        params.put("list-type","2");params.put("max-keys",Integer.toString(CloudMixedHead.WINDOW+1));params.put("prefix",prefix);
        if(floor>0)params.put("start-after",prefix+String.format(java.util.Locale.ROOT,"%019d",floor));
        StringBuilder xml=new StringBuilder("<ListBucketResult xmlns='"+LIST_XML+"'><Name>"+BUCKET+"</Name><Prefix>"+prefix+
            "</Prefix><IsTruncated>"+more+"</IsTruncated>");
        if(more)xml.append("<NextContinuationToken>lookahead</NextContinuationToken>");
        for(CloudPackages.Address item:addresses)xml.append("<Contents><Key>").append(item.key).append("</Key><Size>900</Size></Contents>");
        xml.append("</ListBucketResult>");
        Operation list=new Operation("GET","/"+BUCKET+"?"+S3SigV4.query(params),null,200,bytes(xml.toString()));
        list.signedAccess=PACKAGE_READER;list.signedRegion=HfScope.REGION;list.session=null;
        return list;
    }

    private static void mixedDiscovery(CloudPackages.Permit author,CloudPackages.Permit reader,CloudGrant.Verified owner,
                                       CloudGrant.Verified viewing,java.security.PrivateKey signer,okhttp3.Dns local,
                                       SSLContext tls,X509TrustManager validator)throws Exception{
        byte[] recovery=PackedFiles.hash(bytes("private synthetic mixed root payload"));
        String story=S3SigV4.sha256(bytes("frozen mixed cohort"));
        BundleOpaqueDirectoryV3.Pin grouped=new BundleOpaqueDirectoryV3.Pin(story,S3SigV4.sha256(bytes("known H dir")),0,1);
        CloudMixedHead.Sealed first=CloudMixedHead.seal(author,owner,1,"","",story,grouped,null,0,"",recovery,signer);
        CloudMixedHead.Sealed second=CloudMixedHead.seal(author,owner,2,first.address.digest,"",story,grouped,null,1,
            S3SigV4.sha256(bytes("detached DIRECT witness")),recovery,signer);
        CloudMixedHead.Sealed fork=CloudMixedHead.seal(author,owner,2,first.address.digest,"",story,grouped,null,1,
            S3SigV4.sha256(bytes("alternate detached DIRECT witness")),recovery,signer);
        CloudPackages.Address r1=reader.head(1,first.address.digest),r2=reader.head(2,second.address.digest),alternative=reader.head(2,fork.address.digest);
        try(S3Https api=new S3Https("https://"+authority,PACKAGE_READER,SECRET,reader,local,tls.getSocketFactory(),validator,5,()->CLOCK);
            CloudPackageTransport read=new CloudPackageTransport(reader,api,null,()->true,()->false,()->NOW)){
            Operation head1=packageOp("GET",r1,null,200,first.wire),head2=packageOp("GET",r2,null,200,second.wire);
            Operation list=listHeads(reader,0,r1,r2);list.next=head1;head1.next=head2;arm(list);
            CloudMixedHead.State latest=CloudMixedHead.latest(reader,viewing,new CloudMixedHead.Checkpoint(0,""),read,recovery);
            check(latest.pin.digest.equals(r2.digest)&&latest.pin.sequence==2&&latest.largeSequence==1,"signed mixed successor failed on distinct viewer access ID");
            // Signed same-sequence duplicates stop before either competing
            // root/child is fetched. Starting from a pinned floor never trusts LIST.
            int before=count.get();
            Operation known=packageOp("GET",r1,null,200,first.wire);known.next=listHeads(reader,1,r1,r2,alternative);arm(known);
            reject(()->CloudMixedHead.latest(reader,viewing,new CloudMixedHead.Checkpoint(1,r1.digest),read,recovery),"competing mixed heads");
            check(count.get()==before+2&&expectation.get()==null,"fork fetched an unadmitted branch");
            known=packageOp("GET",r2,null,200,second.wire);known.next=listHeads(reader,2);arm(known);
            CloudMixedHead.State stale=CloudMixedHead.latest(reader,viewing,latest.pin,read,recovery);
            check(stale.pin.digest.equals(latest.pin.digest)&&stale.pin.sequence==2,"stale empty LIST erased local exact floor");
        }
        System.out.println("PASS: immutable mixed head discovered by a different credential, predecessor checked, fork refused before payload, exact floor survives stale LIST");
        final int total=133;
        List<CloudMixedHead.Sealed> generated=new ArrayList<>();
        List<CloudPackages.Address> names=new ArrayList<>();
        String previous="";
        for(int seq=1;seq<=total;seq++){
            CloudMixedHead.Sealed next=CloudMixedHead.seal(author,owner,seq,previous,"",story,grouped,null,0,"",recovery,signer);
            generated.add(next);names.add(reader.head(seq,next.address.digest));previous=next.address.digest;
        }
        CloudMixedHead.Checkpoint pinned=new CloudMixedHead.Checkpoint(0,"");
        int passes=0;
        while(pinned.sequence<total){
            int start=(int)Math.max(0,pinned.sequence-1);
            int offered=Math.min(total,start+CloudMixedHead.WINDOW+1);
            int accepted=offered==total?total:offered-1;
            // Exactly one lookahead hint at the edge is not a trusted floor.
            Operation next=null;
            for(int i=accepted-1;i>=pinned.sequence;i--){
                Operation fetch=packageOp("GET",names.get(i),null,200,generated.get(i).wire);
                fetch.next=next;next=fetch;
            }
            Operation offers=listHeads(reader,pinned.sequence,offered<total,
                names.subList(start,offered).toArray(new CloudPackages.Address[0]));
            offers.next=next;next=offers;
            if(pinned.sequence>0){
                int current=(int)pinned.sequence-1;
                Operation exact=packageOp("GET",names.get(current),null,200,generated.get(current).wire);
                exact.next=next;next=exact;
            }
            arm(next);
            try(S3Https api=new S3Https("https://"+authority,PACKAGE_READER,SECRET,reader,local,tls.getSocketFactory(),validator,10,()->CLOCK);
                CloudPackageTransport cold=new CloudPackageTransport(reader,api,null,()->true,()->false,()->NOW)){
                CloudMixedHead.Scan window=CloudMixedHead.scan(reader,viewing,pinned,cold,recovery);
                check(window.newest.pin.sequence==accepted&&window.more==(accepted<total)&&
                    window.newest.pin.digest.equals(names.get(accepted-1).digest),"lost predecessor window progress");
                pinned=window.newest.pin;
            }
            passes++;check(passes<10&&expectation.get()==null,"offline catch-up failed to make finite progress");
        }
        check(passes>1&&pinned.sequence==total,"long-offline reader stranded behind bounded window");
        System.out.printf("PASS: cold tablet credential advanced 133 valid heads over %d bounded HTTPS windows%n",passes);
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
            packages(local,tls,validator);
            int before=count.get();
            try(S3Https wrongHost=new S3Https("https://wrong.fixture.test:"+test.getAddress().getPort(),REGION,BUCKET,VID,ID,
                    SECRET,null,local,tls.getSocketFactory(),validator,5,()->CLOCK)){
                reject(()->wrongHost.getObject(BUCKET,BLOB),"wrong TLS identity");
            }
            try(S3Https untrusted=new S3Https("https://"+authority,REGION,BUCKET,VID,ID,SECRET,
                    null,local,null,null,5,()->CLOCK)){
                reject(()->untrusted.getObject(BUCKET,BLOB),"untrusted certificate");
            }
            check(before==count.get(),"TLS rejection sent credentials");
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
        System.out.println("PASS: public AWS SigV4 vector; HTTPS PUT/GET/206/list; scope/encoding/XML/range/size bounds; no redirects or retries; TLS hostname/trust, timeout and close");
    }
}
