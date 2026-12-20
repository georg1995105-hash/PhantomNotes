package pro.veor.notes;

import android.content.Context;
import android.graphics.Canvas;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Single-use in-app view for an individually authorized, private HTML snapshot. */
final class PeerHtmlPreview extends FrameLayout implements AutoCloseable {
    private static final int TIMEOUT_MS=7000;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final AtomicBoolean revoked,closed=new AtomicBoolean();
    private final TextView cover;
    private byte[] owned;
    private SpaceHtmlViewer viewer;
    private final Runnable timeout=this::unavailable;
    private boolean shown;

    // The host must keep its screen-capture policy and close on page exit/background.
    PeerHtmlPreview(Context context,byte[] validatedSource,boolean xhtml){
        this(context,validatedSource,xhtml,new AtomicBoolean());
    }
    PeerHtmlPreview(Context context,byte[] validatedSource,boolean xhtml,AtomicBoolean revoked){
        super(context);
        this.revoked=revoked;
        if(Looper.myLooper()!=Looper.getMainLooper()||revoked==null||validatedSource==null
                ||validatedSource.length==0||validatedSource.length>SpaceNotePhoto.MAX_HTML)
            throw new IllegalArgumentException("Unavailable paired HTML preview");
        setSaveFromParentEnabled(false);
        setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if(Build.VERSION.SDK_INT>=29)setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        cover=new TextView(context);
        cover.setText("Загрузка HTML…");
        cover.setGravity(Gravity.CENTER);
        cover.setBackgroundColor(0xfffafafa);
        cover.setTextColor(0xff202020);
        addView(cover,new LayoutParams(-1,-1));
        if(revoked.get()){close();return;}
        owned=validatedSource.clone();
        if(revoked.get()){close();return;}
        try{
            viewer=SpaceHtmlViewer.pairedStatic(context,owned,xhtml,revoked,this::present,this::unavailable);
            addView(viewer,0,new LayoutParams(-1,-1));
            if(revoked.get())close();
        }catch(RuntimeException|LinkageError failure){if(revoked.get())close();else unavailable();}
    }

    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        if(!shown&&!revoked.get()&&viewer!=null){
            shown=true;
            ui.postDelayed(timeout,TIMEOUT_MS);
            try{viewer.start();}catch(RuntimeException|LinkageError failure){unavailable();}
        }
    }

    private void present(){
        if(revoked.get()||!isAttachedToWindow())return;
        ui.removeCallbacks(timeout);
        cover.setVisibility(View.GONE);
    }

    private void unavailable(){
        if(revoked.get())return;
        release();
        cover.setText("Не удалось открыть HTML");
        cover.setVisibility(View.VISIBLE);
    }

    private void release(){
        ui.removeCallbacks(timeout);
        SpaceHtmlViewer old=viewer;viewer=null;
        if(old!=null)old.close();
        byte[] source=owned;owned=null;
        if(source!=null)Arrays.fill(source,(byte)0);
    }

    @Override protected void dispatchDraw(Canvas canvas){
        if(!revoked.get())super.dispatchDraw(canvas);
    }

    @Override protected void onDetachedFromWindow(){
        super.onDetachedFromWindow();
        close();
    }

    void scrollPage(int direction){
        if(revoked.get()||viewer==null||cover.getVisibility()==View.VISIBLE)return;
        if(direction<0)viewer.pageUp(false);else if(direction>0)viewer.pageDown(false);
    }

    /** A receiver may revoke off-main before changing disk state or refreshing any adapter. */
    @Override public void close(){
        revoked.set(true);
        if(!closed.compareAndSet(false,true))return;
        if(Looper.myLooper()==Looper.getMainLooper())dismiss();
        else ui.postAtFrontOfQueue(this::dismiss);
    }

    private void dismiss(){
        setVisibility(View.GONE);
        release();
        removeAllViews();
    }
}
