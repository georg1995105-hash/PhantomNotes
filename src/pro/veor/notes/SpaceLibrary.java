package pro.veor.notes;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.MediaStore.MediaColumns;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Explicit photos/videos sources, including devices without a document-tree picker. */
final class SpaceLibrary {
 static final Uri PHOTOS=Uri.parse("space:photos"),VIDEOS=Uri.parse("space:videos");
 private static final String[] COLUMNS={MediaColumns._ID,MediaColumns.DISPLAY_NAME,MediaColumns.MIME_TYPE,
  MediaColumns.SIZE,MediaColumns.DATE_MODIFIED,MediaColumns.RELATIVE_PATH,MediaColumns.VOLUME_NAME};

 static boolean isSource(Uri source){return PHOTOS.equals(source)||VIDEOS.equals(source);}
 static String permission(Uri source){
  if(!isSource(source))return null;
  if(Build.VERSION.SDK_INT<33)return Manifest.permission.READ_EXTERNAL_STORAGE;
  return PHOTOS.equals(source)?Manifest.permission.READ_MEDIA_IMAGES:Manifest.permission.READ_MEDIA_VIDEO;
 }
 static boolean allowed(Context c,Uri source){
  String permission=permission(source);
  return permission!=null&&(c.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED||
   Build.VERSION.SDK_INT>=34&&c.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
     ==PackageManager.PERMISSION_GRANTED);
 }
 private static Uri collection(Uri source){
  return PHOTOS.equals(source)?MediaStore.Images.Media.EXTERNAL_CONTENT_URI:MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
 }

 static Uri document(Context context,SpaceHub hub,SpaceFile file)throws IOException{
  SpaceLocal.checkInterrupted();
  if(hub.hidden(file))throw new IOException("Unknown media");
  long id=ContentUris.parseId(file.uri);
  Uri source=ContentUris.withAppendedId(collection(PHOTOS),id).equals(file.uri)?PHOTOS:VIDEOS;
  if(!ContentUris.withAppendedId(collection(source),id).equals(file.uri)||
    !hub.trees().contains(source)||!allowed(context,source))throw new IOException("Media access revoked");
  return file.uri;
 }

 static String storageKey(String volume,String path,String raw){
  if(volume==null||volume.isEmpty()||raw==null||raw.isEmpty()||path==null)return null;
  if(MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(volume))volume="primary";
  if(!path.isEmpty()&&!path.endsWith("/"))path+="/";
  return SpaceLocal.storageKey(volume+":"+path+raw);
 }
 static String identity(MessageDigest hash,String storageKey,Uri uri,String name,long size,long date){
  return storageKey==null?SpaceLocal.digest(hash,MediaStore.AUTHORITY,uri.toString(),name,size,date):
    SpaceLocal.digest(hash,SpaceLocal.STORAGE,storageKey,name,size,date);
 }

 static void scan(Context c,String self,List<Uri> sources,List<SpaceFile> result,MessageDigest hash)throws IOException{
  Set<String> paths=new HashSet<>();
  Map<Long,Integer> mapped=new HashMap<>();
  // Prefer existing SAF entries. Comparing volume and path avoids one binder call per local photo.
  for(int index=0;index<result.size();index++){
   SpaceLocal.checkInterrupted();
   SpaceFile f=result.get(index);
   String authority=f.uri.getAuthority();
   if(SpaceLocal.STORAGE.equals(authority)){
    paths.add(SpaceLocal.storageKey(DocumentsContract.getDocumentId(f.uri)));
   }else if(Build.VERSION.SDK_INT>=29&&"com.android.providers.media.documents".equals(authority)){
    try{
     Uri media=MediaStore.getMediaUri(c,f.uri);
     if(media!=null)mapped.put(ContentUris.parseId(media),index);
    }catch(RuntimeException ignored){} // Some providers cannot map a document to a media row.
   }
  }
  for(Uri source:new Uri[]{PHOTOS,VIDEOS}){
   if(!sources.contains(source)||!allowed(c,source))continue;
   boolean photos=PHOTOS.equals(source);
   Uri table=collection(source);
   String selection=Build.VERSION.SDK_INT>=30?MediaColumns.IS_PENDING+"=0 AND "+MediaColumns.IS_TRASHED+"=0":
    Build.VERSION.SDK_INT>=29?MediaColumns.IS_PENDING+"=0":null;
   String[] fields=Build.VERSION.SDK_INT>=29?COLUMNS:java.util.Arrays.copyOf(COLUMNS,5);
   try(SpaceLocal.Deadline deadline=new SpaceLocal.Deadline();
       Cursor rows=c.getContentResolver().query(table,fields,selection,null,null,deadline.signal)){
    if(rows==null)throw new IOException("Media unavailable");
    while(rows.moveToNext()){
     SpaceLocal.checkInterrupted();
     if(deadline.signal.isCanceled())throw new InterruptedIOException();
     long id=rows.getLong(0);
     if(rows.isNull(0)||id<0)continue;
     String raw=rows.getString(1),volume=fields.length>5?rows.getString(6):null;
     String path=fields.length<=5||rows.isNull(5)?"":rows.getString(5);
     String key=storageKey(volume,fields.length>5?rows.getString(5):null,raw);
     if(key!=null&&paths.contains(key))continue;
     String name=SpaceFiles.displayName(raw),mime=SpaceFiles.mime(rows.getString(2),name);
     if(!mime.startsWith(photos?"image/":"video/"))continue;
     if(path.endsWith("/"))path=path.substring(0,path.length()-1);
     if(path.isEmpty())path=photos?"Фото":"Видео";
     if(path.length()>2048)throw new IOException("Path too long");
     long size=rows.isNull(3)?-1:Math.max(-1,rows.getLong(3));
     long date=rows.isNull(4)?0:Math.max(0,rows.getLong(4))*1000L;
     Uri uri=ContentUris.withAppendedId(table,id);
     String stable=identity(hash,key,uri,name,size,date);
     Integer index=mapped.isEmpty()?null:mapped.get(id);
     if(index!=null){
      SpaceFile saf=result.get(index);
      result.set(index,new SpaceFile(stable,self,saf.name,saf.mime,saf.path,saf.size,saf.date,saf.uri,true));
     }else{
      if(result.size()>=50000)throw new IOException("Too many files");
      result.add(new SpaceFile(stable,self,name,mime,path,size,date,uri,true));
     }
    }
   }
   if(!allowed(c,source))throw new IOException("Media access revoked");
  }
 }
}
