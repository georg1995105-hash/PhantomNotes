package pro.veor.notes.prototype;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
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
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

import static pro.veor.notes.prototype.PdfIsolatedProtocol.*;

/** Synthetic parent harness. Sends only the bounded read-only descriptor, page, request ticket and size. */
final class PdfIsolatedQaClient {
    private static final Semaphore active=new Semaphore(1);
    private static final AtomicInteger nextId=new AtomicInteger(1);
    private static final int EXCHANGE_TIMEOUT_MS=6200;
    static final class RendererDied extends IOException {
        private static final long serialVersionUID=1L;
        RendererDied(){super("Isolated PDF renderer terminated");}
    }
    static final class VerifiedRendererDeath extends IOException {
        private static final long serialVersionUID=1L;
        VerifiedRendererDeath(){super("Armed isolated renderer died on its bound binder");}
    }
    static final class Visible implements AutoCloseable {
        private final PdfReadLease.Scope scope;
        private Bitmap bitmap;
        final int pages,rendererUid;
        Visible(PdfReadLease.Scope scope,Bitmap bitmap,int pages,int rendererUid){
            this.scope=scope;this.bitmap=bitmap;this.pages=pages;this.rendererUid=rendererUid;
        }
        synchronized Bitmap takeIfCurrent(){
            if(!scope.active()){close();return null;}
            Bitmap out=bitmap;bitmap=null;return out;
        }
        @Override public synchronized void close(){if(bitmap!=null){bitmap.recycle();bitmap=null;}}
    }
    private static final class Frame implements AutoCloseable {
        final SharedMemory memory;
        final int width,height,stride,pages,uid;
        Frame(SharedMemory memory,Bundle b,int uid){
            this.memory=memory;this.uid=uid;
            width=b.getInt("width");height=b.getInt("height");stride=b.getInt("stride");pages=b.getInt("count");
        }
        @Override public void close(){memory.close();}
    }
    private static <T>T get(CompletableFuture<T> task,long end,PdfReadLease.Scope scope)throws IOException{
        while(true){
            scope.require();
            long time=end-SystemClock.elapsedRealtime();
            if(time<=0)throw new IOException("Isolated PDF renderer did not finish in time");
            try{return task.get(Math.min(75,time),TimeUnit.MILLISECONDS);}
            catch(TimeoutException pending){/* Recheck the live attachment and deadline. */}
            catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new InterruptedIOException();}
            catch(ExecutionException failed){
                Throwable cause=failed.getCause();
                if(cause instanceof IOException)throw (IOException)cause;
                throw new IOException("Isolated PDF renderer unavailable");
            }
        }
    }
    private static ParcelFileDescriptor openProxy(Context context,PdfReadLease lease,Handler callback,
            PdfReadLease.Scope scope,Runnable afterFirstReadForTest)throws IOException{
        StorageManager storage=context.getSystemService(StorageManager.class);
        if(storage==null)throw new IOException("No seekable Android descriptor");
        AtomicBoolean first=new AtomicBoolean(true);
        return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY,new ProxyFileDescriptorCallback(){
            @Override public long onGetSize()throws ErrnoException{
                try{return lease.size();}catch(IOException withdrawn){throw new ErrnoException("size",OsConstants.EACCES);}
            }
            @Override public int onRead(long offset,int size,byte[] buffer)throws ErrnoException{
                try{
                    int count=lease.read(offset,size,buffer);
                    if(count>0&&afterFirstReadForTest!=null&&first.getAndSet(false))afterFirstReadForTest.run();
                    if(!scope.active()){Arrays.fill(buffer,0,count,(byte)0);lease.close();throw new IOException();}
                    return count;
                }catch(IOException|RuntimeException withdrawn){throw new ErrnoException("read",OsConstants.EACCES);}
            }
            @Override public void onRelease(){lease.close();}
        },callback);
    }
    private static Bitmap copyFrame(Frame frame,int page)throws IOException{
        PdfReadLease.validatePageIndex(page,frame.pages);
        int limit=PdfReadLease.MAX_PIXELS_PER_SIDE;
        int n=frame.memory.getSize();
        if(frame.width<=0||frame.width>limit||frame.height<=0||frame.height>limit
             ||frame.stride<frame.width*4||n<=0||n>MAX_RASTER_BYTES||(long)frame.stride*frame.height!=n)
            throw new IOException("Unbounded isolated raster");
        Bitmap bitmap=Bitmap.createBitmap(frame.width,frame.height,Bitmap.Config.ARGB_8888);
        boolean copied=false;
        try{
            if(bitmap.getRowBytes()!=frame.stride||bitmap.getByteCount()!=n)throw new IOException("Unexpected raster layout");
            ByteBuffer read=frame.memory.mapReadOnly();
            try{bitmap.copyPixelsFromBuffer(read);}finally{SharedMemory.unmap(read);}
            copied=true;return bitmap;
        }catch(ErrnoException denied){throw new IOException("Could not read the isolated raster");}
        finally{if(!copied)bitmap.recycle();}
    }

    static Visible renderSynthetic(Context context,byte[] source,int page,PdfReadLease.Scope scope,
            boolean crashForTest,Runnable afterFirstReadForTest)throws IOException{
        if(Looper.myLooper()==Looper.getMainLooper()||Process.isIsolated()||context==null
                ||!PACKAGE.equals(context.getPackageName())||!active.tryAcquire())
            throw new IOException("PDF QA needs its disposable parent worker");
        Context app=context.getApplicationContext();
        HandlerThread thread=new HandlerThread("Synthetic PDF descriptor");
        HandlerThread receiptThread=new HandlerThread("Synthetic PDF result");
        int id=nextId.getAndIncrement();
        CompletableFuture<Messenger> connection=new CompletableFuture<>();
        CompletableFuture<Frame> result=new CompletableFuture<>();
        CompletableFuture<Integer> armed=new CompletableFuture<>();
        CompletableFuture<Boolean> death=new CompletableFuture<>();
        IBinder.DeathRecipient died=()->{
            death.complete(true);
            result.completeExceptionally(new RendererDied());
        };
        ServiceConnection link=new ServiceConnection(){
            @Override public void onServiceConnected(ComponentName name,IBinder service){connection.complete(new Messenger(service));}
            @Override public void onServiceDisconnected(ComponentName name){
                connection.completeExceptionally(new RendererDied());result.completeExceptionally(new RendererDied());
            }
            @Override public void onBindingDied(ComponentName name){onServiceDisconnected(name);}
            @Override public void onNullBinding(ComponentName name){onServiceDisconnected(name);}
        };
        Messenger service=null;
        boolean bound=false,sent=false,successful=false,linked=false;
        Bitmap bitmap=null;
        try(PdfReadLease lease=PdfReadLease.open(source,scope)){
            if(page<0||page>=PdfReadLease.MAX_PAGES)throw new IOException("PDF page outside limits");
            thread.start();receiptThread.start();
            Handler proxyHandler=new Handler(thread.getLooper());
            Messenger receipt=new Messenger(new Handler(receiptThread.getLooper(),message->{
                SharedMemory memory=null;
                try{
                    Bundle data=message.getData();
                    memory=parcel(data,"pixels",SharedMemory.class);
                    if(message.arg1!=id)return true;
                    int from=message.sendingUid;
                    boolean isolated=from>0&&from!=Process.myUid()&&data.getInt("renderer_uid",-1)==from
                        &&data.getInt("owner_uid",-1)==Process.myUid()
                        &&(Build.VERSION.SDK_INT<34||Process.isIsolatedUid(from));
                    if(crashForTest&&isolated&&message.what==CRASH_ARMED&&memory==null){
                        int pid=data.getInt("renderer_pid",-1);
                        if(pid<=0||pid==Process.myPid())throw new IllegalArgumentException();
                        armed.complete(pid);
                    }else if(!crashForTest&&isolated&&message.what==FRAME&&memory!=null){
                        if(result.complete(new Frame(memory,data,from)))memory=null; // ownership to waiting caller
                    }else throw new IllegalArgumentException();
                }catch(RuntimeException malformed){
                    IOException failed=new IOException("Untrusted or unavailable isolated raster");
                    armed.completeExceptionally(failed);result.completeExceptionally(failed);
                }finally{if(memory!=null)memory.close();}
                return true;
            }));
            Intent explicit=new Intent(app,PdfIsolatedQaService.class);
            long deadline=SystemClock.elapsedRealtime()+EXCHANGE_TIMEOUT_MS;
            bound=app.bindService(explicit,link,Context.BIND_AUTO_CREATE);
            if(!bound)throw new IOException("Isolated PDF service unavailable");
            service=get(connection,deadline,scope);
            service.getBinder().linkToDeath(died,0);linked=true;
            try(ParcelFileDescriptor pdf=openProxy(app,lease,proxyHandler,scope,afterFirstReadForTest)){
                scope.require();
                Bundle data=new Bundle();data.putParcelable("pdf",pdf);data.putInt("size",(int)lease.size());
                Message call=Message.obtain(null,crashForTest?CRASH_FOR_TEST:RENDER,id,page);
                call.replyTo=receipt;call.setData(data);
                service.send(call);sent=true;
                if(crashForTest){
                    get(armed,deadline,scope);
                    get(death,deadline,scope);
                    throw new VerifiedRendererDeath();
                }
                Frame frame=get(result,deadline,scope);
                bitmap=copyFrame(frame,page);
                scope.require();
                Visible visible=new Visible(scope,bitmap,frame.pages,frame.uid);
                bitmap=null;successful=true;return visible;
            }
        }catch(RemoteException disconnected){throw new RendererDied();}
        catch(RuntimeException|OutOfMemoryError unavailable){throw new IOException("Isolated PDF preview unavailable");}
        finally{
            try{
                if(!successful&&sent&&service!=null)try{service.send(Message.obtain(null,CANCEL,id,0));}
                    catch(RemoteException|RuntimeException ignored){}
                try{if(linked)service.getBinder().unlinkToDeath(died,0);}
                finally{if(bound)app.unbindService(link);}
            }finally{
                if(!result.cancel(false)&&result.isDone()&&!result.isCompletedExceptionally()){
                    Frame frame=result.getNow(null);if(frame!=null)frame.close();
                }
                if(bitmap!=null)bitmap.recycle();
                if(thread.isAlive())thread.quitSafely();
                if(receiptThread.isAlive())receiptThread.quitSafely();
                active.release();
            }
        }
    }
}
