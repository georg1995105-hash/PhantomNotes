package pro.veor.notes;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.widget.FrameLayout;
import android.os.Build;
import android.view.*;
import android.widget.AbsListView;

/** TV focus ring follows the actual native focus; it never receives touch or keys.
 * AdapterView rows already paint their selected tile; don't outline the entire grid. */
abstract class EmeraldActivity extends Activity {
    // Paint the system status region with the actual screen surface, not a second
    // opaque theme color. Leave Android's navigation/keyboard fit unchanged; only
    // the status region extends behind the UI. Content is inset independently.
    private FrameLayout statusSurface;
    private boolean readerOwnsInsets;
    @Override public void setContentView(View content){
        if(SpaceAccess.tv(this)){super.setContentView(content);return;}
        FrameLayout host=new FrameLayout(this);
        Drawable surface=content.getBackground();
        if(surface!=null){content.setBackground(null);host.setBackground(surface);}
        else host.setBackgroundColor(this instanceof SpaceCamera?Color.BLACK:MainActivity.spacePalette(this)[0]);
        host.addView(content,new FrameLayout.LayoutParams(-1,-1));
        statusSurface=host;
        host.setOnApplyWindowInsetsListener((v,insets)->{
            int top=0;
            if(!readerOwnsInsets){
                top=Build.VERSION.SDK_INT>=30?insets.getInsets(WindowInsets.Type.statusBars()).top:insets.getSystemWindowInsetTop();
                android.view.DisplayCutout cutout=insets.getDisplayCutout();
                if(cutout!=null)top=Math.max(top,cutout.getSafeInsetTop());
            }
            if(v.getPaddingTop()!=top)v.setPadding(0,top,0,0);
            // Do not consume: an editor, Space search or reader still needs IME/navigation insets.
            return insets;
        });
        super.setContentView(host);
        applyStatusSurface();
        host.requestApplyInsets();
    }
    protected final void applyStatusSurface(){
        if(SpaceAccess.tv(this)||readerOwnsInsets)return;
        Window w=getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
        w.setStatusBarColor(Color.TRANSPARENT);
        if(Build.VERSION.SDK_INT>=29)w.setStatusBarContrastEnforced(false);
        View decor=w.getDecorView();
        int flags=decor.getSystemUiVisibility()|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        boolean light=!(this instanceof SpaceCamera)&&Color.luminance(MainActivity.spacePalette(this)[0])>.5f;
        flags=light?flags|View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR:flags&~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        decor.setSystemUiVisibility(flags);
        if(statusSurface!=null)statusSurface.requestApplyInsets();
    }
    protected final void readerStatusSurface(boolean enter){
        readerOwnsInsets=enter;
        if(statusSurface!=null){
            if(enter)statusSurface.setPadding(0,0,0,0);
            statusSurface.requestApplyInsets();
        }
        if(!enter)applyStatusSurface();
    }
    private ViewTreeObserver.OnGlobalFocusChangeListener ringListener;
    private GradientDrawable ring;private View marked;
    private final View.OnLayoutChangeListener resize=(v,l,t,r,b,ol,ot,or,ob)->{if(v==marked&&ring!=null)sizeRing(v);};
    @Override public void onContentChanged(){super.onContentChanged();if(!SpaceAccess.tv(this))return;
        View decor=getWindow().getDecorView();
        if(ringListener==null){ringListener=(old,v)->mark(v);decor.getViewTreeObserver().addOnGlobalFocusChangeListener(ringListener);}
        mark(decor.findFocus());
    }
    private void sizeRing(View v){int inset=Emerald.dp(this,1);ring.setBounds(inset,inset,Math.max(inset,v.getWidth()-inset),Math.max(inset,v.getHeight()-inset));}
    private void mark(View v){
        if(marked!=null){marked.removeOnLayoutChangeListener(resize);marked.getOverlay().remove(ring);marked=null;}
        if(v==null||v instanceof AbsListView||!v.isShown()||v.isInTouchMode())return;
        int c=MainActivity.spacePalette(this)[2];ring=new GradientDrawable();ring.setColor(Color.TRANSPARENT);ring.setCornerRadius(Emerald.dp(this,10));ring.setStroke(Emerald.dp(this,3),c);
        marked=v;sizeRing(v);v.getOverlay().add(ring);v.addOnLayoutChangeListener(resize);
    }
    @Override protected void onDestroy(){if(ringListener!=null){View d=getWindow().getDecorView();if(d.getViewTreeObserver().isAlive())d.getViewTreeObserver().removeOnGlobalFocusChangeListener(ringListener);mark(null);}super.onDestroy();}
}
