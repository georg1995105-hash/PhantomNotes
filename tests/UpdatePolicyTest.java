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
 public static void main(String[] args)throws Exception{
  confirmations();
  assert UpdatePolicy.newer("1.1.12","1.1.11");
  assert UpdatePolicy.newer("1.10.0","1.9.99");
  assert !UpdatePolicy.newer("1.1.11","1.1.11");
  assert !UpdatePolicy.newer("1.1.10","1.1.11");
  assert !UpdatePolicy.newer("1.1.12-beta","1.1.11");
  byte[] content=new byte[]{1,2,3};String hash=UpdatePolicy.hex(MessageDigest.getInstance("SHA-256").digest(content));
  String tag="v1.1.12",url=UpdatePolicy.ROOT+tag+"/Notes.apk";
  assert UpdatePolicy.validAsset(tag,url,3,"sha256:"+hash);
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
