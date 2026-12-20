package pro.veor.notes;

import android.content.Context;
import android.graphics.Canvas;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

/**
 * Scoped in-app raster preview. The owner must close it on authorization/revision changes,
 * on Activity pause, and on card collapse. Do not pass an unverified peer's bytes to this component.
 */
final class PeerPdfPreview extends ImageView implements AutoCloseable {
    private static final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,10,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1),task->new Thread(task,"Notes PDF preview"));
    static {worker.allowCoreThreadTimeOut(true);}
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final PdfFrameSlot<PdfIsolatedReader.Raster> slot=new PdfFrameSlot<>(PdfIsolatedReader.Raster::close);
    private final AtomicBoolean closed=new AtomicBoolean();
    private volatile PdfReadLease current;
    private FutureTask<Void> job;
    private Runnable abandon;

    PeerPdfPreview(Context context){
        super(context);
        setScaleType(ScaleType.FIT_CENTER);
        setSaveEnabled(false);
    }

    static boolean supported(){return Build.VERSION.SDK_INT>=30;}

    private void mainThread(){
        if(Looper.myLooper()!=Looper.getMainLooper())throw new IllegalStateException("PDF preview must run on UI");
    }
    private boolean visibleNow(){
        return !closed.get()&&isAttachedToWindow()&&getWindowVisibility()==VISIBLE&&isShown();
    }

    /**
     * Accepts exclusive ownership of an authorized, already bounded in-memory copy.
     * reports total pages, or 0 on failure; a withdrawn request does not report a callback.
     */
    void renderPage(byte[] owned,int page,IntConsumer report){
        if(Looper.myLooper()!=Looper.getMainLooper()){
            if(owned!=null)Arrays.fill(owned,(byte)0);
            throw new IllegalStateException("PDF preview must run on UI");
        }
        suspend();
        if(!supported()||!visibleNow()||page<0||page>=PdfReadLease.MAX_PAGES){
            if(owned!=null)Arrays.fill(owned,(byte)0);
            if(report!=null)report.accept(0);
            return;
        }
        PdfReadLease.Scope scope=new PdfReadLease.Scope();
        final PdfReadLease lease;
        try{lease=PdfReadLease.take(owned,scope);}
        catch(IOException denied){if(report!=null)report.accept(0);return;}
        current=lease;
        slot.begin(scope);
        if(closed.get()){suspend();return;}
        Context app=getContext().getApplicationContext();
        job=new FutureTask<>(()->{
            try(PdfReadLease ignored=lease){
                PdfIsolatedReader.Raster result=PdfIsolatedReader.render(app,lease,page);
                if(slot.offer(scope,result))ui.post(()->complete(scope,report));
            }catch(IOException|RuntimeException|OutOfMemoryError unavailable){ui.post(()->complete(scope,report));}
            return null;
        });
        // Covers contention/queue delay as well as Binder receipt. Never cancel from a native parser thread.
        abandon=()->{
            if(current!=lease||!scope.active())return;
            suspend();
            if(report!=null&&visibleNow())report.accept(0);
        };
        ui.postDelayed(abandon,6500);
        try{worker.execute(job);}catch(RejectedExecutionException full){abandon.run();}
    }

    private void complete(PdfReadLease.Scope scope,IntConsumer report){
        PdfReadLease lease=current;
        if(lease==null||lease.scope()!=scope||!scope.active())return;
        if(!visibleNow()){suspend();return;}
        if(abandon!=null){ui.removeCallbacks(abandon);abandon=null;}
        job=null;
        PdfIsolatedReader.Raster result=slot.show(scope);
        if(result==null){suspend();if(report!=null)report.accept(0);return;}
        // No callback gets the bitmap. All rendering is owned by this view and cleared on revocation.
        setImageBitmap(result.bitmap);
        if(!scope.active()||closed.get()){suspend();return;}
        if(report!=null)report.accept(result.pages);
    }

    void suspend(){
        mainThread();
        PdfReadLease lease=current;current=null;
        if(lease!=null)lease.invalidate();
        if(abandon!=null){ui.removeCallbacks(abandon);abandon=null;}
        FutureTask<Void> task=job;job=null;
        if(task!=null){task.cancel(true);worker.remove(task);}
        // Drop the drawable first so no future canvas call sees a recycled bitmap.
        setImageDrawable(null);
        slot.clear();
        invalidate();
    }

    @Override public void close(){
        closed.set(true);
        PdfReadLease lease=current;
        if(lease!=null)lease.scope().revoke();
        if(Looper.myLooper()==Looper.getMainLooper())suspend();
        else ui.postAtFrontOfQueue(this::suspend);
    }
    @Override protected void onDraw(Canvas canvas){
        PdfReadLease lease=current;
        if(!closed.get()&&lease!=null&&lease.scope().active())super.onDraw(canvas);
    }
    @Override protected void onDetachedFromWindow(){suspend();super.onDetachedFromWindow();}
    @Override public void onVisibilityAggregated(boolean visible){super.onVisibilityAggregated(visible);if(!visible)suspend();}
}
