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
    static boolean motion(Activity a){return !SpaceAccess.tv(a)&&ValueAnimator.areAnimatorsEnabled();}

    static GradientDrawable surface(Activity a,int fill,int tint,int radius,float depth,int edge){
        NotesAppearance theme=NotesAppearance.get(a);
        return theme.shape(a,fill,radius,edge);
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
    // The host (EmeraldActivity) already removes the status/cutout/IME insets.
    // The route bar therefore needs only its visual margin; do not pad for system bars twice.
    private static void tabletRoutes(Activity a, LinearLayout shell, int active, Route route, NotesAppearance theme) {
        HorizontalScrollView bar = new HorizontalScrollView(a);
        bar.setTag("emerald.routes");
        bar.setHorizontalScrollBarEnabled(false);
        bar.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        bar.setFocusable(false);
        int panel = mix(theme.base, theme.dock, .58f);
        int pill = mix(panel, theme.accent, .20f);
        bar.setBackground(theme.shape(a, panel, 22, theme.controlBorder));
        bar.setClipToOutline(true);
        LinearLayout items = new LinearLayout(a);
        items.setGravity(Gravity.CENTER_VERTICAL);
        items.setPadding(dp(a,4),dp(a,3),dp(a,4),dp(a,3));
        bar.addView(items, new FrameLayout.LayoutParams(-2,-2));
        String[] icons = {"i_link","i_note","space_grid","space_devices","i_settings"};
        for (int i=0; i<TABS.length; i++) {
            final int destination=i;
            boolean selected=i==active;
            int fill=selected?pill:panel;
            int ink=readable(theme.text, fill);
            TextView tab=new TextView(a);
            tab.setTag("emerald.nav."+i);
            tab.setSingleLine(true);
            tab.setText(TABS[i]);
            tab.setTextColor(ink);
            tab.setTextSize(14);
            tab.setTypeface(Typeface.create(selected?"sans-serif-medium":"sans-serif",0));
            tab.setGravity(Gravity.CENTER);
            tab.setMinHeight(dp(a,48));
            tab.setMinWidth(dp(a,64));
            tab.setPadding(dp(a,9),dp(a,3),dp(a,9),dp(a,3));
            int id=a.getResources().getIdentifier(icons[i],"drawable",a.getPackageName());
            if(id!=0) {
                Drawable icon=a.getDrawable(id).mutate();
                icon.setTint(readable(selected?theme.text:theme.muted,fill));
                int size=dp(a,17);
                icon.setBounds(0,0,size,size);
                tab.setCompoundDrawablesRelative(icon,null,null,null);
                tab.setCompoundDrawablePadding(dp(a,5));
            }
            tab.setSelected(selected);
            tab.setFocusable(true);
            tab.setContentDescription(TABS[i]);
            StateListDrawable style=new StateListDrawable();
            style.addState(new int[]{android.R.attr.state_focused},theme.shape(a,fill,18,theme.accent));
            style.addState(new int[]{android.R.attr.state_pressed},theme.shape(a,mix(fill,ink,.12f),18,0));
            style.addState(new int[]{},theme.shape(a,selected?pill:Color.TRANSPARENT,18,selected?mix(panel,theme.accent,.48f):0));
            tab.setBackground(style);
            tab.setOnClickListener(v->route.go(destination));
            items.addView(tab,new LinearLayout.LayoutParams(-2,-2));
            if (selected) bar.post(()->{if(tab.isShown()&&items.getWidth()>bar.getWidth()){
                Rect area=new Rect(0,0,tab.getWidth(),tab.getHeight());tab.requestRectangleOnScreen(area,true);
            }});
        }
        // Wrap the group rather than stretching it across a large landscape tablet.
        // At large system font sizes, horizontal scrolling keeps every destination intact.
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);
        lp.gravity=Gravity.CENTER_HORIZONTAL;
        lp.setMargins(dp(a,12),dp(a,6),dp(a,12),dp(a,5));
        shell.addView(bar,lp);
    }

    private static int readable(int preferred,int surface) {
        double x=Color.luminance(preferred),y=Color.luminance(surface);
        if((Math.max(x,y)+.05)/(Math.min(x,y)+.05)>=4.5)return preferred;
        return (.05+y)/.05 >= 1.05/(.05+y) ? Color.BLACK : Color.WHITE;
    }

    private static final String[] TABS={"Ссылки","Заметки","Пространство","Обмен","Настройки"};

    static LinearLayout shell(Activity a,View body,int active,int[] c,Route route){
        int kind=kind(a);NotesAppearance theme=NotesAppearance.get(a);
        LinearLayout shell=new LinearLayout(a);shell.setOrientation(LinearLayout.VERTICAL);shell.setBackground(base(a,c));
        body.setBackgroundColor(Color.TRANSPARENT);
        if(body.getParent() instanceof ViewGroup)((ViewGroup)body.getParent()).removeView(body);
        if(kind==1){
            tabletRoutes(a,shell,active,route,theme);
        }else if(kind==2){
            // Preserve the TV focus targets, spacing, tags and button behavior.
            LinearLayout nav=new LinearLayout(a);nav.setOrientation(LinearLayout.HORIZONTAL);
            nav.setGravity(Gravity.CENTER);nav.setPadding(dp(a,34),dp(a,6),dp(a,34),dp(a,2));
            nav.setTag("emerald.routes");nav.setBackground(dock(a,c,0));nav.setClipToPadding(false);
            for(int i=0;i<TABS.length;i++){
                int at=i;boolean on=at==active;TextView v=new TextView(a);v.setTag("emerald.nav."+i);v.setText(TABS[i]);v.setTextColor(on?theme.segmentInk():theme.text);
                v.setTextSize(17);v.setGravity(Gravity.CENTER);v.setTypeface(Typeface.create("sans-serif-medium",0));v.setMaxLines(2);v.setEllipsize(TextUtils.TruncateAt.END);
                v.setMinHeight(dp(a,44));v.setPadding(dp(a,3),dp(a,4),dp(a,3),dp(a,4));
                v.setFocusable(true);v.setSelected(on);v.setContentDescription(TABS[i]);v.setBackground(segment(a,on,Math.max(12,theme.dockRound-5),theme==NotesAppearance.VOLT));v.setOnClickListener(clicked->route.go(at));
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.setMargins(dp(a,2),dp(a,2),dp(a,2),dp(a,2));nav.addView(v,lp);
            }
            shell.addView(nav,new LinearLayout.LayoutParams(-1,-2));
        }
        shell.addView(body,new LinearLayout.LayoutParams(-1,0,1));return shell;
    }
}
