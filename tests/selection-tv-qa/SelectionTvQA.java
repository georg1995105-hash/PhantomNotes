package pro.veor.notes;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
/** Exact existing TV GridView selection behavior, synthetic local files only. */
public final class SelectionTvQA extends Instrumentation {
 Context ctx; MainActivity main; SpaceActivity adv; Activity host; File proof;
 static final String P="TvAdvPhotoA.jpg",V="TvAdvClip.mp4",D="TvAdvReport.txt";
 static void need(boolean yes,String message){if(!yes)throw new AssertionError(message);}
 static Object field(Object o,String n)throws Exception{Field f=o.getClass().getDeclaredField(n);f.setAccessible(true);return f.get(o);}
 <T>T ui(Callable<T> action)throws Exception{FutureTask<T> t=new FutureTask<>(action);runOnMainSync(t);try{return t.get(4,TimeUnit.SECONDS);}catch(ExecutionException e){Throwable c=e.getCause();throw new AssertionError("UI callback: "+c.getClass().getSimpleName()+" "+c.getMessage()+" @ "+c.getStackTrace()[0]);}}
 void log(String s){android.util.Log.i("SelectionTvQA",s);try(FileWriter w=new FileWriter(new File(proof,"result.txt"),true)){w.write(s+"\n");}catch(IOException e){throw new AssertionError(e);}}
 void shot(String n)throws Exception{Bitmap b=getUiAutomation().takeScreenshot();need(b!=null,"No screenshot");try(OutputStream out=new FileOutputStream(new File(proof,n+".png"))){need(b.compress(Bitmap.CompressFormat.PNG,95,out),"screenshot write");}finally{b.recycle();}}
 void key(int k){sendKeyDownUpSync(k);SystemClock.sleep(120);}
 void await(Callable<Boolean> done,String message,int ms)throws Exception{long end=SystemClock.elapsedRealtime()+ms;while(!done.call()){need(SystemClock.elapsedRealtime()<end,message);SystemClock.sleep(90);}}
 static View findText(View v,String label){
  if(v instanceof TextView&&label.contentEquals(((TextView)v).getText())){
   View q=v;while(q!=null){if(q.isFocusable()&&q.isClickable())return q;if(!(q.getParent() instanceof View))break;q=(View)q.getParent();}
  }
  if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){View r=findText(g.getChildAt(i),label);if(r!=null)return r;}}return null;
 }
 static Rect rect(View v){int[] a=new int[2];v.getLocationOnScreen(a);return new Rect(a[0],a[1],a[0]+v.getWidth(),a[1]+v.getHeight());}
 String describe(View f){if(f==null)return "none";return f.getClass().getSimpleName()+" id="+f.getId()+" tag="+f.getTag()+" desc="+f.getContentDescription()+" rect="+rect(f);}
 // Read the actual focused View and intended real control. All movement and clicks use D-pad key events, never performClick/requestFocus.
 void focus(Activity a,Callable<View> target,String stage)throws Exception{
  long end=SystemClock.elapsedRealtime()+11000;int count=0;
  while(SystemClock.elapsedRealtime()<end&&count++<45){
   int k=ui(()->{View t=target.call(),f=a.getCurrentFocus();if(t==null)return -1;
    if(f==t||t.hasFocus()){log(stage+" reached "+describe(t));return 0;}
    if(f==null){log(stage+" no actual focus");return KeyEvent.KEYCODE_DPAD_DOWN;}
    Rect tr=rect(t),fr=rect(f);int[] dirs={View.FOCUS_UP,View.FOCUS_DOWN,View.FOCUS_LEFT,View.FOCUS_RIGHT};int[] keys={19,20,21,22};
    for(int i=0;i<dirs.length;i++)if(f.focusSearch(dirs[i])==t){log(stage+" focus "+describe(f)+" target "+describe(t)+" key="+keys[i]);return keys[i];}
    int dx=tr.centerX()-fr.centerX(),dy=tr.centerY()-fr.centerY();int key=Math.abs(dy)>36?(dy>0?20:19):(dx>0?22:21);
    log(stage+" current "+describe(f)+" target "+describe(t)+" key="+key);return key;
   });
   if(k==0)return;if(k<0){SystemClock.sleep(100);continue;}key(k);
  }throw new AssertionError("Actual D-pad unreachable: "+stage);
 }
 void select(Activity a,Callable<View> target,String stage)throws Exception{focus(a,target,stage);key(23);}
 View ctl(String name)throws Exception{return (View)field(adv,name);}
 boolean visible(String name)throws Exception{return ui(()->{View v=ctl(name);return v!=null&&v.isShown();});}
 int category()throws Exception{return ui(()->(Integer)field(adv,"category"));}
 boolean home()throws Exception{return ui(()->categoryRaw()==SpaceUiCatalog.ALL&&!(Boolean)field(adv,"allFiles"));}
 int categoryRaw()throws Exception{return (Integer)field(adv,"category");}
 boolean dialogText(String wanted){AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();return root!=null&&scan(root,wanted);}
 boolean scan(AccessibilityNodeInfo n,String wanted){try{if(wanted.contentEquals(n.getText()==null?"":n.getText())||wanted.contentEquals(n.getContentDescription()==null?"":n.getContentDescription()))return true;for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo c=n.getChild(i);if(c!=null&&scan(c,wanted))return true;}return false;}finally{n.recycle();}}
 static final class Measure {
  final int row,w,h;final boolean bitmap,clip;
  Measure(int a,int b,int c,boolean d,boolean e){row=a;w=b;h=c;bitmap=d;clip=e;}
  String text(){return "row="+row+" thumb="+w+"x"+h+" decoded="+bitmap+" clipped="+clip;}
 }
 Measure row(View v,String name){
  try{Field title=v.getClass().getDeclaredField("name"),thumb=v.getClass().getDeclaredField("thumbnail");title.setAccessible(true);thumb.setAccessible(true);
   Object titleValue=title.get(v),thumbValue=thumb.get(v);
   if(titleValue instanceof TextView&&thumbValue instanceof ImageView&&name.contentEquals(((TextView)titleValue).getText())&&v.isShown()&&v.getHeight()>0){
    ImageView img=(ImageView)thumbValue;Rect r=new Rect(),rr=new Rect();boolean vis=img.getGlobalVisibleRect(r),rv=v.getGlobalVisibleRect(rr);
    boolean clip=!vis||Math.abs(r.width()-img.getWidth())>3||Math.abs(r.height()-img.getHeight())>3||!rv||rr.height()<v.getHeight()-3;
    return new Measure(v.getHeight(),img.getWidth(),img.getHeight(),img.getDrawable() instanceof android.graphics.drawable.BitmapDrawable,clip);
   }
  }catch(NoSuchFieldException ignored){}catch(Exception e){throw new AssertionError(e);}
  if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){Measure m=row(g.getChildAt(i),name);if(m!=null)return m;}}return null;
 }
 void seekFile(String name)throws Exception{
  int[] q=ui(()->{
   GridView g=(GridView)field(adv,"grid");SpaceUiCatalog cat=(SpaceUiCatalog)field(adv,"catalog");int dest=-1;
   if(g==null)return new int[]{-1,-1,1,0};
   if(cat!=null)for(int j=0;j<cat.count();j++){SpaceUiCatalog.Block b=cat.block(j);if(b==null||b.group==null)continue;Object o=b.item(j);if(o instanceof SpaceFile&&name.equals(((SpaceFile)o).name)){dest=j;break;}}
   return new int[]{dest,g.getSelectedItemPosition(),Math.max(1,g.getNumColumns()),g.hasFocus()?1:0};
  });
  if(q[0]<0)return;if(q[3]==0||q[1]<0){key(20);return;}if(q[0]==q[1])return;
  key(q[0]/q[2]!=q[1]/q[2]?(q[0]>q[1]?20:19):(q[0]>q[1]?22:21));
 }
 Measure measure(String name,boolean media)throws Exception{
  long end=SystemClock.elapsedRealtime()+17000;Measure m=null;
  while(SystemClock.elapsedRealtime()<end){m=ui(()->row(adv.getWindow().getDecorView(),name));if(m!=null&&!m.clip&&(!media||m.bitmap)){log(name+" "+m.text());return m;}
   if(m==null||m.clip)seekFile(name);SystemClock.sleep(150);
  }throw new AssertionError("Visible actual media/row not ready: "+name+" "+(m==null?"null":m.text()));
 }
 void homeAgain()throws Exception{if(home())return;key(4);await(()->home()&&adv.hasWindowFocus(),"Advanced Back did not return to category home",5000);}
 void categoryTile(int wanted)throws Exception{
  int tries=0;
  while(tries++<60){
   int[] q=ui(()->{
    GridView g=(GridView)field(adv,"grid");SpaceUiCatalog cat=(SpaceUiCatalog)field(adv,"catalog");int row=-1,slot=-1;
    if(g==null)return new int[]{-1,-1,-1,0,0};
    if(cat!=null)for(int i=0;i<cat.count()&&row<0;i++){
      SpaceUiCatalog.Block b=cat.block(i);if(b==null)continue;SpaceUiCatalog.Tile[] t=b.tiles;
      if(t!=null)for(int k=0;k<t.length;k++)if(t[k]!=null&&Integer.valueOf(wanted).equals(t[k].heading)){row=i;slot=k;break;}
    }
    return new int[]{row,slot,g.getSelectedItemPosition(),(Integer)field(adv,"slot"),g.hasFocus()?1:0};
   });
   if(q[0]<0){SystemClock.sleep(120);continue;}
   log("category tile="+wanted+" actual="+Arrays.toString(q));
   if(q[4]==0||q[2]<0){key(20);continue;}if(q[2]!=q[0]){key(q[2]<q[0]?20:19);continue;}
   if(q[3]!=q[1]){key(q[3]<q[1]?22:21);continue;}key(23);await(()->category()==wanted,"Category tile did not open "+wanted,5000);return;
  }throw new AssertionError("TV category tile unreachable "+wanted);
 }
 void media(int cat,String name,String proofName)throws Exception{
  homeAgain();categoryTile(cat);
  await(()->visible("mode"),"Media mode control unavailable",5000);
  if(!ui(()->(Boolean)field(adv,"showGrid")))select(adv,()->ctl("mode"),"gallery toggle");
  await(()->ui(()->(Boolean)field(adv,"tiled")),"Native media gallery not active",6000);
  Measure m=measure(name,true);int cols=ui(()->(Integer)field(adv,"mediaColumns"));
  float pane=ui(()->((Number)field(adv,"mediaPaneDp")).floatValue());
  need(cols>=3&&cols<=5&&cols<(pane>=610?6:5)&&m.w>128&&m.h>128,"Gallery geometry is not the expected enlarged TV grid: "+cols+" "+m.text());
  log(proofName+" actual_columns="+cols+" previous_source_columns="+(pane>=610?6:5)+" "+m.text());shot(proofName);
 }
 @SuppressWarnings("unchecked")
 Set<String> selectedNames()throws Exception{return ui(()->{java.util.Map<?,SpaceFile> chosen=(java.util.Map<?,SpaceFile>)field(adv,"chosen");Set<String> names=new LinkedHashSet<>();for(SpaceFile f:chosen.values())names.add(f.name);return names;});}
 void selected(String stage,String... wanted)throws Exception{
  Set<String> expected=new LinkedHashSet<>(Arrays.asList(wanted));await(()->selectedNames().equals(expected),stage+" expected "+expected+", actual "+selectedNames(),5000);
  need(ui(()->adv.hasWindowFocus()&&!adv.isFinishing()),stage+" unexpectedly opened viewer or another window");
  boolean bar=visible("selectionBar");need(bar==!expected.isEmpty(),stage+" selection bar/actual map mismatch");
  if(!expected.isEmpty())need(ui(()->Integer.toString(expected.size()).contentEquals(((TextView)field(adv,"chosenCount")).getText())),stage+" selection count mismatches");
  log(stage+" selection="+expected+" current_window=true");
 }
 String selectedRow()throws Exception{return ui(()->{GridView g=(GridView)field(adv,"grid");int i=g.getSelectedItemPosition();Object o=i>=0?g.getItemAtPosition(i):null;return o instanceof SpaceFile?((SpaceFile)o).name:"";});}
 void focusFile(String name)throws Exception{
  focus(adv,()->(View)field(adv,"grid"),"actual file grid");
  long end=SystemClock.elapsedRealtime()+13000;
  while(SystemClock.elapsedRealtime()<end){
   int[] q=ui(()->{GridView g=(GridView)field(adv,"grid");int dest=-1;
    for(int i=0;i<g.getCount();i++){Object o=g.getItemAtPosition(i);if(o instanceof SpaceFile&&name.equals(((SpaceFile)o).name)){dest=i;break;}}
    return new int[]{dest,g.getSelectedItemPosition(),Math.max(1,g.getNumColumns()),g.hasFocus()?1:0};
   });
   if(q[0]<0){SystemClock.sleep(120);continue;}if(q[3]==0||q[1]<0){key(20);continue;}
   if(q[0]==q[1]){need(name.equals(selectedRow()),"Actual grid selected incorrect file");log("focused synthetic file "+name);return;}
   key(q[0]/q[2]!=q[1]/q[2]?(q[0]>q[1]?20:19):(q[0]>q[1]?22:21));
  }throw new AssertionError("Actual D-pad file unreachable: "+name);
 }
 void longOk()throws Exception{
  // Shell --longpress on this AVD previously opened the viewer immediately
  // (artifact 17997631068). An actual held D-pad key must span the widget's
  // timer, not merely carry a repeat flag. No app listener or focus shortcut.
  long down=SystemClock.uptimeMillis();int hold=ViewConfiguration.getLongPressTimeout()+350;
  UiAutomation input=getUiAutomation();
  int dev=KeyCharacterMap.VIRTUAL_KEYBOARD,flags=KeyEvent.FLAG_FROM_SYSTEM,source=InputDevice.SOURCE_DPAD;
  need(input.injectInputEvent(new KeyEvent(down,down,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER,0,0,dev,0,flags,source),true),"D-pad DOWN not injected");
  try{
   SystemClock.sleep(hold);
   log("key_held_ms="+(SystemClock.uptimeMillis()-down)+" android_longpress_timeout_ms="+ViewConfiguration.getLongPressTimeout()+" chosen_while_held="+selectedNames());
  }finally{
   need(input.injectInputEvent(new KeyEvent(down,SystemClock.uptimeMillis(),KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DPAD_CENTER,0,0,dev,0,flags,source),true),"D-pad UP not injected");
  }
  SystemClock.sleep(180);log("genuine_held_dpad_center_sent=true");
 }
 void viewer(String route,String name)throws Exception{
  focusFile(name);key(23);
  await(()->ui(()->!adv.hasWindowFocus()&&!adv.isFinishing())&&dialogText("Закрыть просмотр"),route+" short OK failed to open actual media viewer",2600);
  shot(route+"-short-ok-viewer");key(4);await(()->ui(()->adv.hasWindowFocus()&&!adv.isFinishing()),route+" Back did not restore original file window",5500);
  need(name.equals(selectedRow()),route+" viewer Back lost original selected row");selected(route+"-after-viewer-back");log(route+"_short_ok_opens_once_and_back_keeps_row=true");
 }
 void exercise(String route,String first,String second,boolean confirm)throws Exception{
  focusFile(first);longOk();selected(route+"-long-first",first);shot(route+"-selected-one");
  focusFile(second);key(23);selected(route+"-short-second",first,second);shot(route+"-selected-two");
  key(4);await(()->selectedNames().isEmpty(),route+" Back did not clear selection",4500);selected(route+"-cleared");
  need(second.equals(selectedRow()),route+" Back lost D-pad selected file");
  viewer(route,first);
  if(confirm){
   focusFile(first);longOk();selected(route+"-confirmation-selection",first);
   select(adv,()->ctl("removeSelected"),"actual existing selection action");
   await(()->dialogText("Переместить в корзину?")||dialogText("Удалить навсегда?"),"Selection confirmation did not open",5000);
   shot(route+"-existing-confirmation");key(4);await(()->ui(()->adv.hasWindowFocus()&&!adv.isFinishing()),"Cancel did not restore file window",5500);
   need(selectedNames().isEmpty(),"Canceled action did not return to normal selection state");
   log("existing_selection_action_confirmed_then_cancelled=true");
  }
  log(route+"_long_press_multiselect_back=true");
 }
 void scenario()throws Exception{
  need(ctx.getPackageName().equals("pro.veor.notes.selectiontvqa")&&Build.VERSION.SDK_INT==28&&(ctx.getResources().getConfiguration().uiMode&15)==4,"Disposable Android TV9 fixture only");
  SpaceHub hub=SpaceHub.get(ctx);need(hub.code().isEmpty(),"Local-only initial fixture required");
  ActivityMonitor space=addMonitor(SpaceActivity.class.getName(),null,false);
  main=(MainActivity)startActivitySync(new Intent(ctx,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
  Activity first=waitForMonitorWithTimeout(space,10000);removeMonitor(space);
  need(first instanceof SpaceActivity,"MainActivity did not auto-open Space on real TV");adv=(SpaceActivity)first;host=adv;
  exercise("recent",P,V,true);
  SpaceActivity normal=adv;select(normal,()->normal.getWindow().getDecorView().findViewWithTag("emerald.nav.4"),"Settings nav");
  await(()->ui(()->main.hasWindowFocus()&&!main.isFinishing()&&(Boolean)field(main,"settingsOpen")),"Settings not foreground",7000);host=main;
  ActivityMonitor advanced=addMonitor(SpaceActivity.class.getName(),null,false);
  select(main,()->findText(main.getWindow().getDecorView(),"Файлы и папки"),"actual Settings file row");
  Activity opened=waitForMonitorWithTimeout(advanced,10000);removeMonitor(advanced);
  need(opened instanceof SpaceActivity&&opened.getIntent().getBooleanExtra(SpaceActivity.ADVANCED,false),"Not actual advanced Space route");adv=(SpaceActivity)opened;host=adv;
  await(()->visible("all"),"Advanced controls unavailable",7000);
  select(adv,()->ctl("all"),"all files");await(()->ui(()->(Boolean)field(adv,"allFiles")),"All files list not selected",5000);
  exercise("advanced-list",P,V,false);
  homeAgain();categoryTile(SpaceUiCatalog.PHOTO);await(()->visible("mode"),"Media mode control unavailable",5000);
  if(!ui(()->(Boolean)field(adv,"showGrid")))select(adv,()->ctl("mode"),"gallery toggle");
  await(()->ui(()->(Boolean)field(adv,"tiled")),"Native media gallery not active",6000);
  exercise("photo-gallery",P,"TvAdvPhotoB.jpg",false);
  need(hub.code().isEmpty(),"Unexpected network pairing");log("selection_complete=true");
 }
 @Override public void onCreate(Bundle args){super.onCreate(args);start();}
 @Override public void onStart(){Bundle b=new Bundle();try{ctx=getTargetContext();proof=new File(ctx.getExternalFilesDir(null),"selection-proof");proof.mkdirs();scenario();b.putString("result","PASS TV longpress selection fixture");finish(Activity.RESULT_OK,b);}catch(Throwable e){try{log("failure="+e.getClass().getSimpleName()+" "+e.getMessage());shot("failure");}catch(Exception ignored){}b.putString("result","FAIL "+e.getClass().getSimpleName());b.putString("assertion",String.valueOf(e.getMessage()));if(e.getStackTrace().length>0)b.putString("where",e.getStackTrace()[0].toString());finish(Activity.RESULT_CANCELED,b);}}
}
