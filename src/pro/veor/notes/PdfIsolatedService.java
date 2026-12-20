package pro.veor.notes;

import android.Manifest;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;
import android.os.SharedMemory;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static pro.veor.notes.PdfIsolatedProtocol.*;

/** Isolated, non-exported PDF worker. No URI permissions, browser fallback or private app storage. */
public final class PdfIsolatedService extends Service {
    private static final long HARD_TIMEOUT_MS=4000;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Messenger api=new Messenger(new Handler(Looper.getMainLooper(),this::request));
    private int active;
    private Runnable watchdog;

    @Override public IBinder onBind(Intent intent){
        return Build.VERSION.SDK_INT>=30&&Process.isIsolated()?api.getBinder():null;
    }
    private boolean request(Message request){
        if(!Process.isIsolated()||request.sendingUid!=getApplicationInfo().uid||request.sendingUid==Process.myUid())return true;
        if(request.what==CANCEL&&active!=0&&request.arg1==active){die();return true;}
        if(request.what!=RENDER)return true;
        Bundle args=request.getData();
        ParcelFileDescriptor fd=parcel(args,"pdf",ParcelFileDescriptor.class);
        SharedMemory pixels=parcel(args,"raster",SharedMemory.class);
        int size=args.getInt("size",-1),id=request.arg1,page=request.arg2,owner=request.sendingUid;
        IBinder reply=args.getBinder("receipt");
        if(fd==null||pixels==null||pixels.getSize()!=MAX_RASTER_BYTES||reply==null||id<=0||active!=0
                ||size<=0||size>PdfReadLease.MAX_BYTES||page<0||page>=PdfReadLease.MAX_PAGES){
            close(fd);if(pixels!=null)pixels.close();unavailable(reply,id);return true;
        }
        active=id;
        watchdog=()->{if(active==id)die();};
        main.postDelayed(watchdog,HARD_TIMEOUT_MS);
        worker.execute(()->{
            RasterFrame result=null;
            boolean fdOwnedByRenderer=false;
            try{
                requireIsolation();
                StructStat stat=Os.fstat(fd.getFileDescriptor());
                int mode=Os.fcntlInt(fd.getFileDescriptor(),OsConstants.F_GETFL,0)&OsConstants.O_ACCMODE;
                if(mode!=OsConstants.O_RDONLY||!OsConstants.S_ISREG(stat.st_mode)||stat.st_size!=size)
                    throw new IOException("Unexpected PDF descriptor");
                try(PdfRenderer renderer=new PdfRenderer(fd)){
                    fdOwnedByRenderer=true;
                    int count=renderer.getPageCount();PdfReadLease.validatePageIndex(page,count);
                    try(PdfRenderer.Page pdf=renderer.openPage(page)){
                        int[] shape=PdfReadLease.rasterSize(pdf.getWidth(),pdf.getHeight());
                        Bitmap bitmap=Bitmap.createBitmap(shape[0],shape[1],Bitmap.Config.ARGB_8888);
                        try{
                            bitmap.eraseColor(Color.WHITE);
                            pdf.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            result=pack(pixels,bitmap,count);
                        }finally{bitmap.recycle();}
                    }
                }
            }catch(Exception|OutOfMemoryError unavailable){
                result=null;
            }finally{try{if(!fdOwnedByRenderer)close(fd);}finally{pixels.close();}}
            RasterFrame packet=result;
            main.post(()->complete(id,owner,reply,packet));
        });
        return true;
    }
    private void requireIsolation()throws IOException{
        if(!Process.isIsolated()||checkSelfPermission(Manifest.permission.INTERNET)!=PackageManager.PERMISSION_DENIED
                ||checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_DENIED)
            throw new IOException("Renderer isolation unavailable");
    }
    private static final class RasterFrame {
        final int width,height,stride,pages;
        RasterFrame(Bitmap bitmap,int pages){
            width=bitmap.getWidth();height=bitmap.getHeight();stride=bitmap.getRowBytes();this.pages=pages;
        }
    }
    private static RasterFrame pack(SharedMemory pixels,Bitmap bitmap,int pages)throws Exception{
        long size=(long)bitmap.getRowBytes()*bitmap.getHeight();
        if(size<=0||size>pixels.getSize())throw new IOException("Oversized raster");
        ByteBuffer mapped=pixels.mapReadWrite();
        try{bitmap.copyPixelsToBuffer(mapped);}finally{SharedMemory.unmap(mapped);}
        return new RasterFrame(bitmap,pages);
    }
    private void complete(int id,int owner,IBinder reply,RasterFrame result){
        if(active!=id)return;
        active=0;main.removeCallbacks(watchdog);watchdog=null;
        if(result==null){unavailable(reply,id);return;}
        Parcel data=Parcel.obtain();
        try{
            data.writeInterfaceToken(RECEIPT);
            data.writeInt(id);data.writeInt(owner);data.writeInt(result.width);data.writeInt(result.height);
            data.writeInt(result.stride);data.writeInt(result.pages);
            reply.transact(FRAME,data,null,IBinder.FLAG_ONEWAY);
        }catch(RemoteException|RuntimeException disconnected){/* The client has discarded this request. */}
        finally{data.recycle();}
    }
    private static void unavailable(IBinder reply,int id){
        if(reply==null)return;
        Parcel data=Parcel.obtain();
        try{
            data.writeInterfaceToken(RECEIPT);data.writeInt(id);
            reply.transact(UNAVAILABLE,data,null,IBinder.FLAG_ONEWAY);
        }catch(RemoteException|RuntimeException ignored){}
        finally{data.recycle();}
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
