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
 private Store store; private android.content.SharedPreferences prefs;
 private LinearLayout root,list,files,editorToolbar;
 private EditText title,body,search; private TextView micButton,recordButton,liveButton;
 private long editing=-1,authorizedNote=-1; private final LinkedHashSet<Long> selectedIds=new LinkedHashSet<>(); private LinearLayout homeActions; private TextView homeTitle; private View homeCreate; private boolean dictationStopping; private int voiceMode; private long dictationId; private int tab=1; private boolean unlocked,authenticating,external,importing,dictating,recording,departed,settingsOpen;
 private String query="",baseText="",partial="";
 private SpeechRecognizer recognizer; private MediaPlayer player; private MediaRecorder recorder; private File recordingFile;
 private CancellationSignal authSignal; private Intent pending; private Runnable savePending;
 private long recordStart; private long recordNote; private VoiceCapture live; private SpeechRecognizer liveRecognizer; private boolean liveStopping; private long liveNote; private String liveCommitted=""; private String livePartial="";
 private ArrayList<Uri> pendingFiles; private long pickNote=-1;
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
 private void createNote(){long id=store.create(tab,"","");showEditor(id);if(body!=null){EditText target=body;target.requestFocus();target.postDelayed(()->{if(body==target)((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(target,InputMethodManager.SHOW_IMPLICIT);},120);}}
 private void settingRow(String iconName,String label,Runnable click){LinearLayout r=row();r.setMinimumHeight(dp(52));pad(r,6,3);ImageView i=new ImageView(this);i.setImageDrawable(icon(iconName,ACCENT));r.addView(i,new LinearLayout.LayoutParams(dp(26),dp(26)));TextView t=text(label,16,TEXT,false);pad(t,8,0);r.addView(t,new LinearLayout.LayoutParams(0,-2,1));ImageView arrow=new ImageView(this);arrow.setImageDrawable(icon("right",MUTED));r.addView(arrow,new LinearLayout.LayoutParams(dp(24),dp(24)));click(r,click);root.addView(r);divider(root);}
 private void info(String titleText,String details){new AlertDialog.Builder(this).setTitle(titleText).setMessage(details).setPositiveButton("OK",null).show();}
 private void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_SHORT).show();}
 private void alert(String title,String message,Runnable yes){new AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Отмена",null).setPositiveButton("Да",(d,w)->yes.run()).show();}
 private EditText input(String hint,boolean multi){EditText e=new EditText(this);e.setTextColor(TEXT);e.setHintTextColor(MUTED);e.setHint(hint);e.setTextSize(17);e.setBackgroundColor(Color.TRANSPARENT);pad(e,12,10);e.setGravity(Gravity.TOP|Gravity.START);e.setInputType(android.text.InputType.TYPE_CLASS_TEXT|(multi?android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE|android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES:android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES));e.setSingleLine(!multi);return e;}
 @Override public void onCreate(Bundle b){prefs=getSharedPreferences("settings",MODE_PRIVATE);applyPalette();super.onCreate(b);applySystemBars();store=new Store(this);tab=prefs.getInt("tab",1);pending=getIntent();unlocked=true;if(prefs.getBoolean("locked",false)){store.migrateGlobalLock();revokeUriPermission(Uri.parse("content://pro.veor.notes.attachments"),Intent.FLAG_GRANT_READ_URI_PERMISSION);prefs.edit().remove("locked").commit();}if(b!=null){editing=b.getLong("editing",-1);tab=b.getInt("tab",tab);settingsPage=b.getInt("settingsPage",0);}int restoredPage=settingsPage;display();if(restoredPage==2)appearance();else if(restoredPage==1)settings();}
 @Override protected void onSaveInstanceState(Bundle b){flush();b.putLong("editing",editing);b.putInt("tab",tab);b.putInt("settingsPage",settingsPage);super.onSaveInstanceState(b);}
 @Override protected void onNewIntent(Intent i){super.onNewIntent(i);setIntent(i);if(!isShare(i))return;if(authenticating&&authSignal!=null)authSignal.cancel();pending=i;stopDictation(false);consume();}
 private boolean isShare(Intent i){if(i==null)return false;String a=i.getAction();return Intent.ACTION_SEND.equals(a)||Intent.ACTION_SEND_MULTIPLE.equals(a)||Intent.ACTION_VIEW.equals(a);}
 private void display(){long restored=editing;editing=-1;showHome();if(isShare(pending)){consume();return;}if(restored>0&&store.get(restored)!=null)showEditor(restored);}
 private void setupRoot(){root=vert();root.setBackgroundColor(BG);pad(root,16,8);setContentView(root);}
 private int authTypes(){return BiometricManager.Authenticators.BIOMETRIC_WEAK|BiometricManager.Authenticators.DEVICE_CREDENTIAL;}
 private boolean canAuthenticate(){return getSystemService(BiometricManager.class).canAuthenticate(authTypes())==BiometricManager.BIOMETRIC_SUCCESS;}
 private void secureWindow(boolean yes){if(yes)getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);}
 private void authenticateNote(String action,Runnable accepted){if(authenticating)return;if(!canAuthenticate()){new AlertDialog.Builder(this).setTitle("Настройте защиту").setMessage("Добавьте отпечаток, распознавание лица или код блокировки в настройках Android.").setNegativeButton("Отмена",null).setPositiveButton("Настроить",(d,w)->enrollBiometrics()).show();return;}boolean biometric=getSystemService(BiometricManager.class).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)==BiometricManager.BIOMETRIC_SUCCESS;showAuthentication(action,accepted,biometric);}
 private void showAuthentication(String action,Runnable accepted,boolean biometric){
  if(authenticating||isDestroyed())return;authenticating=true;authSignal=new CancellationSignal();
  try{BiometricPrompt.Builder builder=new BiometricPrompt.Builder(this).setTitle(action).setConfirmationRequired(false).setAllowedAuthenticators(biometric?BiometricManager.Authenticators.BIOMETRIC_WEAK:BiometricManager.Authenticators.DEVICE_CREDENTIAL);
   if(biometric)builder.setNegativeButton("Код экрана",getMainExecutor(),(d,w)->{authenticating=false;handler.postDelayed(()->showAuthentication(action,accepted,false),180);});
   builder.build().authenticate(authSignal,getMainExecutor(),new BiometricPrompt.AuthenticationCallback(){public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r){authenticating=false;if(!isDestroyed())accepted.run();}public void onAuthenticationError(int code,CharSequence err){authenticating=false;if(code!=BiometricPrompt.BIOMETRIC_ERROR_CANCELED&&code!=BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED){if(biometric&&(code==BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT||code==BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT))handler.post(()->showAuthentication(action,accepted,false));else toast(err.toString());}}});
  }catch(RuntimeException e){authenticating=false;toast("Биометрия недоступна");}
 }
 private boolean allowed(Store.Note n){return n!=null&&(!n.secure||authorizedNote==n.id);}
 private void toggleProtection(Store.Note n){flush();authenticateNote(n.secure?"Снять защиту":"Защитить заметку",()->{Store.Note current=store.get(n.id);if(current==null)return;boolean enable=!current.secure;if(enable){for(Store.Attachment a:store.files(n.id))revokeUriPermission(uri(a),Intent.FLAG_GRANT_READ_URI_PERMISSION);}store.setSecure(n.id,enable);authorizedNote=-1;showHome();toast(enable?"Заметка защищена":"Защита снята");});}
 private void settings(){settingsOpen=true;settingsPage=1;setupRoot();LinearLayout h=row();addIcon(h,"back","Назад",TEXT,this::showHome);TextView t=text("Настройки",23,TEXT,true);pad(t,8,0);h.addView(t,new LinearLayout.LayoutParams(0,dp(48),1));root.addView(h);gap(root,12);
  settingRow("settings","Оформление · "+THEME_NAMES[themeIndex],this::appearance);
  settingRow("lock","Защита заметок",this::privacySettings);
  settingRow("mic","Распознавание речи",this::speechSettings);
  settingRow("mic","Доступ к микрофону",this::microphoneSettings);
  settingRow("info","О приложении",()->info("Заметки 1.1.0","Без регистрации и собственных серверов. Данные хранятся на устройстве. Блокировка экрана не является отдельным шифрованием файлов."));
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
 private void enrollBiometrics(){
  // On an already enrolled Vivo, the enrollment activity may finish immediately.
  try{startActivity(new Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS));}
  catch(ActivityNotFoundException|SecurityException ex){try{startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));}catch(RuntimeException e){toast("Откройте настройки безопасности телефона");}}
 }
 private void privacySettings(){
  settingsOpen=true;settingsPage=1;setupRoot();LinearLayout h=row();addIcon(h,"back","Назад",TEXT,this::settings);TextView t=text("Защита заметок",22,TEXT,true);h.addView(t,new LinearLayout.LayoutParams(0,dp(48),1));root.addView(h);gap(root,12);
  int status=getSystemService(BiometricManager.class).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK);
  TextView state=text(status==BiometricManager.BIOMETRIC_SUCCESS?"Биометрия доступна":"Биометрия не настроена или недоступна",15,status==BiometricManager.BIOMETRIC_SUCCESS?ACCENT:MUTED,false);pad(state,8,8);root.addView(state);
  settingRow("lock","Проверить биометрию",this::testBiometrics);
  settingRow("settings","Face ID для всего приложения",this::openVivoProtection);
  TextView hint=text("В настройках Vivo откройте «Шифрование приложений», включите блокировку «Заметок» и разрешите разблокировку лицом. Система выполняет проверку при открытии приложения. Отдельная защита заметок продолжает работать независимо.",14,MUTED,false);pad(hint,8,12);root.addView(hint);
 }
 private void openVivoProtection(){new AlertDialog.Builder(this).setTitle("Face ID для Заметок").setMessage("Безопасность и конфиденциальность → Шифрование приложений → Заметки. В настройках распознавания лица разрешите шифрование приложений. Эта защита включается владельцем телефона.").setNegativeButton("Отмена",null).setPositiveButton("Открыть настройки",(d,w)->enrollBiometrics()).show();}
 private void testBiometrics(){
  if(authenticating)return;
  if(getSystemService(BiometricManager.class).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)!=BiometricManager.BIOMETRIC_SUCCESS){enrollBiometrics();return;}
  authenticating=true;authSignal=new CancellationSignal();
  try{new BiometricPrompt.Builder(this).setTitle("Проверка биометрии").setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK).setConfirmationRequired(false).setNegativeButton("Отмена",getMainExecutor(),(d,w)->{authenticating=false;}).build().authenticate(authSignal,getMainExecutor(),new BiometricPrompt.AuthenticationCallback(){
   public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result){authenticating=false;toast("Биометрия подтверждена");}
   public void onAuthenticationError(int code,CharSequence err){authenticating=false;if(code!=BiometricPrompt.BIOMETRIC_ERROR_CANCELED&&code!=BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED)toast(err.toString());}
  });}catch(RuntimeException e){authenticating=false;toast("Биометрия недоступна");}
 }
 private void appPermissions(){try{startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}catch(ActivityNotFoundException e){toast("Откройте разрешения приложения в Android");}}
 private void speechSettings(){int selected=prefs.getBoolean("offline_asr",true)?0:1;new AlertDialog.Builder(this).setTitle("Распознавание речи").setSingleChoiceItems(new String[]{"T-one · локальная нейросеть","Системное распознавание"},selected,(d,w)->{prefs.edit().putBoolean("offline_asr",w==0).apply();d.dismiss();}).setNegativeButton("Закрыть",null).show();}
 private void microphoneSettings(){
  if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED){new AlertDialog.Builder(this).setTitle("Микрофон").setMessage("Доступ разрешён.").setNegativeButton("Закрыть",null).setPositiveButton("Настройки Android",(d,w)->appPermissions()).show();}
  else if(prefs.getBoolean("mic_requested",false)&&!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)){new AlertDialog.Builder(this).setTitle("Доступ к микрофону").setMessage("Разрешите микрофон в настройках приложения Android для записи и диктовки.").setNegativeButton("Отмена",null).setPositiveButton("Открыть настройки",(d,w)->appPermissions()).show();}
  else{prefs.edit().putBoolean("mic_requested",true).apply();requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},MIC_SETTINGS);}
 }
 private void showHome(){flush();stopDictation(false);editing=-1;authorizedNote=-1;settingsOpen=false;selectedIds.clear();settingsPage=0;title=null;body=null;setupRoot();secureWindow(false);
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
    int count=n.secure?0:store.files(n.id).size();if(count>0)content.addView(text("Вложения: "+count,12,MUTED,false));}
   card.addView(content,new LinearLayout.LayoutParams(0,-2,1));if(!selectedIds.isEmpty()&&!n.secure)addIcon(card,selected?"check":"circle","Выбрать",selected?ACCENT:MUTED,()->toggleSelection(n));else addIcon(card,"more","Действия",MUTED,()->noteMenu(n));
   click(card,()->{if(!selectedIds.isEmpty())toggleSelection(n);else if(!n.secure&&n.kind==0&&validLink(n.body))openLink(n.body);else showEditor(n.id);});card.setOnLongClickListener(v->{tick(v);toggleSelection(n);return true;});list.addView(card);gap(list,7);}
 }
 private boolean validLink(String s){try{Uri u=Uri.parse(s.trim());return ("https".equalsIgnoreCase(u.getScheme())||"http".equalsIgnoreCase(u.getScheme()))&&u.getHost()!=null;}catch(Exception e){return false;}}
 private void openLink(String s){if(!validLink(s)){toast("Введите полную ссылку http:// или https://");return;}try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(s.trim())));}catch(ActivityNotFoundException e){toast("Браузер не найден");}}
 private void noteMenu(Store.Note n){if(dictating||importing){toast("Сначала завершите текущее действие");return;}if(!allowed(n)){showEditor(n.id);return;}new AlertDialog.Builder(this).setTitle(name(n)).setItems(new String[]{"Редактировать",n.pinned?"Открепить":"Закрепить","Поделиться текстом",n.secure?"Снять защиту":"Защитить","Удалить"},(d,w)->{if(w==0)showEditor(n.id);if(w==1){store.pin(n);renderList();}if(w==2)shareText(store.get(n.id));if(w==3)toggleProtection(n);if(w==4)alert("Удалить?","Заметка и её вложения будут удалены.",()->{store.delete(n.id);if(editing==n.id){editing=-1;showHome();}else renderList();});}).show();}
 private static final int MONO=7001, PLAIN=7002;
 private final class MonoSpan extends android.text.style.MetricAffectingSpan{
  @Override public void updateDrawState(TextPaint p){p.setTypeface(Typeface.MONOSPACE);p.bgColor=SELECTED;p.setColor(ACCENT);}
  @Override public void updateMeasureState(TextPaint p){p.setTypeface(Typeface.MONOSPACE);}
 }
 private void applyMonoRanges(Editable value,String ranges){if(ranges==null||ranges.isEmpty())return;for(String r:ranges.split(";")){try{String[] pair=r.split(":");int a=Integer.parseInt(pair[0]),b=Integer.parseInt(pair[1]);if(a>=0&&b>a&&b<=value.length())value.setSpan(new MonoSpan(),a,b,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);}catch(RuntimeException ignored){}}}
 private String monoRanges(Editable value){ArrayList<int[]> ranges=new ArrayList<>();for(MonoSpan span:value.getSpans(0,value.length(),MonoSpan.class)){int a=value.getSpanStart(span),b=value.getSpanEnd(span);if(a>=0&&b>a)ranges.add(new int[]{a,b});}ranges.sort((a,b)->Integer.compare(a[0],b[0]));StringBuilder out=new StringBuilder();for(int[] r:ranges){if(out.length()>0)out.append(';');out.append(r[0]).append(':').append(r[1]);}return out.toString();}
 private void formatMono(EditText editor,boolean mono){Editable e=editor.getText();int a=Math.min(editor.getSelectionStart(),editor.getSelectionEnd()),b=Math.max(editor.getSelectionStart(),editor.getSelectionEnd());if(a<0||b<=a)return;
  for(MonoSpan span:e.getSpans(a,b,MonoSpan.class)){int x=e.getSpanStart(span),y=e.getSpanEnd(span);if(x>=b||y<=a)continue;e.removeSpan(span);if(!mono){if(x<a)e.setSpan(new MonoSpan(),x,a,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);if(y>b)e.setSpan(new MonoSpan(),b,y,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);}else{a=Math.min(a,x);b=Math.max(b,y);}}
  if(mono)e.setSpan(new MonoSpan(),a,b,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);flush();editor.invalidate();
 }
 private void installMono(EditText editor){
  editor.setCustomSelectionActionModeCallback(new android.view.ActionMode.Callback(){
   public boolean onCreateActionMode(android.view.ActionMode mode,Menu menu){menu.add(0,MONO,20,"Моно").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);menu.add(0,PLAIN,21,"Обычный");return true;}
   public boolean onPrepareActionMode(android.view.ActionMode mode,Menu menu){return false;}
   public boolean onActionItemClicked(android.view.ActionMode mode,MenuItem item){if(item.getItemId()==MONO||item.getItemId()==PLAIN){formatMono(editor,item.getItemId()==MONO);mode.finish();return true;}return false;}
   public void onDestroyActionMode(android.view.ActionMode mode){}
  });
  editor.setOnTouchListener(new View.OnTouchListener(){float x,y;long t;boolean moved;
   public boolean onTouch(View v,MotionEvent event){int action=event.getActionMasked();if(action==MotionEvent.ACTION_DOWN){x=event.getX();y=event.getY();t=event.getEventTime();moved=false;}else if(action==MotionEvent.ACTION_MOVE){if(Math.abs(event.getX()-x)>dp(8)||Math.abs(event.getY()-y)>dp(8))moved=true;}else if(action==MotionEvent.ACTION_UP&&!moved&&event.getEventTime()-t<250&&editor.getSelectionStart()==editor.getSelectionEnd()){
    android.text.Layout layout=editor.getLayout();if(layout==null)return false;float lx=event.getX()-editor.getTotalPaddingLeft()+editor.getScrollX(),ly=event.getY()-editor.getTotalPaddingTop()+editor.getScrollY();if(ly<0||ly>=layout.getHeight())return false;int line=layout.getLineForVertical((int)ly);if(lx<layout.getLineLeft(line)||lx>layout.getLineRight(line))return false;int offset=layout.getOffsetForHorizontal(line,lx);Editable e=editor.getText();
    for(MonoSpan span:e.getSpans(Math.max(0,offset-1),Math.min(e.length(),offset+1),MonoSpan.class)){int a=e.getSpanStart(span),b=e.getSpanEnd(span);if(offset>=a&&offset<b){copyText(e.subSequence(a,b).toString());tick(editor);return true;}}
   }return false;}
  });
 }
 private void showEditor(long id){flush();Store.Note n=store.get(id);if(n==null){showHome();return;}if(!allowed(n)){showHome();authenticateNote("Открыть защищённую заметку",()->{authorizedNote=id;showEditor(id);});return;}if(!n.secure)authorizedNote=-1;editing=id;settingsOpen=false;settingsPage=0;tab=n.kind;secureWindow(n.secure);setupRoot();LinearLayout h=row();addIcon(h,"back","Назад",TEXT,this::back);TextView label=text((n.secure?"🔒 ":"")+(n.kind==0?"Ссылка":"Заметка"),20,TEXT,true);pad(label,8,0);h.addView(label,new LinearLayout.LayoutParams(0,-2,1));root.addView(h);gap(root,10);
  ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);LinearLayout content=vert();scroll.addView(content);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
  title=input("Название",false);title.setTextSize(22);title.setTypeface(Typeface.create("sans-serif-medium",0));title.setText(n.title);if(n.kind==1&&!n.title.isEmpty())content.addView(title);body=input(n.kind==0?"https://…":"Текст заметки",n.kind==1);if(n.kind==0){body.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);body.setBackground(bg(CARD,12));body.setHint("Вставить ссылку");}body.setText(n.body);if(n.kind==1){applyMonoRanges(body.getText(),n.mono);installMono(body);}body.setSelectAllOnFocus(false);body.setLongClickable(true);body.setMinHeight(dp(n.kind==0?48:132));content.addView(body);gap(content,10);files=vert();content.addView(files);renderFiles();
  TextWatcher watcher=new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int b,int c){if(savePending!=null)handler.removeCallbacks(savePending);savePending=()->flush();handler.postDelayed(savePending,300);}public void afterTextChanged(Editable e){}};title.addTextChangedListener(watcher);body.addTextChangedListener(watcher);
  gap(root,6);divider(root);gap(root,5);editorToolbar=row();addIcon(editorToolbar,"clip","Добавить файл",ACCENT,this::pick);View spacer=new View(this);editorToolbar.addView(spacer,new LinearLayout.LayoutParams(0,1,1));
  if(n.kind==0)addIcon(editorToolbar,"link","Открыть ссылку",ACCENT,()->openLink(body.getText().toString()));
  addIcon(editorToolbar,"more","Действия",MUTED,()->{flush();Store.Note now=store.get(editing);if(now!=null)noteMenu(now);});addIcon(editorToolbar,"check","Готово",ACCENT,this::back);
  if(n.kind==1){View mic=iconButton("mic","Голосовой ввод",BG,this::liveVoice);mic.setBackground(bg(ACCENT,26));editorToolbar.addView(mic,new LinearLayout.LayoutParams(dp(52),dp(52)));}
  root.addView(editorToolbar);root.setFocusableInTouchMode(true);root.requestFocus();
 }
 private void voiceIdle(){if(liveButton!=null){if(liveButton.getParent() instanceof android.view.ViewGroup)((android.view.ViewGroup)liveButton.getParent()).removeView(liveButton);liveButton=null;micButton=null;recordButton=null;}}
 private void flush(){if(savePending!=null){handler.removeCallbacks(savePending);savePending=null;}if(editing>0&&title!=null&&body!=null){String t=title.getText().toString(),b=body.getText().toString();Store.Note n=store.get(editing);String ranges=monoRanges(body.getText());if(n!=null&&(!t.equals(n.title)||!b.equals(n.body)||!ranges.equals(n.mono)))store.save(editing,t,b,ranges);}}
 private void back(){if(dictating){if(!dictationStopping)alert("Отменить диктовку?","Текущий текст не будет добавлен.",()->stopDictation(false));return;}if(importing){toast("Подождите, сохраняем вложения");return;}stopDictation(false);flush();if(editing>0)store.pruneEmpty(editing);((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);showHome();}
 @Override public void onBackPressed(){if(!selectedIds.isEmpty()){selectedIds.clear();renderList();}else if(settingsPage==2)settings();else if(settingsOpen)showHome();else if(editing>0&&unlocked)back();else super.onBackPressed();}
 private void shareText(Store.Note n){if(!allowed(n))return;String out=n.kind==0||n.title.isEmpty()?n.body:n.title+"\n"+n.body;startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,out),"Поделиться"));}
 private Uri uri(Store.Attachment a){return Uri.parse("content://pro.veor.notes.attachments/"+a.id);}
 private String size(long n){return android.text.format.Formatter.formatShortFileSize(this,n);}
 private void renderFiles(){if(files==null||editing<0)return;files.removeAllViews();for(Store.Attachment a:store.files(editing)){LinearLayout r=row();r.setBackground(bg(CARD,12));pad(r,12,8);LinearLayout labels=vert();String displayName=a.name.startsWith("Голосовая запись ")?"Голосовая запись":a.name;TextView t=text(displayName,15,TEXT,true);t.setMaxLines(2);labels.addView(t);labels.addView(text(a.mime.equals("audio/wav")&&a.name.startsWith("Голосовая запись ")?String.format(java.util.Locale.ROOT,"%d:%02d",Math.max(0,a.size-44)/32000/60,Math.max(0,a.size-44)/32000%60)+" · "+size(a.size):size(a.size),12,MUTED,false));r.addView(labels,new LinearLayout.LayoutParams(0,-2,1));addIcon(r,"more","Действия с файлом",MUTED,()->attachmentMenu(a));r.setOnClickListener(v->openFile(a));files.addView(r);gap(files,7);}}
 private void attachmentMenu(Store.Attachment a){new AlertDialog.Builder(this).setTitle(a.name).setItems(new String[]{"Открыть","Поделиться файлом","Удалить"},(d,w)->{if(w==0)openFile(a);if(w==1){Uri u=uri(a);Intent i=new Intent(Intent.ACTION_SEND).setType(a.mime).putExtra(Intent.EXTRA_STREAM,u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);i.setClipData(ClipData.newRawUri(a.name,u));startActivity(Intent.createChooser(i,"Поделиться файлом"));}if(w==2)alert("Удалить вложение?",a.name,()->{store.remove(a);renderFiles();});}).show();}
 private void openFile(Store.Attachment a){if(a.mime.startsWith("audio/")){playAudio(a);return;}Uri u=uri(a);Intent i=new Intent(Intent.ACTION_VIEW).setDataAndType(u,a.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);i.setClipData(ClipData.newRawUri(a.name,u));try{startActivity(i);}catch(ActivityNotFoundException e){attachmentMenu(a);}}
 private void stopPlayer(){if(player!=null){try{player.release();}catch(Exception ignored){}player=null;}}
 private void playAudio(Store.Attachment a){stopPlayer();try{player=new MediaPlayer();player.setDataSource(store.file(a.id).getAbsolutePath());player.prepare();
  LinearLayout layout=vert();pad(layout,16,8);TextView time=text("0:00",16,TEXT,true);layout.addView(time);SeekBar bar=new SeekBar(this);bar.setMax(player.getDuration());layout.addView(bar);TextView play=button("Пауза",ACCENT,()->{if(player==null)return;if(player.isPlaying()){player.pause();}else{player.start();}});layout.addView(play);
  bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onStartTrackingTouch(SeekBar s){}public void onStopTrackingTouch(SeekBar s){}public void onProgressChanged(SeekBar s,int n,boolean from){if(from&&player!=null)player.seekTo(n);}});
  AlertDialog dialog=new AlertDialog.Builder(this).setTitle(a.name).setView(layout).setPositiveButton("Закрыть",null).create();dialog.setOnDismissListener(d->stopPlayer());dialog.show();
  player.setOnCompletionListener(m->{if(player!=null)player.seekTo(0);});player.start();
  Runnable ticker=new Runnable(){public void run(){if(player==null||!dialog.isShowing())return;try{int pos=player.getCurrentPosition()/1000;int total=player.getDuration()/1000;time.setText(String.format(java.util.Locale.ROOT,"%d:%02d / %d:%02d",pos/60,pos%60,total/60,total%60));bar.setProgress(player.getCurrentPosition());play.setText(player.isPlaying()?"Пауза":"Воспроизвести");handler.postDelayed(this,250);}catch(Exception ignored){}}};handler.post(ticker);
 }catch(Exception e){stopPlayer();toast("Не удалось воспроизвести аудио");}}
 private void pick(){if(importing||dictating){toast("Сначала завершите текущее действие");return;}flush();pickNote=editing;external=true;Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);try{startActivityForResult(i,PICK);}catch(Exception e){external=false;toast("Выбор файлов недоступен");}}
 @Override protected void onActivityResult(int req,int result,Intent data){super.onActivityResult(req,result,data);if(req==PICK){external=false;if(result==RESULT_OK&&data!=null){ArrayList<Uri> uris=uris(data);long id=pickNote;Store.Note n=store.get(id);if(n!=null){if(n.secure&&authorizedNote!=id){authenticateNote("Добавить в защищённую заметку",()->{authorizedNote=id;showEditor(id);importFiles(id,uris);});}else{if(editing!=id)showEditor(id);importFiles(id,uris);}}}}}
 private ArrayList<Uri> uris(Intent i){LinkedHashSet<Uri> u=new LinkedHashSet<>();if(i.getData()!=null)u.add(i.getData());if(i.getClipData()!=null)for(int j=0;j<i.getClipData().getItemCount();j++){Uri f=i.getClipData().getItemAt(j).getUri();if(f!=null)u.add(f);}try{if(Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())){ArrayList<Uri> many=i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);if(many!=null)u.addAll(many);}else{Uri single=i.getParcelableExtra(Intent.EXTRA_STREAM);if(single!=null)u.add(single);}}catch(Exception ignored){}ArrayList<Uri> out=new ArrayList<>();for(Uri f:u)if("content".equals(f.getScheme())&&!"pro.veor.notes.attachments".equals(f.getAuthority()))out.add(f);return out;}
 private void consume(){if(!unlocked||!isShare(pending))return;Intent i=pending;pending=null;setIntent(new Intent(this,MainActivity.class));ArrayList<Uri> uf=uris(i);CharSequence cs=null;String subject=null;try{cs=i.getCharSequenceExtra(Intent.EXTRA_TEXT);subject=i.getStringExtra(Intent.EXTRA_SUBJECT);}catch(RuntimeException ignored){}String s=cs==null?"":cs.toString();if(uf.isEmpty()&&s.isEmpty())return;int kind=uf.isEmpty()&&validLink(s)?0:1;long id=store.create(kind,subject==null?"":subject,s);showEditor(id);if(!uf.isEmpty())importFiles(id,uf);}
 private void importFiles(long id,List<Uri> us){if(us.isEmpty()||id<0)return;if(importing){toast("Импорт уже выполняется");return;}importing=true;toast("Сохраняем файлы…");io.execute(()->{int ok=0;for(Uri u:us){try{store.add(id,u);ok++;}catch(Exception ignored){}}int count=ok;runOnUiThread(()->{importing=false;if(unlocked&&editing==id)renderFiles();toast("Сохранено: "+count+" из "+us.size());});});}
 private boolean micPermission(int code){if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)return true;if(prefs.getBoolean("mic_requested",false)&&!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)){microphoneSettings();return false;}prefs.edit().putBoolean("mic_requested",true).apply();requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},code);return false;}
 @Override public void onRequestPermissionsResult(int req,String[] p,int[] g){super.onRequestPermissionsResult(req,p,g);if(req==MIC_SETTINGS){toast(g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED?"Доступ к микрофону разрешён":"Доступ к микрофону не предоставлен");return;}if(unlocked&&editing>0&&g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED){if(req==MIC_LIVE)liveVoice();}else toast("Нужен доступ к микрофону");}
 private LinearLayout voicePanel;private TextView voicePreview,voiceTimer,voiceStatus;private ScrollView voiceScroll;private ImageButton pauseControl,sendControl;
 private long voiceStarted,pauseStarted,pausedDuration,voiceFinishGeneration;private boolean voicePaused,voiceUseLocal;private int voiceIntent;private long voiceNote;
 private String voiceFinal="",voicePartial="";private LocalSpeech localSpeech;
 private final int VOICE_CONTINUE=0,VOICE_PAUSE=1,VOICE_COMMIT=2;
 private void buildVoicePanel(){
  editorToolbar.setVisibility(View.GONE);voicePanel=vert();
  LinearLayout top=row();voiceStatus=text("Русский",13,ACCENT,true);voiceStatus.setGravity(Gravity.CENTER_VERTICAL);pad(voiceStatus,12,6);voiceStatus.setBackground(bg(CARD,18));top.addView(voiceStatus,new LinearLayout.LayoutParams(0,dp(36),1));voicePanel.addView(top);gap(voicePanel,7);
  LinearLayout previewRow=row();voiceScroll=new ScrollView(this);voiceScroll.setBackground(border(CARD,18,LINE));voicePreview=text("Говорите…",17,TEXT,false);voicePreview.setLineSpacing(dp(3),1f);pad(voicePreview,13,12);voiceScroll.addView(voicePreview);
  previewRow.addView(voiceScroll,new LinearLayout.LayoutParams(0,dp(getResources().getConfiguration().screenHeightDp<550?96:150),1));
  pauseControl=(ImageButton)iconButton("pause","Пауза",ACCENT,this::toggleVoicePause);pauseControl.setBackground(bg(CARD,24));LinearLayout.LayoutParams pp=new LinearLayout.LayoutParams(dp(48),dp(48));pp.setMargins(dp(8),0,0,0);previewRow.addView(pauseControl,pp);voicePanel.addView(previewRow);gap(voicePanel,8);
  LinearLayout actions=row();actions.setBackground(bg(CARD,26));pad(actions,12,0);voiceTimer=text("●  0:00",14,TEXT,true);voiceTimer.setGravity(Gravity.CENTER_VERTICAL);actions.addView(voiceTimer,new LinearLayout.LayoutParams(0,dp(54),1));
  TextView cancel=button("Отмена",MUTED,()->stopDictation(false));cancel.setBackground(bg(Color.TRANSPARENT,20));actions.addView(cancel,new LinearLayout.LayoutParams(-2,dp(48)));LinearLayout bottom=row();bottom.addView(actions,new LinearLayout.LayoutParams(0,dp(54),1));View gap=new View(this);bottom.addView(gap,new LinearLayout.LayoutParams(dp(8),1));sendControl=(ImageButton)iconButton("send","Добавить текст",BG,()->finishVoice(VOICE_COMMIT));sendControl.setBackground(bg(ACCENT,28));bottom.addView(sendControl,new LinearLayout.LayoutParams(dp(56),dp(56)));voicePanel.addView(bottom);root.addView(voicePanel);
 }
 private void liveVoice(){
  if(dictating||body==null||!micPermission(MIC_LIVE))return;
  boolean system=SpeechRecognizer.isRecognitionAvailable(this),local=Build.VERSION.SDK_INT>=31&&SpeechRecognizer.isOnDeviceRecognitionAvailable(this);
  if(!system&&!local&&!prefs.getBoolean("offline_asr",true)){toast("На телефоне нет службы распознавания речи");return;}
  stopPlayer();flush();dictating=true;dictationStopping=false;voicePaused=false;voiceUseLocal=!system;voiceIntent=VOICE_CONTINUE;voiceNote=editing;voiceFinal="";voicePartial="";voiceStarted=SystemClock.elapsedRealtime();pausedDuration=0;pauseStarted=0;long token=++dictationId;
  buildVoicePanel();body.setEnabled(false);tickVoice(token);if(prefs.getBoolean("offline_asr",true))startLocalSession(token);else startSpeechSession(token,0);
 }
 private void startLocalSession(long token){
  if(!dictating||token!=dictationId||localSpeech!=null)return;voiceStatus.setText("Русский · запуск нейросети");
  final LocalSpeech[] holder=new LocalSpeech[1];
  LocalSpeech ls=new LocalSpeech(this,new LocalSpeech.Listener(){
   private boolean current(){return dictating&&token==dictationId&&localSpeech==holder[0];}
   public void ready(){runOnUiThread(()->{if(current())voiceStatus.setText("Русский · локально");});}
   public void partial(String text){runOnUiThread(()->{if(current()){voicePartial=text;renderVoice();}});}
   public void sentence(String text){runOnUiThread(()->{if(current())commitPhrase(text);});}
   public void finished(String text){runOnUiThread(()->{if(current()){localSpeech=null;commitPhrase(text.isEmpty()?voicePartial:text);afterSpeechSession(token,0);}});}
   public void failure(String message){runOnUiThread(()->{if(current()){localSpeech=null;commitPhrase(voicePartial);if(voiceIntent!=VOICE_CONTINUE){afterSpeechSession(token,0);return;}voicePaused=true;pauseStarted=SystemClock.elapsedRealtime();setPausedUi(message);}});}
  });holder[0]=ls;localSpeech=ls;ls.start();
 }
 private Intent speechIntent(){Intent i=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_LANGUAGE,"ru-RU").putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true).putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,1);
  if(Build.VERSION.SDK_INT>=33)i.putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING,RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY);return i;}
 private void startSpeechSession(long token,int retries){
  if(!dictating||dictationId!=token||voicePaused||dictationStopping||voiceIntent!=VOICE_CONTINUE||recognizer!=null)return;
  try{final SpeechRecognizer sr=voiceUseLocal&&Build.VERSION.SDK_INT>=31?SpeechRecognizer.createOnDeviceSpeechRecognizer(this):SpeechRecognizer.createSpeechRecognizer(this);recognizer=sr;
   sr.setRecognitionListener(new RecognitionListener(){
    private boolean current(){return dictating&&dictationId==token&&recognizer==sr;}
    public void onReadyForSpeech(Bundle b){if(current())voiceStatus.setText("Русский · слушаю");}public void onBeginningOfSpeech(){}public void onRmsChanged(float r){}public void onBufferReceived(byte[] b){}public void onEndOfSpeech(){if(current()&&!dictationStopping)voiceStatus.setText("Русский · обработка");}public void onEvent(int t,Bundle b){}
    public void onPartialResults(Bundle b){if(current()){voicePartial=speechText(b);renderVoice();}}
    public void onResults(Bundle b){if(!current())return;String result=speechText(b);commitPhrase(result.isEmpty()?voicePartial:result);endSpeechSession(sr);afterSpeechSession(token,0);}
    public void onError(int err){if(!current())return;endSpeechSession(sr);if(!voicePartial.isEmpty())commitPhrase(voicePartial);if(voiceIntent!=VOICE_CONTINUE){afterSpeechSession(token,0);return;}
     if((err==SpeechRecognizer.ERROR_NETWORK||err==SpeechRecognizer.ERROR_NETWORK_TIMEOUT||err==SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED||err==SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)&&!voiceUseLocal&&Build.VERSION.SDK_INT>=31&&SpeechRecognizer.isOnDeviceRecognitionAvailable(MainActivity.this)){voiceUseLocal=true;afterSpeechSession(token,0);return;}
     if((err==SpeechRecognizer.ERROR_NO_MATCH||err==SpeechRecognizer.ERROR_SPEECH_TIMEOUT||err==SpeechRecognizer.ERROR_RECOGNIZER_BUSY)&&retries<4){afterSpeechSession(token,retries+1);}else{voicePaused=true;pauseStarted=SystemClock.elapsedRealtime();setPausedUi("Служба речи остановлена");}
    }
   });sr.startListening(speechIntent());
  }catch(RuntimeException ex){if(recognizer!=null)endSpeechSession(recognizer);voicePaused=true;pauseStarted=SystemClock.elapsedRealtime();setPausedUi("Служба речи недоступна");}
 }
 private void endSpeechSession(SpeechRecognizer sr){if(recognizer==sr)recognizer=null;try{sr.destroy();}catch(RuntimeException ignored){}}
 private void afterSpeechSession(long token,int retries){if(!dictating||token!=dictationId)return;if(voiceIntent==VOICE_COMMIT){commitDraft();return;}if(voiceIntent==VOICE_PAUSE){voiceIntent=VOICE_CONTINUE;dictationStopping=false;setPausedUi("Пауза");return;}handler.postDelayed(()->startSpeechSession(token,retries),retries>0?250:100);}
 private void finishVoice(int intent){
  if(!dictating||dictationStopping)return;voiceIntent=intent;dictationStopping=true;final long token=dictationId,finish=++voiceFinishGeneration;
  if(intent==VOICE_PAUSE){voicePaused=true;pauseStarted=SystemClock.elapsedRealtime();}voiceStatus.setText("Завершение фразы…");
  if(localSpeech!=null){localSpeech.stop(false);return;}SpeechRecognizer sr=recognizer;if(sr==null){commitPhrase(voicePartial);afterSpeechSession(token,0);return;}
  try{sr.stopListening();}catch(RuntimeException ex){endSpeechSession(sr);commitPhrase(voicePartial);afterSpeechSession(token,0);return;}
  handler.postDelayed(()->{if(dictating&&dictationId==token&&dictationStopping&&voiceFinishGeneration==finish){if(recognizer!=null){try{recognizer.cancel();}catch(RuntimeException ignored){}endSpeechSession(recognizer);}commitPhrase(voicePartial);afterSpeechSession(token,0);}},1800);
 }
 private void toggleVoicePause(){if(!dictating||dictationStopping)return;if(!voicePaused){finishVoice(VOICE_PAUSE);return;}pausedDuration+=SystemClock.elapsedRealtime()-pauseStarted;voicePaused=false;voiceIntent=VOICE_CONTINUE;pauseControl.setImageDrawable(icon("pause",ACCENT));pauseControl.setContentDescription("Пауза");voiceStatus.setText("Русский · слушаю");if(prefs.getBoolean("offline_asr",true))startLocalSession(dictationId);else startSpeechSession(dictationId,0);}
 private void setPausedUi(String message){if(voiceStatus!=null)voiceStatus.setText(message);if(pauseControl!=null){pauseControl.setImageDrawable(icon("play",ACCENT));pauseControl.setContentDescription("Продолжить");}}
 private void tickVoice(long token){if(!dictating||token!=dictationId)return;long sec=Math.max(0,((voicePaused?pauseStarted:SystemClock.elapsedRealtime())-voiceStarted-pausedDuration)/1000);if(voiceTimer!=null)voiceTimer.setText(String.format(java.util.Locale.ROOT,"%s %d:%02d",voicePaused?"Ⅱ":"●",sec/60,sec%60));handler.postDelayed(()->tickVoice(token),250);}
 private String speechText(Bundle b){ArrayList<String> a=b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);return a==null||a.isEmpty()?"":a.get(0).replaceAll("[ \t]+"," ").trim();}
 private String joined(String a,String b){return b.isEmpty()?a:a.isEmpty()||Character.isWhitespace(a.charAt(a.length()-1))?a+b:a+" "+b;}
 private void commitPhrase(String text){if(!text.isEmpty())voiceFinal=joined(voiceFinal,text);voicePartial="";renderVoice();}
 private void renderVoice(){if(voicePreview!=null){String draft=joined(voiceFinal,voicePartial);voicePreview.setText(draft.isEmpty()?"Говорите…":draft);if(voiceScroll!=null)voiceScroll.post(()->{if(voiceScroll!=null)voiceScroll.fullScroll(View.FOCUS_DOWN);});}}
 private void commitDraft(){String draft=joined(voiceFinal,voicePartial).trim();if(!draft.isEmpty()){int first=draft.codePointAt(0);draft=new String(Character.toChars(Character.toUpperCase(first)))+draft.substring(Character.charCount(first));}if(draft.isEmpty()){dictationStopping=false;voiceIntent=VOICE_CONTINUE;voicePaused=true;pauseStarted=SystemClock.elapsedRealtime();setPausedUi("Текст не распознан");return;}if(editing==voiceNote&&body!=null){Editable e=body.getText();String updated=joined(e.toString(),draft);e.append(updated.substring(e.length()));body.setSelection(body.length());flush();}stopDictation(false);}
 private void stopDictation(boolean unused){if(!dictating&&recognizer==null)return;dictating=false;dictationStopping=false;voiceIntent=VOICE_CONTINUE;dictationId++;if(localSpeech!=null){localSpeech.stop(true);localSpeech=null;}if(recognizer!=null){SpeechRecognizer sr=recognizer;recognizer=null;try{sr.cancel();sr.destroy();}catch(Exception ignored){}}if(voicePanel!=null&&voicePanel.getParent() instanceof android.view.ViewGroup)((android.view.ViewGroup)voicePanel.getParent()).removeView(voicePanel);voicePanel=null;voicePreview=null;voiceStatus=null;voiceTimer=null;voiceScroll=null;pauseControl=null;sendControl=null;if(editorToolbar!=null)editorToolbar.setVisibility(View.VISIBLE);if(body!=null)body.setEnabled(true);voiceFinal="";voicePartial="";}
 @Override protected void onResume(){super.onResume();}
 @Override protected void onPause(){flush();super.onPause();}
 @Override protected void onStop(){stopPlayer();stopDictation(false);flush();if(authorizedNote!=-1&&!authenticating){authorizedNote=-1;showHome();}super.onStop();}
 @Override protected void onDestroy(){stopDictation(false);flush();if(authSignal!=null)authSignal.cancel();super.onDestroy();}
}
