package pro.veor.notes;

import android.app.Activity;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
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
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.util.LruCache;
import android.util.Size;
import android.webkit.MimeTypeMap;
import android.widget.ImageView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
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
 private static final LruCache<String,Bitmap> images=new LruCache<String,Bitmap>(6*1024*1024){
  @Override protected int sizeOf(String key,Bitmap image){return image.getAllocationByteCount();}
 };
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

 private static final int SIDE=240,MAX_JPEG=48*1024;
 private static Bitmap previewAuto(Context c,SpaceFile file,boolean video)throws IOException{
  if(video){
   try(MediaDataSource source=file.source(c);MediaMetadataRetriever media=new MediaMetadataRetriever()){
    media.setDataSource(source);
    return media.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,SIDE,SIDE);
   }
  }
  ImageDecoder.Source source=ImageDecoder.createSource(
    ()->new AssetFileDescriptor(SpaceExportProvider.proxy(c,file),0,file.size));
  return ImageDecoder.decodeBitmap(source,(decoder,info,src)->{
   decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
   Size size=info.getSize();
   int longest=Math.max(size.getWidth(),size.getHeight());
   if(longest>SIDE)decoder.setTargetSize(Math.max(1,(int)((long)size.getWidth()*SIDE/longest)),
     Math.max(1,(int)((long)size.getHeight()*SIDE/longest)));
  });
 }
 private static Bitmap preview(ContentResolver resolver,Uri uri,boolean video)throws IOException{
  try(SpaceLocal.Deadline d=new SpaceLocal.Deadline()){
   try{return resolver.loadThumbnail(uri,new Size(SIDE,SIDE),d.signal);}
   catch(IOException|UnsupportedOperationException e){
    if(!video||d.signal.isCanceled())return null;
   }
   // Some DocumentsProviders expose videos without a thumbnail stream.
   try(ParcelFileDescriptor fd=resolver.openFileDescriptor(uri,"r",d.signal);
       MediaMetadataRetriever media=new MediaMetadataRetriever()){
    if(fd==null||fd.getStatSize()<0)return null;
    media.setDataSource(fd.getFileDescriptor());
    return media.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,SIDE,SIDE);
   }
  }
 }
 static byte[] thumbnail(Context c,SpaceFile f)throws IOException{
  ContentResolver resolver=c.getContentResolver();
  boolean auto=SpaceAuto.isFile(f.uri);
  Uri uri=auto?null:SpaceLocal.document(resolver,f);
  String type=mime(f);
  boolean video=type.startsWith("video/");
  if(!video&&!type.startsWith("image/"))return new byte[0];
  Bitmap bitmap=null;
  try{
   bitmap=auto?previewAuto(c,f,video):preview(resolver,uri,video);
   if(bitmap==null)return new byte[0];
   if(auto&&!SpaceAuto.accessible(SpaceHub.get(c),f))return new byte[0];
   int w=bitmap.getWidth(),h=bitmap.getHeight(),longest=Math.max(w,h);
   if(longest>SIDE){
    Bitmap small=Bitmap.createScaledBitmap(bitmap,Math.max(1,(int)((long)w*SIDE/longest)),
     Math.max(1,(int)((long)h*SIDE/longest)),true);
    if(small!=bitmap)bitmap.recycle();
    bitmap=small;
   }
   ByteArrayOutputStream output=new ByteArrayOutputStream();
   for(int quality:new int[]{82,60,35}){
    output.reset();
    if(bitmap.compress(Bitmap.CompressFormat.JPEG,quality,output)&&output.size()<=MAX_JPEG)
     return output.toByteArray();
   }
  }catch(SecurityException e){throw new IOException("Access revoked",e);}
  catch(IOException|RuntimeException|OutOfMemoryError ignored){}
  finally{if(bitmap!=null)bitmap.recycle();}
  return new byte[0];
 }
 private static Bitmap decode(byte[] jpeg){
  if(jpeg==null||jpeg.length==0||jpeg.length>MAX_JPEG)return null;
  BitmapFactory.Options bounds=new BitmapFactory.Options();
  bounds.inJustDecodeBounds=true;
  BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,bounds);
  if(bounds.outWidth<=0||bounds.outHeight<=0||bounds.outWidth>SIDE||bounds.outHeight>SIDE)return null;
  return BitmapFactory.decodeByteArray(jpeg,0,jpeg.length);
 }
 private static final class Ticket {volatile boolean cancelled;}
 private static final WeakHashMap<ImageView,Ticket> loads=new WeakHashMap<>();
 private static void show(ImageView view,Bitmap image){
  view.setScaleType(ImageView.ScaleType.CENTER_CROP);
  view.setImageBitmap(image);
 }
 static void thumb(ImageView view,SpaceFile file){
  Ticket old=loads.remove(view);
  if(old!=null)old.cancelled=true;
  if(file==null)return;
  boolean auto=file.local&&SpaceAuto.isFile(file.uri);
  if(auto&&!SpaceAuto.accessible(SpaceHub.get(view.getContext()),file))return;
  String type=mime(file);
  if(!type.startsWith("image/")&&!type.startsWith("video/"))return;
  String key=file.device+"\n"+file.id;
  Bitmap hit=images.get(key);
  if(hit!=null){show(view,hit);return;}
  if(!file.online&&file.uri==null)return;
  Ticket tag=new Ticket();
  loads.put(view,tag);
  WeakReference<ImageView> target=new WeakReference<>(view);
  Context app=view.getContext().getApplicationContext();
  thumbs.execute(()->{
   try{
    if(tag.cancelled||target.get()==null)return;
    Bitmap image=images.get(key);
    if(image==null){
     image=decode(file.uri!=null?thumbnail(app,file):SpaceHub.get(app).thumbnail(file));
     if(image==null)return;
     images.put(key,image);
    }
    Bitmap ready=image;
    ui.post(()->{
     ImageView current=target.get();
     if(current!=null&&loads.get(current)==tag&&(!auto||SpaceAuto.accessible(SpaceHub.get(app),file)))
      show(current,ready);
    });
   }catch(IOException|RuntimeException|OutOfMemoryError ignored){}
  });
 }

 private static void message(Context c,String text){
  Toast.makeText(c.getApplicationContext(),text,Toast.LENGTH_SHORT).show();
 }
 static void external(Activity a,SpaceFile file){
  if(!file.online&&file.uri==null){message(a,"Устройство не в сети");return;}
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
  if(!hub.online(f.device)||hub.lookup(f.device,f.id)==null||hub.hidden(f)){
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
 static void copy(InputStream in,OutputStream out,long size)throws IOException{
  byte[] buffer=new byte[64*1024];
  long done=0;
  while(size<0||done<size){
   int n=in.read(buffer,0,size<0?buffer.length:(int)Math.min(buffer.length,size-done));
   if(n<0&&size<0)break;
   if(n<=0)throw new EOFException();
   out.write(buffer,0,n);
   done+=n;
  }
  out.flush();
 }
}
