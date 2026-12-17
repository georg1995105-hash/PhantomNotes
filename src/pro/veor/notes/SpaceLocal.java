package pro.veor.notes;

import android.content.ContentResolver;
import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.MediaStore;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.EOFException;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Select either shared volumes or the explicitly selected SAF trees and media collections. */
final class SpaceLocal {
 static final String STORAGE="com.android.externalstorage.documents";
 static final int READ_MAX=256*1024;
 private static volatile Context app;
 private static final String[] COLUMNS={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
  Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED,Document.COLUMN_FLAGS};
 private static final ScheduledThreadPoolExecutor timer=new ScheduledThreadPoolExecutor(1);
 static { timer.setRemoveOnCancelPolicy(true); }
 static final class Deadline implements AutoCloseable {
  final CancellationSignal signal=new CancellationSignal();
  private final ScheduledFuture<?> timeout=timer.schedule(signal::cancel,15,TimeUnit.SECONDS);
  @Override public void close(){timeout.cancel(false);}
 }
 static void checkInterrupted()throws InterruptedIOException{
  if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
 }
 static boolean isFolderRoot(Uri uri){
  try{return uri!=null&&"content".equals(uri.getScheme())&&DocumentsContract.isTreeUri(uri)&&
     DocumentsContract.buildTreeDocumentUri(uri.getAuthority(),DocumentsContract.getTreeDocumentId(uri)).equals(uri);}
  catch(RuntimeException malformed){return false;}
 }
 static Set<Uri> readGrants(ContentResolver resolver){
  Set<Uri> result=new HashSet<>();
  try{
   for(UriPermission permission:resolver.getPersistedUriPermissions())
    if(permission.isReadPermission())result.add(permission.getUri());
  }catch(RuntimeException unavailable){}
  return result;
 }
 static boolean hasReadGrant(ContentResolver resolver,Uri tree){return readGrants(resolver).contains(tree);}
 static String folderTitle(ContentResolver resolver,Uri tree)throws IOException{
  check(resolver,tree,true);
  Uri root=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
  try(Deadline d=new Deadline();Cursor row=resolver.query(root,new String[]{Document.COLUMN_DISPLAY_NAME},
      null,null,null,d.signal)){
   complete(row);
   if(!row.moveToFirst())throw new IOException("Missing folder");
   return SpaceFiles.displayName(row.getString(0));
  }
 }
 private static Uri check(ContentResolver resolver,Uri uri,boolean root)throws IOException{
  checkInterrupted();
  if(uri==null||!"content".equals(uri.getScheme())||!DocumentsContract.isTreeUri(uri))
   throw new IOException("Missing tree");
  Uri tree=DocumentsContract.buildTreeDocumentUri(uri.getAuthority(),DocumentsContract.getTreeDocumentId(uri));
  Uri expected=root?tree:DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getDocumentId(uri));
  if(!expected.equals(uri))throw new IOException("Invalid document");
  for(UriPermission permission:resolver.getPersistedUriPermissions())
   if(permission.isReadPermission()&&tree.equals(permission.getUri()))return uri;
  throw new IOException("Tree access revoked");
 }
 static Uri document(ContentResolver resolver,SpaceFile file)throws IOException{
  try{
   Context context=app;
   if(context==null||file.uri==null)throw new IOException("Missing local scan");
   SpaceHub hub=SpaceHub.get(context);
   SpaceFile current=hub.localVersion(file);
   if(!hub.self().equals(file.device)||current==null||!file.uri.equals(current.uri))
    throw new IOException("Document access changed");
   if(MediaStore.AUTHORITY.equals(file.uri.getAuthority()))return SpaceLibrary.document(context,hub,file);
   Uri tree=DocumentsContract.buildTreeDocumentUri(file.uri.getAuthority(),DocumentsContract.getTreeDocumentId(file.uri));
   if(!hub.trees().contains(tree))throw new IOException("Folder no longer selected");
   return check(resolver,file.uri,false);
  }
  catch(RuntimeException e){throw new IOException("Document unavailable",e);}
 }

 private static final class Folder {
  final String id,path;
  Folder(String id,String path){this.id=id;this.path=path;}
 }
 // Storage IDs identify the document, not the particular tree that currently grants access.
 static String storageKey(String id){
  int colon=id.indexOf(':');
  return colon<0?id:id.substring(0,colon).toLowerCase(Locale.ROOT)+id.substring(colon);
 }
 static String identity(MessageDigest hash,Uri uri,String name,long size,long date,String mime){
  String document=DocumentsContract.getDocumentId(uri);
  if(STORAGE.equals(uri.getAuthority()))return storageIdentity(hash,storageKey(document),name,size,date,mime);
  return digest(hash,uri.getAuthority(),document,name,size,date);
 }
 static String storageIdentity(MessageDigest hash,String key,String name,long size,long date,String mime){
  // MediaStore reports modification times in seconds. Keep precise times in the index for deletion checks.
  if(mime.startsWith("image/")||mime.startsWith("video/"))date-=date%1000;
  return digest(hash,STORAGE,key,name,size,date);
 }
 static String digest(MessageDigest hash,String authority,String document,String name,long size,long date){
  String key=authority+"\0"+document+"\0"+name+"\0"+size+"\0"+date;
  byte[] digest=hash.digest(key.getBytes(StandardCharsets.UTF_8));
  String digits="0123456789abcdef";
  char[] chars=new char[digest.length*2];
  for(int i=0;i<digest.length;i++){
   chars[2*i]=digits.charAt((digest[i]>>4)&15);
   chars[2*i+1]=digits.charAt(digest[i]&15);
  }
  return new String(chars);
 }
 private static void complete(Cursor rows)throws IOException{
  if(rows==null||rows.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING)
    ||rows.getExtras().get(DocumentsContract.EXTRA_ERROR)!=null)throw new IOException("Incomplete scan");
 }
 static List<SpaceFile> scan(Context context,String self,List<Uri> trees)throws IOException{
  app=context.getApplicationContext();
  ContentResolver resolver=context.getContentResolver();
  List<SpaceFile> result=new ArrayList<>();
  Set<Uri> visited=new HashSet<>();
  Set<String> names=new HashSet<>();
  try{
   MessageDigest hash=MessageDigest.getInstance("SHA-256");
   if(trees.contains(SpaceAuto.ROOT))return SpaceAuto.scan(context,self,hash);
   boolean library=false;
   Set<Uri> roots=new HashSet<>();
   // Reserve every explicit root before walking any parent, independent of picker order.
   for(Uri tree:trees){
    if(SpaceLibrary.isSource(tree)){library=true;continue;}
    check(resolver,tree,true);
    roots.add(DocumentsContract.buildDocumentUri(tree.getAuthority(),DocumentsContract.getTreeDocumentId(tree)));
   }
   for(Uri tree:trees){
    if(SpaceLibrary.isSource(tree))continue;
    String rootId=DocumentsContract.getTreeDocumentId(tree);
    if(!visited.add(DocumentsContract.buildDocumentUri(tree.getAuthority(),rootId)))continue;
    String title=folderTitle(resolver,tree);
    String label=title;
    for(int n=2;!names.add(label);n++)label=title+" ("+n+")";
    ArrayDeque<Folder> folders=new ArrayDeque<>();
    folders.add(new Folder(rootId,label));
    while(!folders.isEmpty()){
     checkInterrupted();
     Folder parent=folders.removeFirst();
     Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent.id);
     try(Deadline d=new Deadline(); Cursor rows=resolver.query(children,COLUMNS,null,null,null,d.signal)){
      complete(rows);
      while(rows.moveToNext()){
       checkInterrupted();
       if(d.signal.isCanceled())throw new InterruptedIOException();
       String id=rows.getString(0);
       if(id==null||id.isEmpty())throw new IOException("Invalid document ID");
       // A tree can contain aliases, cycles, or another explicitly shared root.
       Uri document=DocumentsContract.buildDocumentUri(tree.getAuthority(),id);
       if(roots.contains(document)||!visited.add(document))continue;
       if(visited.size()>100000)throw new IOException("Too many documents");
       String name=SpaceFiles.displayName(rows.getString(1)),mime=rows.getString(2);
       if(Document.MIME_TYPE_DIR.equals(mime)){
        String path=parent.path+"/"+name;
        if(path.length()>2048)throw new IOException("Path too long");
        folders.addLast(new Folder(id,path));
        continue;
       }
       if((rows.getInt(5)&(Document.FLAG_VIRTUAL_DOCUMENT|Document.FLAG_PARTIAL))!=0)continue;
       if(result.size()>=50000)throw new IOException("Too many files");
       long size=rows.isNull(3)?-1:Math.max(-1,rows.getLong(3));
       long date=rows.isNull(4)?0:Math.max(0,rows.getLong(4));
       Uri uri=DocumentsContract.buildDocumentUriUsingTree(tree,id);
       mime=SpaceFiles.mime(mime,name);
       result.add(new SpaceFile(identity(hash,uri,name,size,date,mime),self,name,mime,
        parent.path,size,date,uri,true));
      }
     }
    }
    check(resolver,tree,true);
   }
   if(library)SpaceLibrary.scan(context,self,trees,result,hash);
   return result;
  }catch(RuntimeException|NoSuchAlgorithmException e){throw new IOException("Folder unavailable",e);}
 }

 // Non-seekable providers return a pipe. Bound both the wait for data and the cost of replaying it.
 private static final class Pipe {
  final StructPollfd[] fds={new StructPollfd()};
  final long until=SystemClock.elapsedRealtime()+15000;
  Pipe(FileInputStream in)throws IOException{
   fds[0].fd=in.getFD();
   fds[0].events=(short)OsConstants.POLLIN;
  }
  void await()throws IOException{
   checkInterrupted();
   long left=until-SystemClock.elapsedRealtime();
   try{
    if(left<=0||Os.poll(fds,(int)left)==0)throw new InterruptedIOException("Provider timed out");
   }catch(ErrnoException e){throw new IOException(e);}
  }
 }
 static byte[] read(Context c,SpaceFile f,long offset,int length)throws IOException{
  if(offset<0||length<0||length>READ_MAX)throw new IOException("Invalid range");
  if(SpaceAuto.isFile(f.uri)){
   try{return SpaceAuto.read(c,f,offset,length);}
   catch(RuntimeException e){throw new IOException("Storage unavailable",e);}
  }
  ContentResolver resolver=c.getContentResolver();
  Uri uri=document(resolver,f);
  if(length==0||f.size>=0&&offset>=f.size)return new byte[0];
  int need=f.size<0?length:(int)Math.min(length,f.size-offset);
  try(Deadline d=new Deadline()){
   ParcelFileDescriptor fd=resolver.openFileDescriptor(uri,"r",d.signal);
   if(fd==null)throw new IOException("Missing file");
   try(FileInputStream in=new ParcelFileDescriptor.AutoCloseInputStream(fd)){
    long actual=fd.getStatSize();
    if(actual>=0&&f.size>=0&&actual!=f.size)throw new IOException("File changed");
    Pipe pipe=null;
    if(actual>=0)in.getChannel().position(offset);
    else{
     pipe=new Pipe(in);
     byte[] skip=new byte[16384];
     while(offset>0){
      pipe.await();
      int n=in.read(skip,0,(int)Math.min(skip.length,offset));
      if(n<0&&f.size<0)return new byte[0];
      if(n<=0)throw new EOFException();
      offset-=n;
     }
    }
    byte[] data=new byte[need];
    int done=0;
    while(done<need){
     if(pipe!=null)pipe.await();
     int n=in.read(data,done,need-done);
     if(n<0&&f.size<0)return Arrays.copyOf(data,done);
     if(n<=0)throw new EOFException();
     done+=n;
    }
    return data;
   }
  }catch(RuntimeException e){throw new IOException("File unavailable",e);}
 }
}
