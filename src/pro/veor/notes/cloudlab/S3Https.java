package pro.veor.notes.cloudlab;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.Proxy;
import java.net.InetSocketAddress;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.net.SocketFactory;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.X509TrustManager;
import javax.xml.parsers.SAXParserFactory;
import okhttp3.Authenticator;
import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.ConnectionSpec;
import okhttp3.CookieJar;
import okhttp3.Dns;
import okhttp3.EventListener;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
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
import static pro.veor.notes.cloudlab.CloudTransport.*;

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
    private static final int CONTROL_CALL_SECONDS=45, BULK_PACK_THRESHOLD=2*PackedFiles.BLOCK;

    private final String origin,authority,bucket,namespace,region,accessKey;
    private final byte[] secret;
    private String sessionToken;
    private volatile boolean closed;
    private final OkHttpClient client;
    private OkHttpClient bufferedUploadClient;
    private volatile BooleanSupplier bufferedWriteProbe;
    void enableBufferedWriteProbe(BooleanSupplier allowance){bufferedWriteProbe=allowance;}
    private synchronized OkHttpClient bufferedUploadClient()throws IOException{
        if(closed)throw new IOException("S3 client closed");
        if(bufferedUploadClient==null)bufferedUploadClient=client.newBuilder()
            // Never change a normal or multiplexed connection's socket buffer.
            .connectionPool(new ConnectionPool(0,1,TimeUnit.SECONDS))
            .protocols(Collections.singletonList(Protocol.HTTP_1_1))
            .addNetworkInterceptor(chain->{
                if(chain.connection()!=null)try{chain.connection().socket().setSendBufferSize(64*1024);}
                catch(java.net.SocketException unsupported){/* Retain ordinary socket behavior. */}
                return chain.proceed(chain.request());
            }).build();
        return bufferedUploadClient;
    }
    private volatile CloudDiagnostic observer;
    void observe(CloudDiagnostic observer){this.observer=observer;}
    void confirmedCopy(int bytes){
        CloudDiagnostic listener=observer;
        if(listener!=null)listener.confirmedCopy(bytes);
    }
    private final Supplier<Instant> clock;
    private final long controlNanos,bulkNanos;
    private static final class RecoveryBudget {
        final CloudTransport.BulkRecovery allowance;
        final long nanos;
        RecoveryBudget(CloudTransport.BulkRecovery allowance,long nanos){this.allowance=allowance;this.nanos=nanos;}
    }
    private volatile RecoveryBudget recovery;
    void enableProgressingBulkRecovery(CloudTransport.BulkRecovery allowance){
        enableProgressingBulkRecovery(allowance,CloudTransport.PROGRESSING_BULK_CALL_SECONDS);
    }
    /** The isolated TLS fixture scales both caps through the same admission path. */
    void enableProgressingBulkRecovery(CloudTransport.BulkRecovery allowance,int recoverySeconds){
        long nanos=TimeUnit.SECONDS.toNanos(recoverySeconds);
        if(allowance==null||nanos<=bulkNanos||recoverySeconds>CloudTransport.PROGRESSING_BULK_CALL_SECONDS)
            throw new IllegalArgumentException("Invalid bounded bulk recovery");
        recovery=new RecoveryBudget(allowance,nanos);
    }
    private static final Pattern PACK_DIGEST=Pattern.compile("/pack/([0-9a-f]{64})\\z");
    static String packDigest(String key){
        java.util.regex.Matcher m=PACK_DIGEST.matcher(key);
        return m.find()?m.group(1):null;
    }
    void verifiedPack(String key,int size){
        RecoveryBudget retry=recovery;
        if(retry!=null&&size>=BULK_PACK_THRESHOLD)retry.allowance.verified(packDigest(key));
    }
    private static final class BodyProgress {
        private int bytes;
        private long last;
        void received(int count){bytes+=count;last=System.nanoTime();}
        boolean started(){return bytes>=64*1024;}
        boolean recent(){return started()&&System.nanoTime()-last<=TimeUnit.SECONDS.toNanos(12);}
    }
    static final int TINY_PAYLOAD_MAX=256*1024+PackedFiles.TAG;
    static final int ORDINARY_CALLS=4, TINY_CALLS=8;
    private final Semaphore inFlight=new Semaphore(TINY_CALLS);
    private final Semaphore ordinaryInFlight=new Semaphore(ORDINARY_CALLS);
    private final Set<Call> calls=new HashSet<>();

    S3Https(String endpoint,String region,String bucket,String vaultId,String accessKey,byte[] secret,String sessionToken){
        this(endpoint,region,bucket,vaultId,accessKey,secret,sessionToken,newClient(Dns.SYSTEM,null,null,null),
            CONTROL_CALL_SECONDS,BULK_CALL_SECONDS,Instant::now);
    }

    S3Https(String endpoint,String region,String bucket,String vaultId,String accessKey,byte[] secret,
             SocketFactory route,Dns dns){
        this(endpoint,region,bucket,vaultId,accessKey,secret,null,
             newClient(dns,route,null,null),CONTROL_CALL_SECONDS,BULK_CALL_SECONDS,Instant::now);
    }

    /** Test seam for an isolated TLS fixture. No HTTP, redirect or trust bypass. */
    S3Https(String endpoint,String region,String bucket,String vaultId,String accessKey,byte[] secret,String sessionToken,
             Dns dns,SSLSocketFactory socketFactory,X509TrustManager trust,int callSeconds,Supplier<Instant> clock){
        this(endpoint,region,bucket,vaultId,accessKey,secret,sessionToken,dns,socketFactory,trust,callSeconds,callSeconds,clock);
    }
    S3Https(String endpoint,String region,String bucket,String vaultId,String accessKey,byte[] secret,String sessionToken,
             Dns dns,SSLSocketFactory socketFactory,X509TrustManager trust,int callSeconds,int bulkSeconds,Supplier<Instant> clock){
        this(endpoint,region,bucket,vaultId,accessKey,secret,sessionToken,newClient(dns,null,socketFactory,trust),callSeconds,bulkSeconds,clock);
    }

    private S3Https(String endpoint,String region,String bucket,String vaultId,String accessKey,byte[] secret,
                    String sessionToken,OkHttpClient client,int callSeconds,int bulkSeconds,Supplier<Instant> clock){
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
        if(callSeconds<1||bulkSeconds<callSeconds||bulkSeconds>BULK_CALL_SECONDS)
            throw new IllegalArgumentException("Invalid S3 deadlines");
        controlNanos=TimeUnit.SECONDS.toNanos(callSeconds);
        bulkNanos=TimeUnit.SECONDS.toNanos(bulkSeconds);
        this.secret=secret.clone();this.sessionToken=sessionToken;
        namespace="space-v1/"+vaultId+"/";this.client=client;this.clock=clock;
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

    // A trace carries only an operation class and an I/O phase, never a URL,
    // part number, address, credentials or provider response text.
    private static final class CallPhase extends EventListener {
        private final AtomicBoolean headersStarted;
        private final CloudDiagnostic.Span span;
        volatile TimeoutPhase phase=TimeoutPhase.CONNECT;
        CallPhase(AtomicBoolean headersStarted,CloudDiagnostic.Span span){this.headersStarted=headersStarted;this.span=span;}
        private void observe(CloudDiagnostic.Stage observed){if(span!=null)span.phase(observed);}
        @Override public void requestHeadersStart(Call call){
            if(headersStarted!=null)headersStarted.set(true);
            phase=TimeoutPhase.SEND_BODY;
            observe(CloudDiagnostic.Stage.HEADERS);
        }
        @Override public void dnsStart(Call call,String ignored){phase=TimeoutPhase.DNS;observe(CloudDiagnostic.Stage.DNS);}
        @Override public void connectStart(Call call,InetSocketAddress ignored,Proxy proxy){
            phase=TimeoutPhase.CONNECT;observe(CloudDiagnostic.Stage.CONNECT);
        }
        @Override public void secureConnectStart(Call call){phase=TimeoutPhase.TLS;observe(CloudDiagnostic.Stage.TLS);}
        @Override public void requestHeadersEnd(Call call,Request request){
            phase=TimeoutPhase.RESPONSE_HEADERS;
            if(request.body()==null)observe(CloudDiagnostic.Stage.RESPONSE);
        }
        @Override public void requestBodyStart(Call call){phase=TimeoutPhase.SEND_BODY;observe(CloudDiagnostic.Stage.SEND);}
        @Override public void requestBodyEnd(Call call,long bytes){
            phase=TimeoutPhase.RESPONSE_HEADERS;
            if(span!=null)span.sent(bytes);
            observe(CloudDiagnostic.Stage.RESPONSE);
        }
        @Override public void responseHeadersStart(Call call){phase=TimeoutPhase.RESPONSE_HEADERS;observe(CloudDiagnostic.Stage.RESPONSE);}
        @Override public void responseBodyStart(Call call){phase=TimeoutPhase.RECEIVE_BODY;}
    }
    private static OkHttpClient newClient(Dns dns,SocketFactory route,SSLSocketFactory factory,X509TrustManager trust){
        OkHttpClient.Builder builder=new OkHttpClient.Builder()
            .dns(dns).proxy(Proxy.NO_PROXY).cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectionSpecs(Collections.singletonList(ConnectionSpec.MODERN_TLS))
            .connectTimeout(10,TimeUnit.SECONDS).readTimeout(15,TimeUnit.SECONDS)
            .writeTimeout(15,TimeUnit.SECONDS)
            .eventListenerFactory(call->call.request().tag(CallPhase.class))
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
        if(!bucket.equals(expected)||key==null||key.length()>512||!key.startsWith(namespace)
            ||!(list?PREFIX:KEY).matcher(key.substring(namespace.length())).matches())
            throw new IOException("S3 scope mismatch");
        return "/"+S3SigV4.encode(bucket,false)+(list?"":"/"+S3SigV4.encode(key,true));
    }
    private synchronized Map<String,String> sign(String verb,String path,String query,String range,byte[] body)throws IOException{
        if(closed)throw new IOException("S3 client closed");
        return S3SigV4.sign(verb,path,query,authority,region,accessKey,secret,sessionToken,range,body,clock.get());
    }
    @Override public void putObject(String bucket,String key,byte[] encryptedBody)throws IOException{
        putObject(bucket,key,encryptedBody,null);
    }
    void putObject(String bucket,String key,byte[] encryptedBody,CloudTransport.SendFence fence)throws IOException{
        AtomicBoolean headersStarted=fence==null?null:new AtomicBoolean();
        try{upload(bucket,key,encryptedBody,headersStarted,false);}
        catch(IOException|RuntimeException failure){
            // Exact prior-fence state is preserved by the caller. A one-shot
            // PUT without even a request-header start did not send a request.
            if(fence!=null&&!headersStarted.get()){
                try{fence.unsent();}catch(IOException durable){failure.addSuppressed(durable);}
            }
            throw failure;
        }
    }
    void putObject(String bucket,String key,byte[] encryptedBody,boolean tiny)throws IOException{
        upload(bucket,key,encryptedBody,null,tiny);
    }
    private void upload(String bucket,String key,byte[] encryptedBody,AtomicBoolean headersStarted,boolean tiny)throws IOException{
        String path=path(bucket,key,false);
        // Pack frame nonces are derived, not embedded. A final frame may seal one byte.
        int minimum=key.contains("/pack/")?PackedFiles.TAG+1:Vault.NONCE+Vault.TAG;
        if(encryptedBody==null||encryptedBody.length<minimum||encryptedBody.length>objectLimit(key))
            throw new IOException("S3 object size out of bounds");
        byte[] staged=encryptedBody.clone();
        try{
            if(!key.endsWith(S3SigV4.sha256(staged)))throw new IOException("S3 staged object digest mismatch");
            exchange("PUT",path,"",null,staged,200,0,null,headersStarted,tiny);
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
        return getBounded(bucket,key,requested,false);
    }
    byte[] getBounded(String bucket,String key,int requested,boolean tiny)throws IOException{
        if(requested<1||requested>objectLimit(key))throw new IOException("S3 object size out of bounds");
        return exchange("GET",path(bucket,key,false),"",null,null,200,requested,null,null,tiny);
    }

    private byte[] exchange(String verb,String path,String query,String range,byte[] payload,int status,int limit,
                            String expectedRange)throws IOException{
        return exchange(verb,path,query,range,payload,status,limit,expectedRange,null,false);
    }
    private byte[] exchange(String verb,String path,String query,String range,byte[] payload,int status,int limit,
                            String expectedRange,AtomicBoolean headersStarted,boolean tiny)throws IOException{
        if(tiny){
            String keyPrefix="/"+S3SigV4.encode(bucket,false)+"/"+namespace;
            if(headersStarted!=null||range!=null||!query.isEmpty()||!(path.startsWith(keyPrefix+"pack/")||path.startsWith(keyPrefix+"meta/"))
                    ||(payload==null?limit:payload.length)>TINY_PAYLOAD_MAX)throw new IOException("S3 small wave out of bounds");
        }
        if(!tiny&&!ordinaryInFlight.tryAcquire())throw new IOException("S3 client busy");
        if(!inFlight.tryAcquire()){
            if(!tiny)ordinaryInFlight.release();
            throw new IOException("S3 client busy");
        }
        CloudTransport.BulkRecovery.Ticket extra=null;
        long wireStart=0;
        String completedDigest=null;
        CloudDiagnostic listener=observer;
        CloudDiagnostic.Span observed=null;
        try{
            // The same percent-encoded ASCII URI is sent and signed. Never let
            // HttpUrl normalize the path or double-encode a continuation token.
            HttpUrl actual=HttpUrl.parse(origin+path+(query.isEmpty()?"":"?"+query));
            if(actual==null||!actual.encodedPath().equals(path)
                ||!(query.isEmpty()?actual.encodedQuery()==null:query.equals(actual.encodedQuery())))
                throw new IOException("S3 URL normalization failed");
            // The bucket itself can be called "pack". Classify only the key.
            String digest=packDigest(path);
            boolean pack=digest!=null;
            boolean bulk=pack&&range==null&&(payload==null?limit:payload.length)>=BULK_PACK_THRESHOLD;
            BodyProgress bodyProgress=bulk?new BodyProgress():null;
            TimeoutRequest operation=payload!=null?TimeoutRequest.UPLOAD:!query.isEmpty()?TimeoutRequest.LIST:
                range!=null?TimeoutRequest.GET_RANGE:pack?TimeoutRequest.VERIFY_PACK:TimeoutRequest.GET_OBJECT;
            final CloudDiagnostic.Span span=observed=listener==null?null:listener.start(operation,bulk,CloudDiagnostic.classify(path,pack));
            Request.Builder request=new Request.Builder().url(actual).header("Accept-Encoding","identity");
            for(Map.Entry<String,String> h:sign(verb,path,query,range,payload).entrySet())request.header(h.getKey(),h.getValue());
            if(payload!=null)request.put(new RequestBody(){
                @Override public MediaType contentType(){return OCTETS;}
                @Override public long contentLength(){return payload.length;}
                @Override public boolean isOneShot(){return true;}
                @Override public void writeTo(BufferedSink sink)throws IOException{
                    if(bodyProgress==null){sink.write(payload);return;}
                    for(int i=0;i<payload.length;){
                        int n=Math.min(64*1024,payload.length-i);
                        sink.write(payload,i,n);
                        bodyProgress.received(n);
                        if(span!=null)span.moved(n);
                        i+=n;
                    }
                }
            });
            Request next=request.build();
            RecoveryBudget retry=recovery;
            if(bulk&&retry!=null)extra=retry.allowance.acquire();
            BooleanSupplier writeProbe=bufferedWriteProbe;
            boolean isolatedWrite=bulk&&payload!=null&&(extra!=null||writeProbe!=null&&writeProbe.getAsBoolean());
            OkHttpClient selected=isolatedWrite?bufferedUploadClient():client;
            wireStart=System.nanoTime();
            final long deadline=wireStart+(extra!=null?retry.nanos:bulk?bulkNanos:controlNanos);
            final boolean follow=HfScope.gateway(authority)&&HfScope.REGION.equals(region)&&
                    "GET".equals(verb)&&query.isEmpty()&&payload==null;
            for(int hop=0;;hop++){
            TimeoutRequest requestKind=hop==0?operation:TimeoutRequest.CDN_READ;
            long time=deadline-System.nanoTime();
            if(span!=null&&hop>0)span.redirect();
            CallPhase trace=new CallPhase(headersStarted,span);
            if(time<=0)throw new Timeout(requestKind,trace.phase,TimeoutKind.TOTAL_BUDGET,bulk,false,false);
            Call call=newCall(selected,next.newBuilder().tag(CallPhase.class,trace).build());
            call.timeout().timeout(time,TimeUnit.NANOSECONDS); // one shared bound across redirects
            try(Response response=call.execute()){
                if(closed)throw new IOException();
                if(follow&&hop<3&&(response.code()==302||response.code()==307)){
                    trace.observe(CloudDiagnostic.Stage.REDIRECT);
                    if(response.headers("Location").size()!=1)throw new InvalidResponse();
                    try{next=HfScope.download(response.header("Location"),range);}
                    catch(IOException malformed){throw new InvalidResponse();}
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
                if(payload==null)trace.observe(CloudDiagnostic.Stage.RECEIVE);
                CloudDiagnostic.Span receive=payload==null?span:null;
                byte[] result=length<0?bounded(body.byteStream(),limit,bodyProgress,receive):
                    fixed(body.byteStream(),(int)length,bodyProgress,receive);
                if(length>=0&&result.length!=length||expectedRange!=null&&result.length!=limit||closed)
                    throw new InvalidResponse();
                if(extra!=null&&(payload!=null||result.length==limit))completedDigest=digest;
                return result;
            }catch(Status typed){throw typed;}
            catch(InvalidResponse malformed){throw new RequestFailure(CloudTransport.TemporaryFailure.RESPONSE);}
            catch(java.io.InterruptedIOException timeout){
                if(!closed&&!Thread.currentThread().isInterrupted()){
                    TimeoutKind kind=timeout instanceof java.net.SocketTimeoutException&&System.nanoTime()<deadline
                        ?TimeoutKind.IO_STALL:TimeoutKind.TOTAL_BUDGET;
                    throw new Timeout(requestKind,trace.phase,kind,bulk,bodyProgress!=null&&bodyProgress.recent(),
                        bodyProgress!=null&&bodyProgress.started());
                }
                throw new IOException("S3 HTTPS request failed");
            }
            catch(IOException transport){
                // No original cause: OkHttp errors can contain private names or URLs.
                CloudTransport.TemporaryFailure kind=CloudTransport.TemporaryFailure.TRANSFER;
                if(transport instanceof java.net.UnknownHostException)kind=CloudTransport.TemporaryFailure.HOST_LOOKUP;
                else if(transport instanceof javax.net.ssl.SSLException||
                        trace.phase==TimeoutPhase.TLS)kind=CloudTransport.TemporaryFailure.SECURE_CONNECTION;
                else if(trace.phase==TimeoutPhase.CONNECT||
                        transport instanceof java.net.ConnectException||
                        transport instanceof java.net.NoRouteToHostException)
                    kind=CloudTransport.TemporaryFailure.CONNECTION;
                throw new RequestFailure(kind);
            }
            catch(RuntimeException transport){throw new IOException("S3 HTTPS request failed");}
            finally{finish(call);}
            }
        }catch(Observed error){
            if(observed!=null)error.diagnostic=observed.sample(error instanceof Status?((Status)error).code:0);
            throw error;
        }finally{
            if(observed!=null)listener.finish(observed);
            try{if(extra!=null)extra.finished(wireStart!=0&&System.nanoTime()-wireStart>=bulkNanos,completedDigest);}
            finally{inFlight.release();if(!tiny)ordinaryInFlight.release();}
        }
    }
    private synchronized Call newCall(OkHttpClient selected,Request request)throws IOException{
        if(closed)throw new IOException("S3 client closed");
        Call call=selected.newCall(request);
        calls.add(call);
        return call;
    }
    private synchronized void finish(Call call){calls.remove(call);}
    // A verified 8 MiB + tags pack crosses a doubling boundary in a growing
    // stream. With a bounded Content-Length, allocate exactly once instead.
    private static byte[] fixed(InputStream in,int length,BodyProgress progress,CloudDiagnostic.Span span)throws IOException{
        byte[] body=new byte[length];
        for(int p=0;p<length;){
            int n=in.read(body,p,length-p);
            if(n<=0)throw new InvalidResponse();
            if(progress!=null)progress.received(n);
            if(span!=null)span.moved(n);
            p+=n;
        }
        if(in.read()!=-1)throw new InvalidResponse();
        return body;
    }
    private static byte[] bounded(InputStream in,int max,BodyProgress progress,CloudDiagnostic.Span span)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream(Math.min(max,8192));
        byte[] buf=new byte[Math.min(Math.max(1,max),8192)];
        while(out.size()<max){
            int n=in.read(buf,0,Math.min(buf.length,max-out.size()));
            if(n<0)return out.toByteArray();
            if(n==0)throw new InvalidResponse();
            if(progress!=null)progress.received(n);
            if(span!=null)span.moved(n);
            out.write(buf,0,n);
        }
        if(in.read()!=-1)throw new InvalidResponse();
        return out.toByteArray();
    }
    static abstract class Observed extends IOException {
        transient CloudDiagnostic.Sample diagnostic;
        Observed(String message){super(message);}
    }
    static final class Timeout extends Observed{
        final TimeoutInfo info;
        Timeout(TimeoutRequest request,TimeoutPhase phase,TimeoutKind kind,boolean bulk,boolean progressingBody){
            this(request,phase,kind,bulk,progressingBody,progressingBody);
        }
        Timeout(TimeoutRequest request,TimeoutPhase phase,TimeoutKind kind,boolean bulk,boolean progressingBody,boolean bodyStarted){
            super("S3 HTTPS timeout");this.info=new TimeoutInfo(request,phase,kind,bulk,progressingBody,bodyStarted);
        }
    }
    static final class RequestFailure extends Observed {
        final CloudTransport.TemporaryFailure kind;
        RequestFailure(CloudTransport.TemporaryFailure kind){
            super(kind==CloudTransport.TemporaryFailure.RESPONSE?"Invalid S3 response":"S3 HTTPS request failed");
            this.kind=kind;
        }
    }
    static final class Status extends Observed{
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
        }catch(Exception invalid){throw new RequestFailure(CloudTransport.TemporaryFailure.RESPONSE);}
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
        if(bufferedUploadClient!=null)bufferedUploadClient.connectionPool().evictAll();
    }
}
