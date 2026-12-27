package pro.veor.notes;
import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
/** Actual app classes, synthetic local files only, no pairing, no deletion. */
public final class CategoryHomeQA extends Instrumentation {
 static final String PKG="pro.veor.notes.categoryhomeqa",TAG="space.home.fold",PREF="space_type_grid_collapsed";
 static final String ROOT_RECENT="CategoryQA-Recent.bin",PREFIX="CategoryQA-";
 Context ctx;MainActivity main;SpaceActivity space;File proof;String phase;boolean tv;
 SharedPreferences checkpoint;SpaceHub hub;
 static void need(boolean yes,String message){if(!yes)throw new AssertionError(message);}
 static Object field(Object o,String n)throws Exception{Field f=o.getClass().getDeclaredField(n);f.setAccessible(true);return f.get(o);}
 <T>T ui(Callable<T> action)throws Exception{FutureTask<T> t=new FutureTask<>(action);runOnMainSync(t);try{return t.get(4,TimeUnit.SECONDS);}catch(ExecutionException e){Throwable c=e.getCause();throw new AssertionError("UI callback: "+c.getClass().getSimpleName()+" "+c.getMessage()+" @ "+c.getStackTrace()[0]);}}
 void log(String s){android.util.Log.i("CategoryHomeQA",s);try(FileWriter w=new FileWriter(new File(proof,"result.txt"),true)){w.write(s+"\n");}catch(IOException e){throw new AssertionError(e);}}
 void shot(String n)throws Exception{Bitmap b=getUiAutomation().takeScreenshot();need(b!=null,"No screenshot");try(OutputStream out=new FileOutputStream(new File(proof,n+".png"))){need(b.compress(Bitmap.CompressFormat.PNG,95,out),"screenshot write");}finally{b.recycle();}}
 void key(int k){sendKeyDownUpSync(k);SystemClock.sleep(120);}
 void await(Callable<Boolean> done,String message,int ms)throws Exception{long end=SystemClock.elapsedRealtime()+ms;while(!done.call()){need(SystemClock.elapsedRealtime()<end,message);SystemClock.sleep(90);}}
 static Rect rect(View v){int[] a=new int[2];v.getLocationOnScreen(a);return new Rect(a[0],a[1],a[0]+v.getWidth(),a[1]+v.getHeight());}
 String describe(View f){if(f==null)return "none";return f.getClass().getSimpleName()+" id="+f.getId()+" desc="+f.getContentDescription()+" rect="+rect(f);}
 static View actualControl(View v,String label){
  CharSequence d=v.getContentDescription();boolean text=v instanceof TextView&&label.contentEquals(((TextView)v).getText());
  if(text||label.contentEquals(d==null?"":d)){View q=v;while(q!=null){if(q.isClickable())return q;if(!(q.getParent() instanceof View))break;q=(View)q.getParent();}}
  if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){View r=actualControl(g.getChildAt(i),label);if(r!=null)return r;}}return null;
 }
 void tap(View v)throws Exception{
  Rect r=ui(()->{Rect q=new Rect();return v.isShown()&&v.getGlobalVisibleRect(q)?q:null;});
  need(r!=null&&r.width()>0&&r.height()>0,"Touch target not actually visible");
  long t=SystemClock.uptimeMillis();MotionEvent down=MotionEvent.obtain(t,t,MotionEvent.ACTION_DOWN,r.centerX(),r.centerY(),0);
  down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
  try{sendPointerSync(down);}finally{down.recycle();}
  MotionEvent up=MotionEvent.obtain(t,SystemClock.uptimeMillis(),MotionEvent.ACTION_UP,r.centerX(),r.centerY(),0);
  up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
  try{sendPointerSync(up);}finally{up.recycle();}SystemClock.sleep(140);
 }
 void swipeUp()throws Exception{
  Rect r=ui(()->rect(grid()));float x=r.centerX(),y=r.bottom-r.height()*.22f,end=r.top+r.height()*.22f;long t=SystemClock.uptimeMillis();
  for(int i=0;i<=10;i++){int action=i==0?MotionEvent.ACTION_DOWN:i==10?MotionEvent.ACTION_UP:MotionEvent.ACTION_MOVE;
   MotionEvent e=MotionEvent.obtain(t,SystemClock.uptimeMillis(),action,x,y+(end-y)*i/10f,0);e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
   try{sendPointerSync(e);}finally{e.recycle();}SystemClock.sleep(18);}
  SystemClock.sleep(200);
 }
 void focus(Activity a,Callable<View> target,String stage)throws Exception{
  long end=SystemClock.elapsedRealtime()+11000;int count=0;
  while(SystemClock.elapsedRealtime()<end&&count++<45){
   int k=ui(()->{View t=target.call(),f=a.getCurrentFocus();if(t==null)return -1;
    if(f==t||t.hasFocus()){log(stage+" reached "+describe(t));return 0;}
    if(f==null)return 20;
    Rect tr=rect(t),fr=rect(f);int[] dirs={View.FOCUS_UP,View.FOCUS_DOWN,View.FOCUS_LEFT,View.FOCUS_RIGHT};int[] keys={19,20,21,22};
    for(int i=0;i<dirs.length;i++)if(f.focusSearch(dirs[i])==t)return keys[i];
    int dx=tr.centerX()-fr.centerX(),dy=tr.centerY()-fr.centerY();int k0=Math.abs(dy)>36?(dy>0?20:19):(dx>0?22:21);
    log(stage+" current "+describe(f)+" target "+describe(t)+" key="+k0);return k0;
   });
   if(k==0)return;if(k<0){SystemClock.sleep(100);continue;}key(k);
  }throw new AssertionError("Actual D-pad unreachable: "+stage);
 }
 void select(Activity a,Callable<View> target,String stage)throws Exception{
  if(tv){focus(a,target,stage);key(23);}else{await(()->ui(()->target.call()!=null),stage+" not found",6000);tap(ui(target));}
 }
 GridView grid()throws Exception{return (GridView)field(space,"grid");}
 SpaceUiCatalog cat()throws Exception{return (SpaceUiCatalog)field(space,"catalog");}
 View folderControl()throws Exception{View v=space.getWindow().getDecorView().findViewWithTag(TAG);return v==null?(View)field(space,"fold"):v;}
 boolean shown(String field)throws Exception{return ui(()->{View v=(View)field(space,field);return v!=null&&v.isShown();});}
 void openMain()throws Exception{
  ActivityMonitor m=addMonitor(SpaceActivity.class.getName(),null,false);
  main=(MainActivity)startActivitySync(new Intent(ctx,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
  Activity p;
  if(tv)p=waitForMonitorWithTimeout(m,10000);
  else{
   await(()->ui(()->actualControl(main.getWindow().getDecorView(),"Пространство")!=null||actualControl(main.getWindow().getDecorView(),"Устройства")!=null),"Phone Space entry not found",8000);
   select(main,()->{View v=actualControl(main.getWindow().getDecorView(),"Пространство");return v==null?actualControl(main.getWindow().getDecorView(),"Устройства"):v;},"actual phone Space tab");
   p=waitForMonitorWithTimeout(m,10000);
  }
  removeMonitor(m);need(p instanceof SpaceActivity,"Actual MainActivity Space did not open");space=(SpaceActivity)p;
  need(!space.getIntent().getBooleanExtra(SpaceActivity.ADVANCED,false),"Main Space is advanced unexpectedly");
  await(()->ui(()->cat()!=null)&&hub.files().stream().filter(f->f.local&&f.name.startsWith(PREFIX)).count()>=10,"Synthetic local catalog not ready",20000);
 }
 static final class CategoryTile {final int kind,row,slot,count;CategoryTile(int k,int r,int s,int c){kind=k;row=r;slot=s;count=c;}}
 List<CategoryTile> tiles()throws Exception{return ui(()->{
  ArrayList<CategoryTile>a=new ArrayList<>();SpaceUiCatalog c=cat();if(c==null)return a;
  for(int i=0;i<c.count();i++){
   SpaceUiCatalog.Block b=c.block(i);if(b==null||b.tiles==null||b.start!=i)continue;
   for(int k=0;k<b.tiles.length;k++){SpaceUiCatalog.Tile t=b.tiles[k];if(t!=null&&t.heading instanceof Integer){int type=(Integer)t.heading;a.add(new CategoryTile(type,i,k,c.counts[type]));}}
  }return a;
 });}
 Map<Integer,Integer> counts(List<CategoryTile> cards){TreeMap<Integer,Integer> m=new TreeMap<>();for(CategoryTile c:cards)need(m.put(c.kind,c.count)==null,"Category identity duplicated");return m;}
 Map<Integer,Integer> expectedCounts(){TreeMap<Integer,Integer> m=new TreeMap<>();for(int k:SpaceUiCatalog.TYPES)m.put(k,0);for(SpaceFile f:hub.files()){if(!f.local)continue;int kind=SpaceUiCatalog.kind(f);if(m.containsKey(kind))m.put(kind,m.get(kind)+1);}return m;}
 void assertNoOldClutter()throws Exception{
  need(!shown("searchButton")&&!shown("search")&&!shown("filter")&&!shown("byFolder")&&!shown("all")&&!shown("trash")&&!shown("categorySettings"),"Old search/filter/All files/folder-only/gear/Trash controls returned to main");
  need(ui(()->{SpaceUiCatalog c=cat();if(c==null)return false;for(int j=0;j<c.count();j++){SpaceUiCatalog.Block b=c.block(j);if(b==null||b.tiles==null)continue;for(SpaceUiCatalog.Tile t:b.tiles)if(t!=null&&t.heading instanceof SpaceUiCatalog.Folder)return false;}return true;}),"Unrequested true root folders appeared instead of old categories");
 }
 void assertMain()throws Exception{need(ui(()->(Integer)field(space,"category")==SpaceUiCatalog.ALL&&field(space,"owner")==null&&field(space,"directory")==null&&!space.getIntent().getBooleanExtra(SpaceActivity.ADVANCED,false)),"Not clean main Space");assertNoOldClutter();}
 boolean collapsed()throws Exception{return ctx.getSharedPreferences("settings",0).getBoolean(PREF,false);}
 String toggleDesc()throws Exception{return ui(()->{View v=folderControl();return v!=null&&v.isShown()?String.valueOf(v.getContentDescription()):"missing";});}
 void expanded(String stage)throws Exception{
  Map<Integer,Integer> expected=expectedCounts();need(expected.size()==10,"Expected 10 existing categories");
  for(int k:SpaceUiCatalog.TYPES)need(expected.get(k)>0,"Synthetic fixture missing type "+k+" actual source counts="+expected);
  await(()->counts(tiles()).equals(expected),stage+" category IDs/counts differ from actual local sources: "+counts(tiles())+" vs "+expected,10000);
  List<CategoryTile> t=tiles();need(!collapsed()&&toggleDesc().equals("Свернуть категории"),stage+" expanded UI/preference/chevron description mismatch");assertChevron(stage);
  int[] order=new int[t.size()];for(int i=0;i<t.size();i++)order[i]=t.get(i).kind;
  need(Arrays.equals(order,SpaceUiCatalog.TYPES),"Old category ordering not preserved "+Arrays.toString(order));
  int last=t.stream().mapToInt(x->x.row).max().orElse(-1);
  int firstFile=ui(()->{SpaceUiCatalog c=cat();for(int i=0;i<c.count();i++){SpaceUiCatalog.Block b=c.block(i);if(b!=null&&b.group!=null)return i;}return -1;});
  need(last>=0&&firstFile>last,stage+" Category grid not before actual Recent rows");
  for(CategoryTile x:t)log(stage+" category="+SpaceUiCatalog.TITLES[x.kind]+" actual_count="+x.count+" row="+x.row+" slot="+x.slot);
  log(stage+" category_grid_before_recent=true toggle_desc="+toggleDesc());assertMain();
 }
 void folded(String stage)throws Exception{await(()->collapsed()&&tiles().isEmpty()&&toggleDesc().equals("Показать категории"),stage+" collapsed state not rendered/persisted",10000);assertChevron(stage);log(stage+" category_tiles_hidden=true toggle_desc="+toggleDesc());assertMain();}
 boolean shownText(View v,String value){if(v instanceof TextView&&v.isShown()&&value.contentEquals(((TextView)v).getText()))return true;if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++)if(shownText(g.getChildAt(i),value))return true;}return false;}
 void assertChevron(String stage)throws Exception{float[] g=ui(()->{View v=folderControl();float density=space.getResources().getDisplayMetrics().density;return new float[]{v.getWidth()/density,v.getHeight()/density,shownText(space.getWindow().getDecorView(),"Папки")?1:0};});
  int expected=tv?50:48;need(g[0]>=expected-1&&g[1]>=expected-1&&g[2]==1,stage+" not compact visible Папки heading/usable chevron "+Arrays.toString(g));log(stage+" actual_chevron_target_dp="+g[0]+"x"+g[1]+" heading=true");
 }
 void toggle(String stage)throws Exception{select(space,()->folderControl(),stage);}
 int posFile(String name)throws Exception{return ui(()->{GridView g=grid();for(int i=0;i<g.getCount();i++){Object o=g.getItemAtPosition(i);if(o instanceof SpaceFile&&name.equals(((SpaceFile)o).name))return i;}return -1;});}
 void recentAccessible(String stage)throws Exception{
  await(()->posFile(ROOT_RECENT)>=0,"Recent synthetic row absent",6500);
  if(tv){
   focus(space,()->grid(),"actual Recent grid");long end=SystemClock.elapsedRealtime()+10000;
   while(SystemClock.elapsedRealtime()<end){
    int[] q=ui(()->{GridView g=grid();return new int[]{g.getSelectedItemPosition(),g.getNumColumns()};});int dest=posFile(ROOT_RECENT);
    if(q[0]==dest){log(stage+" recent_actual_dpad_reachable=true");shot(stage+"-recent");return;}
    key(q[0]<dest?20:19);
   }throw new AssertionError("Recent row not reachable by D-pad");
  }else{
   long end=SystemClock.elapsedRealtime()+8500;
   while(SystemClock.elapsedRealtime()<end){
    boolean visible=ui(()->{GridView g=grid();int dest=posFileRaw(ROOT_RECENT),n=dest-g.getFirstVisiblePosition();if(dest<0||n<0||n>=g.getChildCount())return false;View v=g.getChildAt(n);Rect r=new Rect();return v.getGlobalVisibleRect(r)&&r.height()>=v.getHeight()-4;});
    if(visible){log(stage+" recent_actual_touch_row_visible=true");shot(stage+"-recent");return;}swipeUp();
   }throw new AssertionError("Recent row not reachable by scrolling");
  }
 }
 int posFileRaw(String name)throws Exception{GridView g=grid();for(int j=0;j<g.getCount();j++){Object o=g.getItemAtPosition(j);if(o instanceof SpaceFile&&name.equals(((SpaceFile)o).name))return j;}return -1;}
 View tileView(View v,int type){
  try{Field ff=v.getClass().getDeclaredField("tile");ff.setAccessible(true);Object o=ff.get(v);if(o instanceof SpaceUiCatalog.Tile){Object h=((SpaceUiCatalog.Tile)o).heading;if(Integer.valueOf(type).equals(h)&&v.isShown())return v;}}catch(NoSuchFieldException ignored){}catch(Exception e){throw new AssertionError(e);}
  if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){View r=tileView(g.getChildAt(i),type);if(r!=null)return r;}}return null;
 }
 CategoryTile targetTile(int type)throws Exception{for(CategoryTile t:tiles())if(t.kind==type)return t;return null;}
 void enterCategory(int type)throws Exception{
  await(()->targetTile(type)!=null,"Expected category missing: "+type,8000);
  if(tv){
   focus(space,()->grid(),"actual category grid");int attempts=0;boolean hit=false;
   while(attempts++<60){CategoryTile t=targetTile(type);int[] q=ui(()->new int[]{grid().getSelectedItemPosition(),(Integer)field(space,"slot"),Math.max(1,cat().columns)});need(t!=null,"Category target disappeared during navigation");
    if(q[0]==t.row&&q[1]==t.slot){key(23);hit=true;break;}
    if(q[0]!=t.row)key(q[0]<t.row?20:19);else if(q[1]/q[2]!=t.slot/q[2])key(q[1]<t.slot?20:19);else key(q[1]<t.slot?22:21);
   }need(hit,"Category D-pad not reachable"); 
  }else{
   View v=null;for(int tries=0;tries<8;tries++){v=ui(()->{View row=tileView(space.getWindow().getDecorView(),type);Rect r=new Rect();return row!=null&&row.getGlobalVisibleRect(r)&&r.height()>=row.getHeight()-4?row:null;});if(v!=null)break;swipeUp();}need(v!=null,"Actual category tile View not visible: "+type);tap(v);
  }
  await(()->ui(()->(Integer)field(space,"category")==type&&field(space,"owner")==null&&field(space,"directory")==null),"Category opened wrong data route "+type,6500);
 }
 void openCategory(int type,String expectedFile)throws Exception{enterCategory(type);
  await(()->ui(()->{SpaceUiCatalog c=cat();if(c==null||c.home||c.files.isEmpty())return false;boolean found=false;for(SpaceFile f:c.files){if(SpaceUiCatalog.kind(f)!=type)return false;if(expectedFile.equals(f.name))found=true;}return found;}),"Actual filtered files wrong for "+type,6500);
  log("actual_category_open="+SpaceUiCatalog.TITLES[type]+" filtered_files_correct=true");shot("category-"+type);
  key(4);await(()->ui(()->(Integer)field(space,"category")==SpaceUiCatalog.ALL&&field(space,"directory")==null&&field(space,"owner")==null),"Category Back did not return main",6000);expanded("category-back-"+type);
 }
 void basePhoneSetOldCollapsed()throws Exception{
  key(4);await(()->ui(()->main.hasWindowFocus()&&!main.isFinishing()),"Phone Back did not return main app",6500);
  select(main,()->actualControl(main.getWindow().getDecorView(),"Настройки"),"existing Settings");
  ActivityMonitor m=addMonitor(SpaceActivity.class.getName(),null,false);
  select(main,()->actualControl(main.getWindow().getDecorView(),"Файлы и папки"),"existing advanced files");
  Activity a=waitForMonitorWithTimeout(m,9000);removeMonitor(m);need(a instanceof SpaceActivity&&a.getIntent().getBooleanExtra(SpaceActivity.ADVANCED,false),"Old advanced entry missing");space=(SpaceActivity)a;
  await(()->!tiles().isEmpty(),"Old advanced category grid not available",7000);
  need(!collapsed(),"Baseline expected default unfolded before saving migration state");
  toggle("old category fold before upgrade");await(()->collapsed()&&tiles().isEmpty(),"Old fold did not save",6500);shot("base-old-collapsed");log("old_saved_collapsed_before_update=true");
 }
 int code()throws Exception{return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(),0).versionCode;}
 @SuppressWarnings("unchecked")
 Set<String> selectedNames()throws Exception{return ui(()->{Map<?,SpaceFile> chosen=(Map<?,SpaceFile>)field(space,"chosen");Set<String> names=new LinkedHashSet<>();for(SpaceFile f:chosen.values())names.add(f.name);return names;});}
 String selectedFile()throws Exception{return ui(()->{GridView g=grid();int i=g.getSelectedItemPosition();Object o=i>=0?g.getItemAtPosition(i):null;return o instanceof SpaceFile?((SpaceFile)o).name:"";});}
 void focusFile(String name)throws Exception{
  focus(space,()->grid(),"actual selection grid");long end=SystemClock.elapsedRealtime()+12500;
  while(SystemClock.elapsedRealtime()<end){int[] q=ui(()->new int[]{grid().getSelectedItemPosition(),Math.max(1,grid().getNumColumns())});int dest=posFile(name);
   if(dest<0){SystemClock.sleep(120);continue;}if(q[0]==dest){need(name.equals(selectedFile()),"Wrong actual focused file");return;}
   key(q[0]/q[1]!=dest/q[1]?(q[0]<dest?20:19):(q[0]<dest?22:21));
  }throw new AssertionError("File D-pad unreachable "+name);
 }
 void heldOk()throws Exception{
  long down=SystemClock.uptimeMillis();UiAutomation input=getUiAutomation();int dev=KeyCharacterMap.VIRTUAL_KEYBOARD,flags=KeyEvent.FLAG_FROM_SYSTEM,source=InputDevice.SOURCE_DPAD;
  need(input.injectInputEvent(new KeyEvent(down,down,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER,0,0,dev,0,flags,source),true),"D-pad DOWN not injected");
  try{SystemClock.sleep(ViewConfiguration.getLongPressTimeout()+350);log("held_selected="+selectedNames()+" held_ms="+(SystemClock.uptimeMillis()-down));}
  finally{need(input.injectInputEvent(new KeyEvent(down,SystemClock.uptimeMillis(),KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DPAD_CENTER,0,0,dev,0,flags,source),true),"D-pad UP not injected");}
  SystemClock.sleep(150);
 }
 void assertSelectedOne(String name)throws Exception{await(()->selectedNames().equals(Collections.singleton(name))&&ui(()->space.hasWindowFocus()),"Held selection or focused window lost",3500);}
 void assertRow(String stage,String name)throws Exception{await(()->ui(()->space.hasWindowFocus()&&grid().hasFocus())&&name.equals(selectedFile()),stage+" exact file/version row focus not restored",3500);assertSelectedOne(name);log(stage+" exact_row="+name);}
 void assertToolbar(String stage,String button,String selected)throws Exception{await(()->ui(()->{View v=(View)field(space,button);return v.isShown()&&v.hasFocus()&&space.hasWindowFocus();}),stage+" D-pad failed to reach "+button,3500);assertSelectedOne(selected);log(stage+" actual_focus="+button);}
 boolean dialogContains(String wanted){AccessibilityNodeInfo r=getUiAutomation().getRootInActiveWindow();return r!=null&&walkDialog(r,wanted);}
 boolean walkDialog(AccessibilityNodeInfo n,String wanted){try{if(wanted.contentEquals(n.getText()==null?"":n.getText())||wanted.contentEquals(n.getContentDescription()==null?"":n.getContentDescription()))return true;for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo c=n.getChild(i);if(c!=null&&walkDialog(c,wanted))return true;}return false;}finally{n.recycle();}}
 void selectionFocus(String route,String name,boolean list)throws Exception{
  focusFile(name);heldOk();assertSelectedOne(name);
  if(list){String next=name;key(20);next=selectedFile();need(!name.equals(next)&&!next.isEmpty(),"List DOWN stopped working with selection");assertSelectedOne(name);key(19);assertRow(route+"-list-up",name);}
  key(22);assertToolbar(route+"-right-trash","removeSelected",name);shot(route+"-trash-focus");
  key(21);assertToolbar(route+"-left-x","cancelSelected",name);shot(route+"-x-focus");
  key(21);assertRow(route+"-x-left-row",name);
  key(22);assertToolbar(route+"-right-trash2","removeSelected",name);
  key(21);assertToolbar(route+"-left-x2","cancelSelected",name);key(19);assertRow(route+"-x-up-row",name);
  key(22);assertToolbar(route+"-right-trash3","removeSelected",name);key(19);assertRow(route+"-trash-up-row",name);
  key(22);assertToolbar(route+"-right-trash-confirm","removeSelected",name);key(23);
  await(()->dialogContains("Переместить в корзину?")||dialogContains("Удалить навсегда?"),route+" existing confirmation not opened by OK",5000);shot(route+"-confirm");
  key(4);await(()->ui(()->space.hasWindowFocus()&&!space.isFinishing())&&selectedNames().isEmpty(),route+" confirm cancel did not return to same screen",5000);
  focusFile(name);heldOk();assertSelectedOne(name);key(4);await(()->selectedNames().isEmpty()&&ui(()->space.hasWindowFocus()),route+" Back did not clear selection",4500);
  log(route+"_actual_right_left_up_toolbar_and_cancel=true");
 }
 void advancedGallerySelection()throws Exception{
  SpaceActivity normal=space;select(normal,()->normal.getWindow().getDecorView().findViewWithTag("emerald.nav.4"),"actual Settings nav for gallery selection");
  await(()->ui(()->main.hasWindowFocus()&&!main.isFinishing()&&(Boolean)field(main,"settingsOpen")),"TV Settings not foreground",6500);
  ActivityMonitor m=addMonitor(SpaceActivity.class.getName(),null,false);
  select(main,()->actualControl(main.getWindow().getDecorView(),"Файлы и папки"),"actual advanced files row");
  Activity a=waitForMonitorWithTimeout(m,9000);removeMonitor(m);need(a instanceof SpaceActivity&&a.getIntent().getBooleanExtra(SpaceActivity.ADVANCED,false),"Advanced gallery route missing");space=(SpaceActivity)a;
  enterCategory(SpaceUiCatalog.PHOTO);await(()->shown("mode"),"Gallery mode control not visible",5000);
  if(!ui(()->(Boolean)field(space,"showGrid")))select(space,()->(View)field(space,"mode"),"actual gallery mode");
  await(()->ui(()->(Boolean)field(space,"tiled")&&grid().getCount()>=2),"Actual photo grid not ready",7000);
  String rightmost=ui(()->{GridView g=grid();Object item=g.getItemAtPosition(g.getCount()-1);return item instanceof SpaceFile?((SpaceFile)item).name:"";});
  need(!rightmost.isEmpty(),"No actual last partial/rightmost gallery item");
  log("gallery_last_partial_or_rightmost="+rightmost);
  selectionFocus("advanced-gallery",rightmost,false);
 }
 void scenario()throws Exception{
  need(ctx.getPackageName().equals(PKG)&&hub.code().isEmpty(),"Disposable local fixture only");
  tv=(ctx.getResources().getConfiguration().uiMode&15)==4;
  need(tv?Build.VERSION.SDK_INT==28:Build.VERSION.SDK_INT==36,"Wrong requested runtime/device");
  openMain();assertMain();
  if(phase.equals("base")){
   need(tiles().isEmpty()&&toggleDesc().equals("missing"),"Baseline already has new main category block");
   recentAccessible("base");shot("base-home");
   if(!tv)basePhoneSetOldCollapsed();
   need(checkpoint.edit().putInt("uid",android.os.Process.myUid()).putInt("version",code()).putBoolean("oldCollapsed",collapsed()).commit(),"Cannot persist upgrade marker");
   log("baseline_no_main_category_block=true old_collapsed="+collapsed());return;
  }
  need(checkpoint.getInt("uid",-1)==android.os.Process.myUid()&&code()>checkpoint.getInt("version",Integer.MAX_VALUE),"Not in-place same UID update");
  if(phase.equals("collapse")){
   if(checkpoint.getBoolean("oldCollapsed",false)){folded("migrated-old-collapsed");toggle("expand migrated old categories");expanded("migrated-expanded");}
   else expanded("new-default");
   shot("expanded-initial");String counts=counts(tiles()).toString();need(checkpoint.edit().putString("categoryCounts",counts).commit(),"Could not persist synthetic category evidence");
   toggle("collapse categories");folded("collapsed");recentAccessible("collapsed");
   if(!tv){
    need(getUiAutomation().setRotation(Surface.ROTATION_90),"Phone landscape not requested");
    await(()->ui(()->space.getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE),"Phone did not rotate",10000);folded("landscape");shot("landscape-collapsed");
    need(getUiAutomation().setRotation(Surface.ROTATION_0),"Phone portrait not requested");
    await(()->ui(()->space.getResources().getConfiguration().orientation==Configuration.ORIENTATION_PORTRAIT),"Phone did not return portrait",10000);folded("portrait-restored");shot("portrait-collapsed");
   }
   log("category_default_or_migrated_state_then_collapsed=true");return;
  }
  need(phase.equals("resume"),"Unknown phase");folded("after-relaunch");shot("relaunch-collapsed");
  toggle("expand categories");expanded("expanded-after-relaunch");need(checkpoint.getString("categoryCounts","").equals(counts(tiles()).toString()),"Reopened actual category IDs/counts differ");shot("expanded-after-relaunch");
  if(!tv){
   need(getUiAutomation().setRotation(Surface.ROTATION_90),"Expanded phone landscape not requested");await(()->ui(()->space.getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE),"Expanded phone did not rotate",10000);expanded("expanded-landscape");shot("expanded-landscape");
   need(getUiAutomation().setRotation(Surface.ROTATION_0),"Expanded phone portrait not requested");await(()->ui(()->space.getResources().getConfiguration().orientation==Configuration.ORIENTATION_PORTRAIT),"Expanded phone did not restore portrait",10000);expanded("expanded-portrait");
  }
  openCategory(SpaceUiCatalog.PHOTO,"CategoryQA-Photo.jpg");openCategory(SpaceUiCatalog.VIDEO,"CategoryQA-Video.mp4");openCategory(SpaceUiCatalog.DOCUMENT,"CategoryQA-Document.txt");recentAccessible("final");if(tv){selectionFocus("main-recent","CategoryQA-Photo.jpg",true);advancedGallerySelection();}log("category_home_complete=true");
 }
 @Override public void onCreate(Bundle args){super.onCreate(args);phase=args.getString("qa_phase","");start();}
 @Override public void onStart(){Bundle b=new Bundle();try{ctx=getTargetContext();hub=SpaceHub.get(ctx);checkpoint=ctx.getSharedPreferences("category-fixture-state",0);proof=new File(ctx.getExternalFilesDir(null),"category-proof-"+phase);proof.mkdirs();scenario();b.putString("result","PASS category home "+phase);finish(Activity.RESULT_OK,b);}catch(Throwable e){try{log("failure="+e.getClass().getSimpleName()+" "+e.getMessage());shot("failure");}catch(Exception ignored){}b.putString("result","FAIL "+e.getClass().getSimpleName());b.putString("assertion",String.valueOf(e.getMessage()));if(e.getStackTrace().length>0)b.putString("where",e.getStackTrace()[0].toString());finish(Activity.RESULT_CANCELED,b);}}
}
