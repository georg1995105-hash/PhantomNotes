package pro.veor.notes;

import android.content.Context;
import android.view.View;
import android.widget.GridView;

/** A recycled row must follow the current outer column, not its previous screen. */
class SpaceGridLayout extends GridView {
    SpaceGridLayout(Context context){super(context);}

    final void ensureWidth(View child){
        int width=getColumnWidth();
        // GridView.setupChild can reuse a detached/active child without
        // measuring it when selection and content have not changed.
        if(width>0&&child.getMeasuredWidth()!=width)child.forceLayout();
    }

    @Override protected void layoutChildren(){
        for(int i=0;i<getChildCount();i++)ensureWidth(getChildAt(i));
        super.layoutChildren();
    }
}
