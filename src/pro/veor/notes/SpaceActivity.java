package pro.veor.notes;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.util.TypedValue;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import static pro.veor.notes.SpaceUiCatalog.*;

public final class SpaceActivity extends EmeraldActivity {
    private static final int SAVE_ARCHIVE=8203;
    private SpaceFile saveFromCloud;
    private String saveDevice,saveFileId,saveToken;
    private static final int MATCH=-1, WRAP=-2;
    private static final String[] ICONS={"","space_photo","space_video","space_doc","space_folder",
            "space_app","space_archive","i_audio","space_other","space_doc","space_markdown","space_html"};
    private static final String HIDDEN_TYPES="space_hidden_categories";
    private static final String PHONE_COLUMNS="space_phone_media_columns";
    private static final String[] PHONE_COLUMN_LABELS={"Авто","2 колонки","3 колонки","4 колонки"};
    private boolean needsFiles,focusedPair,folded,wideSpace;
    private int columns,slot;
    private ImageView fold;
    private TextView connectFiles,connectPhone,readNotice,emptySecondary;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService transfers=Executors.newSingleThreadExecutor();
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private SpaceFolderWatch foldersWatching;
    private final Runnable changed=this::onHubChanged;
    private void onHubChanged(){if(foldersWatching!=null)foldersWatching.update();renderLink();if(chips!=null)updateChips(names,online);schedule(false,60);}
    private boolean rebuildQueued;
    private final Runnable rebuild=()->{rebuildQueued=false;buildCatalog();};
    private int[] colors, tones;
    private NotesAppearance appearance;
    private int bg,card,accent,text,muted,line,selected;
    private boolean compact,tv,active,resetScroll,showGrid=true,allFiles;
    private SpaceHub hub;
    private Future<?> pending;
    private int generation,category,status,sort;
    private String device,owner,directory;
    private Map<String,String> names=Collections.emptyMap();
    private Set<String> online=Collections.emptySet();
    private SpaceUiCatalog catalog;
    private final Rows rows=new Rows();
    private LinearLayout chips,controls,searchPanel,spaceSection,spaceLead;
    private ImageView searchButton;
    private android.widget.Switch linkSwitch;
    private boolean searchOpen,shownChecking,shownExchange,advanced;
    static final String ADVANCED="space.advanced";
    private void renderLink(){
        if(linkSwitch==null)return;
        linkSwitch.setChecked(hub.enabled());
        linkSwitch.setContentDescription("Связь устройств");
        linkSwitch.setTooltipText(hub.enabled()?"Отключить связь":"Включить связь");
    }
    private void changeLink(){
        if(hub.code().isEmpty()){renderLink();pair();return;}
        if(!hub.enabled()&&NotesRecoveryGuard.blocksNetwork(this)){
            renderLink();NotesExchangeResume.ask(this,true,()->{renderLink();schedule(false,0);});return;
        }
        boolean ok=hub.exchange(!hub.enabled());
        renderLink();updateChips(names,online);schedule(false,0);
        if(!ok)Toast.makeText(this,"Не удалось сохранить настройку связи",Toast.LENGTH_SHORT).show();
    }
    private void changeSearch(boolean open){
        searchOpen=open;
        searchPanel.setVisibility(open?View.VISIBLE:View.GONE);
        searchButton.setContentDescription(open?"Закрыть поиск":"Поиск");
        searchButton.setTooltipText(open?"Закрыть поиск":"Поиск");
        if(open){
            search.requestFocus();
            if(!tv)search.post(()->{if(searchOpen&&search.hasFocus())
                ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(search,InputMethodManager.SHOW_IMPLICIT);});
        }else{
            hideKeyboard();if(search.length()>0)search.setText("");
            if(search.hasFocus())searchButton.requestFocus();
        }
    }
    private EditText search;
    private ImageView clear,filter,mode,order,up;
    private ImageView createDocument,categorySettings;
    private final Map<String,SpaceFile> chosen=new LinkedHashMap<>();
    private LinearLayout selectionBar;
    private ImageView removeSelected,cancelSelected,trash;
    private String selectionReturnKey;
    private int selectionReturnPosition=-1;
    private boolean shownBin;
    private int selectionSession=-1;
    private TextView chosenCount;
    private TextView heading,byFolder,all,emptyTitle,emptyDescription,emptyAction;
    private FileGrid grid;
    private int mediaColumns,smallestWidthDp,phoneColumns;
    private float mediaPaneDp;
    private boolean deferredCatalog;
    private int displayedSession=-1;
    private java.time.LocalDate displayedDate;
    private ScrollView empty;
    private boolean tiled;
    private int restorePosition=-1;
    private void routeFromSpace(int dest){
        if(dest==2){if(advanced){finish();return;}if(!home())navigate(ALL,false);return;}
        if(dest==3){settings();return;}
        if(getCallingActivity()!=null){setResult(RESULT_OK,new Intent().putExtra("emerald.route",dest));finish();}
        else finish();
    }



    @Override public void onCreate(Bundle state){
        MainActivity.spaceTheme(this);
        super.onCreate(state);
        colors=MainActivity.spacePalette(this);
        appearance=NotesAppearance.get(this);
        bg=colors[0];card=colors[1];accent=colors[2];text=colors[3];muted=colors[4];line=appearance.controlBorder;
        selected=colors[6];
        tones=new int[TITLES.length];
        for(int i=0;i<tones.length;i++)tones[i]=appearance.categoryColor(i);
        Configuration config=getResources().getConfiguration();
        tv=SpaceAccess.tv(this);
        android.content.SharedPreferences settings=getSharedPreferences("settings",MODE_PRIVATE);
        folded=settings.getBoolean("space_type_grid_collapsed",false);
        phoneColumns=settings.getInt(PHONE_COLUMNS,0);
        sort=SpaceUiCatalog.sortMode(settings.getInt("space-sort-order",0));
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        hub=SpaceHub.get(this);
        advanced=getIntent().getBooleanExtra(ADVANCED,false);
        SpaceInstall.cleanup(this);
        if(state!=null){
            category=state.getInt("category");status=state.getInt("status");sort=SpaceUiCatalog.sortMode(state.getInt("sort",sort));
            device=state.getString("device");owner=state.getString("owner");directory=state.getString("directory");
            showGrid=state.getBoolean("grid",true);allFiles=state.getBoolean("all");
            restorePosition=state.getInt("position",-1);
            saveDevice=state.getString("cloudSaveDevice");saveFileId=state.getString("cloudSaveId");
            saveToken=state.getString("cloudSaveToken");
        }
        if(!advanced){
            status=0;allFiles=false;owner=directory=null;
            // Keep the selected category on rotation/recreation; only the
            // actual folder/search browser remains a Settings entry.
            if(category<PHOTO||category>HTML||category==FOLDERS)category=ALL;
        }
        createViews(config,advanced&&state!=null?state.getString("query",""):"");

    }

    @Override public void onConfigurationChanged(Configuration config){
        super.onConfigurationChanged(config);
        boolean editing=search.hasFocus();
        int caret=search.getSelectionStart(),position=grid.getFirstVisiblePosition();
        String query=search.getText().toString();
        grid.endGesture();
        grid.setAdapter(null);
        shownStatus=-1;
        createViews(config,query);
        if(catalog!=null&&catalog.count()>0)grid.setSelection(Math.min(catalog.count()-1,position));
        if(deferredCatalog||catalog==null||catalog.count()==0||home()&&catalog.columns!=categoryColumns()||!home()&&catalog.columns!=columns)schedule(false,0);
        if(editing){
            search.requestFocus();
            search.setSelection(Math.max(0,Math.min(caret,query.length())));
        }
    }

    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);

        out.putInt("category",category);out.putInt("status",status);out.putInt("sort",sort);
        out.putString("device",device);out.putString("owner",owner);out.putString("directory",directory);
        out.putBoolean("grid",showGrid);out.putBoolean("all",allFiles);
        out.putInt("position",grid.getFirstVisiblePosition());out.putString("query",search.getText().toString());
        if(saveToken!=null){
            out.putString("cloudSaveDevice",saveDevice);out.putString("cloudSaveId",saveFileId);
            out.putString("cloudSaveToken",saveToken);
        }
    }

    @Override protected void onStart(){
        super.onStart();
        if(getSharedPreferences("settings",MODE_PRIVATE).getBoolean("app_lock",false)){finish();return;}
        active=true;
        hub.localCatalogueVisible(true);
        updateSelectionBar();
        hub.listen(changed);
        hub.refresh();
        if(foldersWatching==null)foldersWatching=new SpaceFolderWatch(getContentResolver(),hub,main);
        foldersWatching.start();
    }

    @Override protected void onResume(){
        super.onResume();
        if(active&&!isFinishing()){
            SpaceService.resume(this);renderLink();
            if(foldersWatching!=null)foldersWatching.update();
            if(hub.automatic()||!hub.visibleTrees().isEmpty())hub.scanVisibleIfDue(0);
            schedule(false,0);
        }
    }

    @Override protected void onPause(){
        SpaceInstall.cancel(this);
        super.onPause();
    }
    @Override protected void onStop(){
        active=false;
        hub.localCatalogueVisible(false);
        if(foldersWatching!=null)foldersWatching.close();
        grid.scrolling=false;
        grid.endGesture();
        hub.unlisten(changed);
        main.removeCallbacks(rebuild);rebuildQueued=false;
        main.removeCallbacks(updateTransfers);transfersScheduled=false;
        ++generation;
        if(pending!=null){pending.cancel(true);pending=null;}
        super.onStop();
    }

    @Override protected void onDestroy(){
        transfers.shutdownNow();
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onActivityResult(int request,int result,Intent data){
        if(request==SpaceDevices.TABLET_ROUTE){
            if(result==RESULT_OK&&data!=null){
                int dest=data.getIntExtra("emerald.route",-1);
                if(dest>=0&&dest<=4&&dest!=3)routeFromSpace(dest);
            }
            return;
        }

        if(request==SAVE_ARCHIVE){
            SpaceFile recovered=saveFromCloud;
            if(result==RESULT_OK&&recovered==null&&saveDevice!=null&&saveFileId!=null&&saveToken!=null){
                SpaceFile now=hub.lookup(saveDevice,saveFileId);
                if(now!=null&&now.cloud!=null&&saveToken.equals(now.cloud.token()))recovered=now;
            }
            final SpaceFile captured=recovered;
            clearCloudSave();
            if(result==RESULT_OK&&data!=null&&data.getData()!=null){
                if(captured==null||!hub.available(captured)){
                    Toast.makeText(this,"Версия файла недоступна. Откройте её снова и повторите скачивание.",Toast.LENGTH_LONG).show();
                    return;
                }
                android.net.Uri output=data.getData();
                Toast.makeText(this,"Проверяю и сохраняю файл…",Toast.LENGTH_SHORT).show();
                transfers.submit(()->{
                    try{
                        SpaceFiles.saveCloud(getApplicationContext(),captured,output);
                        main.post(()->{if(!isDestroyed())Toast.makeText(this,"Файл сохранён",Toast.LENGTH_SHORT).show();});
                    }catch(java.io.IOException|RuntimeException denied){
                        main.post(()->{if(!isDestroyed())Toast.makeText(this,"Не удалось сохранить файл. Проверьте сеть и свободное место.",Toast.LENGTH_LONG).show();});
                    }
                });
            }
            return;
        }
        if(!SpaceRemoval.result(this,request,result))super.onActivityResult(request,result,data);
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
        super.onRequestPermissionsResult(code,permissions,results);
        if(SpaceAccess.permissionResult(this,code)){
            if(foldersWatching!=null)foldersWatching.update();
            schedule(false,0);
        }
    }
    private void clearCloudSave(){
        saveFromCloud=null;saveDevice=saveFileId=saveToken=null;
    }
    private void saveCloud(SpaceFile captured){
        if(captured.cloud==null||!hub.available(captured))return;
        saveFromCloud=captured;
        saveDevice=captured.device;saveFileId=captured.id;saveToken=captured.cloud.token();
        Intent picker=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(SpaceFiles.mime(captured))
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,SpaceFiles.displayName(captured.name));
        try{startActivityForResult(picker,SAVE_ARCHIVE);}
        catch(RuntimeException missing){
            clearCloudSave();Toast.makeText(this,"Нет приложения для выбора места сохранения",Toast.LENGTH_LONG).show();
        }
    }

    private int dp(float v){return Math.round(v*getResources().getDisplayMetrics().density);}
    private LinearLayout linear(boolean vertical){
        LinearLayout l=new LinearLayout(this);
        l.setOrientation(vertical?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        if(!vertical)l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    private TextView label(String name,int size,int color){
        TextView t=new TextView(this);
        t.setText(name);t.setTextColor(color);t.setTextSize(size);t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }
    private void oneLine(TextView t){
        t.setSingleLine(true);t.setEllipsize(TextUtils.TruncateAt.END);
    }
    private GradientDrawable shape(int color,int radius,int border,int stroke){
        GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));
        if(stroke>0)g.setStroke(dp(stroke),border);
        return g;
    }
    private StateListDrawable buttonBackground(int fill,int radius,boolean outline){
        StateListDrawable d=new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_pressed},shape(selected,radius,accent,1));
        d.addState(new int[]{android.R.attr.state_focused},shape(selected,radius,accent,2));
        d.addState(new int[0],shape(fill,radius,line,outline?1:0));
        return d;
    }
    private Drawable controlBackground(boolean chosen,int radius){
        StateListDrawable background=new StateListDrawable();
        GradientDrawable focus=appearance.control(this,chosen,radius);
        focus.setStroke(dp(2),accent);
        background.addState(new int[]{android.R.attr.state_focused},focus);
        background.addState(new int[0],appearance.control(this,chosen,radius));
        return ripple(background,radius,chosen?appearance.selectedInk:accent);
    }
    private Drawable ripple(Drawable content,int radius,int tint){
        return new RippleDrawable(ColorStateList.valueOf((tint&0xffffff)|0x12000000),
                content,shape(Color.WHITE,radius,0,0));
    }
    private StateListDrawable folderCard(int fill){
        StateListDrawable d=new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_pressed},shape(selected,14,accent,1));
        d.addState(new int[0],shape(fill,14,(muted&0xffffff)|0x60000000,1));
        return d;
    }
    private StateListDrawable listBackground(boolean marked){
        StateListDrawable d=new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_pressed},shape(selected,12,0,0));
        d.addState(new int[0],shape(marked?selected:0,12,0,0));
        return d;
    }
    private Drawable icon(String key,int color,int size){
        Drawable d=getDrawable(getResources().getIdentifier(key,"drawable",getPackageName())).mutate();
        d.setTint(color);d.setBounds(0,0,dp(size),dp(size));return d;
    }
    private void action(View v,Runnable r){
        v.setFocusable(true);
        v.setOnClickListener(clicked->r.run());
    }
    private ImageView button(String key,String title,Runnable run){
        ImageView v=new ImageView(this);
        v.setImageDrawable(icon(key,muted,23));v.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        v.setContentDescription(title);v.setTooltipText(title);
        v.setBackground(buttonBackground(0,24,false));
        action(v,run);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(compact?42:46),dp(46)));
        return v;
    }
    private TextView prompt(String name,boolean primary){
        TextView v=label(name,15,primary?appearance.selectedInk:accent);
        v.setGravity(Gravity.CENTER);v.setMinimumHeight(dp(48));
        v.setPadding(dp(16),dp(10),dp(16),dp(10));
        v.setBackground(controlBackground(primary,appearance.round));
        v.setVisibility(View.GONE);
        return v;
    }
    private void requestFiles(){hideKeyboard();SpaceAccess.request(this);}
    private void pair(){hideKeyboard();SpacePair.show(this);}
    private void settings(){hideKeyboard();SpaceDevices.show(this,colors);}
    private void hideKeyboard(){
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(),0);
    }
    private int categoryColumns(){
        return SpaceUiCatalog.categoryGridColumns(mediaPaneDp,getResources().getConfiguration().fontScale,
                smallestWidthDp>=600,tv);
    }
    private void createViews(Configuration config,String query){
        int deviceKind=Emerald.kind(this), usableWidth=config.screenWidthDp;
        compact=usableWidth<365;
        // On wide screens the search and devices share the two toolbars. There
        // is no permanent sidebar competing with photos or recent files.
        boolean wide=wideSpace=usableWidth>=660||config.screenHeightDp<500&&usableWidth>=570;
        LinearLayout root=linear(true);root.setBackground(Emerald.base(this,colors));
        int edge=dp(tv?34:deviceKind==1?18:usableWidth<=350?9:12);
        float pane=usableWidth-2f*edge/getResources().getDisplayMetrics().density;
        columns=Math.max(config.screenWidthDp>=800?3:2,Math.min(6,(int)(pane/152)));
        smallestWidthDp=config.smallestScreenWidthDp;
        mediaPaneDp=pane;
        resolveMediaColumns();
        root.setPadding(edge,dp(tv?6:8),edge,tv?dp(22):0);
        LinearLayout top=linear(false);
        ImageView back=button("i_back","Назад",this::onBackPressed);
        back.setColorFilter(text);
        ((LinearLayout.LayoutParams)back.getLayoutParams()).leftMargin=tv?dp(3):-dp(9);
        top.addView(back);
        TextView title=label("Пространство",compact?22:24,text);
        title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        title.setMaxLines(wide?1:2);title.setEllipsize(TextUtils.TruncateAt.END);
        title.setLetterSpacing(-.024f);
        title.setPadding(dp(4),0,0,0);title.setAccessibilityHeading(true);
        int lead=dp(Math.min(pane*.39f,226*Math.max(1f,config.fontScale)));
        top.addView(title,new LinearLayout.LayoutParams(0,WRAP,1));
        trash=button("i_trash","Корзина",()->SpaceRemoval.trash(this));
        top.setMinimumHeight(dp(wide?48:56));
        root.addView(top);

        LinearLayout finder=linear(false);searchPanel=finder;
        finder.setBackground(appearance.control(this,false,appearance.round));finder.setPadding(dp(12),0,0,0);
        ImageView glass=new ImageView(this);glass.setImageDrawable(icon("space_search",muted,21));
        finder.addView(glass,dp(21),dp(21));
        search=new EditText(this);
        search.setSingleLine();search.setTextSize(13);search.setHintTextColor(muted);search.setTextColor(text);
        search.setBackground(buttonBackground(0,20,false));
        search.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        search.setHint("Поиск на всех устройствах");search.setPadding(dp(11),0,dp(8),0);
        search.setOnEditorActionListener((v,id,event)->{hideKeyboard();grid.requestFocus();return true;});
        finder.addView(search,new LinearLayout.LayoutParams(0,dp(46),1));
        clear=button("space_clear","Очистить поиск",()->search.setText(""));
        search.setText(query);
        clear.setVisibility(query.isEmpty()?View.GONE:View.VISIBLE);finder.addView(clear);
        LinearLayout.LayoutParams finderSlot=new LinearLayout.LayoutParams(MATCH,WRAP);
        finderSlot.topMargin=dp(6);root.addView(finder,finderSlot);
        searchOpen=advanced&&(searchOpen||!query.isEmpty());
        finder.setVisibility(searchOpen?View.VISIBLE:View.GONE);
        searchButton=button("space_search",searchOpen?"Закрыть поиск":"Поиск",()->changeSearch(!searchOpen));
        searchButton.setVisibility(advanced?View.VISIBLE:View.GONE);top.addView(searchButton);
        // Trash is now reached exclusively from Settings.
        if(deviceKind==0)top.addView(button("space_devices","Мои устройства",this::settings));
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable s){
                clear.setVisibility(s.length()==0?View.GONE:View.VISIBLE);
                schedule(true,135);
            }
        });
        controls=linear(true);root.addView(controls);
        LinearLayout strip=linear(false);strip.setPadding(0,wide?0:dp(9),0,0);
        HorizontalScrollView bar=new HorizontalScrollView(this);
        bar.setHorizontalScrollBarEnabled(false);bar.setFocusable(false);
        chips=linear(false);bar.addView(chips);
        strip.addView(bar,new LinearLayout.LayoutParams(0,WRAP,1));
        filter=button("space_filter","Статус устройства",this::chooseStatus);
        filter.setVisibility(advanced?View.VISIBLE:View.GONE);strip.addView(filter);
        linkSwitch=new android.widget.Switch(this);
        linkSwitch.setText("Связь");linkSwitch.setTextSize(12);linkSwitch.setTextColor(text);
        linkSwitch.setTag("space.local.link");linkSwitch.setFocusable(true);
        linkSwitch.setGravity(Gravity.CENTER_VERTICAL);linkSwitch.setPadding(dp(6),0,dp(4),0);
        linkSwitch.setSwitchPadding(dp(5));linkSwitch.setBackground(controlBackground(false,16));
        linkSwitch.setOnClickListener(v->changeLink());renderLink();
        linkSwitch.setThumbTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[0]},new int[]{accent,muted}));
        top.addView(linkSwitch,new LinearLayout.LayoutParams(WRAP,dp(46)));
        if(!wide)controls.addView(strip);
        connectPhone=prompt("Подключить с телефона",true);
        action(connectPhone,this::pair);controls.addView(connectPhone,MATCH,WRAP);
        connectFiles=prompt("Подключить файлы",true);
        action(connectFiles,this::requestFiles);controls.addView(connectFiles,MATCH,WRAP);
        readNotice=label("Группа сможет читать все доступные файлы устройства.",12,muted);
        readNotice.setPadding(dp(6),dp(3),dp(6),dp(6));readNotice.setGravity(Gravity.CENTER);
        readNotice.setVisibility(View.GONE);controls.addView(readNotice,MATCH,WRAP);
        root.setOnApplyWindowInsetsListener((v,insets)->{
            boolean typing=android.os.Build.VERSION.SDK_INT>=30?insets.isVisible(android.view.WindowInsets.Type.ime()):
                insets.getSystemWindowInsetBottom()>insets.getStableInsetBottom()+dp(80);
            controls.setVisibility(typing?View.GONE:View.VISIBLE);
            return insets;
        });
        LinearLayout section=linear(false);spaceSection=section;section.setPadding(0,wide?dp(6):0,0,dp(8));
        up=button("i_back","На уровень выше",this::goUp);up.setVisibility(View.GONE);
        section.addView(up);
        fold=button("i_down","Свернуть категории",()->{
            folded=!folded;
            if(!getSharedPreferences("settings",MODE_PRIVATE).edit().putBoolean("space_type_grid_collapsed",folded).commit())
                Toast.makeText(this,"Не удалось сохранить вид папок",Toast.LENGTH_SHORT).show();
            schedule(true,0);
        });
        LinearLayout leadArea=linear(false);spaceLead=leadArea;
        section.addView(leadArea,wide?new LinearLayout.LayoutParams(lead,WRAP):
                new LinearLayout.LayoutParams(0,WRAP,1));
        if(wide)section.addView(strip,new LinearLayout.LayoutParams(0,WRAP,1));
        leadArea.setVisibility(advanced?View.VISIBLE:View.GONE);
        heading=label("Папки",20,text);heading.setAccessibilityHeading(true);
        oneLine(heading);leadArea.addView(heading,MATCH,WRAP);
        byFolder=label("По папкам",12,text);
        byFolder.setMaxLines(1);byFolder.setEllipsize(TextUtils.TruncateAt.END);
        byFolder.setAutoSizeTextTypeUniformWithConfiguration(10,12,1,TypedValue.COMPLEX_UNIT_SP);
        byFolder.setPadding(dp(9),0,dp(9),0);
        byFolder.setCompoundDrawablePadding(dp(5));
        byFolder.setCompoundDrawables(icon("space_folder",accent,18),null,null,null);
        byFolder.setBackground(controlBackground(false,appearance.round));
        byFolder.setContentDescription("По папкам");
        action(byFolder,()->navigate(FOLDERS,false));leadArea.addView(byFolder,WRAP,dp(40));
        all=label("Все файлы",12,muted);
        all.setGravity(Gravity.CENTER);all.setPadding(dp(7),0,dp(7),0);
        all.setBackground(buttonBackground(0,14,false));
        action(all,()->navigate(ALL,home()));
        section.addView(all,WRAP,dp(46));
        categorySettings=button("i_settings","Настроить категории",this::chooseCategories);
        section.addView(categorySettings);
        createDocument=button("i_plus","Создать Markdown",()->startActivity(new Intent(this,SpaceMarkdown.class)));
        createDocument.setVisibility(View.GONE);section.addView(createDocument);
        mode=button("space_grid","Галерея",()->{showGrid=!showGrid;schedule(true,0);});
        mode.setVisibility(View.GONE);section.addView(mode);
        order=button("space_sort","Сортировка",this::chooseSort);section.addView(order);
        if(advanced)section.addView(fold);
        else{
            // Same persistent fold control, in the device strip rather than
            // an extra title row. Keep its hit box large and its drawing small.
            int hit=dp(tv?50:48),pad=dp(tv?13:14);
            fold.setLayoutParams(new LinearLayout.LayoutParams(hit,hit));
            fold.setPadding(pad,pad,pad,pad);
            fold.setBackground(buttonBackground(0,16,false));
            fold.setVisibility(View.GONE);
            strip.addView(fold);
            if(tv)fold.setOnKeyListener((v,key,e)->{
                View target=null;
                if(key==KeyEvent.KEYCODE_DPAD_LEFT)
                    target=chips.getChildCount()>0?chips.getChildAt(chips.getChildCount()-1):linkSwitch;
                else if(key==KeyEvent.KEYCODE_DPAD_UP)target=linkSwitch;
                else if(key==KeyEvent.KEYCODE_DPAD_DOWN)target=grid;
                else if(key==KeyEvent.KEYCODE_DPAD_RIGHT)return true;
                else return false;
                if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0&&target!=null)target.requestFocus();
                return true;
            });
        }
        root.addView(section);section.setVisibility(wide||advanced?View.VISIBLE:View.GONE);
        grid=new FileGrid();
        grid.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(v!=grid||r<=l)return;
            mediaPaneDp=(r-l)/getResources().getDisplayMetrics().density;
            int previous=mediaColumns;
            resolveMediaColumns();
            if(tiled&&previous!=mediaColumns)applyColumns();
            if(catalog!=null&&catalog.home&&home()&&catalog.columns!=categoryColumns())schedule(false,0);
        });
        applyColumns();
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setVerticalScrollBarEnabled(false);
        grid.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        grid.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onNothingSelected(AdapterView<?> v){highlightTile();}
            public void onItemSelected(AdapterView<?> v,View child,int index,long id){
                highlightTile();
            }
        });
        grid.setOnFocusChangeListener((v,focus)->{
            if(tv&&focus&&grid.getSelectedItemPosition()==AdapterView.INVALID_POSITION&&rows!=null&&rows.getCount()>0)grid.setSelection(0);
            highlightTile();
        });
        if(tv){
            // Search and wide horizontal device strips must not trap a real TV remote.
            // Every section action has a predictable way down into the native file grid.
            if(grid.getId()==View.NO_ID)grid.setId(View.generateViewId());
            if(all.getId()==View.NO_ID)all.setId(View.generateViewId());
            if(linkSwitch.getId()==View.NO_ID)linkSwitch.setId(View.generateViewId());
            if(fold.getId()==View.NO_ID)fold.setId(View.generateViewId());
            for(View control:new View[]{all,byFolder,filter,linkSwitch,searchButton,fold,categorySettings,createDocument,mode,order,up}){
                if(control!=null)control.setNextFocusDownId(grid.getId());
            }
            grid.setNextFocusUpId(advanced?all.getId():linkSwitch.getId()==View.NO_ID?View.NO_ID:linkSwitch.getId());
            if(connectPhone!=null){if(connectPhone.getId()==View.NO_ID)connectPhone.setId(View.generateViewId());
                search.setNextFocusDownId(connectPhone.getId());connectPhone.setNextFocusDownId(advanced?all.getId():grid.getId());}
            if(connectFiles!=null)connectFiles.setNextFocusDownId(advanced?all.getId():grid.getId());
            // On older Leanback builds EditText consumes DPAD_DOWN as a cursor
            // operation before Android applies nextFocusDownId. Do not trap a
            // physical remote in the search bar; keep horizontal editing intact.
            search.setOnKeyListener((v,key,event)->{
                if(key!=KeyEvent.KEYCODE_DPAD_DOWN)return false;
                if(event.getAction()==KeyEvent.ACTION_DOWN){
                    hideKeyboard();
                    View target=connectPhone.isShown()?connectPhone:connectFiles.isShown()?connectFiles:advanced?all:grid;
                    target.requestFocus();
                }
                return true;
            });
        }
        grid.setOnItemClickListener((parent,v,index,id)->{
            if(v instanceof TileRow&&grid.isInTouchMode())return;
            if(chosen.isEmpty())open(index,false);else toggleSelection(index);
        });
        grid.setOnItemLongClickListener((parent,v,index,id)->{
            if(resetScroll||index<0||index>=rows.getCount())return false;
            Block block=catalog.block(index);
            if(block.group!=null&&grid.touching)grid.startRange(index);
            else if(chosen.isEmpty()&&block.group!=null)toggleSelection(index);
            else open(index,true);
            return true;
        });
        grid.setOnKeyListener((v,key,e)->{
            int index=grid.getSelectedItemPosition();
            if(resetScroll||catalog==null||index<0||index>=rows.getCount())return false;
            Block block=catalog.block(index);
            // The whole home category grid is one adapter item. Its logical
            // inner rows own all four directions before GridView's outer UP.
            if(tv&&catalog.home&&block.tiles!=null&&tvCategoryKey(index,block,key,e))return true;
            if(tv&&!chosen.isEmpty()&&block.group!=null&&selectionBar.isShown()){
                int offset=index-block.start,cols=Math.max(1,grid.getNumColumns());
                boolean leftEdge=!tiled||offset%cols==0;
                boolean rightEdge=!tiled||offset%cols==cols-1||offset+1==block.group.size();
                boolean bottomEdge=offset/cols==(block.group.size()-1)/cols;
                View target=null;
                if(key==KeyEvent.KEYCODE_DPAD_LEFT&&leftEdge)target=cancelSelected;
                else if(key==KeyEvent.KEYCODE_MENU||key==KeyEvent.KEYCODE_DPAD_RIGHT&&rightEdge||
                        key==KeyEvent.KEYCODE_DPAD_DOWN&&bottomEdge)target=removeSelected;
                if(target!=null){
                    if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0)
                        focusSelectionToolbar(index,target);
                    return true;
                }
                // During multi-selection, do not accidentally leave the file
                // run for an unrelated category or header at its upper edge.
                if(key==KeyEvent.KEYCODE_DPAD_UP&&offset<cols)return true;
            }
            // Only the top-level native file row can now exit upward. Home
            // cards handle their own physical row boundaries above.
            if(tv&&!advanced&&key==KeyEvent.KEYCODE_DPAD_UP&&index==0){
                if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){
                    (home()&&fold.isShown()?fold:linkSwitch).requestFocus();
                }
                return true;
            }
            if(key==KeyEvent.KEYCODE_MENU){
                if(e.getAction()==KeyEvent.ACTION_UP)open(index,true);
            }else if(catalog.home&&block.tiles!=null){
                int dx=key==KeyEvent.KEYCODE_DPAD_RIGHT?1:key==KeyEvent.KEYCODE_DPAD_LEFT?-1:0;
                int dy=key==KeyEvent.KEYCODE_DPAD_DOWN?1:key==KeyEvent.KEYCODE_DPAD_UP?-1:0;
                if(dx==0&&dy==0)return false;
                int next=SpaceUiCatalog.categoryMove(slot,block.tiles.length,catalog.columns,dx,dy);
                if(next<0)return false;
                if(e.getAction()==KeyEvent.ACTION_DOWN){slot=next;highlightTile();}
            }else if(block.tiles!=null&&(key==KeyEvent.KEYCODE_DPAD_RIGHT||key==KeyEvent.KEYCODE_DPAD_LEFT)){
                int next=slot+(key==KeyEvent.KEYCODE_DPAD_RIGHT?1:-1);
                if(next<0||next>=block.tiles.length)return false;
                if(e.getAction()==KeyEvent.ACTION_DOWN){slot=next;highlightTile();}
            }else return false;
            return true;
        });
        LinearLayout split=linear(false), listPane=linear(true);
        split.setGravity(Gravity.TOP);split.addView(listPane,new LinearLayout.LayoutParams(0,MATCH,1));
        root.addView(split,new LinearLayout.LayoutParams(MATCH,0,1));
        listPane.addView(grid,new LinearLayout.LayoutParams(MATCH,0,1));
        empty=new ScrollView(this);empty.setFocusable(false);empty.setFillViewport(true);
        LinearLayout emptyBody=linear(true);
        emptyBody.setGravity(Gravity.CENTER);emptyBody.setPadding(dp(12),dp(24),dp(12),dp(16));
        emptyTitle=label("Открываем каталог…",18,text);emptyTitle.setGravity(Gravity.CENTER);
        emptyBody.addView(emptyTitle);
        emptyDescription=label("",15,muted);emptyDescription.setGravity(Gravity.CENTER);
        emptyDescription.setPadding(0,dp(10),0,dp(16));emptyDescription.setMaxWidth(dp(420));
        emptyBody.addView(emptyDescription);
        emptyAction=prompt("Мои устройства",true);
        emptySecondary=prompt("",false);
        emptyBody.addView(emptyAction,WRAP,WRAP);
        emptyBody.addView(emptySecondary,WRAP,WRAP);empty.addView(emptyBody);
        listPane.addView(empty,new LinearLayout.LayoutParams(MATCH,0,1));
        grid.setEmptyView(empty);grid.setAdapter(rows);
        addSelectionBar(root,config);
        updateControls();
        focusedPair=false;
        LinearLayout shell=deviceKind==0?root:Emerald.shell(this,root,2,colors,this::routeFromSpace);
        setContentView(shell);
        if(catalog!=null&&catalog.count()==0)updateEmpty("",false);
        if(tv){View selectedTab=shell.findViewWithTag("emerald.nav.2");
            View nav=shell.findViewWithTag("emerald.routes");
            if(nav instanceof ViewGroup){
                ViewGroup group=(ViewGroup)nav;
                for(int i=0;i<group.getChildCount();i++){
                    View tab=group.getChildAt(i);
                    if(tab.getId()==View.NO_ID)tab.setId(View.generateViewId());
                    tab.setNextFocusDownId(linkSwitch.getId());
                    tab.setOnKeyListener((v,key,e)->{
                        if(key!=KeyEvent.KEYCODE_DPAD_DOWN)return false;
                        if(e.getAction()==KeyEvent.ACTION_DOWN)linkSwitch.requestFocus();
                        return true;
                    });
                }
            }
            if(selectedTab!=null){
                linkSwitch.setNextFocusUpId(selectedTab.getId());
                selectedTab.requestFocus();
            }
        }
    }

    private void addSelectionBar(LinearLayout root,Configuration config){
        // Keep the bar in normal layout flow below the flexible list.
        selectionBar=linear(false);
        selectionBar.setBackground(shape(card,20,0,0));
        selectionBar.setPadding(dp(4),dp(5),dp(4),dp(5));
        cancelSelected=button("space_clear","Отменить выбор",this::cancelSelection);
        selectionBar.addView(cancelSelected);
        chosenCount=label("",17,text);
        chosenCount.setGravity(Gravity.CENTER);
        chosenCount.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        selectionBar.addView(chosenCount,new LinearLayout.LayoutParams(0,dp(46),1));
        removeSelected=button("i_trash","В корзину",()->removeChosen());
        selectionBar.addView(removeSelected);
        if(tv){
            cancelSelected.setId(View.generateViewId());removeSelected.setId(View.generateViewId());
            cancelSelected.setNextFocusRightId(removeSelected.getId());
            removeSelected.setNextFocusLeftId(cancelSelected.getId());
            cancelSelected.setOnKeyListener(this::selectionToolbarKey);
            removeSelected.setOnKeyListener(this::selectionToolbarKey);
        }
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(tv?186:158),WRAP);
        lp.gravity=Gravity.END;
        lp.setMargins(0,dp(6),0,dp(tv?0:8));
        root.addView(selectionBar,lp);
    }

    private boolean home(){return category==ALL&&!allFiles&&search.getText().toString().trim().isEmpty();}
    private Set<String> hiddenTypes(){
        return getSharedPreferences("settings",MODE_PRIVATE).getStringSet(HIDDEN_TYPES,Collections.emptySet());
    }
    private void chooseCategories(){
        Set<String> hidden=hiddenTypes();
        String[] labels=new String[TYPES.length];
        boolean[] checked=new boolean[TYPES.length];
        for(int i=0;i<TYPES.length;i++){
            labels[i]=TITLES[TYPES[i]];
            checked[i]=!hidden.contains(String.valueOf(TYPES[i]));
        }
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Категории на этом устройстве")
            .setMultiChoiceItems(labels,checked,(d,i,on)->{
                checked[i]=on;
                ((AlertDialog)d).getButton(AlertDialog.BUTTON_NEUTRAL).setText(toggleLabel(checked));
            })
            .setNeutralButton(toggleLabel(checked),null)
            .setNegativeButton("Отмена",null)
            .setPositiveButton("Готово",(d,w)->{
                Set<String> off=new HashSet<>();
                for(int i=0;i<TYPES.length;i++)if(!checked[i])off.add(String.valueOf(TYPES[i]));
                getSharedPreferences("settings",MODE_PRIVATE).edit().putStringSet(HIDDEN_TYPES,off).apply();
                schedule(true,0);
            }).show();
        Button toggle=dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        toggle.setOnClickListener(v->{
            boolean show=hasUnchecked(checked);
            Arrays.fill(checked,show);
            for(int i=0;i<checked.length;i++)dialog.getListView().setItemChecked(i,show);
            toggle.setText(toggleLabel(checked));
        });
    }
    private static boolean hasUnchecked(boolean[] checked){
        for(boolean value:checked)if(!value)return true;
        return false;
    }
    private static String toggleLabel(boolean[] checked){return hasUnchecked(checked)?"Показать все":"Скрыть все";}
    private void applyColumns(){
        grid.setHorizontalSpacing(tiled?dp(3):0);
        grid.setVerticalSpacing(tiled?dp(3):category==FOLDERS?dp(10):0);
        grid.setColumnWidth(dp(1));
        grid.setNumColumns(tiled?mediaColumns:1);
    }
    private boolean tvCategoryKey(int index,Block block,int key,KeyEvent e){
        int dx=key==KeyEvent.KEYCODE_DPAD_RIGHT?1:key==KeyEvent.KEYCODE_DPAD_LEFT?-1:0;
        int dy=key==KeyEvent.KEYCODE_DPAD_DOWN?1:key==KeyEvent.KEYCODE_DPAD_UP?-1:0;
        if(dx==0&&dy==0)return false;
        int next=SpaceUiCatalog.categoryMove(slot,block.tiles.length,catalog.columns,dx,dy);
        if(next>=0){
            if(e.getAction()==KeyEvent.ACTION_DOWN){
                slot=next;highlightTile();
                int visible=index-grid.getFirstVisiblePosition();
                if(visible>=0&&visible<grid.getChildCount()&&grid.getChildAt(visible) instanceof TileRow){
                    TileRow row=(TileRow)grid.getChildAt(visible);
                    if(slot<row.cards.size()){
                        View card=row.cards.get(slot);
                        card.requestRectangleOnScreen(new android.graphics.Rect(0,0,card.getWidth(),card.getHeight()),false);
                    }
                }
            }
            return true;
        }
        // Keep horizontal row edges in the inner grid. Only a fresh press on
        // a real outer vertical boundary may transfer focus to a different
        // widget, so held keys cannot bounce between controls and the grid.
        if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){
            if(dy<0){
                (fold.isShown()?fold:advanced&&all.isShown()?all:linkSwitch).requestFocus();
            }else if(dy>0&&index+1<rows.getCount()){
                grid.setSelection(index+1);
            }
        }
        return true;
    }
    private void highlightTile(){
        int index=grid.getSelectedItemPosition();
        boolean header=index>=0&&index<rows.getCount()&&catalog.block(index).tiles!=null;
        if(header)slot=Math.min(slot,catalog.block(index).tiles.length-1);
        for(int i=0;i<grid.getChildCount();i++){
            View child=grid.getChildAt(i);
            if(child instanceof TileRow)((TileRow)child).highlight();
            else if(child instanceof Cell)((Cell)child).highlight(grid.getFirstVisiblePosition()+i);
        }
    }
    private boolean current(Tile tile){
        if(resetScroll||tile.row>=rows.getCount())return false;
        Tile[] tiles=catalog.block(tile.row).tiles;
        return tiles!=null&&tile.column<tiles.length&&tiles[tile.column]==tile;
    }
    private int tvHomeCategoryType=-1;
    private void navigate(int target,boolean showAll){
        boolean returning=tv&&target==ALL&&!showAll&&(category!=ALL||allFiles)&&tvHomeCategoryType>=0;
        owner=directory=null;category=target;allFiles=showAll;
        if(searchOpen)changeSearch(false);else if(search.length()>0)search.setText("");
        hideKeyboard();schedule(true,0);
        // Keep the actual activated card, not only its old column number,
        // when TV Back returns from a category to the home category grid.
        if(returning){
            if(catalog!=null)for(int i=0;i<catalog.types.length;i++){
                if(catalog.types[i]==tvHomeCategoryType){slot=i;break;}
            }
            tvHomeCategoryType=-1;
        }
    }
    private void goUp(){
        if(directory==null)return;
        int slash=directory.lastIndexOf('/');
        if(slash<0)directory=owner=null;
        else directory=directory.substring(0,slash);
        schedule(true,0);
    }
    @Override public void onBackPressed(){
        if(!chosen.isEmpty())cancelSelection();
        else if(searchOpen){changeSearch(false);}
        else if(directory!=null)goUp();
        else if(category!=ALL||allFiles)navigate(ALL,false);
        else if(getCallingActivity()!=null&&getIntent().getBooleanExtra("emerald.root",false)){
            setResult(RESULT_OK,new Intent().putExtra("emerald.exit",true));finish();
        }else super.onBackPressed();
    }
    private void chooseStatus(){
        new AlertDialog.Builder(this).setTitle("Доступность файлов")
            .setSingleChoiceItems(STATUS,status,(d,index)->{
                d.dismiss();status=index;device=owner=directory=null;
                if(status==SAVED&&home())allFiles=true;
                schedule(true,0);
            }).setNegativeButton("Отмена",null).show();
    }
    private boolean canChooseColumns(){
        return gallery()&&SpaceUiCatalog.phoneMediaColumns(smallestWidthDp,tv);
    }
    private void resolveMediaColumns(){
        mediaColumns=SpaceUiCatalog.mediaColumns(smallestWidthDp,mediaPaneDp,tv,phoneColumns);
    }
    private void chooseSort(){
        AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle("Сортировка")
            .setSingleChoiceItems(SORT,sort,(d,index)->{
                d.dismiss();sort=index;
                getSharedPreferences("settings",MODE_PRIVATE).edit().putInt("space-sort-order",sort).apply();
                schedule(true,0);
            })
            .setNegativeButton("Отмена",null);
        if(canChooseColumns())dialog.setNeutralButton("Колонки",(d,which)->chooseColumns());
        dialog.show();
    }
    private void chooseColumns(){
        if(!canChooseColumns())return;
        new AlertDialog.Builder(this).setTitle("Колонки в галерее")
            .setSingleChoiceItems(PHONE_COLUMN_LABELS,phoneColumns>=2&&phoneColumns<=4?phoneColumns-1:0,(d,index)->{
                d.dismiss();
                if(!canChooseColumns())return;
                phoneColumns=index==0?0:index+1;
                getSharedPreferences("settings",MODE_PRIVATE).edit().putInt(PHONE_COLUMNS,phoneColumns).apply();
                int previous=mediaColumns;
                resolveMediaColumns();
                if(tiled&&mediaColumns!=previous){
                    int first=grid.getFirstVisiblePosition();
                    grid.endGesture();
                    applyColumns();
                    if(first>=0&&first<rows.getCount())grid.setSelection(first);
                }
            }).setNegativeButton("Отмена",null).show();
    }
    private void addChip(String id){
        TextView t=label(id==null?(status==0?"Все":STATUS[status]):names.get(id),12,text);
        oneLine(t);
        t.setTag(id);
        if(tv)t.setId(View.generateViewId());
        t.setMaxWidth(dp(185));t.setGravity(Gravity.CENTER);
        t.setPadding(dp(compact?10:13),0,dp(compact?10:13),0);
        if(id!=null){
            boolean own=id.equals(hub.self()),live=!own&&hub.online(id),check=hub.checking()&&!live;
            boolean enabled=hub.enabled(),light=Color.luminance(bg)>.5;
            int color=live?(light?0xff167441:0xff8ad6aa):
                own&&enabled||check?muted:(light?0xffa23232:0xfff28a8a);
            Drawable dot=shape(color,9,0,0);
            dot.setBounds(0,0,dp(7),dp(7));t.setCompoundDrawables(dot,null,null,null);
            t.setCompoundDrawablePadding(dp(6));
            t.setContentDescription(names.get(id)+", "+(own?(enabled?"Связь включена":"Связь отключена"):
                live?STATUS[1]:check?"Проверка связи":STATUS[2]));
        }
        action(t,()->{
            device=id;owner=directory=null;
            hideKeyboard();schedule(true,0);
        });
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(WRAP,dp(36));lp.rightMargin=dp(8);
        chips.addView(t,lp);
    }
    private int shownStatus=-1;
    private void updateChips(Map<String,String> labels,Set<String> live){
        labels=new LinkedHashMap<>(hub.linkedDevices());
        Set<String> current=new HashSet<>();
        for(String id:labels.keySet())if(hub.online(id))current.add(id);
        live=current;
        boolean checking=hub.checking(),exchange=hub.enabled();
        if(!names.equals(labels)||!online.equals(live)||shownStatus!=status||checking!=shownChecking||exchange!=shownExchange){
            View previous=chips.findFocus();boolean focused=previous!=null;Object previousTag=focused?previous.getTag():null;
            shownChecking=checking;shownExchange=exchange;
            names=labels;online=live;
            shownStatus=status;
            chips.removeAllViews();
            addChip(null);
            for(String id:names.keySet())if((status!=SAVED||!id.equals(hub.self()))
                    &&(acceptsDevice(status,online.contains(id))||id.equals(device)))addChip(id);
            if(focused){
                View target=chips.getChildAt(0);
                for(int i=0;i<chips.getChildCount();i++)if(Objects.equals(previousTag,chips.getChildAt(i).getTag()))target=chips.getChildAt(i);
                target.requestFocus();
            }
        }
        for(int i=0;i<chips.getChildCount();i++){
            TextView t=(TextView)chips.getChildAt(i);
            boolean on=Objects.equals(t.getTag(),device);
            t.setSelected(on);t.setTextColor(on?appearance.selectedInk:text);
            t.setBackground(controlBackground(on,16));
            if(tv&&grid!=null){
                t.setNextFocusUpId(linkSwitch.getId());
                t.setNextFocusDownId(grid.getId());
            }
        }
        if(tv&&grid!=null&&chips.getChildCount()>0){
            linkSwitch.setNextFocusDownId(chips.getChildAt(0).getId());
            updateHomeFoldFocus();
        }
    }
    private void updateHomeFoldFocus(){
        if(!tv||advanced||grid==null||fold==null)return;
        boolean shown=home()&&fold.getVisibility()==View.VISIBLE;
        if(chips!=null){
            for(int i=0;i<chips.getChildCount();i++){
                View chip=chips.getChildAt(i);
                boolean last=i==chips.getChildCount()-1;
                chip.setNextFocusDownId(grid.getId());
                chip.setNextFocusRightId(last&&shown?fold.getId():View.NO_ID);
                // Only the last chip transfers to the sibling fold. All
                // internal horizontal scrolling remains owned by the strip.
                chip.setOnKeyListener(last&&shown?(v,key,e)->{
                    if(key!=KeyEvent.KEYCODE_DPAD_RIGHT||!fold.isShown())return false;
                    if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0)fold.requestFocus();
                    return true;
                }:null);
            }
            fold.setNextFocusLeftId(chips.getChildCount()>0?chips.getChildAt(chips.getChildCount()-1).getId():linkSwitch.getId());
        }
        fold.setNextFocusUpId(linkSwitch.getId());
        fold.setNextFocusDownId(grid.getId());
        grid.setNextFocusUpId(shown?fold.getId():linkSwitch.getId());
    }
    private boolean gallery(){return category==PHOTO||category==VIDEO;}
    private static String key(SpaceFile f){return SpaceUiCatalog.versionKey(f);}
    // GridView still owns normal scrolling, fling, accessibility and long-press timing.
    // Once range selection begins, never feed its UP back to the click handler.
    private final class FileGrid extends SpaceGridLayout {
        boolean touching, selecting, cancelled, scrolling;
        int anchor,last;
        float px,py;
        SpaceUiCatalog frozen;
        final Map<String,SpaceFile> before=new LinkedHashMap<>();
        boolean warned;
        FileGrid(){
            super(SpaceActivity.this);
            setOnScrollListener(new OnScrollListener(){
                public void onScroll(AbsListView view,int first,int count,int total){}
                public void onScrollStateChanged(AbsListView view,int state){
                    scrolling=state!=SCROLL_STATE_IDLE;
                    if(!scrolling)resumeRefresh();
                }
            });
        }
        void resumeRefresh(){
            if(deferredCatalog&&grid==this&&!touching&&!scrolling){
                deferredCatalog=false;schedule(false,0);
            }
        }
        void startRange(int index){
            if(!touching||selecting||resetScroll)return;
            if(chosen.isEmpty())selectionSession=hub.session();
            selecting=true;frozen=catalog;anchor=index;last=-1;
            before.clear();before.putAll(chosen);warned=false;
            hideKeyboard();requestDisallowInterceptTouchEvent(true);
            extend(index);
        }
        void extend(int to){
            if(to==last||to<0||to>=frozen.count())return;
            Block block=frozen.block(anchor);
            if(block!=frozen.block(to))return;
            last=to;
            boolean limited=SpaceUiCatalog.selectRange(block.group,anchor-block.start,to-block.start,before,chosen);
            if(limited&&!warned){
                warned=true;
                Toast.makeText(SpaceActivity.this,"Можно выбрать до 100 файлов",Toast.LENGTH_SHORT).show();
            }
            paintSelection();
        }
        void drag(){
            removeCallbacks(scrollEdge);
            if(!selecting||catalog!=frozen||getChildCount()==0)return;
            int x=Math.max(0,Math.min(getWidth()-1,(int)px)),y=Math.max(0,Math.min(getHeight()-1,(int)py));
            int position=pointToPosition(x,y);
            if(position<0){
                // Bridge gutters and the empty tail of a partial last row.
                int best=Integer.MAX_VALUE;
                for(int i=0;i<getChildCount();i++){
                    View v=getChildAt(i);
                    if(!(v instanceof Cell))continue;
                    int dist=Math.max(0,Math.max(v.getTop()-y,y-v.getBottom()))*getWidth()
                            +Math.max(0,Math.max(v.getLeft()-x,x-v.getRight()));
                    if(dist<best){best=dist;position=getFirstVisiblePosition()+i;}
                }
            }
            if(position>=0)extend(Math.max(frozen.block(anchor).start,position));
            int edge=Math.min(dp(54),getHeight()/4);
            float overshoot=py<edge?py-edge:py>getHeight()-edge?py-getHeight()+edge:0;
            if(overshoot!=0&&canScrollVertically(overshoot<0?-1:1)){
                step=(overshoot<0?-1:1)*Math.max(dp(2),Math.min(dp(14),Math.round(Math.abs(overshoot)*.30f)));
                postOnAnimation(scrollEdge);
            }
        }
        int step;
        final Runnable scrollEdge=()->{
            if(selecting&&catalog==frozen&&isAttachedToWindow()){
                scrollListBy(step);
                drag();
            }
        };
        void endGesture(){
            removeCallbacks(scrollEdge);
            if(selecting)requestDisallowInterceptTouchEvent(false);
            touching=selecting=cancelled=false;
            before.clear();frozen=null;
            resumeRefresh();
        }
        @Override public boolean dispatchTouchEvent(MotionEvent event){
            int a=event.getActionMasked();
            if(a==MotionEvent.ACTION_DOWN){endGesture();touching=true;}
            px=event.getX();py=event.getY();
            boolean finish=a==MotionEvent.ACTION_CANCEL||a==MotionEvent.ACTION_UP;
            if(selecting){
                if(!cancelled){
                    MotionEvent cancel=MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);cancel.recycle();cancelled=true;
                }
                if(a==MotionEvent.ACTION_MOVE&&event.getPointerCount()==1)drag();
                if(finish||event.getPointerCount()>1)endGesture();
                return true;
            }
            boolean result=super.dispatchTouchEvent(event);
            if(finish||!result)endGesture();
            return result;
        }
    }
    private void updateSelectionBar(){
        boolean bin=shownBin=hub.binEnabled();
        trash.setVisibility(bin&&chosen.isEmpty()&&hub.hasTrash()?View.VISIBLE:View.GONE);
        String removeLabel=bin?"В корзину":"Удалить";
        removeSelected.setTooltipText(removeLabel);
        removeSelected.setContentDescription(removeLabel);
        removeSelected.setColorFilter(bin?text:Color.luminance(bg)>.5?0xff963f2f:0xffeba68e);
        selectionBar.setVisibility(chosen.isEmpty()?View.GONE:View.VISIBLE);
        chosenCount.setText(String.valueOf(chosen.size()));
        chosenCount.setContentDescription("Выбрано файлов · "+chosen.size());
    }
    private void paintSelection(){
        updateSelectionBar();
        for(int i=0;i<grid.getChildCount();i++){
            View child=grid.getChildAt(i);
            if(child instanceof Cell)((Cell)child).mark();
        }
    }
    private void focusSelectionToolbar(int position,View target){
        if(!tv||chosen.isEmpty()||position<0||position>=rows.getCount()||!target.isShown())return;
        Object item=rows.getItem(position);
        if(!(item instanceof SpaceFile))return;
        selectionReturnPosition=position;selectionReturnKey=key((SpaceFile)item);
        target.requestFocus(); // Focus only. OK still invokes the existing permission/confirmation flow.
    }
    private boolean selectionToolbarKey(View view,int code,KeyEvent e){
        if(!tv||chosen.isEmpty())return false;
        int direction=0;
        if(code==KeyEvent.KEYCODE_DPAD_UP||code==KeyEvent.KEYCODE_MENU||
                code==KeyEvent.KEYCODE_DPAD_LEFT&&view==cancelSelected||
                code==KeyEvent.KEYCODE_DPAD_RIGHT&&view==removeSelected)direction=1;
        else if(code==KeyEvent.KEYCODE_DPAD_LEFT&&view==removeSelected)direction=2;
        else if(code==KeyEvent.KEYCODE_DPAD_RIGHT&&view==cancelSelected)direction=3;
        else if(code==KeyEvent.KEYCODE_DPAD_DOWN)return true;
        else return false;
        if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){
            if(direction==1)returnSelectionFocus();
            else if(direction==2)cancelSelected.requestFocus();
            else removeSelected.requestFocus();
        }
        return true;
    }
    private void returnSelectionFocus(){
        if(grid==null||rows.getCount()==0){if(linkSwitch!=null)linkSwitch.requestFocus();return;}
        int total=rows.getCount(),position=Math.max(0,Math.min(selectionReturnPosition,total-1));
        Object current=rows.getItem(position);
        if(selectionReturnKey!=null&&(!(current instanceof SpaceFile)||!selectionReturnKey.equals(key((SpaceFile)current)))){
            // Catalog changes can move a row. Restore by full file-version identity,
            // never by matching its displayed filename on another device.
            for(int i=0;i<catalog.files.size();i++)if(selectionReturnKey.equals(key(catalog.files.get(i)))){
                position=total-catalog.files.size()+i;break;
            }
        }
        grid.requestFocus();grid.setSelection(position);highlightTile();
    }
    private void cancelSelection(){
        if(chosen.isEmpty())return;
        boolean focused=selectionBar.hasFocus();
        chosen.clear();paintSelection();
        if(focused){if(tv)returnSelectionFocus();else grid.requestFocus();}
        selectionReturnKey=null;selectionReturnPosition=-1;
    }
    private void toggleSelection(int index){
        if(resetScroll||index<0||index>=rows.getCount())return;
        Object item=rows.getItem(index);
        if(!(item instanceof SpaceFile)){open(index,false);return;}
        hideKeyboard();
        SpaceFile f=(SpaceFile)item;
        if(chosen.isEmpty())selectionSession=hub.session();
        if(chosen.remove(key(f))==null){
            if(chosen.size()>=SpaceUiCatalog.SELECTION_LIMIT){
                Toast.makeText(this,"Можно выбрать до 100 файлов",Toast.LENGTH_SHORT).show();
                return;
            }
            chosen.put(key(f),f);
        }
        paintSelection();
    }
    private void removeChosen(){
        if(chosen.isEmpty()||selectionSession!=hub.session()||shownBin!=hub.binEnabled()){cancelSelection();return;}
        List<SpaceFile> files=new ArrayList<>(chosen.size());
        for(SpaceFile selectedFile:chosen.values()){
            if(selectedFile.cloud!=null){
                Toast.makeText(this,"Облачные файлы доступны только для чтения.",Toast.LENGTH_SHORT).show();
                return;
            }
            SpaceFile current=hub.lookup(selectedFile.device,selectedFile.id);
            if(current==null||!hub.online(current.device)||hub.hidden(current)||!key(current).equals(key(selectedFile))||
                    current.size!=selectedFile.size||!java.util.Objects.equals(current.uri,selectedFile.uri)){
                Toast.makeText(this,"Один из файлов недоступен. Проверьте выбор.",Toast.LENGTH_SHORT).show();
                return;
            }
            files.add(current);
        }
        SpaceRemoval.show(this,files);
        cancelSelection();
    }
    private void updateControls(){
        renderLink();updateSelectionBar();
        updateChips(names,online);
        filter.setColorFilter(status==0?muted:accent);
        filter.setContentDescription("Фильтр по статусу. "+STATUS[status]);
        String sortLabel=canChooseColumns()?"Сортировка и колонки":"Сортировка";
        order.setContentDescription(sortLabel+". "+SORT[sort]);
        order.setTooltipText(sortLabel);order.setColorFilter(sort==0?muted:accent);
        boolean inFolder=directory!=null;
        boolean categories=home()&&catalog!=null&&catalog.home&&!catalog.noSources&&
                catalog.counts[FOLDERS]>0&&catalog.types.length>0;
        spaceLead.setVisibility(advanced||!home()?View.VISIBLE:View.GONE);
        spaceSection.setVisibility(wideSpace||advanced||!home()?View.VISIBLE:View.GONE);
        String title=home()?"Папки":TITLES[category];
        fold.setVisibility(categories?View.VISIBLE:View.GONE);
        fold.setImageDrawable(icon("i_down",accent,advanced?(tv?30:28):(tv?22:20)));fold.setRotation(folded?0:180);
        fold.setTag("space.home.fold");
        fold.setContentDescription(folded?"Показать категории":"Свернуть категории");
        fold.setTooltipText(fold.getContentDescription());
        categorySettings.setVisibility(advanced&&home()?View.VISIBLE:View.GONE);
        order.setVisibility(home()?View.GONE:View.VISIBLE);
        boolean hasSources=catalog!=null&&!catalog.noSources;
        boolean offerPair=tv&&hub.code().isEmpty();
        connectPhone.setVisibility(hasSources&&offerPair?View.VISIBLE:View.GONE);
        connectFiles.setVisibility(hasSources&&needsFiles?View.VISIBLE:View.GONE);
        readNotice.setVisibility(connectFiles.getVisibility());
        if(inFolder)title=directory.isEmpty()?"Корневая папка":directory;
        up.setVisibility(inFolder?View.VISIBLE:View.GONE);
        heading.setVisibility(!home()?View.VISIBLE:View.GONE);
        byFolder.setVisibility(advanced&&home()?View.VISIBLE:View.GONE);
        heading.setText(category==ALL&&!home()&&search.length()>0?"Результаты":title);
        heading.setEllipsize(inFolder?TextUtils.TruncateAt.START:TextUtils.TruncateAt.END);
        heading.setTooltipText(title);
        all.setText(home()?"Все файлы":"Категории");all.setVisibility(advanced?View.VISIBLE:View.GONE);
        createDocument.setVisibility(category==MARKDOWN||category==DOCUMENT?View.VISIBLE:View.GONE);
        mode.setVisibility(gallery()?View.VISIBLE:View.GONE);
        mode.setImageDrawable(icon(showGrid?"space_list":"space_grid",muted,22));
        mode.setContentDescription(showGrid?"Показать списком":"Показать галерею");
        mode.setTooltipText(mode.getContentDescription());
        search.setHint(category!=ALL?"Поиск в категории":owner==null&&device==null&&status==0?"Поиск на всех устройствах":"Поиск файлов");
        updateHomeFoldFocus();
    }
    private void updateEmpty(String message,boolean error){
        if(!error&&catalog!=null&&catalog.noSources&&status==SAVED){
            emptyTitle.setText("Нет загруженных файлов");
            emptyDescription.setText("Нажмите «Скачать» рядом с файлом.");
            emptyAction.setVisibility(View.VISIBLE);
            emptyAction.setText("Все файлы");
            action(emptyAction,()->{device=null;status=0;navigate(ALL,true);});
            emptySecondary.setVisibility(View.GONE);
            return;
        }
        if(!error&&catalog!=null&&catalog.noSources){
            boolean unpaired=hub.code().isEmpty(),qr=unpaired&&tv;
            emptyTitle.setText(qr?"Подключите телефон":"Здесь появятся ваши файлы");
            String read="Android не разрешил читать общие файлы. После разрешения они появятся здесь автоматически.";
            emptyDescription.setText(qr?"Подключите телефон и ТВ к одной сети Wi-Fi. Сканируйте QR-код на ТВ с телефона."+
                    (needsFiles?"\n\n"+read:""):needsFiles?read:
                    TextUtils.isEmpty(message)?"Подключите другое устройство, чтобы видеть его файлы.":message);
            emptyAction.setVisibility(View.VISIBLE);
            emptyAction.setText(qr?"Подключить с телефона":needsFiles?"Разрешить доступ к файлам":"Мои устройства");
            action(emptyAction,qr?this::pair:needsFiles?this::requestFiles:this::settings);
            if(qr&&needsFiles){
                emptySecondary.setText("Разрешить доступ к файлам");
                action(emptySecondary,this::requestFiles);
                emptySecondary.setVisibility(View.VISIBLE);
            }else if(unpaired&&!tv){
                emptySecondary.setText("Сканировать QR");
                action(emptySecondary,()->{hideKeyboard();SpacePair.scan(this);});
                emptySecondary.setVisibility(View.VISIBLE);
            }else emptySecondary.setVisibility(View.GONE);
            if(qr&&!focusedPair){
                TextView button=emptyAction;
                button.post(()->{
                    if(active&&button.isShown()&&hub.code().isEmpty())focusedPair=button.requestFocusFromTouch();
                });
            }
            return;
        }
        emptySecondary.setVisibility(View.GONE);
        if(!error&&catalog!=null&&catalog.home&&!catalog.noSources&&folded&&catalog.types.length>0){
            emptyTitle.setText("Нет недавних файлов");
            emptyDescription.setText("");emptyAction.setVisibility(View.GONE);
            return;
        }
        if(advanced&&!error&&catalog!=null&&catalog.home&&!catalog.noSources&&catalog.types.length==0){
            emptyTitle.setText("Все категории скрыты");
            emptyDescription.setText("Файлы доступны через поиск и кнопку «Все файлы».");
            emptyAction.setVisibility(View.VISIBLE);
            emptyAction.setText("Настроить категории");
            action(emptyAction,this::chooseCategories);
            return;
        }
        if(!advanced&&!error){
            emptyTitle.setText(home()?"Нет файлов":"Нет файлов в категории");
            emptyDescription.setText("");emptyAction.setVisibility(View.GONE);
            return;
        }
        emptyTitle.setText(error?"Каталог недоступен":"Ничего не найдено");
        emptyDescription.setText(error?"Не удалось прочитать список файлов. Попробуйте ещё раз.":
                "Измените запрос или выберите другое устройство.");
        emptyAction.setVisibility(View.VISIBLE);
        emptyAction.setText(error?"Повторить":"Сбросить фильтры");
        action(emptyAction,()->{
            if(error){hub.refresh();schedule(true,0);}
            else{device=null;status=0;navigate(ALL,false);}
        });
    }

    // Batch network notifications. A burst must not starve the first render of a large library.
    private boolean anotherPass;
    private void schedule(boolean userInput,int delay){
        if(!active)return;
        if(!userInput&&grid!=null&&(grid.touching||grid.scrolling)){deferredCatalog=true;return;}
        deferredCatalog=false;
        if(userInput&&grid!=null)grid.endGesture();
        if(!userInput&&(rebuildQueued||pending!=null)){
            anotherPass=true;return;
        }
        main.removeCallbacks(rebuild);rebuildQueued=false;
        ++generation;
        if(pending!=null){pending.cancel(true);pending=null;}
        resetScroll|=userInput;
        if(userInput){cancelSelection();restorePosition=-1;slot=0;updateControls();}
        rebuildQueued=main.postDelayed(rebuild,delay);
    }
    private void buildCatalog(){
        if(!active)return;
        anotherPass=false;
        final int request=generation,cat=home()?HOME:category,availability=status,sorting=sort;
        final String id=device,folder=directory,source=owner,query=search.getText().toString();
        final boolean oneRow=folded;
        final int width=columns;
        final int[] visible=cat==HOME?visibleTypes(hiddenTypes()):TYPES;
        final int count=cat==HOME?categoryColumns():width;
        final SpaceUiCatalog previous=catalog;
        final int first=grid.getFirstVisiblePosition(),session=hub.session();
        pending=worker.submit(()->{
            try{
                Map<String,String> labels=new LinkedHashMap<>(hub.linkedDevices());
                Set<String> live=new HashSet<>();
                for(String key:labels.keySet())if(key.equals(hub.self())||hub.online(key))live.add(key);
                SpaceUiCatalog result=new SpaceUiCatalog(availability==SAVED?hub.offlineFiles():hub.files(),id,availability,cat,source,folder,query,sorting,visible,count,oneRow,!advanced);
                boolean same=result.sameRows(previous);
                int anchor=same?first:result.anchor(previous,first);
                java.time.LocalDate today=java.time.LocalDate.now();
                boolean offerFiles=SpaceAccess.needsFiles(this);
                if(Thread.currentThread().isInterrupted())return;
                String message=hub.status();
                main.post(()->{
                    if(!active||request!=generation)return;
                    pending=null;
                    if(grid.touching||grid.scrolling&&!resetScroll){deferredCatalog=true;return;}
                    if(width!=columns||cat==HOME&&count!=categoryColumns()||session!=hub.session()||
                            !same&&!resetScroll&&first!=grid.getFirstVisiblePosition()){
                        schedule(false,0);return;
                    }
                    if(id!=null&&!labels.containsKey(id)||source!=null&&!labels.containsKey(source)
                            ||id!=null&&!acceptsDevice(availability,live.contains(id))){
                        device=owner=directory=null;schedule(true,0);return;
                    }
                    boolean newMode=gallery()&&showGrid;
                    boolean connectionChanged=!online.equals(live);
                    boolean publish=!same||resetScroll||tiled!=newMode||session!=displayedSession
                            ||!today.equals(displayedDate)||!names.equals(labels)
                            ||connectionChanged&&!result.folders.isEmpty();
                    boolean controlsChanged=publish||connectionChanged||needsFiles!=offerFiles
                            ||shownBin!=hub.binEnabled()||(trash.getVisibility()==View.VISIBLE)!=
                            (hub.binEnabled()&&chosen.isEmpty()&&hub.hasTrash());
                    needsFiles=offerFiles;
                    displayedDate=today;
                    displayedSession=session;
                    int top=grid.getChildCount()==0?0:grid.getChildAt(0).getTop();
                    if(publish){
                        if(result.home&&previous!=null&&!Arrays.equals(result.types,previous.types))slot=0;
                        catalog=result;
                                    }
                    if(!result.noSources||!hub.code().isEmpty()&&!hub.cloudOnly())focusedPair=false;
                    if(controlsChanged){updateChips(labels,live);updateControls();}
                    if(selectionSession!=hub.session())cancelSelection();
                    if(!chosen.isEmpty()){
                        Set<String> recentKeys=new HashSet<>();
                        if(result.recent)for(SpaceFile f:result.files)recentKeys.add(key(f));
                        boolean removed=chosen.values().removeIf(f->(result.recent&&!recentKeys.contains(key(f)))
                                ||!currentVersion(f)
                                ||!acceptsDevice(availability,live.contains(f.device))||availability==SAVED&&!hub.cached(f));
                        if(removed){
                            updateSelectionBar();
                            Toast.makeText(this,"Недоступные файлы убраны из выбора",Toast.LENGTH_SHORT).show();
                        }
                    }
                    if(publish){
                        if(tiled!=newMode||resetScroll){tiled=newMode;applyColumns();}
                        rows.notifyDataSetChanged();
                        highlightTile();
                        if(restorePosition>=0&&result.count()>0){
                            grid.setSelection(Math.min(restorePosition,result.count()-1));restorePosition=-1;
                        }else if(resetScroll)grid.setSelection(0);
                        else if(grid.isInTouchMode()&&anchor>=0&&(first>0||top<0)){
                            grid.setSelectionFromTop(anchor,top);
                        }
                    }else{
                        // Periodic scans and transfer notifications are not a reason to
                        // clear the grid. Only visible status badges can have changed.
                        rows.refreshVisible();
                    }
                    if(android.util.Log.isLoggable("NotesSpacePerf",android.util.Log.DEBUG)){
                        grid.postOnAnimation(()->android.util.Log.d("NotesSpacePerf","unchanged="+!publish+
                                " first="+grid.getFirstVisiblePosition()+" top="+
                                (grid.getChildCount()>0?grid.getChildAt(0).getTop():0)));
                    }
                    resetScroll=false;
                    if(result.count()==0)updateEmpty(message,false);
                    if(anotherPass)schedule(false,60);
                });
            }catch(RuntimeException error){
                main.post(()->{
                    if(!active||request!=generation)return;
                    pending=null;catalog=null;cancelSelection();updateControls();rows.notifyDataSetChanged();updateEmpty("",true);
                });
            }
        });
    }

    private boolean currentVersion(SpaceFile original){
        SpaceFile now=hub.lookup(original.device,original.id);
        return now!=null&&hub.current(original)&&key(original).equals(key(now));
    }
    private static String bytes(long size){
        if(size<0)return "—";
        String[] units={"Б","КБ","МБ","ГБ","ТБ","ПБ","ЭБ"};
        int step=0;
        double n=size;
        while(n>=1024&&step<units.length-1){n/=1024;step++;}
        return (n>=100||Math.round(n*10)%10==0?String.valueOf(Math.round(n)):
                String.format(Locale.ROOT,"%.1f",n).replace('.',','))+" "+units[step];
    }
    private static String countText(int n){
        int unit=n%10;
        return n+(n%100>=11&&n%100<=14?" файлов":unit==1?" файл":unit>=2&&unit<=4?" файла":" файлов");
    }
    private static final java.time.format.DateTimeFormatter TIME=java.time.format.DateTimeFormatter.ofPattern("HH:mm");
    private static final java.time.format.DateTimeFormatter DATE=java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm");
    private static String date(long value,boolean full){
        if(value<=0)return "Дата неизвестна";
        java.time.ZonedDateTime instant=java.time.Instant.ofEpochMilli(value).atZone(java.time.ZoneId.systemDefault());
        if(!full){
            java.time.LocalDate now=java.time.LocalDate.now(instant.getZone());
            if(now.equals(instant.toLocalDate()))return "Сегодня, "+TIME.format(instant);
            if(now.minusDays(1).equals(instant.toLocalDate()))return "Вчера, "+TIME.format(instant);
        }
        return DATE.format(instant);
    }
    private String deviceName(String id){
        return names.getOrDefault(id,"Другое устройство");
    }
    private void open(int index,boolean details){
        if(resetScroll||catalog==null||index<0||index>=catalog.count())return;
        Block block=catalog.block(index);
        if(block.tiles!=null){
            openTile(block.tiles[Math.min(block.tiles.length-1,slot)],details);
            return;
        }
        hideKeyboard();
        int i=index-block.start;
        SpaceFile f=block.group.get(i);
        if(!details&&hub.available(f)){
            if(SpaceInstall.supported(f)){
                if(active&&hasWindowFocus())SpaceInstall.start(this,f);
            }else SpaceViewer.open(this,block.group,i,colors);
            return;
        }
        fileInfo(f);
    }
    private void openTile(Tile tile,boolean details){
        if(!current(tile))return;
        if(tile.heading instanceof Integer){
            if(tv&&catalog.home)tvHomeCategoryType=(Integer)tile.heading;
            navigate((Integer)tile.heading,false);
            return;
        }
        hideKeyboard();
        Folder folder=(Folder)tile.heading;
        if(!details){
            category=FOLDERS;owner=folder.device;directory=folder.path;
            schedule(true,0);return;
        }
        new AlertDialog.Builder(this).setTitle("О папке")
            .setMessage(folder.name+"\n\n"+deviceName(folder.device)+" · "+STATUS[online.contains(folder.device)?1:2]+
                "\n"+(folder.path.isEmpty()?"/":folder.path)+"\n\n"+countText(folder.count)+" · "+bytes(folder.size)+
                "\nПоследнее изменение\n"+date(folder.date,true))
            .setPositiveButton("Закрыть",null).show();
    }
    void fileInfo(SpaceFile f){
        boolean available=hub.available(f);
        String path=path(f.path);
        String msg=f.name+"\n\n"+deviceName(f.device)+" · "+hub.availability(f)+
            "\nКатегория · "+TITLES[kind(f)]+
            "\nПапка · "+(path.isEmpty()?"/":path)+"\nТип · "+(TextUtils.isEmpty(f.mime)?"Неизвестен":f.mime)+
            "\nРазмер · "+bytes(f.size)+(f.size>=1024?" ("+f.size+" Б)":"")+
            "\nИзменён · "+date(f.date,true);
        AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle("О файле").setNegativeButton("Закрыть",null);
        if(f.cloud!=null){
            msg+="\n\nТолько чтение. Оригинал на другом устройстве не изменяется.";
            if(!available)msg+="\nДля просмотра нужен интернет и действующий доступ к облаку.";
            else dialog.setPositiveButton("Скачать",(d,w)->saveCloud(f));
        }else if(!available){
            if(!f.local&&!hub.online(f.device)){
                msg+="\n\nУстройство «"+deviceName(f.device)+"» не в сети.";
            }else msg+="\n\nПроверьте доступ и дождитесь обновления списка.";
            dialog.setPositiveButton("Обновить",(d,w)->hub.refresh());
        }else if(!f.local){
            boolean saved=hub.cached(f);
            if(!saved&&!hub.saving(f)||saved&&hub.online(f.device)){
                int session=hub.session();
                dialog.setNeutralButton(saved?"Освободить место":"Скачать",(d,w)->{
                    if(!saved){download(f,session);return;}
                    String prompt="«"+SpaceFiles.displayName(f.name)+"»\n\n"+
                        "Сначала проверим оригинал на устройстве «"+deviceName(f.device)+"». "+
                        "Если он совпадает, удалим только копию с этого устройства. Без связи с источником файл не откроется.";
                    AlertDialog confirm=new AlertDialog.Builder(this).setTitle("Удалить локальную копию?")
                        .setMessage(prompt).setNegativeButton("Отмена",null)
                        .setPositiveButton("Удалить копию",(ignored,which)->removeCopy(f,session)).show();
                    confirm.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
                });
            }
        }
        if(available&&kind(f)==HTML){
            msg+="\n\nВстроенный просмотр не загружает внешние стили и скрипты. При необходимости откройте оригинал в другом приложении.";
            android.content.DialogInterface.OnClickListener original=(d,w)->{
                if(active&&currentVersion(f))SpaceFiles.external(this,f);
                else Toast.makeText(this,"Файл изменился или недоступен",Toast.LENGTH_SHORT).show();
            };
            // Cloud keeps its separate Download action; local/peer keeps
            // any existing offline copy action. VIEW hands out one read-only file.
            if(f.cloud!=null)dialog.setNeutralButton("Открыть оригинал",original);
            else dialog.setPositiveButton("Открыть оригинал",original);
        }
        dialog.setMessage(msg).show();
    }
    private void download(SpaceFile f,int session){
        if(!active||resetScroll||session!=hub.session()||!currentVersion(f))return;
        if(!hub.download(f,session)){
            Toast.makeText(this,"Загрузка пока недоступна",Toast.LENGTH_SHORT).show();
            return;
        }
        rows.refreshVisible();
    }
    private void removeCopy(SpaceFile f,int session){
        if(!active||session!=hub.session()||!currentVersion(f))return;
        Toast.makeText(this,"Проверка оригинала…",Toast.LENGTH_SHORT).show();
        transfers.submit(()->{
            try{
                if(session!=hub.session()||!currentVersion(f))throw new java.io.IOException();
                hub.discard(f);
                main.post(()->{
                    if(active&&session==hub.session())Toast.makeText(this,
                        "Копия удалена. Оригинал на источнике",Toast.LENGTH_SHORT).show();
                });
            }catch(Exception failure){
                main.post(()->{
                    if(active&&session==hub.session())Toast.makeText(this,"Не удалось удалить копию. Проверьте связь с источником.",Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    // One throttled UI tick, only while a visible row has pending bytes. No
    // catalogue rebuild, thumbnail work, disk I/O or retained Activity in the hub.
    private boolean transfersScheduled;
    private void watchTransfers(){
        if(active&&!transfersScheduled){
            transfersScheduled=true;
            main.postDelayed(updateTransfers,250);
        }
    }
    private final Runnable updateTransfers=()->{
        transfersScheduled=false;
        if(!active)return;
        for(int i=0;i<grid.getChildCount();i++){
            View child=grid.getChildAt(i);
            if(child instanceof Cell)((Cell)child).showDownload();
        }
    };

    private final class Rows extends BaseAdapter {
        void refreshVisible(){
            int start=grid.getFirstVisiblePosition();
            for(int i=0;i<grid.getChildCount()&&start+i<getCount();i++){
                View view=grid.getChildAt(i);
                if(view instanceof Cell&&start+i>=0){
                    Object item=getItem(start+i);
                    if(item instanceof SpaceFile)((Cell)view).refresh((SpaceFile)item);
                }
            }
        }
        @Override public int getCount(){return catalog==null?0:catalog.count();}
        @Override public Object getItem(int i){return catalog.block(i).item(i);}
        @Override public boolean hasStableIds(){return true;}
        @Override public long getItemId(int position){
            return position<0||position>=getCount()?AdapterView.INVALID_ROW_ID:catalog.rowId(position);
        }
        @Override public int getViewTypeCount(){return 4;}
        @Override public int getItemViewType(int i){return catalog.block(i).tiles!=null?(catalog.home?3:2):tiled?1:0;}
        @Override public View getView(int i,View reusable,ViewGroup parent){
            Block block=catalog.block(i);
            if(block.tiles!=null){
                TileRow row=reusable instanceof TileRow&&((TileRow)reusable).categories==catalog.home?
                    (TileRow)reusable:new TileRow(catalog.home);
                row.bind(block);
                if(parent instanceof SpaceGridLayout)((SpaceGridLayout)parent).ensureWidth(row);
                return row;
            }
            Cell v=reusable instanceof Cell&&((Cell)reusable).tile==tiled?(Cell)reusable:new Cell(tiled);
            v.bind(block.group.get(i-block.start));v.highlight(i);
            if(!tiled){
                caption(v.caption,block,i);
                v.separator.setVisibility(catalog.recent&&i+1<getCount()?View.VISIBLE:View.GONE);
            }
            if(parent instanceof SpaceGridLayout)((SpaceGridLayout)parent).ensureWidth(v);
            return v;
        }
    }

    private TextView caption(){
        TextView label=label("",17,text);
        label.setPadding(dp(3),dp(12),dp(3),dp(6));label.setAccessibilityHeading(true);
        label.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));oneLine(label);
        return label;
    }
    private void caption(TextView view,Block block,int index){
        String value=null;
        if(catalog.recent&&block.group!=null&&block.start==index)value="Недавние";
        view.setVisibility(value==null?View.GONE:View.VISIBLE);view.setText(value);
    }

    // One logical catalog block, with as many real rows as the screen needs.
    // Every visible category appears exactly once, in user order; no hidden pages.
    private final class TileRow extends LinearLayout {
        final boolean categories;
        final LinearLayout body;
        final ArrayList<Header> cards=new ArrayList<>();
        int position,tileCount;
        @Override public void dispatchSetSelected(boolean selected){}

        TileRow(boolean categories){
            super(SpaceActivity.this);
            this.categories=categories;
            setOrientation(VERTICAL);
            body=linear(true);addView(body,MATCH,WRAP);
            if(categories)setPadding(0,dp(2),0,dp(4));
        }
        void bind(Block block){
            position=block.start;
            int lines=categories?catalog.categoryRows:1;
            int cols=catalog.columns;
            if(cards.size()!=lines*cols||body.getChildCount()!=lines){
                body.removeAllViews();cards.clear();
                for(int r=0;r<lines;r++){
                    LinearLayout row=linear(false);
                    LinearLayout.LayoutParams line=new LinearLayout.LayoutParams(MATCH,WRAP);
                    if(r>0)line.topMargin=dp(6);
                    body.addView(row,line);
                    for(int c=0;c<cols;c++){
                        Header tile=new Header(categories);
                        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,MATCH,1f);
                        if(c>0)lp.setMarginStart(dp(categories?6:compact?10:12));
                        row.addView(tile,lp);cards.add(tile);
                    }
                }
            }
            tileCount=block.tiles.length;
            for(int i=0;i<tileCount;i++)cards.get(i).bind(block.tiles[i]);
            for(int i=0;i<cards.size();i++){
                Header h=cards.get(i);
                h.setVisibility(i<tileCount?VISIBLE:INVISIBLE);
                if(i>=tileCount)h.tile=null;
            }
            highlight();
        }
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            if(categories&&!cards.isEmpty()){
                int cols=((LinearLayout)body.getChildAt(0)).getChildCount();
                int cell=(MeasureSpec.getSize(widthSpec)-dp(6)*(cols-1))/cols;
                int height=Math.max(dp(tv?85:69),Math.min(dp(112),Math.round(cell*.82f)));
                for(Header card:cards)if(card.getMinimumHeight()!=height)card.setMinimumHeight(height);
            }
            super.onMeasure(widthSpec,heightSpec);
        }
        void highlight(){
            boolean focused=grid.hasFocus()&&!grid.isInTouchMode()&&grid.getSelectedItemPosition()==position;
            for(int i=0;i<cards.size();i++){
                Header h=cards.get(i);boolean pointed=focused&&i<tileCount&&slot==i;
                int radius=categories?categoryRadius():14;
                h.setSelected(pointed);h.setForeground(pointed?shape(0,radius,accent,2):null);
            }
        }
    }

    private int categoryRadius(){return 19;}

    private final class Header extends LinearLayout {
        final ImageView symbol;
        final TextView title,total;
        Tile tile;
        @Override public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info){
            super.onInitializeAccessibilityNodeInfo(info);
            if(tv&&tile!=null)info.setSelected(grid.hasFocus()&&!grid.isInTouchMode()
                    &&grid.getSelectedItemPosition()==tile.row&&slot==tile.column);
        }
        Header(boolean category){
            super(SpaceActivity.this);
            setOrientation(VERTICAL);setFocusable(false);
            setOnClickListener(v->openTile(tile,false));
            if(category){
                setGravity(Gravity.CENTER);
                setMinimumHeight(dp(tv?85:67));
                setPadding(dp(1),dp(6),dp(1),dp(6));
                setBackground(ripple(appearance.tile(SpaceActivity.this),categoryRadius(),accent));
                symbol=new ImageView(SpaceActivity.this);
                addView(symbol,dp(tv?31:25),dp(tv?31:25));
                int size=mediaPaneDp<=332?10:11;
                title=label("",tv?15:size,appearance.tileText);
                title.setGravity(Gravity.CENTER);
                title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
                title.setLetterSpacing(-.023f);title.setIncludeFontPadding(false);
                LinearLayout.LayoutParams titleLayout=new LinearLayout.LayoutParams(MATCH,WRAP);
                titleLayout.topMargin=dp(3);
                title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);
                addView(title,titleLayout);
                total=label("",tv?13:size,appearance.tileMuted);
                total.setGravity(Gravity.CENTER);total.setIncludeFontPadding(false);oneLine(total);
                LinearLayout.LayoutParams countLayout=new LinearLayout.LayoutParams(MATCH,WRAP);
                countLayout.topMargin=dp(3);
                addView(total,countLayout);
                return;
            }
            int pad=dp(compact?10:12);
            setPadding(pad,pad,pad,pad);
            setBackground(folderCard(card));
            symbol=new ImageView(SpaceActivity.this);
            addView(symbol,dp(28),dp(28));
            title=label("",compact?16:17,text);
            title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);
            title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
            title.setPadding(0,dp(3),0,0);
            addView(title,MATCH,WRAP);
            total=label("",14,muted);
            total.setPadding(0,dp(2),0,0);total.setMaxLines(2);total.setEllipsize(TextUtils.TruncateAt.END);
            addView(total,MATCH,WRAP);
            setOnLongClickListener(v->{openTile(tile,true);return true;});
        }
        void bind(Tile item){
            tile=item;
            if(item.heading instanceof Integer){
                int type=(Integer)item.heading;
                symbol.setImageDrawable(icon(ICONS[type],tones[type],tv?31:25));
                title.setText(TITLES[type]);
                total.setText(String.valueOf(catalog.counts[type]));
                setContentDescription(title.getText()+", "+countText(catalog.counts[type]));
                return;
            }
            Folder folder=(Folder)item.heading;
            int type=FOLDERS;
            symbol.setImageDrawable(icon(ICONS[type],tones[type],28));
            title.setText(folder.name);
            total.setText(countText(folder.count)+"\n"+deviceName(folder.device)+(online.contains(folder.device)?"":" · Не в сети"));
            setContentDescription(title.getText()+", "+total.getText());
        }
    }

    private final class Cell extends LinearLayout {
        final boolean tile;
        final ImageView thumbnail,play,check;
        final FrameLayout box;
        String selectionKey,shownAvailability;
        boolean shownLive,focusedCard,markedCard;
        final LinearLayout content;
        final View separator;
        int boundSession=-1,boundColumns;
        final TextView name,info,size,caption,duration,state,downloadButton;
        SpaceFile boundFile;
        Cell(boolean tile){
            super(SpaceActivity.this);
            this.tile=tile;
            setOrientation(VERTICAL);
            caption=tile?null:caption();
            if(!tile)addView(caption,MATCH,WRAP);
            content=linear(tile);
            content.setDuplicateParentStateEnabled(true);
            int side=dp(tv?64:compact?36:40);
            if(!tile){
                content.setMinimumHeight(dp(tv?62:59));
                content.setPadding(dp(4),dp(7),dp(4),dp(7));
            }
            addView(content,MATCH,WRAP);
            separator=tile?null:new View(SpaceActivity.this);
            if(separator!=null){
                separator.setBackgroundColor(line);
                separator.setVisibility(GONE);
                LinearLayout.LayoutParams rule=new LinearLayout.LayoutParams(MATCH,dp(1));
                rule.setMargins(dp(3),0,dp(3),0);
                addView(separator,rule);
            }
            content.setBackground(tile?buttonBackground(0,12,false):listBackground(false));
            box=new FrameLayout(SpaceActivity.this){
                @Override protected void onMeasure(int widthSpec,int heightSpec){
                    int w=MeasureSpec.getSize(widthSpec);
                    super.onMeasure(widthSpec,tile?MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY):heightSpec);
                }
            };
            content.addView(box,tile?MATCH:side,tile?WRAP:side);
            thumbnail=new ImageView(SpaceActivity.this);
            thumbnail.setClipToOutline(true);
            box.addView(thumbnail,MATCH,MATCH);
            play=new ImageView(SpaceActivity.this);
            play.setImageDrawable(icon("i_play",Color.WHITE,19));
            play.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            play.setBackground(shape(0x9a101819,18,0,0));
            box.addView(play,new FrameLayout.LayoutParams(dp(tile?34:25),dp(tile?34:25),Gravity.CENTER));
            duration=label("",11,Color.WHITE);
            state=label("",11,Color.WHITE);
            for(TextView tag:new TextView[]{duration,state}){
                tag.setBackground(shape(0xad101819,6,0,0));oneLine(tag);
                tag.setPadding(dp(4),dp(1),dp(4),dp(1));
                FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(WRAP,WRAP,
                        tag==duration?Gravity.BOTTOM|Gravity.END:Gravity.TOP|Gravity.START);
                lp.setMargins(dp(3),dp(3),dp(3),dp(3));box.addView(tag,lp);
                tag.setVisibility(GONE);
            }
            check=new ImageView(SpaceActivity.this);
            check.setImageDrawable(icon("i_check",bg,20));
            check.setPadding(dp(3),dp(3),dp(3),dp(3));
            check.setBackground(shape(accent,14,bg,1));
            FrameLayout.LayoutParams badge=new FrameLayout.LayoutParams(dp(26),dp(26),Gravity.TOP|Gravity.END);
            badge.setMargins(0,dp(4),dp(4),0);
            box.addView(check,badge);
            if(tile){name=info=size=downloadButton=null;return;}
            LinearLayout details=linear(true);
            details.setPadding(dp(compact?8:12),0,dp(6),0);
            content.setGravity(Gravity.CENTER_VERTICAL);
            content.addView(details,new LinearLayout.LayoutParams(0,WRAP,1));
            name=label("",tv?17:16,text);name.setMaxLines(tv?1:2);name.setEllipsize(TextUtils.TruncateAt.END);
            details.addView(name);
            info=label("",compact?13:14,muted);
            info.setPadding(0,dp(3),0,0);info.setMaxLines(2);info.setEllipsize(TextUtils.TruncateAt.END);
            details.addView(info);
            size=label("",compact?13:14,muted);oneLine(size);
            size.setMaxWidth(dp(95));content.addView(size,WRAP,WRAP);
            downloadButton=label("",compact?13:14,appearance.selectedInk);
            oneLine(downloadButton);downloadButton.setGravity(Gravity.CENTER);
            downloadButton.setPadding(dp(9),0,dp(9),0);
            downloadButton.setMinimumWidth(dp(compact?80:88));
            downloadButton.setMaxWidth(dp(compact?100:122));
            downloadButton.setBackground(controlBackground(true,appearance.round));
            downloadButton.setOnClickListener(v->{
                int index=grid.getPositionForView(this);
                if(!active||resetScroll||!chosen.isEmpty()||boundSession!=hub.session()
                        ||index<0||index>=rows.getCount()||boundFile==null)return;
                Object item=rows.getItem(index);
                if(!(item instanceof SpaceFile)||!key((SpaceFile)item).equals(selectionKey)||!currentVersion(boundFile))return;
                if(hub.cached(boundFile))open(index,false);
                else if(!hub.saving(boundFile))download(boundFile,boundSession);
            });
            downloadButton.setFocusable(false);
            content.addView(downloadButton,WRAP,dp(48));
        }

        void showDownload(){
            if(tile)return;
            SpaceFile f=boundFile;
            boolean peer=f!=null&&!f.local&&f.cloud==null;
            boolean saved=peer&&hub.cached(f);
            boolean busy=peer&&!saved&&hub.saving(f);
            boolean visible=peer&&chosen.isEmpty()&&(saved||busy||shownLive&&f.size>=0);
            size.setVisibility(peer?GONE:VISIBLE);
            downloadButton.setVisibility(visible?VISIBLE:GONE);
            if(!visible)return;
            int progress=busy?hub.downloadProgress(f):-1;
            String value=saved?"Открыть":busy?(progress<0?"В очереди":progress+" %"):
                    hub.downloadFailed(f)?"Повторить":"Скачать";
            if(!TextUtils.equals(downloadButton.getText(),value))downloadButton.setText(value);
            String description=value+" · "+f.name;
            if(!TextUtils.equals(downloadButton.getContentDescription(),description))
                downloadButton.setContentDescription(description);
            downloadButton.setEnabled(!busy);
            if(busy)watchTransfers();
        }

        void highlight(int position){
            boolean focused=grid.hasFocus()&&!grid.isInTouchMode()&&grid.getSelectedItemPosition()==position;
            if(focusedCard==focused)return;
            focusedCard=focused;
            if(tv)setSelected(focused);
            content.setForeground(focused?(tile?shape(0,12,accent,2):shape((accent&0xffffff)|0x39000000,12,0,0)):null);
        }
        void mark(){
            showDownload();
            boolean on=selectionKey!=null&&chosen.containsKey(selectionKey);
            boolean selecting=!chosen.isEmpty()&&selectionKey!=null;
            check.setVisibility(selecting?VISIBLE:GONE);
            state.setVisibility(tile&&!selecting&&state.length()>0?VISIBLE:GONE);
            if(selecting){
                check.setImageAlpha(on?255:0);
                check.setBackground(on?shape(accent,14,bg,1):shape(0x66000000,14,Color.WHITE,2));
            }
            if(markedCard!=on){
                markedCard=on;
                content.setBackground(tile?buttonBackground(on?selected:0,12,false):listBackground(on));
            }
            if(android.os.Build.VERSION.SDK_INT>=30)setStateDescription(selecting?(on?"Выбрано":"Не выбрано"):null);
            else setActivated(on);
        }
        void refresh(SpaceFile f){
            if(f.local)return;
            if(shownLive!=hub.available(f)||!Objects.equals(shownAvailability,hub.availability(f)))bind(f);
            else if(shownLive&&missingPreview())SpaceFiles.thumb(thumbnail,f,tile&&kind(f)==VIDEO?duration:null);
        }
        boolean missingPreview(){
            return !(thumbnail.getDrawable() instanceof android.graphics.drawable.BitmapDrawable)
                    &&!SpaceFiles.loading(thumbnail);
        }
        void bind(SpaceFile f){
            String next=key(f);
            boolean same=next.equals(selectionKey)&&boundSession==hub.session();
            selectionKey=next;boundFile=f;
            int kind=kind(f);
            boolean live=hub.available(f);
            String availability=hub.availability(f);
            boolean reload=!same||live&&!shownLive||tile&&boundColumns!=mediaColumns;
            shownLive=live;shownAvailability=availability;
            boundSession=hub.session();boundColumns=mediaColumns;
            mark();
            boolean recent=!tile&&catalog.recent&&!tv, restyle=!same;
            if(!tile){
                boolean media=kind==PHOTO||kind==VIDEO;
                int sideDp=tv?64:SpaceUiCatalog.touchListIconDp(smallestWidthDp,
                        getResources().getConfiguration().screenWidthDp);
                // Mixed lists have one compact visual rhythm: real photo/video
                // thumbnails and ordinary file glyphs share the same square.
                // The independent gallery layout above is intentionally unchanged.
                int side=dp(sideDp);
                ViewGroup.LayoutParams lp=box.getLayoutParams();
                if(lp.width!=side||lp.height!=side){
                    lp.width=side;lp.height=side;box.setLayoutParams(lp);restyle=true;
                }
                content.setMinimumHeight(dp(Math.max(64,sideDp+14)));
                int linePad=dp(7);
                content.setPadding(dp(4),linePad,dp(4),linePad);
                name.setTextSize(tv?19:16);
                name.setTypeface(Typeface.create(tv?"sans-serif":"sans-serif-medium",Typeface.NORMAL));
                info.setTextSize(tv?16:13);
                size.setTextSize(tv?16:13);
                info.setMaxLines(2);
                name.setText(f.name);
                info.setText((tv?"":TITLES[kind]+" · ")+deviceName(f.device)+(!f.local&&f.cloud==null?" · "+bytes(f.size):"")
                        +(f.local?"":" · "+availability)+" · "+date(f.date,false));
                size.setText(bytes(f.size));
            }
            setContentDescription(f.name+", "+deviceName(f.device)+", "+availability+", "+bytes(f.size));
            state.setText(hub.cached(f)?"Загружено":hub.saving(f)||availability.equals("Обновление…")?"…":live?"":"Не в сети");
            state.setVisibility(tile&&chosen.isEmpty()&&state.length()>0?VISIBLE:GONE);
            int tint=tones[kind];
            if(restyle)thumbnail.setBackground(shape((tint&0xffffff)|0x26000000,tile?5:tv?12:10,0,0));
            if(!same){
                duration.setVisibility(GONE);
                thumbnail.setScaleType(ImageView.ScaleType.CENTER);
                thumbnail.setImageDrawable(icon(ICONS[kind],tint,tile?32:tv?38:30));
            }
            thumbnail.setAlpha(live?1f:.68f);
            play.setVisibility(kind==VIDEO&&live?VISIBLE:GONE);
            if(reload||missingPreview())
                SpaceFiles.thumb(thumbnail,f,tile&&kind==VIDEO?duration:null);
        }
    }
}
