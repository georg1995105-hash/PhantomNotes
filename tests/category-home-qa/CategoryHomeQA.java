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
 boolean shownText(View v,String value){if(v instanceof TextView&&v.isShown()&&value.contentEquals(((TextView)v).getText()))return true;if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++)if(shownText(g.getChildAt(i),value))return true;}return false;}
 int posFile(String name)throws Exception{return ui(()->{GridView g=grid();for(int i=0;i<g.getCount();i++){Object o=g.getItemAtPosition(i);if(o instanceof SpaceFile&&name.equals(((SpaceFile)o).name))return i;}return -1;});}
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
  }else{throw new AssertionError("TV-only fixture");}
  await(()->ui(()->(Integer)field(space,"category")==type&&field(space,"owner")==null&&field(space,"directory")==null),"Category opened wrong data route "+type,6500);
 }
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
 int slot()throws Exception{return ui(()->(Integer)field(space,"slot"));}
 boolean toolbar(String name)throws Exception{return ui(()->((View)field(space,name)).hasFocus());}
 void assertAt(String name)throws Exception{await(()->ui(()->grid().hasFocus())&&name.equals(selectedFile()),"Expected exact return to "+name+", current "+selectedFile(),2500);}
 String item(int n)throws Exception{return ui(()->{Object o=grid().getItemAtPosition(n);need(o instanceof SpaceFile,"Not a selectable file: "+n);return ((SpaceFile)o).name;});}
 void walkCategories(boolean base)throws Exception{
  focus(space,()->grid(),"home D-pad entry");List<CategoryTile> tt=tiles();need(tt.size()==10,"Ten actual category cards expected");
  int cols=ui(()->cat().columns);need(cols>=2&&cols<=5,"Unexpected TV columns "+cols);
  // Start at the physical upper-left card through real remote navigation.
  await(()->ui(()->grid().hasFocus()&&cat().block(grid().getSelectedItemPosition()).tiles!=null),"Grid did not start on home categories",4500);
  while(slot()%cols>0)key(21);
  key(20);int before=slot();need(before>=cols,"DOWN never reached second category row");key(19);
  boolean correct=ui(()->grid().hasFocus())&&slot()==before-cols;
  log("lower_row_up_to_expected_card="+correct+" previous_card="+before+" now="+slot()+" gridFocus="+ui(()->grid().hasFocus()));
  if(base)return;
  need(correct,"Lower row UP diverted to header");
  for(int i=0;i<tt.size();i++){
    CategoryTile tile=tt.get(i);int target=tile.slot;
    for(int attempt=0;attempt<15&&slot()!=target;attempt++){int cur=slot();key(cur/cols!=target/cols?(cur<target?20:19):(cur<target?22:21));}
    need(ui(()->grid().hasFocus())&&slot()==target,"D-pad failed on category "+i);
    if(target>=cols){key(19);need(ui(()->grid().hasFocus())&&slot()==target-cols,"UP lost column "+target);key(20);need(slot()==target,"DOWN lost column "+target);}
    key(23);await(()->ui(()->!cat().home&&(Integer)field(space,"category")==tile.kind),"Category OK opened wrong identity "+tile.kind,3500);
    key(4);await(()->ui(()->cat().home&&!((Boolean)field(space,"resetScroll"))),"Category Back route",4000);
    focus(space,()->grid(),"return categories");
    need(slot()==target,"Back lost prior category expected "+target+" actual "+slot());
    log("category_ok_back="+SpaceUiCatalog.TITLES[tile.kind]+" slot="+target);
  }
  while(slot()>=cols)key(19);
  key(19);need(ui(()->folderControl().hasFocus()),"Only first-row UP should reach fold");
  key(23);await(()->collapsed()&&tiles().isEmpty(),"Fold did not persist",5000);shot("compact-fold");
  key(23);await(()->!collapsed()&&tiles().size()==10,"Unfold did not restore ten cards",6000);
 }
 void checkGeometry()throws Exception{
  float[] q=ui(()->{View v=folderControl();View chips=(View)field(space,"chips");Rect b=new Rect(),c=new Rect();need(v.getGlobalVisibleRect(b)&&chips.getGlobalVisibleRect(c),"Rendered fold/chips clip bounds missing");float d=space.getResources().getDisplayMetrics().density;return new float[]{b.width()/d,b.height()/d,Math.abs(b.centerY()-c.centerY())/d,shownText(space.getWindow().getDecorView(),"Папки")?1:0,v.getPaddingLeft()/d};});log("fold_geometry_dp="+Arrays.toString(q));
  need(q[0]>=47&&q[1]>=47&&q[2]<=9&&q[3]==0&&q[4]>=10,"Fold no longer compact in chip strip");shot("home-compact");
 }
 void realSelection(boolean base)throws Exception{
  enterCategory(SpaceUiCatalog.PHOTO);await(()->ui(()->(Boolean)field(space,"tiled")&&grid().getCount()>=13),"multirow photo grid missing",5500);
  int cols=ui(()->grid().getNumColumns());need(cols>=3&&cols<12,"Expected real multi-column TV gallery: "+cols);
  String l=item(0),m=item(cols/2),r=item(cols-1),next=item(1),last=item(ui(()->grid().getCount()-1));
  focusFile(l);heldOk();assertSelectedOne(l);key(21);
  boolean fromLeft=toolbar("cancelSelected");log("left_edge_reaches_selection_x="+fromLeft+" columns="+cols+" first="+l);
  if(base)return;
  need(fromLeft,"Left edge failed to reach toolbar");key(22);assertToolbar("left-to-trash","removeSelected",l);key(19);assertAt(l);assertSelectedOne(l);
  key(22);need(next.equals(selectedFile()),"Horizontal movement in gallery selection lost");key(23);
  await(()->selectedNames().equals(new LinkedHashSet<>(Arrays.asList(l,next))),"Short OK failed to add second file",3000);
  key(4);await(()->selectedNames().isEmpty(),"Back failed to cancel multi-selection",3000);
  focusFile(m);heldOk();assertSelectedOne(m);for(int i=0;i<=cols/2;i++)key(21);
  assertToolbar("middle-to-left-x","cancelSelected",m);key(22);assertToolbar("middle-to-trash","removeSelected",m);key(19);assertAt(l);assertSelectedOne(m);
  key(4);await(()->selectedNames().isEmpty(),"Back failed to exit selection",3000);
  focusFile(r);heldOk();assertSelectedOne(r);key(22);assertToolbar("right-edge","removeSelected",r);
  key(23);await(()->dialogContains("Переместить в корзину?"),"Real confirmation absent",4500);shot("real-delete-confirm");key(4);await(()->ui(()->space.hasWindowFocus())&&selectedNames().isEmpty(),"Confirmation cancel failed",4500);
  focusFile(last);heldOk();assertSelectedOne(last);key(20);assertToolbar("last-row-down-trash","removeSelected",last);key(19);assertAt(last);key(4);await(()->selectedNames().isEmpty(),"Last row Back failed",3000);
  // The actual viewer's list toggle: no tap, internal state assignment or requestFocus.
  select(space,()->(View)field(space,"mode"),"photo list switch");
  await(()->ui(()->!((Boolean)field(space,"tiled"))&&grid().getNumColumns()==1),"List mode absent",5500);
  String listName=item(1);focusFile(listName);heldOk();assertSelectedOne(listName);key(21);assertToolbar("list-left","cancelSelected",listName);key(22);assertToolbar("list-actions","removeSelected",listName);key(19);assertAt(listName);
  key(22);assertToolbar("list-right","removeSelected",listName);key(4);await(()->selectedNames().isEmpty(),"Back on toolbar did not clear",4000);
  String disposable="CategoryQA-Focus13.jpg";focusFile(disposable);heldOk();assertSelectedOne(disposable);
  SpaceFile copy=ui(()->(SpaceFile)grid().getItemAtPosition(grid().getSelectedItemPosition()));
  need(copy.local&&copy.name.equals(disposable)&&hub.binEnabled()&&hub.code().isEmpty(),"Not a disposable local bin operation");
  key(22);assertToolbar("disposable-list","removeSelected",disposable);key(23);
  await(()->dialogContains("Переместить в корзину?"),"Missing real, reversible confirmation",4500);key(22);key(23);
  await(()->hub.hidden(copy)&&posFile(disposable)<0,"Confirmed disposable file not removed from displayed catalog/bin",9500);
  need(posFile(l)>=0||l.equals(disposable),"Unselected photo disappeared");log("local_fixture_moved_to_bin=true preserved_unselected=true");
 }
 void scenario()throws Exception{
  need(ctx.getPackageName().equals(PKG)&&hub.code().isEmpty(),"Disposable local fixture required");
  tv=(ctx.getResources().getConfiguration().uiMode&15)==4;need(tv&&Build.VERSION.SDK_INT==28,"Android TV9 target only");
  openMain();assertMain();
  if(phase.equals("base")){
   walkCategories(true);
   // .47 is deliberately stranded at the chevron after the negative test.
   // Folding then unfolding resets the old grid via a normal user action.
   select(space,()->folderControl(),"baseline exit known UP trap");await(()->collapsed()&&tiles().isEmpty(),"baseline fold",5500);
   select(space,()->folderControl(),"baseline restore old grid");await(()->!collapsed()&&tiles().size()==10,"baseline unfold",5500);
   realSelection(true);
   need(checkpoint.edit().putInt("uid",android.os.Process.myUid()).commit(),"Cannot persist same-install marker");
   log("base_complete=true");return;
  }
  need(checkpoint.getInt("uid",-1)==android.os.Process.myUid(),"Not same installation");
  if(phase.equals("resume")){need(collapsed()&&tiles().isEmpty(),"Collapsed preference not restored after real process exit");checkGeometry();log("resume_complete=true");return;}
  need(phase.equals("candidate"),"Unknown phase");checkGeometry();walkCategories(false);realSelection(false);
  key(4);await(()->ui(()->cat().home),"Expected main Space on Back",5000);
  select(space,()->folderControl(),"collapse before relaunch");await(()->collapsed()&&tiles().isEmpty(),"Save collapsed",3500);
  log("candidate_complete=true");
 }
 @Override public void onCreate(Bundle args){super.onCreate(args);phase=args.getString("qa_phase","");start();}
 @Override public void onStart(){Bundle b=new Bundle();try{ctx=getTargetContext();hub=SpaceHub.get(ctx);checkpoint=ctx.getSharedPreferences("category-fixture-state",0);proof=new File(ctx.getExternalFilesDir(null),"category-proof-"+phase);proof.mkdirs();scenario();b.putString("result","PASS category home "+phase);finish(Activity.RESULT_OK,b);}catch(Throwable e){try{log("failure="+e.getClass().getSimpleName()+" "+e.getMessage());shot("failure");}catch(Exception ignored){}b.putString("result","FAIL "+e.getClass().getSimpleName());b.putString("assertion",String.valueOf(e.getMessage()));if(e.getStackTrace().length>0)b.putString("where",e.getStackTrace()[0].toString());finish(Activity.RESULT_CANCELED,b);}}
}
