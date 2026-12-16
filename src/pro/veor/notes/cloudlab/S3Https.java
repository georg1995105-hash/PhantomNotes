package pro.veor.notes.cloudlab;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.Proxy;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.net.SocketFactory;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.X509TrustManager;
import javax.xml.parsers.SAXParserFactory;
import okhttp3.Authenticator;
import okhttp3.Call;
import okhttp3.ConnectionSpec;
import okhttp3.CookieJar;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSink;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

/**
 * One explicitly configured HTTPS origin, bucket and vault. Android 11+ using
 * the app's existing OkHttp dependency and the platform TLS trust store.
 * No signing credentials, endpoints, or headers from remote content.
 */
final class S3Https implements S3Store.Api, AutoCloseable {
    private static final Pattern DNS=Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
        +"(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+");
    private static final Pattern KEY=Pattern.compile("(?:blob|pack|meta)/[0-9a-f]{64}|catalog/[0-9a-f]{64}/[0-9]{19}-[0-9a-f]{64}");
    private static final Pattern PREFIX=Pattern.compile("catalog/[0-9a-f]{64}/");
    private static final String XML_NS="http://s3.amazonaws.com/doc/2006-03-01/";
    private static final int LIST_LIMIT=1024*1024;
    private static final int OBJECT_LIMIT=Vault.MANIFEST_LIMIT+128+Vault.NONCE+Vault.TAG;
    private static int objectLimit(String key){
        if(key.contains("/pack/"))return PackedFiles.OBJECT_MAX;
        if(key.contains("/meta/"))return PackedFiles.DESCRIPTOR_MAX+128;
        return OBJECT_LIMIT;
    }
    private static final MediaType OCTETS=MediaType.parse("application/octet-stream");

    private final String origin,authority,bucket,namespace,region,accessKey;
    private final byte[] secret;
    private String sessionToken;
    private volatile boolean closed;
    private final OkHttpClient client;
    private final Supplier<Instant> clock;
    private final CloudPackages.Permit packages;
    private final CloudPackageRenewal.Request renewal;
    private final Semaphore inFlight=new Semaphore(4);
    private final Set<Call> calls=new HashSet<>();

    S3Https(String endpoint,String region,String bucket,String vaultId,String accessKey,byte[] secret,String sessionToken){
        this(endpoint,region,bucket,vaultId,accessKey,secret,sessionToken,newClient(Dns.SYSTEM,null,null,null,45),Instant::now);
    }

    S3Https(String endpoint,String region,String bucket,String vaultId,String accessKey,byte[] secret,
             SocketFactory route,Dns dns){
        this(endpoint,region,bucket,vaultId,accessKey,secret,null,
             newClient(dns,route,null,null,45),Instant::now);
    }

    /** Test seam for an isolated TLS fixture. No HTTP, redirect or trust bypass. */
    S3Https(String endpoint,String region,String bucket,String vaultId,String accessKey,byte[] secret,String sessionToken,
             Dns dns,SSLSocketFactory socketFactory,X509TrustManager trust,int callSeconds,Supplier<Instant> clock){
        this(endpoint,region,bucket,vaultId,accessKey,secret,sessionToken,newClient(dns,null,socketFactory,trust,callSeconds),clock);
    }

    private S3Https(String endpoint,String region,String bucket,String vaultId,String accessKey,byte[] secret,
                    String sessionToken,OkHttpClient client,Supplier<Instant> clock){
        this(endpoint,region,bucket,vaultId,accessKey,secret,sessionToken,client,clock,null,null);
    }

    static S3Https packages(CloudPackages.Permit admitted,String accessKey,byte[] secret,SocketFactory route,Dns dns)throws IOException{
        CloudPackages.require(admitted!=null&&admitted.credential(accessKey)&&route!=null&&dns!=null);
        CloudAdmission.Scope p=admitted.provider;
        return new S3Https(HfScope.origin(p.namespace),HfScope.REGION,p.bucket,p.vault,accessKey,secret,null,
            newClient(dns,route,null,null,45),Instant::now,admitted,null);
    }

    /** The same package path, TLS and request code under existing loopback HTTPS tests. */
    S3Https(String endpoint,String accessKey,byte[] secret,CloudPackages.Permit admitted,Dns dns,
            SSLSocketFactory socketFactory,X509TrustManager trust,int callSeconds,Supplier<Instant> clock)throws IOException{
        this(testPackageOrigin(endpoint,admitted,accessKey),HfScope.REGION,admitted.provider.bucket,admitted.provider.vault,
            accessKey,secret,null,newClient(dns,null,socketFactory,trust,callSeconds),clock,admitted,null);
    }
    private static String testPackageOrigin(String endpoint,CloudPackages.Permit admitted,String accessKey)throws IOException{
        CloudPackages.require(endpoint!=null&&endpoint.matches("https://s3\\.fixture\\.test:[0-9]{1,5}/?")&&
            admitted!=null&&admitted.credential(accessKey));return endpoint;
    }

    static S3Https renewal(CloudPackageRenewal.Request admitted,String access,byte[] secret,SocketFactory route,Dns dns)throws IOException{
        CloudPackages.require(admitted!=null&&admitted.credential(access)&&route!=null&&dns!=null);
        CloudAdmission.Scope p=admitted.provider;
        return new S3Https(HfScope.origin(p.namespace),HfScope.REGION,p.bucket,p.vault,access,secret,null,
            newClient(dns,route,null,null,10),Instant::now,null,admitted);
    }

    static S3Https renewalFixture(String endpoint,CloudPackageRenewal.Request admitted,String access,byte[] secret,Dns dns,
                                  SSLSocketFactory socketFactory,X509TrustManager trust,Supplier<Instant> clock)throws IOException{
        CloudPackages.require(endpoint!=null&&endpoint.matches("https://s3\\.fixture\\.test:[0-9]{1,5}/?")&&
            admitted!=null&&admitted.credential(access));
        CloudAdmission.Scope p=admitted.provider;
        return new S3Https(endpoint,HfScope.REGION,p.bucket,p.vault,access,secret,null,
            newClient(dns,null,socketFactory,trust,10),clock,null,admitted);
    }

    private S3Https(String endpoint,String region,String bucket,String vaultId,String accessKey,byte[] secret,
                    String sessionToken,OkHttpClient client,Supplier<Instant> clock,CloudPackages.Permit packages,
                    CloudPackageRenewal.Request renewal){
        authority=authority(endpoint);
        origin="https://"+authority;
        if(region==null||!region.matches("[a-z0-9][a-z0-9-]{0,62}")||bucket==null
            ||!bucket.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,253}")||bucket.contains("..")
            ||vaultId==null||!vaultId.matches("[0-9a-f]{32}"))
            throw new IllegalArgumentException("Invalid S3 scope");
        if(accessKey==null||!accessKey.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{7,127}")
            ||secret==null||secret.length<16||secret.length>256||!safeAscii(secret)
            ||sessionToken!=null&&!sessionToken.matches("[!-~]{1,4096}"))
            throw new IllegalArgumentException("Invalid S3 credentials");
        this.bucket=bucket;this.region=region;this.accessKey=accessKey;
        this.secret=secret.clone();this.sessionToken=sessionToken;
        namespace="space-v1/"+vaultId+"/";this.client=client;this.clock=clock;this.packages=packages;this.renewal=renewal;
    }

    private static boolean safeAscii(byte[] b){
        for(byte c:b)if(c<33||c>126)return false;
        return true;
    }
    private static String authority(String input){
        try{
            if(input==null||input.length()>280)throw new URISyntaxException("","Missing origin");
            URI uri=new URI(input);
            String host=uri.getHost();
            int port=uri.getPort();
            if(host==null||!"https".equals(uri.getScheme())||uri.getRawUserInfo()!=null
                ||uri.getRawFragment()!=null||uri.getRawQuery()!=null||!uri.getRawPath().matches("/?")
                ||port<-1||port==0||port>65535||!uri.getRawAuthority().equals(host+(port<0?"":":"+port)))
                throw new URISyntaxException("","Invalid origin");
            host=host.toLowerCase(Locale.ROOT);
            if(host.length()>253||!DNS.matcher(host).matches()||host.matches("[0-9.]+")
                    ||host.endsWith(".localhost")||host.endsWith(".local"))
                throw new URISyntaxException("","Invalid DNS name");
            return port<0||port==443?host:host+":"+port;
        }catch(URISyntaxException invalid){throw new IllegalArgumentException("Invalid HTTPS S3 origin");}
    }

    private static OkHttpClient newClient(Dns dns,SocketFactory route,SSLSocketFactory factory,X509TrustManager trust,int callSeconds){
        OkHttpClient.Builder builder=new OkHttpClient.Builder()
            .dns(dns).proxy(Proxy.NO_PROXY).cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectionSpecs(Collections.singletonList(ConnectionSpec.MODERN_TLS))
            .connectTimeout(10,TimeUnit.SECONDS).readTimeout(15,TimeUnit.SECONDS)
            .writeTimeout(15,TimeUnit.SECONDS).callTimeout(callSeconds,TimeUnit.SECONDS)
            .addNetworkInterceptor(chain->{
                Response response=chain.proceed(chain.request());
                // OkHttp 3.14.9 can follow Retry-After: 0 on 503 even with retries off.
                return response.code()==503?response.newBuilder().removeHeader("Retry-After").build():response;
            });
        if(route!=null)builder.socketFactory(route);
        if(factory!=null)builder.sslSocketFactory(factory,trust);
        return builder.build();
    }
    private String path(String expected,String key,boolean list)throws IOException{
        if(packages!=null||renewal!=null||!bucket.equals(expected)||key==null||key.length()>512||!key.startsWith(namespace)
            ||!(list?PREFIX:KEY).matcher(key.substring(namespace.length())).matches())
            throw new IOException("S3 scope mismatch");
        return "/"+S3SigV4.encode(bucket,false)+(list?"":"/"+S3SigV4.encode(key,true));
    }
    private synchronized Map<String,String> sign(String verb,String path,String query,String range,byte[] body)throws IOException{
        if(closed)throw new IOException("S3 client closed");
        return S3SigV4.sign(verb,path,query,authority,region,accessKey,secret,sessionToken,range,body,clock.get());
    }
    @Override public void putObject(String bucket,String key,byte[] encryptedBody)throws IOException{
        String path=path(bucket,key,false);
        // Pack frame nonces are derived, not embedded. A final frame may seal one byte.
        int minimum=key.contains("/pack/")?PackedFiles.TAG+1:Vault.NONCE+Vault.TAG;
        if(encryptedBody==null||encryptedBody.length<minimum||encryptedBody.length>objectLimit(key))
            throw new IOException("S3 object size out of bounds");
        byte[] staged=encryptedBody.clone();
        try{
            if(!key.endsWith(S3SigV4.sha256(staged)))throw new IOException("S3 staged object digest mismatch");
            exchange("PUT",path,"",null,staged,200,0,null);
        }finally{Arrays.fill(staged,(byte)0);}
    }
    @Override public InputStream getObject(String bucket,String key)throws IOException{
        return new ByteArrayInputStream(exchange("GET",path(bucket,key,false),"",null,null,200,objectLimit(key),null));
    }
    // A ciphertext slice is NOT AEAD/authenticated plaintext. The higher layer
    // must verify independent sealed frames or the whole content-addressed object.
    byte[] getRange(String bucket,String key,long first,int count,long total)throws IOException{
        if(first<0||count<=0||count>OBJECT_LIMIT||total<=0||first>=total||count>total-first)
            throw new IOException("Invalid S3 byte range");
        String interval=first+"-"+(first+count-1);
        return exchange("GET",path(bucket,key,false),"","bytes="+interval,null,206,count,"bytes "+interval+"/"+total);
    }
    @Override public S3Store.Page listObjectsV2(String bucket,String prefix,String continuation,int pageSize)throws IOException{
        String path=path(bucket,prefix,true);
        if(pageSize<=0||pageSize>1000||continuation!=null&&!token(continuation))
            throw new IOException("Invalid S3 listing request");
        Map<String,String> params=new HashMap<>();
        params.put("list-type","2");params.put("max-keys",Integer.toString(pageSize));params.put("prefix",prefix);
        if(continuation!=null)params.put("continuation-token",continuation);
        byte[] xml=exchange("GET",path,S3SigV4.query(params),null,null,200,LIST_LIMIT,null);
        return parse(xml,bucket,prefix,pageSize);
    }

    byte[] getBounded(String bucket,String key,int requested)throws IOException{
        if(requested<1||requested>objectLimit(key))throw new IOException("S3 object size out of bounds");
        return exchange("GET",path(bucket,key,false),"",null,null,200,requested,null);
    }

    boolean renewalScope(CloudPackageRenewal.Request admitted){return renewal!=null&&admitted==renewal;}
    byte[] getRenewal(CloudPackageRenewal.Request request,BooleanSupplier live)throws IOException{
        CloudPackages.require(renewalScope(request)&&live!=null);
        String path="/"+S3SigV4.encode(bucket,false)+"/"+S3SigV4.encode(request.key,true);
        return exchange("GET",path,"",null,null,200,CloudPackageCohort.CAP,null,live);
    }

    boolean packageScope(CloudPackages.Permit admitted){return admitted!=null&&admitted==packages;}
    private String packagePath(CloudPackages.Address entry)throws IOException{
        CloudPackages.require(entry!=null&&packageScope(entry.permit));
        return "/"+S3SigV4.encode(bucket,false)+"/"+S3SigV4.encode(entry.key,true);
    }
    S3Store.Page listPackageHeads(CloudPackages.Permit permit,long floor,String cursor,int limit,BooleanSupplier live)throws IOException{
        CloudPackages.require(packageScope(permit)&&floor>=0&&limit>=1&&limit<=128&&live!=null&&(cursor==null||token(cursor)));
        String prefix=permit.headPrefix();
        Map<String,String> params=new HashMap<>();
        params.put("list-type","2");params.put("max-keys",Integer.toString(limit));params.put("prefix",prefix);
        if(cursor!=null)params.put("continuation-token",cursor);
        else if(floor>0)params.put("start-after",prefix+String.format(Locale.ROOT,"%019d",floor));
        byte[] xml=exchange("GET","/"+S3SigV4.encode(bucket,false),S3SigV4.query(params),null,null,200,LIST_LIMIT,null,live);
        return parse(xml,bucket,prefix,limit);
    }
    byte[] getPackage(CloudPackages.Address entry,int requested,BooleanSupplier live)throws IOException{
        String path=packagePath(entry);
        CloudPackages.require(live!=null&&requested>=entry.minimum()&&requested<=entry.limit()&&
            (!entry.data()||entry.permit.writes));
        return exchange("GET",path,"",null,null,200,requested,null,live);
    }
    byte[] rangePackage(CloudPackages.Address entry,long first,int count,long total,BooleanSupplier live)throws IOException{
        String path=packagePath(entry);
        CloudPackages.require(live!=null&&entry.data()&&first>=0&&count>=17&&count<=entry.maximumFrame()&&
            total<=entry.limit()&&total>=count&&first<=total-count);
        String interval=first+"-"+(first+count-1);
        return exchange("GET",path,"","bytes="+interval,null,206,count,"bytes "+interval+"/"+total,live);
    }
    void putPackage(CloudPackages.Address entry,byte[] encrypted,CloudPackageTransport.WriteLease lease)throws IOException{
        String path=packagePath(entry);
        CloudPackages.require(lease!=null&&entry.permit.writes&&encrypted!=null&&encrypted.length>=entry.minimum()&&encrypted.length<=entry.limit());
        lease.check(entry);
        byte[] staged=encrypted.clone();
        try{
            CloudPackages.require(entry.digest.equals(S3SigV4.sha256(staged)));
            CloudIndex.guard(lease::current);
            exchange("PUT",path,"",null,staged,200,0,null,lease::current);
        }finally{Arrays.fill(staged,(byte)0);}
    }

    private byte[] exchange(String verb,String path,String query,String range,byte[] payload,int status,int limit,
                            String expectedRange)throws IOException{
        return exchange(verb,path,query,range,payload,status,limit,expectedRange,null);
    }
    private byte[] exchange(String verb,String path,String query,String range,byte[] payload,int status,int limit,
                            String expectedRange,BooleanSupplier live)throws IOException{
        if(live!=null)CloudIndex.guard(live);
        if(!inFlight.tryAcquire())throw new IOException("S3 client busy");
        try{
            // The same percent-encoded ASCII URI is sent and signed. Never let
            // HttpUrl normalize the path or double-encode a continuation token.
            HttpUrl actual=HttpUrl.parse(origin+path+(query.isEmpty()?"":"?"+query));
            if(actual==null||!actual.encodedPath().equals(path)
                ||!(query.isEmpty()?actual.encodedQuery()==null:query.equals(actual.encodedQuery())))
                throw new IOException("S3 URL normalization failed");
            Request.Builder request=new Request.Builder().url(actual).header("Accept-Encoding","identity");
            for(Map.Entry<String,String> h:sign(verb,path,query,range,payload).entrySet())request.header(h.getKey(),h.getValue());
            if(payload!=null)request.put(new RequestBody(){
                @Override public MediaType contentType(){return OCTETS;}
                @Override public long contentLength(){return payload.length;}
                @Override public boolean isOneShot(){return true;}
                @Override public void writeTo(BufferedSink sink)throws IOException{sink.write(payload);}
            });
            Request next=request.build();
            final boolean follow=renewal==null&&HfScope.gateway(authority)&&HfScope.REGION.equals(region)&&
                    "GET".equals(verb)&&query.isEmpty()&&payload==null;
            for(int hop=0;;hop++){
            if(live!=null)CloudIndex.guard(live);
            Call call=newCall(next);
            try(Response response=call.execute()){
                if(closed)throw new IOException();
                if(follow&&hop<3&&(response.code()==302||response.code()==307)){
                    if(live!=null)CloudIndex.guard(live);
                    if(response.headers("Location").size()!=1)throw new InvalidResponse();
                    next=HfScope.download(response.header("Location"),range);
                    continue;
                }
                // A missing CDN target is not evidence that the S3 key is absent.
                if(hop>0&&response.code()==404)throw new InvalidResponse();
                if(response.code()!=status)throw new Status(response.code());
                List<String> encodings=response.headers("Content-Encoding");
                if(!encodings.isEmpty()&&(encodings.size()!=1||!"identity".equalsIgnoreCase(encodings.get(0))))
                    throw new InvalidResponse();
                List<String> ranges=response.headers("Content-Range");
                if(expectedRange==null?!ranges.isEmpty():ranges.size()!=1||!expectedRange.equals(ranges.get(0)))
                    throw new InvalidResponse();
                ResponseBody body=response.body();
                if(body==null)throw new InvalidResponse();
                long length=body.contentLength();
                if(response.headers("Content-Length").size()>1||length>limit
                    ||length>=0&&expectedRange!=null&&length!=limit)
                    throw new InvalidResponse();
                byte[] result=bounded(body.byteStream(),limit);
                if(length>=0&&result.length!=length||expectedRange!=null&&result.length!=limit||closed)
                    throw new InvalidResponse();
                if(live!=null&&!live.getAsBoolean()){
                    Arrays.fill(result,(byte)0);throw new java.io.InterruptedIOException("Cloud work paused");
                }
                return result;
            }catch(Status typed){throw typed;}
            catch(InvalidResponse malformed){throw new IOException("Invalid S3 response");}
            catch(java.io.InterruptedIOException timeout){
                if(live!=null&&!live.getAsBoolean())throw new java.io.InterruptedIOException("Cloud work paused");
                if(!closed&&!Thread.currentThread().isInterrupted())throw new Timeout();
                throw new IOException("S3 HTTPS request failed");
            }
            catch(IOException|RuntimeException transport){throw new IOException("S3 HTTPS request failed");}
            finally{finish(call);}
            }
        }finally{inFlight.release();}
    }
    private synchronized Call newCall(Request request)throws IOException{
        if(closed)throw new IOException("S3 client closed");
        Call call=client.newCall(request);
        calls.add(call);
        return call;
    }
    private synchronized void finish(Call call){calls.remove(call);}
    private static byte[] bounded(InputStream in,int max)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream(Math.min(max,8192));
        byte[] buf=new byte[Math.min(Math.max(1,max),8192)];
        while(out.size()<max){
            int n=in.read(buf,0,Math.min(buf.length,max-out.size()));
            if(n<0)return out.toByteArray();
            if(n==0)throw new InvalidResponse();
            out.write(buf,0,n);
        }
        if(in.read()!=-1)throw new InvalidResponse();
        return out.toByteArray();
    }
    static final class Timeout extends IOException{
        Timeout(){super("S3 HTTPS timeout");}
    }
    static final class Status extends IOException{
        final int code;
        Status(int code){super("S3 HTTP "+code);this.code=code;}
    }
    private static final class InvalidResponse extends IOException{}
    private static boolean token(String text){
        return !text.isEmpty()&&text.length()<=4096&&text.getBytes(StandardCharsets.UTF_8).length<=4096
            &&text.codePoints().noneMatch(c->Character.isISOControl(c)||c>=0xd800&&c<=0xdfff);
    }
    private static S3Store.Page parse(byte[] bytes,String bucket,String prefix,int count)throws IOException{
        try{
            // Decode as strict UTF-8 before parsing so markup cannot be hidden
            // by another encoding. DTDs/entities, CDATA and comments are not
            // part of S3's list response. No external I/O even on XML errors.
            String xml=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            if(xml.indexOf("<!")>=0)throw new SAXException();
            if(xml.startsWith("\ufeff"))xml=xml.substring(1);
            SAXParserFactory factory=SAXParserFactory.newInstance();factory.setNamespaceAware(true);
            XMLReader reader=factory.newSAXParser().getXMLReader();
            ListXml handler=new ListXml(bucket,prefix,count);
            reader.setContentHandler(handler);reader.setErrorHandler(handler);
            reader.setEntityResolver((pub,sys)->{throw new SAXException();});
            reader.parse(new InputSource(new StringReader(xml)));
            if(handler.truncated==null||handler.truncated!=(handler.next!=null))throw new SAXException();
            return new S3Store.Page(Collections.unmodifiableList(handler.keys),handler.truncated,handler.next);
        }catch(Exception invalid){throw new IOException("Invalid S3 listing");}
    }

    private static final class ListXml extends DefaultHandler{
        final String bucket,prefix;
        final int maximum;
        final List<String> keys=new ArrayList<>();
        private String namespace="",field;
        private StringBuilder text;
        private int depth,elements,capture;
        private boolean contents,contentKey,prefixSeen,bucketSeen;
        Boolean truncated;
        String next;
        ListXml(String bucket,String prefix,int maximum){this.bucket=bucket;this.prefix=prefix;this.maximum=maximum;}
        @Override public void startElement(String uri,String local,String qualified,Attributes attrs)throws SAXException{
            if(++depth>16||++elements>20_000||capture!=0||attrs.getLength()>64)throw new SAXException();
            if(depth==1){
                if(!local.equals("ListBucketResult")||!uri.isEmpty()&&!uri.equals(XML_NS))throw new SAXException();
                namespace=uri;return;
            }
            if(!namespace.equals(uri))throw new SAXException();
            if(depth==2&&local.equals("Contents")){
                if(keys.size()>=maximum)throw new SAXException();
                contents=true;contentKey=false;return;
            }
            if(depth==3&&contents&&local.equals("Key")
                    ||depth==2&&("Name".equals(local)||"Prefix".equals(local)||"IsTruncated".equals(local)
                                  ||"NextContinuationToken".equals(local))){
                field=local;capture=depth;text=new StringBuilder();
            }
        }
        @Override public void characters(char[] ch,int start,int length)throws SAXException{
            if(capture!=0){
                if(length>4096-text.length())throw new SAXException();
                text.append(ch,start,length);
            }
        }
        @Override public void endElement(String uri,String local,String qualified)throws SAXException{
            if(capture==depth){
                String value=text.toString();capture=0;
                switch(field){
                    case "Key":
                        if(contentKey||value.length()>512||!value.startsWith(prefix)
                            ||!value.substring(prefix.length()).matches("[0-9]{19}-[0-9a-f]{64}"))
                            throw new SAXException();
                        keys.add(value);contentKey=true;break;
                    case "Name":
                        if(bucketSeen||!bucket.equals(value))throw new SAXException();
                        bucketSeen=true;break;
                    case "Prefix":
                        if(prefixSeen||!prefix.equals(value))throw new SAXException();
                        prefixSeen=true;break;
                    case "IsTruncated":
                        if(truncated!=null||!"true".equals(value)&&!"false".equals(value))throw new SAXException();
                        truncated=Boolean.valueOf(value);break;
                    default:
                        if(next!=null||!token(value))throw new SAXException();
                        next=value;
                }
            }
            if(depth==2&&contents){
                if(!contentKey)throw new SAXException();
                contents=false;
            }
            depth--;
        }
    }

    @Override public synchronized void close(){
        closed=true;sessionToken=null;Arrays.fill(secret,(byte)0);
        // Tracked before execute(): close cannot race a signed but not yet
        // dispatched call. OkHttp may already be transmitting an active call.
        for(Call c:calls)c.cancel();
        client.connectionPool().evictAll();
    }
}
