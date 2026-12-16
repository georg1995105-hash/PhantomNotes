package pro.veor.notes;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.ClipData;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.provider.Settings;
import org.json.*;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/** Updates are downloaded only from our official release, authenticated before Android installs them. */
final class NotesUpdate {
 private static final String API="https://api.github.com/repos/georg1995105-hash/PhantomNotes/releases/latest";
 private static final String CERT="510f4c5ae71bc76fd88213261d43b4efc0b8014b67f902a937961b48c48dcb63";
 private static final ExecutorService WORK=Executors.newSingleThreadExecutor();
 private final Activity activity;
 private final java.util.function.BooleanSupplier visible;
 static final int INSTALL_SOURCES=36;
 private final UpdatePolicy.CheckFlow flow=new UpdatePolicy.CheckFlow();
 private boolean offered,awaitingSources;
 private AlertDialog offer;
 private Release proposed;
 private long lastCheck;
 private File ready;
 private static final class Release {
  String tag,url,hash; long length;
 }
 private final java.util.function.Consumer<String> message;
 NotesUpdate(Activity a,java.util.function.Consumer<String> message,java.util.function.BooleanSupplier visible){this.message=message;activity=a;this.visible=visible;}
 private boolean active(){return !activity.isFinishing()&&!activity.isDestroyed()&&visible.getAsBoolean();}
 private void toast(String s){message.accept(s);}
 private int currentCode()throws Exception{return (int)activity.getPackageManager().getPackageInfo(activity.getPackageName(),0).getLongVersionCode();}
 private String currentVersion()throws Exception{return activity.getPackageManager().getPackageInfo(activity.getPackageName(),0).versionName;}
 private static HttpURLConnection open(String url)throws IOException{
  for(int i=0;i<5;i++){
   URL parsed=new URL(url);
   if(!UpdatePolicy.trustedHost(parsed))throw new IOException("Unexpected update host");
   HttpURLConnection c=(HttpURLConnection)parsed.openConnection();c.setUseCaches(false);c.setInstanceFollowRedirects(false);c.setConnectTimeout(10000);c.setReadTimeout(20000);c.setRequestProperty("User-Agent","PhantomNotes-Android");c.setRequestProperty("Accept-Encoding","identity");
   int status=c.getResponseCode();if(status==200)return c;
   if(status==301||status==302||status==303||status==307||status==308){String next=c.getHeaderField("Location");c.disconnect();if(next==null)throw new IOException("Missing redirect");url=new URL(parsed,next).toString();continue;}c.disconnect();throw new IOException("Update HTTP "+status);
  }throw new IOException("Too many redirects");
 }
 private static String fetch(String url,int limit)throws Exception{
  HttpURLConnection c=open(url);try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
   byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){if(out.size()+n>limit)throw new IOException("Response too large");out.write(b,0,n);}return out.toString("UTF-8");
  }finally{c.disconnect();}
 }
 private Release find()throws Exception{
  JSONObject o=new JSONObject(fetch(API,512*1024));if(o.optBoolean("draft")||o.optBoolean("prerelease"))throw new IOException("Not stable");
  String tag=o.getString("tag_name");if(!tag.startsWith("v")||!UpdatePolicy.version(tag.substring(1)))throw new IOException("Bad version");
  if(!UpdatePolicy.newer(tag.substring(1),currentVersion()))return null;
  JSONArray all=o.getJSONArray("assets");Release r=new Release();r.tag=tag;
  for(int i=0;i<all.length();i++){JSONObject a=all.getJSONObject(i);if("Notes.apk".equals(a.optString("name"))){
   r.url=a.getString("browser_download_url");r.length=a.getLong("size");r.hash=a.getString("digest");break;}}
  if(!UpdatePolicy.validAsset(tag,r.url,r.length,r.hash))throw new IOException("Invalid release asset");
  r.hash=r.hash.substring(7);return r;
 }
 void check(boolean manual){
  if(!active()||awaitingSources)return;
  if(ready!=null){if(manual)install();return;}
  if(offer!=null){
   // A passive offer can win the event-queue race with the manual tap.
   // Honor the tap, without making the user accept that dialog too.
   if(manual&&proposed!=null){Release release=proposed;offer.dismiss();download(release);}
   return;
  }
  if(!manual&&(offered||System.currentTimeMillis()-lastCheck<6*60*60*1000L))return;
  UpdatePolicy.CheckFlow.Start start=flow.begin(manual);
  if(manual)toast(start==UpdatePolicy.CheckFlow.Start.DOWNLOADING?"Загрузка уже выполняется":"Проверяю обновления…");
  if(start!=UpdatePolicy.CheckFlow.Start.START)return;
  lastCheck=System.currentTimeMillis();
  WORK.execute(()->{
   Release result=null;boolean error=false;try{result=find();}catch(Exception ignored){error=true;}
   Release release=result;boolean failed=error;activity.runOnUiThread(()->{
    boolean shown=active();
    UpdatePolicy.CheckFlow.Next next=flow.checked(shown,failed,release!=null);
    if(!shown||failed)lastCheck=0;
    switch(next){
     case ERROR:toast("Не удалось проверить обновления");break;
     case CURRENT:
      try{toast("Установлена последняя версия · "+currentVersion());}catch(Exception e){toast("Установлена последняя версия");}
      break;
     case DOWNLOAD:offered=true;download(release);break;
     case OFFER:showOffer(release);break;
     default:break;
    }
   });
  });
 }
 private void showOffer(Release release){
  if(offered||offer!=null||!active())return;
  offered=true;
  AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("Заметки "+release.tag.substring(1))
   .setMessage("Доступно обновление. Заметки и вложения сохранятся.")
   .setNegativeButton("Позже",null).setPositiveButton("Обновить",(d,w)->download(release)).create();
  offer=dialog;proposed=release;
  dialog.setOnDismissListener(d->{if(offer==dialog){offer=null;proposed=null;}});
  dialog.show();
 }
 private File downloadAndCheck(Release r)throws Exception{
  File dir=new File(activity.getCacheDir(),"notes-update");if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Update directory");
  File part=new File(dir,"Notes.part.apk"),apk=new File(dir,"Notes.apk");part.delete();apk.delete();
  HttpURLConnection c=open(r.url);try(InputStream in=c.getInputStream();FileOutputStream out=new FileOutputStream(part)){
   UpdatePolicy.copyVerified(in,out,r.length,r.hash);out.getFD().sync();
  }catch(Exception e){part.delete();throw e;}finally{c.disconnect();}
  try {
   PackageManager pm=activity.getPackageManager();PackageInfo info=pm.getPackageArchiveInfo(part.getAbsolutePath(),PackageManager.GET_SIGNING_CERTIFICATES);
   if(info==null||info.signingInfo==null||!activity.getPackageName().equals(info.packageName)||!r.tag.substring(1).equals(info.versionName)||info.getLongVersionCode()<=currentCode())throw new IOException("Invalid APK identity");
   Signature[] sign=info.signingInfo.getApkContentsSigners();if(sign==null||sign.length!=1||!CERT.equals(UpdatePolicy.hex(MessageDigest.getInstance("SHA-256").digest(sign[0].toByteArray()))))throw new IOException("Wrong signer");
   if(!part.renameTo(apk))throw new IOException("Could not finalize APK");return apk;
  }finally{part.delete();}
 }
 private void download(Release r){
  if(!active()||!flow.startDownload())return;
  toast("Загрузка обновления…");
  WORK.execute(()->{
   File file=null;try{file=downloadAndCheck(r);}catch(Exception ignored){}
   File result=file;activity.runOnUiThread(()->{
    flow.finishDownload();
    if(!active()){lastCheck=0;offered=false;return;}
    if(result==null){offered=false;toast("Обновление не прошло проверку");return;}
    ready=result;install();
   });
  });
 }
 private void install(){
  if(ready==null||!active()||awaitingSources)return;
  if(!ready.isFile()){ready=null;offered=false;return;}
  if(!activity.getPackageManager().canRequestPackageInstalls()){
   // Permission belongs to Android, not a second choice inside Notes.
   awaitingSources=true;
   try{
    toast("Разрешите установку для Заметок в настройках Android");
    activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
     Uri.parse("package:"+activity.getPackageName())),INSTALL_SOURCES);
   }catch(RuntimeException e){
    awaitingSources=false;ready=null;offered=false;toast("Разрешение недоступно");
   }
   return;
  }
  Uri uri=Uri.parse("content://pro.veor.notes.update/Notes.apk");Intent i=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);i.setClipData(ClipData.newRawUri("Notes.apk",uri));
  // Consume the staged action before launching Android, even if resume()
  // is posted more than once or the user cancels the installer.
  ready=null;try{activity.startActivity(i);}catch(RuntimeException e){offered=false;toast("Не удалось открыть установщик");}
 }
 void sourcesReturned(){
  if(!awaitingSources)return;
  awaitingSources=false;
  // Settings may return RESULT_CANCELED even after a toggle. Read actual
  // permission; if denied, never reopen Settings or install on a later resume.
  if(!activity.getPackageManager().canRequestPackageInstalls()){ready=null;return;}
  install();
 }
 void resume(){
  if(awaitingSources)return;
  if(ready!=null){install();return;}
  check(false);
 }
 void destroy(){if(offer!=null){offer.dismiss();offer=null;proposed=null;}}
}
