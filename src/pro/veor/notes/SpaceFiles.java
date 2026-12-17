package pro.veor.notes;

import android.app.Activity;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.provider.MediaStore;
import android.provider.MediaStore.MediaColumns;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.media.MediaDataSource;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Size;
import android.webkit.MimeTypeMap;
import android.widget.ImageView;
import android.widget.Toast;
import android.widget.TextView;
import java.util.concurrent.Future;
import java.nio.ByteBuffer;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Locale;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class SpaceFiles {
 private static final Handler ui=new Handler(Looper.getMainLooper());
 private static final Pattern invalidName=Pattern.compile("[/\\\\\\p{Cntrl}\\p{Cf}]");
 private static final Pattern validMime=Pattern.compile("[a-zA-Z0-9!#$&^_.+-]+/[a-zA-Z0-9!#$&^_.+-]+");
 private static final ThreadPoolExecutor thumbs=new ThreadPoolExecutor(3,3,20,TimeUnit.SECONDS,
  new ArrayBlockingQueue<>(96),new ThreadPoolExecutor.DiscardOldestPolicy());
 static {thumbs.allowCoreThreadTimeOut(true);}
 static final class Preview {
  final Bitmap image;
  final long duration;
  final int edge;
  Preview(Bitmap image,long duration,int edge){this.image=image;this.duration=duration;this.edge=edge;}
 }
 private static final LruCache<String,Preview> images=new LruCache<String,Preview>(
    (int)Math.min(24*1024*1024,Runtime.getRuntime().maxMemory()/10)){
  @Override protected int sizeOf(String key,Preview p){return p.image.getAllocationByteCount();}
 };
 static void dropPreviews(){images.evictAll();}
 static String displayName(String raw){
  String name=raw==null?"":invalidName.matcher(raw).replaceAll("_").trim();
  if(name.isEmpty()||name.equals(".")||name.equals(".."))return "Файл";
  if(name.length()>512)name=name.substring(0,Character.isHighSurrogate(name.charAt(511))?511:512);
  return name;
 }
 static String mime(SpaceFile f){return mime(f.mime,f.name);}
 static String mime(String type,String name){
  if(type!=null&&type.length()<=256&&validMime.matcher(type).matches()
    &&!"application/octet-stream".equalsIgnoreCase(type))return type.toLowerCase(Locale.ROOT);
  int dot=name.lastIndexOf('.');
  if(dot>=0&&name.length()-dot<32){
   String guessed=MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot+1).toLowerCase(Locale.ROOT));
   if(guessed!=null)return guessed;
  }
  return "application/octet-stream";
 }

 static List<SpaceFile> scan(Context c,String self,List<Uri> trees)throws IOException{
  return SpaceLocal.scan(c,self,trees);
 }
 static byte[] read(Context c,SpaceFile file,long offset,int length)throws IOException{
  return SpaceLocal.read(c,file,offset,length);
 }
 static byte[] readCloudBlock(Context c,SpaceFile file,long offset,int length,
                              java.util.function.BooleanSupplier current)throws IOException{
  return readCloudBlock(offset,length,current,(position,count)->read(c,file,position,count));
 }
 // This bridge is also exercised with synthetic storage in the Android fixture.
 static byte[] readCloudBlock(long offset,int length,java.util.function.BooleanSupplier current,
                              BoundedSourceRead.Slice protectedRead)throws IOException{
  return BoundedSourceRead.readSliced(offset,length,SpaceLocal.READ_MAX,protectedRead,current);
 }

 // The old wire request has a 48 KiB envelope. Only negotiated peers see
 // duration-prefixed frames, and only thumbnails (never file bytes) are encoded.
 private static final int MAX_SIDE=1280,MAX_WIRE=192*1024;
 private static int edge(int pixels){return Math.max(96,Math.min(768,(pixels+31)/32*32));}
 private static Preview fromFile(Context c,SpaceFile file,int pixels)throws IOException{
  int target=edge(pixels);
  SpaceHub hub=SpaceHub.get(c);
  boolean auto=file.local&&SpaceAuto.isFile(file.uri);
  if(auto&&!SpaceAuto.accessible(hub,file))return null;
  String type=mime(file);
  Bitmap image=null;
  long duration=-1;
  if(android.os.Build.VERSION.SDK_INT>=29&&file.local&&!auto&&file.size<0){
   // Non-seekable SAF sources without a known size can still supply a quick rendition.
   try(SpaceLocal.Deadline d=new SpaceLocal.Deadline()){
    Uri uri=SpaceLocal.document(c.getContentResolver(),file);
    image=c.getContentResolver().loadThumbnail(uri,new Size(target,target),d.signal);
   }
  }else if(type.startsWith("video/")||SpaceUiCatalog.kind(file)==SpaceUiCatalog.VIDEO){
   try(MediaDataSource source=file.source(c)){
    MediaMetadataRetriever media=new MediaMetadataRetriever();
    try{
    media.setDataSource(source);
    try{duration=Long.parseLong(media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));}
    catch(NumberFormatException ignored){}
    int side=Math.min(MAX_SIDE,2*target);
    image=media.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,side,side);
    }finally{media.release();}
   }
  }else if(type.startsWith("image/")||SpaceUiCatalog.kind(file)==SpaceUiCatalog.PHOTO){
   if(android.os.Build.VERSION.SDK_INT<29){
    BitmapFactory.Options opts=new BitmapFactory.Options();
    opts.inJustDecodeBounds=true;
    try(InputStream input=file.stream(c)){BitmapFactory.decodeStream(input,null,opts);}
    if(opts.outWidth<=0||opts.outHeight<=0)return null;
    opts.inJustDecodeBounds=false;
    opts.inSampleSize=1;
    while(Math.max(opts.outWidth,opts.outHeight)/opts.inSampleSize>MAX_SIDE||
          Math.min(opts.outWidth,opts.outHeight)/opts.inSampleSize>2*target)opts.inSampleSize*=2;
    if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
    try(InputStream input=file.stream(c)){image=BitmapFactory.decodeStream(input,null,opts);}
    return image==null||auto&&!SpaceAuto.accessible(hub,file)?null:new Preview(image,duration,target);
   }
   ImageDecoder.Source source=ImageDecoder.createSource(
     ()->new AssetFileDescriptor(SpaceExportProvider.proxy(c,file),0,AssetFileDescriptor.UNKNOWN_LENGTH));
   image=ImageDecoder.decodeBitmap(source,(decoder,info,src)->{
    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
    Size size=info.getSize();
    int w=size.getWidth(),h=size.getHeight();
    double scale=Math.min((double)target/Math.min(w,h),(double)MAX_SIDE/Math.max(w,h));
    if(scale<1)decoder.setTargetSize(Math.max(1,(int)Math.ceil(w*scale)),Math.max(1,(int)Math.ceil(h*scale)));
   });
  }
  if(image==null||auto&&!SpaceAuto.accessible(hub,file))return null;
  return new Preview(image,duration,target);
 }
 static byte[] thumbnail(Context c,SpaceFile f)throws IOException{return encode(c,f,240,true);}
 static byte[] thumbnail(Context c,SpaceFile f,int edgePx)throws IOException{return encode(c,f,edgePx,false);}
 private static byte[] encode(Context c,SpaceFile f,int pixels,boolean legacy)throws IOException{
  Bitmap image=null;
  try{
   Preview value=fromFile(c,f,pixels);
   if(value==null)return new byte[0];
   image=value.image;
   ByteArrayOutputStream out=new ByteArrayOutputStream();
   int max=legacy?48*1024:MAX_WIRE;
   int side=legacy?240:MAX_SIDE;
   while(side>=96){
    int w=image.getWidth(),h=image.getHeight(),longest=Math.max(w,h);
    if(longest>side){
     Bitmap smaller=Bitmap.createScaledBitmap(image,Math.max(1,w*side/longest),Math.max(1,h*side/longest),true);
     if(smaller!=image)image.recycle();
     image=smaller;
    }
    out.reset();
    if(!legacy)out.write(ByteBuffer.allocate(8).putLong(value.duration).array());
    if(image.compress(Bitmap.CompressFormat.JPEG,93,out)&&out.size()<=max)return out.toByteArray();
    side=Math.min(side,longest)*4/5;
   }
  }catch(SecurityException e){throw new IOException("Access revoked",e);}
  catch(RuntimeException|OutOfMemoryError ignored){}
  finally{if(image!=null)image.recycle();}
  return new byte[0];
 }
 private static Preview decode(byte[] jpeg,int pixels){
  if(jpeg==null||jpeg.length<=8||jpeg.length>MAX_WIRE)return null;
  BitmapFactory.Options bounds=new BitmapFactory.Options();
  bounds.inJustDecodeBounds=true;
  BitmapFactory.decodeByteArray(jpeg,8,jpeg.length-8,bounds);
  if(bounds.outWidth<=0||bounds.outHeight<=0||bounds.outWidth>MAX_SIDE||bounds.outHeight>MAX_SIDE)return null;
  Bitmap image=BitmapFactory.decodeByteArray(jpeg,8,jpeg.length-8);
  return image==null?null:new Preview(image,ByteBuffer.wrap(jpeg).getLong(),edge(pixels));
 }
 static Preview cachedPreview(SpaceFile file){
  return images.get(SpaceUiCatalog.versionKey(file));
 }
 static Preview loadPreview(Context c,SpaceFile file,int pixels)throws IOException{
  SpaceHub hub=SpaceHub.get(c);
  if(!hub.available(file)||Thread.currentThread().isInterrupted())return null;
  String key=SpaceUiCatalog.versionKey(file);
  int target=edge(pixels);
  Preview hit=images.get(key);
  if(hit!=null&&hit.edge>=target)return hit;
  Preview fetched=file.local||file.cloud!=null||hub.cached(file)?fromFile(c,file,target):decode(hub.thumbnail(file,target),target);
  if(fetched==null||Thread.currentThread().isInterrupted()||!hub.available(file))return null;
  synchronized(images){
   hit=images.get(key);
   if(hit!=null&&hit.edge>=target)return hit;
   images.put(key,fetched);
  }
  return fetched;
 }
 private static final class Ticket {volatile Future<?> work;}
 private static final WeakHashMap<ImageView,Ticket> loads=new WeakHashMap<>();
 static boolean loading(ImageView view){
  Ticket ticket=loads.get(view);
  return ticket!=null&&ticket.work!=null&&!ticket.work.isDone();
 }
 private static void show(ImageView view,TextView badge,Preview image){
  view.setScaleType(ImageView.ScaleType.CENTER_CROP);
  view.setImageBitmap(image.image);
  if(badge!=null&&image.duration>=0){
   long sec=image.duration/1000;
   badge.setText(sec>=3600?String.format(Locale.ROOT,"%d:%02d:%02d",sec/3600,sec/60%60,sec%60)
                          :String.format(Locale.ROOT,"%d:%02d",sec/60,sec%60));
   badge.setVisibility(android.view.View.VISIBLE);
  }
 }
 static void thumb(ImageView view,SpaceFile file,TextView badge){
  Ticket old=loads.remove(view);
  if(old!=null&&old.work!=null){
   old.work.cancel(true);
   thumbs.remove((Runnable)old.work);
  }
  if(file==null)return;
  int kind=SpaceUiCatalog.kind(file);
  if(kind!=SpaceUiCatalog.PHOTO&&kind!=SpaceUiCatalog.VIDEO)return;
  Context app=view.getContext().getApplicationContext();
  SpaceHub hub=SpaceHub.get(app);
  if(!hub.current(file))return;
  Ticket tag=new Ticket();
  loads.put(view,tag);
  // Never draw a placeholder frame for a cached image when GridView recycles
  // a different cell. Resolve only the requested *size* after measurement.
  Preview immediate=cachedPreview(file);
  if(immediate!=null)show(view,badge,immediate);
  view.post(()->{
   if(loads.get(view)!=tag||!view.isAttachedToWindow()||!hub.current(file))return;
   int target=edge(Math.max(view.getWidth(),view.getHeight()));
   Preview hit=cachedPreview(file);
   if(hit!=null){if(hit!=immediate)show(view,badge,hit);if(hit.edge>=target)return;}
   else if(immediate!=null&&immediate.edge>=target)return;
   if(!hub.available(file))return;
   WeakReference<ImageView> targetView=new WeakReference<>(view);
   WeakReference<TextView> targetBadge=new WeakReference<>(badge);
   tag.work=thumbs.submit(()->{
    try{
     if(targetView.get()==null)return;
     Preview ready=loadPreview(app,file,target);
     if(ready==null)return;
     ui.post(()->{
      ImageView current=targetView.get();
      if(current!=null&&loads.get(current)==tag&&hub.available(file))
       show(current,targetBadge.get(),ready);
     });
    }catch(IOException|RuntimeException|OutOfMemoryError ignored){}
   });
  });
 }
 private static void message(Context c,String text){
  Toast.makeText(c.getApplicationContext(),text,Toast.LENGTH_SHORT).show();
 }
 static void external(Activity a,SpaceFile file){
  if(!SpaceHub.get(a).available(file)){message(a,"Устройство не в сети");return;}
  Uri uri=SpaceExportProvider.offer(file);
  Intent view=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,mime(file))
   .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
  view.setClipData(ClipData.newRawUri(displayName(file.name),uri));
  Intent chooser=Intent.createChooser(view,"Открыть в приложении");
  chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,new ComponentName[]{new ComponentName(a,MainActivity.class)});
  try{a.startActivity(chooser);}
  catch(RuntimeException e){
   SpaceExportProvider.forget(uri);
   message(a,"Не удалось открыть файл в другом приложении");
  }
 }

 static void share(Activity a,List<SpaceFile> files){
  if(files.size()!=1)return;
  SpaceFile f=files.get(0);
  SpaceHub hub=SpaceHub.get(a);
  if(!hub.available(f)||hub.lookup(f.device,f.id)==null||hub.hidden(f)){
   message(a,"Файл недоступен. Проверьте подключение.");return;
  }
  Uri uri=SpaceExportProvider.offer(f);
  try{
   Intent action=new Intent(Intent.ACTION_SEND).setType(mime(f))
      .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(Intent.EXTRA_STREAM,uri);
   action.setClipData(ClipData.newRawUri(displayName(f.name),uri));
   a.startActivity(Intent.createChooser(action,"Поделиться"));
  }catch(RuntimeException e){
   SpaceExportProvider.forget(uri);message(a,"Не удалось открыть меню отправки");
  }
 }
 // One explicit export at a time, independent of viewer rotation or navigation.
 private static final java.util.concurrent.atomic.AtomicBoolean downloading=new java.util.concurrent.atomic.AtomicBoolean();
 static boolean canDownload(SpaceHub hub,SpaceFile f){
  int api=android.os.Build.VERSION.SDK_INT;
  // Android 10 legacy storage requires a write permission this app deliberately lacks.
  return (api>=30||api==29&&!android.os.Environment.isExternalStorageLegacy())
    &&!f.local&&f.cloud==null&&f.size>=0&&hub.cached(f);
 }
 static void download(SpaceHub hub,SpaceFile f){
  int group=hub.session();
  if(!canDownload(hub,f)){message(hub.app,"Сохранённая копия недоступна");return;}
  if(!downloading.compareAndSet(false,true)){message(hub.app,"Уже идёт сохранение");return;}
  message(hub.app,"Сохранение в «Загрузки»…");
  new Thread(()->{
   try{
    saveOffline(hub,f,group,MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY));
    ui.post(()->message(hub.app,"Файл сохранён в «Загрузки»"));
   }catch(IOException|RuntimeException failure){
    ui.post(()->message(hub.app,"Не удалось сохранить файл. Проверьте копию и свободное место."));
   }finally{downloading.set(false);}
  },"Notes Downloads").start();
 }
 // Always insert a new pending row; never write to an existing path or caller-supplied file.
 static void saveOffline(SpaceHub hub,SpaceFile f,int group,Uri downloads)throws IOException{
  SpaceLocal.checkInterrupted();
  if(group!=hub.session()||!canDownload(hub,f))throw new IOException();
  ContentResolver resolver=hub.app.getContentResolver();
  ContentValues values=new ContentValues();
  String name=displayName(f.name);
  values.put(MediaColumns.DISPLAY_NAME,name.startsWith(".")?"Файл"+name:name);
  values.put(MediaColumns.MIME_TYPE,mime(f));
  values.put(MediaColumns.RELATIVE_PATH,android.os.Environment.DIRECTORY_DOWNLOADS+"/");
  values.put(MediaColumns.IS_PENDING,1);
  Uri row=resolver.insert(downloads,values);
  if(row==null)throw new IOException();
  boolean published=false;
  try{
   try(OutputStream out=resolver.openOutputStream(row,"w")){
    if(out==null)throw new IOException();
    hub.writeCached(f,group,out);
    out.flush();
   }
   SpaceLocal.checkInterrupted();
   if(group!=hub.session()||!canDownload(hub,f))throw new IOException();
   ContentValues done=new ContentValues();
   done.put(MediaColumns.IS_PENDING,0);
   if(resolver.update(row,done,null,null)!=1)throw new IOException();
   published=true;
  }finally{
   if(!published)resolver.delete(row,null,null);
  }
 }
 private static final java.util.Set<File> activeCloudSaves=new java.util.HashSet<>();
 private static File cloudStageDir(Context c){return new File(c.getCacheDir(),"verified-cloud-exports-v1");}
 static void pruneInactiveCloudSaves(Context c){
  synchronized(activeCloudSaves){
   File[] leftovers=cloudStageDir(c).listFiles((dir,name)->name.startsWith("notes-cloud-save-")&&name.endsWith(".part"));
   if(leftovers!=null)for(File file:leftovers)
    if(!activeCloudSaves.contains(file)&&!file.isDirectory())file.delete();
  }
 }
 private static File beginCloudSave(Context c)throws IOException{
  synchronized(activeCloudSaves){
   File dir=cloudStageDir(c);
   if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Недоступна папка проверки");
   pruneInactiveCloudSaves(c);
   File exact=File.createTempFile("notes-cloud-save-", ".part",dir);
   activeCloudSaves.add(exact);
   return exact;
  }
 }
 private static void endCloudSave(File exact){
  synchronized(activeCloudSaves){exact.delete();activeCloudSaves.remove(exact);}
 }
 /** Explicit SAF save. No external bytes are written until the complete
  * authenticated archive SHA matches. Staging is private and discarded. */
 static void saveCloud(Context c,SpaceFile file,Uri destination)throws IOException{
  SpaceHub hub=SpaceHub.get(c);
  if(file.cloud==null||file.size<0||!hub.available(file)||destination==null||
     !"content".equals(destination.getScheme()))throw new IOException("Недоступная облачная версия");
  File folder=c.getCacheDir();
  if(folder.getUsableSpace()<file.size+64L*1024*1024)throw new IOException("Недостаточно места для проверки файла");
  byte[] expected=hub.expectedHash(file);
  File exact=beginCloudSave(c);
  try{
   java.security.MessageDigest sha=java.security.MessageDigest.getInstance("SHA-256");
   try(InputStream cloud=new java.security.DigestInputStream(file.stream(c),sha);FileOutputStream stage=new FileOutputStream(exact)){
    copy(cloud,stage,file.size);
    stage.getFD().sync();
   }
   if(!hub.available(file)||!java.security.MessageDigest.isEqual(expected,sha.digest()))
    throw new IOException("Облачная копия не подтверждена");
   try(InputStream staged=new FileInputStream(exact);
       OutputStream target=c.getContentResolver().openOutputStream(destination,"wt")){
    if(target==null)throw new IOException("Нет доступа к месту сохранения");
    copy(staged,target,file.size);
   }
  }catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
  finally{java.util.Arrays.fill(expected,(byte)0);endCloudSave(exact);}
 }
 static void copy(InputStream in,OutputStream out,long size)throws IOException{
  byte[] buffer=new byte[64*1024];
  long done=0;
  while(size<0||done<size){
   SpaceLocal.checkInterrupted();
   int n=in.read(buffer,0,size<0?buffer.length:(int)Math.min(buffer.length,size-done));
   SpaceLocal.checkInterrupted();
   if(n<0&&size<0)break;
   if(n<=0)throw new EOFException();
   out.write(buffer,0,n);
   done+=n;
  }
  out.flush();
 }
}
