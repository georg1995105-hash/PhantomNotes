package pro.veor.notes.cloudlab;

import java.io.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.regex.*;

/** Explicit isolated pilot only. Never invoked by normal test/CI.
 * Reads a JSON array of 2 printable ASCII credentials from stdin, never argv. */
public final class HfPrivateSmoke{
  // JVM-only CI egress adapter. Android has no proxy/CA overrides. Preserve
  // both hostname checks and all S3 request/response/redirect restrictions.
  private static S3Https testClient(String origin,String bucket,String vault,String id,byte[] secret)throws Exception {
    String env=System.getenv("HTTPS_PROXY");
    if(env==null||env.isEmpty())return new S3Https(origin,HfScope.REGION,bucket,vault,id,secret,null);
    java.net.URI proxy=new java.net.URI(env);
    if(!"http".equals(proxy.getScheme())||proxy.getRawUserInfo()!=null||proxy.getPort()<=0)throw new IOException();
    java.security.KeyStore trust=java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
    trust.load(null,null);
    try(InputStream in=new FileInputStream(System.getenv("SSL_CERT_FILE"))){
      int n=0;
      for(java.security.cert.Certificate ca:java.security.cert.CertificateFactory.getInstance("X.509").generateCertificates(in))
        trust.setCertificateEntry("egress-"+(++n),ca);
    }
    javax.net.ssl.TrustManagerFactory tm=javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
    tm.init(trust);
    javax.net.ssl.X509TrustManager ca=(javax.net.ssl.X509TrustManager)tm.getTrustManagers()[0];
    javax.net.ssl.SSLContext context=javax.net.ssl.SSLContext.getInstance("TLS");context.init(null,tm.getTrustManagers(),null);
    try(S3Https base=new S3Https(origin,HfScope.REGION,bucket,vault,id,secret,null)){
      java.lang.reflect.Field f=S3Https.class.getDeclaredField("client");f.setAccessible(true);
      okhttp3.OkHttpClient client=((okhttp3.OkHttpClient)f.get(base)).newBuilder()
        .proxy(new java.net.Proxy(java.net.Proxy.Type.HTTP,new java.net.InetSocketAddress(proxy.getHost(),proxy.getPort())))
        .sslSocketFactory(context.getSocketFactory(),ca).eventListener(new okhttp3.EventListener(){
            @Override public void callFailed(okhttp3.Call call,IOException error){
              System.out.println("TLS/route: "+error.getClass().getSimpleName());
            }
        }).build();
      java.lang.reflect.Constructor<S3Https> ctor=S3Https.class.getDeclaredConstructor(String.class,String.class,String.class,
        String.class,String.class,byte[].class,String.class,okhttp3.OkHttpClient.class,java.util.function.Supplier.class);
      ctor.setAccessible(true);
      return ctor.newInstance(origin,HfScope.REGION,bucket,vault,id,secret,null,client,(java.util.function.Supplier<java.time.Instant>)java.time.Instant::now);
    }
  }
  public static void main(String[] args) {
    byte[] secret=null;
    String stage="scope";int code=1;
    try{
      if(args.length!=2||System.console()!=null)throw new IOException();
      String origin=HfScope.origin(args[0]),bucket=args[1];
      if(!bucket.matches("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]"))throw new IOException();
      String wire=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.US_ASCII)).readLine();
      Matcher match=Pattern.compile("\\s*\\[\\s*\"([A-Za-z0-9_-]{8,128})\"\\s*,\\s*\"([A-Za-z0-9+_=/.-]{16,256})\"\\s*\\]\\s*").matcher(wire);
      if(!match.matches())throw new IOException();
      secret=match.group(2).getBytes(StandardCharsets.US_ASCII);
      String vault=UUID.randomUUID().toString().replace("-","");
      byte[] body=new byte[128];new SecureRandom().nextBytes(body);
      String digest=S3SigV4.sha256(body),ns="space-v1/"+vault+"/";
      String key=ns+"blob/"+digest;
      try(S3Https api=testClient(origin,bucket,vault,match.group(1),secret)){
        stage="list";if(!api.listObjectsV2(bucket,ns+"catalog/"+digest+"/",null,10).keys.isEmpty())throw new IOException();
        stage="put";api.putObject(bucket,key,body);
        stage="get";if(!Arrays.equals(body,api.getBounded(bucket,key,body.length)))throw new IOException();
        stage="range";if(!Arrays.equals(Arrays.copyOfRange(body,3,44),api.getRange(bucket,key,3,41,body.length)))throw new IOException();
        stage="precondition";
        try{api.putObject(bucket,key,body);throw new IOException();}
        catch(S3Https.Status rejected){if(rejected.code!=412&&rejected.code!=409)throw rejected;}
        stage="readback";if(!Arrays.equals(body,api.getBounded(bucket,key,body.length)))throw new IOException();
        System.out.println("PASS list, conditional put, byte-exact get/range, replay denied, readback");code=0;
      }
    }catch(Exception fail){
      System.out.println("FAIL "+stage+(fail instanceof S3Https.Status?" HTTP "+((S3Https.Status)fail).code:" "+fail.getClass().getSimpleName()));
    }finally{if(secret!=null)Arrays.fill(secret,(byte)0);}
    System.exit(code);
  }
}
