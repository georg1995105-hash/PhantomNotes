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
    // Actual design tokens based on the maintained Nexus palettes used by
    // Передача, plus the Notes jade. One window owns the continuous backdrop.
    private static final int[][] MATERIALS={
        {0xff25262B,0xff35363D,0xff2E3036}, {0xff243749,0xff324455,0xff2D3E4F},
        {0xff143A36,0xff254744,0xff21413E}, {0xff16383E,0xff24484E,0xff203E45}
    };
    static boolean fluid(Context c){return c.getSharedPreferences("settings",Context.MODE_PRIVATE).getBoolean("fluid_surfaces",false);}
    static boolean motion(Activity a){return fluid(a)&&!SpaceAccess.tv(a)&&ValueAnimator.areAnimatorsEnabled();}
    private static int[] material(Activity a){return MATERIALS[MainActivity.spaceIndex(a)];}
    // Small native raster tile, fixed once per process; adds 0..3 RGB levels
    // of deterministic noise so 8-bit dark gradients do not form broad bands.
    // No bitmap of the screen, realtime blur, shaders that animate, or GPU layer.
    private static Bitmap noise;
    private static Bitmap noise(){
        if(noise==null){
            int[] p=new int[32*32];int seed=0x63D5A76B;
            for(int i=0;i<p.length;i++){
                seed=seed*1664525+1013904223;int n=(seed>>>28)&7;
                p[i]=n<4?Color.argb(n,255,255,255):Color.argb(n-4,0,0,0);
            }
            noise=Bitmap.createBitmap(p,32,32,Bitmap.Config.ARGB_8888);
        }
        return noise;
    }
    private static final class MatteSurface extends GradientDrawable{
        final float corner;final Paint grain=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.DITHER_FLAG);final RectF rect=new RectF();
        MatteSurface(int[] stops,int radius){
            super(Orientation.TOP_BOTTOM,stops);corner=radius;setCornerRadius(radius);setDither(true);
            grain.setShader(new BitmapShader(noise(),Shader.TileMode.REPEAT,Shader.TileMode.REPEAT));
        }
        @Override public void draw(Canvas c){super.draw(c);rect.set(getBounds());grain.setAlpha(getAlpha());c.drawRoundRect(rect,corner,corner,grain);}
    }
    private static GradientDrawable layers(Activity a,int top,int bottom,int radius,int edge){
        GradientDrawable g=new MatteSurface(new int[]{top,mix(top,bottom,.60f),bottom},dp(a,radius));
        if(edge!=0)g.setStroke(dp(a,1),edge);return g;
    }
    private static int readableTop(int top,int foreground,int background){
        // Keep 4.7:1 before tiny dither and raster rounding, rather than relying
        // on contrast of the flat end-color. Particularly important for Nexus.
        while((Color.luminance(foreground)+.05)/(Color.luminance(top)+.05)<4.7&&top!=background){
            int darker=mix(top,background,.12f);if(darker==top)break;top=darker;
        }
        return top;
    }
    static GradientDrawable surface(Activity a,int fill,int tint,int radius,float depth,int edge){
        int[] c=MainActivity.spacePalette(a),m=material(a);
        int start=fill==c[1]?m[1]:fill==c[0]?m[0]:mix(fill,tint,Math.min(.10f,depth));
        int top=mix(start,tint,Math.min(.10f,depth*.34f));
        return layers(a,fill==c[6]?readableTop(top,c[2],c[0]):top,fill,radius,edge);
    }
    static int topColor(Activity a){return material(a)[0];}
    static GradientDrawable base(Activity a,int[] c){return layers(a,material(a)[0],c[0],0,0);}
    static GradientDrawable action(Activity a,int accent,int bg,int radius){
        return layers(a,mix(accent,Color.WHITE,.23f),mix(accent,bg,.13f),radius,0);
    }
    static GradientDrawable dock(Activity a,int[] c,int radius){
        int top=fluid(a)?mix(material(a)[2],c[2],.14f):material(a)[2];
        return layers(a,readableTop(top,c[4],c[0]),c[1],radius,fluid(a)?mix(c[5],c[2],.26f):c[5]);
    }
    static Drawable segment(Activity a,int[] c,boolean active){
        StateListDrawable d=new StateListDrawable();
        int fill=active?c[6]:c[1],radius=21;
        if(motion(a)){d.setEnterFadeDuration(120);d.setExitFadeDuration(90);}
        GradientDrawable focus=layers(a,readableTop(mix(fill,c[2],.16f),active?c[2]:c[4],c[0]),fill,radius,0);focus.setStroke(dp(a,3),c[2]);
        d.addState(new int[]{android.R.attr.state_focused},focus);
        d.addState(new int[]{android.R.attr.state_pressed},layers(a,readableTop(mix(fill,c[2],.16f),active?c[2]:c[4],c[0]),fill,radius,0));
        GradientDrawable idle;
        if(active)idle=layers(a,readableTop(mix(mix(fill,c[0],.22f),c[2],fluid(a)?.22f:.09f),c[2],c[0]),fill,radius,fluid(a)?mix(c[5],c[2],.22f):0);
        else{idle=new GradientDrawable();idle.setColor(Color.TRANSPARENT);idle.setCornerRadius(dp(a,radius));}
        d.addState(new int[0],idle);return d;
    }
    static int railDp(Activity a){return a.getResources().getConfiguration().screenWidthDp>=900?132:112;}
    static Drawable state(Activity a,int[] c,boolean active){
        StateListDrawable d=new StateListDrawable();
        if(motion(a)){d.setEnterFadeDuration(120);d.setExitFadeDuration(90);}
        GradientDrawable on=surface(a,c[6],c[2],14,.17f,0);on.setStroke(dp(a,3),c[2]);
        d.addState(new int[]{android.R.attr.state_focused},on);
        d.addState(new int[]{android.R.attr.state_pressed},surface(a,c[6],c[2],14,.15f,0));
        d.addState(new int[]{},surface(a,active?c[6]:c[1],c[2],14,active?.075f:.018f,0));return d;
    }
    static LinearLayout shell(Activity a,View body,int active,int[] c,Route route){
        int kind=kind(a);boolean tv=kind==2;
        LinearLayout shell=new LinearLayout(a);shell.setOrientation(tv?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);shell.setBackground(base(a,c));
        body.setBackgroundColor(Color.TRANSPARENT);
        if(body.getParent() instanceof ViewGroup)((ViewGroup)body.getParent()).removeView(body);
        LinearLayout nav=new LinearLayout(a);nav.setOrientation(tv?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        nav.setGravity(tv?Gravity.CENTER:Gravity.TOP);nav.setPadding(dp(a,tv?34:5),dp(a,tv?6:16),dp(a,tv?34:5),dp(a,tv?2:8));
        nav.setTag("emerald.routes");nav.setBackground(dock(a,c,tv?0:18));nav.setClipToPadding(false);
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
