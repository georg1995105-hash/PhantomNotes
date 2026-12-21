package pro.veor.notes;
import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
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
 private static int systemPalette(Context c){
  return (c.getResources().getConfiguration().uiMode&android.content.res.Configuration.UI_MODE_NIGHT_MASK)==android.content.res.Configuration.UI_MODE_NIGHT_YES?0:5;
 }
 private static int spaceIndex(Context c){
  int i=c.getSharedPreferences("settings",MODE_PRIVATE).getInt("theme",0);
  if(i==6)return systemPalette(c);
  return i>=0&&i<PALETTES.length?i:0;
 }
 static int[] spacePalette(Context c){return PALETTES[spaceIndex(c)].clone();}
 static void spaceTheme(Activity a){a.setTheme(a.getResources().getIdentifier(THEME_STYLES[spaceIndex(a)],"style",a.getPackageName()));}
 private void applyPalette(){themeIndex=prefs.getInt("theme",0);if(themeIndex<0||themeIndex>6)themeIndex=0;int index=themeIndex==6?systemPalette(this):themeIndex;int[] c=PALETTES[index];BG=c[0];CARD=c[1];ACCENT=c[2];TEXT=c[3];MUTED=c[4];LINE=c[5];SELECTED=c[6];lightTheme=index>=4;setTheme(getResources().getIdentifier(THEME_STYLES[index],"style",getPackageName()));}
 private void applySystemBars(){getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);getWindow().getDecorView().setSystemUiVisibility(lightTheme?View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR:0);}

 private static final int PICK=31,MIC_DICTATE=32,MIC_RECORD=33,MIC_LIVE=34,MIC_SETTINGS=35,PEER_SAVE_OUTPUT=36;
 private final Handler handler=new Handler(Looper.getMainLooper());
 private static final ExecutorService io=Executors.newSingleThreadExecutor();
 private static final java.util.concurrent.atomic.AtomicBoolean exportsCleaned=new java.util.concurrent.atomic.AtomicBoolean();
 private static final ExecutorService pinChecks=Executors.newSingleThreadExecutor();
 private static final ExecutorService noteWrites=Executors.newSingleThreadExecutor();
 private Store store; private android.content.SharedPreferences prefs; private NotesUpdate updates;
 private LinearLayout root,files,editorToolbar,sizeStrip; private ScrollView editorScroll; private int emptyTextSize=17;
 private android.view.ActionMode noteSelectionMode; private EditText dismissTapEditor; private float dismissTapX,dismissTapY; private boolean saveOnBlankTap,editorReadyToResume,resumeOnBlankTap;
 private EditText title,body,search; private TextView micButton,recordButton,liveButton;
 private long editing=-1,authorizedNote=-1; private final LinkedHashSet<Long> selectedIds=new LinkedHashSet<>(); private LinearLayout homeActions; private TextView homeTitle; private View homeCreate,homeSpace; private boolean dictationStopping; private int voiceMode; private long dictationId; private int tab=1; private boolean unlocked,authenticating,importing,dictating,recording,departed,settingsOpen;
 private String query="",baseText="",partial="";
 private SpaceHub peerHub;
 private TextView peerNotesHint;
 private final Runnable peerNotesChanged=()->refreshPeerRows(false);
 private final Map<String,Long> peerRowIds=new HashMap<>();
 private long nextPeerRowId=-2;
 private List<SpacePeerNotes.Note> knownPeerRows=Collections.emptyList();
 private Future<?> peerSearch;
 private int peerSearchEpoch;
 private String expandedPeerRow,peerQuery;
 private AlertDialog peerMenu;
 private SpacePeerNotes.Note menuNote;
 private ActionMode peerSelectionMode;
 private boolean tvUi,peerPlaybackResumed;
 private MediaPlayer peerPlayer;
 private PeerCard peerAudioCard,peerPdfCard,peerHtmlCard;
 private SpaceNotePhoto peerAudioTrack;
 private MediaDataSource peerAudioSource;
 private AutoCloseable peerAudioWatch;
 private java.util.concurrent.atomic.AtomicBoolean peerAudioScope;
 private PendingPeerOriginal peerOriginal;
 private static final java.util.concurrent.ThreadPoolExecutor peerOriginalWriter=new java.util.concurrent.ThreadPoolExecutor(
  0,1,10,java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.SynchronousQueue<>());
 private TextView peerAudioControl;
 private static String peerKey(SpacePeerNotes.Note note){return note.peer+":"+note.id;}

 private SpeechRecognizer recognizer; private MediaPlayer player; private MediaRecorder recorder; private File recordingFile;
 private CancellationSignal authSignal; private Intent pending; private final Runnable savePending=()->saveEditor(true);
 private volatile long saveRevision;
 private boolean editorSaveNotice,voiceSaveNotice,htmlReader,restoreHtmlReader,readerPreviousStatusVisible;
 private int readerPreviousFlags,readerPreviousBehavior,readerPreviousSoftInput,readerPreviousCutout;
 private long recordStart; private long recordNote; private VoiceCapture live; private SpeechRecognizer liveRecognizer; private boolean liveStopping; private long liveNote; private String liveCommitted=""; private String livePartial="";
 private long pickNote=-1,pickChanged=-1; private Runnable afterAppUnlock; private Dialog photoDialog; private boolean appLockPrompted,foreground;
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
 private android.graphics.drawable.Drawable icon(String n,int color){int id=getResources().getIdentifier(n.startsWith("space_")?n:"i_"+n,"drawable",getPackageName());android.graphics.drawable.Drawable d=getDrawable(id).mutate();d.setTint(color);d.setBounds(0,0,dp(23),dp(23));return d;}
 private View iconButton(String n,String label,int color,Runnable action){ImageButton b=new ImageButton(this);b.setImageDrawable(icon(n,color));b.setScaleType(ImageView.ScaleType.CENTER_INSIDE);b.setBackground(bg(Color.TRANSPARENT,20));b.setContentDescription(label);b.setTooltipText(label);click(b,action);b.setPadding(dp(12),dp(12),dp(12),dp(12));b.setForeground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x2299aabb),null,bg(Color.WHITE,12)));return b;}
 private void addIcon(LinearLayout l,String n,String label,int color,Runnable a){l.addView(iconButton(n,label,color,a),new LinearLayout.LayoutParams(dp(48),dp(48)));}
 private void divider(LinearLayout l){View v=new View(this);v.setBackgroundColor(LINE);l.addView(v,new LinearLayout.LayoutParams(-1,dp(1)));}
 private View nav(String label,String image,boolean active,Runnable action){
  LinearLayout item=vert();item.setMinimumHeight(dp(52));item.setGravity(Gravity.CENTER);
  ImageView i=new ImageView(this);i.setImageDrawable(icon(image,active?ACCENT:MUTED));
  item.addView(i,new LinearLayout.LayoutParams(dp(24),dp(24)));
  TextView t=text(label,12,active?ACCENT:MUTED,active);t.setGravity(Gravity.CENTER);
  item.addView(t,new LinearLayout.LayoutParams(-1,-2));
  item.setBackground(bg(active?SELECTED:Color.TRANSPARENT,16));
  item.setContentDescription(label);item.setSelected(active);click(item,action);item.setFocusable(true);
  if(SpaceAccess.tv(this))item.setOnFocusChangeListener((v,f)->{
   v.setBackground(f?border(active?SELECTED:CARD,16,ACCENT):bg(active?SELECTED:Color.TRANSPARENT,16));
  });
  return item;
 }
 private void createNote(){long id=store.create(tab,"","");showEditor(id);if(body!=null){EditText target=body;target.requestFocus();target.postDelayed(()->{if(body==target&&!dictating)((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(target,InputMethodManager.SHOW_IMPLICIT);},120);}}
 private void settingRow(LinearLayout panel,String iconName,String label,Runnable click){LinearLayout r=row();r.setMinimumHeight(dp(52));pad(r,6,3);ImageView i=new ImageView(this);i.setImageDrawable(icon(iconName,ACCENT));r.addView(i,new LinearLayout.LayoutParams(dp(26),dp(26)));TextView t=text(label,16,TEXT,false);pad(t,8,0);r.addView(t,new LinearLayout.LayoutParams(0,-2,1));ImageView arrow=new ImageView(this);arrow.setImageDrawable(icon("right",MUTED));r.addView(arrow,new LinearLayout.LayoutParams(dp(24),dp(24)));click(r,click);r.setFocusable(true);r.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33000000|(ACCENT&0xffffff)),null,bg(Color.WHITE,12)));panel.addView(r);divider(panel);}
 private void info(String titleText,String details){new AlertDialog.Builder(this).setTitle(titleText).setMessage(details).setPositiveButton("OK",null).show();}
 private TextView feedback;
 private final Runnable clearFeedback=()->{
  if(feedback!=null&&feedback.getParent() instanceof ViewGroup)((ViewGroup)feedback.getParent()).removeView(feedback);
  feedback=null;
 };
 private void toast(String msg){
  if(isFinishing()||isDestroyed()||!foreground)return;
  handler.removeCallbacks(clearFeedback);clearFeedback.run();
  if(msg.isEmpty())return;ViewGroup host=findViewById(android.R.id.content);
  if(!(host instanceof FrameLayout))return;
  TextView notice=text(msg,15,TEXT,true);
  notice.setGravity(Gravity.CENTER);notice.setMaxWidth(dp(440));pad(notice,18,13);
  notice.setBackground(border(CARD,20,ACCENT));notice.setElevation(dp(6));
  notice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
  FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
  lp.setMargins(dp(14),0,dp(14),dp(86));feedback=notice;
  host.addView(notice,lp);notice.setAlpha(0f);notice.animate().alpha(1f).setDuration(120).start();
  android.view.accessibility.AccessibilityManager am=getSystemService(android.view.accessibility.AccessibilityManager.class);
  handler.postDelayed(clearFeedback,am==null||Build.VERSION.SDK_INT<29?3000:am.getRecommendedTimeoutMillis(3000,android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT));
 }
 private final ArrayList<Dialog> noteDialogs=new ArrayList<>();
 private void trackDialog(Dialog d,long id){
  noteDialogs.removeIf(old->!old.isShowing());
  if(id>0&&authorizedNote==id&&d.getWindow()!=null)d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
  noteDialogs.add(d);
 }
 private void closeNoteDialogs(){
  for(Dialog d:new ArrayList<>(noteDialogs))if(d.isShowing())d.dismiss();
  noteDialogs.clear();
 }
 private void alert(String title,String message,Runnable yes){
  long id=editing;
  AlertDialog d=new AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Отмена",null)
   .setPositiveButton(title.startsWith("Удалить")?"Удалить":"Да",(dialog,w)->{
    if(unlocked&&foreground&&id==editing&&(id<0||allowed(store.get(id))))yes.run();
   }).show();
  trackDialog(d,id);
 }
 private EditText input(String hint,boolean multi){return input(hint,multi,false);}
 private EditText input(String hint,boolean multi,boolean smart){EditText e=smart?new EditText(this){
  @Override public boolean onTextContextMenuItem(int id){if(id==android.R.id.paste&&pasteSmart(this))return true;return super.onTextContextMenuItem(id);}
 }:new EditText(this);e.setTextColor(TEXT);e.setHintTextColor(MUTED);e.setHint(hint);e.setTextSize(17);e.setBackgroundColor(Color.TRANSPARENT);pad(e,12,10);e.setGravity(Gravity.TOP|Gravity.START);e.setInputType(android.text.InputType.TYPE_CLASS_TEXT|(multi?android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE|android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES:android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES));e.setSingleLine(!multi);return e;}
 @Override public void onCreate(Bundle b){prefs=getSharedPreferences("settings",MODE_PRIVATE);applyPalette();super.onCreate(b);tvUi=SpaceAccess.tv(this);if(exportsCleaned.compareAndSet(false,true)){Context app=getApplicationContext();io.execute(()->SpaceFiles.pruneInactiveCloudSaves(app));}applySystemBars();store=new Store(this);updates=new NotesUpdate(this,()->foreground&&unlocked&&editing<0&&!dictating&&!importing&&!authenticating&&noteDialogs.stream().noneMatch(Dialog::isShowing));tab=prefs.getInt("tab",1);pending=getIntent();unlocked=!prefs.getBoolean("app_lock",false);if(prefs.getBoolean("locked",false)){store.migrateGlobalLock();revokeUriPermission(Uri.parse("content://pro.veor.notes.attachments"),Intent.FLAG_GRANT_READ_URI_PERMISSION);prefs.edit().remove("locked").commit();}if(b!=null){editing=b.getLong("editing",-1);restoreHtmlReader=b.getBoolean("htmlReader",false);editorSaveNotice=b.getBoolean("editorSaveNotice",false);
   pickNote=b.getLong("pickNote",-1);pickChanged=b.getLong("pickChanged",-1);
   // A previous SEND intent may be redelivered when Android recreates us in the picker.
   if(pickNote>0){
    pending=null;
    // The result handler must authenticate a protected target exactly once.
    if(editing==pickNote){
     Store.Note target=store.get(pickNote);
     if(!allowed(target)||!target.matchesRevision(pickNote,pickChanged))editing=-1;
    }
   }
   tab=b.getInt("tab",tab);settingsPage=b.getInt("settingsPage",0);}int restoredPage=settingsPage;if(!unlocked){editing=-1;showAppLock();}else{display();if(restoredPage==2)appearance();else if(restoredPage==3)settings();else if(restoredPage==1)settings();}}
 @Override protected void onSaveInstanceState(Bundle b){flush();b.putLong("editing",editing);b.putBoolean("htmlReader",htmlReader);b.putBoolean("editorSaveNotice",editorSaveNotice);b.putLong("pickNote",pickNote);b.putLong("pickChanged",pickChanged);b.putInt("tab",tab);b.putInt("settingsPage",settingsPage);super.onSaveInstanceState(b);}
 @Override protected void onNewIntent(Intent i){super.onNewIntent(i);setIntent(i);if(!isShare(i))return;pending=i;if(!unlocked)return;if(authenticating&&authSignal!=null)authSignal.cancel();closeNoteDialogs();if(interruptVoice())consume();}
 private boolean isShare(Intent i){if(i==null)return false;String a=i.getAction();return Intent.ACTION_SEND.equals(a)||Intent.ACTION_SEND_MULTIPLE.equals(a)||Intent.ACTION_VIEW.equals(a);}
 private void display(){if(!unlocked){showAppLock();return;}long restored=editing;editing=-1;showHome();if(isShare(pending)){consume();return;}if(restored>0&&store.get(restored)!=null)openNote(restored,restoreHtmlReader);restoreHtmlReader=false;}
 private void setupRoot(){setupRoot(false);}
 private void setupRoot(boolean editor){if(htmlReader){htmlReader=false;readerChrome(false);}handler.removeCallbacks(clearFeedback);clearFeedback.run();if(noteSelectionMode!=null){noteSelectionMode.finish();noteSelectionMode=null;}dismissTapEditor=null;saveOnBlankTap=false;resumeOnBlankTap=false;editorReadyToResume=true;editorScroll=null;sizeStrip=null;emptyTextSize=17;root=vert();root.setBackgroundColor(BG);pad(root,16,8);
  cancelHomeSearch();resetPeerRows();search=null;searchBar=null;query="";
  homeList=null;homeActions=null;homeCreate=null;homeSpace=null;homeTitle=null;peerNotesHint=null;
  tabletList=null;tabletAdapter=null;tabletNotes=null;
  if(!editor){files=null;editorToolbar=null;setContentView(root);return;}
  LinearLayout panes=row();panes.setBackgroundColor(BG);
  tabletList=vert();tabletList.setBackgroundColor(CARD);
  panes.addView(tabletList,new LinearLayout.LayoutParams(dp(304),-1));
  panes.addView(root,new LinearLayout.LayoutParams(0,-1,1));
  updateTabletList(getResources().getConfiguration().screenWidthDp);
  setContentView(panes);refreshPeerRows(true);
 }
 private LinearLayout tabletList;
 private BaseAdapter tabletAdapter;
 private List<Store.Note> tabletNotes;
 private void updateTabletTitle(Store.Note note,String t,String b){
  if(tabletAdapter!=null&&updateTabletRow(tabletNotes,note,t,b))tabletAdapter.notifyDataSetChanged();
 }
 static boolean updateTabletRow(List<Store.Note> rows,Store.Note note,String t,String b){
  if(note.secure)return false;
  for(Store.Note item:rows)if(item.id==note.id){
   if(item.secure||(t.equals(item.title)&&b.equals(item.body)))return false;
   item.title=t;item.body=b;return true;
  }
  if(note.attachmentCount==0&&t.trim().isEmpty()&&b.trim().isEmpty())return false;
  note.title=t;note.body=b;
  int i=0;while(i<rows.size()&&rows.get(i).pinned)i++;
  rows.add(i,note);return true;
 }
 @Override public void onConfigurationChanged(android.content.res.Configuration config){
  super.onConfigurationChanged(config);
  updateTabletList(config.screenWidthDp);refreshPeerRows(false);
  if(homeList!=null)refreshHomeActions();
  if(tabletList!=null)pad(root,config.screenWidthDp<380?6:16,8);
 }
 private void updateTabletList(int widthDp){
  if(tabletList==null)return;
  tabletList.setVisibility(widthDp>=840?View.VISIBLE:View.GONE);
  if(widthDp<840)expandedPeerRow=null;
  if(widthDp<840||tabletList.getChildCount()>0)return;
  pad(tabletList,12,8);
  LinearLayout header=row();
  TextView heading=text(tab==0?"Ссылки":"Заметки",22,TEXT,true);
  heading.setGravity(Gravity.CENTER_VERTICAL);pad(heading,8,0);
  header.addView(heading,new LinearLayout.LayoutParams(0,dp(48),1));
  final LinearLayout pane=tabletList;
  addIcon(header,"plus",tab==0?"Новая ссылка":"Новая заметка",ACCENT,()->switchTabletNote(pane,-1));
  pane.addView(header);gap(pane,8);
  List<Store.Note> notes=store.list(tab);tabletNotes=notes;
  ListView rows=new ListView(this);rows.setDivider(null);
  tabletAdapter=new BaseAdapter(){
   public boolean hasStableIds(){return true;}
   public int getCount(){return notes.size()+knownPeerRows.size();}
   public Object getItem(int i){return i<notes.size()?notes.get(i):knownPeerRows.get(i-notes.size());}
   public long getItemId(int i){return noteRowId(getItem(i));}
   public int getViewTypeCount(){return 2;}
   public int getItemViewType(int i){return i<notes.size()?0:1;}
   public View getView(int i,View recycled,ViewGroup parent){
    Object item=getItem(i);
    if(item instanceof SpacePeerNotes.Note)return peerView((SpacePeerNotes.Note)item,recycled);
    Store.Note n=(Store.Note)item;boolean active=n.id==editing;
    TextView label=recycled==null?text("",16,TEXT,false):(TextView)recycled;
    label.setGravity(Gravity.CENTER_VERTICAL);label.setMinHeight(dp(56));pad(label,12,10);
    label.setMaxLines(2);label.setEllipsize(TextUtils.TruncateAt.END);
    label.setText((n.pinned?"•  ":"")+(n.secure?(n.kind==0?"🔒 Защищённая ссылка":"🔒 Защищённая заметка"):name(n)));
    label.setContentDescription((active?"Открыто · ":n.kind==0?"Редактировать ссылку · ":"Открыть · ")+label.getText());
    label.setBackground(active?border(SELECTED,12,ACCENT):null);label.setActivated(active);
    return label;
   }
  };rows.setAdapter(tabletAdapter);
  rows.setOnItemClickListener((parent,v,i,id)->{
   Object item=parent.getItemAtPosition(i);
   if(item instanceof SpacePeerNotes.Note)togglePeerCard((SpacePeerNotes.Note)item);
   else if(item instanceof Store.Note&&id==((Store.Note)item).id)switchTabletNote(pane,id);
  });
  rows.setOnItemLongClickListener((parent,v,i,id)->tvUi&&showPeerMenu(parent.getItemAtPosition(i)));
  addPeerMenuKey(rows);
  pane.addView(rows,new LinearLayout.LayoutParams(-1,0,1));
  for(int i=0;i<notes.size();i++)if(notes.get(i).id==editing){rows.setSelectionFromTop(i,dp(56));break;}
 }
 private void switchTabletNote(LinearLayout pane,long id){
  if(pane!=tabletList||!unlocked||authenticating||editing<=0||id==editing)return;
  if(dictating||recording||importing){toast("Сначала завершите текущее действие");return;}
  if(!flush())return;pruneCurrentBlank();
  ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);
  if(id<0)createNote();else openNote(id,true);
 }
 private int authTypes(){return BiometricManager.Authenticators.DEVICE_CREDENTIAL;}
 private boolean canAuthenticate(){return Build.VERSION.SDK_INT>=30&&getSystemService(BiometricManager.class).canAuthenticate(authTypes())==BiometricManager.BIOMETRIC_SUCCESS;}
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
 private void verifyNote(long id,String action,Runnable accepted){
  if(store.hasPin(id))new PinPrompt(id,accepted,null).show(null);
  else authenticateNote(action,()->{
   Store.Note current=store.get(id);
   if(current!=null&&current.secure&&!store.hasPin(id))accepted.run();
  });
 }
 private void changeProtection(long id,boolean remove){
  if(!flush())return;
  Store.Note n=store.get(id);
  if(!allowed(n))return;
  Runnable proceed=()->{
   if(remove)saveProtection(id,null,null);
   else new PinPrompt(id,null,null).show();
  };
  if(n.secure&&store.hasPin(id))new PinPrompt(id,proceed,null).show(remove?null:"Далее",remove?"Снять защиту":"Введите PIN-код");
  else if(n.secure)verifyNote(id,"Подтвердите смену защиты",proceed);
  else proceed.run();
 }
 private void saveProtection(long id,byte[] salt,byte[] digest){
  // Save while the current editor still has access. A new PIN revokes it.
  if(!flush())return;
  try{
   if(digest!=null)for(Store.Attachment a:store.files(id))
    revokeUriPermission(uri(a),Intent.FLAG_GRANT_READ_URI_PERMISSION);
   store.setPin(id,salt,digest);
  }catch(RuntimeException e){toast("Не удалось изменить защиту");return;}
  showHomeAfterFlush();toast(digest==null?"Защита снята":"PIN-код установлен");
 }
 private final class PinPrompt {
  final long id;
  final Runnable accepted;
  final String first;
  AlertDialog dialog;
  EditText field;
  TextView hint;
  boolean checking;
  PinPrompt(long id,Runnable accepted,String first){
   this.id=id;this.accepted=accepted;this.first=first;
  }
  void show(){show(first==null?"Далее":"Сохранить");}
  void show(String confirmation){show(confirmation,"Введите PIN-код");}
  void show(String confirmation,String prompt){
   boolean verify=accepted!=null;
   boolean autoSubmit=confirmation==null;
   LinearLayout box=vert();pad(box,24,8);
   field=new EditText(MainActivity.this);
   field.setContentDescription("PIN-код");
   field.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
   field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4)});
   field.setSaveEnabled(false);field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
   field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE|android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
   field.setGravity(Gravity.CENTER);field.setTextSize(26);field.setLetterSpacing(.35f);field.setTextColor(TEXT);
   box.addView(field);
   hint=text(verify?"Введите 4 цифры":first==null?"4 цифры. Если забудете код, восстановить доступ не получится.":"Введите тот же код ещё раз",15,MUTED,false);
   hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
   box.addView(hint);
   AlertDialog.Builder builder=new AlertDialog.Builder(MainActivity.this)
    .setTitle(verify?prompt:first==null?"Придумайте PIN-код":"Повторите PIN-код")
    .setView(box).setNegativeButton("Отмена",null);
   if(!autoSubmit)builder.setPositiveButton(confirmation,null);
   dialog=builder.create();
   dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
   dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
   dialog.setOnDismissListener(d->{field.setText("");noteDialogs.remove(dialog);});
   field.requestFocus();dialog.show();trackDialog(dialog,id);
   if(!autoSubmit)dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->enter());
   field.setOnEditorActionListener((v,a,e)->{if(!autoSubmit)enter();return true;});
   field.addTextChangedListener(new TextWatcher(){
    public void beforeTextChanged(CharSequence s,int start,int count,int after){}
    public void onTextChanged(CharSequence s,int start,int before,int count){
     if(count>0&&!checking&&active()){
      if(!field.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP))tick(field);
     }
    }
    public void afterTextChanged(Editable s){
     if(autoSubmit&&s.length()==4)enter();
    }
   });
  }
  boolean active(){return foreground&&unlocked&&!isDestroyed()&&dialog.isShowing();}
  void error(String message){
   hint.setText(message);hint.setTextColor(TEXT);
   field.setText("");checking=false;field.requestFocus();
  }
  void enter(){
   if(!active()||checking)return;
   String pin=field.getText().toString();
   if(!pin.matches("[0-9]{4}")){hint.setText("Нужно ровно 4 цифры");return;}
   if(accepted==null&&first==null){
    dialog.dismiss();new PinPrompt(id,null,pin).show();return;
   }
   if(first!=null&&!first.equals(pin)){error("Коды не совпадают. Повторите первый код");return;}
   checking=true;
   hint.postDelayed(()->{
    if(active()&&checking)hint.setText(accepted==null?"Сохраняем PIN-код…":"Проверяем PIN-код…");
   },180);
   pinChecks.execute(()->{
    try{
     if(accepted!=null){
      int result=store.checkPin(id,pin);
      runOnUiThread(()->{
       if(!active())return;
       if(result!=0){error(result<0?"Неверный PIN-код":"Повторите через "+result+" с");return;}
       dialog.dismiss();accepted.run();
      });
     }else{
      byte[] salt=new byte[16];new java.security.SecureRandom().nextBytes(salt);
      byte[] digest=NotePin.digest(id,salt,pin,true);
      runOnUiThread(()->{if(active()){dialog.dismiss();saveProtection(id,salt,digest);}});
     }
    }catch(Exception e){runOnUiThread(()->{if(active())error("PIN-код недоступен. Попробуйте ещё раз");});}
   });
  }
 }

 private void settings(){settingsOpen=true;settingsPage=1;setupRoot();if(unlocked&&editing<0)secureWindow(false);LinearLayout h=row();addIcon(h,"back","Назад",TEXT,this::showHome);TextView t=text("Настройки",23,TEXT,true);pad(t,8,0);h.addView(t,new LinearLayout.LayoutParams(0,dp(48),1));root.addView(h);gap(root,12);
  ScrollView scroll=new ScrollView(this);LinearLayout panel=vert();scroll.addView(panel);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
  settingRow(panel,"settings","Оформление · "+THEME_NAMES[themeIndex],this::appearance);
  settingRow(panel,"mic","Доступ к микрофону",this::microphoneSettings);
  settingRow(panel,"note","Словарь диктовки",this::voiceDictionary);
  settingRow(panel,"space_devices","Пространство",()->SpaceDevices.show(this,spacePalette(this)));
  settingRow(panel,"down","Проверить обновления",()->updates.check(true));
  settingRow(panel,"info","О приложении",()->info(applicationTitle(),"Заметки хранятся на этом устройстве. «Пространство» открывает доступ к файлам общего хранилища только после вашего разрешения. Блокировка экрана не является отдельным шифрованием файлов."));
 }
 private String applicationTitle(){
  try{return "Заметки "+getPackageManager().getPackageInfo(getPackageName(),0).versionName;}
  catch(PackageManager.NameNotFoundException e){return "Заметки";}
 }
 private void appearance(){
  settingsOpen=true;settingsPage=2;setupRoot();LinearLayout h=row();TextView t=text("Оформление",24,TEXT,true);h.addView(t,new LinearLayout.LayoutParams(0,dp(52),1));root.addView(h);
  ScrollView sc=new ScrollView(this);LinearLayout choices=vert();sc.addView(choices);root.addView(sc,new LinearLayout.LayoutParams(-1,0,1));
  for(int i=0;i<THEME_NAMES.length;i++){final int chosen=i;int[] c=PALETTES[i==6?systemPalette(this):i];LinearLayout r=row();r.setBackground(bg(CARD,16));pad(r,12,8);r.setMinimumHeight(dp(68));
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
 private void showHome(){if(!unlocked){showAppLock();return;}if(flush())showHomeAfterFlush();}
 private void showHomeAfterFlush(){stopPlayer();stopDictation(false);editing=-1;authorizedNote=-1;settingsOpen=false;selectedIds.clear();settingsPage=0;title=null;body=null;setupRoot();secureWindow(false);if(updates!=null)handler.post(()->updates.resume());
  LinearLayout header=row();homeTitle=text(tab==0?"Ссылки":"Заметки",26,TEXT,true);homeTitle.setGravity(Gravity.CENTER_VERTICAL);header.addView(homeTitle,new LinearLayout.LayoutParams(0,dp(52),1));homeTitle.setSingleLine();homeTitle.setEllipsize(TextUtils.TruncateAt.END);
  addIcon(header,"space_search",tab==0?"Поиск ссылок":"Поиск заметок",MUTED,this::toggleHomeSearch);
  addIcon(header,"settings","Настройки",MUTED,this::settings);root.addView(header);gap(root,8);
  searchBar=row();searchBar.setBackground(bg(CARD,16));searchBar.setVisibility(View.GONE);
  search=input(tab==0?"Название или адрес":"Текст или имя вложения",false);
  search.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
  search.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
  search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH|android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI|android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
  search.setOnEditorActionListener((v,action,event)->{
   if(action!=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)return false;
   hideSearchKeyboard();return true;
  });
  search.addTextChangedListener(new TextWatcher(){
   public void beforeTextChanged(CharSequence s,int start,int count,int after){}
   public void onTextChanged(CharSequence s,int start,int before,int count){}
   public void afterTextChanged(Editable s){
    String next=s.toString().trim();
    if(search==null||s!=search.getText()||query.equals(next))return;
    selectedIds.clear();query=next;renderList();homeList.setSelection(0);
   }
  });
  searchBar.addView(search,new LinearLayout.LayoutParams(0,dp(48),1));
  addIcon(searchBar,"space_clear","Очистить поиск",MUTED,()->{
   if(search.length()==0)toggleHomeSearch();else search.setText("");
  });
  LinearLayout.LayoutParams searchLayout=new LinearLayout.LayoutParams(-1,-2);
  searchLayout.bottomMargin=dp(8);root.addView(searchBar,searchLayout);
  peerNotesHint=text("Не все заметки с других устройств помещаются на этом устройстве.",14,MUTED,false);
  pad(peerNotesHint,4,6);peerNotesHint.setVisibility(View.GONE);root.addView(peerNotesHint);
  homeList=new ListView(this);homeList.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));homeList.setDividerHeight(dp(7));
  homeList.setItemsCanFocus(false);
  homeList.setOnItemClickListener((parent,view,position,id)->{
   if(parent!=homeList||editing>0||!unlocked)return;
   if(id<0){
    Object item=parent.getItemAtPosition(position);
    if(selectedIds.isEmpty()&&item instanceof SpacePeerNotes.Note){
     SpacePeerNotes.Note note=(SpacePeerNotes.Note)item;
     if(!canShowPeerRows()||peerHub.peerNoteCopy(note.peer,note.id)==null){refreshPeerRows(true);return;}
     tick(view);
     togglePeerCard(note);
     if(expandedPeerRow!=null)homeList.smoothScrollToPositionFromTop(position,0,180);
    }
    return;
   }
   Store.Note note=store.get(id);
   if(note==null||note.id!=id)return;
   tick(view);
   if(!selectedIds.isEmpty())toggleSelection(note);
   else if(note.kind==0&&!note.secure&&validLink(note.body))openLink(note.body);
   else openNote(id,true);
  });
  homeList.setOnItemLongClickListener((parent,view,position,id)->{
   if(parent!=homeList||editing>0||!unlocked)return true;
   if(id<0){if(tvUi&&selectedIds.isEmpty())showPeerMenu(parent.getItemAtPosition(position));return true;}
   Store.Note note=store.get(id);
   if(note!=null&&note.id==id)toggleSelection(note);
   return true;
  });
  addPeerMenuKey(homeList);
  homeCreate=iconButton("plus",tab==0?"Новая ссылка":"Новая заметка",BG,this::createNote);
  homeCreate.setBackground(bg(ACCENT,16));
  HomeViewport content=new HomeViewport(homeList,homeCreate);
  TextView empty=text(tab==0?"Здесь будут ваши ссылки":"Здесь будут ваши заметки",17,MUTED,false);
  empty.setGravity(Gravity.CENTER_HORIZONTAL);pad(empty,8,24);
  content.addView(empty,1,new FrameLayout.LayoutParams(-1,-2));homeList.setEmptyView(empty);
  View space=iconButton("space_devices","Пространство",MUTED,()->{if(unlocked)startActivity(new Intent(this,SpaceActivity.class));});
  homeSpace=space;space.setBackground(bg(CARD,16));
  if(SpaceAccess.tv(this)){
   space.setFocusable(true);space.setFocusedByDefault(true);
   space.setOnFocusChangeListener((v,f)->{v.setBackground(bg(f?ACCENT:CARD,16));((ImageButton)v).setImageDrawable(icon("space_devices",f?BG:MUTED));});
  }
  root.addView(content,new LinearLayout.LayoutParams(-1,0,1));
  homeActions=row();homeActions.setGravity(Gravity.BOTTOM);root.addView(homeActions);
  query="";renderList();root.setFocusableInTouchMode(true);root.requestFocus();
  if(SpaceAccess.tv(this))space.post(()->{if(homeSpace==space&&space.isShown()&&editing==-1)space.requestFocusFromTouch();});
 }
 private void refreshHomeActions(){if(homeActions==null)return;boolean restoreSpaceFocus=homeSpace.hasFocus();homeActions.removeAllViews();if(homeCreate!=null)homeCreate.setVisibility(selectedIds.isEmpty()?View.VISIBLE:View.GONE);homeTitle.setText(selectedIds.isEmpty()?(tab==0?"Ссылки":"Заметки"):"Выбрано: "+selectedIds.size());
  if(!selectedIds.isEmpty()){TextView cancel=button("Отмена",MUTED,()->{selectedIds.clear();refreshSelection();});homeActions.addView(cancel,new LinearLayout.LayoutParams(0,-2,1));homeActions.addView(new View(this),new LinearLayout.LayoutParams(dp(8),1));TextView remove=button("Удалить · "+selectedIds.size(),ACCENT,this::deleteSelection);homeActions.addView(remove,new LinearLayout.LayoutParams(0,-2,1));return;}
  if(homeSpace.getParent() instanceof ViewGroup)((ViewGroup)homeSpace.getParent()).removeView(homeSpace);
  // Keep the original icon resources, tab widths and selection fill. The third
  // control is the original Space icon inside the same background, not a new tab.
  int w=getResources().getConfiguration().screenWidthDp<360?82:92;
  LinearLayout group=row();group.setBaselineAligned(false);group.setBackground(bg(CARD,16));
  group.addView(nav("Ссылки","link",tab==0,()->switchTab(0)),new LinearLayout.LayoutParams(dp(w),-2));
  group.addView(nav("Заметки","note",tab==1,()->switchTab(1)),new LinearLayout.LayoutParams(dp(w),-2));
  group.addView(homeSpace,new LinearLayout.LayoutParams(dp(48),-1));
  homeActions.setGravity(Gravity.CENTER);homeActions.addView(group,new LinearLayout.LayoutParams(-2,-2));
  if(restoreSpaceFocus)homeSpace.requestFocus();
 }
 // Scroll the list behind the floating action, but let its last record and menu
 // scroll completely above it. Measure the live list viewport (IME/split screen
 // included); no display-size cache, translation or invisible touch targets.
 private final class HomeViewport extends FrameLayout{
  private final ListView list;
  private final View create;
  HomeViewport(ListView list,View create){
   super(MainActivity.this);this.list=list;this.create=create;
   list.setClipToPadding(false);
   addView(list,new FrameLayout.LayoutParams(-1,-1));
   FrameLayout.LayoutParams button=new FrameLayout.LayoutParams(dp(54),dp(54),Gravity.BOTTOM|Gravity.END);
   button.setMarginEnd(dp(8));addView(create,button);
  }
  @Override protected void onMeasure(int widthSpec,int heightSpec){
   int h=View.MeasureSpec.getSize(heightSpec);
   FrameLayout.LayoutParams button=(FrameLayout.LayoutParams)create.getLayoutParams();
   button.bottomMargin=Math.max(0,Math.min(h-button.height,Math.max(dp(8),Math.round(h*.17f)-button.height/2)));
   int clear=create.getVisibility()==View.VISIBLE?button.height+button.bottomMargin+dp(8):dp(8);
   if(list.getPaddingBottom()!=clear)list.setPadding(0,0,0,clear);
   super.onMeasure(widthSpec,heightSpec);
  }
 }
 private void toggleSelection(Store.Note n){if(n.secure){toast("Защищённую запись удаляйте после разблокировки");return;}if(!selectedIds.add(n.id))selectedIds.remove(n.id);refreshSelection();}
 private void deleteSelection(){
  if(selectedIds.isEmpty())return;
  final ArrayList<Long> ids=new ArrayList<>(selectedIds);
  alert("Удалить записи?","Выбрано: "+ids.size()+". Вложения также будут удалены.",()->{
   int pending=0;
   for(long id:ids){
    Store.Note n=store.get(id);
    if(n==null||n.secure)continue;
    if(!attachmentWrites.canDelete(id)){pending++;continue;}
    store.delete(id);
   }
   selectedIds.clear();renderList();
   if(pending>0)toast("Не удалено: "+pending+". Сохраняются вложения.");
  });
 }
 private void copyText(String value){if(value==null||value.isEmpty())return;android.content.ClipboardManager clipboard=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);ClipData clip=ClipData.newPlainText("Заметки",value);
  if(authorizedNote==editing&&editing>0){android.os.PersistableBundle b=new android.os.PersistableBundle();b.putBoolean("android.content.extra.IS_SENSITIVE",true);clip.getDescription().setExtras(b);}
  clipboard.setPrimaryClip(clip);if(Build.VERSION.SDK_INT<33)toast("Скопировано");
 }
 private String linkHost(String url){try{String host=Uri.parse(url.trim()).getHost();return host==null?"":host;}catch(RuntimeException ex){return "";}}
 private void switchTab(int t){tab=t;query="";prefs.edit().putInt("tab",t).apply();showHome();}
 private String name(Store.Note n){if(n.secure&&!allowed(n))return n.kind==0?"🔒 Защищённая ссылка":"🔒 Защищённая заметка";if(!n.title.trim().isEmpty())return n.title.trim();if(n.kind==0&&!n.body.trim().isEmpty())return n.body.trim();if(!n.body.trim().isEmpty())return n.body.trim().split("\n",2)[0];return n.kind==0?"Новая ссылка":"Без названия";}
 private ListView homeList;
 private LinearLayout searchBar;
 private static final ExecutorService searches=Executors.newSingleThreadExecutor();
 private CancellationSignal homeSearch;
 private Runnable pendingSearch;
 private void cancelHomeSearch(){
  if(pendingSearch!=null)handler.removeCallbacks(pendingSearch);
  if(homeSearch!=null)homeSearch.cancel();
  homeSearch=null;pendingSearch=null;
 }
 private void hideSearchKeyboard(){
  ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(search.getWindowToken(),0);
  root.requestFocus();
 }
 private void toggleHomeSearch(){
  if(searchBar.getVisibility()==View.VISIBLE){
   hideSearchKeyboard();search.setText("");searchBar.setVisibility(View.GONE);
  }else{
   searchBar.setVisibility(View.VISIBLE);search.requestFocus();
   EditText field=search;
   field.post(()->{
    if(search==field&&field.hasFocus()&&field.isShown())
     ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(field,InputMethodManager.SHOW_IMPLICIT);
   });
  }
 }
 private void renderList(){
  if(homeList==null||editing>0)return;
  cancelHomeSearch();
  if(homeList.getAdapter()==null)homeList.setAdapter(new HomeAdapter());
  HomeAdapter adapter=(HomeAdapter)homeList.getAdapter();
  TextView empty=(TextView)homeList.getEmptyView();
  refreshPeerRows(true);
  if(query.isEmpty()){
   adapter.notes=store.list(tab);
   empty.setText(tab==0?"Здесь будут ваши ссылки":"Здесь будут ваши заметки");
   refreshSelection();return;
  }
  adapter.notes=Collections.emptyList();empty.setText("Поиск…");refreshSelection();
  final int kind=tab;
  final String term=query;
  CancellationSignal signal=new CancellationSignal();homeSearch=signal;
  pendingSearch=()->searches.execute(()->{
   if(signal.isCanceled())return;
   try{
    List<Store.Note> matches=store.list(kind,term,signal);
    handler.post(()->{
     if(homeSearch!=signal)return;
     adapter.notes=matches;empty.setText("Ничего не найдено");
     adapter.notifyDataSetChanged();
    });
   }catch(OperationCanceledException ignored){
    // A newer query or screen owns the list.
   }catch(android.database.SQLException failure){
    handler.post(()->{if(homeSearch==signal)empty.setText("Не удалось выполнить поиск. Попробуйте ещё раз.");});
   }
  });
  handler.postDelayed(pendingSearch,180);
 }
 private void refreshSelection(){
  if(homeList==null)return;
  refreshHomeActions();((HomeAdapter)homeList.getAdapter()).notifyDataSetChanged();
 }
 private boolean canShowPeerRows(){
  return foreground&&unlocked&&tab==1&&peerHub!=null&&!prefs.getBoolean("app_lock",false);
 }
 private void resetPeerRows(){
  closePeerHtml();closePeerPdf();stopPeerVoice();
  if(peerMenu!=null)peerMenu.dismiss();
  if(peerSelectionMode!=null)peerSelectionMode.finish();
  if(peerSearch!=null)peerSearch.cancel(true);
  peerSearch=null;peerSearchEpoch++;
  knownPeerRows=Collections.emptyList();expandedPeerRow=null;peerQuery=null;
 }
 private void refreshPeerRows(boolean queryChanged){
  HomeAdapter adapter=homeList!=null&&homeList.getAdapter() instanceof HomeAdapter?(HomeAdapter)homeList.getAdapter():null;
  boolean tabletVisible=tabletAdapter!=null&&tabletList.getVisibility()==View.VISIBLE;
  if(adapter==null&&!tabletVisible)return;
  boolean enabled=canShowPeerRows();
  List<SpacePeerNotes.Note> rows=enabled?peerHub.peerNoteCopies():Collections.emptyList();
  if(peerNotesHint!=null)peerNotesHint.setVisibility(enabled&&peerHub.peerNoteCopiesLimited()?View.VISIBLE:View.GONE);
  if(menuNote!=null&&!currentPeerNote(menuNote)&&peerMenu!=null)peerMenu.dismiss();
  if(peerAudioCard!=null&&!peerAudioCard.canPlay(peerAudioCard.bound))stopPeerVoice();
  if(peerPdfCard!=null&&!peerPdfCard.canPlay(peerPdfCard.bound))closePeerPdf();
  if(peerHtmlCard!=null&&!peerHtmlCard.canPlay(peerHtmlCard.bound))closePeerHtml();
  // Keep the flag on an existing root until it is replaced. Clearing it before an
  // adapter relayout could expose the last withdrawn note in an already drawn frame.
  if(!rows.isEmpty()||editing>0&&authorizedNote==editing)secureWindow(true);
  boolean changed=!knownPeerRows.equals(rows);
  if(!changed&&(!queryChanged||query.equals(peerQuery)))return;
  knownPeerRows=rows;peerQuery=query;
  if(peerSearch!=null)peerSearch.cancel(true);
  final int epoch=++peerSearchEpoch;
  Set<String> keys=new HashSet<>();
  for(SpacePeerNotes.Note note:rows)keys.add(peerKey(note));
  peerRowIds.keySet().retainAll(keys);
  if(expandedPeerRow!=null&&!keys.contains(expandedPeerRow))expandedPeerRow=null;
  if(tabletVisible)tabletAdapter.notifyDataSetChanged();
  if(adapter==null)return;
  if(query.isEmpty()||rows.isEmpty()){
   adapter.peers=rows;
   adapter.notifyDataSetChanged();
   return;
  }
  // Clear revoked/replaced rows immediately rather than waiting for async search.
  adapter.peers=Collections.emptyList();
  adapter.notifyDataSetChanged();
  final String term=query;
  peerSearch=searches.submit(()->{
   NoteSearch match=new NoteSearch(term);
   List<SpacePeerNotes.Note> hits=new ArrayList<>();
   for(SpacePeerNotes.Note note:rows){
    if(Thread.currentThread().isInterrupted())return;
    if(match.matches(note.title)||match.matches(note.body)||match.matches(note.device))hits.add(note);
   }
   handler.post(()->{
    if(epoch!=peerSearchEpoch||!canShowPeerRows()||homeList==null||homeList.getAdapter()!=adapter)return;
    adapter.peers=hits;adapter.notifyDataSetChanged();
   });
  });
 }
 private final class HomeAdapter extends BaseAdapter {
  List<Store.Note> notes=Collections.emptyList();
  List<SpacePeerNotes.Note> peers=Collections.emptyList();
  public int getCount(){return notes.size()+peers.size();}
  public Object getItem(int i){return i<notes.size()?notes.get(i):peers.get(i-notes.size());}
  public long getItemId(int i){return noteRowId(getItem(i));}
  public boolean hasStableIds(){return true;}
  public int getViewTypeCount(){return 2;}
  public int getItemViewType(int i){return i<notes.size()?0:1;}
  public View getView(int i,View recycled,ViewGroup parent){
   Object item=getItem(i);
   if(item instanceof SpacePeerNotes.Note)return peerView((SpacePeerNotes.Note)item,recycled);
   HomeCard card=recycled==null?new HomeCard():(HomeCard)recycled.getTag();
   card.bind((Store.Note)item);return card.view;
  }
 }
 private long noteRowId(Object item){
  if(item instanceof Store.Note)return ((Store.Note)item).id;
  String key=peerKey((SpacePeerNotes.Note)item);
  Long id=peerRowIds.get(key);
  if(id==null){id=nextPeerRowId--;peerRowIds.put(key,id);}
  return id;
 }
 private View peerView(SpacePeerNotes.Note note,View recycled){
  PeerCard card=recycled==null?new PeerCard():(PeerCard)recycled.getTag();
  card.bind(note);return card.view;
 }
 private boolean currentPeerNote(SpacePeerNotes.Note note){
  return canShowPeerRows()&&note.equals(peerHub.peerNoteCopy(note.peer,note.id));
 }
 private void notifyPeerCard(){
  if(homeList!=null)((HomeAdapter)homeList.getAdapter()).notifyDataSetChanged();
  if(tabletAdapter!=null)tabletAdapter.notifyDataSetChanged();
 }
 private void togglePeerCard(SpacePeerNotes.Note note){
  SpacePeerNotes.Note current=canShowPeerRows()?peerHub.peerNoteCopy(note.peer,note.id):null;
  if(!note.sameTextSnapshot(current)){refreshPeerRows(true);return;}
  String key=peerKey(current);
  closePeerHtml();closePeerPdf();stopPeerVoice();
  expandedPeerRow=key.equals(expandedPeerRow)?null:key;
  if(!note.equals(current))refreshPeerRows(false);
  notifyPeerCard();
 }
 private void addPeerMenuKey(ListView list){
  list.setOnKeyListener((v,key,event)->{
   if(key!=KeyEvent.KEYCODE_MENU||event.getAction()!=KeyEvent.ACTION_UP)return false;
   return selectedIds.isEmpty()&&showPeerMenu(list.getSelectedItem());
  });
 }
 private PeerCard visiblePeerCard(SpacePeerNotes.Note note){
  return findPeerCard(homeList!=null?homeList:tabletList,note);
 }
 private PeerCard findPeerCard(View node,SpacePeerNotes.Note note){
  if(node==null||!node.isShown())return null;
  Object tag=node.getTag();
  if(tag instanceof PeerCard&&note.equals(((PeerCard)tag).bound))return (PeerCard)tag;
  if(node instanceof ViewGroup){
   ViewGroup group=(ViewGroup)node;
   for(int i=0;i<group.getChildCount();i++){
    PeerCard card=findPeerCard(group.getChildAt(i),note);if(card!=null)return card;
   }
  }
  return null;
 }
 private boolean showPeerMenu(Object item){
  if(!(item instanceof SpacePeerNotes.Note))return false;
  SpacePeerNotes.Note note=(SpacePeerNotes.Note)item;
  if(!currentPeerNote(note))return false;
  ArrayList<String> labels=new ArrayList<>();ArrayList<Runnable> actions=new ArrayList<>();
  if(!note.title.trim().isEmpty()||!note.body.trim().isEmpty()){
   labels.add("Копировать текст");actions.add(()->copyPeerText(note.title.isEmpty()?note.body:note.body.isEmpty()?note.title:note.title+"\n\n"+note.body));
  }
  PeerCard card=visiblePeerCard(note);
  if(card!=null&&card.canPlay(note)){
   int index=0;
   for(SpaceNotePhoto attachment:note.photos)if(attachment.voice()){
    String number=++index>1?" "+index:"";
    labels.add(voiceAction(attachment,peerAudioCard==card&&attachment.equals(peerAudioTrack))+number);
    actions.add(()->{if(card.canPlay(note))card.playVoice(note,attachment);});
   }
  }
  if(card!=null&&card.canPlay(note)&&PeerPdfPreview.supported()){
   int count=0;
   for(SpaceNotePhoto itemPdf:note.photos)if(itemPdf.pdf()){
    String number=++count>1?" "+count:"";
    if(itemPdf.equals(card.activePdf)&&card.pdfPreview!=null){
     if(!card.pdfLoading&&card.pdfPage>0){
      labels.add("Предыдущая страница PDF");actions.add(()->card.changePdfPage(-1));
     }
     if(!card.pdfLoading&&card.pdfPage+1<card.pdfPages){
      labels.add("Следующая страница PDF");actions.add(()->card.changePdfPage(1));
     }
     labels.add("Закрыть PDF"+number);actions.add(card::closePdf);
    }else{
     labels.add("Открыть PDF"+number);actions.add(()->card.openPdf(note,itemPdf));
    }
   }
  }
  if(card!=null&&card.canPlay(note)){
   int index=0;
   for(SpaceNotePhoto itemHtml:note.photos)if(itemHtml.html()){
    String number=++index>1?" "+index:"";
    if(itemHtml.equals(card.activeHtml)&&card.htmlPreview!=null){
     if(tvUi){
      labels.add("Прокрутить HTML вверх");actions.add(()->card.scrollHtml(-1));
      labels.add("Прокрутить HTML вниз");actions.add(()->card.scrollHtml(1));
     }
     labels.add("Закрыть HTML");actions.add(card::closeHtml);
    }else{
     labels.add("Открыть HTML"+number);actions.add(()->card.openHtml(note,itemHtml));
    }
   }
  }
  if(PeerOriginalSave.supportsExternalSave()&&card!=null&&card.canPlay(note))for(SpaceNotePhoto original:note.photos)if(original.inert()){
   labels.add("Сохранить копию: "+original.ref.name);
   actions.add(()->{if(card.canPlay(note))savePeerOriginal(note,original);});
  }
  if(labels.isEmpty())return false;
  if(peerMenu!=null)peerMenu.dismiss();
  peerMenu=new AlertDialog.Builder(this).setTitle("Действия с заметкой")
    .setItems(labels.toArray(new String[0]),(d,i)->{if(currentPeerNote(note))actions.get(i).run();})
    .setNegativeButton("Отмена",null).create();
  menuNote=note;
  peerMenu.setOnDismissListener(d->{if(peerMenu==d){peerMenu=null;menuNote=null;}});
  peerMenu.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
  peerMenu.show();return true;
 }
 private static final class PendingPeerOriginal implements AutoCloseable {
  final SpaceHub hub;
  final SpacePeerNotes.Note row;
  final SpaceNotePhoto attachment;
  final PeerOriginalSave.Request request;
  final java.util.concurrent.atomic.AtomicBoolean active=new java.util.concurrent.atomic.AtomicBoolean(true);
  final android.os.CancellationSignal cancellation=new android.os.CancellationSignal();
  volatile boolean writing;
  AutoCloseable watch;
  boolean resultClaimed;
  PendingPeerOriginal(SpaceHub hub,SpacePeerNotes.Note row,SpaceNotePhoto attachment){
   this.hub=hub;this.row=row;this.attachment=attachment;
   request=PeerOriginalSave.request(attachment.ref.name);
  }
  boolean current(){
   if(!active.get()||!hub.noteExchangeAllowed())return false;
   SpacePeerNotes.Note newest=hub.peerNoteCopy(row.peer,row.id);
   return newest!=null&&newest.revision==row.revision&&newest.persisted
     &&newest.photos.stream().anyMatch(a->a==attachment)&&active.get();
  }
  void withdraw(){
   if(active.getAndSet(false)&&writing){
    // Binder cancellation must not block the cache's revocation lock or the UI.
    new Thread(()->{try{cancellation.cancel();}catch(RuntimeException ignored){}},"notes-save-cancel").start();
   }
  }
  @Override public void close(){
   withdraw();
   if(watch!=null)try{watch.close();}catch(Exception ignored){}
  }
 }
 private void savePeerOriginal(SpacePeerNotes.Note note,SpaceNotePhoto attachment){
  if(!PeerOriginalSave.supportsExternalSave()||!attachment.inert()||!currentPeerNote(note)||!note.photos.contains(attachment))return;
  if(peerOriginal!=null){toast("Сохранение уже выполняется");return;}
  PendingPeerOriginal pending=new PendingPeerOriginal(peerHub,note,attachment);
  pending.watch=peerHub.watchPeerInert(note,attachment,pending::withdraw);
  if(pending.watch==null||!pending.current()){pending.close();return;}
  peerOriginal=pending;
  try{startActivityForResult(pending.request.intent(),PEER_SAVE_OUTPUT);}
  catch(RuntimeException unavailable){clearPeerOriginal(pending);toast("Не удалось открыть выбор места сохранения");}
 }
 private void clearPeerOriginal(PendingPeerOriginal pending){
  pending.close();
  if(peerOriginal==pending)peerOriginal=null;
 }
 private void finishPeerOriginal(int code,Intent data){
  PendingPeerOriginal pending=peerOriginal;
  if(pending==null||pending.resultClaimed)return;
  pending.resultClaimed=true;
  PeerOriginalSave.Destination destination=pending.request.accept(this,code,data);
  if(destination==null){
   clearPeerOriginal(pending);
   if(code==RESULT_OK)toast("Выбранное место не разрешило создать новый файл");
   return;
  }
  long expires=android.os.SystemClock.elapsedRealtime()+60000;
  try{peerOriginalWriter.execute(()->{
   pending.writing=true;
   java.util.function.BooleanSupplier authorized=()->android.os.SystemClock.elapsedRealtime()<expires&&pending.current();
   byte[] original=null;
   PeerOriginalSave.Result result;
   try{
    if(!authorized.getAsBoolean())result=destination.cancel();
    else{
     original=pending.attachment.inertOriginal();
     result=destination.write(original,authorized,pending.cancellation);
    }
   }catch(RuntimeException refused){result=PeerOriginalSave.Result.FAILED;}
   finally{pending.writing=false;if(original!=null)Arrays.fill(original,(byte)0);}
   PeerOriginalSave.Result completed=result;
   handler.post(()->{
    if(peerOriginal!=pending)return;clearPeerOriginal(pending);
    if(completed==PeerOriginalSave.Result.SAVED)toast("Копия сохранена");
    else if(completed==PeerOriginalSave.Result.PARTIAL)toast("Сохранение прервано. В выбранном месте мог остаться файл");
    else if(completed==PeerOriginalSave.Result.CANCELLED)toast("Сохранение отменено. Мог остаться пустой файл");
    else toast("Не удалось сохранить сюда. Выберите папку на устройстве");
   });
  });}catch(java.util.concurrent.RejectedExecutionException busy){clearPeerOriginal(pending);toast("Сохранение уже выполняется");}
 }
 private void closePeerHtml(){if(peerHtmlCard!=null)peerHtmlCard.closeHtml();}
 private void closePeerPdf(){if(peerPdfCard!=null)peerPdfCard.closePdf();}
 private void stopPeerVoice(){
  java.util.concurrent.atomic.AtomicBoolean scope=peerAudioScope;peerAudioScope=null;
  if(scope!=null)scope.set(false);
  AutoCloseable watch=peerAudioWatch;peerAudioWatch=null;
  MediaPlayer playing=peerPlayer;peerPlayer=null;
  MediaDataSource source=peerAudioSource;peerAudioSource=null;
  TextView control=peerAudioControl;SpaceNotePhoto track=peerAudioTrack;
  peerAudioCard=null;peerAudioTrack=null;peerAudioControl=null;
  if(playing!=null){try{playing.release();}catch(RuntimeException ignored){}}
  if(source!=null){try{source.close();}catch(IOException|RuntimeException ignored){}}
  if(watch!=null)try{watch.close();}catch(Exception ignored){}
  if(control!=null&&track!=null)control.setText(voiceCaption(track));
 }
 private static String voiceAction(SpaceNotePhoto track,boolean active){
  return (active?"Остановить":"Воспроизвести")+(track.wav()?" WAV":track.mp3()?" MP3":" голосовое");
 }
 private static String voiceCaption(SpaceNotePhoto track){
  int seconds=Math.max(0,track.durationSeconds());
  return String.format(Locale.ROOT,"%s · %d:%02d",voiceAction(track,false),seconds/60,seconds%60);
 }
 private static MediaDataSource scopedPeerAudio(MediaDataSource original,java.util.concurrent.atomic.AtomicBoolean scope){
  return new MediaDataSource(){
   private final java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
   @Override public int readAt(long position,byte[] buffer,int offset,int size)throws IOException{
    if(!scope.get()||closed.get())return -1;
    int count=original.readAt(position,buffer,offset,size);
    if(scope.get()&&!closed.get())return count;
    if(count>0)Arrays.fill(buffer,offset,offset+count,(byte)0);
    return -1;
   }
   @Override public long getSize()throws IOException{return scope.get()&&!closed.get()?original.getSize():-1;}
   @Override public void close()throws IOException{
    scope.set(false);
    if(closed.compareAndSet(false,true))original.close();
   }
  };
 }
 private boolean copyPeerText(CharSequence text){
  android.content.ClipboardManager clipboard=getSystemService(android.content.ClipboardManager.class);
  if(clipboard==null)return false;
  ClipData clip=ClipData.newPlainText("Заметки",text);
  PersistableBundle protectedPreview=new PersistableBundle();
  protectedPreview.putBoolean("android.content.extra.IS_SENSITIVE",true);
  clip.getDescription().setExtras(protectedPreview);
  clipboard.setPrimaryClip(clip);
  if(Build.VERSION.SDK_INT<33||tvUi)toast("Скопировано");
  return true;
 }
 private final class PeerText extends TextView {
  private ActionMode selectionMode;
  private SpacePeerNotes.Note displayed;
  PeerText(int size,boolean bold){
   super(MainActivity.this);setTextSize(size);setTextColor(TEXT);setSaveEnabled(false);
   if(bold)setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
   setCustomSelectionActionModeCallback(new ActionMode.Callback(){
    public boolean onCreateActionMode(ActionMode mode,Menu menu){selectionMode=peerSelectionMode=mode;return true;}
    public boolean onPrepareActionMode(ActionMode mode,Menu menu){
     for(int i=menu.size()-1;i>=0;i--){
      int id=menu.getItem(i).getItemId();
      if(id!=android.R.id.copy&&id!=android.R.id.selectAll)menu.removeItem(id);
     }
     return true;
    }
    public boolean onActionItemClicked(ActionMode mode,MenuItem item){
     return item.getItemId()==android.R.id.copy&&onTextContextMenuItem(android.R.id.copy);
    }
    public void onDestroyActionMode(ActionMode mode){if(selectionMode==mode)selectionMode=null;if(peerSelectionMode==mode)peerSelectionMode=null;}
   });
  }
  void finishSelection(){if(selectionMode!=null)selectionMode.finish();}
  public boolean onTextContextMenuItem(int id){
   if(id==android.R.id.selectAll)return super.onTextContextMenuItem(id);
   if(id!=android.R.id.copy)return false;
   int start=getSelectionStart(),end=getSelectionEnd();
   if(start<0||end<0||start==end||displayed==null||!currentPeerNote(displayed))return false;
   if(!copyPeerText(getText().subSequence(Math.min(start,end),Math.max(start,end))))return false;
   finishSelection();return true;
  }
 }
 private static final java.util.concurrent.ThreadPoolExecutor peerPhotoLoader=new java.util.concurrent.ThreadPoolExecutor(
  0,1,15,java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.ArrayBlockingQueue<>(8));
 private final class PeerCard {
  final LinearLayout view=vert(),pictures=vert(),voices=vert(),pdfTools=vert(),pdfPanel=vert();
  final LinearLayout htmlTools=vert(),htmlPanel=vert(),inertFiles=vert();
  final PeerText label=new PeerText(16,true),full=new PeerText(17,false);
  final TextView preview=text("",14,MUTED,false),device=text("",12,MUTED,false);
  private SpacePeerNotes.Note bound,drawn,shownVoices,shownPdfs,shownHtml,shownInert;
  private SpaceNotePhoto activeHtml;
  private PeerHtmlPreview htmlPreview;
  private AutoCloseable htmlWatch;
  private java.util.concurrent.atomic.AtomicBoolean htmlRevoked;
  private SpaceNotePhoto activePdf;
  private PeerPdfPreview pdfPreview;
  private AutoCloseable pdfWatch;
  private int pdfPage,pdfPages;
  private boolean pdfLoading;
  private TextView pdfStatus,pdfPrevious,pdfNext;
  private final Map<String,TextView> voiceButtons=new HashMap<>();
  private java.util.concurrent.Future<?> photoJob;
  private int photoGeneration;
  PeerCard(){
   view.setTag(this);view.setMinimumHeight(dp(66));pad(view,12,10);
   view.setSaveFromParentEnabled(false);
   view.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
   if(Build.VERSION.SDK_INT>=29)
    view.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
   label.setMaxLines(2);label.setEllipsize(TextUtils.TruncateAt.END);
   preview.setMaxLines(2);preview.setEllipsize(TextUtils.TruncateAt.END);
   device.setMaxLines(1);device.setEllipsize(TextUtils.TruncateAt.END);
   device.setPadding(0,dp(3),0,0);
   full.setPadding(0,dp(9),0,dp(3));
   full.setLineSpacing(dp(2),1);
   view.addView(label);view.addView(preview);view.addView(device);view.addView(full);
   view.addView(pictures);view.addView(voices);view.addView(pdfTools);view.addView(pdfPanel);
   view.addView(htmlTools);view.addView(htmlPanel);view.addView(inertFiles);
   pictures.setVisibility(View.GONE);voices.setVisibility(View.GONE);
   pdfTools.setVisibility(View.GONE);pdfPanel.setVisibility(View.GONE);
   htmlTools.setVisibility(View.GONE);htmlPanel.setVisibility(View.GONE);inertFiles.setVisibility(View.GONE);
   view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
    public void onViewAttachedToWindow(View ignored){showPictures();showVoices();showPdfs();showHtml();showInert();}
    public void onViewDetachedFromWindow(View ignored){clearPictures();clearVoices();clearPdfs();clearHtml();clearInert();}
   });
  }
  private AutoCloseable extraPictureWatch;
  private java.util.concurrent.atomic.AtomicBoolean extraPictureScope;
  private void clearPictures(){
   photoGeneration++;drawn=null;
   if(extraPictureScope!=null)extraPictureScope.set(false);
   extraPictureScope=null;
   if(extraPictureWatch!=null)try{extraPictureWatch.close();}catch(Exception ignored){}
   extraPictureWatch=null;
   for(int i=0;i<pictures.getChildCount();i++)if(pictures.getChildAt(i) instanceof ImageView)
    ((ImageView)pictures.getChildAt(i)).setImageDrawable(null);
   if(photoJob!=null){photoJob.cancel(true);photoJob=null;peerPhotoLoader.purge();}
   pictures.removeAllViews();pictures.setVisibility(View.GONE);
  }
  private void showPictures(){
   SpacePeerNotes.Note note=bound;
   if(note==null||note.photos.stream().noneMatch(attachment->!attachment.voice()&&!attachment.pdf()&&!attachment.html()&&!attachment.inert())||!view.isAttachedToWindow()
       ||!peerKey(note).equals(expandedPeerRow)||!currentPeerNote(note))return;
   if(note.equals(drawn)||photoJob!=null)return;
   int generation=photoGeneration;
   final java.util.concurrent.atomic.AtomicBoolean permission=new java.util.concurrent.atomic.AtomicBoolean(false);
   for(SpaceNotePhoto image:note.photos)if(image.webp()){
    permission.set(true);
    extraPictureScope=permission;
    extraPictureWatch=peerHub.watchPeerExtra(note,image,()->{
     permission.set(false);
     handler.postAtFrontOfQueue(()->{if(extraPictureScope==permission)clearPictures();});
    });
    if(extraPictureWatch==null)permission.set(false);
    break;
   }
   try{photoJob=peerPhotoLoader.submit(()->{
    List<Bitmap> bitmaps=new ArrayList<>(note.photos.size());
    for(SpaceNotePhoto image:note.photos){
     if(Thread.currentThread().isInterrupted()){
      for(Bitmap bitmap:bitmaps)bitmap.recycle();return;
     }
     if(image.voice()||image.pdf()||image.html()||image.inert()||image.webp()&&!permission.get())continue;
     Bitmap bitmap=image.thumbnail();
     if(bitmap!=null){if(image.webp()&&!permission.get())bitmap.recycle();else bitmaps.add(bitmap);}
    }
    handler.post(()->{
     if(generation==photoGeneration)photoJob=null;
     if(generation!=photoGeneration||!view.isAttachedToWindow()||!note.equals(bound)||!peerKey(note).equals(expandedPeerRow)
          ||!currentPeerNote(note)||extraPictureWatch!=null&&!permission.get()){
      for(Bitmap bitmap:bitmaps)bitmap.recycle();return;
     }
     drawn=note;
     if(bitmaps.isEmpty()){
      TextView failed=text("Не удалось открыть фото",14,MUTED,false);
      pictures.addView(failed);pictures.setVisibility(View.VISIBLE);return;
     }
     for(Bitmap bitmap:bitmaps){
      ImageView image=new ImageView(MainActivity.this);
      image.setScaleType(ImageView.ScaleType.FIT_CENTER);image.setImageBitmap(bitmap);
      image.setContentDescription("Фото из заметки");image.setFocusable(false);
      LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,dp(195));size.topMargin=dp(6);
      pictures.addView(image,size);
     }
     pictures.setVisibility(View.VISIBLE);
    });
   });}catch(java.util.concurrent.RejectedExecutionException busy){clearPictures();/* Never queue unbounded UI work. */}
  }
  private void clearVoices(){
   if(peerAudioCard==this)stopPeerVoice();
   shownVoices=null;voiceButtons.clear();voices.removeAllViews();voices.setVisibility(View.GONE);
  }
  boolean canPlay(SpacePeerNotes.Note note){
   return note!=null&&peerPlaybackResumed&&view.isAttachedToWindow()&&view.isShown()&&note.equals(bound)
     &&peerKey(note).equals(expandedPeerRow)&&currentPeerNote(note);
  }
  private void showVoices(){
   SpacePeerNotes.Note note=bound;
   if(note==null||!view.isAttachedToWindow()||!peerKey(note).equals(expandedPeerRow)||!currentPeerNote(note)
      ||note.equals(shownVoices))return;
   shownVoices=note;
   for(SpaceNotePhoto track:note.photos)if(track.voice()){
    TextView control=button(voiceCaption(track),ACCENT,()->playVoice(note,track));
    control.setMinHeight(dp(48));control.setBackground(bg(SELECTED,12));control.setFocusable(false);
    LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,-2);size.topMargin=dp(6);
    voices.addView(control,size);voiceButtons.put(track.ref.id,control);
   }
   if(!voiceButtons.isEmpty())voices.setVisibility(View.VISIBLE);
  }
  void playVoice(SpacePeerNotes.Note note,SpaceNotePhoto track){
   if(!canPlay(note)||!track.voice()||!note.photos.contains(track))return;
   if(peerAudioCard==this&&track.equals(peerAudioTrack)){stopPeerVoice();return;}
   if(dictating||recording||importing){toast("Сначала завершите текущее действие");return;}
   stopPlayer();
   String failedMessage=track.mp3()?"Не удалось воспроизвести MP3":track.wav()?"Не удалось воспроизвести WAV":"Не удалось воспроизвести голосовое";
   TextView control=voiceButtons.get(track.ref.id);
   MediaPlayer media=new MediaPlayer();peerPlayer=media;
   peerAudioCard=this;peerAudioTrack=track;peerAudioControl=control;
   if(control!=null)control.setText(voiceAction(track,true));
   final java.util.concurrent.atomic.AtomicBoolean scope=new java.util.concurrent.atomic.AtomicBoolean(true);
   peerAudioScope=scope;
   try{
    if(track.wav()||track.mp3()){
     Runnable withdrawn=()->{
      scope.set(false);
      handler.postAtFrontOfQueue(()->{if(peerPlayer==media)stopPeerVoice();});
     };
     AutoCloseable watch=track.mp3()?peerHub.watchPeerExtra(note,track,withdrawn):peerHub.watchPeerWav(note,track,withdrawn);
     if(watch==null){stopPeerVoice();return;}
     peerAudioWatch=watch;
    }
    if(!scope.get()||!canPlay(note)){stopPeerVoice();return;}
    MediaDataSource source=track.audioSource();
    if(source==null)throw new IOException();
    peerAudioSource=track.wav()||track.mp3()?scopedPeerAudio(source,scope):source;
    if(!scope.get()){stopPeerVoice();return;}
    AudioAttributes.Builder attributes=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
      .setContentType(track.wav()||track.mp3()?AudioAttributes.CONTENT_TYPE_MUSIC:AudioAttributes.CONTENT_TYPE_SPEECH);
    if(Build.VERSION.SDK_INT>=29)attributes.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE);
    media.setAudioAttributes(attributes.build());
    media.setDataSource(peerAudioSource);
    media.setOnPreparedListener(ready->{
     if(peerPlayer!=ready)return;
     if(!scope.get()||!canPlay(note)){stopPeerVoice();return;}
     try{ready.start();}catch(RuntimeException unavailable){stopPeerVoice();toast(failedMessage);}
    });
    media.setOnCompletionListener(ended->{if(peerPlayer==ended)stopPeerVoice();});
    media.setOnErrorListener((failed,what,extra)->{
     if(peerPlayer==failed){stopPeerVoice();if(canPlay(note))toast(failedMessage);}
     return true;
    });
    media.prepareAsync();
   }catch(IOException|RuntimeException unavailable){
    if(peerPlayer==media)stopPeerVoice();
    if(canPlay(note))toast(failedMessage);
   }
  }
  private void clearPdfs(){
   closePdf();shownPdfs=null;pdfTools.removeAllViews();pdfTools.setVisibility(View.GONE);
  }
  private TextView pdfButton(String title,Runnable run){
   TextView action=button(title,ACCENT,run);
   action.setMinHeight(dp(48));action.setBackground(bg(SELECTED,12));action.setFocusable(false);
   return action;
  }
  private void showPdfs(){
   SpacePeerNotes.Note note=bound;
   if(!PeerPdfPreview.supported()||note==null||!view.isAttachedToWindow()||
      !peerKey(note).equals(expandedPeerRow)||!currentPeerNote(note)||note.equals(shownPdfs))return;
   shownPdfs=note;int index=0;
   for(SpaceNotePhoto item:note.photos)if(item.pdf()){
    String caption=++index>1?"Открыть PDF "+index:"Открыть PDF";
    LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,-2);size.topMargin=dp(6);
    pdfTools.addView(pdfButton(caption,()->openPdf(note,item)),size);
   }
   if(index>0)pdfTools.setVisibility(View.VISIBLE);
  }
  void closePdf(){
   PeerPdfPreview preview=pdfPreview;pdfPreview=null;
   AutoCloseable watch=pdfWatch;pdfWatch=null;
   if(preview!=null)preview.close();
   if(watch!=null)try{watch.close();}catch(Exception ignored){}
   if(peerPdfCard==this)peerPdfCard=null;
   activePdf=null;pdfPage=pdfPages=0;pdfLoading=false;
   pdfStatus=pdfPrevious=pdfNext=null;
   pdfPanel.removeAllViews();pdfPanel.setVisibility(View.GONE);
  }
  void openPdf(SpacePeerNotes.Note note,SpaceNotePhoto attachment){
   if(!PeerPdfPreview.supported()||!canPlay(note)||!attachment.pdf()||!note.photos.contains(attachment))return;
   if(pdfPreview!=null&&attachment.equals(activePdf))return;
   closePeerHtml();closePeerPdf();peerPdfCard=this;activePdf=attachment;
   PeerPdfPreview preview=new PeerPdfPreview(MainActivity.this);
   pdfPreview=preview;preview.setFocusable(false);preview.setContentDescription("Страница PDF");
   preview.setBackground(bg(CARD,10));
   pdfStatus=text("",14,MUTED,false);
   pdfStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
   LinearLayout nav=row();
   pdfPrevious=pdfButton("←",()->changePdfPage(-1));pdfPrevious.setContentDescription("Предыдущая страница PDF");
   pdfNext=pdfButton("→",()->changePdfPage(1));pdfNext.setContentDescription("Следующая страница PDF");
   nav.addView(pdfPrevious,new LinearLayout.LayoutParams(0,-2,1));
   nav.addView(pdfNext,new LinearLayout.LayoutParams(0,-2,1));
   pdfPanel.addView(pdfStatus);
   pdfPanel.addView(preview,new LinearLayout.LayoutParams(-1,dp(300)));
   pdfPanel.addView(nav);pdfPanel.addView(pdfButton("Закрыть PDF",this::closePdf));
   pdfPanel.setVisibility(View.VISIBLE);
   AutoCloseable watch=peerHub.watchPeerPdf(note,attachment,()->{
    preview.close();
    handler.post(()->{if(pdfPreview==preview)closePdf();});
   });
   if(watch==null||!canPlay(note)){
    if(watch!=null)try{watch.close();}catch(Exception ignored){}
    closePdf();return;
   }
   pdfWatch=watch;
   renderPdfPage(0);
  }
  private void changePdfPage(int delta){
   int target=pdfPage+delta;
   if(!pdfLoading&&target>=0&&target<pdfPages)renderPdfPage(target);
  }
  private void renderPdfPage(int target){
   PeerPdfPreview preview=pdfPreview;
   SpaceNotePhoto item=activePdf;
   if(preview==null||item==null||pdfWatch==null||!canPlay(bound)){closePdf();return;}
   pdfLoading=true;pdfStatus.setText("Загрузка страницы…");
   pdfPrevious.setEnabled(false);pdfNext.setEnabled(false);
   preview.renderPage(item.pdfBytes(),target,pages->{
    if(pdfPreview!=preview)return;
    if(!canPlay(bound)){closePdf();return;}
    pdfLoading=false;pdfPages=pages;pdfPage=target;
    if(pages==0){pdfStatus.setText("Не удалось открыть страницу PDF");return;}
    pdfStatus.setText(String.format(Locale.ROOT,"Страница %d из %d",target+1,pages));
    pdfPrevious.setEnabled(target>0);pdfNext.setEnabled(target+1<pages);
   });
  }
  private void clearHtml(){
   closeHtml();shownHtml=null;htmlTools.removeAllViews();htmlTools.setVisibility(View.GONE);
  }
  private void showHtml(){
   SpacePeerNotes.Note note=bound;
   if(note==null||!view.isAttachedToWindow()||!peerKey(note).equals(expandedPeerRow)
      ||!currentPeerNote(note)||note.equals(shownHtml))return;
   shownHtml=note;int index=0;
   for(SpaceNotePhoto entry:note.photos)if(entry.html()){
    String name=++index>1?"Открыть HTML "+index:"Открыть HTML";
    LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,-2);size.topMargin=dp(6);
    htmlTools.addView(pdfButton(name,()->openHtml(note,entry)),size);
   }
   if(index>0)htmlTools.setVisibility(View.VISIBLE);
  }
  void closeHtml(){
   java.util.concurrent.atomic.AtomicBoolean scope=htmlRevoked;htmlRevoked=null;
   if(scope!=null)scope.set(true);
   PeerHtmlPreview preview=htmlPreview;htmlPreview=null;
   AutoCloseable watch=htmlWatch;htmlWatch=null;
   if(preview!=null)preview.close();
   if(watch!=null)try{watch.close();}catch(Exception ignored){}
   if(peerHtmlCard==this)peerHtmlCard=null;
   activeHtml=null;htmlPanel.removeAllViews();htmlPanel.setVisibility(View.GONE);
  }
  void openHtml(SpacePeerNotes.Note note,SpaceNotePhoto attachment){
   if(!canPlay(note)||!attachment.html()||!note.photos.contains(attachment))return;
   if(htmlPreview!=null&&attachment.equals(activeHtml))return;
   closePeerHtml();closePeerPdf();
   peerHtmlCard=this;activeHtml=attachment;secureWindow(true);
   java.util.concurrent.atomic.AtomicBoolean revoked=new java.util.concurrent.atomic.AtomicBoolean();
   htmlRevoked=revoked;
   htmlWatch=peerHub.watchPeerHtml(note,attachment,()->{
    // Revocation removes drawing authority even if native view construction has not finished.
    revoked.set(true);
    handler.postAtFrontOfQueue(()->{if(htmlRevoked==revoked)closeHtml();});
   });
   if(htmlWatch==null||revoked.get()||!canPlay(note)){closeHtml();return;}
   byte[] owned=null;
   try{
    owned=attachment.htmlBytes();
    if(revoked.get()||!canPlay(note)){closeHtml();return;}
    PeerHtmlPreview preview=new PeerHtmlPreview(MainActivity.this,owned,attachment.xhtml(),revoked);
    htmlPreview=preview;
    if(revoked.get()||!canPlay(note)){closeHtml();return;}
    preview.setContentDescription("HTML в заметке");preview.setFocusable(false);
    if(tvUi)preview.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
    htmlPanel.addView(preview,new LinearLayout.LayoutParams(-1,dp(360)));
    htmlPanel.addView(pdfButton("Закрыть HTML",this::closeHtml));htmlPanel.setVisibility(View.VISIBLE);
   }catch(RuntimeException|LinkageError unavailable){
    boolean report=!revoked.get()&&canPlay(note);
    closeHtml();if(report)toast("Не удалось открыть HTML");
   }finally{
    if(owned!=null)Arrays.fill(owned,(byte)0);
   }
  }
  void scrollHtml(int direction){
   if(htmlPreview!=null&&canPlay(bound))htmlPreview.scrollPage(direction);
  }
  private void clearInert(){shownInert=null;inertFiles.removeAllViews();inertFiles.setVisibility(View.GONE);}
  private void showInert(){
   SpacePeerNotes.Note note=bound;
   if(note==null||!view.isAttachedToWindow()||!peerKey(note).equals(expandedPeerRow)||!currentPeerNote(note)
      ||note.equals(shownInert))return;
   shownInert=note;
   boolean canSave=PeerOriginalSave.supportsExternalSave();
   for(SpaceNotePhoto entry:note.photos)if(entry.inert()){
    LinearLayout file=vert();file.setBackground(bg(SELECTED,12));pad(file,10,6);
    TextView title=text(entry.ref.name,15,TEXT,true);title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);
    file.addView(title);file.addView(text(size(entry.ref.length),12,MUTED,false));
    if(!tvUi&&canSave){
     TextView save=pdfButton("Сохранить копию",()->{if(canPlay(note))savePeerOriginal(note,entry);});
     save.setContentDescription("Сохранить копию: "+entry.ref.name);
     file.addView(save);
    }
    LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(6);
    inertFiles.addView(file,lp);
   }
   if(inertFiles.getChildCount()>0){
    if(!canSave)inertFiles.addView(text("Сохранение копии доступно с Android 11",13,MUTED,false));
    inertFiles.setVisibility(View.VISIBLE);
   }
  }
  void bind(SpacePeerNotes.Note note){
   boolean expanded=peerKey(note).equals(expandedPeerRow)&&currentPeerNote(note);
   if(!expanded||!note.equals(bound)){label.finishSelection();full.finishSelection();clearPictures();clearVoices();clearPdfs();clearHtml();clearInert();}
   bound=note;label.displayed=full.displayed=expanded?note:null;
   String name=note.title.trim();
   String summary=previewText(note.body,220);
   if(name.isEmpty())name=summary.trim().isEmpty()?(note.photos.isEmpty()?"Без названия":
     note.photos.stream().allMatch(SpaceNotePhoto::wav)?"WAV":
     note.photos.stream().allMatch(SpaceNotePhoto::mp3)?"MP3":
     note.photos.stream().allMatch(a->a.voice()&&!a.wav()&&!a.mp3())?"Голосовое":
     note.photos.stream().allMatch(SpaceNotePhoto::pdf)?"PDF":
     note.photos.stream().allMatch(SpaceNotePhoto::html)?"HTML":
     note.photos.stream().allMatch(SpaceNotePhoto::inert)?"Файлы":
     note.photos.stream().noneMatch(a->a.voice()||a.pdf()||a.html()||a.inert())?"Фото":"Вложения"):summary.trim();
   if(tvUi){
    android.graphics.drawable.StateListDrawable background=new android.graphics.drawable.StateListDrawable();
    background.addState(new int[]{android.R.attr.state_selected},border(SELECTED,12,ACCENT));
    background.addState(new int[]{},expanded?border(CARD,12,LINE):bg(CARD,12));
    view.setBackground(background);
   }else view.setBackground(expanded?border(CARD,12,LINE):bg(CARD,12));
   view.setActivated(expanded);
   label.setMaxLines(expanded?Integer.MAX_VALUE:2);
   label.setEllipsize(expanded?null:TextUtils.TruncateAt.END);
   String shownTitle=expanded&&note.title.trim().isEmpty()&&!note.body.trim().isEmpty()?"Без названия":name;
   if(label.isTextSelectable()!=expanded&&!tvUi)label.setTextIsSelectable(expanded);
   if(!shownTitle.contentEquals(label.getText()))label.setText(shownTitle);
   preview.setText(expanded?"":summary);
   preview.setVisibility(!expanded&&!summary.isEmpty()&&!note.title.trim().isEmpty()?View.VISIBLE:View.GONE);
   String origin=note.device.trim();
   device.setText(origin.isEmpty()?"Другое устройство":origin);
   device.setOnClickListener(expanded&&!tvUi?v->togglePeerCard(note):null);device.setClickable(expanded&&!tvUi);
   device.setContentDescription(expanded&&!tvUi?device.getText()+", свернуть заметку":null);
   if(Build.VERSION.SDK_INT>=30)view.setStateDescription(expanded?"Развёрнуто":"Свёрнуто");
   if(full.isTextSelectable()!=expanded&&!tvUi)full.setTextIsSelectable(expanded);
   String shownBody=expanded?note.body:"";
   if(!shownBody.contentEquals(full.getText()))full.setText(shownBody);
   full.setVisibility(expanded&&!note.body.isEmpty()?View.VISIBLE:View.GONE);
   if(expanded){showPictures();showVoices();showPdfs();showHtml();showInert();}
  }
 }
 private static String previewText(String value,int limit){
  if(value.length()<=limit)return value;
  // Do not split UTF-16 surrogate pairs in the displayed note preview.
  if(Character.isHighSurrogate(value.charAt(limit-1))&&Character.isLowSurrogate(value.charAt(limit)))limit--;
  return value.substring(0,limit);
 }
 private final class HomeCard {
  final LinearLayout view=row();
  final TextView badge=text("",21,ACCENT,true),primary=text("",16,TEXT,true),summary=text("",14,MUTED,false),count=text("",12,MUTED,false);
  final ImageButton action;
  Store.Note note;boolean link;
  HomeCard(){
   view.setTag(this);view.setMinimumHeight(dp(66));view.setPadding(dp(12),dp(7),0,dp(7));view.setFocusable(false);
   badge.setGravity(Gravity.CENTER);badge.setBackground(bg(SELECTED,12));view.addView(badge,new LinearLayout.LayoutParams(dp(48),dp(48)));
   LinearLayout labels=vert();primary.setEllipsize(TextUtils.TruncateAt.END);summary.setEllipsize(TextUtils.TruncateAt.END);
   labels.addView(primary);labels.addView(summary);labels.addView(count);view.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
   action=(ImageButton)iconButton("more","Действия",MUTED,()->{if(!selectedIds.isEmpty())toggleSelection(note);else noteMenu(note);});
   action.setFocusable(false);
   view.addView(action,new LinearLayout.LayoutParams(dp(48),dp(48)));
  }
  void bind(Store.Note n){
   note=n;boolean selected=selectedIds.contains(n.id),choosing=!selectedIds.isEmpty();
   link=n.kind==0&&!n.secure&&validLink(n.body);
   view.setBackground(selected?border(SELECTED,12,ACCENT):bg(CARD,12));view.setSelected(selected);
   badge.setVisibility(link?View.VISIBLE:View.GONE);primary.setMaxLines(link?1:2);summary.setMaxLines(link?1:2);
   primary.setPadding(link?dp(12):0,0,0,0);summary.setPadding(link?dp(12):0,0,0,0);
   String label=name(n),detail="";
   if(link){
    String host=linkHost(n.body);badge.setText(host.isEmpty()?"↗":host.substring(0,1).toUpperCase(java.util.Locale.ROOT));
    if(n.title.trim().isEmpty()||n.title.trim().equals(n.body.trim()))label=host.isEmpty()?"Ссылка":host;
    detail=host.isEmpty()?"Открыть ссылку":label.equals(host)?(n.body.startsWith("https://")?"HTTPS · Открыть сайт":"HTTP · Открыть сайт"):host;
   }else if(!n.secure&&!n.title.isEmpty())detail=n.body;
   primary.setText((n.pinned?"•  ":"")+label);summary.setText(detail);summary.setVisibility(detail.isEmpty()?View.GONE:View.VISIBLE);
   count.setText(n.attachmentCount>0?"Вложения: "+n.attachmentCount:"");count.setVisibility(!n.secure&&!link&&n.attachmentCount>0?View.VISIBLE:View.GONE);
   String hint=choosing?(selected?"Снять выделение":"Выбрать"):"Действия";
   action.setVisibility(choosing&&n.secure?View.INVISIBLE:View.VISIBLE);
   action.setImageDrawable(icon(choosing?(selected?"check":"circle"):"more",selected?ACCENT:MUTED));
   action.setContentDescription(hint);action.setTooltipText(hint);
  }
 }
 private boolean validLink(String s){try{Uri u=Uri.parse(s.trim());return ("https".equalsIgnoreCase(u.getScheme())||"http".equalsIgnoreCase(u.getScheme()))&&u.getHost()!=null;}catch(Exception e){return false;}}
 private void openLink(String s){if(!validLink(s)){toast("Введите полную ссылку http:// или https://");return;}try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(s.trim())));}catch(ActivityNotFoundException e){toast("Браузер не найден");}}
 private void noteMenu(Store.Note item){
  Store.Note n=store.get(item.id);if(n==null)return;
  if(dictating||importing){toast("Сначала завершите текущее действие");return;}
  if(!allowed(n)){showEditor(n.id);return;}
  ArrayList<String> actions=new ArrayList<>();
  if(editing!=n.id)actions.add("Редактировать");
  else actions.add(title.getVisibility()==View.GONE?"Добавить название":"Изменить название");
  actions.add(n.pinned?"Открепить":"Закрепить");
  if(!n.title.isEmpty()||!n.body.isEmpty())actions.add("Поделиться текстом");
  actions.add(store.hasPin(n.id)?"Изменить PIN-код":"Установить PIN-код");
  if(n.secure)actions.add("Снять защиту");
  actions.add("Удалить");
  AlertDialog menu=new AlertDialog.Builder(this).setTitle(name(n)).setItems(actions.toArray(new String[0]),(d,w)->{
   Store.Note current=store.get(n.id);
   if(!foreground||!unlocked||!allowed(current))return;
   switch(actions.get(w)){
    case "Редактировать":showEditor(n.id);break;
    case "Добавить название":case "Изменить название":
     if(editing!=n.id||title==null)return;
     EditText field=title;
     field.setVisibility(View.VISIBLE);
     field.post(()->{
      if(field!=title||!foreground||!field.isShown())return;
      editorScroll.scrollTo(0,0);
      field.requestFocus();field.setSelection(field.length());
      ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(field,InputMethodManager.SHOW_IMPLICIT);
     });
     break;
    case "Закрепить":case "Открепить":
     store.pin(current);
     if(editing<0)renderList();
     else if(tabletList!=null){
      tabletList.removeAllViews();tabletAdapter=null;tabletNotes=null;
      updateTabletList(getResources().getConfiguration().screenWidthDp);
     }
     toast(current.pinned?"Откреплено":"Закреплено");break;
    case "Поделиться текстом":shareText(current);break;
    case "Установить PIN-код":case "Изменить PIN-код":changeProtection(n.id,false);break;
    case "Снять защиту":changeProtection(n.id,true);break;
    case "Удалить":
     alert("Удалить запись?","Вложения также будут удалены.",()->{
      if(!allowed(store.get(n.id)))return;
      if(!attachmentWrites.canDelete(n.id)){toast("Дождитесь сохранения вложений");return;}
      if(editing==n.id)stopPlayer();store.delete(n.id);
      if(editing==n.id){editing=-1;showHome();}else renderList();
     });break;
   }
  }).show();
  trackDialog(menu,n.id);
 }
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
 private List<NoteFormatting.Range> formattingRanges(Editable value){ArrayList<NoteFormatting.Range> ranges=new ArrayList<>();for(MonoSpan span:value.getSpans(0,value.length(),MonoSpan.class))ranges.add(new NoteFormatting.Range(value.getSpanStart(span),value.getSpanEnd(span),span.type));for(SizeSpan span:value.getSpans(0,value.length(),SizeSpan.class))ranges.add(new NoteFormatting.Range(value.getSpanStart(span),value.getSpanEnd(span),"s"+span.size));for(DividerSpan span:value.getSpans(0,value.length(),DividerSpan.class))ranges.add(new NoteFormatting.Range(value.getSpanStart(span),value.getSpanEnd(span),"d"+span.colorIndex));return ranges;}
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
   if(Build.VERSION.SDK_INT<30)return;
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
  if(size!=17)e.setSpan(new SizeSpan(size),start,end,start==0&&end==e.length()?Spanned.SPAN_INCLUSIVE_INCLUSIVE:Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);editor.requestLayout();editor.invalidate();scheduleSave();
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
  FrameLayout touch=new FrameLayout(this);
  View glyph;
  if(caption.equals("Aa")){TextView a=text(caption,16,TEXT,true);a.setGravity(Gravity.CENTER);a.setSingleLine(true);a.setAutoSizeTextTypeUniformWithConfiguration(11,16,1,android.util.TypedValue.COMPLEX_UNIT_SP);glyph=a;}
  else{ImageView image=new ImageView(this);image.setImageDrawable(icon(caption,TEXT));pad(image,7,7);glyph=image;}
  glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
  glyph.setBackground(border(CARD,16,LINE));touch.addView(glyph,new FrameLayout.LayoutParams(dp(34),dp(34),Gravity.CENTER));
  touch.setForeground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x3399aabb),null,bg(Color.WHITE,18)));
  touch.setContentDescription(label);touch.setTooltipText(label);touch.setFocusable(true);click(touch,action);return touch;
 }
 private void addEditorAction(View action){if(action instanceof ImageButton)pad(action,7,10);editorToolbar.addView(action,new LinearLayout.LayoutParams(0,dp(48),1));}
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
 private void showEditor(long id){openNote(id,false);}
 private void openNote(long id,boolean preferPage){if(!unlocked){showAppLock();return;}if(editing!=id)stopPlayer();if(!flush())return;Store.Note n=store.get(id);if(n==null){showHome();return;}if(!allowed(n)){showHome();verifyNote(id,"Открыть защищённую заметку",()->{authorizedNote=id;openNote(id,preferPage);});return;}if(!n.secure)authorizedNote=-1;editing=id;settingsOpen=false;settingsPage=0;tab=n.kind;secureWindow(n.secure);if(preferPage&&tryHtmlReader(n))return;setupRoot(true);pad(root,getResources().getConfiguration().screenWidthDp<380?6:16,8);LinearLayout h=row();addIcon(h,"back","Назад",TEXT,this::back);TextView label=text((n.secure?"🔒 ":"")+(n.kind==0?"Ссылка":"Заметка"),20,TEXT,true);pad(label,8,0);h.addView(label,new LinearLayout.LayoutParams(0,-2,1));root.addView(h);gap(root,10);
  ScrollView scroll=new ScrollView(this);editorScroll=scroll;scroll.setFillViewport(true);LinearLayout content=vert();scroll.addView(content);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
  title=input("Название",false);title.setTextSize(22);title.setTypeface(Typeface.create("sans-serif-medium",0));title.setText(n.title);title.setVisibility(n.title.trim().isEmpty()?View.GONE:View.VISIBLE);content.addView(title);body=input(n.kind==0?"https://…":"Текст заметки",n.kind==1,n.kind==1);if(n.kind==0){body.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);body.setBackground(bg(CARD,12));body.setHint("Вставить ссылку");}body.setText(n.body);if(n.kind==1){applyMonoRanges(body,n.mono);installMono(body);}body.setSelectAllOnFocus(false);body.setOnFocusChangeListener((v,focused)->{if(focused)editorReadyToResume=false;});title.setOnFocusChangeListener((v,focused)->{if(focused)editorReadyToResume=false;});body.setLongClickable(true);body.setMinHeight(dp(n.kind==0?48:132));content.addView(body);gap(content,10);files=vert();content.addView(files);renderFiles();
  TextWatcher watcher=new TextWatcher(){
   int start,end;
   public void beforeTextChanged(CharSequence s,int st,int count,int after){}
   public void onTextChanged(CharSequence s,int st,int before,int count){
    start=st;end=st+count;
    if(sizeStripOpen())sizeStrip.setVisibility(View.GONE);
    scheduleSave();
   }
   public void afterTextChanged(Editable e){
    if(body==null||e!=body.getText())return;
    if(e.length()>0&&emptyTextSize!=17){
     int size=emptyTextSize;emptyTextSize=17;body.setTextSize(17);updateSize(body,0,e.length(),size);
    }
    // Include both edges for deletions that shorten a divider.
    int from=Math.max(0,Math.min(start,e.length())-1),to=Math.min(e.length(),end+1);
    for(DividerSpan span:e.getSpans(from,to,DividerSpan.class)){
     int a=e.getSpanStart(span),b=e.getSpanEnd(span);
     if(a<0||b-a!=NoteFormatting.DIVIDER.length()||!TextUtils.regionMatches(e,a,NoteFormatting.DIVIDER,0,b-a))e.removeSpan(span);
    }
   }
  };
  title.addTextChangedListener(watcher);body.addTextChangedListener(watcher);
  gap(root,6);divider(root);gap(root,5);editorToolbar=row();
  if(n.kind==1){
   sizeStrip=row();sizeStrip.setBackground(bg(CARD,14));sizeStrip.setVisibility(View.GONE);root.addView(sizeStrip,new LinearLayout.LayoutParams(-1,dp(44)));
   addEditorAction(iconButton("clip","Добавить файл",MUTED,()->{dismissEditorFormatting(body);pick();}));
   addEditorAction(formatButton("Aa","Размер текста",()->toggleSize(body,Math.min(body.getSelectionStart(),body.getSelectionEnd()),Math.max(body.getSelectionStart(),body.getSelectionEnd()))));
   addEditorAction(formatButton("mono","Моно",()->toggleMono(body,Math.min(body.getSelectionStart(),body.getSelectionEnd()),Math.max(body.getSelectionStart(),body.getSelectionEnd()))));
   addEditorAction(formatButton("divider","Добавить разделитель",()->insertDivider(body,Math.max(0,body.getSelectionEnd()))));
   addEditorAction(iconButton("more","Действия",MUTED,()->{dismissEditorFormatting(body);if(!flush())return;Store.Note now=store.get(editing);if(now!=null)noteMenu(now);}));
   addEditorAction(iconButton("check","Готово",ACCENT,this::back));
   View mic=iconButton("mic","Голосовой ввод",BG,()->{dismissEditorFormatting(body);liveVoice();});mic.setBackground(bg(ACCENT,26));editorToolbar.addView(mic,new LinearLayout.LayoutParams(dp(52),dp(52)));
  }else{
   addIcon(editorToolbar,"clip","Добавить файл",ACCENT,this::pick);editorToolbar.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));addIcon(editorToolbar,"link","Открыть ссылку",ACCENT,()->openLink(body.getText().toString()));
   addIcon(editorToolbar,"more","Действия",MUTED,()->{if(!flush())return;Store.Note now=store.get(editing);if(now!=null)noteMenu(now);});addIcon(editorToolbar,"check","Готово",ACCENT,this::back);
  }
  root.addView(editorToolbar);if(n.kind==1)restoreDraft(id);root.setFocusableInTouchMode(true);root.requestFocus();editorReadyToResume=true;
 }
 private void voiceIdle(){if(liveButton!=null){if(liveButton.getParent() instanceof android.view.ViewGroup)((android.view.ViewGroup)liveButton.getParent()).removeView(liveButton);liveButton=null;micButton=null;recordButton=null;}}
 private void scheduleSave(){
  handler.removeCallbacks(savePending);
  handler.postDelayed(savePending,300);
 }
 private boolean flush(){
  handler.removeCallbacks(savePending);
  return saveEditor(false);
 }
 private void editorSaveFailure(){
  editorSaveNotice=true;
  if(foreground)toast("Изменения не сохранены. Скопируйте текст и повторите попытку.");
 }
 private void pruneCurrentBlank(){
  if(editing>0&&attachmentWrites.canDelete(editing))
   try{store.pruneEmpty(editing);}catch(android.database.sqlite.SQLiteException unavailable){/* optional cleanup */}
 }
 private boolean saveEditor(boolean background){
  long revision=++saveRevision;
  if(editing<=0||title==null||body==null)return true;
  // Only immutable text and detached range data leave the UI thread.
  long id=editing;
  boolean authorized=authorizedNote==id;
  String t=title.getText().toString(),b=body.getText().toString();
  List<NoteFormatting.Range> ranges=formattingRanges(body.getText());
  Runnable write=()->{
   if(revision!=saveRevision)return;
   String metadata=NoteFormatting.write(ranges,b);
   android.database.sqlite.SQLiteDatabase db=store.getWritableDatabase();
   db.beginTransaction();
   Store.Note current;
   try{
    // A flush must supersede queued writes, including when reverting to the original text.
    if(revision!=saveRevision)return;
    current=store.get(id);
    if(current==null||(current.secure&&!authorized))throw new android.database.sqlite.SQLiteException("Note unavailable");
    if(!t.equals(current.title)||!b.equals(current.body)||!metadata.equals(current.mono))
     store.save(id,t,b,metadata);
    db.setTransactionSuccessful();
   }finally{db.endTransaction();}
   runOnUiThread(()->{
    if(revision!=saveRevision||editing!=id)return;
    editorSaveNotice=false;
    if(tabletAdapter!=null&&allowed(current))updateTabletTitle(current,t,b);
   });
  };
  if(!background){
   try{write.run();return true;}
   catch(android.database.sqlite.SQLiteException ex){editorSaveFailure();return false;}
  }
  noteWrites.execute(()->{
   try{write.run();}
   catch(android.database.sqlite.SQLiteException ex){
    runOnUiThread(()->{if(revision==saveRevision&&editing==id)editorSaveFailure();});
   }
  });
  return true;
 }
 private void back(){if(dictating){cancelVoice();return;}if(importing){toast("Подождите, сохраняем вложения");return;}stopDictation(false);if(!flush())return;pruneCurrentBlank();((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);showHomeAfterFlush();}
 @Override public void onBackPressed(){
  if(peerSelectionMode!=null){peerSelectionMode.finish();return;}
  if(peerMenu!=null){peerMenu.dismiss();return;}
  if(peerHtmlCard!=null){closePeerHtml();return;}
  if(peerPdfCard!=null){closePeerPdf();return;}
  if(editing>0&&body!=null&&!dictating&&(noteSelectionMode!=null||sizeStripOpen())){dismissEditorFormatting(body);return;}
  if(!selectedIds.isEmpty()){selectedIds.clear();renderList();}
  else if(expandedPeerRow!=null){stopPeerVoice();expandedPeerRow=null;notifyPeerCard();}
  else if(searchBar!=null&&searchBar.getVisibility()==View.VISIBLE)toggleHomeSearch();
  else if(settingsPage==2||settingsPage==3)settings();
  else if(settingsOpen)showHome();
  else if(editing>0&&unlocked)back();
  else super.onBackPressed();
 }
 private void shareText(Store.Note n){if(!allowed(n))return;String out=n.kind==0||n.title.isEmpty()?n.body:n.title+"\n"+n.body;startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,out),"Поделиться"));}
 private Uri uri(Store.Attachment a){return Uri.parse("content://pro.veor.notes.attachments/"+a.id);}
 private String size(long n){return android.text.format.Formatter.formatShortFileSize(this,n);}
 private void renderFiles(){
  if(files==null||editing<0)return;
  files.removeAllViews();
  List<Store.Attachment> attachments=store.files(editing);
  // A photo-only note can become visible without any text edit or autosave.
  if(tabletAdapter!=null&&!attachments.isEmpty()&&TextUtils.getTrimmedLength(title.getText())==0&&TextUtils.getTrimmedLength(body.getText())==0){
   Store.Note note=store.get(editing);
   if(note!=null&&!note.secure){note.attachmentCount=attachments.size();updateTabletTitle(note,note.title,note.body);}
  }
  if(body!=null&&editing>0&&tab==1)body.setMinHeight(dp(attachments.stream().anyMatch(a->htmlType(a)!=0)?48:132));
  for(Store.Attachment a:attachments){if(htmlType(a)!=0){renderHtmlAttachment(a);continue;}if(isPhoto(a)){renderPhoto(a);continue;}if(isVoice(a)){renderVoiceAttachment(a);continue;}LinearLayout r=row();r.setBackground(bg(CARD,12));pad(r,12,8);LinearLayout labels=vert();String displayName=a.name.startsWith("Голосовая запись ")?"Голосовая запись":a.name;TextView t=text(displayName,15,TEXT,true);t.setMaxLines(2);labels.addView(t);labels.addView(text(a.mime.equals("audio/wav")&&a.name.startsWith("Голосовая запись ")?String.format(java.util.Locale.ROOT,"%d:%02d",Math.max(0,a.size-44)/32000/60,Math.max(0,a.size-44)/32000%60)+" · "+size(a.size):size(a.size),12,MUTED,false));r.addView(labels,new LinearLayout.LayoutParams(0,-2,1));addIcon(r,"more","Действия с файлом",MUTED,()->attachmentMenu(a));r.setOnClickListener(v->openFile(a));files.addView(r);gap(files,7);}}
 // Match the declared type for content providers that lose a file extension,
 // and the name for providers that report HTML as a generic binary attachment.
 private static int htmlType(Store.Attachment a){
  String name=a.name.toLowerCase(Locale.ROOT);
  if(name.endsWith(".xhtml"))return 2;
  if(name.endsWith(".html")||name.endsWith(".htm"))return 1;
  String mime=a.mime.split(";",2)[0].trim();
  if("application/xhtml+xml".equalsIgnoreCase(mime))return 2;
  return "text/html".equalsIgnoreCase(mime)?1:0;
 }
 // Hide only the status bar: Android navigation and the keyboard remain available.
 // Restore the caller's window policy rather than changing the rest of the app.
 private void readerChrome(boolean enter){
  Window window=getWindow();View decor=window.getDecorView();
  if(enter){
   readerPreviousFlags=decor.getSystemUiVisibility();
   readerPreviousSoftInput=window.getAttributes().softInputMode;
   window.setSoftInputMode((readerPreviousSoftInput&~WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)
                            |WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
  }else window.setSoftInputMode(readerPreviousSoftInput);
  if(Build.VERSION.SDK_INT>=30){
   WindowManager.LayoutParams params=window.getAttributes();
   if(enter){
    readerPreviousCutout=params.layoutInDisplayCutoutMode;
    params.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
    window.setAttributes(params);window.setDecorFitsSystemWindows(false);
    // Own the safe rectangle explicitly instead of Android letterboxing
    // the whole window when the status bar disappears on a notched phone.
    root.setOnApplyWindowInsetsListener((v,insets)->{
     android.graphics.Insets safe=insets.getInsetsIgnoringVisibility(
       WindowInsets.Type.displayCutout()|WindowInsets.Type.navigationBars());
     android.graphics.Insets ime=insets.getInsets(WindowInsets.Type.ime());
     v.setPadding(safe.left,safe.top,safe.right,Math.max(safe.bottom,ime.bottom));
     return WindowInsets.CONSUMED;
    });root.requestApplyInsets();
   }else{
    root.setOnApplyWindowInsetsListener(null);
    params.layoutInDisplayCutoutMode=readerPreviousCutout;
    window.setAttributes(params);window.setDecorFitsSystemWindows(true);
   }
   WindowInsetsController bars=window.getInsetsController();
   if(bars==null)return;
   if(enter){
    WindowInsets insets=decor.getRootWindowInsets();
    readerPreviousStatusVisible=insets==null||insets.isVisible(WindowInsets.Type.statusBars());
    readerPreviousBehavior=bars.getSystemBarsBehavior();
    bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    bars.hide(WindowInsets.Type.statusBars());
   }else{
    bars.setSystemBarsBehavior(readerPreviousBehavior);
    if(readerPreviousStatusVisible)bars.show(WindowInsets.Type.statusBars());
   }
  }else decor.setSystemUiVisibility(enter?readerPreviousFlags|View.SYSTEM_UI_FLAG_FULLSCREEN:readerPreviousFlags);
 }
 // A title (including a share subject) names the note; body text and other
 // attachments belong in the editor and must never disappear behind a page.
 private boolean tryHtmlReader(Store.Note n){
  if(n==null||!unlocked||!allowed(n)||n.id!=editing||n.kind!=1||!n.body.trim().isEmpty()||
     importing||dictating||recording||!attachmentWrites.canDelete(n.id))return false;
  List<Store.Attachment> all=store.files(n.id);
  if(all.size()!=1||htmlType(all.get(0))==0)return false;
  // The editor recovers interrupted dictation. Never skip this for a page.
  try(android.database.Cursor draft=store.getReadableDatabase().rawQuery(
       "SELECT 1 FROM voice_draft WHERE note=? LIMIT 1", new String[]{String.valueOf(n.id)})){
   if(draft.moveToFirst())return false;
  }catch(android.database.sqlite.SQLiteException unavailable){return false;}
  title=null;body=null;setupRoot();root.setPadding(0,0,0,0);htmlReader=true;
  readerChrome(true);
  files=vert();root.addView(files,new LinearLayout.LayoutParams(-1,0,1));
  renderHtmlAttachment(all.get(0),true);
  divider(root);LinearLayout controls=row();controls.setGravity(Gravity.CENTER_VERTICAL);pad(controls,8,2);
  addIcon(controls,"back","Назад к заметкам",MUTED,this::back);
  controls.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
  TextView edit=button("Редактировать",ACCENT,()->showEditor(n.id));edit.setContentDescription("Редактировать заметку");
  edit.setSingleLine(true);edit.setEllipsize(TextUtils.TruncateAt.END);controls.addView(edit,new LinearLayout.LayoutParams(-2,dp(48)));
  root.addView(controls,new LinearLayout.LayoutParams(-1,-2));return true;
 }
 private void renderHtmlAttachment(Store.Attachment a){renderHtmlAttachment(a,false);}
 private void renderHtmlAttachment(Store.Attachment a,boolean standalone){
  LinearLayout card=vert();if(!standalone){card.setBackground(bg(CARD,14));card.setClipToOutline(true);
  LinearLayout heading=row();pad(heading,10,0);
  TextView name=text(a.name,13,MUTED,false);
  name.setSingleLine(true);name.setEllipsize(TextUtils.TruncateAt.END);
  heading.addView(name,new LinearLayout.LayoutParams(0,-2,1));
  addIcon(heading,"more","Действия с файлом",MUTED,()->attachmentMenu(a));
  card.addView(heading,new LinearLayout.LayoutParams(-1,dp(48)));}
  FrameLayout stage=new FrameLayout(this);
  int height=Math.max(200,Math.min(384,getResources().getConfiguration().screenHeightDp/2));
  card.addView(stage,new LinearLayout.LayoutParams(-1,standalone?-1:dp(height)));
  TextView cover=text("Загрузка страницы…",15,MUTED,false);
  cover.setGravity(Gravity.CENTER);cover.setBackgroundColor(CARD);pad(cover,12,8);
  stage.addView(cover,new FrameLayout.LayoutParams(-1,-1));

  class Preview implements View.OnAttachStateChangeListener,ViewTreeObserver.OnGlobalLayoutListener,
    ViewTreeObserver.OnScrollChangedListener{
   private final android.graphics.Rect visible=new android.graphics.Rect();
   private final int[] stagePos=new int[2],scrollPos=new int[2];
   private final Runnable timeout=()->failed("Страница не загрузилась");
   private SpaceHtmlViewer viewer;
   private ViewTreeObserver tree;
   private Future<?> reading;
   private int generation;
   private boolean started,detached,broken;
   public void onViewAttachedToWindow(View v){
    tree=v.getViewTreeObserver();tree.addOnGlobalLayoutListener(this);tree.addOnScrollChangedListener(this);
   }
   public void onViewDetachedFromWindow(View v){
    detached=true;
    if(tree!=null&&tree.isAlive()){tree.removeOnGlobalLayoutListener(this);tree.removeOnScrollChangedListener(this);}
    tree=null;clear();
   }
   public void onGlobalLayout(){update();}
   public void onScrollChanged(){update();}
   private boolean current(){
    return !detached&&!isDestroyed()&&card.isAttachedToWindow()&&card.getParent()==files
     &&editing==a.note&&unlocked&&allowed(store.get(a.note));
   }
   private void clear(){
    generation++;started=false;stage.removeCallbacks(timeout);
    if(reading!=null){reading.cancel(true);reading=null;}
    if(viewer!=null){SpaceHtmlViewer old=viewer;viewer=null;old.close();}
    if(!detached&&!broken)cover.setVisibility(View.VISIBLE);
   }
   private void failed(String reason){
    broken=true;clear();
    if(!current())return;
    cover.setText(reason);cover.setVisibility(View.VISIBLE);
    // Keep share/delete and the original file available without pretending it rendered.
    if(!standalone){stage.getLayoutParams().height=dp(64);stage.requestLayout();}
   }
   private void update(){
    if(detached||broken||!stage.isLaidOut()||(!standalone&&editorScroll==null))return;
    if(!stage.getLocalVisibleRect(visible)){
     // Keep nearby pages alive during normal scrolling, but don't accumulate
     // a WebView and document bytes for every attachment in a long note.
     if(started&&!standalone){
      stage.getLocationInWindow(stagePos);editorScroll.getLocationInWindow(scrollPos);
      int viewport=editorScroll.getHeight(),top=stagePos[1]-scrollPos[1];
      if(top+stage.getHeight()<=-viewport||top>=2*viewport)clear();
     }
     return;
    }
    if(started||!current())return;
    started=true;int request=++generation;
    reading=io.submit(()->{
     byte[] bytes=null;String error="Не удалось открыть страницу";
     try{
      if(a.size>SpaceHtmlViewer.MAX_BYTES)throw new SpaceHtmlViewer.PreviewLimit();
      try(InputStream in=new FileInputStream(store.file(a.id))){
       bytes=SpaceHtmlViewer.readView(in,SpaceHtmlViewer.MAX_BYTES);
      }
      if(a.size>=0&&bytes.length!=a.size)bytes=null;
     }catch(SpaceHtmlViewer.PreviewLimit tooLarge){error="Файл слишком большой для просмотра";}
     catch(IOException|RuntimeException|OutOfMemoryError ignored){}
     byte[] page=bytes;String issue=error;
     handler.post(()->{
      if(request!=generation||!current())return;
      reading=null;
      if(page==null){failed(issue);return;}
      try{
       viewer=new SpaceHtmlViewer(MainActivity.this,page,htmlType(a)==2,true,()->{
        stage.removeCallbacks(timeout);
        if(request==generation&&current())cover.setVisibility(View.GONE);
       },()->{if(request==generation)failed("Не удалось показать страницу");});
       stage.addView(viewer,0,new FrameLayout.LayoutParams(-1,-1));
       stage.postDelayed(timeout,20000);
       viewer.start();
      }catch(RuntimeException|LinkageError|OutOfMemoryError unavailable){failed("Не удалось показать страницу");}
     });
    });
   }
  }
  card.addOnAttachStateChangeListener(new Preview());
  if(standalone)files.addView(card,new LinearLayout.LayoutParams(-1,-1));else{files.addView(card);gap(files,8);}
 }
 private ImageButton playingVoiceButton;private String playingVoiceId;
 private boolean isVoice(Store.Attachment a){return "audio/wav".equals(a.mime)&&a.name.startsWith("Голосовая запись ");}
 private void renderVoiceAttachment(Store.Attachment a){long note=editing;LinearLayout card=row();card.setBackground(bg(CARD,22));pad(card,8,4);ImageButton play=(ImageButton)iconButton("play","Воспроизвести голосовое",BG,()->{});play.setBackground(bg(ACCENT,22));card.addView(play,new LinearLayout.LayoutParams(dp(48),dp(48)));click(play,()->toggleVoiceAttachment(a,play));VoiceWave w=new VoiceWave(this,ACCENT);LinearLayout.LayoutParams wp=new LinearLayout.LayoutParams(0,dp(34),1);wp.setMargins(dp(8),0,dp(6),0);card.addView(w,wp);long sec=VoiceWav.seconds(store.file(a.id));card.addView(text(String.format(Locale.ROOT,"%d:%02d",sec/60,sec%60),13,TEXT,true));if(player!=null&&a.id.equals(playingVoiceId)){playingVoiceButton=play;updatePlayButton();}addIcon(card,"more","Действия с голосовым",MUTED,()->attachmentMenu(a));files.addView(card);gap(files,8);io.execute(()->{float[] levels=new float[24];try(RandomAccessFile in=new RandomAccessFile(store.file(a.id),"r")){long samples=Math.max(0,(in.length()-44)/2);for(int j=0;j<levels.length;j++){long center=samples*j/levels.length;in.seek(44+center*2);int count=(int)Math.min(512,samples-center);long sum=0;for(int k=0;k<count;k++){int x=(short)(in.readUnsignedByte()|(in.readUnsignedByte()<<8));sum+=(long)x*x;}levels[j]=count==0?0:(float)Math.min(1,Math.sqrt(sum/(double)count)/4500.0);}}catch(IOException|RuntimeException ignored){}runOnUiThread(()->{if(unlocked&&editing==note&&card.getParent()==files)w.setLevels(levels);});});}
 private boolean mediaAllowed(Store.Attachment a){
  if(!foreground||!unlocked||editing!=a.note||!allowed(store.get(a.note)))return false;
  Store.Attachment current=store.attachment(a.id);
  return current!=null&&current.note==a.note;
 }
 private boolean audioReady;
 private Dialog playerDialog;
 private void resetPlayButton(){
  if(playingVoiceButton==null)return;
  playingVoiceButton.setImageDrawable(icon("play",BG));
  playingVoiceButton.setContentDescription("Воспроизвести голосовое");
 }
 private void updatePlayButton(){
  if(playingVoiceButton==null)return;
  if(!audioReady){playingVoiceButton.setContentDescription("Отменить загрузку");return;}
  if(player.isPlaying()){
   playingVoiceButton.setImageDrawable(icon("pause",BG));
   playingVoiceButton.setContentDescription("Приостановить голосовое");
  }else resetPlayButton();
 }
 private void toggleVoiceAttachment(Store.Attachment a,ImageButton control){
  if(!mediaAllowed(a))return;
  if(dictating||recording){toast("Сначала завершите запись");return;}
  if(player==null||!a.id.equals(playingVoiceId)){startAudio(a,control);return;}
  if(!audioReady){stopPlayer();return;}
  try{if(player.isPlaying())player.pause();else player.start();updatePlayButton();}
  catch(RuntimeException e){audioFailure(player);}
 }
 private void audioFailure(MediaPlayer owner){
  if(player!=owner)return;
  stopPlayer();toast("Не удалось воспроизвести аудио");
 }
 private void startAudio(Store.Attachment a,ImageButton control){
  stopPlayer();
  try{
   final MediaPlayer mp=new MediaPlayer();player=mp;playingVoiceId=a.id;playingVoiceButton=control;
   updatePlayButton();
   mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
   mp.setOnErrorListener((m,what,extra)->{audioFailure(m);return true;});
   mp.setOnPreparedListener(m->{
    if(player!=m)return;
    if(!mediaAllowed(a)||dictating||recording){stopPlayer();return;}
    try{
     audioReady=true;
     if(control==null)showAudioDialog(a,m);
     if(player==m){m.start();updatePlayButton();}
    }catch(RuntimeException e){audioFailure(m);}
   });
   mp.setOnCompletionListener(m->{
    if(player!=m)return;
    if(control!=null)stopPlayer();
    else try{m.seekTo(0);}catch(RuntimeException e){audioFailure(m);}
   });
   mp.setDataSource(store.file(a.id).getAbsolutePath());
   mp.prepareAsync();
  }catch(IOException|RuntimeException e){audioFailure(player);}
 }
 private void stopPlayer(){
  stopPeerVoice();
  resetPlayButton();playingVoiceButton=null;playingVoiceId=null;audioReady=false;
  MediaPlayer old=player;player=null;
  Dialog dialog=playerDialog;playerDialog=null;
  if(dialog!=null&&dialog.isShowing())dialog.dismiss();
  if(old!=null)old.release();
 }
 private void showAudioDialog(Store.Attachment a,MediaPlayer mp){
  LinearLayout layout=vert();pad(layout,16,8);
  TextView time=text("0:00",16,TEXT,true);layout.addView(time);
  SeekBar bar=new SeekBar(this);bar.setMax(mp.getDuration());bar.setMinimumHeight(dp(48));bar.setContentDescription("Позиция воспроизведения");layout.addView(bar);
  TextView play=button("Пауза",ACCENT,()->{
   if(player!=mp)return;
   if(!mediaAllowed(a)){stopPlayer();return;}
   try{if(mp.isPlaying())mp.pause();else mp.start();}catch(RuntimeException e){audioFailure(mp);}
  });play.setMinHeight(dp(48));layout.addView(play);
  bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
   public void onStartTrackingTouch(SeekBar s){}
   public void onStopTrackingTouch(SeekBar s){}
   public void onProgressChanged(SeekBar s,int n,boolean from){
    if(!from||player!=mp)return;
    if(!mediaAllowed(a)){stopPlayer();return;}
    try{mp.seekTo(n);}catch(RuntimeException e){audioFailure(mp);}
   }
  });
  AlertDialog dialog=new AlertDialog.Builder(this).setTitle(a.name).setView(layout).setPositiveButton("Закрыть",null).create();
  playerDialog=dialog;
  dialog.setOnDismissListener(d->{if(player==mp)stopPlayer();});dialog.show();trackDialog(dialog,a.note);
  handler.post(new Runnable(){public void run(){
   if(player!=mp||!dialog.isShowing())return;
   try{
    int pos=mp.getCurrentPosition(),total=mp.getDuration()/1000;
    time.setText(String.format(Locale.ROOT,"%d:%02d / %d:%02d",pos/60000,pos/1000%60,total/60,total%60));
    if(!bar.isPressed())bar.setProgress(pos);
    play.setText(mp.isPlaying()?"Пауза":"Воспроизвести");handler.postDelayed(this,250);
   }catch(RuntimeException e){audioFailure(mp);}
  }});
 }
 private boolean isPhoto(Store.Attachment a){
  return a.mime.regionMatches(true,0,"image/",0,6)
   ||a.name.toLowerCase(Locale.ROOT).matches(".*\\.(jpg|jpeg|jpe|jfif|png|webp|heic|heif|gif|bmp|avif|dng)$");
 }
 private android.graphics.Bitmap photoBitmap(Store.Attachment a,int max){
  try{
   return android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(store.file(a.id)),(decoder,info,source)->{
    int w=info.getSize().getWidth(),h=info.getSize().getHeight();
    float scale=Math.min(1f,(float)max/Math.max(w,h));
    decoder.setTargetSize(Math.max(1,Math.round(w*scale)),Math.max(1,Math.round(h*scale)));
    decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
   });
  }catch(IOException|RuntimeException|OutOfMemoryError e){return null;}
 }
 private void renderPhoto(Store.Attachment a){
  long note=editing;
  FrameLayout card=new FrameLayout(this);card.setBackground(bg(CARD,14));card.setClipToOutline(true);
  ImageView img=new ImageView(this);img.setScaleType(ImageView.ScaleType.FIT_CENTER);
  img.setContentDescription("Открыть фото");card.addView(img,new FrameLayout.LayoutParams(-1,dp(180)));
  String loading="Загрузка фото…";
  TextView placeholder=text(loading,15,MUTED,false);placeholder.setGravity(Gravity.CENTER);
  placeholder.setMaxLines(3);placeholder.setEllipsize(TextUtils.TruncateAt.END);pad(placeholder,14,0);
  card.addView(placeholder,new FrameLayout.LayoutParams(-1,-1));
  View more=iconButton("more","Действия с фото",TEXT,()->attachmentMenu(a));more.setBackground(bg(CARD,20));
  FrameLayout.LayoutParams mp=new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.TOP|Gravity.END);
  mp.setMargins(0,dp(6),dp(6),0);card.addView(more,mp);
  click(card,()->viewPhoto(a));
  class Preview implements View.OnAttachStateChangeListener,ViewTreeObserver.OnScrollChangedListener,ViewTreeObserver.OnGlobalLayoutListener{
   final android.graphics.Rect bounds=new android.graphics.Rect();
   boolean loaded;
   volatile int serial;
   public void onViewAttachedToWindow(View v){
    ViewTreeObserver tree=v.getViewTreeObserver();
    tree.addOnScrollChangedListener(this);
    tree.addOnGlobalLayoutListener(this);
    update();
   }
   public void onViewDetachedFromWindow(View v){
    ViewTreeObserver tree=v.getViewTreeObserver();
    if(tree.isAlive()){
     tree.removeOnScrollChangedListener(this);
     tree.removeOnGlobalLayoutListener(this);
    }
    clear();
   }
   public void onGlobalLayout(){update();}
   public void onScrollChanged(){update();}
   boolean visible(){
    return !isDestroyed()&&unlocked&&editing==note&&card.getParent()==files
     &&card.isAttachedToWindow()&&card.isLaidOut()&&card.getLocalVisibleRect(bounds);
   }
   void clear(){
    if(!loaded)return;
    serial++;loaded=false;img.setImageDrawable(null);
    placeholder.setText(loading);placeholder.setVisibility(View.VISIBLE);
   }
   void update(){
    if(!visible()){clear();return;}
    if(loaded)return;
    loaded=true;final int request=++serial;
    int side=Math.min(900,Math.max(320,card.getWidth()));
    io.execute(()->{
     if(request!=serial)return;
     android.graphics.Bitmap bitmap=photoBitmap(a,side);
     runOnUiThread(()->{
      if(request!=serial)return;
      if(!visible()||!allowed(store.get(note))){clear();return;}
      if(bitmap==null){placeholder.setText("Предпросмотр недоступен\n"+a.name);return;}
      img.setImageBitmap(bitmap);placeholder.setVisibility(View.INVISIBLE);
     });
    });
   }
  }
  // addView attaches synchronously in an open editor. Subscribe first, then
  // wait for real layout bounds, including after import, scrolling and resizing.
  card.addOnAttachStateChangeListener(new Preview());
  files.addView(card);gap(files,8);
 }
 private void viewPhoto(Store.Attachment a){if(!mediaAllowed(a))return;long note=editing;Dialog d=new Dialog(this,android.R.style.Theme_Material_NoActionBar);photoDialog=d;FrameLayout layout=new FrameLayout(this);layout.setBackgroundColor(Color.BLACK);ImageView img=new ImageView(this);img.setScaleType(ImageView.ScaleType.FIT_CENTER);layout.addView(img,new FrameLayout.LayoutParams(-1,-1));View close=iconButton("back","Закрыть фото",Color.WHITE,d::dismiss);close.setBackground(bg(0x99333333,24));FrameLayout.LayoutParams cp=new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.TOP|Gravity.START);cp.setMargins(dp(12),dp(12),0,0);layout.addView(close,cp);d.setContentView(layout);Store.Note n=store.get(note);if(n!=null&&n.secure||prefs.getBoolean("app_lock",false))d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);d.setOnDismissListener(x->{img.setImageDrawable(null);if(photoDialog==d)photoDialog=null;});d.show();trackDialog(d,a.note);d.getWindow().setLayout(-1,-1);io.execute(()->{android.graphics.Bitmap bitmap=photoBitmap(a,2000);runOnUiThread(()->{if(photoDialog!=d||!mediaAllowed(a)||!d.isShowing())return;if(bitmap==null){d.dismiss();unreadablePhoto(a);return;}img.setImageBitmap(bitmap);});});}
 private void unreadablePhoto(Store.Attachment a){
  if(!mediaAllowed(a))return;
  AlertDialog d=new AlertDialog.Builder(this).setTitle("Не удалось открыть фото")
   .setMessage("Попробовать открыть исходный файл в другом приложении?")
   .setNegativeButton("Отмена",null).setPositiveButton("Открыть",(dialog,which)->launchFile(a,false)).show();
  trackDialog(d,a.note);
 }
 private void attachmentMenu(Store.Attachment a){
  if(!mediaAllowed(a))return;
  AlertDialog menu=new AlertDialog.Builder(this).setTitle(a.name).setItems(new String[]{"Открыть","Поделиться файлом","Удалить"},(d,w)->{
   if(!mediaAllowed(a))return;
   if(w==0){openFile(a);return;}
   if(w==1){launchFile(a,true);return;}
   AlertDialog confirm=new AlertDialog.Builder(this).setTitle("Удалить вложение?").setMessage(a.name).setNegativeButton("Отмена",null).setPositiveButton("Удалить",(dialog,which)->{
    if(!mediaAllowed(a))return;
    if(a.id.equals(playingVoiceId))stopPlayer();
    store.remove(a);renderFiles();
   }).show();trackDialog(confirm,a.note);
  }).show();trackDialog(menu,a.note);
 }
 private void openFile(Store.Attachment a){
  if(!mediaAllowed(a))return;
  if(isPhoto(a)){viewPhoto(a);return;}
  if(a.mime.startsWith("audio/")){
   if(dictating||recording){toast("Сначала завершите запись");return;}
   startAudio(a,null);return;
  }
  launchFile(a,false);
 }
 private void launchFile(Store.Attachment a,boolean share){
  if(!mediaAllowed(a))return;
  Uri u=uri(a);
  Intent i=share?new Intent(Intent.ACTION_SEND).setType(a.mime).putExtra(Intent.EXTRA_STREAM,u):new Intent(Intent.ACTION_VIEW).setDataAndType(u,a.mime);
  i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);i.setClipData(ClipData.newRawUri(a.name,u));
  try{startActivity(share?Intent.createChooser(i,"Поделиться файлом"):i);}
  catch(ActivityNotFoundException e){toast("Нет приложения для этого типа файла");}
  catch(SecurityException e){toast("Невозможно предоставить доступ к файлу");}
 }
 private void pick(){
  if(importing||dictating){toast("Сначала завершите текущее действие");return;}
  // Snapshot after flush: unchanged saves do not advance the database revision.
  // A deleted note's SQLite row ID can be reused while the system picker is open.
  if(!flush())return;Store.Note target=store.get(editing);
  if(!allowed(target))return;
  pickNote=target.id;pickChanged=target.changed;
  // Do not restore the note keyboard over the attachment after DocumentsUI
  // returns. An inline WebView may take focus on the first tap and scroll its
  // full rectangle into view, pushing the note text off the shrunken viewport.
  root.requestFocus();
  ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);
  Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
   .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
  try{startActivityForResult(i,PICK);}
  catch(Exception e){pickNote=pickChanged=-1;toast("Выбор файлов недоступен");}
 }
 @Override protected void onActivityResult(int req,int result,Intent data){
  super.onActivityResult(req,result,data);
  if(req==PEER_SAVE_OUTPUT){finishPeerOriginal(result,data);return;}
  if(req==NotesUpdate.INSTALL_SOURCES){if(updates!=null)updates.sourcesReturned();return;}
  if(req==NotesUpdate.INSTALL_PACKAGE){if(updates!=null)updates.installerReturned(result);return;}
  if(req!=PICK)return;
  long id=pickNote,revision=pickChanged;pickNote=pickChanged=-1;
  if(result!=RESULT_OK||data==null)return;
  ArrayList<Uri> selected=uris(data);
  Runnable complete=()->{
   Store.Note n=id>0?store.get(id):null;
   if(n==null){toast("Не удалось найти исходную заметку");return;}
   if(!n.matchesRevision(id,revision)){toast("Заметка изменилась. Выберите файл ещё раз");return;}
   if(selected.isEmpty()){toast("Не удалось прочитать выбранные файлы");return;}
   Runnable attach=()->{
    if(editing!=id)showEditor(id);
    if(editing==id)importFiles(id,selected);
   };
   if(allowed(n))attach.run();
   else verifyNote(id,"Добавить в защищённую заметку",()->{
    Store.Note current=store.get(id);
    if(!unlocked||current==null||!current.secure||!current.matchesRevision(id,revision))return;
    authorizedNote=id;attach.run();
   });
  };
  if(!unlocked)afterAppUnlock=complete;else complete.run();
 }
 private ArrayList<Uri> uris(Intent i){LinkedHashSet<Uri> u=new LinkedHashSet<>();if(i.getData()!=null)u.add(i.getData());if(i.getClipData()!=null)for(int j=0;j<i.getClipData().getItemCount();j++){Uri f=i.getClipData().getItemAt(j).getUri();if(f!=null)u.add(f);}try{if(Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())){ArrayList<Uri> many=i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);if(many!=null)u.addAll(many);}else{Uri single=i.getParcelableExtra(Intent.EXTRA_STREAM);if(single!=null)u.add(single);}}catch(Exception ignored){}ArrayList<Uri> out=new ArrayList<>();for(Uri f:u)if(f!=null&&"content".equals(f.getScheme())&&!"pro.veor.notes.attachments".equals(f.getAuthority()))out.add(f);return out;}
 private void consume(){if(!unlocked||!isShare(pending)||!flush())return;Intent i=pending;pending=null;setIntent(new Intent(this,MainActivity.class));ArrayList<Uri> uf=uris(i);CharSequence cs=null;String subject=null;try{cs=i.getCharSequenceExtra(Intent.EXTRA_TEXT);subject=i.getStringExtra(Intent.EXTRA_SUBJECT);}catch(RuntimeException ignored){}String s=cs==null?"":cs.toString();if(uf.isEmpty()&&s.isEmpty())return;int kind=uf.isEmpty()&&validLink(s)?0:1;long id=store.create(kind,subject==null?"":subject,s);showEditor(id);if(!uf.isEmpty())importFiles(id,uf);}
 private void importFiles(long id,List<Uri> us){
  if(us.isEmpty()||id<=0)return;
  if(importing){toast("Импорт уже выполняется");return;}
  importing=true;attachmentWrites.beginImport(id);toast("Сохраняем файлы…");
  io.execute(()->{
   int ok=0;
   try{
    for(Uri u:us){try{store.add(id,u);ok++;}catch(Exception ignored){}}
   }finally{
    int count=ok;
    handler.post(()->{
     attachmentWrites.endImport(id);importing=false;
     if(isDestroyed())return;
     if(unlocked&&editing==id){
       // Read current editor text after a successful flush, not a stale snapshot.
       if(count!=us.size()||!flush()||!tryHtmlReader(store.get(id)))renderFiles();
      }
     toast("Сохранено: "+count+" из "+us.size());
    });
   }
  });
 }
 private boolean micPermission(int code){if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)return true;if(prefs.getBoolean("mic_requested",false)&&!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)){microphoneSettings();return false;}prefs.edit().putBoolean("mic_requested",true).apply();requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},code);return false;}
 @Override public void onRequestPermissionsResult(int req,String[] p,int[] g){super.onRequestPermissionsResult(req,p,g);if(req==MIC_SETTINGS){toast(g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED?"Доступ к микрофону разрешён":"Доступ к микрофону не предоставлен");return;}if(unlocked&&editing>0&&g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED){if(req==MIC_LIVE)liveVoice();}else toast("Нужен доступ к микрофону");}
 private LinearLayout voicePanel;private EditText voicePreview;private TextView voiceTimer,voiceStatus;private int speechRetries,voiceCaret;
 private final Set<VoiceCapture> pendingAudio=new HashSet<>();private ScrollView voiceScroll;private View sendControl,textControl;private VoiceWave wave;private VoiceCapture capture;private File voiceTemp;private boolean captureDone,captureOk,speechDone,savingVoice,dualMode;private long voiceStarted,voiceNote;private int voiceIntent;private final VoiceDraft voiceDraft=new VoiceDraft();private String voicePartial="";private boolean updatingVoicePreview;
 private final int VOICE_CONTINUE=0,VOICE_COMMIT=1,VOICE_AUDIO=2;
 private VoiceCapture.InputState voiceInput=VoiceCapture.InputState.CLEAN;
 // Main-thread only, shared across Activity recreation. SQLite may reuse a
 // deleted row ID, so never remove a note until its last writer has returned.
 static final class AttachmentWrites {
  private final Map<Long,Integer> audio=new HashMap<>(),imports=new HashMap<>();
  void beginAudio(long id){audio.merge(id,1,Integer::sum);}
  void beginImport(long id){imports.merge(id,1,Integer::sum);}
  void endAudio(long id){release(audio,id);}
  void endImport(long id){release(imports,id);}
  private void release(Map<Long,Integer> pending,long id){
   pending.computeIfPresent(id,(key,count)->count>1?count-1:null);
  }
  boolean audioPending(long id){return audio.containsKey(id);}
  boolean canDelete(long id){return !audioPending(id)&&!imports.containsKey(id);}
 }
 private static final AttachmentWrites attachmentWrites=new AttachmentWrites();
 private boolean draftPending;
 private final Runnable checkpoint=()->{
  draftPending=false;
  if(!dictating||dictationStopping||editing!=voiceNote)return;
  String value=voiceDraft.display();
  try{
   if(value.trim().isEmpty())clearDraft(voiceNote);
   else store.getWritableDatabase().execSQL("INSERT OR REPLACE INTO voice_draft(note,text,caret) VALUES(?,?,?)",new Object[]{voiceNote,value,voiceCaret});
  }catch(android.database.SQLException e){voiceMessage("Черновик не сохранён. Проверьте свободное место");}
 };
 private void scheduleDraft(){
  if(!dictating||draftPending)return;
  draftPending=true;handler.postDelayed(checkpoint,900);
 }
 private void clearDraft(long id){store.getWritableDatabase().delete("voice_draft","note=?",new String[]{String.valueOf(id)});}
 private boolean restoreDraft(long id){
  if(attachmentWrites.audioPending(id)||editing!=id||body==null||!unlocked)return false;
  try{
   if(!allowed(store.get(id)))return false;
   String value;int caret;
   try(android.database.Cursor c=store.getReadableDatabase().rawQuery("SELECT text,caret FROM voice_draft WHERE note=?",new String[]{String.valueOf(id)})){
    if(!c.moveToFirst())return true;
    value=c.getString(0);caret=c.getInt(1);
   }
   if(value.trim().isEmpty()){clearDraft(id);return true;}
   if(!insertTranscript(value.trim(),id,caret,value))return false;
   body.post(()->{if(editing==id&&unlocked)toast("Восстановлен текст диктовки");});
   return true;
  }catch(android.database.sqlite.SQLiteException failure){transcriptSaveFailure();return false;}
 }
 private void cancelVoice(){
  if(!dictating||dictationStopping)return;
  long token=dictationId;
  AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Удалить диктовку?")
    .setMessage("Текст и звук этой записи будут удалены.")
    .setNegativeButton("Продолжить",null).setPositiveButton("Удалить",(d,w)->{
     if(token==dictationId&&dictating&&!dictationStopping){clearDraft(voiceNote);stopDictation(false);}
    }).show();
  trackDialog(dialog,voiceNote);
 }
 private void buildVoicePanel(){
  editorToolbar.setVisibility(View.GONE);voicePanel=vert();voiceStatus=text("",13,MUTED,false);voiceStatus.setVisibility(View.GONE);voicePanel.addView(voiceStatus);LinearLayout previewRow=row();previewRow.setGravity(Gravity.BOTTOM);
  voiceScroll=new ScrollView(this){@Override protected void onMeasure(int ws,int hs){int max=dp(getResources().getConfiguration().screenHeightDp<550?96:160);int mode=MeasureSpec.getMode(hs),size=MeasureSpec.getSize(hs);super.onMeasure(ws,MeasureSpec.makeMeasureSpec(mode==MeasureSpec.UNSPECIFIED?max:Math.min(max,size),MeasureSpec.AT_MOST));}};voiceScroll.setBackground(border(CARD,22,LINE));voicePreview=input("Говорите…",true);voicePreview.setTextSize(18);voicePreview.setFocusableInTouchMode(true);voicePreview.setFocusable(true);voicePreview.setCursorVisible(true);voicePreview.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){}public void afterTextChanged(Editable e){if(dictating&&!updatingVoicePreview){voiceDraft.userEdit(e.toString());scheduleDraft();}}});voicePreview.setMinHeight(dp(48));voicePreview.setGravity(Gravity.CENTER_VERTICAL);voicePreview.setLineSpacing(dp(3),1f);pad(voicePreview,14,12);voiceScroll.addView(voicePreview);previewRow.addView(voiceScroll,new LinearLayout.LayoutParams(0,-2,1));
  voicePanel.addView(previewRow);
  LinearLayout levels=row();pad(levels,6,0);
  voiceTimer=text("● 0:00",14,TEXT,true);
  levels.addView(voiceTimer,new LinearLayout.LayoutParams(-2,-2));
  wave=new VoiceWave(this,ACCENT);
  LinearLayout.LayoutParams waveParams=new LinearLayout.LayoutParams(0,dp(26),1);
  waveParams.setMargins(dp(12),0,0,0);levels.addView(wave,waveParams);
  voicePanel.addView(levels,new LinearLayout.LayoutParams(-1,dp(36)));
  LinearLayout bottom=row();
  View cancel=iconButton("trash","Удалить диктовку",TEXT,this::cancelVoice);
  cancel.setBackground(bg(CARD,24));bottom.addView(cancel,new LinearLayout.LayoutParams(dp(48),dp(48)));
  TextView insert=button("Вставить текст",BG,()->finishVoice(VOICE_COMMIT));
  insert.setBackground(bg(ACCENT,24));insert.setSingleLine(true);insert.setAutoSizeTextTypeUniformWithConfiguration(11,16,1,android.util.TypedValue.COMPLEX_UNIT_SP);
  pad(insert,6,0);textControl=insert;
  LinearLayout.LayoutParams center=new LinearLayout.LayoutParams(0,dp(48),1);center.setMargins(dp(10),0,dp(10),0);bottom.addView(insert,center);
  sendControl=iconButton("audio","Прикрепить голосовую запись",ACCENT,()->finishVoice(VOICE_AUDIO));
  sendControl.setBackground(bg(SELECTED,24));bottom.addView(sendControl,new LinearLayout.LayoutParams(dp(48),dp(48)));
  voicePanel.addView(bottom);root.addView(voicePanel);
 }
 private void voiceDictionary(){
  EditText words=input("По одному слову или выражению в строке",true);
  words.setText(prefs.getString("voice_words",""));words.setMinLines(3);words.setMaxLines(7);
  words.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1500)});
  AlertDialog d=new AlertDialog.Builder(this).setTitle("Словарь диктовки")
   .setMessage("Имена и названия для подсказки системной службе речи на Android 13+. Служба может использовать интернет и игнорировать подсказки. Не вводите секретные данные.")
   .setView(words).setNegativeButton("Отмена",null)
   .setPositiveButton("Сохранить",(dialog,w)->prefs.edit().putString("voice_words",words.getText().toString().trim()).apply()).show();
  trackDialog(d,-1);
 }
 private void liveVoice(){if(attachmentWrites.audioPending(editing)){toast("Сохраняю голосовую запись…");return;}if(dictating||body==null||!micPermission(MIC_LIVE))return;stopPlayer();if(!flush()||!restoreDraft(editing))return;speechRetries=0;
  voiceCaret=body.hasFocus()?body.getSelectionEnd():body.length();
  ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);
  dictating=true;dictationStopping=false;voiceIntent=VOICE_CONTINUE;voiceNote=editing;voiceDraft.reset();voicePartial="";voiceStarted=SystemClock.elapsedRealtime();voiceInput=VoiceCapture.InputState.CLEAN;captureDone=false;captureOk=false;speechDone=false;savingVoice=false;dualMode=Build.VERSION.SDK_INT>=33;long token=++dictationId;buildVoicePanel();tickVoice(token);
  if(!dualMode){sendControl.setVisibility(View.GONE);startSpeechSession(token,null);return;}
  try{voiceTemp=File.createTempFile("voice-",".wav",getCacheDir());final long originalNote=voiceNote;final VoiceCapture[] holder=new VoiceCapture[1];VoiceCapture c=new VoiceCapture(voiceTemp,new VoiceCapture.Callbacks(){
   private boolean valid(){return dictating&&dictationId==token&&capture==holder[0];}
   public void level(float level){handler.post(()->{if(valid()&&wave!=null)wave.level(level);});}
   public void inputChanged(VoiceCapture.InputState state){handler.post(()->{
    if(!valid()||dictationStopping)return;
    voiceInput=state;
    showVoiceTime(capture.recordedMillis(),state!=VoiceCapture.InputState.SILENCED);
    voiceMessage(state.message(false,false));
    if(state==VoiceCapture.InputState.SILENCED){
     if(wave!=null)wave.level(0);
     handler.removeCallbacks(checkpoint);checkpoint.run();
    }
   });}
   public void speechUnavailable(){handler.post(()->{if(valid()){SpeechRecognizer sr=recognizer;recognizer=null;if(sr!=null){try{sr.cancel();}catch(RuntimeException ignored){}endSpeechSession(sr);}speechDone=true;speechWarning();maybeFinish(token);}});}
   public void finished(File f,boolean ok){handler.post(()->{if(pendingAudio.remove(holder[0])){
    if(ok)saveAudioFile(f,originalNote,token);
    else{f.delete();audioFinished(originalNote,token,false);}
    return;
   }
   if(!valid()){f.delete();return;}
   voiceInput=capture.inputState;
   showVoiceTime(capture.recordedMillis(),false);
   capture=null;captureDone=true;captureOk=ok;
   if(voiceIntent==VOICE_CONTINUE){
    if(!ok&&sendControl!=null)sendControl.setVisibility(View.GONE);
    voiceMessage(voiceInput.message(true,ok));
    if(voiceInput==VoiceCapture.InputState.INTERRUPTED){handler.removeCallbacks(checkpoint);checkpoint.run();}
   }
   maybeFinish(token);
  });}
  });holder[0]=c;capture=c;startSpeechSession(token,c.speechInput());c.start();
  }catch(IOException|RuntimeException e){if(voiceTemp!=null)voiceTemp.delete();voiceTemp=null;capture=null;dualMode=false;sendControl.setVisibility(View.GONE);startSpeechSession(token,null);}
 }
 private Intent speechIntent(ParcelFileDescriptor input){Intent i=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_LANGUAGE,"ru-RU").putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true).putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,1).putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,false);
  if(Build.VERSION.SDK_INT>=33){ArrayList<String> hints=new ArrayList<>();
   for(String line:prefs.getString("voice_words","").split("\n"))if(!line.trim().isEmpty())hints.add(line.trim());
   if(!hints.isEmpty())i.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS,hints);
   i.putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING,RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY);i.putExtra(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS,false);i.putExtra(RecognizerIntent.EXTRA_ENABLE_BIASING_DEVICE_CONTEXT,false);if(input!=null){i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE,input);i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT,1);i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING,AudioFormat.ENCODING_PCM_16BIT);i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE,VoiceCapture.RATE);i.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION,RecognizerIntent.EXTRA_AUDIO_SOURCE);}}return i;}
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
 private void speechWarning(){
  VoiceCapture.InputState input=capture==null?voiceInput:capture.inputState;
  if(input!=VoiceCapture.InputState.CLEAN){voiceMessage(input.message(captureDone,captureOk));return;}
  voiceMessage(capture!=null&&capture.recordedMillis()>0?"Распознавание прервано · запись звука продолжается":"Распознавание остановлено");
 }
 private void speechTerminated(SpeechRecognizer sr,long token,boolean error){endSpeechSession(sr);speechDone=true;if(voiceIntent!=VOICE_CONTINUE){maybeFinish(token);return;}if(error){if(capture!=null)capture.disableSpeech();speechWarning();return;}handler.postDelayed(()->{if(!dictating||dictationId!=token||dictationStopping)return;if(dualMode){if(capture==null||capture.inputState!=VoiceCapture.InputState.CLEAN)return;try{startSpeechSession(token,capture.renewSpeech());}catch(IOException e){capture.disableSpeech();speechWarning();}}else startSpeechSession(token,null);},speechRetries==0?180:700*speechRetries);}
 private void endSpeechSession(SpeechRecognizer sr){if(recognizer==sr)recognizer=null;try{sr.destroy();}catch(RuntimeException ignored){}}
 private void finishVoice(int intent){if(!dictating||dictationStopping)return;if(intent==VOICE_AUDIO){handler.removeCallbacks(checkpoint);checkpoint.run();}voiceIntent=intent;dictationStopping=true;long token=dictationId;if(intent==VOICE_AUDIO&&(!dualMode||voiceTemp==null)){dictationStopping=false;voiceIntent=VOICE_CONTINUE;toast("Голосовая запись недоступна");return;}
  if(intent==VOICE_AUDIO){attachmentWrites.beginAudio(voiceNote);SpeechRecognizer sr=recognizer;recognizer=null;if(sr!=null){try{sr.cancel();}catch(RuntimeException ignored){}endSpeechSession(sr);}speechDone=true;}
  if(capture!=null)capture.stop();else if(!dualMode&&recognizer!=null){try{recognizer.stopListening();}catch(RuntimeException e){endSpeechSession(recognizer);speechDone=true;}}
  maybeFinish(token);handler.postDelayed(()->{if(dictating&&dictationId==token&&dictationStopping&&voiceIntent==VOICE_COMMIT){if(recognizer!=null){endSpeechSession(recognizer);}speechDone=true;maybeFinish(token);}},3500);
 }
 private void saveAudioFile(File file,long note,long token){
  io.execute(()->{
   boolean ok=false;
   try(InputStream in=new FileInputStream(file)){
    store.copyRecordedVoice(note,in);ok=true;
   }catch(IOException|RuntimeException ignored){}finally{
    boolean saved=ok;
    handler.post(()->audioFinished(note,token,saved));
    file.delete();
   }
  });
 }
 private void audioFinished(long note,long token,boolean saved){
  attachmentWrites.endAudio(note);
  if(saved)clearDraft(note);
  if(dictating&&dictationId==token)stopDictation(false);
  if(!isDestroyed()&&unlocked&&editing==note&&allowed(store.get(note))){
   if(!saved)restoreDraft(note);
   renderFiles();
  }
  if(!saved)toast("Не удалось сохранить аудио");
 }
 private void maybeFinish(long token){if(!dictating||dictationId!=token||!dictationStopping||savingVoice)return;if(dualMode&&!captureDone)return;if(voiceIntent==VOICE_AUDIO){if(!captureOk||voiceTemp==null){audioFinished(voiceNote,token,false);return;}savingVoice=true;File file=voiceTemp;long note=voiceNote;voiceTemp=null;saveAudioFile(file,note,token);return;}if(voiceIntent==VOICE_COMMIT&&speechDone){String draft=voiceDraft.display().trim();if(draft.isEmpty()){dictationStopping=false;voiceIntent=VOICE_CONTINUE;clearDraft(voiceNote);if(dualMode&&captureOk)voiceMessage("Текст не распознан. Можно сохранить голосовое");else{stopDictation(false);toast("Текст не распознан. Попробуйте ещё раз");}return;}commitDraft(draft);}}
 private void showVoiceTime(long millis,boolean active){
  if(voiceTimer==null)return;
  long seconds=Math.max(0,millis/1000);
  SpannableString label=new SpannableString(String.format(java.util.Locale.ROOT,"%s%d:%02d",active?"● ":"",seconds/60,seconds%60));
  if(active)label.setSpan(new android.text.style.ForegroundColorSpan(0xffdb6464),0,1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
  voiceTimer.setText(label);
 }
 private void tickVoice(long token){
  if(!dictating||token!=dictationId||captureDone)return;
  if(speechDone&&!dualMode&&voiceStatus!=null&&voiceStatus.getVisibility()==View.VISIBLE&&speechRetries==0)return;
  if(capture!=null)showVoiceTime(capture.recordedMillis(),capture.inputState!=VoiceCapture.InputState.SILENCED);
  else showVoiceTime(SystemClock.elapsedRealtime()-voiceStarted,true);
  handler.postDelayed(()->tickVoice(token),1000);
 }
 private String speechText(Bundle b){if(b==null)return "";ArrayList<String> a=b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);if(a==null)return "";for(String candidate:a)if(candidate!=null&&!candidate.trim().isEmpty())return candidate.replaceAll("[ \t]+"," ").trim();return "";}
 private String joined(String a,String b){return b.isEmpty()?a:a.isEmpty()||Character.isWhitespace(a.charAt(a.length()-1))?a+b:a+" "+b;}
 private void commitPhrase(String text,boolean confirmed){String status=voiceDraft.finish(text,confirmed&&!text.isEmpty());voicePartial="";renderVoice();if(status!=null)toast(status);}
 private void renderVoice(){if(voicePreview==null)return;scheduleDraft();String draft=voiceDraft.display();Editable e=voicePreview.getText();String old=e.toString();if(old.equals(draft))return;int prefix=0,max=Math.min(old.length(),draft.length());while(prefix<max&&old.charAt(prefix)==draft.charAt(prefix))prefix++;int suffix=0;while(suffix<old.length()-prefix&&suffix<draft.length()-prefix&&old.charAt(old.length()-1-suffix)==draft.charAt(draft.length()-1-suffix))suffix++;int oldEnd=old.length()-suffix,newEnd=draft.length()-suffix;int start=voicePreview.getSelectionStart(),end=voicePreview.getSelectionEnd();boolean focused=voicePreview.hasFocus();updatingVoicePreview=true;try{e.replace(prefix,oldEnd,draft,prefix,newEnd);if(focused&&start==old.length()&&end==old.length()&&android.view.inputmethod.BaseInputConnection.getComposingSpanStart(e)<0){voicePreview.setSelection(e.length());}else if(focused&&start>=0&&end>=0){int a=mapVoiceCaret(start,prefix,oldEnd,newEnd),b=mapVoiceCaret(end,prefix,oldEnd,newEnd);voicePreview.setSelection(Math.max(0,Math.min(e.length(),a)),Math.max(0,Math.min(e.length(),b)));}else{voicePreview.setSelection(e.length());}}finally{updatingVoicePreview=false;}if(!focused&&voiceScroll!=null)voiceScroll.post(()->{if(voiceScroll!=null)voiceScroll.fullScroll(View.FOCUS_DOWN);});}
 private int mapVoiceCaret(int pos,int prefix,int oldEnd,int newEnd){if(pos<=prefix)return pos;if(pos>=oldEnd)return pos+newEnd-oldEnd;return Math.min(pos,newEnd);}
 private boolean interruptVoice(){
  if(!dictating)return true;
  if(voiceIntent==VOICE_AUDIO&&capture!=null)pendingAudio.add(capture);
  String draft=voiceDraft.display().trim();
  if(voiceIntent!=VOICE_AUDIO&&!draft.isEmpty())return commitDraft(draft);
  if(voiceIntent!=VOICE_AUDIO){
   try{clearDraft(voiceNote);}
   catch(android.database.sqlite.SQLiteException failure){transcriptSaveFailure();return false;}
  }
  stopDictation(false);
  return true;
 }
 private boolean commitDraft(String draft){
  if(editing!=voiceNote||body==null||draft.isEmpty())return false;
  if(!insertTranscript(draft,voiceNote,body.hasFocus()?body.getSelectionEnd():voiceCaret,null)){
   dictationStopping=false;voiceIntent=VOICE_CONTINUE;
   return false;
  }
  stopDictation(false);
  return true;
 }
 private void transcriptSaveFailure(){
  if(!foreground){voiceSaveNotice=true;return;}
  if(dictating)voiceMessage("Не удалось вставить текст. Попробуйте ещё раз.");
  else toast("Не удалось восстановить диктовку. Черновик не удалён.");
 }
 private boolean insertTranscript(String draft,long noteId,int at,String expectedDraft){
  if(editing!=noteId||body==null||title==null||!unlocked||draft.isEmpty())return false;
  int originalCaret=at;
  Editable e=body.getText();
  if(at<0||at>e.length())at=e.length();
  int prev=at-1;
  while(prev>=0&&Character.isWhitespace(e.charAt(prev))&&e.charAt(prev)!='\n')prev--;
  if(prev<0||".!?…\n".indexOf(e.charAt(prev))>=0){int first=draft.codePointAt(0);draft=new String(Character.toChars(Character.toUpperCase(first)))+draft.substring(Character.charCount(first));}
  if(at>0&&!Character.isWhitespace(e.charAt(at-1))&&"([«".indexOf(e.charAt(at-1))<0&&".,;:!?)]»".indexOf(draft.charAt(0))<0)draft=" "+draft;
  int end=at+draft.length();
  if(at<e.length()&&!Character.isWhitespace(e.charAt(at))&&".,;:!?)]»".indexOf(e.charAt(at))<0)draft+=" ";
  SpannableStringBuilder staged=new SpannableStringBuilder(e);
  staged.insert(at,draft);
  // Match the editor's one-time size rule without firing any of its watchers.
  if(emptyTextSize!=17)staged.setSpan(new SizeSpan(emptyTextSize),0,staged.length(),Spanned.SPAN_INCLUSIVE_INCLUSIVE);
  String t=title.getText().toString(),b=staged.toString(),metadata=NoteFormatting.write(formattingRanges(staged),staged);
  ++saveRevision; // Older queued editor writes must not overwrite this transaction.
  Store.Note current;
  try{
   android.database.sqlite.SQLiteDatabase db=store.getWritableDatabase();
   db.beginTransaction();
   try{
    current=store.get(noteId);
    if(!allowed(current))return false;
    if(expectedDraft!=null&&db.delete("voice_draft","note=? AND text=? AND caret=?",
         new String[]{String.valueOf(noteId),expectedDraft,String.valueOf(originalCaret)})!=1)return false;
    store.save(noteId,t,b,metadata);
    if(expectedDraft==null)clearDraft(noteId);
    db.setTransactionSuccessful();
   }finally{db.endTransaction();}
  }catch(android.database.sqlite.SQLiteException failure){transcriptSaveFailure();return false;}
  // Only a committed edit reaches the live widget, tablet preview or autosave.
  e.insert(at,draft);body.setSelection(Math.min(end,e.length()));
  handler.removeCallbacks(savePending);editorSaveNotice=false;voiceSaveNotice=false;
  if(tabletAdapter!=null&&allowed(current))updateTabletTitle(current,t,b);
  return true;
 }
 private void stopDictation(boolean unused){if(!dictating&&recognizer==null&&capture==null)return;handler.removeCallbacks(checkpoint);draftPending=false;dictating=false;dictationStopping=false;voiceIntent=VOICE_CONTINUE;dictationId++;VoiceCapture current=capture;capture=null;if(current!=null)current.stop();else if(voiceTemp!=null)voiceTemp.delete();voiceTemp=null;if(recognizer!=null){SpeechRecognizer sr=recognizer;recognizer=null;try{sr.cancel();sr.destroy();}catch(Exception ignored){}}if(voicePanel!=null&&voicePanel.getParent() instanceof android.view.ViewGroup)((android.view.ViewGroup)voicePanel.getParent()).removeView(voicePanel);savingVoice=false;voicePanel=null;voicePreview=null;voiceTimer=null;voiceStatus=null;voiceScroll=null;wave=null;textControl=null;sendControl=null;if(editorToolbar!=null)editorToolbar.setVisibility(View.VISIBLE);voiceDraft.reset();voicePartial="";}
 @Override protected void onStart(){
  super.onStart();foreground=true;
  peerHub=SpaceHub.get(this);peerHub.listen(peerNotesChanged);
  SpaceLocalRelease.stopRetiredCloudJobs(this);
  if(!unlocked)return;
  if(editing>0&&!allowed(store.get(editing))){showHomeAfterFlush();return;}
  if(homeList!=null)renderList();
  if(tabletList!=null&&tabletAdapter!=null){
   tabletList.removeAllViews();tabletAdapter=null;tabletNotes=null;
   updateTabletList(getResources().getConfiguration().screenWidthDp);refreshPeerRows(false);
  }
 }
 @Override protected void onResume(){super.onResume();peerPlaybackResumed=true;if(unlocked&&peerHub!=null)peerHub.resumeNoteExchange();if(voiceSaveNotice){voiceSaveNotice=false;toast("Не удалось вставить текст диктовки.");}if(editorSaveNotice){editorSaveNotice=false;toast("Не удалось сохранить изменения. Проверьте свободное место.");}if(updates!=null&&unlocked)handler.post(()->updates.resume());if(!unlocked&&!appLockPrompted&&!authenticating)handler.post(()->{if(!unlocked&&!isFinishing())requestAppUnlock();});}
 @Override protected void onPause(){peerPlaybackResumed=false;closePeerHtml();closePeerPdf();stopPeerVoice();flush();super.onPause();}
 @Override protected void onStop(){foreground=false;cancelHomeSearch();
  if(peerHub!=null){peerHub.unlisten(peerNotesChanged);peerHub=null;}
  resetPeerRows();
  if(tabletAdapter!=null)tabletAdapter.notifyDataSetChanged();
  if(homeList!=null&&homeList.getAdapter() instanceof HomeAdapter){
   HomeAdapter adapter=(HomeAdapter)homeList.getAdapter();
   adapter.peers=Collections.emptyList();adapter.notifyDataSetChanged();
   if(peerNotesHint!=null)peerNotesHint.setVisibility(View.GONE);
  }
  handler.removeCallbacks(clearFeedback);clearFeedback.run();closeNoteDialogs();stopPlayer();if(!interruptVoice())stopDictation(false);flush();if(photoDialog!=null){photoDialog.dismiss();photoDialog=null;}if(authorizedNote!=-1&&!authenticating){authorizedNote=-1;showHomeAfterFlush();}super.onStop();}
 @Override protected void onDestroy(){if(peerOriginal!=null)clearPeerOriginal(peerOriginal);cancelHomeSearch();if(updates!=null)updates.destroy();stopDictation(false);flush();if(authSignal!=null)authSignal.cancel();super.onDestroy();}
}
