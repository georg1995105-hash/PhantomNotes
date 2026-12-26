package pro.veor.notes;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.*;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;

/** Presentation-only shell. Route owners remain the original Activities. */
final class Emerald {
    private Emerald() {}
    interface Route {void go(int index);}
    static int dp(Activity a,float n){return Math.round(a.getResources().getDisplayMetrics().density*n);}
    static int kind(Activity a){Configuration c=a.getResources().getConfiguration();return SpaceAccess.tv(a)?2:c.smallestScreenWidthDp>=600&&c.screenWidthDp>=600?1:0;}
    static int mix(int x,int y,float w){return Color.rgb(Math.round(Color.red(x)*(1-w)+Color.red(y)*w),Math.round(Color.green(x)*(1-w)+Color.green(y)*w),Math.round(Color.blue(x)*(1-w)+Color.blue(y)*w));}
    static boolean fluid(Context c){return c.getSharedPreferences("settings",Context.MODE_PRIVATE).getBoolean("fluid_surfaces",false);}
    static boolean motion(Activity a){return !SpaceAccess.tv(a)&&ValueAnimator.areAnimatorsEnabled();}

    static GradientDrawable surface(Activity a,int fill,int tint,int radius,float depth,int edge){
        NotesAppearance theme=NotesAppearance.get(a);
        if(!fluid(a)||depth<=0)return theme.shape(a,fill,radius,edge);
        GradientDrawable surface=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{mix(fill,tint,Math.min(.13f,depth)),fill});
        surface.setCornerRadius(dp(a,radius));
        if(edge!=0)surface.setStroke(dp(a,1),edge);
        return surface;
    }
    static int topColor(Activity a){return NotesAppearance.get(a).statusColor();}
    static Drawable base(Activity a,int[] c){return NotesAppearance.get(a).backdrop(a);}
    static GradientDrawable dock(Activity a,int[] c,int radius){
        NotesAppearance theme=NotesAppearance.get(a);
        return theme.shape(a,theme.dock,radius,theme.controlBorder);
    }
    static Drawable press(Activity a,Drawable idle,int radius){
        int accent=NotesAppearance.get(a).accent;
        GradientDrawable mask=NotesAppearance.get(a).shape(a,Color.WHITE,radius,0);
        return new RippleDrawable(ColorStateList.valueOf(0x24000000|(accent&0xffffff)),idle,mask);
    }
    static Drawable segment(Activity a,boolean active,int radius,boolean separate){
        NotesAppearance theme=NotesAppearance.get(a);
        StateListDrawable states=new StateListDrawable();
        int fill=active?theme.selected:theme.dock;
        if(motion(a)){states.setEnterFadeDuration(120);states.setExitFadeDuration(90);}
        states.addState(new int[]{android.R.attr.state_focused},theme.shape(a,fill,radius,theme.accent));
        int ink=active?theme.segmentInk():theme.muted;
        int feedback=Color.luminance(ink)>.5f?Color.BLACK:Color.WHITE;
        states.addState(new int[]{android.R.attr.state_pressed},theme.shape(a,mix(fill,feedback,.12f),radius,0));
        states.addState(new int[]{},active?theme.selectedSegment(a,radius):
                separate?theme.shape(a,theme.dock,radius,theme.controlBorder):theme.shape(a,Color.TRANSPARENT,radius,0));
        return states;
    }
    static int railDp(Activity a){return a.getResources().getConfiguration().screenWidthDp>=900?132:112;}
    static LinearLayout shell(Activity a,View body,int active,int[] c,Route route){
        int kind=kind(a);boolean tv=kind==2;NotesAppearance theme=NotesAppearance.get(a);
        LinearLayout shell=new LinearLayout(a);shell.setOrientation(tv?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);shell.setBackground(base(a,c));
        body.setBackgroundColor(Color.TRANSPARENT);
        if(body.getParent() instanceof ViewGroup)((ViewGroup)body.getParent()).removeView(body);
        LinearLayout nav=new LinearLayout(a);nav.setOrientation(tv?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        nav.setGravity(tv?Gravity.CENTER:Gravity.TOP);nav.setPadding(dp(a,tv?34:5),dp(a,tv?6:16),dp(a,tv?34:5),dp(a,tv?2:8));
        nav.setTag("emerald.routes");nav.setBackground(dock(a,c,tv?0:theme.dockRound));nav.setClipToPadding(false);
        if(!tv){ TextView brand=new TextView(a);brand.setText("Заметки");brand.setTextColor(c[3]);brand.setTypeface(Typeface.DEFAULT_BOLD);brand.setGravity(Gravity.CENTER);brand.setTextSize(18);nav.addView(brand,-1,dp(a,54)); }
        String[] names={"Ссылки","Заметки","Пространство","Обмен","Настройки"};
        String[] icons={"i_link","i_note","space_grid","space_devices","i_settings"};
        for(int i=0;i<names.length;i++){
            int at=i;boolean on=at==active;TextView v=new TextView(a);v.setTag("emerald.nav."+i);v.setText(names[i]);v.setTextColor(on?theme.segmentInk():theme.text);
            v.setTextSize(tv?17:13);v.setGravity(Gravity.CENTER);v.setTypeface(Typeface.create("sans-serif-medium",0));v.setMaxLines(2);v.setEllipsize(TextUtils.TruncateAt.END);
            v.setMinHeight(dp(a,tv?44:56));v.setPadding(dp(a,3),dp(a,4),dp(a,3),dp(a,4));
            if(!tv){int id=a.getResources().getIdentifier(icons[i],"drawable",a.getPackageName());if(id!=0){Drawable glyph=a.getDrawable(id).mutate();glyph.setTint(on?theme.segmentInk():theme.muted);int n=dp(a,21);glyph.setBounds(0,0,n,n);v.setCompoundDrawables(null,glyph,null,null);v.setCompoundDrawablePadding(dp(a,3));}}
            v.setFocusable(true);v.setSelected(on);v.setContentDescription(names[i]);v.setBackground(segment(a,on,Math.max(12,theme.dockRound-5),theme==NotesAppearance.VOLT));v.setOnClickListener(clicked->route.go(at));
            LinearLayout.LayoutParams lp=tv?new LinearLayout.LayoutParams(0,-2,1):new LinearLayout.LayoutParams(-1,-2);lp.setMargins(dp(a,2),dp(a,2),dp(a,2),dp(a,tv?2:5));nav.addView(v,lp);
        }
        shell.addView(nav,tv?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(dp(a,railDp(a)),-1));
        shell.addView(body,tv?new LinearLayout.LayoutParams(-1,0,1):new LinearLayout.LayoutParams(0,-1,1));return shell;
    }
}
