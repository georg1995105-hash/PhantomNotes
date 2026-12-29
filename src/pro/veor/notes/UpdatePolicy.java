package pro.veor.notes;
import java.io.*;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/** Pure validation shared by the OTA path and regression tests. */
final class UpdatePolicy {
 static final String ROOT="https://github.com/georg1995105-hash/PhantomNotes/releases/download/";
 static final long MAX=2_000_000_000L;
  static boolean canStage(long free,long extra){return extra>=0&&extra<=MAX&&free>=extra+64L*1024*1024;}
 // One foreground action may join a passive lookup. Only an explicit tap
 // (or accepting a passive offer) can transition to downloading.
 static final class CheckFlow {
  enum Start { START, JOINED, DOWNLOADING }
  enum Next { NONE, ERROR, CURRENT, OFFER, DOWNLOAD }
  private boolean checking,requested,downloading;
  Start begin(boolean manual){
   if(downloading)return Start.DOWNLOADING;
   if(checking){requested|=manual;return Start.JOINED;}
   requested=manual;checking=true;return Start.START;
  }
  Next checked(boolean active,boolean failed,boolean found){
   if(!checking)return Next.NONE;
   boolean manual=requested;checking=requested=false;
   if(!active)return Next.NONE;
   if(failed)return manual?Next.ERROR:Next.NONE;
   if(!found)return manual?Next.CURRENT:Next.NONE;
   return manual?Next.DOWNLOAD:Next.OFFER;
  }
  boolean startDownload(){
   if(checking||downloading)return false;
   downloading=true;return true;
  }
  void finishDownload(){downloading=false;}
 }
 static boolean version(String v){return v!=null&&v.matches("[0-9]{1,5}\\.[0-9]{1,5}\\.[0-9]{1,5}");}
 static boolean newer(String candidate,String installed){if(!version(candidate)||!version(installed))return false;String[] x=candidate.split("\\."),y=installed.split("\\.");for(int i=0;i<3;i++){int c=Integer.compare(Integer.parseInt(x[i]),Integer.parseInt(y[i]));if(c!=0)return c>0;}return false;}
 static boolean validAsset(String tag,String url,long size,String digest){return tag!=null&&tag.startsWith("v")&&version(tag.substring(1))&&(ROOT+tag+"/Notes.apk").equals(url)&&size>0&&size<=MAX&&digest!=null&&digest.matches("sha256:[a-f0-9]{64}");}
 static boolean trustedHost(URL url){String host=url.getHost().toLowerCase(Locale.ROOT);return url.getProtocol().equals("https")&&url.getUserInfo()==null&&url.getPort()==-1&&(host.equals("github.com")||host.equals("api.github.com")||host.equals("release-assets.githubusercontent.com")||host.equals("objects.githubusercontent.com"));}
 // The only bytes allowed to extend a partial file are the exact remaining
 // interval of the same official release. A full HTTP 200 replaces the prefix.
 static long responseStart(int status,String range,String length,long offset,long expected)throws IOException{
  if(expected<=0||expected>MAX||offset<0||offset>=expected)throw new IOException("Invalid response size");
  long start;
  if(status==200&&range==null)start=0;
  else if(status==206&&offset>0&&("bytes "+offset+"-"+(expected-1)+"/"+expected).equals(range))start=offset;
  else throw new IOException("Unexpected APK byte range");
  if(length!=null&&!Long.toString(expected-start).equals(length.trim()))throw new IOException("Unexpected APK response length");
  return start;
 }
 static final class BadBody extends IOException {}
 interface ByteProgress {void onBytes(long total);}
 // Reading a short response is distinct from a wrong signature. The caller
 // may retain an incomplete prefix but never presents it to Android.
 static long copyResponse(InputStream in,OutputStream out,long start,long expected,
                          java.util.function.BooleanSupplier running,ByteProgress progress)throws IOException{
  if(expected<=0||expected>MAX||start<0||start>=expected)throw new IOException("Invalid transfer bounds");
  byte[] bytes=new byte[128*1024];long count=start;
  for(;;){
   if(!running.getAsBoolean())throw new InterruptedIOException("Transfer stopped");
   int n=in.read(bytes,0,(int)Math.min(bytes.length,expected-count+1));
   if(n<0)return count;
   if(n==0||n>expected-count)throw new BadBody();
   if(!running.getAsBoolean())throw new InterruptedIOException("Transfer stopped");
   out.write(bytes,0,n);count+=n;progress.onBytes(count);
  }
 }
 static String hex(byte[] a){StringBuilder b=new StringBuilder();for(byte x:a)b.append(String.format(Locale.ROOT,"%02x",x&255));return b.toString();}
 static void copyVerified(InputStream in,OutputStream out,long expected,String hash)throws Exception{
  if(expected<=0||expected>MAX||hash==null||!hash.matches("[a-f0-9]{64}"))throw new IOException("Invalid expected APK");
  MessageDigest md=MessageDigest.getInstance("SHA-256");byte[] bytes=new byte[65536];int n;long length=0;
  while((n=in.read(bytes))!=-1){length+=n;if(length>expected)throw new IOException("Wrong size");md.update(bytes,0,n);out.write(bytes,0,n);}
  if(length!=expected||!hex(md.digest()).equals(hash))throw new IOException("Invalid APK digest");
 }
}
