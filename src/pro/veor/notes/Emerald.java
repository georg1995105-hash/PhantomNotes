package pro.veor.notes;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Color;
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
    static GradientDrawable surface(Activity a,int fill,int tint,int radius,float depth,int edge){
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{mix(fill,tint,depth),fill});
        g.setCornerRadius(dp(a,radius));if(edge!=0)g.setStroke(dp(a,1),edge);return g;
    }
    static GradientDrawable base(Activity a,int[] c){return surface(a,c[0],c[2],0,.052f,0);}
    static int railDp(Activity a){return a.getResources().getConfiguration().screenWidthDp>=900?132:112;}
    static Drawable state(Activity a,int[] c,boolean active){
        StateListDrawable d=new StateListDrawable();
        GradientDrawable on=surface(a,c[6],c[2],14,.17f,0);on.setStroke(dp(a,3),c[2]);
        d.addState(new int[]{android.R.attr.state_focused},on);
        d.addState(new int[]{android.R.attr.state_pressed},surface(a,c[6],c[2],14,.15f,0));
        d.addState(new int[]{},surface(a,active?c[6]:c[1],c[2],14,active?.075f:.018f,0));return d;
    }
    static LinearLayout shell(Activity a,View body,int active,int[] c,Route route){
        int kind=kind(a);boolean tv=kind==2;
        LinearLayout shell=new LinearLayout(a);shell.setOrientation(tv?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);shell.setBackground(base(a,c));
        if(body.getParent() instanceof ViewGroup)((ViewGroup)body.getParent()).removeView(body);
        LinearLayout nav=new LinearLayout(a);nav.setOrientation(tv?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        nav.setGravity(tv?Gravity.CENTER:Gravity.TOP);nav.setPadding(dp(a,tv?34:5),dp(a,tv?6:16),dp(a,tv?34:5),dp(a,tv?2:8));
        nav.setTag("emerald.routes");nav.setBackground(surface(a,c[0],c[1],0,.45f,0));nav.setClipToPadding(false);
        if(!tv){ TextView brand=new TextView(a);brand.setText("Заметки");brand.setTextColor(c[3]);brand.setTypeface(Typeface.DEFAULT_BOLD);brand.setGravity(Gravity.CENTER);brand.setTextSize(18);nav.addView(brand,-1,dp(a,54)); }
        String[] names={"Ссылки","Заметки","Пространство","Обмен","Настройки"};
        String[] icons={"i_link","i_note","space_grid","space_devices","i_settings"};
        for(int i=0;i<names.length;i++){
            int at=i;boolean on=at==active;TextView v=new TextView(a);v.setTag("emerald.nav."+i);v.setText(names[i]);v.setTextColor(on?c[2]:c[3]);
            v.setTextSize(tv?17:13);v.setGravity(Gravity.CENTER);v.setTypeface(Typeface.create("sans-serif-medium",0));v.setMaxLines(2);v.setEllipsize(TextUtils.TruncateAt.END);
            v.setMinHeight(dp(a,tv?44:56));v.setPadding(dp(a,3),dp(a,4),dp(a,3),dp(a,4));
            if(!tv){int id=a.getResources().getIdentifier(icons[i],"drawable",a.getPackageName());if(id!=0){Drawable glyph=a.getDrawable(id).mutate();glyph.setTint(on?c[2]:c[4]);int n=dp(a,21);glyph.setBounds(0,0,n,n);v.setCompoundDrawables(null,glyph,null,null);v.setCompoundDrawablePadding(dp(a,3));}}
            v.setFocusable(true);v.setSelected(on);v.setContentDescription(names[i]);v.setBackground(state(a,c,on));v.setOnClickListener(clicked->route.go(at));
            LinearLayout.LayoutParams lp=tv?new LinearLayout.LayoutParams(0,-2,1):new LinearLayout.LayoutParams(-1,-2);lp.setMargins(dp(a,2),dp(a,2),dp(a,2),dp(a,tv?2:5));nav.addView(v,lp);
        }
        shell.addView(nav,tv?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(dp(a,railDp(a)),-1));
        shell.addView(body,tv?new LinearLayout.LayoutParams(-1,0,1):new LinearLayout.LayoutParams(0,-1,1));return shell;
    }
}
