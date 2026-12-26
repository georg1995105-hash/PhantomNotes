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
    // opaque theme color. The decor exposes real status/navigation/cutout/IME
    // insets; content uses the safe rectangle, not synthetic keyboard padding.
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
            int left=0,top=0,right=0,bottom=0;
            if(!readerOwnsInsets){
                if(Build.VERSION.SDK_INT>=30){
                    android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                    android.graphics.Insets ime=insets.getInsets(WindowInsets.Type.ime());
                    left=bars.left;top=bars.top;right=bars.right;bottom=Math.max(bars.bottom,ime.bottom);
                }else{
                    // Legacy WindowInsets reports the resized/IME rectangle even
                    // while layout flags draw under the bars.
                    left=insets.getSystemWindowInsetLeft();top=insets.getSystemWindowInsetTop();
                    right=insets.getSystemWindowInsetRight();bottom=insets.getSystemWindowInsetBottom();
                    DisplayCutout cutout=insets.getDisplayCutout();
                    if(cutout!=null){left=Math.max(left,cutout.getSafeInsetLeft());top=Math.max(top,cutout.getSafeInsetTop());right=Math.max(right,cutout.getSafeInsetRight());bottom=Math.max(bottom,cutout.getSafeInsetBottom());}
                }
            }
            if(v.getPaddingLeft()!=left||v.getPaddingTop()!=top||v.getPaddingRight()!=right||v.getPaddingBottom()!=bottom)
                v.setPadding(left,top,right,bottom);
            // Do not consume: an editor, Space search or reader still needs IME/navigation insets.
            return insets;
        });
        if(Build.VERSION.SDK_INT<30)host.getViewTreeObserver().addOnGlobalLayoutListener(()->{
            if(host!=statusSurface||readerOwnsInsets||!host.isShown()||host.getHeight()==0)return;
            android.graphics.Rect visible=new android.graphics.Rect();host.getWindowVisibleDisplayFrame(visible);
            int[] loc=new int[2];host.getLocationOnScreen(loc);
            int covered=Math.max(0,loc[1]+host.getHeight()-visible.bottom);
            WindowInsets insets=host.getRootWindowInsets();
            int nav=insets==null?0:insets.getStableInsetBottom();
            int bottom=Math.max(nav,covered);
            if(host.getPaddingBottom()!=bottom)host.setPadding(host.getPaddingLeft(),host.getPaddingTop(),host.getPaddingRight(),bottom);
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
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(this instanceof SpaceCamera?Color.BLACK:Emerald.topColor(this)));
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setSoftInputMode((w.getAttributes().softInputMode&~WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if(Build.VERSION.SDK_INT>=29)w.setStatusBarContrastEnforced(false);
        View decor=w.getDecorView();
        int flags=decor.getSystemUiVisibility();
        if(Build.VERSION.SDK_INT>=30){
            w.setDecorFitsSystemWindows(false);
            flags=decor.getSystemUiVisibility();
        }else flags|=View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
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
