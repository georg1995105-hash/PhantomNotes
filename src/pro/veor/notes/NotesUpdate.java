package pro.veor.notes;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.ClipData;
import android.content.res.ColorStateList;
import android.content.ContentResolver;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import org.json.*;
import pro.veor.notes.UpdateLookup.BadHttp;
import pro.veor.notes.UpdateLookup.Release;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

/** One persistent update panel. Only a verified APK reaches the Android installer. */
final class NotesUpdate {
 private static final String CERT="510f4c5ae71bc76fd88213261d43b4efc0b8014b67f902a937961b48c48dcb63";
 private static final ExecutorService WORK=Executors.newSingleThreadExecutor();
 static final int INSTALL_SOURCES=36,INSTALL_PACKAGE=37;
 private enum Step { IDLE, OFFER, CHECK, CURRENT, CHECK_ERROR, DOWNLOAD, VERIFY, DOWNLOAD_ERROR, READY, SOURCES, INSTALL }
 private final Activity activity;
 private final java.util.function.BooleanSupplier visible;
 private final Handler ui=new Handler(Looper.getMainLooper());
 private final UpdatePolicy.CheckFlow flow=new UpdatePolicy.CheckFlow();
 private AlertDialog dialog;
 private TextView message,quantity;
 private ProgressBar progress;
 private Step step=Step.IDLE;
 private boolean offered,wantPanel,launchReady,destroyed;
 private long lastCheck,bytes,rate,pulse;
 private String detail="";
 private Release proposed;
 private Transfer transfer;
 private Thread checkWorker;
 private File ready;
 private final Runnable tick=new Runnable(){
  @Override public void run(){
   if(step==Step.DOWNLOAD&&dialog!=null&&dialog.isShowing()){
    renderProgress();ui.postDelayed(this,450);
   }
  }
 };
 private static final class Transfer {
  final AtomicBoolean stopped=new AtomicBoolean();
  volatile HttpURLConnection connection;
  boolean running(){return !stopped.get();}
  void cancel(){
   if(!stopped.compareAndSet(false,true))return;
   HttpURLConnection c=connection;
   // Disconnect may acquire HTTP internals' locks. Never do that on the UI thread.
   if(c!=null)new Thread(c::disconnect,"NotesUpdateStop").start();
  }
  void check()throws InterruptedIOException{if(!running())throw new InterruptedIOException("Update stopped");}
 }
 private static final class ClientFailure extends IOException {
  ClientFailure(String user){super(user);}
 }
 private static final class ReadFailure extends IOException {
  ReadFailure(IOException failure){super(failure);}
 }
 private static final class ResetRange extends IOException {}
 NotesUpdate(Activity a,java.util.function.BooleanSupplier visible){
  activity=a;this.visible=visible;
 }
 private boolean active(){return !destroyed&&!activity.isFinishing()&&!activity.isDestroyed()&&visible.getAsBoolean();}
 private long currentCode()throws Exception{return activity.getPackageManager().getPackageInfo(activity.getPackageName(),0).getLongVersionCode();}
 private String currentVersion()throws Exception{return activity.getPackageManager().getPackageInfo(activity.getPackageName(),0).versionName;}
 private static HttpURLConnection open(String url,long offset,Transfer work)throws IOException{
  for(int i=0;i<5;i++){
   if(work!=null)work.check();
   URL parsed=new URL(url);
   if(!UpdatePolicy.trustedHost(parsed))throw new IOException("Unexpected update host");
   HttpURLConnection c=(HttpURLConnection)parsed.openConnection();
   c.setUseCaches(false);c.setInstanceFollowRedirects(false);c.setConnectTimeout(10000);c.setReadTimeout(20000);
   c.setRequestProperty("User-Agent","PhantomNotes-Android");c.setRequestProperty("Accept-Encoding","identity");
   if(offset>0)c.setRequestProperty("Range","bytes="+offset+"-");
   if(work!=null)work.connection=c;
   boolean used=false;
   try{
    if(work!=null)work.check();
    int status=c.getResponseCode();
    if(status==200||(offset>0&&status==206)){used=true;return c;}
    if(status==301||status==302||status==303||status==307||status==308){
     String next=c.getHeaderField("Location");if(next==null)throw new IOException("Missing redirect");
     url=new URL(parsed,next).toString();continue;
    }
    throw new BadHttp(status);
   }finally{if(!used)c.disconnect();}
  }
  throw new IOException("Too many redirects");
 }
 private static Release fromApi(String json,String installed)throws Exception{
  JSONObject o=new JSONObject(json);
  if(!Boolean.FALSE.equals(o.get("draft"))||!Boolean.FALSE.equals(o.get("prerelease")))throw new IOException("Not stable");
  String tag=o.getString("tag_name");
  boolean upgrade=UpdateLookup.newer(tag,installed);
  JSONArray all=o.getJSONArray("assets");Release release=null;
  for(int i=0;i<all.length();i++){JSONObject a=all.getJSONObject(i);if("Notes.apk".equals(a.optString("name"))){
   if(release!=null)throw new IOException("Ambiguous release asset");
   release=new Release(tag,a.getString("browser_download_url"),a.getLong("size"),a.getString("digest"));
  }}
  if(release==null)throw new IOException("Missing release asset");
  // Validate official stable metadata even when a manual build is newer; a
  // malformed or ambiguous release must not look like a checked result.
  return upgrade?release:null;
 }

 void check(boolean manual){
  if(!active()||step==Step.SOURCES||step==Step.INSTALL)return;
  if(manual){
   if(step==Step.OFFER&&proposed!=null){download(proposed);return;}
   if(transfer!=null||step==Step.DOWNLOAD_ERROR||step==Step.READY){wantPanel=true;paint();return;}
  }else if(offered||wantPanel||ready!=null||transfer!=null||
      SystemClock.elapsedRealtime()-lastCheck<6*60*60*1000L&&lastCheck>0)return;
  UpdatePolicy.CheckFlow.Start start=flow.begin(manual);
  if(manual&&start!=UpdatePolicy.CheckFlow.Start.DOWNLOADING){
   wantPanel=true;set(Step.CHECK,"Ищем новую версию…");
  }
  if(start!=UpdatePolicy.CheckFlow.Start.START)return;
  lastCheck=SystemClock.elapsedRealtime();
  // Don't queue a check behind a cancelled transfer from a previous Activity.
  checkWorker=new Thread(()->{
   Release found=null;String error=null,version=null;
   try{version=currentVersion();found=new UpdateLookup().find(version,NotesUpdate::fromApi);}
   catch(Exception failure){error=networkMessage(failure,"Не удалось проверить обновления.");}
   Release release=found;String why=error,installed=version;
   ui.post(()->{
    checkWorker=null;
    UpdatePolicy.CheckFlow.Next next=flow.checked(!destroyed,why!=null,release!=null);
    if(why!=null)lastCheck=0;
    switch(next){
     case ERROR:if(wantPanel)set(Step.CHECK_ERROR,why);break;
     case CURRENT:if(wantPanel)set(Step.CURRENT,"Обновлений нет · "+installed);break;
     case DOWNLOAD:
      offered=true;
      if(wantPanel)download(release);
      break;
     case OFFER:
      if(!offered){offered=true;proposed=release;wantPanel=true;
       set(Step.OFFER,"Доступно обновление. Заметки и вложения сохранятся.");}
      break;
     default:break;
    }
   });
  },"NotesUpdateCheck");
  checkWorker.start();
 }

 private static String networkMessage(Exception failure,String fallback){
  Throwable e=failure instanceof ReadFailure&&failure.getCause()!=null?failure.getCause():failure;
  if(e instanceof SocketTimeoutException)return "Сервер не ответил вовремя. Повторите попытку.";
  if(e instanceof UnknownHostException||e instanceof ConnectException||e instanceof NoRouteToHostException)
   return "Нет связи с сервером обновлений. Проверьте интернет.";
  if(e instanceof javax.net.ssl.SSLException)return "Не удалось защищённо подключиться к серверу обновлений.";
  if(e instanceof BadHttp){
   int code=((BadHttp)e).code;
   if(code==429||code==403)return "Сервер временно ограничил загрузку. Попробуйте позже.";
   if(code>=500)return "Сервер обновлений временно недоступен. Попробуйте позже.";
   if(code==404)return "Файл обновления недоступен. Попробуйте позже.";
  }
  return fallback;
 }
 private static void remove(File file)throws IOException{
  if(file.exists()&&!file.delete())throw new ClientFailure("Не удалось очистить файл обновления.");
 }
 private static InputStream networkInput(HttpURLConnection connection)throws IOException{
  InputStream source=connection.getInputStream();
  return new FilterInputStream(source){
   @Override public int read(byte[] b,int at,int len)throws IOException{
    try{return in.read(b,at,len);}catch(IOException failed){throw new ReadFailure(failed);}
   }
  };
 }
 private static OutputStream localOutput(File file,boolean append)throws IOException{
  FileOutputStream output;
  try{output=new FileOutputStream(file,append);}
  catch(IOException unavailable){throw new ClientFailure("Не удалось сохранить обновление. Проверьте свободное место.");}
  return new OutputStream(){
   @Override public void write(int one)throws IOException{
    try{output.write(one);}catch(IOException unavailable){throw new ClientFailure("Не удалось сохранить обновление. Проверьте свободное место.");}
   }
   @Override public void write(byte[] b,int at,int len)throws IOException{
    try{output.write(b,at,len);}catch(IOException unavailable){throw new ClientFailure("Не удалось сохранить обновление. Проверьте свободное место.");}
   }
   @Override public void flush()throws IOException{
    try{output.getFD().sync();}catch(IOException unavailable){throw new ClientFailure("Не удалось сохранить обновление. Проверьте свободное место.");}
   }
   @Override public void close()throws IOException{output.close();}
  };
 }
 private long receive(Release r,Transfer work,File part,long offset)throws IOException{
  HttpURLConnection c=open(r.url,offset,work);
  try{
   String encoding=c.getContentEncoding();
   if(encoding!=null&&!"identity".equalsIgnoreCase(encoding))throw new ClientFailure("Сервер прислал некорректный файл обновления.");
   long start;
   try{start=UpdatePolicy.responseStart(c.getResponseCode(),c.getHeaderField("Content-Range"),
       c.getHeaderField("Content-Length"),offset,r.length);}
   catch(IOException invalid){
    if(offset>0)throw new ResetRange();
    throw new ClientFailure("Сервер прислал неполный или некорректный файл обновления.");
   }
   work.check();
   if(start!=offset)report(work,start,0);
   ui.post(()->{if(transfer==work&&work.running()&&!destroyed){
    set(Step.DOWNLOAD,"Скачиваем обновление…");
   }});
   final long[] sample={SystemClock.elapsedRealtime(),start};
   long existing=part.isFile()?part.length():0L;
   if(!UpdatePolicy.canStage(part.getParentFile().getUsableSpace(),Math.max(0L,r.length-existing)))
    throw new ClientFailure("Недостаточно места для скачивания обновления.");
   try(InputStream in=networkInput(c);OutputStream out=localOutput(part,start>0)){
    long total=UpdatePolicy.copyResponse(in,out,start,r.length,work::running,amount->{
     long now=SystemClock.elapsedRealtime(),elapsed=now-sample[0];
     if(elapsed>=450||amount==r.length){
      long speed=elapsed>=450?1000*(amount-sample[1])/elapsed:0;
      report(work,amount,speed);
      sample[0]=now;sample[1]=amount;
     }
    });
    out.flush();report(work,total,0);
    return total;
   }catch(UpdatePolicy.BadBody invalid){
    remove(part);throw new ClientFailure("Сервер прислал слишком большой или некорректный файл.");
   }
  }finally{work.connection=null;c.disconnect();}
 }
 private File downloadAndCheck(Release r,Transfer work)throws Exception{
  File dir=new File(activity.getCacheDir(),"notes-update");
  if(!dir.isDirectory()&&!dir.mkdirs())throw new ClientFailure("Не удалось открыть папку обновлений.");
  // Key the entire staging path by the official digest. A new release cannot
  // replace a verified APK already handed to Android through a scoped URI.
  File part=new File(dir,"Notes-"+r.hash+".part.apk"),apk=new File(dir,"Notes-"+r.hash+".apk");
  File[] prior=dir.listFiles();
  if(prior!=null)for(File old:prior)if(old.getName().matches("Notes-[a-f0-9]{64}(\\.part)?\\.apk")
       &&!old.equals(apk)&&!old.equals(part)
       &&System.currentTimeMillis()-old.lastModified()>24*60*60*1000L)old.delete();
  if(apk.isFile()){
   verifying(work,r.length);
   try{verify(r,work,apk);return apk;}
   catch(ClientFailure invalid){remove(apk);}
  }
  long offset=part.isFile()?part.length():0;
  if(offset>r.length){remove(part);offset=0;}
  report(work,offset,0);
  work.check();
  if(offset<r.length){
   // A previous prefix is eligible for one same-release Range. If the
   // server ignores it, 200 is a fresh file; stale 416 needs a fresh GET.
   long total;
   try{total=receive(r,work,part,offset);}
   catch(BadHttp range){
    if(offset==0||range.code!=416)throw range;
    remove(part);report(work,0,0);total=receive(r,work,part,0);
   }catch(ResetRange invalid){
    remove(part);report(work,0,0);total=receive(r,work,part,0);
   }
   if(total!=r.length)throw new ClientFailure("Загрузка прервалась. Можно продолжить.");
  }
  work.check();verifying(work,r.length);
  try{
   verify(r,work,part);work.check();
   if(!part.renameTo(apk))throw new ClientFailure("Не удалось подготовить APK к установке.");
   return apk;
  }finally{if(work.running())part.delete();}
 }
 private void verifying(Transfer work,long total){
  ui.post(()->{if(transfer==work&&work.running()&&!destroyed){
   bytes=total;set(Step.VERIFY,"Проверяем файл и официальную подпись…");
  }});
 }
 private void verify(Release r,Transfer work,File apk)throws Exception{
  // Hash every byte, including an old prefix, before opening Android's package parser.
  try(InputStream in=new FilterInputStream(new FileInputStream(apk)){
     @Override public int read(byte[] b,int at,int len)throws IOException{work.check();return in.read(b,at,len);}
  }){
   UpdatePolicy.copyVerified(in,new OutputStream(){
    @Override public void write(int ignored){}
    @Override public void write(byte[] ignore,int at,int len){}
   },r.length,r.hash);
  }catch(IOException invalid){
   if(!work.running())throw invalid;
   throw new ClientFailure("Файл повреждён. Скачайте его заново.");
  }
  work.check();
  PackageManager pm=activity.getPackageManager();
  PackageInfo info=pm.getPackageArchiveInfo(apk.getAbsolutePath(),PackageManager.GET_SIGNING_CERTIFICATES);
  if(info==null||info.signingInfo==null||!activity.getPackageName().equals(info.packageName)
     ||!r.tag.substring(1).equals(info.versionName)||info.getLongVersionCode()<=currentCode())
   throw new ClientFailure("Не совпадают приложение или версия APK. Установка остановлена.");
  Signature[] sign=info.signingInfo.getApkContentsSigners();
  if(sign==null||sign.length!=1||!CERT.equals(UpdatePolicy.hex(MessageDigest.getInstance("SHA-256").digest(sign[0].toByteArray()))))
   throw new ClientFailure("Не совпадает подпись APK. Установка остановлена.");
 }
 private void report(Transfer work,long count,long speed){
  ui.post(()->{if(!destroyed&&transfer==work&&work.running()&&step==Step.DOWNLOAD){
   bytes=count;rate=speed;pulse=SystemClock.elapsedRealtime();renderProgress();
  }});
 }
 private void download(Release r){
  if(destroyed||r==null||!flow.startDownload())return;
  proposed=r;wantPanel=true;bytes=rate=pulse=0;
  Transfer work=new Transfer();transfer=work;set(Step.DOWNLOAD,"Подключаемся к серверу…");
  WORK.execute(()->{
   File file=null;String error=null;
   try{file=downloadAndCheck(r,work);}
   catch(ClientFailure failure){error=failure.getMessage();}
   catch(Exception failure){error=networkMessage(failure,"Загрузка прервана. Проверьте интернет и повторите.");}
   File result=file;String why=error;
   ui.post(()->{
    flow.finishDownload();
    if(transfer!=work||destroyed)return;
    transfer=null;rate=0;
    if(!work.running()){
     if(result!=null){ready=result;set(Step.READY,"Файл уже проверен. Автоматическая передача Android отменена.");}
     else set(Step.DOWNLOAD_ERROR,"Загрузка остановлена. Можно продолжить.");
     return;
    }
    if(result==null){set(Step.DOWNLOAD_ERROR,why);return;}
    ready=result;bytes=r.length;launchReady=wantPanel;
    set(Step.READY,"Файл проверен. Далее Android попросит подтвердить установку.");
    handOff();
   });
  });
 }

 private void handOff(){
  if(!launchReady||step!=Step.READY||!active()||!wantPanel)return;
  launchReady=false;
  if(ready==null||!ready.isFile()){
   ready=null;set(Step.DOWNLOAD_ERROR,"Файл обновления больше недоступен. Скачайте его ещё раз.");return;
  }
  if(!activity.getPackageManager().canRequestPackageInstalls()){
   set(Step.SOURCES,"Разрешите «Заметкам» устанавливать обновления в настройках Android.");
   try{activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
       Uri.parse("package:"+activity.getPackageName())),INSTALL_SOURCES);}
   catch(RuntimeException blocked){set(Step.READY,"Настройка разрешения Android недоступна.");}
   return;
  }
  set(Step.INSTALL,"Подтвердите установку в окне Android.");
  if(!UpdatePolicy.canStage(ready.getParentFile().getUsableSpace(),ready.length())){
   set(Step.READY,"Недостаточно места для установки. Освободите место и повторите.");return;
  }
  Uri uri=installUri(ready);
  Intent install=new Intent(Intent.ACTION_INSTALL_PACKAGE).setData(uri)
      .putExtra(Intent.EXTRA_RETURN_RESULT,true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
  install.setClipData(ClipData.newRawUri("Notes.apk",uri));
  try{
   try{activity.startActivityForResult(install,INSTALL_PACKAGE);}
   catch(ActivityNotFoundException missing){
    // OEM fallback: same one verified file, still the Android confirmation.
    activity.startActivityForResult(new Intent(install).setAction(Intent.ACTION_VIEW)
        .setDataAndType(uri,"application/vnd.android.package-archive"),INSTALL_PACKAGE);
   }
  }catch(RuntimeException refused){set(Step.READY,"Не удалось открыть установщик Android. Повторите попытку.");}
 }
 private static Uri installUri(File apk){
  return new Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority("pro.veor.notes.update")
      .appendPath(apk.getName()).build();
 }
 void sourcesReturned(){
  if(step!=Step.SOURCES)return;
  launchReady=activity.getPackageManager().canRequestPackageInstalls()&&wantPanel;
  set(Step.READY,launchReady?"Файл проверен. Открываем установщик Android.":"Android не разрешил установку. Скачивать заново не нужно.");
  handOff();
 }
 void installerReturned(int result){
  if(step!=Step.INSTALL)return;
  if(ready!=null)try{
   activity.revokeUriPermission(installUri(ready),Intent.FLAG_GRANT_READ_URI_PERMISSION);
  }catch(RuntimeException ignored){}
  if(result==Activity.RESULT_OK){
   try{
    if(proposed!=null&&proposed.tag.substring(1).equals(currentVersion())){
     ready=null;set(Step.CURRENT,"Обновление установлено · "+currentVersion());return;
    }
   }catch(Exception ignored){}
   set(Step.READY,"Android принял запрос, но новая версия ещё не подтверждена.");
  }else set(Step.READY,result==Activity.RESULT_CANCELED?
      "Установка не завершена. Файл уже проверен; скачивать заново не нужно.":
      "Android не установил обновление. Можно повторить с тем же файлом.");
 }

 private int dp(int value){return Math.round(value*activity.getResources().getDisplayMetrics().density);}
 private void set(Step next,String text){
  step=next;detail=text==null?"":text;paint();
 }
 private void paint(){
  if(!active()||!wantPanel||step==Step.IDLE)return;
  if(dialog==null){
   LinearLayout box=new LinearLayout(activity);box.setOrientation(LinearLayout.VERTICAL);
   box.setPadding(dp(24),dp(10),dp(24),dp(8));
   message=new TextView(activity);message.setTextSize(16);box.addView(message,-1,-2);
   progress=new ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal);
   progress.setMax(100);
   progress.setProgressTintList(ColorStateList.valueOf(MainActivity.spacePalette(activity)[2]));
   LinearLayout.LayoutParams bar=new LinearLayout.LayoutParams(-1,dp(10));bar.topMargin=dp(12);
   box.addView(progress,bar);
   quantity=new TextView(activity);quantity.setTextSize(14);quantity.setPadding(0,dp(6),0,0);box.addView(quantity,-1,-2);
   AlertDialog panel=new AlertDialog.Builder(activity).setTitle("Обновления").setView(box)
       .setPositiveButton("Обновить",null).setNegativeButton("Закрыть",null).create();
   panel.setOnDismissListener(ignored->{if(dialog==panel){dialog=null;ui.removeCallbacks(tick);}});
   panel.setOnCancelListener(ignored->{wantPanel=false;launchReady=false;});
   dialog=panel;panel.show();
   panel.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->positive());
   panel.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->negative());
  }
  dialog.setTitle(proposed!=null&&step!=Step.CHECK&&step!=Step.CURRENT&&step!=Step.CHECK_ERROR?
      "Обновление "+proposed.tag.substring(1):"Обновления");
  message.setText(detail);
  Button yes=dialog.getButton(AlertDialog.BUTTON_POSITIVE),no=dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
  String action=step==Step.OFFER?"Обновить":step==Step.READY?"Установить":
      step==Step.CHECK_ERROR?"Повторить":step==Step.DOWNLOAD_ERROR?"Повторить":null;
  yes.setText(action);yes.setVisibility(action==null?View.GONE:View.VISIBLE);
  boolean busy=step==Step.DOWNLOAD||step==Step.VERIFY,system=step==Step.SOURCES||step==Step.INSTALL;
  dialog.setCancelable(!busy&&!system);dialog.setCanceledOnTouchOutside(false);
  no.setText(busy?"Остановить":step==Step.OFFER||step==Step.READY?"Позже":"Закрыть");
  no.setEnabled(!system&&(!busy||transfer!=null&&transfer.running()));
  if(action!=null&&!yes.isInTouchMode()&&!yes.hasFocus()&&!no.hasFocus())yes.requestFocus();
  renderProgress();ui.removeCallbacks(tick);
  if(step==Step.DOWNLOAD)ui.postDelayed(tick,450);
 }
 private static String size(long n){return String.format(Locale.getDefault(),"%.1f МБ",n/1_000_000.0);}
 private void renderProgress(){
  if(dialog==null)return;
  boolean stage=step==Step.CHECK||step==Step.DOWNLOAD||step==Step.VERIFY;
  progress.setVisibility(stage?View.VISIBLE:View.GONE);
  boolean running=step==Step.DOWNLOAD||step==Step.VERIFY;
  long total=proposed==null?0:proposed.length;
  progress.setIndeterminate(step==Step.CHECK||step==Step.DOWNLOAD&&pulse==0);
  if(running&&total>0){
   int percent=(int)Math.min(100,bytes*100/total);
   progress.setProgress(percent);
   quantity.setVisibility(View.VISIBLE);
   long age=pulse==0?0:SystemClock.elapsedRealtime()-pulse;
   String network=step==Step.DOWNLOAD&&rate>0&&age<2200?
       "  ·  "+(rate<1_000_000?rate/1000+" КБ/с":size(rate)+"/с"):"";
   quantity.setText(percent+"%  ·  "+size(bytes)+" / "+size(total)+network);
   if(step==Step.DOWNLOAD&&transfer!=null&&transfer.running()&&bytes>0)
    message.setText(age>=2500?"Ждём данные от сервера…":"Скачиваем обновление…");
  }else quantity.setVisibility(View.GONE);
 }
 private void positive(){
  switch(step){
   case OFFER:case DOWNLOAD_ERROR:download(proposed);break;
   case CHECK_ERROR:check(true);break;
   case READY:launchReady=true;handOff();break;
   default:break;
  }
 }
 private void negative(){
  if(step==Step.DOWNLOAD||step==Step.VERIFY){
   if(transfer!=null){transfer.cancel();set(step,"Останавливаем загрузку…");}
   return;
  }
  if(step==Step.SOURCES||step==Step.INSTALL)return;
  wantPanel=false;launchReady=false;if(dialog!=null)dialog.dismiss();
 }
 void resume(){
  if(destroyed||step==Step.SOURCES||step==Step.INSTALL)return;
  if(wantPanel){paint();handOff();}
  else check(false);
 }
 void destroy(){
  destroyed=true;wantPanel=false;launchReady=false;
  if(checkWorker!=null)checkWorker.interrupt();
  if(transfer!=null)transfer.cancel();
  ui.removeCallbacksAndMessages(null);if(dialog!=null)dialog.dismiss();
 }
}
