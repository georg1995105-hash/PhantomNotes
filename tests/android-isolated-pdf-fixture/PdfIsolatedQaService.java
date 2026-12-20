package pro.veor.notes.prototype;

import android.Manifest;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;
import android.os.SharedMemory;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static pro.veor.notes.prototype.PdfIsolatedProtocol.*;

/** Separate zero-permission synthetic renderer; no activity, exported URI, network or custom JNI. */
public final class PdfIsolatedQaService extends Service {
    private static final long HARD_TIMEOUT_MS=4000;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Messenger api=new Messenger(new Handler(Looper.getMainLooper(),this::request));
    private int active;
    private Runnable watchdog;

    @Override public IBinder onBind(Intent intent){
        return PACKAGE.equals(getPackageName())&&Process.isIsolated()?api.getBinder():null;
    }
    private boolean request(Message request){
        if(!Process.isIsolated()||request.sendingUid!=getApplicationInfo().uid||request.sendingUid==Process.myUid())return true;
        if(request.what==CANCEL&&active!=0&&request.arg1==active){die();return true;}
        if(request.what!=RENDER&&request.what!=CRASH_FOR_TEST)return true;
        Bundle args=request.getData();
        ParcelFileDescriptor fd=parcel(args,"pdf",ParcelFileDescriptor.class);
        int size=args.getInt("size",-1),id=request.arg1,page=request.arg2,owner=request.sendingUid;
        Messenger reply=request.replyTo;
        if(fd==null||reply==null||id<=0||active!=0||size<=0||size>PdfReadLease.MAX_BYTES
                ||page<0||page>=PdfReadLease.MAX_PAGES){close(fd);unavailable(reply,id);return true;}
        boolean crash=request.what==CRASH_FOR_TEST;
        active=id;
        watchdog=()->{if(active==id)die();};
        main.postDelayed(watchdog,HARD_TIMEOUT_MS);
        worker.execute(()->{
            Bundle result=null;
            boolean fdOwnedByRenderer=false;
            try{
                requireIsolation();
                StructStat stat=Os.fstat(fd.getFileDescriptor());
                int mode=Os.fcntlInt(fd.getFileDescriptor(),OsConstants.F_GETFL,0)&OsConstants.O_ACCMODE;
                if(mode!=OsConstants.O_RDONLY||!OsConstants.S_ISREG(stat.st_mode)||stat.st_size!=size)
                    throw new IOException("Unexpected PDF descriptor");
                if(crash){
                    // Report that the actual isolated process opened this request's bounded FD.
                    // Client proof still requires DeathRecipient on this same binder.
                    Bundle armed=new Bundle();armed.putInt("renderer_uid",Process.myUid());
                    armed.putInt("owner_uid",owner);armed.putInt("renderer_pid",Process.myPid());
                    Message marker=Message.obtain(null,CRASH_ARMED,id,0);marker.setData(armed);
                    reply.send(marker);
                    die();throw new IOException("Synthetic renderer stopped");
                }
                try(PdfRenderer renderer=new PdfRenderer(fd)){
                    fdOwnedByRenderer=true;
                    int count=renderer.getPageCount();PdfReadLease.validatePageIndex(page,count);
                    try(PdfRenderer.Page pdf=renderer.openPage(page)){
                        int[] shape=PdfReadLease.rasterSize(pdf.getWidth(),pdf.getHeight());
                        Bitmap bitmap=Bitmap.createBitmap(shape[0],shape[1],Bitmap.Config.ARGB_8888);
                        try{
                            bitmap.eraseColor(Color.WHITE);
                            pdf.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            result=pack(bitmap,count,owner);
                        }finally{bitmap.recycle();}
                    }
                }
            }catch(Exception|OutOfMemoryError unavailable){
                release(result);result=null;
            }finally{if(!fdOwnedByRenderer)close(fd);}
            Bundle packet=result;
            main.post(()->complete(id,reply,packet));
        });
        return true;
    }
    private void requireIsolation()throws IOException{
        if(!Process.isIsolated()||checkSelfPermission(Manifest.permission.INTERNET)!=PackageManager.PERMISSION_DENIED
                ||checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_DENIED)
            throw new IOException("Renderer isolation unavailable");
        // Known QA-only canary; no path or data is passed by the caller.
        String file=getApplicationInfo().dataDir;
        if(file==null)throw new IOException("Cannot verify fixture isolation");
        try(FileInputStream ignored=new FileInputStream(new File(file,"files/"+SYNTHETIC_CANARY))){
            throw new IllegalStateException("Isolated process opened the owner's canary");
        }catch(java.io.FileNotFoundException|SecurityException denied){/* Expected for the isolated UID. */}
    }
    private static Bundle pack(Bitmap bitmap,int pages,int owner)throws Exception{
        long size=(long)bitmap.getRowBytes()*bitmap.getHeight();
        if(size<=0||size>MAX_RASTER_BYTES)throw new IOException("Oversized raster");
        SharedMemory pixels=SharedMemory.create("synthetic_pdf_raster",(int)size);
        boolean ready=false;
        try{
            ByteBuffer mapped=pixels.mapReadWrite();
            try{bitmap.copyPixelsToBuffer(mapped);}finally{SharedMemory.unmap(mapped);}
            if(!pixels.setProtect(OsConstants.PROT_READ))throw new IOException("Raster could not be sealed read-only");
            Bundle result=new Bundle();
            result.putParcelable("pixels",pixels);
            result.putInt("width",bitmap.getWidth());result.putInt("height",bitmap.getHeight());
            result.putInt("stride",bitmap.getRowBytes());result.putInt("count",pages);
            result.putInt("renderer_uid",Process.myUid());result.putInt("owner_uid",owner);
            ready=true;return result;
        }finally{if(!ready)pixels.close();}
    }
    private void complete(int id,Messenger reply,Bundle result){
        if(active!=id){release(result);return;}
        active=0;main.removeCallbacks(watchdog);watchdog=null;
        if(result==null){unavailable(reply,id);return;}
        try{
            Message response=Message.obtain(null,FRAME,id,0);response.setData(result);reply.send(response);
        }catch(RemoteException|RuntimeException disconnected){/* The client has discarded this request. */}
        finally{release(result);}
    }
    private static void unavailable(Messenger reply,int id){
        if(reply!=null)try{reply.send(Message.obtain(null,UNAVAILABLE,id,0));}catch(RemoteException|RuntimeException ignored){}
    }
    private static void release(Bundle result){
        if(result!=null){
            SharedMemory memory=parcel(result,"pixels",SharedMemory.class);if(memory!=null)memory.close();
        }
    }
    private static void close(ParcelFileDescriptor file){
        if(file!=null)try{file.close();}catch(IOException ignored){}
    }
    private void die(){if(Process.isIsolated())Process.killProcess(Process.myPid());}
    @Override public void onDestroy(){
        if(watchdog!=null)main.removeCallbacks(watchdog);
        worker.shutdownNow();
        if(active!=0)die();
        super.onDestroy();
    }
}
