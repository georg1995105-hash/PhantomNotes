package pro.veor.notes;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.ProxyFileDescriptorCallback;
import android.os.RemoteException;
import android.os.SharedMemory;
import android.os.SystemClock;
import android.os.storage.StorageManager;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static pro.veor.notes.PdfIsolatedProtocol.*;

/** A bounded worker-to-isolated-service exchange. The view, never this transport, owns the visible raster. */
final class PdfIsolatedReader {
    private static final Semaphore active=new Semaphore(1);
    private static final AtomicInteger nextId=new AtomicInteger(1);
    private static final int TIMEOUT_MS=6200;

    static final class Raster implements AutoCloseable {
        final Bitmap bitmap;
        final int pages;
        Raster(Bitmap bitmap,int pages){this.bitmap=bitmap;this.pages=pages;}
        @Override public void close(){
            if(!bitmap.isRecycled()){
                try{bitmap.eraseColor(0);}finally{bitmap.recycle();}
            }
        }
    }

    private static <T>T waitFor(CompletableFuture<T> task,long end,PdfReadLease.Scope scope)throws IOException{
        while(true){
            scope.require();
            long time=end-SystemClock.elapsedRealtime();
            if(time<=0)throw new IOException("PDF preview timed out");
            try{return task.get(Math.min(75,time),TimeUnit.MILLISECONDS);}
            catch(TimeoutException pending){/* Recheck the nonblocking access flag. */}
            catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new InterruptedIOException();}
            catch(ExecutionException failed){throw new IOException("PDF renderer unavailable");}
        }
    }

    private static ParcelFileDescriptor proxy(Context app,PdfReadLease lease,Handler callback)throws IOException{
        StorageManager storage=app.getSystemService(StorageManager.class);
        if(storage==null)throw new IOException("Seekable descriptor unavailable");
        return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY,new ProxyFileDescriptorCallback(){
            @Override public long onGetSize()throws ErrnoException{
                try{return lease.size();}catch(IOException denied){throw new ErrnoException("size",OsConstants.EACCES);}
            }
            @Override public int onRead(long offset,int size,byte[] buffer)throws ErrnoException{
                try{return lease.read(offset,size,buffer);}
                catch(IOException|RuntimeException denied){throw new ErrnoException("read",OsConstants.EACCES);}
            }
            @Override public void onRelease(){lease.close();}
        },callback);
    }

    private static Raster copyFrame(Received frame,ByteBuffer owned,int page)throws IOException{
        int pages=frame.pages,width=frame.width,height=frame.height,stride=frame.stride;
        PdfReadLease.validatePageIndex(page,pages);
        int limit=PdfReadLease.MAX_PIXELS_PER_SIDE;
        long n=(long)stride*height;
        if(width<=0||width>limit||height<=0||height>limit||stride<width*4||n<=0||n>owned.capacity())
            throw new IOException("Invalid PDF raster");
        Raster output=new Raster(Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888),pages);
        boolean copied=false;
        try{
            if(output.bitmap.getRowBytes()!=stride||output.bitmap.getByteCount()!=n)
                throw new IOException("Invalid PDF raster layout");
            owned.position(0);owned.limit((int)n);
            output.bitmap.copyPixelsFromBuffer(owned);
            copied=true;return output;
        }finally{if(!copied)output.close();}
    }

    private static final class Received {
        final int width,height,stride,pages;
        Received(int width,int height,int stride,int pages){
            this.width=width;this.height=height;this.stride=stride;this.pages=pages;
        }
    }
    private static Binder receipt(int id,PdfReadLease.Scope scope,CompletableFuture<Received> frame){
        // Unique reply capability sent only to the explicitly bound, non-exported isolated service.
        // On Android 14+ also check the OS classifies the Binder caller as isolated.
        return new Binder(){
            @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags){
                if(code!=FRAME&&code!=UNAVAILABLE)return false;
                int uid=Binder.getCallingUid();
                if(uid<=0||uid==Process.myUid()||!scope.active()||frame.isDone()
                        ||(Build.VERSION.SDK_INT>=34&&!Process.isIsolatedUid(uid)))return false;
                try{
                    data.enforceInterface(RECEIPT);
                    if(data.readInt()!=id)return false;
                    if(code==UNAVAILABLE){frame.completeExceptionally(new IOException("PDF raster unavailable"));return true;}
                    if(data.readInt()!=Process.myUid())return false;
                    int width=data.readInt(),height=data.readInt(),stride=data.readInt(),pages=data.readInt();
                    int limit=PdfReadLease.MAX_PIXELS_PER_SIDE;
                    if(width<=0||width>limit||height<=0||height>limit||stride<width*4
                            ||(long)stride*height>MAX_RASTER_BYTES||pages<=0||pages>PdfReadLease.MAX_PAGES)
                        throw new IllegalArgumentException();
                    if(data.dataAvail()!=0||!scope.active())return false;
                    frame.complete(new Received(width,height,stride,pages));
                }catch(RuntimeException malformed){frame.completeExceptionally(new IOException("PDF raster unavailable"));}
                return true;
            }
        };
    }

    static Raster render(Context context,PdfReadLease lease,int page)throws IOException{
        if(!active.tryAcquire())throw new IOException("PDF preview busy");
        try{return renderOne(context,lease,page);}
        finally{active.release();}
    }

    private static Raster renderOne(Context context,PdfReadLease lease,int page)throws IOException{
        if(Build.VERSION.SDK_INT<30||Looper.myLooper()==Looper.getMainLooper()||Process.isIsolated()
                ||page<0||page>=PdfReadLease.MAX_PAGES)throw new IOException("PDF preview unavailable");
        Context app=context.getApplicationContext();
        PdfReadLease.Scope scope=lease.scope();
        scope.require();
        long deadline=SystemClock.elapsedRealtime()+TIMEOUT_MS;
        HandlerThread descriptor=new HandlerThread("Notes PDF descriptor");
        int id=nextId.updateAndGet(n->n==Integer.MAX_VALUE?1:n+1);
        CompletableFuture<Messenger> connection=new CompletableFuture<>();
        CompletableFuture<Received> frame=new CompletableFuture<>();
        IBinder.DeathRecipient died=()->frame.completeExceptionally(new IOException("PDF service stopped"));
        ServiceConnection link=new ServiceConnection(){
            @Override public void onServiceConnected(ComponentName name,IBinder service){connection.complete(new Messenger(service));}
            @Override public void onServiceDisconnected(ComponentName name){
                connection.completeExceptionally(new IOException("PDF service stopped"));died.binderDied();
            }
            @Override public void onBindingDied(ComponentName name){onServiceDisconnected(name);}
            @Override public void onNullBinding(ComponentName name){onServiceDisconnected(name);}
        };
        Messenger service=null;
        boolean bindAttempted=false,sent=false,linked=false,success=false;
        Raster raster=null;
        try{
            descriptor.start();
            Binder reply=receipt(id,scope,frame);
            bindAttempted=true;
            if(!app.bindService(new Intent(app,PdfIsolatedService.class),link,Context.BIND_AUTO_CREATE))
                throw new IOException("PDF service unavailable");
            service=waitFor(connection,deadline,scope);
            service.getBinder().linkToDeath(died,0);linked=true;
            try(ParcelFileDescriptor fd=proxy(app,lease,new Handler(descriptor.getLooper()));
                    SharedMemory pixels=SharedMemory.create("notes_pdf_raster",MAX_RASTER_BYTES)){
                // Allocate/map in the owner before the child is given a descriptor. The parser
                // never supplies FDs or object representations to the app (only frame dimensions).
                ByteBuffer mapped=pixels.mapReadOnly();
                try{
                    scope.require();
                    Bundle data=new Bundle(); data.putParcelable("pdf",fd);data.putInt("size",(int)lease.size());
                    data.putParcelable("raster",pixels);data.putBinder("receipt",reply);
                    Message call=Message.obtain(null,RENDER,id,page);call.setData(data);
                    // One-way Messenger IPC. If queuing throws after accepting, still attempt cancellation.
                    sent=true;service.send(call);
                    Received result=waitFor(frame,deadline,scope);
                    raster=copyFrame(result,mapped,page);
                    scope.require();
                }finally{SharedMemory.unmap(mapped);}
            }
            Raster output=raster;raster=null;success=true;return output;
        }catch(RemoteException|ErrnoException|RuntimeException|OutOfMemoryError unavailable){throw new IOException("PDF preview unavailable");}
        finally{
            // The input stays invalid when any cleanup runs and no unbind step depends on the preceding one.
            lease.close();
            if(!success&&sent&&service!=null)try{service.send(Message.obtain(null,CANCEL,id,0));}
                catch(RemoteException|RuntimeException ignored){}
            if(linked)try{service.getBinder().unlinkToDeath(died,0);}catch(RuntimeException ignored){}
            if(bindAttempted)try{app.unbindService(link);}catch(RuntimeException ignored){}
            frame.cancel(false);
            if(raster!=null)raster.close();
            if(descriptor.isAlive())descriptor.quitSafely();
        }
    }

    private PdfIsolatedReader(){}
}
