package pro.veor.notes;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.media.MediaDataSource;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.SystemClock;
import android.os.storage.StorageManager;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.Semaphore;

/** An explicit VIEW action creates a short-lived, read-only handle to one file. */
public final class SpaceExportProvider extends ContentProvider {
 private static final String AUTHORITY="pro.veor.notes.space.export";
 private static final long LIFETIME=5*60_000L;
 private static final LinkedHashMap<Uri,Grant> grants=new LinkedHashMap<>();
 private static final Semaphore streams=new Semaphore(2);
 private static final class Grant {
  final SpaceFile file;
  final long until;
  Grant(SpaceFile f,long duration){file=f;until=SystemClock.elapsedRealtime()+duration;}
 }

 static synchronized Uri offer(SpaceFile file){
  prune();
  if(grants.size()>=16)grants.remove(grants.keySet().iterator().next());
  Uri uri=new Uri.Builder().scheme("content").authority(AUTHORITY)
   .appendPath(UUID.randomUUID().toString()).build();
  grants.put(uri,new Grant(file,LIFETIME));
  return uri;
 }
 static synchronized void revokeAll(){grants.clear();}
 static synchronized void forget(Uri uri){grants.remove(uri);}
 private static void prune(){
  long now=SystemClock.elapsedRealtime();
  grants.values().removeIf(g->g.until<=now);
 }
 private SpaceFile resolve(Uri uri){
  SpaceFile f=offered(uri);
  if(f!=null&&!SpaceHub.get(getContext()).available(f))return null;
  return f;
 }
 private static synchronized SpaceFile offered(Uri uri){
  prune();
  Grant grant=grants.get(uri);
  return grant==null?null:grant.file;
 }
 @Override public boolean onCreate(){return true;}
 @Override public String getType(Uri uri){
  SpaceFile f=resolve(uri);
  return f==null?null:SpaceFiles.mime(f);
 }
 @Override public Cursor query(Uri uri,String[] columns,String selection,String[] args,String sort){
  SpaceFile f=resolve(uri);
  if(f==null)return null;
  if(columns==null)columns=new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE};
  MatrixCursor cursor=new MatrixCursor(columns);
  Object[] row=new Object[columns.length];
  for(int i=0;i<columns.length;i++){
   if(OpenableColumns.DISPLAY_NAME.equals(columns[i]))row[i]=SpaceFiles.displayName(f.name);
   if(OpenableColumns.SIZE.equals(columns[i])&&f.size>=0)row[i]=f.size;
  }
  cursor.addRow(row);
  return cursor;
 }
 private static final class Worker {
  static final Handler handler=start();
  private static Handler start(){
   HandlerThread thread=new HandlerThread("Space viewer");
   thread.start();
   return new Handler(thread.getLooper());
  }
 }
 @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
  SpaceFile f=resolve(uri);
  if(f==null||!"r".equals(mode))throw new FileNotFoundException("No read grant");
  try{return proxy(getContext(),f);}
  catch(IOException e){throw new FileNotFoundException("File unavailable");}
 }
 // A document of unknown length cannot be represented by a seekable proxy.
 private static ParcelFileDescriptor stream(Context c,SpaceFile file)throws IOException{
  if(!streams.tryAcquire())throw new IOException("Busy");
  try{
   ParcelFileDescriptor[] ends=ParcelFileDescriptor.createReliablePipe();
   new Thread(()->{
    try(InputStream input=file.stream(c)){
     SpaceFiles.copy(input,new ParcelFileDescriptor.AutoCloseOutputStream(ends[1]),-1);
    }catch(IOException|RuntimeException e){
     try{ends[1].closeWithError("File unavailable");}catch(IOException ignored){}
    }finally{
     try{ends[1].close();}catch(IOException ignored){}
     streams.release();
    }
   },"Space stream").start();
   return ends[0];
  }catch(IOException|RuntimeException e){
   streams.release();
   throw e;
  }
 }
 static ParcelFileDescriptor proxy(Context context,SpaceFile f)throws IOException{
  Context c=context.getApplicationContext();
  if(f.size<0)return stream(c,f);
  try{
   // Open lazily so an app inspecting the chooser never starts a download.
   return c.getSystemService(StorageManager.class).openProxyFileDescriptor(
    ParcelFileDescriptor.MODE_READ_ONLY,new ProxyFileDescriptorCallback(){
     private MediaDataSource source;
     @Override public long onGetSize(){return f.size;}
     @Override public int onRead(long offset,int count,byte[] buffer)throws ErrnoException{
      if(offset>=f.size||count==0)return 0;
      try{
       if(source==null)source=f.source(c);
       int need=(int)Math.min(count,f.size-offset),done=0;
       while(done<need){
        int n=source.readAt(offset+done,buffer,done,need-done);
        if(n<=0)throw new IOException("Short read");
        done+=n;
       }
       return done;
      }catch(IOException|RuntimeException ignored){}
      throw new ErrnoException("read",OsConstants.EIO);
     }
     @Override public void onRelease(){
      if(source!=null)try{source.close();}catch(IOException|RuntimeException ignored){}
     }
    },Worker.handler);
  }catch(RuntimeException e){throw new IOException("File unavailable",e);}
 }
 @Override public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
 @Override public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
 @Override public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
}
