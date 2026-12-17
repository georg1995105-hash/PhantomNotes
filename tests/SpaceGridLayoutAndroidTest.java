package pro.veor.notes;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.TextView;

/** Real GridView bounds on a disposable Android runtime; no app data or network. */
public final class SpaceGridLayoutAndroidTest extends Instrumentation {
    public static final class Screen extends Activity {
        FrameLayout parent;
        @Override public void onCreate(Bundle b){
            super.onCreate(b);parent=new FrameLayout(this);setContentView(parent);
        }
    }
    private interface LayoutNow {void now();}
    private static final class Old extends GridView implements LayoutNow {
        Old(Activity a){super(a);}
        @Override public void now(){layoutChildren();}
    }
    private static final class Fixed extends SpaceGridLayout implements LayoutNow {
        Fixed(Activity a){super(a);}
        @Override public void now(){layoutChildren();}
    }
    private static void must(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}
    @Override public void onStart(){
        Bundle out=new Bundle();
        try{
            Activity activity=startActivitySync(new Intent(getTargetContext(),Screen.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            runOnMainSync(()->{
                Screen screen=(Screen)activity;
                for(int width:new int[]{420,900}){
                    Old old=new Old(screen);prepare(screen,old,width);
                    staleWidths(old);old.now();
                    must(!fullWidth(old,width),"Control did not reproduce retained child widths");
                    Fixed fixed=new Fixed(screen);prepare(screen,fixed,width);
                    staleWidths(fixed);fixed.now();
                    must(fullWidth(fixed,width),"Reused folder/list row kept its previous grid width");
                    fixed.setNumColumns(4);layout(fixed,width);
                    assertGrid(fixed);
                    fixed.setNumColumns(1);layout(fixed,width);
                    staleWidths(fixed);fixed.now(); // selection/reflow after Back and refresh
                    must(fullWidth(fixed,width),"Return to folders did not span the pane");
                }
                screen.finish();
            });
            out.putString("stream","\nPASS real Android GridView: stale-width red, full-width Back/refresh and non-overlapping grid green on two pane widths\n");
            finish(Activity.RESULT_OK,out);
        }catch(Throwable error){
            out.putString("stream","\nFAIL grid bounds: "+error+"\n");
            finish(Activity.RESULT_CANCELED,out);
        }
    }
    private static void prepare(Screen screen,GridView grid,int width){
        screen.parent.removeAllViews();
        screen.parent.addView(grid,new FrameLayout.LayoutParams(width,520));
        grid.setPadding(0,0,0,0);grid.setColumnWidth(1);grid.setNumColumns(1);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setAdapter(new BaseAdapter(){
            @Override public int getCount(){return 24;}
            @Override public Object getItem(int pos){return pos;}
            @Override public long getItemId(int pos){return pos;}
            @Override public boolean hasStableIds(){return true;}
            @Override public View getView(int pos,View convert,ViewGroup parent){
                TextView label=convert instanceof TextView?(TextView)convert:new TextView(screen);
                label.setText("Папка "+pos+" · Недавние");
                label.setMinimumHeight(58);
                if(parent instanceof SpaceGridLayout)((SpaceGridLayout)parent).ensureWidth(label);
                return label;
            }
        });
        layout(grid,width);
        must(fullWidth(grid,width),"Fixture has no initial full-width list");
    }
    private static void layout(GridView grid,int width){
        grid.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(520,View.MeasureSpec.EXACTLY));
        grid.layout(0,0,width,520);
    }
    private static void staleWidths(GridView grid){
        must(grid.getChildCount()>=3,"Not enough visible rows");
        // Simulate an attached/recycled row measured in the preceding grid.
        // layout() clears its normal layout-request flag, the same condition
        // from which AOSP's active-view branch can skip remeasurement.
        int narrow=Math.max(1,grid.getWidth()/3);
        for(int i=0;i<grid.getChildCount();i++)if(i!=2){
            View row=grid.getChildAt(i);
            int height=row.getHeight();
            row.measure(View.MeasureSpec.makeMeasureSpec(narrow,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
            row.layout(0,row.getTop(),narrow,row.getTop()+height);
        }
    }
    private static boolean fullWidth(GridView grid,int width){
        if(grid.getChildCount()<3)return false;
        for(int i=0;i<grid.getChildCount();i++){
            View child=grid.getChildAt(i);
            if(child.getLeft()!=0||child.getRight()!=width||child.getWidth()!=width)return false;
        }
        return true;
    }
    private static void assertGrid(GridView grid){
        must(grid.getNumColumns()==4&&grid.getChildCount()>=8,"Fixture did not arrange four columns");
        for(int i=0;i<grid.getChildCount();i++){
            View child=grid.getChildAt(i);
            must(child.getWidth()==grid.getColumnWidth()&&child.getLeft()>=0&&child.getRight()<=grid.getWidth(),
                "Recycled child exceeds its own column");
            if(i%4>0){
                View previous=grid.getChildAt(i-1);
                must(previous.getTop()==child.getTop()&&previous.getRight()<=child.getLeft(),"Overlapping columns");
            }else if(i>0)must(grid.getChildAt(i-1).getBottom()<=child.getTop(),"Overlapping rows");
        }
    }
}
