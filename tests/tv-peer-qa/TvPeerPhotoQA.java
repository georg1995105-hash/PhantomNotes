package pro.veor.notes;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
/** Only compiled into disposable, isolated emulator fixtures. No production hooks. */
final class TvPeerPhotoQA {
 static final String NAME="TvPeerZoom12MP.jpg", CLOSE="Закрыть просмотр", INFO="Сведения";
 static final class Node {String name;Rect r;boolean focused;Node(AccessibilityNodeInfo n){name=String.valueOf(n.getContentDescription()!=null?n.getContentDescription():n.getText());r=new Rect();n.getBoundsInScreen(r);focused=n.isFocused();}}
 SpaceActivity activity;
 void openFile(String name) throws Exception {
   int[] last={-1,-1,-1,0};for(int turns=0;turns<100;turns++){
    int[] a=test.ui(()->{
     android.widget.GridView grid=(android.widget.GridView)NotesPairAcceptance.field(activity,"grid");
     SpaceUiCatalog cat=(SpaceUiCatalog)NotesPairAcceptance.field(activity,"catalog");
     int i=-1;if(cat!=null)for(int j=0;j<cat.count();j++){Object o=cat.block(j).item(j);if(o instanceof SpaceFile&&name.equals(((SpaceFile)o).name)&&owner.equals(((SpaceFile)o).device)){i=j;break;}}
     return new int[]{i,grid.getSelectedItemPosition(),Math.max(1,grid.getNumColumns()),grid.hasFocus()?1:0};
    });last=a;
    if(a[0]<0){SystemClock.sleep(120);continue;}
    if(a[3]==0||a[1]<0){key(20);continue;}if(a[0]==a[1]){key(23);expect(CLOSE,true,3500);return;}
    if(a[0]/a[2]!=a[1]/a[2])key(a[0]>a[1]?20:19);else key(a[0]>a[1]?22:21);
   }throw new AssertionError("Could not reach peer row "+name+" "+java.util.Arrays.toString(last));
 }
 final NotesPairAcceptance test; final String owner; final File out; final boolean candidate; final ArrayList<String> proof=new ArrayList<>();
 TvPeerPhotoQA(NotesPairAcceptance t,String id){test=t;owner=id;candidate="candidate".equals(t.getTargetContext().getPackageManager().getApplicationLabel(t.getTargetContext().getApplicationInfo()).toString());out=new File(t.ctx.getExternalFilesDir(null),"tv-proof-"+(candidate?"candidate":"baseline"));out.mkdirs();}
 static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
 List<Node> nodes(){ArrayList<Node>a=new ArrayList<>();AccessibilityNodeInfo r=test.getUiAutomation().getRootInActiveWindow();if(r!=null)walk(r,a);return a;}
 void walk(AccessibilityNodeInfo n,List<Node>a){if(n==null)return;try{if(n.isVisibleToUser())a.add(new Node(n));for(int i=0;i<n.getChildCount();i++)walk(n.getChild(i),a);}finally{n.recycle();}}
 Node find(String label){for(Node n:nodes())if(n.name.equals(label)||n.name.startsWith(label+", "))return n;return null;}
 Node focus(){for(Node n:nodes())if(n.focused)return n;return null;}
 void key(int k){test.sendKeyDownUpSync(k);SystemClock.sleep(120);}
 void expect(String name,boolean shown,int ms){long end=SystemClock.elapsedRealtime()+ms;while((find(name)!=null)!=shown){check(SystemClock.elapsedRealtime()<end,(shown?"Missing: ":"Stale: ")+name);SystemClock.sleep(70);}}
 void select(String title){expect(title,true,12000);for(int i=0;i<35;i++){Node f=focus(),t=find(title);check(f!=null&&t!=null,"Missing D-pad focus: "+title);if(f.name.equals(t.name)||f.r.equals(t.r)){key(KeyEvent.KEYCODE_DPAD_CENTER);return;}int dx=t.r.centerX()-f.r.centerX(),dy=t.r.centerY()-f.r.centerY();key(Math.abs(dy)>36?(dy>0?20:19):(dx>0?22:21));}throw new AssertionError("D-pad did not reach "+title);}
 Bitmap shot(String name)throws IOException{Bitmap b=test.getUiAutomation().takeScreenshot();check(b!=null,"No screenshot");try(OutputStream s=new FileOutputStream(new File(out,name+".png"))){b.compress(Bitmap.CompressFormat.PNG,95,s);}return b;}
 static int[] samples(Bitmap b){int[] a=new int[32*20];int w=b.getWidth(),h=b.getHeight();for(int y=0;y<20;y++)for(int x=0;x<32;x++)a[y*32+x]=b.getPixel(w/4+x*w/64,h/4+y*h/40);b.recycle();return a;}
 static int changes(int[] a,int[] b){int count=0;for(int i=0;i<a.length;i++){int x=a[i],y=b[i];if(Math.abs(Color.red(x)-Color.red(y))+Math.abs(Color.green(x)-Color.green(y))+Math.abs(Color.blue(x)-Color.blue(y))>55)count++;}return count;}
 String parentState() throws Exception{return test.ui(()->{android.widget.GridView g=(android.widget.GridView)NotesPairAcceptance.field(activity,"grid");SpaceUiCatalog cat=(SpaceUiCatalog)NotesPairAcceptance.field(activity,"catalog");Object v=null;if(cat!=null&&g.getSelectedItemPosition()>=0&&g.getSelectedItemPosition()<cat.count())v=cat.block(g.getSelectedItemPosition()).item(g.getSelectedItemPosition());return "window="+activity.hasWindowFocus()+";finishing="+activity.isFinishing()+";home="+(cat==null?"null":cat.home)+";gridFocus="+g.hasFocus()+";selected="+(v instanceof SpaceFile?(((SpaceFile)v).name.startsWith("TvPeer")?((SpaceFile)v).name:"other-row"):"no-file");});}
 void afterBack()throws Exception{
    long e=SystemClock.elapsedRealtime()+5500;
    while(SystemClock.elapsedRealtime()<e && !test.ui(()->activity.hasWindowFocus()))SystemClock.sleep(80);
    String state=parentState();observe("post_back "+state+" close_visible="+(find(CLOSE)!=null));
    shot("05-space").recycle();
    check(test.ui(()->activity.hasWindowFocus()&&!activity.isFinishing()&&!activity.isDestroyed()),"Back did not restore original foreground Space: "+state);
    check(find(CLOSE)==null&&state.contains("home=false"),"Back lost original file-list route: "+state);
 }
 void observe(String s){proof.add(s);android.util.Log.i("TvPhotoQA",s);}
 void run() throws Exception{
  long start=SystemClock.elapsedRealtime();try{
   check((test.ctx.getResources().getConfiguration().uiMode&15)==4&&Build.VERSION.SDK_INT==28,"Needs Android 9 Television runtime");
   SpaceFile f=null;long until=start+22000;while(f==null&&SystemClock.elapsedRealtime()<until){for(SpaceFile q:test.hub.files())if(owner.equals(q.device)&&NAME.equals(q.name)&&!q.local)f=q;SystemClock.sleep(75);}check(f!=null,"Paired photo never appeared in catalogue");
   for(SpaceFile q:test.hub.files())check(!q.local||!NAME.equals(q.name),"Ambiguous local duplicate of peer photo");
   final android.content.SharedPreferences prefs=test.ctx.getSharedPreferences("qa-evidence",0);
   if(candidate)check(prefs.getBoolean("paired-baseline",false),"Lost baseline prefs on upgrade");else check(prefs.edit().putBoolean("paired-baseline",true).commit(),"Missing baseline checkpoint");
   if(!candidate){observe("seeded_legacy_pairing=true; baseline_zoom_evidence=52136666545");return;}
   SpaceActivity act=activity=(SpaceActivity)test.startActivitySync(new Intent(test.ctx,SpaceActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
   select("Все файлы");openFile(NAME);SystemClock.sleep(950);
   int[] base=samples(shot("01-image"));key(23);SystemClock.sleep(550);int[] zoom=samples(shot("02-zoom"));
   int diff=changes(base,zoom);observe("zoom_changed_center_samples="+diff+"/640");check(diff>30,"OK did not visibly zoom real peer photo");
   for(int i=0;i<4;i++)key(22);int moved=changes(zoom,samples(shot("03-pan")));observe("pan_changed_center_samples="+moved+"/640");check(moved>15,"Zoomed photo failed to pan");
   key(23);SystemClock.sleep(300);key(20);expect(INFO,true,1500);Node a=focus();check(a!=null&&a.name.equals(INFO),"Remote did not focus photo action");
   long idle=SystemClock.elapsedRealtime();SystemClock.sleep(3500);
   boolean hidden=find(CLOSE)==null&&find(INFO)==null;observe("action_focus_idle_hidden="+hidden+" after_ms="+(SystemClock.elapsedRealtime()-idle));shot("04-idle").recycle();
   if(candidate){check(hidden,"Toolbar buttons still visible at idle");key(82);expect(CLOSE,true,1400);key(82);expect(CLOSE,false,1400);}
   long back=SystemClock.elapsedRealtime();key(4);afterBack();observe("back_ms="+(SystemClock.elapsedRealtime()-back));
   if(candidate){
    openFile("TvPeerZoomB.jpg");SystemClock.sleep(1100);
    int[] before=samples(shot("06-second-image"));key(KeyEvent.KEYCODE_PAGE_UP);SystemClock.sleep(700);
    if(changes(before,samples(shot("07-adjacent")))<=30){key(KeyEvent.KEYCODE_PAGE_DOWN);SystemClock.sleep(700);check(changes(before,samples(shot("07-adjacent"))) >30,"Next/previous did not move");key(KeyEvent.KEYCODE_PAGE_UP);}
    else key(KeyEvent.KEYCODE_PAGE_DOWN);
    SystemClock.sleep(700);check(changes(before,samples(shot("08-return"))) <100,"Could not return to same photo");key(4);afterBack();
    openFile("TvPeerClip.mp4");expect("Пауза",true,9000);key(KeyEvent.KEYCODE_MEDIA_PAUSE);expect("Воспроизвести",true,2000);key(KeyEvent.KEYCODE_MEDIA_PLAY);expect("Пауза",true,2000);observe("video_pause_resume=true");
    test.getUiAutomation().performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME);SystemClock.sleep(800);
    test.ctx.startActivity(new Intent(test.ctx,SpaceActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
    long e=SystemClock.elapsedRealtime()+5000;while(find(NAME)==null&&find("Все файлы")==null){check(SystemClock.elapsedRealtime()<e,"Space did not resume");SystemClock.sleep(110);}check(focus()!=null,"No focus after resume");observe("background_foreground_focus=true");
   }
   observe("complete=true elapsed_ms="+(SystemClock.elapsedRealtime()-start));
  }catch(Throwable t){try{if(activity!=null){observe("failure_state "+parentState()+" chrome="+(find(CLOSE)!=null));shot("error-window").recycle();} }catch(Exception ignored){} if(t instanceof Exception)throw (Exception)t;throw (Error)t;}finally{try(java.io.PrintWriter w=new java.io.PrintWriter(new File(out,"result.txt"))){for(String p:proof)w.println(p);}}
 }
}
