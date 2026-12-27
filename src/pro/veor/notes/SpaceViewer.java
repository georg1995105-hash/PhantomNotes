package pro.veor.notes;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.text.TextUtils;
import android.view.*;
import android.view.accessibility.AccessibilityManager;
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
    private static final long SLOW_HTML_MS=20_000;
    private static final ExecutorService READERS=Executors.newFixedThreadPool(2);
    private static final ExecutorService PREFETCH=Executors.newFixedThreadPool(2);
    private final Future<?>[] nearby=new Future<?>[2];
    private Future<?> currentPreview;
    private SpaceHtmlViewer html;
    private final ImageView adjacent;
    private ImageView placeholder;
    private long startedNanos;
    private int neighbor=-1;
    private final Activity host;
    private final List<SpaceFile> files;
    private final int[] colors;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final FrameLayout root,stage,stageSlot;
    private final LinearLayout header,footer,nav;
    private final TextView title,counter,prev,next,notice,hideHtmlPanel,accessibleHtmlPanel;
    private final int normalSoftInput;
    private final AccessibilityManager accessibility;
    private boolean htmlFullscreen;
    private int previewBackground=Color.BLACK;
    private final ImageButton remove,info,share,download;
    private TextView externalAction;
    private TextView play,elapsed;
    private SeekBar seek;
    private SpaceMediaViewer player;
    private HandlerThread playback;
    private SpacePageViewer page;
    private Future<?> task;
    private int index,serial,pageIndex,pageCount;
    private boolean video,dragging,paused,ready,immersive,shownBin,touching,watchSwipe;
    private boolean watchHorizontal,dragClaimed;
    private int touchSerial;
    private float downX,downY;
    private final Rect hit=new Rect();
    private final Runnable hideNotice=()->hideMessage();
    private boolean loadingShown;
    private boolean loadingQueued;
    private final Runnable loading=()->{loadingQueued=false;message("Загрузка…",false);loadingShown=true;};
    private final Runnable hideBars=this::hideIfIdle;
    private final Runnable accessChanged=this::checkCurrentAccess;
    private void checkCurrentAccess(){
        if(!isShowing()||index<0||index>=files.size())return;
        SpaceHub hub=SpaceHub.get(host);
        SpaceFile f=files.get(index);
        if(!hub.current(f)){dismiss();return;}
        boolean live=hub.available(f);
        share.setVisibility(live?View.VISIBLE:View.INVISIBLE);
        download.setVisibility(SpaceFiles.canDownload(hub,f)?View.VISIBLE:View.GONE);
        remove.setVisibility(live&&f.cloud==null&&hub.online(f.device)?View.VISIBLE:View.INVISIBLE);
        if(!live&&(player!=null||page!=null||html!=null||task!=null))fallback(f.cloud==null?"Источник не в сети":"Для облака нужен интернет",false);
    }

    static void open(Activity a,List<SpaceFile> visible,int index,int[] colors){
        if(index<0||index>=visible.size()||a.isFinishing()||a.isDestroyed())return;
        SpaceFile selected=visible.get(index);
        List<SpaceFile> items=viewerItems(visible,selected);
        index=items.indexOf(selected);
        SpaceViewer viewer=new SpaceViewer(a,items,colors);
        // No flash of the document toolbar before the first HTML frame.
        if(SpaceUiCatalog.kind(selected)==SpaceUiCatalog.HTML){
            viewer.previewBackground(true);
            viewer.header.setVisibility(View.GONE);
            viewer.footer.setVisibility(View.GONE);
        }
        viewer.show();
        viewer.getWindow().setLayout(-1,-1);
        viewer.showItem(index,0);
    }

    // Keep the search, device and sort order even when entering from a mixed list.
    static List<SpaceFile> viewerItems(List<SpaceFile> visible,SpaceFile selected){
        int kind=SpaceUiCatalog.kind(selected);
        if(kind!=SpaceUiCatalog.PHOTO&&kind!=SpaceUiCatalog.VIDEO)return new ArrayList<>(visible);
        List<SpaceFile> items=new ArrayList<>();
        // Preserve the on-screen order, including offline items. Availability is rechecked
        // for the active page, not by walking tens of thousands of transport routes on UI.
        for(SpaceFile f:visible)if(f==selected||SpaceUiCatalog.kind(f)==kind)items.add(f);
        return items;
    }

    private final boolean tv;
    private boolean remoteHeld;
    private long lastPhotoOk=-1;
    private final Runnable singlePhotoOk=this::singlePhotoOk;
    private boolean tvPhoto(){return tv&&immersive&&!video&&page!=null;}
    private void cancelPhotoOk(){
        main.removeCallbacks(singlePhotoOk);lastPhotoOk=-1;
    }
    private void singlePhotoOk(){
        lastPhotoOk=-1;
        if(isShowing()&&tvPhoto()&&stage.isFocused())toggleBars();
    }
    private void photoOk(KeyEvent event){
        long at=event.getEventTime();
        long interval=android.view.ViewConfiguration.getDoubleTapTimeout();
        if(lastPhotoOk>=0&&at>=lastPhotoOk&&at-lastPhotoOk<=interval){
            cancelPhotoOk();
            page.zoomCenter();
            scheduleHide();
        }else{
            cancelPhotoOk();
            lastPhotoOk=at;
            main.postDelayed(singlePhotoOk,interval);
        }
    }

    private boolean boundedTvPhoto(SpaceFile f){
        if(!tv||Build.VERSION.SDK_INT>28)return false;
        if(!f.local)return true;
        android.app.ActivityManager am=host.getSystemService(android.app.ActivityManager.class);
        return am!=null&&am.isLowRamDevice();
    }
    private SpaceViewer(Activity a,List<SpaceFile> visible,int[] c){
        super(a,android.R.style.Theme_Material_NoActionBar);
        host=a; tv=SpaceAccess.tv(a); colors=c; files=visible;
        setOwnerActivity(a);
        Window w=getWindow();
        normalSoftInput=w.getAttributes().softInputMode;
        accessibility=a.getSystemService(AccessibilityManager.class);
        w.setBackgroundDrawableResource(android.R.color.black);
        if(Build.VERSION.SDK_INT>=30)w.setDecorFitsSystemWindows(false);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        w.setNavigationBarDividerColor(Color.TRANSPARENT);
        if(Build.VERSION.SDK_INT>=29){
            w.setStatusBarContrastEnforced(false);
            w.setNavigationBarContrastEnforced(false);
        }
        WindowManager.LayoutParams attrs=w.getAttributes();
        attrs.layoutInDisplayCutoutMode=Build.VERSION.SDK_INT>=30?WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS:
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
        w.setAttributes(attrs);
        if(a.getSharedPreferences("settings",Context.MODE_PRIVATE).getBoolean("app_lock",false)
                ||(a.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0)
            w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        root=new FrameLayout(a);
        adjacent=new ImageView(a);
        adjacent.setScaleType(ImageView.ScaleType.FIT_CENTER);
        adjacent.setBackgroundColor(Color.BLACK);
        adjacent.setVisibility(View.GONE);
        root.addView(adjacent,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout column=new LinearLayout(a);
        column.setOrientation(LinearLayout.VERTICAL);
        root.addView(column,new FrameLayout.LayoutParams(-1,-1));
        stage=new FrameLayout(a);
        stage.setBackgroundColor(Color.BLACK);
        stage.setFocusable(true);
        stage.setFocusableInTouchMode(true);

        header=bar(false);
        title=label("",16,c[3]);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(dp(16),0,dp(8),0);
        header.addView(title,new LinearLayout.LayoutParams(0,dp(48),1));
        download=iconAction(header,"i_save_download","Сохранить в Загрузки",()->{
            if(isShowing()&&!paused&&root.hasWindowFocus()&&!host.isFinishing()&&!host.isDestroyed())
                SpaceFiles.download(SpaceHub.get(host),files.get(index));
        });
        hideHtmlPanel=button("⛶","HTML на весь экран",()->bars(false));
        hideHtmlPanel.setVisibility(View.GONE);
        header.addView(hideHtmlPanel,dp(48),dp(48));
        header.addView(button("×","Закрыть просмотр",this::dismiss),dp(48),dp(48));
        column.addView(header,-1,-2);
        stageSlot=new FrameLayout(a);
        column.addView(stageSlot,new LinearLayout.LayoutParams(-1,0,1));
        stageSlot.addView(stage,-1,-1);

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
        remove=iconAction(nav,"i_trash","В корзину",this::removeCurrent);
        info=iconAction(nav,"i_info","Сведения",()->((SpaceActivity)host).fileInfo(files.get(index)));
        share=iconAction(nav,"i_share","Поделиться",()->SpaceFiles.share(host,Collections.singletonList(files.get(index))));
        footer.addView(nav);
        column.addView(footer,-1,-2);
        accessibleHtmlPanel=button("⋯","Действия просмотра HTML",this::toggleHtmlPanel);
        accessibleHtmlPanel.setBackground(round(colors[0]));
        accessibleHtmlPanel.setVisibility(View.GONE);
        root.addView(accessibleHtmlPanel,new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.TOP|Gravity.RIGHT));
        if(Build.VERSION.SDK_INT>=30)root.setOnApplyWindowInsetsListener((v,insets)->{
            Insets safe=insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            Insets cutout=insets.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout());
            Insets ime=htmlFullscreen?insets.getInsets(WindowInsets.Type.ime()):Insets.NONE;
            boolean reading=htmlFullscreen&&header.getVisibility()!=View.VISIBLE;
            header.setPadding(safe.left,safe.top,safe.right,0);
            footer.setPadding(safe.left,0,safe.right,Math.max(safe.bottom,ime.bottom));
            if(reading){
                // The document extends to the cutout; retain real navigation/IME insets.
                Insets nav=insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars());
                stageSlot.setPadding(nav.left,0,nav.right,Math.max(nav.bottom,ime.bottom));
                FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)accessibleHtmlPanel.getLayoutParams();
                int top=cutout.top+dp(8),right=Math.max(cutout.right,nav.right)+dp(8);
                if(top!=lp.topMargin||right!=lp.rightMargin){
                    lp.topMargin=top;lp.rightMargin=right;accessibleHtmlPanel.setLayoutParams(lp);
                }
            }else stageSlot.setPadding(safe.left,0,safe.right,0);
            return WindowInsets.CONSUMED;
        });
        notice=label("",16,c[3]);
        notice.setPadding(dp(16),dp(10),dp(16),dp(10));
        notice.setBackground(round(c[1]));
        notice.setVisibility(View.GONE);
        root.addView(notice,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        stage.setOnFocusChangeListener((v,focused)->{if(focused)scheduleHide();});
        setContentView(root);
        if(Build.VERSION.SDK_INT>=29)a.registerActivityLifecycleCallbacks(this);
        else a.getApplication().registerActivityLifecycleCallbacks(this);
        SpaceHub.get(host).listen(accessChanged);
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
    private ImageButton iconAction(LinearLayout row,String icon,String label,Runnable click){
        ImageButton b=new ImageButton(host);
        b.setImageResource(host.getResources().getIdentifier(icon,"drawable",host.getPackageName()));
        b.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        b.setPadding(dp(12),dp(12),dp(12),dp(12));
        b.setContentDescription(label);b.setTooltipText(label);b.setFocusable(true);
        tint(b);
        b.setOnFocusChangeListener((v,focus)->tint(b));
        b.setOnClickListener(v->click.run());
        row.addView(b,dp(48),dp(48));
        return b;
    }
    private void tint(ImageButton b){
        int color=b==remove&&!shownBin?(Color.luminance(colors[0])>.5?0xffab3024:0xffff9389):colors[2];
        b.setImageTintList(ColorStateList.valueOf(b.hasFocus()?colors[0]:color));
        b.setBackground(b.hasFocus()?round(color):new RippleDrawable(ColorStateList.valueOf(colors[6]),null,round(Color.WHITE)));
    }
    private void updateRemoval(){
        shownBin=SpaceHub.get(host).binEnabled();
        String label=shownBin?"В корзину":"Удалить";
        remove.setContentDescription(label);
        remove.setTooltipText(label);
        tint(remove);
    }
    private void removeCurrent(){
        if(!isShowing()||!remove.isEnabled()||paused||!root.hasWindowFocus()||host.isFinishing()||host.isDestroyed())return;
        SpaceFile f=files.get(index);
        SpaceHub hub=SpaceHub.get(host);
        SpaceFile current=hub.lookup(f.device,f.id);
        if(shownBin!=hub.binEnabled()){
            updateRemoval();
            Toast.makeText(host,"Режим корзины изменился. Проверьте действие.",Toast.LENGTH_SHORT).show();
            return;
        }
        if(current==null||!current.online||hub.hidden(current)||!java.util.Objects.equals(f.uri,current.uri)
                ||f.date!=current.date||f.size!=current.size||!f.name.equals(current.name)
                ||!f.path.equals(current.path)||!f.mime.equals(current.mime)){
            Toast.makeText(host,"Файл изменился или недоступен",Toast.LENGTH_SHORT).show();
            return;
        }
        remove.setEnabled(false);
        dismiss();
        SpaceRemoval.show(host,Collections.singletonList(f));
    }
    private void external(){SpaceFiles.external(host,files.get(index));}

    // Photos and video keep a single edge-to-edge surface beneath the controls.
    // Documents and audio use the space between the two bars.
    private void presentation(boolean full){
        if(immersive==full)return;
        immersive=full;
        ((ViewGroup)stage.getParent()).removeView(stage);
        if(full)root.addView(stage,1,new FrameLayout.LayoutParams(-1,-1));
        else stageSlot.addView(stage,-1,-1);
    }

    private void previewBackground(boolean html){
        int background=html?colors[0]:Color.BLACK;
        if(previewBackground==background)return;
        previewBackground=background;
        stage.setBackgroundColor(background);
        getWindow().setBackgroundDrawable(new ColorDrawable(background));
    }

    private void htmlMode(boolean enabled){
        if(htmlFullscreen==enabled)return;
        htmlFullscreen=enabled;
        if(Build.VERSION.SDK_INT<30){
            WindowManager.LayoutParams lp=getWindow().getAttributes();
            getWindow().setNavigationBarColor(enabled?colors[0]:Color.TRANSPARENT);
            lp.layoutInDisplayCutoutMode=enabled?WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES:
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
            getWindow().setAttributes(lp);
        }
        hideHtmlPanel.setVisibility(enabled?View.VISIBLE:View.GONE);
        accessibleHtmlPanel.setVisibility(View.GONE);
        getWindow().setSoftInputMode(enabled?
            (normalSoftInput&~WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE:
            normalSoftInput);
        root.requestApplyInsets();
    }

    private void clearItem(){
        cancelPhotoOk();
        ++serial;
        nav.cancelPendingInputEvents();
        download.cancelPendingInputEvents();
        externalAction=null;
        main.removeCallbacksAndMessages(null);
        hideMessage();
        if(task!=null){task.cancel(true); task=null;}
        if(currentPreview!=null){currentPreview.cancel(true);currentPreview=null;}
        for(int i=0;i<nearby.length;i++)if(nearby[i]!=null){nearby[i].cancel(true);nearby[i]=null;}
        if(html!=null){html.close();html=null;}
        htmlMode(false);
        resetDrag();
        placeholder=null;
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
        SpaceFile f=files.get(pos);
        int kind=SpaceUiCatalog.kind(f);
        boolean photo=kind==SpaceUiCatalog.PHOTO;
        boolean boundedPhoto=photo&&boundedTvPhoto(f);
        boolean full=photo||kind==SpaceUiCatalog.VIDEO;
        boolean keepHidden=immersive&&full&&header.getVisibility()!=View.VISIBLE;
        clearItem();
        startedNanos=System.nanoTime();
        presentation(full);
        previewBackground(kind==SpaceUiCatalog.HTML);
        htmlMode(kind==SpaceUiCatalog.HTML);
        if(index!=pos)pageCount=0;
        index=pos; pageIndex=number;
        title.setText(SpaceFiles.displayName(f.name));
        updateRemoval();
        bars(!htmlFullscreen&&!keepHidden); updateCounter();
        stage.requestFocus();
        boolean available=SpaceHub.get(host).available(f);
        share.setVisibility(available?View.VISIBLE:View.INVISIBLE);
        download.setVisibility(SpaceFiles.canDownload(SpaceHub.get(host),f)?View.VISIBLE:View.GONE);
        remove.setVisibility(available&&f.cloud==null&&SpaceHub.get(host).online(f.device)?View.VISIBLE:View.INVISIBLE);
        actionsEnabled(true);
        if(!available){fallback(f.cloud==null?"Источник не в сети":"Для облака нужен интернет",false);return;}
        String name=f.name.toLowerCase(Locale.ROOT);
        String mime=SpaceFiles.mime(f).toLowerCase(Locale.ROOT);
        boolean pdf=kind==SpaceUiCatalog.PDF;
        boolean text=kind==SpaceUiCatalog.MARKDOWN||kind==SpaceUiCatalog.HTML||
                mime.startsWith("text/")||name.endsWith(".txt")||name.endsWith(".csv")
                ||name.endsWith(".json")||name.endsWith(".log");
        video=kind==SpaceUiCatalog.VIDEO;
        if(full)preparePreview(f);
        if(video||kind==SpaceUiCatalog.AUDIO){
            startPlayback(f);
        }else if(kind==SpaceUiCatalog.HTML){
            int token=serial;
            Context context=host.getApplicationContext();
            loadingQueued=main.postDelayed(loading,300);
            task=READERS.submit(()->{
                try{
                    byte[] bytes=SpaceHtmlViewer.read(context,f);
                    main.post(()->{
                        if(serial!=token)return;
                        try{
                            if(!SpaceHub.get(host).available(f)){fallback(f.cloud==null?"Источник не в сети":"Для облака нужен интернет",false);return;}
                            showHtml(f,bytes,token);
                        }catch(RuntimeException|LinkageError|OutOfMemoryError failure){
                            fallback("Встроенный просмотр HTML недоступен",true);
                        }
                    });
                }catch(SpaceHtmlViewer.PreviewLimit large){
                    main.post(()->{if(serial==token)fallback("Встроенный просмотр HTML доступен для файлов до 8 МиБ.",true);});
                }catch(Exception|OutOfMemoryError failure){
                    main.post(()->{if(serial==token){
                        boolean accessible=SpaceHub.get(host).available(f);
                        fallback(accessible?"Не удалось прочитать HTML.":"Источник файла недоступен.",accessible);
                    }});
                }
            });
        }else if(photo||pdf||text){
            loadingQueued=main.postDelayed(loading,300);
            int token=serial;
            Context context=host.getApplicationContext();
            task=READERS.submit(()->{
                try{
                    long decode=System.nanoTime();
                    SpacePageViewer.Result result=SpacePageViewer.read(context,f,pdf,!photo&&text,number,boundedPhoto);
                    if(photo)timing("photo-decode",decode);
                    if(!Thread.currentThread().isInterrupted())main.post(()->{
                        if(serial!=token)return;
                        hideMessage();
                        pageCount=result.pages;
                        updateCounter();
                        if(!SpaceHub.get(host).available(f)){fallback(f.cloud==null?"Источник не в сети":"Для облака нужен интернет",false);return;}
                        if(result.text!=null){showText(result.text);return;}
                        clearPlaceholder();
                        page=new SpacePageViewer(host,result.image,this::move,this::toggleBars,f,photo,number,boundedPhoto);
                        stage.addView(page,new FrameLayout.LayoutParams(-1,-1));
                        if(photo){
                            page.setBackgroundColor(Color.BLACK);
                            page.postOnAnimation(()->{if(serial==token)timing("photo-display",startedNanos);});
                            scheduleHide();
                        }
                    });
                }catch(Exception|OutOfMemoryError failure){
                    main.post(()->{if(serial==token)fallback("Не удалось прочитать файл",true);});
                }
            });
        }else if(kind==SpaceUiCatalog.APP){
            fallback(SpaceInstall.supported(f)?"Установить приложение через Android":
                    "Этот формат пакета не поддерживается. Нужен APK или APKS с одним набором.",true);
        }else fallback("Для этого формата нужен внешний просмотрщик",true);
    }

    private static void timing(String part,long since){
        if(android.util.Log.isLoggable("NotesSpacePerf",android.util.Log.DEBUG))
            android.util.Log.d("NotesSpacePerf",part+" "+(System.nanoTime()-since)/1000+"us");
    }
    private void showHtml(SpaceFile f,byte[] bytes,int token){
        FrameLayout cover=new FrameLayout(host);
        cover.setBackgroundColor(colors[0]);
        cover.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        cover.setOnTouchListener((v,e)->true);
        Runnable slow=()->{
            if(serial!=token||!isShowing()||html.presented())return;
            // Do not cancel a valid slow document. Keep Back and offer the original.
            hideMessage();
            LinearLayout actions=bar(true);
            actions.addView(label("HTML ещё открывается",16,colors[3]),-1,dp(45));
            TextView original=button("Открыть в другом приложении","Открыть в другом приложении",()->{
                if(serial==token&&isShowing()&&root.hasWindowFocus()&&SpaceHub.get(host).available(f))
                    SpaceFiles.external(host,f);
            });
            original.setTextSize(15);
            original.setPadding(dp(16),0,dp(16),0);
            actions.addView(original);
            cover.addView(actions,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        };
        html=new SpaceHtmlViewer(host,bytes,SpaceUiCatalog.xhtml(f),()->{
            if(serial!=token||!isShowing())return;
            if(!SpaceHub.get(host).available(f)){
                fallback(f.cloud==null?"Источник не в сети":"Для облака нужен интернет",false);
                return;
            }
            main.removeCallbacks(slow);
            stage.removeView(cover);
            hideMessage();
            if(header.getVisibility()!=View.VISIBLE)html.requestFocus();
        },()->{
            if(serial==token)fallback("Встроенный просмотр HTML недоступен",true);
        });
        stage.addView(html,new FrameLayout.LayoutParams(-1,-1));
        stage.addView(cover,new FrameLayout.LayoutParams(-1,-1));
        main.postDelayed(slow,SLOW_HTML_MS);
        html.start();
    }

    private void clearPlaceholder(){
        if(currentPreview!=null){currentPreview.cancel(true);currentPreview=null;}
        if(placeholder!=null){stage.removeView(placeholder);placeholder=null;}
    }
    private void preparePreview(SpaceFile f){
        int token=serial;
        Context c=host.getApplicationContext();
        placeholder=new ImageView(host);
        placeholder.setScaleType(ImageView.ScaleType.FIT_CENTER);
        placeholder.setBackgroundColor(Color.BLACK);
        stage.addView(placeholder,new FrameLayout.LayoutParams(-1,-1));
        SpaceFiles.Preview preview=SpaceFiles.cachedPreview(f);
        if(preview!=null)placeholder.setImageBitmap(preview.image);
        else currentPreview=PREFETCH.submit(()->{
            try{
                SpaceFiles.Preview value=SpaceFiles.loadPreview(c,f,512);
                if(value!=null)main.post(()->{
                    if(token==serial&&placeholder!=null&&SpaceHub.get(host).available(f))
                        placeholder.setImageBitmap(value.image);
                });
            }catch(Exception|OutOfMemoryError ignored){}
        });
        if(!video){
            GestureDetector taps=new GestureDetector(host,new GestureDetector.SimpleOnGestureListener(){
                @Override public boolean onDown(MotionEvent e){return true;}
                @Override public boolean onSingleTapConfirmed(MotionEvent e){if(serial==token)toggleBars();return true;}
            });
            stage.setOnTouchListener((v,e)->{taps.onTouchEvent(e);return true;});
        }
        // Throttle turns; only two bounded, non-original previews may be prefetched.
        main.postDelayed(()->{
            if(token!=serial)return;
            for(int side=0;side<2;side++){
                int pos=index+(side==0?-1:1);
                if(pos<0||pos>=files.size())continue;
                SpaceFile target=files.get(pos);
                int type=SpaceUiCatalog.kind(target);
                if(type!=SpaceUiCatalog.PHOTO&&type!=SpaceUiCatalog.VIDEO)continue;
                nearby[side]=PREFETCH.submit(()->{
                    try{
                        SpaceFiles.Preview value=SpaceFiles.loadPreview(c,target,512);
                        if(value!=null)main.post(()->{
                            if(token==serial&&neighbor==pos&&SpaceHub.get(host).available(target))
                                adjacent.setImageBitmap(value.image);
                        });
                    }catch(Exception|OutOfMemoryError ignored){}
                });
            }
        },80);
    }
    void firstFrame(SpaceMediaViewer src){
        if(src!=player)return;
        timing("video-first-frame",startedNanos);
        clearPlaceholder();
        buffering(src,false);
    }

    private void actionsEnabled(boolean enabled){
        remove.setEnabled(enabled);
        info.setEnabled(enabled);
        share.setEnabled(enabled);
        download.setEnabled(enabled);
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
        SpaceFile entry=files.get(index);
        int type=SpaceUiCatalog.kind(entry);
        presentation(type==SpaceUiCatalog.PHOTO||type==SpaceUiCatalog.VIDEO);
        actionsEnabled(true);
        bars(true);
        LinearLayout actions=bar(true);
        actions.setPadding(dp(18),dp(8),dp(18),dp(8));
        actions.setBackground(round(colors[1]));
        TextView info=label(reason,16,colors[3]);
        info.setPadding(0,dp(12),0,dp(12));
        actions.addView(info);
        if(available){
            if(type==SpaceUiCatalog.APP){
                if(SpaceInstall.supported(entry)){
                    String name=SpaceInstall.single(entry)?"Установить APK":"Установить APKS";
                    externalAction=button(name,name,()->{
                        if(!paused&&root.hasWindowFocus()&&isShowing()){
                            dismiss();
                            SpaceInstall.start(host,entry);
                        }
                    });
                }
            }else externalAction=button("Открыть в другом приложении","Открыть в другом приложении",this::external);
            if(externalAction!=null){
                externalAction.setTextSize(15);
                actions.addView(externalAction);
            }
        }
        SpaceFile archived=SpaceHub.get(host).archivedVersion(entry);
        if(archived!=null){
            TextView recover=button("Открыть архивную версию","Открыть архивную версию",()->{
                if(!paused&&root.hasWindowFocus()&&isShowing()&&SpaceHub.get(host).available(archived)){
                    dismiss();
                    SpaceViewer.open(host,Collections.singletonList(archived),0,colors);
                }
            });
            recover.setTextSize(15);actions.addView(recover);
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
                toggleBars();
                return true;
            }
            @Override public boolean onFling(MotionEvent a,MotionEvent b,float vx,float vy){
                if(a==null||immersive)return false;
                int delta=SpaceViewerMath.swipe(b.getX()-a.getX(),b.getY()-a.getY(),stage.getWidth());
                if(delta!=0)move(delta);
                return delta!=0;
            }
        });
        stage.setOnTouchListener((v,e)->{navigation.onTouchEvent(e);return true;});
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
    private void hideMessage(){
        loadingShown=false;
        main.removeCallbacks(loading);loadingQueued=false;
        main.removeCallbacks(hideNotice);
        notice.setVisibility(View.GONE);
    }
    private void message(String text,boolean temporary){
        loadingShown=false;
        main.removeCallbacks(loading);loadingQueued=false;
        main.removeCallbacks(hideNotice);
        notice.setText(text); notice.setVisibility(View.VISIBLE);
        if(temporary)main.postDelayed(hideNotice,850);
    }
    private void toggleBars(){bars(header.getVisibility()!=View.VISIBLE);}
    private void toggleHtmlPanel(){
        if(!htmlFullscreen)return;
        boolean show=header.getVisibility()!=View.VISIBLE;
        bars(show);
        if(show)hideHtmlPanel.requestFocus();
    }
    private void bars(boolean show){
        main.removeCallbacks(hideBars);
        header.setVisibility(show?View.VISIBLE:View.GONE);
        footer.setVisibility(show?View.VISIBLE:View.GONE);
        systemBars(show);
        if(htmlFullscreen){
            accessibleHtmlPanel.setVisibility(!show&&accessibility!=null&&accessibility.isTouchExplorationEnabled()?View.VISIBLE:View.GONE);
            root.requestApplyInsets();
        }
        if(!show){
            if(html!=null&&html.presented())html.requestFocus();else stage.requestFocus();
        }else scheduleHide();
    }
    private void systemBars(boolean show){
        if(Build.VERSION.SDK_INT<30){
            int light=Color.luminance(colors[0])>.5?View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR:0;
            int flags=show?light:View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_FULLSCREEN|
                (htmlFullscreen?light|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN:View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
            getWindow().getDecorView().setSystemUiVisibility(flags);
            return;
        }
        WindowInsetsController c=getWindow().getInsetsController();
        if(c!=null){
            int light=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            c.setSystemBarsAppearance(Color.luminance(colors[0])>.5?light:0,light);
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            if(show)c.show(WindowInsets.Type.systemBars());
            else if(htmlFullscreen){
                c.hide(WindowInsets.Type.statusBars());
                c.show(WindowInsets.Type.navigationBars());
            }else c.hide(WindowInsets.Type.systemBars());
        }
    }
    @Override public void onWindowFocusChanged(boolean focus){
        super.onWindowFocusChanged(focus);
        if(!focus){remoteHeld=false;cancelPhotoOk();main.removeCallbacks(hideBars);return;}
        systemBars(header.getVisibility()==View.VISIBLE);
        scheduleHide();
    }
    private void scheduleHide(){
        main.removeCallbacks(hideBars);
        if(isShowing()&&immersive&&!paused&&!touching&&!dragging&&header.getVisibility()==View.VISIBLE
                &&(!tv||!remoteHeld&&(accessibility==null||!accessibility.isTouchExplorationEnabled()))
                &&(tv||!video||!ready||player!=null&&player.playing))main.postDelayed(hideBars,2800);
    }
    private void hideIfIdle(){
        if(touching||dragging||!root.hasWindowFocus())return;
        if(tv&&immersive){
            if(remoteHeld||accessibility!=null&&accessibility.isTouchExplorationEnabled())return;
        }else if(header.hasFocus()||footer.hasFocus())return;
        // bars(false) explicitly returns D-pad focus to the stage.
        bars(false);
    }

    private boolean over(View control){
        return control!=null&&control.isShown()&&control.getGlobalVisibleRect(hit)
                &&hit.contains((int)downX,(int)downY);
    }
    private void resetDrag(){
        stage.animate().cancel();stage.setTranslationX(0);
        adjacent.setImageDrawable(null);adjacent.setVisibility(View.GONE);neighbor=-1;
    }
    private void follow(float x){
        int w=stage.getWidth(),target=index+(x>0?-1:1);
        if(target<0||target>=files.size()||w<=0){
            resetDrag();stage.setTranslationX(x*.14f);return;
        }
        if(target!=neighbor){
            neighbor=target;
            SpaceFile f=files.get(target);
            SpaceFiles.Preview hit=SpaceHub.get(host).available(f)?SpaceFiles.cachedPreview(f):null;
            adjacent.setImageBitmap(hit==null?null:hit.image);
            adjacent.setVisibility(View.VISIBLE);
        }
        stage.setTranslationX(x);
        adjacent.setTranslationX(x+(x>0?-w:w));
    }
    // Track strokes at window level, including the letterbox and loading screen.
    // A zoom, hold, double tap or seek owns the complete gesture, even if it ends outside.
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        if(tv&&e.getActionMasked()==MotionEvent.ACTION_DOWN)cancelPhotoOk();
        // No photo swipe-to-dismiss, gesture cancellation or toolbar taps in HTML.
        // Let WebView and its descendants own scrolling, forms and page dialogs.
        if(htmlFullscreen)return super.dispatchTouchEvent(e);
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            dragClaimed=false;
            touching=true;
            main.removeCallbacks(hideBars);
            touchSerial=serial;
            downX=e.getX();downY=e.getY();
            resetDrag();
            watchSwipe=immersive&&(page==null||!page.zoomed())&&!over(header)&&!over(footer)&&!over(externalAction);
            watchHorizontal=watchSwipe;
        }
        float x=e.getX()-downX,y=e.getY()-downY;
        if(e.getPointerCount()>1||dragging||!immersive||touchSerial!=serial)watchSwipe=watchHorizontal=false;
        if(Math.abs(x)>Math.max(dp(20),Math.abs(y)*1.5f))watchSwipe=false;
        if(Math.abs(y)>Math.max(dp(20),Math.abs(x)*1.5f))watchHorizontal=false;
        if((page!=null&&page.manipulating()&&action!=MotionEvent.ACTION_DOWN)
                ||(player!=null&&player.controllingPlayback()&&action!=MotionEvent.ACTION_DOWN))
            watchSwipe=watchHorizontal=false;
        if(!watchHorizontal&&(neighbor>=0||stage.getTranslationX()!=0))resetDrag();
        if(action==MotionEvent.ACTION_MOVE&&watchHorizontal&&Math.abs(x)>Math.max(dp(8),Math.abs(y)*1.5f)){
            // Cancel before translating: otherwise the child sees a stationary finger and
            // can trigger a false long press (2×) during a slow horizontal stroke.
            if(!dragClaimed){cancelChild(e);dragClaimed=true;}
            follow(x);
        }
        if(action==MotionEvent.ACTION_UP&&(watchSwipe||watchHorizontal)&&(page==null||!page.manipulating())
                &&(player==null||!player.controllingPlayback())){
            float density=host.getResources().getDisplayMetrics().density;
            boolean down=watchSwipe&&SpaceViewerMath.swipeDown(x,y,stage.getHeight(),density);
            int turn=watchHorizontal?SpaceViewerMath.videoSwipe(x,y,stage.getWidth(),density):0;
            if(down||turn!=0){
                if(!dragClaimed)cancelChild(e);
                dragClaimed=false;
                touching=watchSwipe=watchHorizontal=false;
                resetDrag();
                if(down)dismiss();
                else{
                    int from=index;
                    move(turn);
                    if(index!=from&&immersive){
                        stage.setTranslationX(turn*Math.max(0,stage.getWidth()-Math.abs(x)));
                        stage.animate().translationX(0).setDuration(125).start();
                    }
                    scheduleHide();
                }
                return true;
            }
        }
        boolean handled=dragClaimed||super.dispatchTouchEvent(e);
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            touching=watchSwipe=watchHorizontal=dragClaimed=false;
            resetDrag();
            scheduleHide();
        }
        return handled||watchSwipe||watchHorizontal;
    }

    private void cancelChild(MotionEvent e){
        MotionEvent cancel=MotionEvent.obtain(e);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
    }
    private void startPlayback(SpaceFile f){
        loadingQueued=main.postDelayed(loading,300);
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
        // A single queue orders the previous player's release before the next prepare,
        // including rapid turns while a remote clip is still loading.
        if(playback==null){
            playback=new HandlerThread("Space playback");
            playback.start();
        }
        player=new SpaceMediaViewer(host,stage,f,video,this,playback.getLooper());
    }

    private static String time(int ms){
        int sec=Math.max(0,ms/1000);
        return sec>=3600?String.format(Locale.ROOT,"%d:%02d:%02d",sec/3600,sec/60%60,sec%60)
                :String.format(Locale.ROOT,"%d:%02d",sec/60,sec%60);
    }

    void progress(SpaceMediaViewer src,int position,int duration,boolean playing){
        if(src!=player)return;
        if(!ready||playing!=src.playing){
            if(!ready){
                ready=true;
                if(!video||!playing)buffering(src,false);
            }
            src.playing=playing;
            play.setEnabled(true);
            play.setText(playing?"Ⅱ":"▶");
            play.setContentDescription(playing?"Пауза":"Воспроизвести");
            if(playing)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if(!playing||header.getVisibility()==View.VISIBLE)bars(true);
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
    void buffering(SpaceMediaViewer src,boolean start){
        if(src!=player)return;
        if(start){
            if(!loadingShown&&!loadingQueued)loadingQueued=main.postDelayed(loading,300);
        }else{
            main.removeCallbacks(loading);loadingQueued=false;
            if(loadingShown)hideMessage();
        }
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
        if(tv&&e.getAction()==KeyEvent.ACTION_DOWN&&code!=KeyEvent.KEYCODE_DPAD_CENTER&&code!=KeyEvent.KEYCODE_ENTER)
            cancelPhotoOk();
        if(htmlFullscreen){
            if(code==KeyEvent.KEYCODE_MENU){
                if(e.getAction()==KeyEvent.ACTION_UP&&!e.isCanceled())toggleHtmlPanel();
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        if(tv&&immersive&&((code>=KeyEvent.KEYCODE_DPAD_UP&&code<=KeyEvent.KEYCODE_DPAD_CENTER)
                ||code==KeyEvent.KEYCODE_ENTER||code==KeyEvent.KEYCODE_MENU)){
            if(e.getAction()==KeyEvent.ACTION_DOWN){
                remoteHeld=true;
                main.removeCallbacks(hideBars);
            }else if(e.getAction()==KeyEvent.ACTION_UP){
                remoteHeld=false;
                scheduleHide();
            }
            if(code==KeyEvent.KEYCODE_MENU){
                if(e.getAction()==KeyEvent.ACTION_UP&&!e.isCanceled())toggleBars();
                return true;
            }
        }
        if(e.getAction()==KeyEvent.ACTION_DOWN){
            if(!tv&&immersive&&stage.isFocused()&&code>=KeyEvent.KEYCODE_DPAD_UP&&code<=KeyEvent.KEYCODE_DPAD_CENTER)
                bars(true);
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
        if(htmlFullscreen)return super.onKeyDown(code,e);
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
                        else if(tvPhoto())photoOk(e);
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
        if(Build.VERSION.SDK_INT>=29)host.unregisterActivityLifecycleCallbacks(this);
        else host.getApplication().unregisterActivityLifecycleCallbacks(this);
        SpaceHub.get(host).unlisten(accessChanged);
        clearItem();
        if(playback!=null){playback.quitSafely();playback=null;}
        super.onStop();
    }
    @Override public void onActivityPaused(Activity a){if(a!=host)return;paused=true;if(player!=null)player.pause();}
    @Override public void onActivityResumed(Activity a){if(a!=host)return;paused=false;scheduleHide();}
    @Override public void onActivityStopped(Activity a){if(a!=host)return;dismiss();}
    @Override public void onActivityDestroyed(Activity a){if(a!=host)return;dismiss();}
    @Override public void onActivityStarted(Activity a){}
    @Override public void onActivityCreated(Activity a,Bundle b){}
    @Override public void onActivitySaveInstanceState(Activity a,Bundle b){}
}
