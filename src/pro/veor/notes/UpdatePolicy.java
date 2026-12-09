package pro.veor.notes;
import java.io.*;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/** Pure validation shared by the OTA path and regression tests. */
final class UpdatePolicy {
 static final String ROOT="https://github.com/georg1995105-hash/PhantomNotes/releases/download/";
 static final long MAX=32L*1024*1024;
 static boolean version(String v){return v!=null&&v.matches("[0-9]{1,5}\\.[0-9]{1,5}\\.[0-9]{1,5}");}
 static boolean newer(String candidate,String installed){if(!version(candidate)||!version(installed))return false;String[] x=candidate.split("\\."),y=installed.split("\\.");for(int i=0;i<3;i++){int c=Integer.compare(Integer.parseInt(x[i]),Integer.parseInt(y[i]));if(c!=0)return c>0;}return false;}
 static boolean validAsset(String tag,String url,long size,String digest){return tag!=null&&tag.startsWith("v")&&version(tag.substring(1))&&(ROOT+tag+"/Notes.apk").equals(url)&&size>0&&size<=MAX&&digest!=null&&digest.matches("sha256:[a-f0-9]{64}");}
 static boolean trustedHost(URL url){String host=url.getHost().toLowerCase(Locale.ROOT);return url.getProtocol().equals("https")&&url.getUserInfo()==null&&url.getPort()==-1&&(host.equals("github.com")||host.equals("api.github.com")||host.equals("release-assets.githubusercontent.com")||host.equals("objects.githubusercontent.com"));}
 static String hex(byte[] a){StringBuilder b=new StringBuilder();for(byte x:a)b.append(String.format(Locale.ROOT,"%02x",x&255));return b.toString();}
 static void copyVerified(InputStream in,OutputStream out,long expected,String hash)throws Exception{
  if(expected<=0||expected>MAX||hash==null||!hash.matches("[a-f0-9]{64}"))throw new IOException("Invalid expected APK");
  MessageDigest md=MessageDigest.getInstance("SHA-256");byte[] bytes=new byte[65536];int n;long length=0;
  while((n=in.read(bytes))!=-1){length+=n;if(length>expected)throw new IOException("Wrong size");md.update(bytes,0,n);out.write(bytes,0,n);}
  if(length!=expected||!hex(md.digest()).equals(hash))throw new IOException("Invalid APK digest");
 }
}
