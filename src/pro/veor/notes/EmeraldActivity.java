package pro.veor.notes;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.AbsListView;

/** TV focus ring follows the actual native focus; it never receives touch or keys.
 * AdapterView rows already paint their selected tile; don't outline the entire grid. */
abstract class EmeraldActivity extends Activity {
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
