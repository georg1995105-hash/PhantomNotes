package pro.veor.notes;
import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.biometrics.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.speech.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
 private int BG,CARD,ACCENT,TEXT,MUTED,LINE,SELECTED;
 private boolean lightTheme; private int themeIndex; private int settingsPage;
 private static final String[] THEME_NAMES={"Графит","Полночь","Хвойный","Слива","Бумага","Фарфор","Как в системе"};
 private static final int[][] PALETTES={{0xff15191f,0xff222932,0xffa7c0f0,0xfff0f3f8,0xffa7b1c1,0xff33404e,0xff28384b},{0xff101926,0xff1a293b,0xff92c9f5,0xfff1f6fc,0xffa5b9d0,0xff304760,0xff1c3750},{0xff111d1b,0xff1d2e29,0xffa2d9bb,0xffedf6f0,0xffaec6ba,0xff344c43,0xff25483b},{0xff211b28,0xff302638,0xffd8b3eb,0xfff8f0fa,0xffc8b7d0,0xff4a3a53,0xff44334f},{0xfff5f1e8,0xfffffdf7,0xff376953,0xff202b25,0xff52655a,0xffd5ded4,0xffddecdd},{0xfff1f4f8,0xffffffff,0xff365d9b,0xff1d293c,0xff52657e,0xffd9e1ec,0xffdbe7f8}};
 private static final String[] THEME_STYLES={"NotesGraphite","NotesMidnight","NotesForest","NotesPlum","NotesPaper","NotesSnow"};
 private void applyPalette(){themeIndex=prefs.getInt("theme",0);if(themeIndex<0||themeIndex>6)themeIndex=0;int index=themeIndex==6?((getResources().getConfiguration().uiMode&android.content.res.Configuration.UI_MODE_NIGHT_MASK)==android.content.res.Configuration.UI_MODE_NIGHT_YES?0:5):themeIndex;int[] c=PALETTES[index];BG=c[0];CARD=c[1];ACCENT=c[2];TEXT=c[3];MUTED=c[4];LINE=c[5];SELECTED=c[6];lightTheme=index>=4;setTheme(getResources().getIdentifier(THEME_STYLES[index],"style",getPackageName()));}
 private void applySystemBars(){getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);getWindow().getDecorView().setSystemUiVisibility(lightTheme?View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR:0);}

 private static final int PICK=31,MIC_DICTATE=32,MIC_RECORD=33,MIC_LIVE=34,MIC_SETTINGS=35;
 private final Handler handler=new Handler(Looper.getMainLooper());
 private static final ExecutorService io=Executors.newSingleThreadExecutor();
 private Store store; private android.content.SharedPreferences prefs; private NotesUpdate updates;
 private LinearLayout root,list,files,editorToolbar,sizeStrip; private ScrollView editorScroll; private int emptyTextSize=17;
 private android.view.ActionMode noteSelectionMode; private EditText dismissTapEditor; private float dismissTapX,dismissTapY; private boolean saveOnBlankTap,editorReadyToResume,resumeOnBlankTap;
 private EditText title,body,search; private TextView micButton,recordButton,liveButton;
 private long editing=-1,authorizedNote=-1; private final LinkedHashSet<Long> selectedIds=new LinkedHashSet<>(); private LinearLayout homeActions; private TextView homeTitle; private View homeCreate; private boolean dictationStopping; private int voiceMode; private long dictationId; private int tab=1; private boolean unlocked,authenticating,external,importing,dictating,recording,departed,settingsOpen;
 private String query="",baseText="",partial="";
 private SpeechRecognizer recognizer; private MediaPlayer player; private MediaRecorder recorder; private File recordingFile;
 private CancellationSignal authSignal; private Intent pending; private Runnable savePending;
 private long recordStart; private long recordNote; private VoiceCapture live; private SpeechRecognizer liveRecognizer; private boolean liveStopping; private long liveNote; private String liveCommitted=""; private String livePartial="";
 private ArrayList<Uri> pendingFiles; private long pickNote=-1; private Runnable afterAppUnlock; private Dialog photoDialog; private boolean appLockPrompted,foreground;
 private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
 private GradientDrawable bg(int c,int r){GradientDrawable d=new GradientDrawable();d.setColor(c);d.setCornerRadius(dp(r));return d;}
 private GradientDrawable border(int c,int r,int stroke){GradientDrawable d=bg(c,r);d.setStroke(dp(1),stroke);return d;}
 private TextView text(String s,float size,int color,boolean bold){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);if(bold)t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));return t;}
 private LinearLayout vert(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
 private LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
 private void gap(LinearLayout l,int height){View v=new View(this);l.addView(v,new LinearLayout.LayoutParams(1,dp(height)));}
 private void tick(View v){v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);}
 private void click(View v,Runnable action){v.setOnClickListener(w->{tick(w);action.run();});}
 private void pad(View v,int h,int y){v.setPadding(dp(h),dp(y),dp(h),dp(y));}
 private TextView button(String title,int color,Runnable action){TextView v=text(title,15,color,true);v.setGravity(Gravity.CENTER);v.setMinHeight(dp(46));pad(v,12,8);v.setBackground(bg(CARD,12));click(v,action);v.setFocusable(true);return v;}
 private void weight(LinearLayout row,View v){LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(48),1);lp.setMargins(dp(3),0,dp(3),0);row.addView(v,lp);}
 private android.graphics.drawable.Drawable icon(String n,int color){int id=getResources().getIdentifier("i_"+n,"drawable",getPackageName());android.graphics.drawable.Drawable d=getDrawable(id).mutate();d.setTint(color);d.setBounds(0,0,dp(23),dp(23));return d;}
 private View iconButton(String n,String label,int color,Runnable action){ImageButton b=new ImageButton(this);b.setImageDrawable(icon(n,color));b.setScaleType(ImageView.ScaleType.CENTER_INSIDE);b.setBackground(bg(Color.TRANSPARENT,20));b.setContentDescription(label);b.setTooltipText(label);click(b,action);b.setPadding(dp(12),dp(12),dp(12),dp(12));b.setForeground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x2299aabb),null,bg(Color.WHITE,12)));return b;}
 private void addIcon(LinearLayout l,String n,String label,int color,Runnable a){l.addView(iconButton(n,label,color,a),new LinearLayout.LayoutParams(dp(48),dp(48)));}
 private void divider(LinearLayout l){View v=new View(this);v.setBackgroundColor(LINE);l.addView(v,new LinearLayout.LayoutParams(-1,dp(1)));}
 private View nav(String label,String image,boolean active,Runnable action){LinearLayout item=vert();item.setGravity(Gravity.CENTER);ImageView i=new ImageView(this);i.setImageDrawable(icon(image,active?ACCENT:MUTED));LinearLayout.LayoutParams ip=new LinearLayout.LayoutParams(dp(24),dp(24));item.addView(i,ip);TextView t=text(label,12,active?ACCENT:MUTED,active);t.setGravity(Gravity.CENTER);item.addView(t);item.setBackground(bg(active?SELECTED:Color.TRANSPARENT,16));click(item,action);item.setContentDescription(label);item.setFocusable(true);return item;}
 private void createNote(){long id=store.create(tab,"","");showEditor(id);if(body!=null){EditText target=body;target.requestFocus();target.postDelayed(()->{if(body==target&&!dictating)((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(target,InputMethodManager.SHOW_IMPLICIT);},120);}}
 private void settingRow(String iconName,String label,Runnable click){LinearLayout r=row();r.setMinimumHeight(dp(52));pad(r,6,3);ImageView i=new ImageView(this);i.setImageDrawable(icon(iconName,ACCENT));r.addView(i,new LinearLayout.LayoutParams(dp(26),dp(26)));TextView t=text(label,16,TEXT,false);pad(t,8,0);r.addView(t,new LinearLayout.LayoutParams(0,-2,1));ImageView arrow=new ImageView(this);arrow.setImageDrawable(icon("right",MUTED));r.addView(arrow,new LinearLayout.LayoutParams(dp(24),dp(24)));click(r,click);root.addView(r);divider(root);}
 private void info(String titleText,String details){new AlertDialog.Builder(this).setTitle(titleText).setMessage(details).setPositiveButton("OK",null).show();}
 private void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_SHORT).show();}
 private void alert(String title,String message,Runnable yes){new AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Отмена",null).setPositiveButton("Да",(d,w)->yes.run()).show();}
 private EditText input(String hint,boolean multi){return input(hint,multi,false);}
 private EditText input(String hint,boolean multi,boolean smart){EditText e=smart?new EditText(this){
  @Override public boolean onTextContextMenuItem(int id){if(id==android.R.id.paste&&pasteSmart(this))return true;return super.onTextContextMenuItem(id);}
 }:new EditText(this);e.setTextColor(TEXT);e.setHintTextColor(MUTED);e.setHint(hint);e.setTextSize(17);e.setBackgroundColor(Color.TRANSPARENT);pad(e,12,10);e.setGravity(Gravity.TOP|Gravity.START);e.setInputType(android.text.InputType.TYPE_CLASS_TEXT|(multi?android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE|android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES:android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES));e.setSingleLine(!multi);return e;}
 @Override public void onCreate(Bundle b){prefs=getSharedPreferences("settings",MODE_PRIVATE);applyPalette();super.onCreate(b);applySystemBars();store=new Store(this);updates=new NotesUpdate(this,()->foreground&&unlocked&&editing<0&&!dictating&&!importing&&!authenticating);tab=prefs.getInt("tab",1);pending=getIntent();unlocked=!prefs.getBoolean("app_lock",false);if(prefs.getBoolean("locked",false)){store.migrateGlobalLock();revokeUriPermission(Uri.parse("content://pro.veor.notes.attachments"),Intent.FLAG_GRANT_READ_URI_PERMISSION);prefs.edit().remove("locked").commit();}if(b!=null){editing=b.getLong("editing",-1);tab=b.getInt("tab",tab);settingsPage=b.getInt("settingsPage",0);}int restoredPage=settingsPage;if(!unlocked){editing=-1;showAppLock();}else{display();if(restoredPage==2)appearance();else if(restoredPage==3)settings();else if(restoredPage==1)settings();}}
 @Override protected void onSaveInstanceState(Bundle b){flush();b.putLong("editing",editing);b.putInt("tab",tab);b.putInt("settingsPage",settingsPage);super.onSaveInstanceState(b);}
 @Override protected void onNewIntent(Intent i){super.onNewIntent(i);setIntent(i);if(!isShare(i))return;pending=i;if(!unlocked)return;if(authenticating&&authSignal!=null)authSignal.cancel();interruptVoice();consume();}
 private boolean isShare(Intent i){if(i==null)return false;String a=i.getAction();return Intent.ACTION_SEND.equals(a)||Intent.ACTION_SEND_MULTIPLE.equals(a)||Intent.ACTION_VIEW.equals(a);}
 private void display(){if(!unlocked){showAppLock();return;}long restored=editing;editing=-1;showHome();if(isShare(pending)){consume();return;}if(restored>0&&store.get(restored)!=null)showEditor(restored);}
 private void setupRoot(){setupRoot(false);}
 private void setupRoot(boolean editor){if(noteSelectionMode!=null){noteSelectionMode.finish();noteSelectionMode=null;}dismissTapEditor=null;saveOnBlankTap=false;resumeOnBlankTap=false;editorReadyToResume=true;editorScroll=null;sizeStrip=null;emptyTextSize=17;root=vert();root.setBackgroundColor(BG);pad(root,16,8);
  tabletList=null;tabletAdapter=null;tabletNotes=null;
  if(!editor){setContentView(root);return;}
  LinearLayout panes=row();panes.setBackgroundColor(BG);
  tabletList=vert();tabletList.setBackgroundColor(CARD);
  panes.addView(tabletList,new LinearLayout.LayoutParams(dp(304),-1));
  panes.addView(root,new LinearLayout.LayoutParams(0,-1,1));
  updateTabletList(getResources().getConfiguration().screenWidthDp);
  setContentView(panes);
 }
 private LinearLayout tabletList;
 private BaseAdapter tabletAdapter;
 private List<Store.Note> tabletNotes;
 private void updateTabletTitle(Store.Note note,String t,String b){
  if(tabletAdapter==null||note.secure)return;
  for(Store.Note item:tabletNotes)if(item.id==note.id){
   if(!item.secure){item.title=t;item.body=b;tabletAdapter.notifyDataSetChanged();}
   return;
  }
  note.title=t;note.body=b;
  int i=0;while(i<tabletNotes.size()&&tabletNotes.get(i).pinned)i++;
  tabletNotes.add(i,note);tabletAdapter.notifyDataSetChanged();
 }
 @Override public void onConfigurationChanged(android.content.res.Configuration config){
  super.onConfigurationChanged(config);
  updateTabletList(config.screenWidthDp);
 }
 private void updateTabletList(int widthDp){
  if(tabletList==null)return;
  tabletList.setVisibility(widthDp>=840?View.VISIBLE:View.GONE);
  if(widthDp<840||tabletList.getChildCount()>0)return;
  pad(tabletList,12,8);
  LinearLayout header=row();
  TextView heading=text(tab==0?"Ссылки":"Заметки",22,TEXT,true);
  heading.setGravity(Gravity.CENTER_VERTICAL);pad(heading,8,0);
  header.addView(heading,new LinearLayout.LayoutParams(0,dp(48),1));
  final LinearLayout pane=tabletList;
  addIcon(header,"plus",tab==0?"Новая ссылка":"Новая заметка",ACCENT,()->switchTabletNote(pane,-1));
  pane.addView(header);gap(pane,8);
  List<Store.Note> notes=store.list(tab,"");tabletNotes=notes;
  ListView rows=new ListView(this);rows.setDivider(null);
  tabletAdapter=new BaseAdapter(){
   public int getCount(){return notes.size();}
   public Store.Note getItem(int i){return notes.get(i);}
   public long getItemId(int i){return getItem(i).id;}
   public View getView(int i,View recycled,ViewGroup parent){
    Store.Note n=getItem(i);boolean active=n.id==editing;
    TextView label=recycled==null?text("",16,TEXT,false):(TextView)recycled;
    label.setGravity(Gravity.CENTER_VERTICAL);label.setMinHeight(dp(56));pad(label,12,10);
    label.setMaxLines(2);label.setEllipsize(TextUtils.TruncateAt.END);
    label.setText((n.pinned?"•  ":"")+(n.secure?(n.kind==0?"🔒 Защищённая ссылка":"🔒 Защищённая заметка"):name(n)));
    label.setBackground(active?border(SELECTED,12,ACCENT):null);label.setActivated(active);
    return label;
   }
  };rows.setAdapter(tabletAdapter);
  rows.setOnItemClickListener((parent,v,i,id)->switchTabletNote(pane,id));
  pane.addView(rows,new LinearLayout.LayoutParams(-1,0,1));
  for(int i=0;i<notes.size();i++)if(notes.get(i).id==editing){rows.setSelectionFromTop(i,dp(56));break;}
 }
 private void switchTabletNote(LinearLayout pane,long id){
  if(pane!=tabletList||!unlocked||authenticating||editing<=0||id==editing)return;
  if(dictating||recording||importing){toast("Сначала завершите текущее действие");return;}
  flush();store.pruneEmpty(editing);
  ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);
  if(id<0)createNote();else showEditor(id);
 }
 private int authTypes(){return BiometricManager.Authenticators.DEVICE_CREDENTIAL;}
 private boolean canAuthenticate(){return getSystemService(BiometricManager.class).canAuthenticate(authTypes())==BiometricManager.BIOMETRIC_SUCCESS;}
 private void secureWindow(boolean yes){if(yes)getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);}
 private void authenticateNote(String action,Runnable accepted){
  if(authenticating)return;
  if(!canAuthenticate()){info("Защита недоступна","Для отдельных защищённых заметок нужен код блокировки телефона. Системное лицо Vivo используется для блокировки всего приложения.");return;}
  authenticating=true;authSignal=new CancellationSignal();
  try{new BiometricPrompt.Builder(this).setTitle(action).setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL).build().authenticate(authSignal,getMainExecutor(),new BiometricPrompt.AuthenticationCallback(){
   public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r){authenticating=false;if(!isDestroyed())accepted.run();}
   public void onAuthenticationError(int code,CharSequence msg){authenticating=false;if(code!=BiometricPrompt.BIOMETRIC_ERROR_CANCELED&&code!=BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED)toast(msg.toString());if(!foreground&&unlocked&&prefs.getBoolean("app_lock",false)){unlocked=false;appLockPrompted=false;showAppLock();}}
  });}catch(RuntimeException e){authenticating=false;toast("Защита недоступна");if(!foreground&&unlocked&&prefs.getBoolean("app_lock",false)){unlocked=false;appLockPrompted=false;showAppLock();}}
 }
 private boolean allowed(Store.Note n){return n!=null&&(!n.secure||authorizedNote==n.id);}
 private void toggleProtection(Store.Note n){if(!n.secure)return;flush();authenticateNote("Снять защиту",()->{Store.Note current=store.get(n.id);if(current==null||!current.secure)return;store.setSecure(n.id,false);authorizedNote=-1;showHome();toast("Защита снята");});}
 private void settings(){settingsOpen=true;settingsPage=1;setupRoot();LinearLayout h=row();addIcon(h,"back","Назад",TEXT,this::showHome);TextView t=text("Настройки",23,TEXT,true);pad(t,8,0);h.addView(t,new LinearLayout.LayoutParams(0,dp(48),1));root.addView(h);gap(root,12);
  settingRow("settings","Оформление · "+THEME_NAMES[themeIndex],this::appearance);
  settingRow("down","Проверить обновления",()->updates.check(true));
  settingRow("info","О приложении",()->info("Заметки 1.1.17","Без регистрации и собственных серверов. Данные хранятся на устройстве. Блокировка экрана не является отдельным шифрованием файлов."));
  root.addView(new View(this),new LinearLayout.LayoutParams(1,0,1));root.addView(button("Назад",ACCENT,this::showHome));
 }
 private void appearance(){
  settingsOpen=true;settingsPage=2;setupRoot();LinearLayout h=row();TextView t=text("Оформление",24,TEXT,true);h.addView(t,new LinearLayout.LayoutParams(0,dp(52),1));root.addView(h);
  ScrollView sc=new ScrollView(this);LinearLayout choices=vert();sc.addView(choices);root.addView(sc,new LinearLayout.LayoutParams(-1,0,1));
  for(int i=0;i<THEME_NAMES.length;i++){final int chosen=i;int[] c=PALETTES[i==6?0:i];LinearLayout r=row();r.setBackground(bg(CARD,16));pad(r,12,8);r.setMinimumHeight(dp(68));
   LinearLayout swatches=row();swatches.setBackground(bg(c[0],12));pad(swatches,8,8);for(int j:new int[]{1,2,3}){View sw=new View(this);sw.setBackground(bg(c[j],10));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(17),dp(24));lp.setMargins(dp(2),0,dp(2),0);swatches.addView(sw,lp);}r.addView(swatches);
   TextView title=text(THEME_NAMES[i],16,TEXT,true);pad(title,12,0);r.addView(title,new LinearLayout.LayoutParams(0,-2,1));if(i==themeIndex){ImageView selected=new ImageView(this);selected.setImageDrawable(icon("check",ACCENT));r.addView(selected,new LinearLayout.LayoutParams(dp(24),dp(24)));}
   r.setContentDescription(THEME_NAMES[i]+(i==themeIndex?", выбрана":""));r.setFocusable(true);r.setOnClickListener(v->{if(chosen!=themeIndex){prefs.edit().putInt("theme",chosen).commit();recreate();}});choices.addView(r);gap(choices,8);
  }
  TextView done=button("Назад",ACCENT,this::settings);root.addView(done);
 }
 private void showAppLock(){
  if(photoDialog!=null){photoDialog.dismiss();photoDialog=null;}flush();stopDictation(false);authorizedNote=-1;editing=-1;settingsOpen=false;settingsPage=0;title=null;body=null;files=null;selectedIds.clear();secureWindow(true);setupRoot();root.setGravity(Gravity.CENTER);
  ImageView icon=new ImageView(this);icon.setImageDrawable(icon("lock",ACCENT));root.addView(icon,new LinearLayout.LayoutParams(dp(48),dp(48)));gap(root,14);root.addView(text("Отключение прежней блокировки",20,TEXT,true));gap(root,16);root.addView(button("Подтвердить один раз",ACCENT,this::requestAppUnlock));
 }
 private void requestAppUnlock(){if(unlocked||authenticating)return;appLockPrompted=true;authenticateNote("Отключить прежнюю блокировку",()->{if(!prefs.edit().remove("app_lock").commit()){toast("Не удалось сохранить настройку");return;}unlocked=true;appLockPrompted=false;display();Runnable deferred=afterAppUnlock;afterAppUnlock=null;if(deferred!=null)deferred.run();});}
 private void appPermissions(){try{startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}catch(ActivityNotFoundException e){toast("Откройте разрешения приложения в Android");}}
 private void speechSettings(){info("Распознавание речи","Используется системное распознавание русского языка. Служба телефона может использовать интернет. Встроенная модель удалена.");}
 private void microphoneSettings(){
  if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED){new AlertDialog.Builder(this).setTitle("Микрофон").setMessage("Доступ разрешён.").setNegativeButton("Закрыть",null).setPositiveButton("Настройки Android",(d,w)->appPermissions()).show();}
  else if(prefs.getBoolean("mic_requested",false)&&!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)){new AlertDialog.Builder(this).setTitle("Доступ к микрофону").setMessage("Разрешите микрофон в настройках приложения Android для записи и диктовки.").setNegativeButton("Отмена",null).setPositiveButton("Открыть настройки",(d,w)->appPermissions()).show();}
  else{prefs.edit().putBoolean("mic_requested",true).apply();requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},MIC_SETTINGS);}
 }
 private void showHome(){if(!unlocked){showAppLock();return;}stopPlayer();flush();stopDictation(false);editing=-1;authorizedNote=-1;settingsOpen=false;selectedIds.clear();settingsPage=0;title=null;body=null;setupRoot();secureWindow(false);if(updates!=null)handler.post(()->updates.resume());
  LinearLayout header=row();homeTitle=text(tab==0?"Ссылки":"Заметки",26,TEXT,true);homeTitle.setGravity(Gravity.CENTER_VERTICAL);header.addView(homeTitle,new LinearLayout.LayoutParams(0,dp(52),1));addIcon(header,"settings","Настройки",MUTED,this::settings);root.addView(header);gap(root,8);
  FrameLayout content=new FrameLayout(this);ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);list=vert();list.setPadding(0,0,0,dp(210));scroll.addView(list);content.addView(scroll,new FrameLayout.LayoutParams(-1,-1));homeCreate=iconButton("plus",tab==0?"Новая ссылка":"Новая заметка",BG,this::createNote);homeCreate.setBackground(bg(ACCENT,16));FrameLayout.LayoutParams fp=new FrameLayout.LayoutParams(dp(54),dp(54),Gravity.BOTTOM|Gravity.END);fp.setMargins(0,0,0,dp(getResources().getConfiguration().screenHeightDp<600?92:184));content.addView(homeCreate,fp);root.addView(content,new LinearLayout.LayoutParams(-1,0,1));
  homeActions=row();homeActions.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);root.addView(homeActions);refreshHomeActions();
  query="";renderList();root.setFocusableInTouchMode(true);root.requestFocus();
 }
 private void refreshHomeActions(){if(homeActions==null)return;homeActions.removeAllViews();if(homeCreate!=null)homeCreate.setVisibility(selectedIds.isEmpty()?View.VISIBLE:View.GONE);homeTitle.setText(selectedIds.isEmpty()?(tab==0?"Ссылки":"Заметки"):"Выбрано: "+selectedIds.size());
  if(!selectedIds.isEmpty()){TextView cancel=button("Отмена",MUTED,()->{selectedIds.clear();renderList();});homeActions.addView(cancel);View space=new View(this);homeActions.addView(space,new LinearLayout.LayoutParams(0,1,1));TextView remove=button("Удалить · "+selectedIds.size(),ACCENT,this::deleteSelection);homeActions.addView(remove);return;}
  int w=getResources().getConfiguration().screenWidthDp<360?82:92;
  LinearLayout group=row();group.setBackground(bg(CARD,16));
  group.addView(nav("Ссылки","link",tab==0,()->switchTab(0)),new LinearLayout.LayoutParams(dp(w),dp(52)));
  group.addView(nav("Заметки","note",tab==1,()->switchTab(1)),new LinearLayout.LayoutParams(dp(w),dp(52)));
  homeActions.addView(group);
 }
 private void toggleSelection(Store.Note n){if(n.secure){toast("Защищённую запись удаляйте после разблокировки");return;}if(!selectedIds.add(n.id))selectedIds.remove(n.id);renderList();}
 private void deleteSelection(){if(selectedIds.isEmpty())return;final ArrayList<Long> ids=new ArrayList<>(selectedIds);alert("Удалить записи?","Выбрано: "+ids.size()+". Вложения также будут удалены.",()->{for(long id:ids){Store.Note n=store.get(id);if(n!=null&&!n.secure)store.delete(id);}selectedIds.clear();renderList();});}
 private void copyText(String value){if(value==null||value.isEmpty())return;android.content.ClipboardManager clipboard=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);ClipData clip=ClipData.newPlainText("Заметки",value);
  if(authorizedNote==editing&&editing>0){android.os.PersistableBundle b=new android.os.PersistableBundle();b.putBoolean("android.content.extra.IS_SENSITIVE",true);clip.getDescription().setExtras(b);}
  clipboard.setPrimaryClip(clip);if(Build.VERSION.SDK_INT<33)toast("Скопировано");
 }
 private String linkHost(String url){try{String host=Uri.parse(url.trim()).getHost();return host==null?"":host;}catch(RuntimeException ex){return "";}}
 private View linkPreview(Store.Note n){LinearLayout r=row();String host=linkHost(n.body);TextView badge=text(host.isEmpty()?"↗":host.substring(0,1).toUpperCase(java.util.Locale.ROOT),21,ACCENT,true);badge.setGravity(Gravity.CENTER);badge.setBackground(bg(SELECTED,12));r.addView(badge,new LinearLayout.LayoutParams(dp(48),dp(48)));
  LinearLayout labels=vert();pad(labels,12,0);String label=n.title.trim();if(label.isEmpty()||label.equals(n.body.trim()))label=host.isEmpty()?"Ссылка":host;
  TextView primary=text((n.pinned?"•  ":"")+label,16,TEXT,true);primary.setMaxLines(1);primary.setEllipsize(TextUtils.TruncateAt.END);labels.addView(primary);
  TextView secondary=text(host.isEmpty()?"Открыть ссылку":(label.equals(host)?(n.body.startsWith("https://")?"HTTPS · Открыть сайт":"HTTP · Открыть сайт"):host),13,MUTED,false);secondary.setSingleLine(true);secondary.setEllipsize(TextUtils.TruncateAt.END);labels.addView(secondary);r.addView(labels,new LinearLayout.LayoutParams(0,-2,1));return r;
 }
 private void switchTab(int t){tab=t;query="";prefs.edit().putInt("tab",t).apply();showHome();}
 private String name(Store.Note n){if(n.secure&&!allowed(n))return n.kind==0?"🔒 Защищённая ссылка":"🔒 Защищённая заметка";if(!n.title.trim().isEmpty())return n.title.trim();if(n.kind==0&&!n.body.trim().isEmpty())return n.body.trim();if(!n.body.trim().isEmpty())return n.body.trim().split("\n",2)[0];return n.kind==0?"Новая ссылка":"Без названия";}
 private void renderList(){if(list==null||editing>0)return;refreshHomeActions();list.removeAllViews();List<Store.Note> notes=store.list(tab,query);if(notes.isEmpty()){gap(list,32);TextView t=text(query.isEmpty()?(tab==0?"Здесь будут ваши ссылки":"Здесь будут ваши заметки"):"Ничего не найдено",17,MUTED,false);t.setGravity(Gravity.CENTER);list.addView(t);return;}
  for(Store.Note n:notes){boolean selected=selectedIds.contains(n.id);LinearLayout card=row();card.setMinimumHeight(dp(66));card.setBackground(selected?border(SELECTED,12,ACCENT):bg(CARD,12));card.setPadding(dp(12),dp(7),0,dp(7));
   LinearLayout content=vert();if(n.kind==0&&!n.secure&&validLink(n.body)){content.addView(linkPreview(n));}else{TextView t=text((n.pinned?"•  ":"")+name(n),16,TEXT,true);t.setMaxLines(2);t.setEllipsize(TextUtils.TruncateAt.END);content.addView(t);if(!n.secure&&!n.title.isEmpty()&&!n.body.isEmpty()){TextView summary=text(n.body,14,MUTED,false);summary.setMaxLines(2);summary.setEllipsize(TextUtils.TruncateAt.END);content.addView(summary);}
    int count=n.secure?0:n.attachmentCount;if(count>0)content.addView(text("Вложения: "+count,12,MUTED,false));}
   card.addView(content,new LinearLayout.LayoutParams(0,-2,1));if(!selectedIds.isEmpty()&&!n.secure)addIcon(card,selected?"check":"circle","Выбрать",selected?ACCENT:MUTED,()->toggleSelection(n));else addIcon(card,"more","Действия",MUTED,()->noteMenu(n));
   click(card,()->{if(!selectedIds.isEmpty())toggleSelection(n);else if(!n.secure&&n.kind==0&&validLink(n.body))openLink(n.body);else showEditor(n.id);});card.setOnLongClickListener(v->{tick(v);toggleSelection(n);return true;});list.addView(card);gap(list,7);}
 }
 private boolean validLink(String s){try{Uri u=Uri.parse(s.trim());return ("https".equalsIgnoreCase(u.getScheme())||"http".equalsIgnoreCase(u.getScheme()))&&u.getHost()!=null;}catch(Exception e){return false;}}
 private void openLink(String s){if(!validLink(s)){toast("Введите полную ссылку http:// или https://");return;}try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(s.trim())));}catch(ActivityNotFoundException e){toast("Браузер не найден");}}
 private void noteMenu(Store.Note n){if(dictating||importing){toast("Сначала завершите текущее действие");return;}if(!allowed(n)){showEditor(n.id);return;}ArrayList<String> actions=new ArrayList<>(Arrays.asList("Редактировать",n.pinned?"Открепить":"Закрепить","Поделиться текстом"));if(n.secure)actions.add("Снять защиту");actions.add("Удалить");new AlertDialog.Builder(this).setTitle(name(n)).setItems(actions.toArray(new String[0]),(d,w)->{String choice=actions.get(w);if(w==0)showEditor(n.id);else if(w==1){store.pin(n);renderList();}else if(w==2)shareText(store.get(n.id));else if(choice.equals("Снять защиту"))toggleProtection(n);else if(choice.equals("Удалить"))alert("Удалить?","Заметка и её вложения будут удалены.",()->{if(editing==n.id)stopPlayer();store.delete(n.id);if(editing==n.id){editing=-1;showHome();}else renderList();});}).show();}
 private static final int MONO=7001, PLAIN=7002, FONT=7003, RULE=7004;
 private final class MonoSpan extends android.text.style.MetricAffectingSpan{
  final String type; final boolean link;
  MonoSpan(){this(NoteFormatting.THEME);}
  MonoSpan(boolean link){this(link?NoteFormatting.LINK:NoteFormatting.THEME);}
  MonoSpan(String type){this.type=type;this.link=NoteFormatting.LINK.equals(type);}
  @Override public void updateDrawState(TextPaint p){if(link){p.setUnderlineText(true);p.setColor(ACCENT);}else{p.setTypeface(Typeface.MONOSPACE);if(NoteFormatting.NO_FILL.equals(type)){p.bgColor=Color.TRANSPARENT;p.setColor(TEXT);}else{p.bgColor=CARD;p.setColor(TEXT);}}}
  @Override public void updateMeasureState(TextPaint p){if(!link)p.setTypeface(Typeface.MONOSPACE);}
 }
 private final class SizeSpan extends android.text.style.MetricAffectingSpan{
  final int size;SizeSpan(int size){this.size=size;}
  private void apply(TextPaint p){p.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,size,getResources().getDisplayMetrics()));}
  @Override public void updateDrawState(TextPaint p){apply(p);}
  @Override public void updateMeasureState(TextPaint p){apply(p);}
 }
 private final class DividerSpan extends android.text.style.ReplacementSpan{
  final int colorIndex; final EditText editor;
  DividerSpan(EditText editor,int colorIndex){this.editor=editor;this.colorIndex=colorIndex;}
  @Override public int getSize(android.graphics.Paint p,CharSequence text,int a,int b,android.graphics.Paint.FontMetricsInt fm){int width=editor.getWidth()-editor.getTotalPaddingLeft()-editor.getTotalPaddingRight();return Math.max(dp(36),width>0?width:dp(140));}
  @Override public void draw(android.graphics.Canvas c,CharSequence text,int a,int b,float x,int top,int y,int bottom,android.graphics.Paint p){int old=p.getColor();float stroke=p.getStrokeWidth();p.setColor(MUTED);p.setStrokeWidth(dp(1.5f));float cy=(top+bottom)/2f;c.drawLine(x,cy,x+getSize(p,text,a,b,null),cy,p);p.setColor(old);p.setStrokeWidth(stroke);}
 }
 private boolean pasteSmart(EditText editor){
  if(!unlocked||editor!=body||editing<=0)return false;
  boolean handled=false;
  try{
   android.content.ClipboardManager clipboard=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
   // Read the clipboard only in response to the user's standard Paste action.
   ClipData clip=clipboard==null?null:clipboard.getPrimaryClip();
   if(clip==null||clip.getItemCount()!=1)return false;
   CharSequence pasted=clip.getItemAt(0).getText();if(pasted==null)return false;
   String value=pasted.toString();SmartPaste.Match match=SmartPaste.classify(value);
   if(match.kind==SmartPaste.Kind.TEXT)return false;
   Editable e=editor.getText();int a=Math.min(editor.getSelectionStart(),editor.getSelectionEnd()),b=Math.max(editor.getSelectionStart(),editor.getSelectionEnd());
   if(a<0||b>e.length())return false;
   editor.beginBatchEdit();try{
    handled=true; // Once editing begins, never re-paste through the fallback.
    e.replace(a,b,value);
    int end=a+value.length();if(end<=e.length()&&e.subSequence(a,end).toString().equals(value)){
     int startStyle=a+match.start,endStyle=a+match.end;
     clearSmartRange(e,startStyle,endStyle);
     e.setSpan(new MonoSpan(match.kind==SmartPaste.Kind.LINK),startStyle,endStyle,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
    editor.setSelection(Math.min(end,e.length()));
   }finally{editor.endBatchEdit();}
   flush();editor.invalidate();return true;
  }catch(RuntimeException ex){return handled;}
 }
 private void clearSmartRange(Editable e,int a,int b){
  for(MonoSpan span:e.getSpans(a,b,MonoSpan.class)){
   int x=e.getSpanStart(span),y=e.getSpanEnd(span);if(x>=b||y<=a)continue;
   e.removeSpan(span);if(!span.link){if(x<a)e.setSpan(new MonoSpan(span.type),x,a,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);if(y>b)e.setSpan(new MonoSpan(span.type),b,y,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);}
  }
 }
 private void applyMonoRanges(EditText editor,String ranges){Editable e=editor.getText();for(NoteFormatting.Range r:NoteFormatting.read(ranges,e)){Object span=r.type.startsWith("s")?new SizeSpan(Integer.parseInt(r.type.substring(1))):r.type.startsWith("d")?new DividerSpan(editor,Integer.parseInt(r.type.substring(1))):new MonoSpan(r.type);e.setSpan(span,r.start,r.end,span instanceof SizeSpan&&r.start==0&&r.end==e.length()?Spanned.SPAN_INCLUSIVE_INCLUSIVE:Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);}}
 private String monoRanges(Editable value){ArrayList<NoteFormatting.Range> ranges=new ArrayList<>();for(MonoSpan span:value.getSpans(0,value.length(),MonoSpan.class))ranges.add(new NoteFormatting.Range(value.getSpanStart(span),value.getSpanEnd(span),span.type));for(SizeSpan span:value.getSpans(0,value.length(),SizeSpan.class))ranges.add(new NoteFormatting.Range(value.getSpanStart(span),value.getSpanEnd(span),"s"+span.size));for(DividerSpan span:value.getSpans(0,value.length(),DividerSpan.class))ranges.add(new NoteFormatting.Range(value.getSpanStart(span),value.getSpanEnd(span),"d"+span.colorIndex));return NoteFormatting.write(ranges,value);}
 private boolean sizeStripOpen(){return sizeStrip!=null&&sizeStrip.getVisibility()==View.VISIBLE;}
 private void finishEditorSelection(EditText editor,int caret){
  if(editor!=body)return;
  boolean selected=editor.getSelectionStart()!=editor.getSelectionEnd();
  android.view.ActionMode mode=noteSelectionMode;noteSelectionMode=null;
  if(mode!=null)mode.finish();
  if(selected||mode!=null)editor.setSelection(Math.max(0,Math.min(caret,editor.length())));
 }
 private void dismissEditorFormatting(EditText editor){
  if(editor!=body||editing<=0)return;
  if(sizeStripOpen())sizeStrip.setVisibility(View.GONE);
  finishEditorSelection(editor,Math.max(editor.getSelectionStart(),editor.getSelectionEnd()));flush();
 }
 private boolean insideView(View v,float x,float y){
  if(v==null||!v.isShown())return false;int[] loc=new int[2];v.getLocationOnScreen(loc);
  return x>=loc[0]&&x<loc[0]+v.getWidth()&&y>=loc[1]&&y<loc[1]+v.getHeight();
 }
 // A blank tap commits the current edit without navigating away from the note.
 private boolean isBlankEditorTap(EditText editor,float x,float y){
  if(!insideView(editorScroll,x,y)||insideView(editorToolbar,x,y)||insideView(sizeStrip,x,y)||insideView(title,x,y)||insideView(files,x,y))return false;
  if(!insideView(editor,x,y))return true;
  if(editor.length()==0)return false; // The empty field must remain easy to focus.
  android.text.Layout layout=editor.getLayout();if(layout==null)return false;
  int[] loc=new int[2];editor.getLocationOnScreen(loc);
  float ly=y-loc[1]-editor.getTotalPaddingTop()+editor.getScrollY();
  // Taps on a text line (including its trailing whitespace) still position the cursor.
  return ly>=layout.getHeight()+dp(4);
 }
 private void resumeEditorInput(EditText editor){
  if(editor!=body||editing<=0||dictating||importing)return;
  editorReadyToResume=false;
  editor.requestFocus();editor.setCursorVisible(true);editor.setSelection(editor.length());
  editor.post(()->{
   if(editor!=body||!editor.hasFocus()||dictating||importing)return;
   InputMethodManager imm=(InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
   imm.showSoftInput(editor,InputMethodManager.SHOW_IMPLICIT);
   WindowInsetsController controller=editor.getWindowInsetsController();
   if(controller!=null)controller.show(WindowInsets.Type.ime());
  });
 }
 @Override public boolean dispatchTouchEvent(MotionEvent ev){
  int action=ev.getActionMasked();
  if(action==MotionEvent.ACTION_DOWN){
   dismissTapEditor=null;saveOnBlankTap=false;resumeOnBlankTap=false;
   if(editing>0&&body!=null&&!dictating&&!importing){
    saveOnBlankTap=isBlankEditorTap(body,ev.getRawX(),ev.getRawY());
    boolean formatting=(noteSelectionMode!=null||body.getSelectionStart()!=body.getSelectionEnd()||sizeStripOpen())
      &&!insideView(editorToolbar,ev.getRawX(),ev.getRawY())&&!insideView(sizeStrip,ev.getRawX(),ev.getRawY());
    resumeOnBlankTap=saveOnBlankTap&&editorReadyToResume&&!formatting&&!body.hasFocus()&&(title==null||!title.hasFocus());
    if(saveOnBlankTap||formatting){dismissTapEditor=body;dismissTapX=ev.getRawX();dismissTapY=ev.getRawY();}
   }
  }else if(action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_DOWN) dismissTapEditor=null;
  if(dismissTapEditor!=null&&(action==MotionEvent.ACTION_MOVE||action==MotionEvent.ACTION_UP)){
   int slop=ViewConfiguration.get(this).getScaledTouchSlop();
   if(Math.abs(ev.getRawX()-dismissTapX)>slop||Math.abs(ev.getRawY()-dismissTapY)>slop)dismissTapEditor=null;
  }
  EditText target=action==MotionEvent.ACTION_UP?dismissTapEditor:null;
  boolean tap=target!=null&&target==body&&ev.getEventTime()-ev.getDownTime()<ViewConfiguration.getLongPressTimeout();
  boolean done=tap&&saveOnBlankTap&&isBlankEditorTap(target,ev.getRawX(),ev.getRawY())&&!dictating&&!importing;
  boolean resume=done&&resumeOnBlankTap;
  if(action==MotionEvent.ACTION_UP){dismissTapEditor=null;saveOnBlankTap=false;resumeOnBlankTap=false;}
  if(done){
   // Cancel the child's gesture so a blank tap cannot also move the cursor or reopen the IME.
   MotionEvent cancel=MotionEvent.obtain(ev);cancel.setAction(MotionEvent.ACTION_CANCEL);
   try{super.dispatchTouchEvent(cancel);}finally{cancel.recycle();}
   if(resume){resumeEditorInput(target);return true;}
   // End the IME composition without changing the text or leaving the editor.
   android.view.inputmethod.BaseInputConnection.removeComposingSpans(target.getText());
   dismissEditorFormatting(target);
   root.requestFocus();
   ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);
   flush();editorReadyToResume=true;return true;
  }
  boolean handled=super.dispatchTouchEvent(ev);
  if(tap&&target==body)dismissEditorFormatting(target);
  return handled;
 }
 private boolean validSelection(EditText editor,int a,int b){return editor==body&&editing>0&&a>=0&&b>a&&b<=editor.length();}
 private void formatMono(EditText editor,int a,int b,String type){if(!validSelection(editor,a,b))return;editorReadyToResume=false;Editable e=editor.getText();clearSmartRange(e,a,b);if(type!=null)e.setSpan(new MonoSpan(type),a,b,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);dismissEditorFormatting(editor);editor.invalidate();}
 private void toggleMono(EditText editor,int a,int b){
  if(editor!=body||editing<=0)return;
  Editable e=editor.getText();
  if(!validSelection(editor,a,b)){int[] range=NoteFormatting.lineRange(e,Math.max(0,b));a=range[0];b=range[1];}
  if(!validSelection(editor,a,b)||e.subSequence(a,b).toString().trim().isEmpty()||NoteFormatting.DIVIDER.contentEquals(e.subSequence(a,b))){toast("Выделите текст");return;}
  int covered=a;while(covered<b){int next=covered;for(MonoSpan span:e.getSpans(covered,b,MonoSpan.class))if(!span.link&&e.getSpanStart(span)<=covered)next=Math.max(next,e.getSpanEnd(span));if(next==covered)break;covered=next;}
  formatMono(editor,a,b,covered>=b?null:NoteFormatting.THEME);
 }
 private void updateSize(EditText editor,int start,int end,int size){
  if(!validSelection(editor,start,end))return;Editable e=editor.getText();
  for(SizeSpan span:e.getSpans(start,end,SizeSpan.class)){int x=e.getSpanStart(span),y=e.getSpanEnd(span);if(x>=end||y<=start)continue;e.removeSpan(span);if(x<start)e.setSpan(new SizeSpan(span.size),x,start,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);if(y>end)e.setSpan(new SizeSpan(span.size),end,y,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);}
  if(size!=17)e.setSpan(new SizeSpan(size),start,end,start==0&&end==e.length()?Spanned.SPAN_INCLUSIVE_INCLUSIVE:Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);editor.requestLayout();editor.invalidate();if(savePending!=null)handler.removeCallbacks(savePending);savePending=()->flush();handler.postDelayed(savePending,300);
 }
 private void toggleSize(EditText editor,int a,int b){
  if(editor!=body||sizeStrip==null||editing<=0)return;editorReadyToResume=false;
  if(sizeStrip.getVisibility()==View.VISIBLE){sizeStrip.setVisibility(View.GONE);flush();return;}
  final int start=validSelection(editor,a,b)?a:0,end=validSelection(editor,a,b)?b:editor.length();
  finishEditorSelection(editor,b);flush();
  int current=end==0?emptyTextSize:17;for(SizeSpan span:editor.getText().getSpans(start,Math.min(end,start+1),SizeSpan.class))if(editor.getText().getSpanStart(span)<=start&&editor.getText().getSpanEnd(span)>start){current=span.size;break;}
  sizeStrip.removeAllViews();TextView value=text(String.valueOf(current),14,TEXT,true);value.setGravity(Gravity.CENTER);value.setContentDescription("Текущий размер: "+current);
  SeekBar bar=new SeekBar(this);bar.setMax(14);bar.setProgress(current-14);bar.setContentDescription("Ползунок размера текста");bar.setProgressTintList(android.content.res.ColorStateList.valueOf(MUTED));bar.setThumbTintList(android.content.res.ColorStateList.valueOf(TEXT));
  sizeStrip.addView(bar,new LinearLayout.LayoutParams(0,dp(44),1));sizeStrip.addView(value,new LinearLayout.LayoutParams(dp(40),dp(44)));
  bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onStartTrackingTouch(SeekBar s){}public void onStopTrackingTouch(SeekBar s){flush();}public void onProgressChanged(SeekBar s,int progress,boolean fromUser){if(!fromUser||editor!=body)return;int size=14+progress;value.setText(String.valueOf(size));value.setContentDescription("Текущий размер: "+size);if(end>start)updateSize(editor,start,end,size);else{emptyTextSize=size;editor.setTextSize(size);}}});
  sizeStrip.setVisibility(View.VISIBLE);
 }
 private void insertDivider(EditText editor,int cursor){
  if(editor!=body||editing<=0)return;editorReadyToResume=false;dismissEditorFormatting(editor);
  Editable e=editor.getText();int p=NoteFormatting.insertionAfterLine(e,cursor);boolean existingNewline=p<e.length();int start=existingNewline?p+1:p;String prefix=existingNewline||p==0?"":"\n";String value=prefix+NoteFormatting.DIVIDER+"\n";editor.beginBatchEdit();try{e.insert(start,value);int from=start+prefix.length();e.setSpan(new DividerSpan(editor,0),from,from+NoteFormatting.DIVIDER.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);editor.setSelection(Math.min(start+value.length(),e.length()));}finally{editor.endBatchEdit();}flush();editor.requestLayout();editor.invalidate();
 }
 private View formatButton(String caption,String label,Runnable action){
  FrameLayout touch=new FrameLayout(this);TextView glyph=text(caption,16,TEXT,true);glyph.setGravity(Gravity.CENTER);glyph.setBackground(border(CARD,24,LINE));touch.addView(glyph,new FrameLayout.LayoutParams(dp(34),dp(34),Gravity.CENTER));touch.setContentDescription(label);touch.setTooltipText(label);touch.setFocusable(true);click(touch,action);return touch;
 }
 private void addEditorAction(View action){editorToolbar.addView(action,new LinearLayout.LayoutParams(0,dp(48),1));}
 private void installMono(EditText editor){
  editor.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,orr,ob)->{if(r-l!=orr-ol){editor.requestLayout();editor.invalidate();}});
  editor.setCustomSelectionActionModeCallback(new android.view.ActionMode.Callback(){
   public boolean onCreateActionMode(android.view.ActionMode mode,Menu menu){noteSelectionMode=mode;menu.add(0,MONO,20,"Моно").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);menu.add(0,PLAIN,21,"Обычный");menu.add(0,FONT,22,"Размер текста");menu.add(0,RULE,23,"Разделитель");return true;}
   public boolean onPrepareActionMode(android.view.ActionMode mode,Menu menu){return false;}
   public boolean onActionItemClicked(android.view.ActionMode mode,MenuItem item){int id=item.getItemId();if(id==MONO||id==PLAIN||id==FONT||id==RULE){int a=Math.min(editor.getSelectionStart(),editor.getSelectionEnd()),b=Math.max(editor.getSelectionStart(),editor.getSelectionEnd());mode.finish();if(id==MONO)toggleMono(editor,a,b);else if(id==PLAIN)formatMono(editor,a,b,null);else if(id==FONT)toggleSize(editor,a,b);else insertDivider(editor,b);return true;}return false;}
   public void onDestroyActionMode(android.view.ActionMode mode){if(noteSelectionMode==mode)noteSelectionMode=null;}
  });
  editor.setOnTouchListener(new View.OnTouchListener(){float x,y;long t;boolean moved;
   public boolean onTouch(View v,MotionEvent event){int action=event.getActionMasked();if(action==MotionEvent.ACTION_DOWN){x=event.getX();y=event.getY();t=event.getEventTime();moved=false;}else if(action==MotionEvent.ACTION_MOVE){if(Math.abs(event.getX()-x)>dp(8)||Math.abs(event.getY()-y)>dp(8))moved=true;}else if(action==MotionEvent.ACTION_UP&&!moved&&event.getEventTime()-t<250&&editor.getSelectionStart()==editor.getSelectionEnd()){
    android.text.Layout layout=editor.getLayout();if(layout==null)return false;float lx=event.getX()-editor.getTotalPaddingLeft()+editor.getScrollX(),ly=event.getY()-editor.getTotalPaddingTop()+editor.getScrollY();if(ly<0||ly>=layout.getHeight())return false;int line=layout.getLineForVertical((int)ly);if(lx<layout.getLineLeft(line)||lx>layout.getLineRight(line))return false;int offset=layout.getOffsetForHorizontal(line,lx);Editable e=editor.getText();
    for(MonoSpan span:e.getSpans(Math.max(0,offset-1),Math.min(e.length(),offset+1),MonoSpan.class)){int a=e.getSpanStart(span),b=e.getSpanEnd(span);if(offset>=a&&offset<b){String value=e.subSequence(a,b).toString();if(span.link){if(SmartPaste.classify(value).kind!=SmartPaste.Kind.LINK)return false;openLink(value);}else copyText(value);tick(editor);return true;}}
   }return false;}
  });
 }
 private void showEditor(long id){if(!unlocked){showAppLock();return;}if(editing!=id)stopPlayer();flush();Store.Note n=store.get(id);if(n==null){showHome();return;}if(!allowed(n)){showHome();authenticateNote("Открыть защищённую заметку",()->{authorizedNote=id;showEditor(id);});return;}if(!n.secure)authorizedNote=-1;editing=id;settingsOpen=false;settingsPage=0;tab=n.kind;secureWindow(n.secure);setupRoot(true);LinearLayout h=row();addIcon(h,"back","Назад",TEXT,this::back);TextView label=text((n.secure?"🔒 ":"")+(n.kind==0?"Ссылка":"Заметка"),20,TEXT,true);pad(label,8,0);h.addView(label,new LinearLayout.LayoutParams(0,-2,1));root.addView(h);gap(root,10);
  ScrollView scroll=new ScrollView(this);editorScroll=scroll;scroll.setFillViewport(true);LinearLayout content=vert();scroll.addView(content);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
  title=input("Название",false);title.setTextSize(22);title.setTypeface(Typeface.create("sans-serif-medium",0));title.setText(n.title);if(n.kind==1&&!n.title.isEmpty())content.addView(title);body=input(n.kind==0?"https://…":"Текст заметки",n.kind==1,n.kind==1);if(n.kind==0){body.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);body.setBackground(bg(CARD,12));body.setHint("Вставить ссылку");}body.setText(n.body);if(n.kind==1){applyMonoRanges(body,n.mono);installMono(body);}body.setSelectAllOnFocus(false);body.setOnFocusChangeListener((v,focused)->{if(focused)editorReadyToResume=false;});title.setOnFocusChangeListener((v,focused)->{if(focused)editorReadyToResume=false;});body.setLongClickable(true);body.setMinHeight(dp(n.kind==0?48:132));content.addView(body);gap(content,10);files=vert();content.addView(files);renderFiles();
  TextWatcher watcher=new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int b,int c){if(sizeStrip!=null)sizeStrip.setVisibility(View.GONE);if(savePending!=null)handler.removeCallbacks(savePending);savePending=()->flush();handler.postDelayed(savePending,300);}public void afterTextChanged(Editable e){if(body!=null&&e==body.getText()&&e.length()>0&&emptyTextSize!=17){int size=emptyTextSize;emptyTextSize=17;body.setTextSize(17);updateSize(body,0,e.length(),size);}for(DividerSpan span:e.getSpans(0,e.length(),DividerSpan.class)){int a=e.getSpanStart(span),b=e.getSpanEnd(span);if(a<0||b<=a||!NoteFormatting.DIVIDER.contentEquals(e.subSequence(a,b)))e.removeSpan(span);}}};title.addTextChangedListener(watcher);body.addTextChangedListener(watcher);
  gap(root,6);divider(root);gap(root,5);editorToolbar=row();
  if(n.kind==1){
   sizeStrip=row();sizeStrip.setBackground(bg(CARD,14));sizeStrip.setVisibility(View.GONE);root.addView(sizeStrip,new LinearLayout.LayoutParams(-1,dp(44)));
   addEditorAction(iconButton("clip","Добавить файл",MUTED,()->{dismissEditorFormatting(body);pick();}));
   addEditorAction(formatButton("Aa","Размер текста",()->toggleSize(body,Math.min(body.getSelectionStart(),body.getSelectionEnd()),Math.max(body.getSelectionStart(),body.getSelectionEnd()))));
   addEditorAction(formatButton("М","Моно",()->toggleMono(body,Math.min(body.getSelectionStart(),body.getSelectionEnd()),Math.max(body.getSelectionStart(),body.getSelectionEnd()))));
   addEditorAction(formatButton("Р","Добавить разделитель",()->insertDivider(body,Math.max(0,body.getSelectionEnd()))));
   addEditorAction(iconButton("more","Действия",MUTED,()->{dismissEditorFormatting(body);Store.Note now=store.get(editing);if(now!=null)noteMenu(now);}));
   addEditorAction(iconButton("check","Готово",ACCENT,this::back));
   View mic=iconButton("mic","Голосовой ввод",BG,()->{dismissEditorFormatting(body);liveVoice();});mic.setBackground(bg(ACCENT,26));editorToolbar.addView(mic,new LinearLayout.LayoutParams(dp(52),dp(52)));
  }else{
   addIcon(editorToolbar,"clip","Добавить файл",ACCENT,this::pick);editorToolbar.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));addIcon(editorToolbar,"link","Открыть ссылку",ACCENT,()->openLink(body.getText().toString()));
   addIcon(editorToolbar,"more","Действия",MUTED,()->{flush();Store.Note now=store.get(editing);if(now!=null)noteMenu(now);});addIcon(editorToolbar,"check","Готово",ACCENT,this::back);
  }
  root.addView(editorToolbar);root.setFocusableInTouchMode(true);root.requestFocus();editorReadyToResume=true;
 }
 private void voiceIdle(){if(liveButton!=null){if(liveButton.getParent() instanceof android.view.ViewGroup)((android.view.ViewGroup)liveButton.getParent()).removeView(liveButton);liveButton=null;micButton=null;recordButton=null;}}
 private void flush(){if(savePending!=null){handler.removeCallbacks(savePending);savePending=null;}if(editing>0&&title!=null&&body!=null){String t=title.getText().toString(),b=body.getText().toString();Store.Note n=store.get(editing);String ranges=monoRanges(body.getText());if(n!=null&&(!t.equals(n.title)||!b.equals(n.body)||!ranges.equals(n.mono))){store.save(editing,t,b,ranges);updateTabletTitle(n,t,b);}}}
 private void back(){if(dictating){if(!dictationStopping)alert("Отменить диктовку?","Текущий текст не будет добавлен.",()->stopDictation(false));return;}if(importing){toast("Подождите, сохраняем вложения");return;}stopDictation(false);flush();if(editing>0)store.pruneEmpty(editing);((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);showHome();}
 @Override public void onBackPressed(){if(editing>0&&body!=null&&!dictating&&(noteSelectionMode!=null||sizeStripOpen())){dismissEditorFormatting(body);return;}if(!selectedIds.isEmpty()){selectedIds.clear();renderList();}else if(settingsPage==2||settingsPage==3)settings();else if(settingsOpen)showHome();else if(editing>0&&unlocked)back();else super.onBackPressed();}
 private void shareText(Store.Note n){if(!allowed(n))return;String out=n.kind==0||n.title.isEmpty()?n.body:n.title+"\n"+n.body;startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,out),"Поделиться"));}
 private Uri uri(Store.Attachment a){return Uri.parse("content://pro.veor.notes.attachments/"+a.id);}
 private String size(long n){return android.text.format.Formatter.formatShortFileSize(this,n);}
 private void renderFiles(){if(files==null||editing<0)return;files.removeAllViews();for(Store.Attachment a:store.files(editing)){if(isPhoto(a)){renderPhoto(a);continue;}if(isVoice(a)){renderVoiceAttachment(a);continue;}LinearLayout r=row();r.setBackground(bg(CARD,12));pad(r,12,8);LinearLayout labels=vert();String displayName=a.name.startsWith("Голосовая запись ")?"Голосовая запись":a.name;TextView t=text(displayName,15,TEXT,true);t.setMaxLines(2);labels.addView(t);labels.addView(text(a.mime.equals("audio/wav")&&a.name.startsWith("Голосовая запись ")?String.format(java.util.Locale.ROOT,"%d:%02d",Math.max(0,a.size-44)/32000/60,Math.max(0,a.size-44)/32000%60)+" · "+size(a.size):size(a.size),12,MUTED,false));r.addView(labels,new LinearLayout.LayoutParams(0,-2,1));addIcon(r,"more","Действия с файлом",MUTED,()->attachmentMenu(a));r.setOnClickListener(v->openFile(a));files.addView(r);gap(files,7);}}
 private ImageButton playingVoiceButton;private String playingVoiceId;
 private boolean isVoice(Store.Attachment a){return "audio/wav".equals(a.mime)&&a.name.startsWith("Голосовая запись ");}
 private void renderVoiceAttachment(Store.Attachment a){long note=editing;LinearLayout card=row();card.setBackground(bg(CARD,22));pad(card,8,4);ImageButton play=(ImageButton)iconButton("play","Воспроизвести голосовое",BG,()->{});play.setBackground(bg(ACCENT,22));card.addView(play,new LinearLayout.LayoutParams(dp(42),dp(42)));click(play,()->toggleVoiceAttachment(a,play));VoiceWave w=new VoiceWave(this,ACCENT);LinearLayout.LayoutParams wp=new LinearLayout.LayoutParams(0,dp(34),1);wp.setMargins(dp(8),0,dp(6),0);card.addView(w,wp);long sec=VoiceWav.seconds(store.file(a.id));card.addView(text(String.format(Locale.ROOT,"%d:%02d",sec/60,sec%60),13,TEXT,true));if(player!=null&&a.id.equals(playingVoiceId)){playingVoiceButton=play;if(player.isPlaying()){play.setImageDrawable(icon("pause",BG));play.setContentDescription("Приостановить голосовое");}}addIcon(card,"more","Действия с голосовым",MUTED,()->attachmentMenu(a));files.addView(card);gap(files,8);io.execute(()->{float[] levels=new float[24];try(RandomAccessFile in=new RandomAccessFile(store.file(a.id),"r")){long samples=Math.max(0,(in.length()-44)/2);for(int j=0;j<levels.length;j++){long center=samples*j/levels.length;in.seek(44+center*2);int count=(int)Math.min(512,samples-center);long sum=0;for(int k=0;k<count;k++){int x=(short)(in.readUnsignedByte()|(in.readUnsignedByte()<<8));sum+=(long)x*x;}levels[j]=count==0?0:(float)Math.min(1,Math.sqrt(sum/(double)count)/4500.0);}}catch(IOException|RuntimeException ignored){}runOnUiThread(()->{if(unlocked&&editing==note&&card.getParent()==files)w.setLevels(levels);});});}
 private void toggleVoiceAttachment(Store.Attachment a,ImageButton control){if(player!=null&&a.id.equals(playingVoiceId)){if(player.isPlaying()){player.pause();control.setImageDrawable(icon("play",BG));control.setContentDescription("Воспроизвести голосовое");}else{player.start();control.setImageDrawable(icon("pause",BG));control.setContentDescription("Приостановить голосовое");}return;}stopPlayer();try{player=new MediaPlayer();player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());player.setDataSource(store.file(a.id).getAbsolutePath());player.prepare();playingVoiceId=a.id;playingVoiceButton=control;player.setOnCompletionListener(m->{if(player==m)stopPlayer();});player.start();control.setImageDrawable(icon("pause",BG));control.setContentDescription("Приостановить голосовое");}catch(Exception e){stopPlayer();toast("Не удалось воспроизвести голосовое");}}
 private boolean isPhoto(Store.Attachment a){return a.mime.startsWith("image/")||a.name.toLowerCase(java.util.Locale.ROOT).matches(".*\\.(jpg|jpeg|png|webp|heic|heif|gif|bmp|avif)$");}
 private android.graphics.Bitmap photoBitmap(Store.Attachment a,int max){try{return android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(store.file(a.id)),(decoder,info,source)->{int w=info.getSize().getWidth(),h=info.getSize().getHeight();float scale=Math.min(1f,(float)max/Math.max(w,h));decoder.setTargetSize(Math.max(1,Math.round(w*scale)),Math.max(1,Math.round(h*scale)));decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);});}catch(IOException|RuntimeException|OutOfMemoryError e){return null;}}
 private void renderPhoto(Store.Attachment a){long note=editing;FrameLayout card=new FrameLayout(this);card.setBackground(bg(CARD,14));card.setClipToOutline(true);ImageView img=new ImageView(this);img.setScaleType(ImageView.ScaleType.FIT_CENTER);img.setAdjustViewBounds(true);img.setContentDescription("Открыть фото");img.setMaxHeight(dp(250));card.addView(img,new FrameLayout.LayoutParams(-1,-2));TextView placeholder=text("Фото",15,MUTED,false);placeholder.setGravity(Gravity.CENTER);card.addView(placeholder,new FrameLayout.LayoutParams(-1,dp(96)));View more=iconButton("more","Действия с фото",TEXT,()->attachmentMenu(a));more.setBackground(bg(CARD,20));FrameLayout.LayoutParams mp=new FrameLayout.LayoutParams(dp(42),dp(42),Gravity.TOP|Gravity.END);mp.setMargins(0,dp(6),dp(6),0);card.addView(more,mp);click(card,()->viewPhoto(a));files.addView(card);gap(files,8);io.execute(()->{android.graphics.Bitmap bitmap=photoBitmap(a,900);runOnUiThread(()->{if(!unlocked||editing!=note||card.getParent()!=files)return;if(bitmap!=null){placeholder.setVisibility(View.GONE);img.setImageBitmap(bitmap);}else{placeholder.setText(a.name);}});});}
 private void viewPhoto(Store.Attachment a){if(!unlocked||editing!=a.note)return;long note=editing;Dialog d=new Dialog(this,android.R.style.Theme_Material_NoActionBar);photoDialog=d;FrameLayout layout=new FrameLayout(this);layout.setBackgroundColor(Color.BLACK);ImageView img=new ImageView(this);img.setScaleType(ImageView.ScaleType.FIT_CENTER);layout.addView(img,new FrameLayout.LayoutParams(-1,-1));View close=iconButton("back","Закрыть фото",Color.WHITE,d::dismiss);close.setBackground(bg(0x99333333,24));FrameLayout.LayoutParams cp=new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.TOP|Gravity.START);cp.setMargins(dp(12),dp(12),0,0);layout.addView(close,cp);d.setContentView(layout);Store.Note n=store.get(note);if(n!=null&&n.secure||prefs.getBoolean("app_lock",false))d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);d.setOnDismissListener(x->{if(photoDialog==d)photoDialog=null;});d.show();d.getWindow().setLayout(-1,-1);io.execute(()->{android.graphics.Bitmap bitmap=photoBitmap(a,2000);runOnUiThread(()->{if(!unlocked||editing!=note||photoDialog!=d||!d.isShowing())return;if(bitmap==null){d.dismiss();toast("Не удалось открыть фото");return;}img.setImageBitmap(bitmap);});});}
 private void attachmentMenu(Store.Attachment a){new AlertDialog.Builder(this).setTitle(a.name).setItems(new String[]{"Открыть","Поделиться файлом","Удалить"},(d,w)->{if(w==0)openFile(a);if(w==1){Uri u=uri(a);Intent i=new Intent(Intent.ACTION_SEND).setType(a.mime).putExtra(Intent.EXTRA_STREAM,u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);i.setClipData(ClipData.newRawUri(a.name,u));startActivity(Intent.createChooser(i,"Поделиться файлом"));}if(w==2)alert("Удалить вложение?",a.name,()->{if(a.id.equals(playingVoiceId))stopPlayer();store.remove(a);renderFiles();});}).show();}
 private void openFile(Store.Attachment a){if(isPhoto(a)){viewPhoto(a);return;}if(a.mime.startsWith("audio/")){playAudio(a);return;}Uri u=uri(a);Intent i=new Intent(Intent.ACTION_VIEW).setDataAndType(u,a.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);i.setClipData(ClipData.newRawUri(a.name,u));try{startActivity(i);}catch(ActivityNotFoundException e){attachmentMenu(a);}}
 private void stopPlayer(){if(playingVoiceButton!=null){playingVoiceButton.setImageDrawable(icon("play",BG));playingVoiceButton.setContentDescription("Воспроизвести голосовое");playingVoiceButton=null;}playingVoiceId=null;if(player!=null){MediaPlayer old=player;player=null;try{old.stop();}catch(Exception ignored){}try{old.release();}catch(Exception ignored){}}}
 private void playAudio(Store.Attachment a){stopPlayer();try{player=new MediaPlayer();playingVoiceId=a.id;player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());player.setDataSource(store.file(a.id).getAbsolutePath());player.prepare();
  LinearLayout layout=vert();pad(layout,16,8);TextView time=text("0:00",16,TEXT,true);layout.addView(time);SeekBar bar=new SeekBar(this);bar.setMax(player.getDuration());layout.addView(bar);TextView play=button("Пауза",ACCENT,()->{if(player==null)return;if(player.isPlaying()){player.pause();}else{player.start();}});layout.addView(play);
  bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onStartTrackingTouch(SeekBar s){}public void onStopTrackingTouch(SeekBar s){}public void onProgressChanged(SeekBar s,int n,boolean from){if(from&&player!=null)player.seekTo(n);}});
  AlertDialog dialog=new AlertDialog.Builder(this).setTitle(a.name).setView(layout).setPositiveButton("Закрыть",null).create();dialog.setOnDismissListener(d->stopPlayer());dialog.show();
  player.setOnCompletionListener(m->{if(player!=null)player.seekTo(0);});player.start();
  Runnable ticker=new Runnable(){public void run(){if(player==null||!dialog.isShowing())return;try{int pos=player.getCurrentPosition()/1000;int total=player.getDuration()/1000;time.setText(String.format(java.util.Locale.ROOT,"%d:%02d / %d:%02d",pos/60,pos%60,total/60,total%60));bar.setProgress(player.getCurrentPosition());play.setText(player.isPlaying()?"Пауза":"Воспроизвести");handler.postDelayed(this,250);}catch(Exception ignored){}}};handler.post(ticker);
 }catch(Exception e){stopPlayer();toast("Не удалось воспроизвести аудио");}}
 private void pick(){if(importing||dictating){toast("Сначала завершите текущее действие");return;}flush();pickNote=editing;external=true;Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);try{startActivityForResult(i,PICK);}catch(Exception e){external=false;toast("Выбор файлов недоступен");}}
 @Override protected void onActivityResult(int req,int result,Intent data){super.onActivityResult(req,result,data);if(req==PICK){external=false;if(result==RESULT_OK&&data!=null){ArrayList<Uri> uris=uris(data);long id=pickNote;Store.Note n=store.get(id);if(n!=null){Runnable complete=()->{if(n.secure&&authorizedNote!=id){authenticateNote("Добавить в защищённую заметку",()->{authorizedNote=id;showEditor(id);importFiles(id,uris);});}else{if(editing!=id)showEditor(id);importFiles(id,uris);}};if(!unlocked)afterAppUnlock=complete;else complete.run();}}}}
 private ArrayList<Uri> uris(Intent i){LinkedHashSet<Uri> u=new LinkedHashSet<>();if(i.getData()!=null)u.add(i.getData());if(i.getClipData()!=null)for(int j=0;j<i.getClipData().getItemCount();j++){Uri f=i.getClipData().getItemAt(j).getUri();if(f!=null)u.add(f);}try{if(Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())){ArrayList<Uri> many=i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);if(many!=null)u.addAll(many);}else{Uri single=i.getParcelableExtra(Intent.EXTRA_STREAM);if(single!=null)u.add(single);}}catch(Exception ignored){}ArrayList<Uri> out=new ArrayList<>();for(Uri f:u)if("content".equals(f.getScheme())&&!"pro.veor.notes.attachments".equals(f.getAuthority()))out.add(f);return out;}
 private void consume(){if(!unlocked||!isShare(pending))return;Intent i=pending;pending=null;setIntent(new Intent(this,MainActivity.class));ArrayList<Uri> uf=uris(i);CharSequence cs=null;String subject=null;try{cs=i.getCharSequenceExtra(Intent.EXTRA_TEXT);subject=i.getStringExtra(Intent.EXTRA_SUBJECT);}catch(RuntimeException ignored){}String s=cs==null?"":cs.toString();if(uf.isEmpty()&&s.isEmpty())return;int kind=uf.isEmpty()&&validLink(s)?0:1;long id=store.create(kind,subject==null?"":subject,s);showEditor(id);if(!uf.isEmpty())importFiles(id,uf);}
 private void importFiles(long id,List<Uri> us){if(us.isEmpty()||id<0)return;if(importing){toast("Импорт уже выполняется");return;}importing=true;toast("Сохраняем файлы…");io.execute(()->{int ok=0;for(Uri u:us){try{store.add(id,u);ok++;}catch(Exception ignored){}}int count=ok;runOnUiThread(()->{importing=false;if(unlocked&&editing==id)renderFiles();toast("Сохранено: "+count+" из "+us.size());});});}
 private boolean micPermission(int code){if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)return true;if(prefs.getBoolean("mic_requested",false)&&!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)){microphoneSettings();return false;}prefs.edit().putBoolean("mic_requested",true).apply();requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},code);return false;}
 @Override public void onRequestPermissionsResult(int req,String[] p,int[] g){super.onRequestPermissionsResult(req,p,g);if(req==MIC_SETTINGS){toast(g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED?"Доступ к микрофону разрешён":"Доступ к микрофону не предоставлен");return;}if(unlocked&&editing>0&&g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED){if(req==MIC_LIVE)liveVoice();}else toast("Нужен доступ к микрофону");}
 private LinearLayout voicePanel;private EditText voicePreview;private TextView voiceTimer,voiceStatus;private int speechRetries,voiceCaret;
 private final Set<VoiceCapture> pendingAudio=new HashSet<>();private ScrollView voiceScroll;private ImageButton sendControl,textControl;private VoiceWave wave;private VoiceCapture capture;private File voiceTemp;private boolean captureDone,captureOk,speechDone,savingVoice,dualMode;private long voiceStarted,voiceNote;private int voiceIntent;private final VoiceDraft voiceDraft=new VoiceDraft();private String voicePartial="";private boolean updatingVoicePreview;
 private final int VOICE_CONTINUE=0,VOICE_COMMIT=1,VOICE_AUDIO=2;
 private void buildVoicePanel(){
  editorToolbar.setVisibility(View.GONE);voicePanel=vert();voiceStatus=text("",13,MUTED,false);voiceStatus.setVisibility(View.GONE);voicePanel.addView(voiceStatus);LinearLayout previewRow=row();previewRow.setGravity(Gravity.BOTTOM);
  voiceScroll=new ScrollView(this){@Override protected void onMeasure(int ws,int hs){int max=dp(getResources().getConfiguration().screenHeightDp<550?96:160);int mode=MeasureSpec.getMode(hs),size=MeasureSpec.getSize(hs);super.onMeasure(ws,MeasureSpec.makeMeasureSpec(mode==MeasureSpec.UNSPECIFIED?max:Math.min(max,size),MeasureSpec.AT_MOST));}};voiceScroll.setBackground(border(CARD,22,LINE));voicePreview=input("Говорите…",true);voicePreview.setTextSize(18);voicePreview.setFocusableInTouchMode(true);voicePreview.setFocusable(true);voicePreview.setCursorVisible(true);voicePreview.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){}public void afterTextChanged(Editable e){if(dictating&&!updatingVoicePreview)voiceDraft.userEdit(e.toString());}});voicePreview.setMinHeight(dp(48));voicePreview.setGravity(Gravity.CENTER_VERTICAL);voicePreview.setLineSpacing(dp(3),1f);pad(voicePreview,14,12);voiceScroll.addView(voicePreview);previewRow.addView(voiceScroll,new LinearLayout.LayoutParams(0,-2,1));
  textControl=(ImageButton)iconButton("note","Отправить как текст",ACCENT,()->finishVoice(VOICE_COMMIT));textControl.setBackground(bg(CARD,22));LinearLayout.LayoutParams tp=new LinearLayout.LayoutParams(dp(44),dp(44));tp.setMargins(dp(8),0,0,dp(2));previewRow.addView(textControl,tp);voicePanel.addView(previewRow);gap(voicePanel,8);
  LinearLayout actions=row();actions.setBackground(bg(CARD,25));pad(actions,10,0);voiceTimer=text("●  0:00",14,TEXT,true);voiceTimer.setGravity(Gravity.CENTER_VERTICAL);actions.addView(voiceTimer,new LinearLayout.LayoutParams(dp(76),dp(48)));wave=new VoiceWave(this,ACCENT);actions.addView(wave,new LinearLayout.LayoutParams(0,dp(28),1));TextView cancel=button("Отмена",MUTED,()->stopDictation(false));cancel.setBackground(bg(Color.TRANSPARENT,20));cancel.setTextSize(13);actions.addView(cancel,new LinearLayout.LayoutParams(-2,dp(44)));
  LinearLayout bottom=row();bottom.addView(actions,new LinearLayout.LayoutParams(0,dp(48),1));View separation=new View(this);bottom.addView(separation,new LinearLayout.LayoutParams(dp(8),1));sendControl=(ImageButton)iconButton("send","Отправить как голосовое",BG,()->finishVoice(VOICE_AUDIO));sendControl.setBackground(bg(ACCENT,25));bottom.addView(sendControl,new LinearLayout.LayoutParams(dp(50),dp(50)));voicePanel.addView(bottom);root.addView(voicePanel);
 }
 private void liveVoice(){if(dictating||body==null||!micPermission(MIC_LIVE))return;stopPlayer();flush();speechRetries=0;
  voiceCaret=body.hasFocus()?body.getSelectionEnd():body.length();
  ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);
  dictating=true;dictationStopping=false;voiceIntent=VOICE_CONTINUE;voiceNote=editing;voiceDraft.reset();voicePartial="";voiceStarted=SystemClock.elapsedRealtime();captureDone=false;captureOk=false;speechDone=false;savingVoice=false;dualMode=Build.VERSION.SDK_INT>=33;long token=++dictationId;buildVoicePanel();tickVoice(token);
  if(!dualMode){sendControl.setVisibility(View.GONE);startSpeechSession(token,null);return;}
  try{voiceTemp=File.createTempFile("voice-",".wav",getCacheDir());final long originalNote=voiceNote;final VoiceCapture[] holder=new VoiceCapture[1];VoiceCapture c=new VoiceCapture(voiceTemp,new VoiceCapture.Callbacks(){
   private boolean valid(){return dictating&&dictationId==token&&capture==holder[0];}
   public void level(float level){handler.post(()->{if(valid()&&wave!=null)wave.level(level);});}
   public void speechUnavailable(){handler.post(()->{if(valid()){SpeechRecognizer sr=recognizer;recognizer=null;if(sr!=null){try{sr.cancel();}catch(RuntimeException ignored){}endSpeechSession(sr);}speechDone=true;speechWarning();maybeFinish(token);}});}
   public void finished(File f,boolean ok){handler.post(()->{if(pendingAudio.remove(holder[0])){
    if(ok)saveAudioFile(f,originalNote,token);
    else{f.delete();toast("Не удалось записать голос");}
    return;
   }
   if(!valid()){f.delete();return;}capture=null;captureDone=true;captureOk=ok;if(voiceIntent==VOICE_CONTINUE){voiceMessage(ok?"Запись завершена":"Не удалось записать звук");}maybeFinish(token);});}
  });holder[0]=c;capture=c;startSpeechSession(token,c.speechInput());c.start();
  }catch(IOException|RuntimeException e){if(voiceTemp!=null)voiceTemp.delete();voiceTemp=null;capture=null;dualMode=false;sendControl.setVisibility(View.GONE);startSpeechSession(token,null);}
 }
 private Intent speechIntent(ParcelFileDescriptor input){Intent i=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_LANGUAGE,"ru-RU").putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true).putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,1).putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,false);
  if(Build.VERSION.SDK_INT>=33){i.putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING,RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY);i.putExtra(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS,false);i.putExtra(RecognizerIntent.EXTRA_ENABLE_BIASING_DEVICE_CONTEXT,false);if(input!=null){i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE,input);i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT,1);i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING,AudioFormat.ENCODING_PCM_16BIT);i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE,VoiceCapture.RATE);i.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION,RecognizerIntent.EXTRA_AUDIO_SOURCE);}}return i;}
 private void startSpeechSession(long token,ParcelFileDescriptor input){if(!dictating||dictationId!=token||dictationStopping||recognizer!=null)return;try{ComponentName chosen=ComponentName.unflattenFromString(prefs.getString("speech_provider",""));final SpeechRecognizer sr=chosen==null?SpeechRecognizer.createSpeechRecognizer(this):SpeechRecognizer.createSpeechRecognizer(this,chosen);recognizer=sr;speechDone=false;sr.setRecognitionListener(new RecognitionListener(){
  private String lastSegment="";
  private boolean current(){return dictating&&dictationId==token&&recognizer==sr;}
  public void onReadyForSpeech(Bundle b){if(current())voiceMessage("");}public void onBeginningOfSpeech(){}public void onRmsChanged(float r){if(current()&&!dualMode&&wave!=null)wave.level(Math.max(0,Math.min(1,r/12f)));}public void onBufferReceived(byte[] b){}public void onEndOfSpeech(){}public void onEvent(int t,Bundle b){}
  public void onPartialResults(Bundle b){if(current()){String next=speechText(b);if(!next.isEmpty()&&!next.equals(voicePartial)){speechRetries=0;voicePartial=next;voiceDraft.partial(next);renderVoice();}}}
  public void onSegmentResults(Bundle b){if(current()){String value=speechText(b);if(!value.isEmpty()){speechRetries=0;lastSegment=value;commitPhrase(value,true);}}}
  public void onEndOfSegmentedSession(){if(current()){commitPhrase(voicePartial,false);speechTerminated(sr,token,false);}}
  public void onResults(Bundle b){if(!current())return;String result=speechText(b);if(!result.isEmpty()&&!(voicePartial.isEmpty()&&result.equals(lastSegment)))commitPhrase(result,true);else if(!voicePartial.isEmpty())commitPhrase(voicePartial,false);speechTerminated(sr,token,false);}
  public void onError(int err){if(!current())return;commitPhrase(voicePartial,false);boolean retry=err==SpeechRecognizer.ERROR_NETWORK||err==SpeechRecognizer.ERROR_NETWORK_TIMEOUT||err==SpeechRecognizer.ERROR_RECOGNIZER_BUSY||err==SpeechRecognizer.ERROR_SERVER;
   boolean failure=err!=SpeechRecognizer.ERROR_NO_MATCH&&err!=SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
   if(failure&&retry&&!dictationStopping&&speechRetries<2){speechRetries++;voiceMessage("Восстанавливаю распознавание…");failure=false;}
   speechTerminated(sr,token,failure);}
 });sr.startListening(speechIntent(input));}catch(RuntimeException e){if(recognizer!=null)endSpeechSession(recognizer);speechDone=true;if(capture!=null)capture.disableSpeech();speechWarning();}}
 private void voiceMessage(String message){
  if(voiceStatus==null)return;
  voiceStatus.setText(message);voiceStatus.setVisibility(message.isEmpty()?View.GONE:View.VISIBLE);
 }
 private void speechWarning(){voiceMessage(capture!=null?"Распознавание прервано · запись звука продолжается":"Распознавание остановлено");}
 private void speechTerminated(SpeechRecognizer sr,long token,boolean error){endSpeechSession(sr);speechDone=true;if(voiceIntent!=VOICE_CONTINUE){maybeFinish(token);return;}if(error){if(capture!=null)capture.disableSpeech();speechWarning();return;}handler.postDelayed(()->{if(!dictating||dictationId!=token||dictationStopping)return;if(dualMode){if(capture==null)return;try{startSpeechSession(token,capture.renewSpeech());}catch(IOException e){capture.disableSpeech();speechWarning();}}else startSpeechSession(token,null);},speechRetries==0?180:700*speechRetries);}
 private void endSpeechSession(SpeechRecognizer sr){if(recognizer==sr)recognizer=null;try{sr.destroy();}catch(RuntimeException ignored){}}
 private void finishVoice(int intent){if(!dictating||dictationStopping)return;voiceIntent=intent;dictationStopping=true;long token=dictationId;if(intent==VOICE_AUDIO&&(!dualMode||voiceTemp==null)){dictationStopping=false;voiceIntent=VOICE_CONTINUE;toast("Голосовая запись недоступна");return;}
  if(intent==VOICE_AUDIO){SpeechRecognizer sr=recognizer;recognizer=null;if(sr!=null){try{sr.cancel();}catch(RuntimeException ignored){}endSpeechSession(sr);}speechDone=true;}
  if(capture!=null)capture.stop();else if(!dualMode&&recognizer!=null){try{recognizer.stopListening();}catch(RuntimeException e){endSpeechSession(recognizer);speechDone=true;}}
  maybeFinish(token);handler.postDelayed(()->{if(dictating&&dictationId==token&&dictationStopping&&voiceIntent==VOICE_COMMIT){if(recognizer!=null){endSpeechSession(recognizer);}speechDone=true;maybeFinish(token);}},3500);
 }
 private void saveAudioFile(File file,long note,long token){
  io.execute(()->{
   boolean ok=false;
   try(InputStream in=new FileInputStream(file)){
    store.copy(note,"Голосовая запись "+System.currentTimeMillis()+".wav","audio/wav",in);ok=true;
   }catch(IOException|RuntimeException ignored){}finally{file.delete();}
   boolean saved=ok;
   runOnUiThread(()->{
    if(dictating&&dictationId==token)stopDictation(false);
    if(!isDestroyed()&&unlocked&&editing==note)renderFiles();
    if(!saved)toast("Не удалось сохранить запись");
   });
  });
 }
 private void maybeFinish(long token){if(!dictating||dictationId!=token||!dictationStopping||savingVoice)return;if(dualMode&&!captureDone)return;if(voiceIntent==VOICE_AUDIO){if(!captureOk||voiceTemp==null){toast("Не удалось записать голос");stopDictation(false);return;}savingVoice=true;File file=voiceTemp;long note=voiceNote;voiceTemp=null;saveAudioFile(file,note,token);return;}if(voiceIntent==VOICE_COMMIT&&speechDone){String draft=voiceDraft.display().trim();if(draft.isEmpty()){dictationStopping=false;voiceIntent=VOICE_CONTINUE;if(dualMode&&captureOk)voiceMessage("Текст не распознан. Можно сохранить голосовое");else{stopDictation(false);toast("Текст не распознан. Попробуйте ещё раз");}return;}commitDraft(draft);}}
 private void tickVoice(long token){if(!dictating||token!=dictationId)return;long tenth=Math.max(0,(SystemClock.elapsedRealtime()-voiceStarted)/100);if(captureDone||(speechDone&&!dualMode&&voiceStatus!=null&&voiceStatus.getVisibility()==View.VISIBLE&&speechRetries==0))return;if(voiceTimer!=null){SpannableString label=new SpannableString(String.format(java.util.Locale.ROOT,"● %d:%02d",tenth/600,(tenth/10)%60));label.setSpan(new android.text.style.ForegroundColorSpan(0xffdb6464),0,1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);voiceTimer.setText(label);}handler.postDelayed(()->tickVoice(token),1000);}
 private String speechText(Bundle b){if(b==null)return "";ArrayList<String> a=b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);if(a==null)return "";for(String candidate:a)if(candidate!=null&&!candidate.trim().isEmpty())return candidate.replaceAll("[ \t]+"," ").trim();return "";}
 private String joined(String a,String b){return b.isEmpty()?a:a.isEmpty()||Character.isWhitespace(a.charAt(a.length()-1))?a+b:a+" "+b;}
 private void commitPhrase(String text,boolean confirmed){String status=voiceDraft.finish(text,confirmed&&!text.isEmpty());voicePartial="";renderVoice();if(status!=null)toast(status);}
 private void renderVoice(){if(voicePreview==null)return;String draft=voiceDraft.display();Editable e=voicePreview.getText();String old=e.toString();if(old.equals(draft))return;int prefix=0,max=Math.min(old.length(),draft.length());while(prefix<max&&old.charAt(prefix)==draft.charAt(prefix))prefix++;int suffix=0;while(suffix<old.length()-prefix&&suffix<draft.length()-prefix&&old.charAt(old.length()-1-suffix)==draft.charAt(draft.length()-1-suffix))suffix++;int oldEnd=old.length()-suffix,newEnd=draft.length()-suffix;int start=voicePreview.getSelectionStart(),end=voicePreview.getSelectionEnd();boolean focused=voicePreview.hasFocus();updatingVoicePreview=true;try{e.replace(prefix,oldEnd,draft,prefix,newEnd);if(focused&&start==old.length()&&end==old.length()&&android.view.inputmethod.BaseInputConnection.getComposingSpanStart(e)<0){voicePreview.setSelection(e.length());}else if(focused&&start>=0&&end>=0){int a=mapVoiceCaret(start,prefix,oldEnd,newEnd),b=mapVoiceCaret(end,prefix,oldEnd,newEnd);voicePreview.setSelection(Math.max(0,Math.min(e.length(),a)),Math.max(0,Math.min(e.length(),b)));}else{voicePreview.setSelection(e.length());}}finally{updatingVoicePreview=false;}if(!focused&&voiceScroll!=null)voiceScroll.post(()->{if(voiceScroll!=null)voiceScroll.fullScroll(View.FOCUS_DOWN);});}
 private int mapVoiceCaret(int pos,int prefix,int oldEnd,int newEnd){if(pos<=prefix)return pos;if(pos>=oldEnd)return pos+newEnd-oldEnd;return Math.min(pos,newEnd);}
 private void interruptVoice(){
  if(!dictating)return;
  if(voiceIntent==VOICE_AUDIO&&capture!=null)pendingAudio.add(capture);
  String draft=voiceDraft.display().trim();
  if(dictating&&voiceIntent!=VOICE_AUDIO&&!draft.isEmpty())commitDraft(draft);
  else stopDictation(false);
 }
 private void commitDraft(String draft){if(editing==voiceNote&&body!=null&&!draft.isEmpty()){
  Editable e=body.getText();
  int at=body.hasFocus()?body.getSelectionEnd():voiceCaret;
  if(at<0||at>e.length())at=e.length();
  int prev=at-1;
  while(prev>=0&&Character.isWhitespace(e.charAt(prev))&&e.charAt(prev)!='\n')prev--;
  if(prev<0||".!?…\n".indexOf(e.charAt(prev))>=0){int first=draft.codePointAt(0);draft=new String(Character.toChars(Character.toUpperCase(first)))+draft.substring(Character.charCount(first));}
  if(at>0&&!Character.isWhitespace(e.charAt(at-1))&&"([«".indexOf(e.charAt(at-1))<0&&".,;:!?)]»".indexOf(draft.charAt(0))<0)draft=" "+draft;
  int end=at+draft.length();
  if(at<e.length()&&!Character.isWhitespace(e.charAt(at))&&".,;:!?)]»".indexOf(e.charAt(at))<0)draft+=" ";
  e.insert(at,draft);body.setSelection(Math.min(end,e.length()));flush();
 }stopDictation(false);}
 private void stopDictation(boolean unused){if(!dictating&&recognizer==null&&capture==null)return;dictating=false;dictationStopping=false;voiceIntent=VOICE_CONTINUE;dictationId++;VoiceCapture current=capture;capture=null;if(current!=null)current.stop();else if(voiceTemp!=null)voiceTemp.delete();voiceTemp=null;if(recognizer!=null){SpeechRecognizer sr=recognizer;recognizer=null;try{sr.cancel();sr.destroy();}catch(Exception ignored){}}if(voicePanel!=null&&voicePanel.getParent() instanceof android.view.ViewGroup)((android.view.ViewGroup)voicePanel.getParent()).removeView(voicePanel);savingVoice=false;voicePanel=null;voicePreview=null;voiceTimer=null;voiceStatus=null;voiceScroll=null;wave=null;textControl=null;sendControl=null;if(editorToolbar!=null)editorToolbar.setVisibility(View.VISIBLE);voiceDraft.reset();voicePartial="";}
 @Override protected void onStart(){super.onStart();foreground=true;}
 @Override protected void onResume(){super.onResume();if(updates!=null&&unlocked)handler.post(()->updates.resume());if(!unlocked&&!appLockPrompted&&!authenticating)handler.post(()->{if(!unlocked&&!isFinishing())requestAppUnlock();});}
 @Override protected void onPause(){flush();super.onPause();}
 @Override protected void onStop(){foreground=false;stopPlayer();interruptVoice();flush();if(photoDialog!=null){photoDialog.dismiss();photoDialog=null;}if(authorizedNote!=-1&&!authenticating){authorizedNote=-1;showHome();}super.onStop();}
 @Override protected void onDestroy(){stopDictation(false);flush();if(authSignal!=null)authSignal.cancel();super.onDestroy();}
}
