package pro.veor.notes;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.SSLHandshakeException;

/** Fake connections only. Every URL, method and body read is asserted. */
public class UpdateLookupTest {
 static final String API=UpdateLookup.API,LATEST=UpdateLookup.WEB+"latest",TAG=UpdateLookup.WEB+"tag/v1.5.26",
     APK=UpdatePolicy.ROOT+"v1.5.26/Notes.apk",HASH=String.join("",Collections.nCopies(64,"a")),
     SUM=HASH+"  Notes.apk\n",CDN="https://release-assets.githubusercontent.com/github-production-release-asset/1/",
     OTHER="https://objects.githubusercontent.com/github-production-release-asset/1/";
 static final UpdateLookup.ApiReader NO_JSON=(text,installed)->{throw new AssertionError("Unexpected JSON");};
 static int checked;
 static class Fake extends HttpURLConnection {
  String expected,body,redirect,length,range;
  int status,reads;
  IOException failure;
  CountDownLatch hang;
  boolean closed;
  Fake(String method,String url,int status)throws Exception{super(new URL(url));expected=method;this.status=status;}
  Fake to(String location){redirect=location;return this;}
  Fake body(String value){body=value;return this;}
  Fake length(String value){length=value;return this;}
  Fake fail(IOException e){failure=e;return this;}
  @Override public int getResponseCode()throws IOException{
   assert expected.equals(getRequestMethod())&&!getInstanceFollowRedirects()&&!getUseCaches();
   assert "identity".equals(getRequestProperty("Accept-Encoding"));
   assert "no-cache".equals(getRequestProperty("Cache-Control"));
   assert getConnectTimeout()>0&&getReadTimeout()>0&&!closed;
   if(hang!=null)for(;;)try{hang.await();break;}catch(InterruptedException ignored){} // model stuck DNS
   if(failure!=null)throw failure;
   return status;
  }
  @Override public InputStream getInputStream(){
   assert body!=null&&"GET".equals(getRequestMethod())&&!closed&&reads++==0;
   return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
  }
  @Override public String getHeaderField(String name){
   return "Location".equals(name)?redirect:"Content-Length".equals(name)?length:"Content-Range".equals(name)?range:null;
  }
  @Override public void connect(){throw new AssertionError();}
  @Override public void disconnect(){closed=true;}
  @Override public boolean usingProxy(){return false;}
 }
 static class Fixture implements UpdateLookup.Opener {
  List<Fake> all=new ArrayList<>();int used;
  Fake add(String method,String url,int status)throws Exception{
   Fake c=new Fake(method,url,status);all.add(c);return c;
  }
  @Override public synchronized HttpURLConnection open(URL url){
   if(used==all.size())throw new AssertionError("Unexpected request "+url);
   Fake next=all.get(used++);assert next.getURL().toString().equals(url.toString()):url;
   return next;
  }
  UpdateLookup.Release find()throws Exception{return new UpdateLookup(this,2000,2000).find("1.5.25",NO_JSON);}
  void done(){
   assert all.size()==used;
   for(Fake c:all)assert c.closed;
   checked++;
  }
  void reject()throws Exception{
   try{find();throw new AssertionError("Invalid metadata accepted");}catch(IOException expected){}
   done();
  }
 }
 static Fixture api(int code)throws Exception{Fixture f=new Fixture();f.add("GET",API,code);return f;}
 static Fixture next()throws Exception{
  Fixture f=api(429);f.add("HEAD",LATEST,302).to(TAG);return f;
 }
 static void primary()throws Exception{
  Fixture good=api(200);good.all.get(0).body("official response");
  UpdateLookup.Release result=new UpdateLookup(good,2000,2000).find("1.5.25",(json,version)->{
   assert json.equals("official response")&&version.equals("1.5.25");
   return new UpdateLookup.Release("v1.5.26",APK,7,"sha256:"+HASH);
  });
  assert result.length==7;good.done();
  Fixture malformed=api(200);malformed.all.get(0).body("invalid JSON");
  try{
   new UpdateLookup(malformed,2000,2000).find("1.5.25",(json,version)->{throw new IOException("invalid JSON");});
   throw new AssertionError();
  }catch(IOException expected){assert expected.getMessage().equals("invalid JSON");}
  malformed.done();
  Fixture longBody=api(200);longBody.all.get(0).body(String.join("",Collections.nCopies(8193,HASH)));longBody.reject();
  Fixture handshake=api(0);handshake.all.get(0).fail(new SSLHandshakeException("bad cert"));handshake.reject();
  for(int code:new int[]{301,302,307,401,404})api(code).reject();
 }
 static void available()throws Exception{
  Fixture f=api(0);f.all.get(0).fail(new SocketTimeoutException());
  f.add("HEAD",LATEST,302).to(TAG);
  f.add("GET",APK+".sha256",302).to(CDN+"checksum?expires=1");
  f.add("GET",CDN+"checksum?expires=1",200).body(SUM);
  f.add("HEAD",APK,302).to(OTHER+"apk?expires=1");
  f.add("HEAD",OTHER+"apk?expires=1",200).length("28650000");
  UpdateLookup.Release r=f.find();
  assert r.tag.equals("v1.5.26")&&r.url.equals(APK)&&r.length==28650000&&r.hash.equals(HASH);
  for(Fake c:f.all)assert c.reads==(c.body==null?0:1);
  f.done();
  for(int code:new int[]{403,408,429,500,502,503,504}){
   Fixture same=api(code);same.add("HEAD",LATEST,302).to(UpdateLookup.WEB+"tag/v1.5.25");
   assert same.find()==null;same.done();
  }
 }
 static void invalid()throws Exception{
  for(String tag:new String[]{null,TAG+"-beta",TAG+"?test",TAG+"/other",TAG+"#x",
                             TAG.replace("PhantomNotes","Other"),TAG.replace("github.com","github.com.invalid") }){
   Fixture f=api(503);f.add("HEAD",LATEST,302).to(tag);f.reject();
  }
  for(String target:new String[]{null,"https://github.com/owner/other","https://api.github.com/other",
    CDN.replace("https:","http:"),CDN.replace(".com/",".com:444/"),CDN.replace(".com/",".com@evil.test/"),
    CDN.replace(".com/",".com.evil.test/"),CDN+"file#fragment"}){
   Fixture f=next();f.add("GET",APK+".sha256",302).to(target);f.reject();
  }
  Fixture chain=next();chain.add("GET",APK+".sha256",302).to(CDN+"a");
  chain.add("GET",CDN+"a",302).to(CDN+"b");chain.reject();
  for(String body:new String[]{SUM+"x",HASH,SUM.replace("Notes.apk","Other.apk"),SUM.replace('a','z'),"",SUM+SUM}){
   Fixture f=next();f.add("GET",APK+".sha256",200).body(body);f.reject();
  }
  for(String length:new String[]{null,"0","-1","1.5","33554433","999999999999999999999"}){
   Fixture f=next();f.add("GET",APK+".sha256",200).body(SUM);f.add("HEAD",APK,200).length(length);f.reject();
  }
  Fixture partial=next();partial.add("GET",APK+".sha256",200).body(SUM);
  partial.add("HEAD",APK,200).length("100").range="bytes 0-99/900";partial.reject();
  Fixture both=api(0);both.all.get(0).fail(new UnknownHostException());both.add("HEAD",LATEST,503);both.reject();
 }
 static void installedAheadOfStable()throws Exception{
  // Both the real API comparison and trusted web fallback must report no update
  // for current public .44, manual .45, and a later manual .46. No asset fetch
  // or download is allowed merely because stable is older than the device.
  final String stable="v1.5.44";
  for(String installed:new String[]{"1.5.44","1.5.45","1.5.46"}){
   assert !UpdateLookup.newer(stable,installed);
   Fixture api=api(200);api.all.get(0).body("official stable .44");
   assert new UpdateLookup(api,2000,2000).find(installed,(json,version)->{
    assert json.equals("official stable .44")&&version.equals(installed);
    UpdateLookup.Release validated=new UpdateLookup.Release(stable,UpdatePolicy.ROOT+stable+"/Notes.apk",17500970L,"sha256:"+HASH);
    return UpdateLookup.newer(validated.tag,version)?validated:null;
   })==null;
   api.done();
   for(int code:new int[]{403,429,503}){
    Fixture web=api(code);web.add("HEAD",LATEST,302).to(UpdateLookup.WEB+"tag/"+stable);
    assert new UpdateLookup(web,2000,2000).find(installed,NO_JSON)==null;
    web.done();
   }
  }
  assert UpdateLookup.newer("v1.5.46","1.5.45");
  for(String bad:new String[]{null,"1.5.44","v1.5.44-beta","v1.5.44?x","v1.5.44/other"}){
   try{UpdateLookup.newer(bad,"1.5.45");throw new AssertionError("Invalid stable version accepted");}
   catch(IOException expected){checked++;}
  }
  try{UpdateLookup.newer(stable,"bad");throw new AssertionError("Invalid installed version accepted");}
  catch(IOException expected){checked++;}
  // Invalid API metadata remains an error even for an otherwise older tag.
  Fixture invalidMetadata=api(200);invalidMetadata.all.get(0).body("malformed asset");
  try{
   new UpdateLookup(invalidMetadata,2000,2000).find("1.5.45",(json,version)->{
    UpdateLookup.Release bad=new UpdateLookup.Release(stable,UpdatePolicy.ROOT+stable+"/Notes.apk",0L,"sha256:"+HASH);
    return UpdateLookup.newer(bad.tag,version)?bad:null;
   });
   throw new AssertionError("Malformed older stable asset accepted");
  }catch(IOException expected){}
  invalidMetadata.done();
 }
 static void timeout()throws Exception{
  Fixture f=api(0);CountDownLatch release=new CountDownLatch(1);
  f.all.get(0).hang=release;f.add("HEAD",LATEST,302).to(TAG).hang=release;
  long start=System.nanoTime();
  try{
   new UpdateLookup(f,100,150).find("1.5.25",NO_JSON);
   throw new AssertionError("No current/available result on two blocked endpoints");
  }catch(SocketTimeoutException expected){
   long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
   assert elapsed>=225&&elapsed<2000&&f.used==2;
   System.out.println("Blocked primary + fallback: "+elapsed+" ms for 100+150 ms budgets");
   checked++;
  }finally{release.countDown();}
 }
 public static void main(String[] args)throws Exception{
  primary();available();invalid();installedAheadOfStable();timeout();
  System.out.println("Offline OTA metadata fixtures: "+checked+" passed");
 }
}
