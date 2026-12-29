package pro.veor.notes;
import java.io.*;
import java.net.URL;
import java.security.MessageDigest;
public class UpdatePolicyTest {
 static void rejected(byte[] content,long expected,String hash)throws Exception{
  try{UpdatePolicy.copyVerified(new ByteArrayInputStream(content),new ByteArrayOutputStream(),expected,hash);throw new AssertionError("accepted bad input");}catch(IOException good){}
 }
 static void confirmations(){
  UpdatePolicy.CheckFlow flow=new UpdatePolicy.CheckFlow();
  assert flow.begin(true)==UpdatePolicy.CheckFlow.Start.START;
  assert flow.begin(true)==UpdatePolicy.CheckFlow.Start.JOINED;
  assert flow.checked(true,false,true)==UpdatePolicy.CheckFlow.Next.DOWNLOAD;
  assert flow.checked(true,false,true)==UpdatePolicy.CheckFlow.Next.NONE;
  assert flow.startDownload();
  assert !flow.startDownload();
  assert flow.begin(true)==UpdatePolicy.CheckFlow.Start.DOWNLOADING;
  flow.finishDownload();
  assert flow.begin(false)==UpdatePolicy.CheckFlow.Start.START;
  assert flow.checked(true,false,true)==UpdatePolicy.CheckFlow.Next.OFFER;
  assert flow.begin(false)==UpdatePolicy.CheckFlow.Start.START;
  assert flow.begin(true)==UpdatePolicy.CheckFlow.Start.JOINED;
  assert flow.checked(true,false,true)==UpdatePolicy.CheckFlow.Next.DOWNLOAD;
  assert flow.begin(true)==UpdatePolicy.CheckFlow.Start.START;
  assert flow.checked(false,false,true)==UpdatePolicy.CheckFlow.Next.NONE;
  assert flow.begin(false)==UpdatePolicy.CheckFlow.Start.START;
  assert flow.checked(true,true,false)==UpdatePolicy.CheckFlow.Next.NONE;
  assert flow.begin(true)==UpdatePolicy.CheckFlow.Start.START;
  assert flow.checked(true,true,false)==UpdatePolicy.CheckFlow.Next.ERROR;
  assert flow.begin(true)==UpdatePolicy.CheckFlow.Start.START;
  assert flow.checked(true,false,false)==UpdatePolicy.CheckFlow.Next.CURRENT;
 }
 static void badResponse(int status,String range,String length,long offset,long total)throws Exception{
  try{UpdatePolicy.responseStart(status,range,length,offset,total);throw new AssertionError("invalid HTTP interval admitted");}
  catch(IOException expected){}
 }
 static void progressiveRange()throws Exception{
  byte[] body={1,2,3,4,5};
  String hash=UpdatePolicy.hex(MessageDigest.getInstance("SHA-256").digest(body));
  assert UpdatePolicy.responseStart(200,null,"5",0,5)==0;
  assert UpdatePolicy.responseStart(200,null,"5",2,5)==0; // ignoring Range replaces the old prefix
  assert UpdatePolicy.responseStart(206,"bytes 2-4/5","3",2,5)==2;
  assert UpdatePolicy.responseStart(206,"bytes 2-4/5",null,2,5)==2;
  badResponse(206,"bytes 1-4/5","4",2,5);
  badResponse(206,"bytes 2-4/6","3",2,5);
  badResponse(206,"bytes 2-3/5","2",2,5);
  badResponse(206,"bytes 2-4/5","4",2,5);
  badResponse(206,"bytes 0-4/5","5",0,5);
  badResponse(200,"bytes 2-4/5","3",2,5);
  badResponse(416,null,"0",2,5);
  java.util.List<Long> progress=new java.util.ArrayList<>();
  ByteArrayOutputStream partial=new ByteArrayOutputStream();
  InputStream slow=new ByteArrayInputStream(new byte[]{1,2}){
   @Override public synchronized int read(byte[] b,int at,int len){return super.read(b,at,Math.min(len,1));}
  };
  assert UpdatePolicy.copyResponse(slow,partial,0,5,()->true,progress::add)==2;
  assert progress.equals(java.util.Arrays.asList(1L,2L));
  assert UpdatePolicy.copyResponse(new ByteArrayInputStream(new byte[]{3,4,5}),partial,2,5,()->true,progress::add)==5;
  assert progress.equals(java.util.Arrays.asList(1L,2L,5L));
  UpdatePolicy.copyVerified(new ByteArrayInputStream(partial.toByteArray()),new ByteArrayOutputStream(),5,hash);
  try{
   UpdatePolicy.copyResponse(new ByteArrayInputStream(new byte[]{3,4,5,6}),new ByteArrayOutputStream(),2,5,()->true,n->{});
   throw new AssertionError("overlong chunk accepted");
  }catch(UpdatePolicy.BadBody expected){}
  boolean[] running={true};partial.reset();
  try{
   InputStream steps=new ByteArrayInputStream(body){
    @Override public synchronized int read(byte[] b,int at,int len){return super.read(b,at,Math.min(len,1));}
   };
   UpdatePolicy.copyResponse(steps,partial,0,5,()->running[0],n->running[0]=false);
   throw new AssertionError("transfer ignored cancel");
  }catch(InterruptedIOException stopped){assert partial.size()==1;}
 }
 public static void main(String[] args)throws Exception{
  confirmations();progressiveRange();
  assert UpdatePolicy.newer("1.1.12","1.1.11");
  assert UpdatePolicy.newer("1.10.0","1.9.99");
  assert !UpdatePolicy.newer("1.1.11","1.1.11");
  assert !UpdatePolicy.newer("1.1.10","1.1.11");
  assert !UpdatePolicy.newer("1.1.12-beta","1.1.11");
  byte[] content=new byte[]{1,2,3};String hash=UpdatePolicy.hex(MessageDigest.getInstance("SHA-256").digest(content));
  String tag="v1.1.12",url=UpdatePolicy.ROOT+tag+"/Notes.apk";
  assert UpdatePolicy.validAsset(tag,url,3,"sha256:"+hash);
  assert UpdatePolicy.validAsset(tag,url,2_000_000_000L,"sha256:"+hash);
  assert !UpdatePolicy.validAsset(tag,url,2_000_000_001L,"sha256:"+hash);
  assert UpdatePolicy.canStage(2_000_000_000L+64L*1024*1024,2_000_000_000L);
  assert !UpdatePolicy.canStage(2_000_000_000L+64L*1024*1024-1,2_000_000_000L);
  assert !UpdatePolicy.validAsset(tag,url,0,"sha256:"+hash);
  assert !UpdatePolicy.validAsset(tag,url,UpdatePolicy.MAX+1,"sha256:"+hash);
  assert !UpdatePolicy.validAsset(tag,url,3,"sha256:bad");
  assert !UpdatePolicy.validAsset(tag,url+"?other",3,"sha256:"+hash);
  assert UpdatePolicy.trustedHost(new URL("https://release-assets.githubusercontent.com/path"));
  assert !UpdatePolicy.trustedHost(new URL("http://github.com/path"));
  assert !UpdatePolicy.trustedHost(new URL("https://github.com.invalid.test/path"));
  assert !UpdatePolicy.trustedHost(new URL("https://github.com@invalid.test/path"));
  assert !UpdatePolicy.trustedHost(new URL("https://github.com:444/path"));
  ByteArrayOutputStream out=new ByteArrayOutputStream();UpdatePolicy.copyVerified(new ByteArrayInputStream(content),out,3,hash);assert java.util.Arrays.equals(content,out.toByteArray());
  rejected(new byte[]{1,2,4},3,hash);rejected(new byte[]{1,2},3,hash);rejected(new byte[]{1,2,3,4},3,hash);
  System.out.println("OTA version, official asset, HTTPS redirects, size, SHA-256 and one-step confirmation checks passed");
 }
}
