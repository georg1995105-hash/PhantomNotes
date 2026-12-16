package pro.veor.notes;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.MediaStore;
import android.provider.MediaStore.MediaColumns;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.BooleanSupplier;

/** Worker only. The target must still identify the indexed local original. */
final class SpaceDelete {
 private static final String STORAGE=SpaceLocal.STORAGE;
 private static final int DONE=0,DENIED=1,STALE=2,FAILED=3,CONFIRM_MEDIA=4;
 private static final String[] DOCUMENT={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
  Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED,Document.COLUMN_FLAGS};
 private static final String[] MEDIA={MediaColumns._ID,MediaColumns.DISPLAY_NAME,MediaColumns.MIME_TYPE,
  MediaColumns.SIZE,MediaColumns.DATE_MODIFIED,MediaColumns.RELATIVE_PATH,MediaColumns.IS_PENDING,MediaColumns.IS_TRASHED,
  MediaColumns.VOLUME_NAME};

 static boolean local(SpaceHub hub,SpaceFile f){
  return f!=null&&f.local&&f.uri!=null&&hub.self().equals(f.device)&&
    (SpaceAuto.isFile(f.uri)||"content".equals(f.uri.getScheme()));
 }
 static boolean indexed(SpaceHub hub,SpaceFile f){
  if(!local(hub,f)||f.id==null)return false;
  SpaceFile now=hub.lookup(f.device,f.id);
  return now!=null&&f.uri.equals(now.uri)&&now.size==f.size&&now.date==f.date&&
    now.name.equals(f.name)&&now.mime.equals(f.mime)&&now.path.equals(f.path);
 }
 private static boolean same(SpaceFile f,Cursor row,boolean media)throws NoSuchAlgorithmException{
  if(row.isNull(1)||row.isNull(2)||row.isNull(3)||row.isNull(4)||f.size<0||f.date<=0)return false;
  String name=row.getString(1),mime=row.getString(2);
  long size=row.getLong(3),date=row.getLong(4);
  if(media)date=Math.multiplyExact(date,1000L);
  if(!name.equals(f.name)||Document.MIME_TYPE_DIR.equals(mime)||!SpaceFiles.mime(mime,name).equals(f.mime)
    ||size!=f.size||date!=f.date)return false;
  MessageDigest hash=MessageDigest.getInstance("SHA-256");
  String current=media?SpaceLibrary.identity(hash,SpaceLibrary.storageKey(row.getString(8),row.getString(5),name),
    f.uri,name,size,date):SpaceLocal.identity(hash,f.uri,name,size,date,f.mime);
  return f.id.equals(current);
 }

 static Uri mediaSource(Uri uri){
  long id=ContentUris.parseId(uri);
  if(id<0)return null;
  if(uri.equals(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,id)))return SpaceLibrary.PHOTOS;
  if(uri.equals(ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,id)))return SpaceLibrary.VIDEOS;
  return null;
 }
 static boolean matchesMedia(Context c,SpaceFile f){
  try{
   SpaceHub hub=SpaceHub.get(c);
   if(!indexed(hub,f)||!MediaStore.AUTHORITY.equals(f.uri.getAuthority()))return false;
   Uri source=mediaSource(f.uri);
   if(source==null||!hub.trees().contains(source)||!SpaceLibrary.allowed(c,source))return false;
   boolean photo=SpaceLibrary.PHOTOS.equals(source);
   if(!f.mime.startsWith(photo?"image/":"video/"))return false;
   SpaceLocal.checkInterrupted();
   try(SpaceLocal.Deadline d=new SpaceLocal.Deadline();
       Cursor row=c.getContentResolver().query(f.uri,MEDIA,null,null,null,d.signal)){
    if(row==null||row.getCount()!=1||!row.moveToFirst()||row.isNull(0)||row.getLong(0)!=ContentUris.parseId(f.uri)
      ||row.isNull(6)||row.isNull(7)||row.getInt(6)!=0||row.getInt(7)!=0||!same(f,row,true))return false;
    String path=row.isNull(5)?"":row.getString(5);
    if(path.endsWith("/"))path=path.substring(0,path.length()-1);
    if(path.isEmpty())path=photo?"Фото":"Видео";
    return !d.signal.isCanceled()&&path.equals(f.path)&&indexed(hub,f)&&hub.trees().contains(source)
      &&SpaceLibrary.allowed(c,source);
   }
  }catch(Exception e){return false;}
 }

 static boolean permitted(SpaceHub hub,ContentResolver resolver,Uri tree){
  if(!hub.trees().contains(tree)||!hub.writable(tree))return false;
  for(UriPermission permission:resolver.getPersistedUriPermissions())
   if(tree.equals(permission.getUri())&&permission.isReadPermission()&&permission.isWritePermission())return true;
  return false;
 }
 private static boolean safePath(String id){
  int colon=id.indexOf(':');
  if(colon<=0||id.indexOf('\0')!=-1||id.indexOf('\\')!=-1)return false;
  String path=id.substring(colon+1);
  if(path.isEmpty())return false;
  for(String part:path.split("/",-1))if(part.isEmpty()||part.equals(".")||part.equals(".."))return false;
  return true;
 }
 private static boolean complete(Cursor rows){
  return rows!=null&&!rows.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING)&&
    !rows.getExtras().containsKey(DocumentsContract.EXTRA_ERROR);
 }
 // A null cursor for a deleted document also occurs on provider failure. Check its parent instead.
 private static boolean absent(ContentResolver resolver,Uri tree,String id)throws IOException{
  String parent=id.substring(0,id.lastIndexOf('/'));
  Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent);
  try(SpaceLocal.Deadline d=new SpaceLocal.Deadline();
      Cursor rows=resolver.query(children,new String[]{Document.COLUMN_DOCUMENT_ID},null,null,null,d.signal)){
   if(!complete(rows))return false;
   while(rows.moveToNext()){
    SpaceLocal.checkInterrupted();
    if(d.signal.isCanceled()||rows.isNull(0)||id.equals(rows.getString(0)))return false;
   }
   return !d.signal.isCanceled()&&complete(rows);
  }
 }

 // Shared, non-mutating preflight for remote bin changes and permanent deletion.
 static int inspect(Context c,SpaceFile f,boolean deletion){
  try{
   SpaceLocal.checkInterrupted();
   SpaceHub hub=SpaceHub.get(c);
   if(!local(hub,f))return DENIED;
   if(!indexed(hub,f))return STALE;
   if(MediaStore.AUTHORITY.equals(f.uri.getAuthority())){
    if(!deletion)return DENIED;
    Uri source=mediaSource(f.uri);
    if(source==null||!hub.trees().contains(source)||!SpaceLibrary.allowed(c,source))return DENIED;
    return matchesMedia(c,f)?CONFIRM_MEDIA:STALE;
   }
   if(!STORAGE.equals(f.uri.getAuthority())||!DocumentsContract.isTreeUri(f.uri))return DENIED;
   String root=DocumentsContract.getTreeDocumentId(f.uri),id=DocumentsContract.getDocumentId(f.uri);
   if(!safePath(root)||!safePath(id)||!id.startsWith(root+"/"))return DENIED;
   Uri tree=DocumentsContract.buildTreeDocumentUri(STORAGE,root);
   if(!f.uri.equals(DocumentsContract.buildDocumentUriUsingTree(tree,id)))return DENIED;
   ContentResolver resolver=c.getContentResolver();
   if(!permitted(hub,resolver,tree))return DENIED;
   Uri folder=DocumentsContract.buildDocumentUriUsingTree(tree,root);
   if(android.os.Build.VERSION.SDK_INT<29||!DocumentsContract.isChildDocument(resolver,folder,f.uri))return DENIED;
   try(SpaceLocal.Deadline d=new SpaceLocal.Deadline();
       Cursor row=resolver.query(f.uri,DOCUMENT,null,null,null,d.signal)){
    if(row==null)return absent(resolver,tree,id)?STALE:FAILED;
    if(!complete(row)||d.signal.isCanceled())return FAILED;
    if(row.getCount()!=1||!row.moveToFirst()||!id.equals(row.getString(0)))return STALE;
    int flags=row.getInt(5);
    if(Document.MIME_TYPE_DIR.equals(row.getString(2))||deletion&&(flags&Document.FLAG_SUPPORTS_DELETE)==0||
      (flags&(Document.FLAG_VIRTUAL_DOCUMENT|Document.FLAG_PARTIAL))!=0)return DENIED;
    if(!same(f,row,false))return STALE;
    if(d.signal.isCanceled())return FAILED;
   }
   if(!indexed(hub,f))return STALE;
   if(!permitted(hub,resolver,tree))return DENIED;
   return DONE;
  }catch(SecurityException e){return DENIED;}
  catch(FileNotFoundException e){return STALE;}
  catch(Exception e){return FAILED;}
 }

 static int remove(Context c,SpaceFile f){return remove(c,f,()->true);}

 static synchronized int remove(Context c,SpaceFile f,BooleanSupplier valid){
  try{
   if(!valid.getAsBoolean())return FAILED;
   int status=inspect(c,f,true);
   if(status!=DONE)return status==CONFIRM_MEDIA&&!valid.getAsBoolean()?FAILED:status;
   ContentResolver resolver=c.getContentResolver();
   Uri tree=DocumentsContract.buildTreeDocumentUri(STORAGE,DocumentsContract.getTreeDocumentId(f.uri));
   String id=DocumentsContract.getDocumentId(f.uri);
   SpaceLocal.checkInterrupted();
   if(!valid.getAsBoolean()||!DocumentsContract.deleteDocument(resolver,f.uri))return FAILED;
   return absent(resolver,tree,id)?DONE:FAILED;
  }catch(SecurityException e){return DENIED;}
  catch(FileNotFoundException e){return STALE;}
  catch(Exception e){return FAILED;}
 }
}
