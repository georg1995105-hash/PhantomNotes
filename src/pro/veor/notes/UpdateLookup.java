package pro.veor.notes;

import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import javax.net.ssl.SSLException;

/** Metadata only. APK verification and Android installation stay in NotesUpdate. */
final class UpdateLookup {
 static final String API="https://api.github.com/repos/georg1995105-hash/PhantomNotes/releases/latest";
 static final String WEB="https://github.com/georg1995105-hash/PhantomNotes/releases/";
 static final class BadHttp extends IOException {
  final int code;
  BadHttp(int status){code=status;}
 }
 private static final class Invalid extends IOException {}
 static final class Release {
  final String tag,url,hash;
  final long length;
  Release(String tag,String url,long length,String digest)throws IOException{
   if(!UpdatePolicy.validAsset(tag,url,length,digest))throw new Invalid();
   this.tag=tag;this.url=url;this.length=length;hash=digest.substring(7);
  }
 }
 interface ApiReader {Release parse(String json,String installed)throws Exception;}
 interface Opener {HttpURLConnection open(URL url)throws IOException;}
 private final Opener opener;
 private final int apiMs,webMs;
 UpdateLookup(){this(url->(HttpURLConnection)url.openConnection(),4000,8000);}
 UpdateLookup(Opener opener,int apiMs,int webMs){
  this.opener=opener;this.apiMs=apiMs;this.webMs=webMs;
 }

 // DNS and a trickling response can outlive socket timeouts. Never queue another
 // lookup behind them or allow a late result to overwrite the current decision.
 private static final ExecutorService IO=new ThreadPoolExecutor(0,2,20,TimeUnit.SECONDS,
     new SynchronousQueue<>(),r->{Thread t=new Thread(r,"NotesMetadata");t.setDaemon(true);return t;});
 private static <T> T bounded(int ms,Callable<T> read)throws Exception{
  Future<T> work;
  try{work=IO.submit(read);}
  catch(RejectedExecutionException busy){throw new SocketTimeoutException();}
  try{return work.get(ms,TimeUnit.MILLISECONDS);}
  catch(ExecutionException failed){
   Throwable cause=failed.getCause();
   if(cause instanceof Exception)throw (Exception)cause;
   throw new IllegalStateException(cause);
  }catch(TimeoutException timeout){throw new SocketTimeoutException();}
  finally{work.cancel(true);}
 }

 Release find(String installed,ApiReader reader)throws Exception{
  if(!UpdatePolicy.version(installed))throw new Invalid();
  String json;
  try{json=bounded(apiMs,()->{
   HttpURLConnection c=request(API,"GET",apiMs);
   try{return body(c,512*1024);}finally{c.disconnect();}
  });}
  catch(Invalid|SSLException invalid){throw invalid;}
  catch(IOException unavailable){
   if(unavailable instanceof BadHttp){
    int code=((BadHttp)unavailable).code;
    if(code!=403&&code!=408&&code!=429&&(code<500||code>599))throw unavailable;
   }
   return bounded(webMs,()->web(installed));
  }
  // An untrusted or malformed JSON release is never a reason to bypass policy.
  return reader.parse(json,installed);
 }
 static boolean newer(String tag,String installed)throws IOException{
  if(!UpdatePolicy.version(installed)||tag==null||!tag.startsWith("v")||!UpdatePolicy.version(tag.substring(1)))throw new Invalid();
  // A signed manual preview can legitimately run ahead of the public stable.
  // An equal or older VALID release is simply not an upgrade; never downgrade.
  return UpdatePolicy.newer(tag.substring(1),installed);
 }

 private Release web(String installed)throws IOException{
  HttpURLConnection latest=request(WEB+"latest","HEAD",webMs);
  String tag;
  try{
   int code=latest.getResponseCode();
   if(code!=302)throw new BadHttp(code);
   String location=latest.getHeaderField("Location"),prefix=WEB+"tag/";
   if(location==null||!location.startsWith(prefix))throw new Invalid();
   tag=location.substring(prefix.length());
  }finally{latest.disconnect();}
  if(!newer(tag,installed))return null;

  // Anchor both assets to that exact tag even if "latest" changes mid-check.
  String apk=UpdatePolicy.ROOT+tag+"/Notes.apk";
  HttpURLConnection side=asset(apk+".sha256","GET");
  String checksum;
  try{checksum=body(side,76);}finally{side.disconnect();}
  if(!checksum.matches("[0-9a-f]{64}  Notes\\.apk\\n"))throw new Invalid();
  HttpURLConnection head=asset(apk,"HEAD");
  try{
   requireOk(head);
   String size=head.getHeaderField("Content-Length");
   if(size==null||!size.matches("[1-9][0-9]{0,7}"))throw new Invalid();
   return new Release(tag,apk,Long.parseLong(size),"sha256:"+checksum.substring(0,64));
  }finally{head.disconnect();}
 }
 private HttpURLConnection asset(String url,String method)throws IOException{
  HttpURLConnection c=request(url,method,webMs);
  boolean direct=false;
  try{
   int code=c.getResponseCode();
   if(code==200){direct=true;return c;}
   if(code!=302)throw new BadHttp(code);
   String location=c.getHeaderField("Location");
   if(location==null||!location.startsWith("https://release-assets.githubusercontent.com/")&&
      !location.startsWith("https://objects.githubusercontent.com/"))throw new Invalid();
   url=location;
  }finally{if(!direct)c.disconnect();}
  return request(url,method,webMs); // no further redirects
 }
 private HttpURLConnection request(String url,String method,int ms)throws IOException{
  if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
  URL parsed=new URL(url);
  if(!UpdatePolicy.trustedHost(parsed)||parsed.getRef()!=null)throw new Invalid();
  HttpURLConnection c=opener.open(parsed);
  c.setInstanceFollowRedirects(false);c.setUseCaches(false);
  c.setRequestMethod(method);c.setConnectTimeout(Math.min(ms,4000));c.setReadTimeout(Math.min(ms,4000));
  c.setRequestProperty("User-Agent","PhantomNotes-Android");c.setRequestProperty("Accept-Encoding","identity");
  c.setRequestProperty("Cache-Control","no-cache");
  return c;
 }
 private static void requireOk(HttpURLConnection c)throws IOException{
  int code=c.getResponseCode();
  if(code!=200)throw new BadHttp(code);
  if(c.getHeaderField("Content-Range")!=null)throw new Invalid();
 }
 private static String body(HttpURLConnection c,int limit)throws IOException{
  requireOk(c);
  try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
   byte[] b=new byte[4096];int n;
   while((n=in.read(b,0,Math.min(b.length,limit+1-out.size())))!=-1){
    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
    if(n==0||out.size()+n>limit)throw new Invalid();
    out.write(b,0,n);
   }
   return out.toString("UTF-8");
  }
 }
}
