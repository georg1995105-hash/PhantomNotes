package pro.veor.notes;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Future;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/** A single foreground viewer owns the current item, its gestures and playback session. */
final class SpaceViewer extends Dialog implements Application.ActivityLifecycleCallbacks {
    private static final ExecutorService READERS=Executors.newFixedThreadPool(2);
    private final Activity host;
    private final List<SpaceFile> files;
    private final int[] colors;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final FrameLayout root,stage;
    private final LinearLayout header,footer,nav;
    private final TextView title,counter,prev,next,notice;
    private final ImageButton info,share;
    private TextView externalAction;
    private TextView play,elapsed;
    private SeekBar seek;
    private SpaceMediaViewer player;
    private SpacePageViewer page;
    private Future<?> task;
    private int index,serial,pageIndex,pageCount;
    private boolean video,dragging,paused,ready;
    private final Runnable hideNotice=()->hideMessage();
    private final Runnable hideBars=()->bars(false);

    static void open(Activity a,List<SpaceFile> visible,int index,int[] colors){
        if(index<0||index>=visible.size()||a.isFinishing()||a.isDestroyed())return;
        SpaceFile selected=visible.get(index);
        List<SpaceFile> items=viewerItems(visible,selected);
        index=items.indexOf(selected);
        SpaceViewer viewer=new SpaceViewer(a,items,colors);
        viewer.show();
        viewer.getWindow().setLayout(-1,-1);
        viewer.showItem(index,0);
    }

    // Keep the search, device and sort order even when entering from a mixed list.
    static List<SpaceFile> viewerItems(List<SpaceFile> visible,SpaceFile selected){
        if(SpaceUiCatalog.kind(selected)!=SpaceUiCatalog.PHOTO)return new ArrayList<>(visible);
        List<SpaceFile> photos=new ArrayList<>();
        for(SpaceFile f:visible)
            if(f==selected||((f.local||f.online)&&SpaceUiCatalog.kind(f)==SpaceUiCatalog.PHOTO))photos.add(f);
        return photos;
    }

    private SpaceViewer(Activity a,List<SpaceFile> visible,int[] c){
        super(a,android.R.style.Theme_Material_NoActionBar);
        host=a; colors=c; files=visible;
        setOwnerActivity(a);
        Window w=getWindow();
        w.setBackgroundDrawableResource(android.R.color.black);
        w.setStatusBarColor(Color.BLACK);
        w.setNavigationBarColor(Color.BLACK);
        if(a.getSharedPreferences("settings",Context.MODE_PRIVATE).getBoolean("app_lock",false)
                ||(a.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0)
            w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        root=new FrameLayout(a);
        LinearLayout column=new LinearLayout(a);
        column.setOrientation(LinearLayout.VERTICAL);
        root.addView(column,new FrameLayout.LayoutParams(-1,-1));
        stage=new FrameLayout(a);
        stage.setFocusable(true);
        stage.setFocusableInTouchMode(true);

        header=bar(false);
        title=label("",16,c[3]);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(dp(16),0,dp(8),0);
        header.addView(title,new LinearLayout.LayoutParams(0,dp(48),1));
        header.addView(button("×","Закрыть просмотр",this::dismiss),dp(48),dp(48));
        column.addView(header,-1,-2);
        column.addView(stage,new LinearLayout.LayoutParams(-1,0,1));

        footer=bar(true);
        nav=bar(false);
        prev=button("‹","Предыдущая страница",()->move(-1));
        next=button("›","Следующая страница",()->move(1));
        nav.addView(prev,dp(48),dp(48));
        counter=label("",14,c[4]);
        counter.setMaxLines(1);
        counter.setEllipsize(TextUtils.TruncateAt.END);
        counter.setAutoSizeTextTypeUniformWithConfiguration(10,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        nav.addView(counter,new LinearLayout.LayoutParams(0,dp(48),1));
        nav.addView(next,dp(48),dp(48));
        info=navAction("i_info","Сведения",()->((SpaceActivity)host).fileInfo(files.get(index)));
        share=navAction("i_share","Поделиться",()->SpaceFiles.share(host,Collections.singletonList(files.get(index))));
        footer.addView(nav);
        column.addView(footer,-1,-2);
        notice=label("",16,c[3]);
        notice.setPadding(dp(16),dp(10),dp(16),dp(10));
        notice.setBackground(round(c[1]));
        notice.setVisibility(View.GONE);
        root.addView(notice,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        setContentView(root);
        a.registerActivityLifecycleCallbacks(this);
    }

    private int dp(int n){return Math.round(n*host.getResources().getDisplayMetrics().density);}
    private LinearLayout bar(boolean vertical){
        LinearLayout row=new LinearLayout(host);
        row.setOrientation(vertical?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setBackgroundColor(colors[0]);
        return row;
    }
    private TextView label(String s,int size,int color){
        TextView t=new TextView(host);
        t.setText(s); t.setTextColor(color); t.setTextSize(size); t.setGravity(Gravity.CENTER);
        return t;
    }
    private GradientDrawable round(int color){
        GradientDrawable bg=new GradientDrawable();
        bg.setCornerRadius(dp(18)); bg.setColor(color);
        return bg;
    }
    private TextView button(String s,String description,Runnable click){
        TextView b=label(s,26,colors[2]);
        b.setMinWidth(dp(48)); b.setMinHeight(dp(48)); b.setFocusable(true);
        b.setContentDescription(description); b.setTooltipText(description);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(colors[6]),null,round(Color.WHITE)));
        b.setOnFocusChangeListener((v,focus)->{
            b.setTextColor(focus?colors[0]:colors[2]);
            b.setBackground(focus?round(colors[2]):new RippleDrawable(ColorStateList.valueOf(colors[6]),null,round(Color.WHITE)));
        });
        b.setOnClickListener(v->click.run());
        return b;
    }
    private ImageButton navAction(String icon,String label,Runnable click){
        ImageButton b=new ImageButton(host);
        b.setImageResource(host.getResources().getIdentifier(icon,"drawable",host.getPackageName()));
        b.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        b.setPadding(dp(12),dp(12),dp(12),dp(12));
        b.setContentDescription(label);b.setTooltipText(label);b.setFocusable(true);
        b.setImageTintList(ColorStateList.valueOf(colors[2]));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(colors[6]),null,round(Color.WHITE)));
        b.setOnFocusChangeListener((v,focus)->{
            b.setImageTintList(ColorStateList.valueOf(focus?colors[0]:colors[2]));
            b.setBackground(focus?round(colors[2]):new RippleDrawable(ColorStateList.valueOf(colors[6]),null,round(Color.WHITE)));
        });
        b.setOnClickListener(v->click.run());
        nav.addView(b,dp(48),dp(48));
        return b;
    }
    private void external(){SpaceFiles.external(host,files.get(index));}

    private void clearItem(){
        ++serial;
        externalAction=null;
        main.removeCallbacksAndMessages(null);
        hideMessage();
        if(task!=null){task.cancel(true); task=null;}
        if(player!=null){player.close(); player=null;}
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        stage.setOnTouchListener(null);
        stage.removeAllViews();
        page=null;
        if(footer.getChildCount()>1)footer.removeViewAt(0);
        play=elapsed=null; seek=null;
        dragging=ready=video=false;
    }

    private void showItem(int pos,int number){
        clearItem();
        if(index!=pos)pageCount=0;
        index=pos; pageIndex=number;
        SpaceFile f=files.get(index);
        title.setText(SpaceFiles.displayName(f.name));
        bars(true); updateCounter();
        stage.requestFocus();
        boolean available=f.local||f.online;
        share.setVisibility(available?View.VISIBLE:View.INVISIBLE);
        if(!available){fallback("Устройство не в сети",false);return;}
        int kind=SpaceUiCatalog.kind(f);
        String name=f.name.toLowerCase(Locale.ROOT);
        String mime=SpaceFiles.mime(f).toLowerCase(Locale.ROOT);
        boolean pdf=kind==SpaceUiCatalog.PDF;
        boolean text=kind==SpaceUiCatalog.MARKDOWN||kind==SpaceUiCatalog.HTML||
                mime.startsWith("text/")||name.endsWith(".txt")||name.endsWith(".csv")
                ||name.endsWith(".json")||name.endsWith(".log");
        video=kind==SpaceUiCatalog.VIDEO;
        if(video||kind==SpaceUiCatalog.AUDIO){
            startPlayback(f);
        }else if(kind==SpaceUiCatalog.PHOTO||pdf||text){
            message("Открываем…",false);
            int token=serial;
            Context context=host.getApplicationContext();
            task=READERS.submit(()->{
                try{
                    SpacePageViewer.Result result=SpacePageViewer.read(context,f,pdf,kind!=SpaceUiCatalog.PHOTO&&text,number);
                    if(!Thread.currentThread().isInterrupted())main.post(()->{
                        if(serial!=token)return;
                        hideMessage();
                        pageCount=result.pages;
                        updateCounter();
                        if(result.text!=null){showText(result.text);return;}
                        page=new SpacePageViewer(host,result.image,this::move,this::toggleBars);
                        stage.addView(page,new FrameLayout.LayoutParams(-1,-1));
                    });
                }catch(Exception|OutOfMemoryError failure){
                    main.post(()->{if(serial==token)fallback("Не удалось прочитать файл",true);});
                }
            });
        }else fallback("Для этого формата нужен внешний просмотрщик",true);
    }

    private void showText(String content){
        ScrollView scroll=new ScrollView(host);
        scroll.setBackgroundColor(colors[0]);
        TextView body=label(content,16,colors[3]);
        body.setGravity(Gravity.START);
        body.setTextIsSelectable(true);
        body.setPadding(dp(18),dp(14),dp(18),dp(14));
        body.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        scroll.addView(body);
        stage.addView(scroll,new FrameLayout.LayoutParams(-1,-1));
        scroll.requestFocus();
    }

    private void fallback(String reason,boolean available){
        clearItem();
        bars(true);
        LinearLayout actions=bar(true);
        actions.setPadding(dp(18),dp(8),dp(18),dp(8));
        actions.setBackground(round(colors[1]));
        TextView info=label(reason,16,colors[3]);
        info.setPadding(0,dp(12),0,dp(12));
        actions.addView(info);
        if(available){
            externalAction=button("Открыть в другом приложении","Открыть в другом приложении",this::external);
            externalAction.setTextSize(15);
            actions.addView(externalAction);
        }
        ScrollView scroll=new ScrollView(host);
        scroll.addView(actions);
        FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER);
        p.setMargins(dp(12),dp(8),dp(12),dp(8));
        stage.addView(scroll,p);
        focusContent();
        GestureDetector navigation=new GestureDetector(host,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){return true;}
            @Override public boolean onSingleTapUp(MotionEvent e){
                if(e.getX()<stage.getWidth()*.24f)move(-1);
                else if(e.getX()>stage.getWidth()*.76f)move(1);
                return true;
            }
            @Override public boolean onFling(MotionEvent a,MotionEvent b,float vx,float vy){
                if(a==null)return false;
                int delta=SpaceViewerMath.swipe(b.getX()-a.getX(),b.getY()-a.getY(),stage.getWidth());
                if(delta!=0)move(delta);
                return delta!=0;
            }
        });
        stage.setOnTouchListener((v,e)->navigation.onTouchEvent(e));
    }

    private void move(int delta){
        if(pageCount>0&&pageIndex+delta>=0&&pageIndex+delta<pageCount)showItem(index,pageIndex+delta);
        else if(index+delta>=0&&index+delta<files.size())showItem(index+delta,0);
    }
    private void updateCounter(){
        boolean pages=pageCount>1;
        String file=(index+1)+" / "+files.size();
        String count=pages?"Стр. "+(pageIndex+1)+" / "+pageCount:file;
        counter.setText(count);
        String details=(pages?count+", ":"")+"Файл "+file;
        counter.setContentDescription(details);
        counter.setTooltipText(details);
        prev.setVisibility(!pages?View.GONE:pageIndex>0?View.VISIBLE:View.INVISIBLE);
        next.setVisibility(!pages?View.GONE:pageIndex+1<pageCount?View.VISIBLE:View.INVISIBLE);
    }
    private void hideMessage(){notice.setVisibility(View.GONE);}
    private void message(String text,boolean temporary){
        main.removeCallbacks(hideNotice);
        notice.setText(text); notice.setVisibility(View.VISIBLE);
        if(temporary)main.postDelayed(hideNotice,850);
    }
    private void toggleBars(){bars(header.getVisibility()!=View.VISIBLE);}
    private void bars(boolean show){
        main.removeCallbacks(hideBars);
        header.setVisibility(show?View.VISIBLE:View.GONE);
        footer.setVisibility(show?View.VISIBLE:View.GONE);
        WindowInsetsController c=getWindow().getInsetsController();
        if(c!=null){
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            if(show)c.show(WindowInsets.Type.systemBars());else c.hide(WindowInsets.Type.systemBars());
        }
        if(!show)stage.requestFocus();
        else if(video&&ready&&player!=null&&player.playing&&!dragging&&stage.isInTouchMode())
            main.postDelayed(hideBars,3600);
    }

    private void startPlayback(SpaceFile f){
        message("Загрузка…",false);
        LinearLayout row=bar(false);
        play=button("▶","Воспроизвести",()->{if(player!=null)player.toggle();});
        play.setTextSize(18);
        play.setEnabled(false);
        row.addView(play);
        seek=new SeekBar(host);
        seek.setEnabled(false);
        seek.setProgressTintList(ColorStateList.valueOf(colors[2]));
        seek.setThumbTintList(ColorStateList.valueOf(colors[2]));
        seek.setContentDescription("Позиция воспроизведения");
        row.addView(seek,new LinearLayout.LayoutParams(0,dp(48),1));
        elapsed=label("0:00",12,colors[3]);
        elapsed.setMaxWidth(dp(144));
        elapsed.setMaxLines(1);
        elapsed.setAutoSizeTextTypeUniformWithConfiguration(10,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        elapsed.setEllipsize(TextUtils.TruncateAt.END);
        elapsed.setPadding(0,0,dp(10),0);
        row.addView(elapsed);
        footer.addView(row,0);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar s){dragging=true;main.removeCallbacks(hideBars);}
            public void onStopTrackingTouch(SeekBar s){
                dragging=false;
                if(player!=null)player.seek(s.getProgress());
                bars(true);
            }
            public void onProgressChanged(SeekBar s,int progress,boolean user){
                if(!user)return;
                elapsed.setText(time(progress)+" / "+time(s.getMax()));
                if(!dragging&&player!=null)player.seek(progress);
            }
        });
        if(!video){
            TextView audio=label("♫",72,colors[2]);
            stage.addView(audio,new FrameLayout.LayoutParams(-1,-1));
        }
        player=new SpaceMediaViewer(host,stage,f,video,this);
    }

    private static String time(int ms){
        int sec=Math.max(0,ms/1000);
        return sec>=3600?String.format(Locale.ROOT,"%d:%02d:%02d",sec/3600,sec/60%60,sec%60)
                :String.format(Locale.ROOT,"%d:%02d",sec/60,sec%60);
    }

    void progress(SpaceMediaViewer src,int position,int duration,boolean playing){
        if(src!=player)return;
        if(!ready||playing!=src.playing){
            if(!ready){ready=true;hideMessage();}
            src.playing=playing;
            play.setEnabled(true);
            play.setText(playing?"Ⅱ":"▶");
            play.setContentDescription(playing?"Пауза":"Воспроизвести");
            if(playing)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            bars(true);
            if(paused&&playing)src.pause();
        }
        if(!dragging){
            seek.setEnabled(duration>0);
            seek.setMax(Math.max(0,duration));
            seek.setProgress(position);
            elapsed.setText(time(position)+(duration>0?" / "+time(duration):""));
        }
    }

    void failed(SpaceMediaViewer src){
        if(src==player)fallback("Не удалось воспроизвести файл. Проверьте соединение и формат.",true);
    }
    void hint(SpaceMediaViewer src,String text,boolean hold){
        if(src!=player)return;
        if(text==null)hideMessage();else message(text,!hold);
    }
    void tap(){if(video)toggleBars();else if(player!=null)player.toggle();}
    void swipe(int delta){move(delta);}

    private void focusContent(){
        if(externalAction!=null&&!stage.isInTouchMode())externalAction.requestFocus();
        else stage.requestFocus();
    }

    // Give the focused canvas priority over the window's default directional focus search.
    @Override public boolean dispatchKeyEvent(KeyEvent e){
        int code=e.getKeyCode();
        if(e.getAction()==KeyEvent.ACTION_DOWN){
            if(code==KeyEvent.KEYCODE_DPAD_DOWN){
                if(header.hasFocus()){focusContent();return true;}
                if((footer.hasFocus()&&!nav.hasFocus())||(externalAction!=null&&externalAction.hasFocus())){info.requestFocus();return true;}
            }
            if(code==KeyEvent.KEYCODE_DPAD_UP&&footer.hasFocus()){
                if(nav.hasFocus()&&play!=null&&play.isEnabled())play.requestFocus();
                else focusContent();
                return true;
            }
        }
        if(e.getAction()==KeyEvent.ACTION_DOWN&&stage.isFocused()&&
                ((code>=KeyEvent.KEYCODE_DPAD_UP&&code<=KeyEvent.KEYCODE_DPAD_CENTER)
                        ||code==KeyEvent.KEYCODE_ENTER))return onKeyDown(code,e);
        return super.dispatchKeyEvent(e);
    }
    @Override public boolean onKeyDown(int code,KeyEvent e){
        boolean first=e.getRepeatCount()==0;
        if(code==KeyEvent.KEYCODE_MEDIA_NEXT||code==KeyEvent.KEYCODE_MEDIA_PREVIOUS
                ||code==KeyEvent.KEYCODE_PAGE_UP||code==KeyEvent.KEYCODE_PAGE_DOWN){
            if(first)move(code==KeyEvent.KEYCODE_MEDIA_NEXT||code==KeyEvent.KEYCODE_PAGE_DOWN?1:-1);
            return true;
        }
        if(player!=null){
            switch(code){
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:case KeyEvent.KEYCODE_SPACE:if(first)player.toggle();return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY:if(first&&!player.playing)player.toggle();return true;
                case KeyEvent.KEYCODE_MEDIA_PAUSE:player.pause();return true;
                case KeyEvent.KEYCODE_MEDIA_REWIND:case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    player.skip(code==KeyEvent.KEYCODE_MEDIA_REWIND?-1:1);return true;
            }
        }
        if(stage.isFocused()||getCurrentFocus()==null){
            switch(code){
                case KeyEvent.KEYCODE_DPAD_LEFT:case KeyEvent.KEYCODE_DPAD_RIGHT:
                    int sign=code==KeyEvent.KEYCODE_DPAD_LEFT?-1:1;
                    if(player!=null)player.skip(sign);
                    else if(page!=null&&page.zoomed())page.pan(-sign*dp(48),0);
                    else if(first)move(sign);
                    return true;
                case KeyEvent.KEYCODE_ENTER:case KeyEvent.KEYCODE_DPAD_CENTER:
                    if(first){
                        if(player!=null)player.toggle();
                        else if(page!=null)page.zoomCenter();
                        else bars(true);
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:case KeyEvent.KEYCODE_DPAD_UP:
                    boolean up=code==KeyEvent.KEYCODE_DPAD_UP;
                    if(page!=null&&page.zoomed()){page.pan(0,up?dp(48):-dp(48));return true;}
                    bars(true);
                    if(up)header.requestFocus();
                    else if(play!=null&&play.isEnabled())play.requestFocus();
                    else info.requestFocus();
                    return true;
            }
        }
        return super.onKeyDown(code,e);
    }
    @Override protected void onStop(){
        host.unregisterActivityLifecycleCallbacks(this);
        clearItem();
        super.onStop();
    }
    @Override public void onActivityPaused(Activity a){paused=true;if(player!=null)player.pause();}
    @Override public void onActivityResumed(Activity a){paused=false;}
    @Override public void onActivityStopped(Activity a){dismiss();}
    @Override public void onActivityDestroyed(Activity a){dismiss();}
    @Override public void onActivityStarted(Activity a){}
    @Override public void onActivityCreated(Activity a,Bundle b){}
    @Override public void onActivitySaveInstanceState(Activity a,Bundle b){}
}
