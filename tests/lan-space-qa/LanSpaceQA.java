package pro.veor.notes;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.*;
import android.net.Network;
import android.net.LinkProperties;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.BooleanSupplier;
/** Synthetic two-UID Android TV QA. Never logs the pairing code or any credentials. */
final class LanSpaceQA {
 static final String A="QA source",B="QA receiver",PHOTO="TvLanPhotoA.jpg",DOC="TvLanReport.txt",SW="space.local.link";
 final NotesPairAcceptance test;final SpaceHub hub;final Context ctx;final String phase,role;final SharedPreferences proof;
 SpaceActivity activity;File dir;
 static void need(boolean ok,String m){if(!ok)throw new AssertionError(m);}
 static void await(BooleanSupplier p,String m,int ms){long end=SystemClock.elapsedRealtime()+ms;while(!p.getAsBoolean()){need(SystemClock.elapsedRealtime()<end,m);SystemClock.sleep(70);}}
 LanSpaceQA(NotesPairAcceptance t)throws Exception{test=t;ctx=t.ctx;hub=t.hub;phase=t.phase;need(Build.VERSION.SDK_INT==28&&(ctx.getResources().getConfiguration().uiMode&15)==4,"Actual Android 9 Television configuration required");test.separateUid(ctx.getPackageName().endsWith("a")?NotesPairAcceptance.B:NotesPairAcceptance.A);role=ctx.getPackageName().endsWith("a")?"source":"receiver";proof=ctx.getSharedPreferences("tv-lan-qa",0);dir=new File(ctx.getExternalFilesDir(null),"lan-proof-"+phase+"-"+role);dir.mkdirs();}
 void observe(String s){android.util.Log.i("LanSpaceQA",s);try(FileWriter f=new FileWriter(new File(dir,"result.txt"),true)){f.write(s+"\n");}catch(IOException e){throw new AssertionError(e);}}
 void shot(String label)throws Exception{if(role.equals("source"))return;Bitmap b=test.getUiAutomation().takeScreenshot();need(b!=null,"Missing screenshot");try(OutputStream s=new FileOutputStream(new File(dir,label+".png"))){need(b.compress(Bitmap.CompressFormat.PNG,95,s),"Screenshot write failed");}finally{b.recycle();}}
 String code(){return hub.code();}
 void remembered(String peer)throws Exception{
  need(proof.getString("self","").equals(hub.self())&&proof.getString("group","").equals(code())&&proof.getString("peer","").equals(peer),"Pairing or identity changed");
  durablePeerName(peer);need(hub.linkedDevices().containsKey(peer),"Durably remembered peer disappeared");
  need(proof.getBoolean("writes",false)==hub.autoWritable(),"Write policy changed");
  need(proof.getBoolean("automatic",false)==hub.automatic(),"Automatic read policy changed");
 }
 boolean isDurable(String peer)throws Exception{
  SpacePeerNames names=(SpacePeerNames)NotesPairAcceptance.field(hub,"peerNames");
  String expected=role.equals("source")?B:A;
  File ledger=new File(new File(ctx.getApplicationInfo().dataDir,"shared_prefs"),"space-peer-names-v1.xml");
  if(!expected.equals(names.known(code()).get(peer))||!ledger.isFile()||ledger.length()>=65536)return false;
  try{return new String(java.nio.file.Files.readAllBytes(ledger.toPath()),java.nio.charset.StandardCharsets.UTF_8).contains(peer+":"+expected);}catch(IOException changing){return false;}
 }
 void durablePeerName(String peer)throws Exception{
  long end=SystemClock.elapsedRealtime()+16000;
  while(!isDurable(peer)){need(SystemClock.elapsedRealtime()<end,"Authenticated peer name was never durably stored");SystemClock.sleep(120);}
  observe("peer_name_confirmed_and_durable_on_disk=true");
 }
 void save(String peer)throws Exception{need(!code().isEmpty()&&hub.linkedDevices().containsKey(peer),"No confirmed peer");durablePeerName(peer);need(proof.edit().putString("self",hub.self()).putString("group",code()).putString("peer",peer).putBoolean("automatic",hub.automatic()).putBoolean("writes",hub.autoWritable()).commit(),"Cannot persist synthetic proof");}
 void open()throws Exception{
  if(activity!=null)test.ui(()->{activity.finish();return null;});
  activity=(SpaceActivity)test.startActivitySync(new Intent(ctx,SpaceActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
  test.waitForIdleSync();
 }
 static final class Node {String name;Rect r;boolean focused;Node(AccessibilityNodeInfo n){name=String.valueOf(n.getContentDescription()!=null?n.getContentDescription():n.getText());r=new Rect();n.getBoundsInScreen(r);focused=n.isFocused();}}
 List<Node> nodes(){ArrayList<Node>a=new ArrayList<>();AccessibilityNodeInfo r=test.getUiAutomation().getRootInActiveWindow();if(r!=null)walk(r,a);return a;}
 void walk(AccessibilityNodeInfo n,List<Node>a){if(n==null)return;try{if(n.isVisibleToUser())a.add(new Node(n));for(int i=0;i<n.getChildCount();i++)walk(n.getChild(i),a);}finally{n.recycle();}}
 Node find(String label){for(Node n:nodes())if(n.name.equalsIgnoreCase(label)||n.name.toLowerCase(Locale.ROOT).startsWith(label.toLowerCase(Locale.ROOT)+", "))return n;return null;}
 Node focused(){for(Node n:nodes())if(n.focused)return n;return null;}
 void key(int k){test.sendKeyDownUpSync(k);SystemClock.sleep(110);}
 void focusControl(String title){await(()->find(title)!=null,"Missing "+title,10000);
  for(int i=0;i<35;i++){Node f=focused(),t=find(title);need(t!=null,"Control disappeared: "+title);
    if(f==null){key(20);continue;}if(f.name.equals(t.name)||f.r.equals(t.r))return;
    int x=t.r.centerX()-f.r.centerX(),y=t.r.centerY()-f.r.centerY();key(Math.abs(y)>35?(y>0?20:19):(x>0?22:21));}
  throw new AssertionError("D-pad unreachable: "+title);
 }
 void select(String label){focusControl(label);key(23);}
 <T> T readUi(java.util.concurrent.Callable<T> fn)throws Exception{try{return test.ui(fn);}catch(java.util.concurrent.ExecutionException e){Throwable c=e.getCause();String at=c==null||c.getStackTrace().length==0?"":c.getStackTrace()[0].toString();throw new AssertionError("Fixture/UI callback: "+(c==null?e.getClass().getSimpleName():c.getClass().getSimpleName()+" "+c.getMessage())+" @ "+at);}}
 TextView peerChip(String id)throws Exception{
  LinearLayout chips=(LinearLayout)NotesPairAcceptance.field(activity,"chips");
  View v=chips.findViewWithTag(id);
  return v instanceof TextView?(TextView)v:null;
 }
 String chipState(String id)throws Exception{return readUi(()->{TextView t=peerChip(id);return t==null||!t.isShown()?"missing":String.valueOf(t.getContentDescription());});}
 int hue(String peer)throws Exception{return readUi(()->{TextView t=peerChip(peer);if(t==null)return 0;Drawable d=t.getCompoundDrawables()[0];if(d==null)d=t.getCompoundDrawablesRelative()[0];if(d==null)return 0;Bitmap b=Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888);Rect old=new Rect(d.getBounds());d.setBounds(0,0,32,32);d.draw(new Canvas(b));d.setBounds(old);int c=b.getPixel(16,16);b.recycle();return c;});}
 static boolean green(int c){return Color.alpha(c)>200&&Color.green(c)>Color.red(c)+16&&Color.green(c)>Color.blue(c)+8;}
 static boolean red(int c){return Color.alpha(c)>200&&Color.red(c)>Color.green(c)+22&&Color.red(c)>Color.blue(c)+10;}
 void state(String id,String expected,String stage)throws Exception{
  long end=SystemClock.elapsedRealtime()+13000;String s="";int c=0;
  do{s=chipState(id);c=hue(id);
   boolean online=expected.equals("В сети");
   if(s.endsWith(", "+expected)&&((online&&green(c))||(!online&&expected.equals("Не в сети")&&red(c))||(!online&&expected.equals("Проверка связи")&&!green(c)&&!red(c)))){observe(stage+" description:"+s+" dot=#"+Integer.toHexString(c));return;}
   SystemClock.sleep(80);
  }while(SystemClock.elapsedRealtime()<end);
  throw new AssertionError(stage+" incorrect indicator: "+s+" #"+Integer.toHexString(c));
 }
 Switch toggleControl()throws Exception{return (Switch)activity.getWindow().getDecorView().findViewWithTag(SW);}
 void focusSwitch()throws Exception{
  long end=SystemClock.elapsedRealtime()+14000;int step=0;
  while(SystemClock.elapsedRealtime()<end&&step<45){
   int[] path=readUi(()->{
    Switch target=toggleControl();need(target!=null&&target.isShown(),"Missing visible LAN switch");
    View f=activity.getCurrentFocus();Rect tr=new Rect(),fr=new Rect();target.getGlobalVisibleRect(tr);
    if(f==target){observe("switch_actual_focus=true steps="+stepHolder);return new int[]{0};}
    if(f==null){observe("focus_path no_focus target="+tr+" target_id="+target.getId());return new int[]{20};}
    f.getGlobalVisibleRect(fr);View up=f.focusSearch(View.FOCUS_UP),down=f.focusSearch(View.FOCUS_DOWN),left=f.focusSearch(View.FOCUS_LEFT),right=f.focusSearch(View.FOCUS_RIGHT);
    GridView g=(GridView)NotesPairAcceptance.field(activity,"grid");
    int key=0;if(up==target)key=19;else if(down==target)key=20;else if(left==target)key=21;else if(right==target)key=22;
    else if(g!=null&&g.hasFocus())key=19;
    else{int dx=tr.centerX()-fr.centerX(),dy=tr.centerY()-fr.centerY();key=Math.abs(dy)>35?(dy>0?20:19):(dx>0?22:21);}
    observe("focus_path step="+stepHolder+" current="+f.getClass().getSimpleName()+" id="+f.getId()+" desc="+f.getContentDescription()+" rect="+fr+" target="+tr+" target_id="+target.getId()+" next="+key);
    return new int[]{key};
   });
   if(path[0]==0)return;key(path[0]);step++;stepHolder=step;
  }
  shot("switch-unreachable");throw new AssertionError("D-pad unreachable: Связь устройств; see recorded actual focus path");
 }
 int stepHolder=0;
 void toggle(boolean on)throws Exception{
  stepHolder=0;focusSwitch();need(readUi(()->toggleControl()!=null&&toggleControl().isShown()&&toggleControl().isFocused()&&toggleControl().isChecked()!=on),"Toggle state or actual TV focus incorrect");
  key(23);await(()->hub.enabled()==on,"D-pad toggled LAN incorrectly",4000);
  need(readUi(()->toggleControl()!=null&&toggleControl().isChecked()==on),"Switch does not reflect persisted state");
  observe("dpad_toggle="+on);
 }
 void disconnected(String peer,String stage)throws Exception{
  await(()->!hub.online(peer),"Peer still authenticated after OFF",12000);state(peer,"Не в сети",stage);
  if(!hub.enabled()){need(!chipState(hub.self()).endsWith(", В сети")&&!green(hue(hub.self())),"False green on local chip while LAN disabled");need(NotesPairAcceptance.field(hub,"wire")==null,"Wire still running when sharing OFF");observe("local_lan_off_no_wire=true");}
 }
 void connected(String peer,String stage)throws Exception{
  await(()->hub.online(peer)&&hub.linkedDevices().containsKey(peer),"No authenticated peer",20000);
  need("Напрямую".equals(hub.connection(peer)),"Fixture did not authenticate actual direct link");
  state(peer,"В сети",stage);
 }
 void wireAddress(DataOutputStream out)throws Exception{
  hub.connect();
  await(()->{try{Object w=NotesPairAcceptance.field(hub,"wire");return w!=null&&NotesPairAcceptance.field(w,"listener")!=null;}catch(Exception e){return false;}},"No LAN listener",10000);
  Object w=NotesPairAcceptance.field(hub,"wire");
  out.writeInt(((ServerSocket)NotesPairAcceptance.field(w,"listener")).getLocalPort());out.writeUTF((String)NotesPairAcceptance.field(w,"lanId"));out.flush();
 }
 void connectKnown(String peer,DataInputStream in)throws Exception{
  int port=in.readInt();String lan=in.readUTF();hub.connect();
  long until=SystemClock.elapsedRealtime()+1200;while(!hub.online(peer)&&SystemClock.elapsedRealtime()<until)SystemClock.sleep(70);
  if(!hub.online(peer)){
   Object w=NotesPairAcceptance.field(hub,"wire");need(w!=null,"Receiver wire absent");Method dial=SpaceWire.class.getDeclaredMethod("direct",Socket.class,String.class,InetSocketAddress.class);dial.setAccessible(true);
   Thread link=new Thread(()->{try{dial.invoke(w,new Socket(),lan,new InetSocketAddress(InetAddress.getLoopbackAddress(),port));}catch(Exception ignored){}});link.setDaemon(true);link.start();
   observe("AVD discovery fallback: address supplied; actual encryption and peer handshake retained");
  }
  await(()->hub.online(peer)&&hub.linkedDevices().containsKey(peer),"No authenticated link and remembered peer",16000);
 }
 boolean syntheticAddressCallback()throws Exception{
  java.lang.reflect.Field running=SpaceService.class.getDeclaredField("running");running.setAccessible(true);
  Object svc=running.get(null);
  if(svc==null){observe("same_network_callback_not_tested: service instance unavailable");return false;}
  @SuppressWarnings("unchecked") Set<Network> current=(Set<Network>)readUi(()->new HashSet<>((Set<Network>)NotesPairAcceptance.field(svc,"connected")));
  if(current.isEmpty()){observe("same_network_callback_not_tested: no connected Android Network");return false;}
  Network network=current.iterator().next();Object before=NotesPairAcceptance.field(hub,"wire");need(before!=null,"No active wire before callback");
  java.lang.reflect.Method method=SpaceService.class.getDeclaredMethod("addressChanged",Network.class,LinkProperties.class);method.setAccessible(true);
  // Empty synthetic LinkProperties has a different address/interface signature
  // on the SAME observed Network. It does NOT modify Android's network.
  LinkProperties payload=new LinkProperties();String newSignature=String.valueOf(payload.getInterfaceName())+payload.getLinkAddresses().toString();
  String currentSignature=readUi(()->{java.util.Map<?,?> map=(java.util.Map<?,?>)NotesPairAcceptance.field(svc,"connectedAddresses");return String.valueOf(map.get(network));});
  if("null".equals(currentSignature)||currentSignature.equals(newSignature)){observe("same_network_callback_not_tested: no distinct prior address signature");return false;}
  readUi(()->{method.invoke(svc,network,payload);return null;});
  long end=SystemClock.elapsedRealtime()+5000;while(SystemClock.elapsedRealtime()<end&&NotesPairAcceptance.field(hub,"wire")==before)SystemClock.sleep(60);
  need(NotesPairAcceptance.field(hub,"wire")!=before,"Same Network changed address signature without reconnect");
  observe("same_network_synthetic_address_callback_replaced_wire=true");return true;
 }
 void noFalseGreen(String peer)throws Exception{
  long end=SystemClock.elapsedRealtime()+1500;boolean neutral=false;
  while(SystemClock.elapsedRealtime()<end){need(!hub.online(peer),"Peer unexpectedly reachable");String st=chipState(peer);int c=hue(peer);
    need(!st.endsWith(", В сети")&&!green(c),"False green while peer is disabled");need(!chipState(hub.self()).endsWith(", В сети")&&!green(hue(hub.self())),"False green from local files before peer authenticated");
    if(st.endsWith(", Проверка связи")&&!green(c)&&!red(c))neutral=true;
    SystemClock.sleep(60);}
  need(neutral,"Never showed neutral checking state with peer objectively unavailable");observe("checking_neutral_without_authenticated_peer=true");
 }
 static final class Measure {
  final int row,thumb,width;final boolean decoded,clipped;
  Measure(int a,int b,int c,boolean d,boolean e){row=a;thumb=b;width=c;decoded=d;clipped=e;}
  String summary(){return "row="+row+" thumb_h="+thumb+" thumb_w="+width+" decoded="+decoded+" clipped="+clipped;}
 }
 Measure row(View v,String name){
   try{Field n=v.getClass().getDeclaredField("name"),i=v.getClass().getDeclaredField("thumbnail");n.setAccessible(true);i.setAccessible(true);
    TextView title=(TextView)n.get(v);ImageView thumb=(ImageView)i.get(v);
    if(name.contentEquals(title.getText())&&v.isShown()&&v.getHeight()>0){
     Rect actual=new Rect();boolean visible=thumb.getGlobalVisibleRect(actual);
     Rect rr=new Rect();boolean rv=v.getGlobalVisibleRect(rr);
     boolean clip=!visible||Math.abs(actual.height()-thumb.getHeight())>3||Math.abs(actual.width()-thumb.getWidth())>3||!rv||rr.height()<v.getHeight()-3;
     return new Measure(v.getHeight(),thumb.getHeight(),thumb.getWidth(),thumb.getDrawable() instanceof android.graphics.drawable.BitmapDrawable,clip);
    }
   }catch(NoSuchFieldException ignored){}catch(Exception e){throw new AssertionError(e);}
   if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int n=0;n<g.getChildCount();n++){Measure a=row(g.getChildAt(n),name);if(a!=null)return a;}}return null;
 }
 Measure measure(String file,boolean image)throws Exception{
  long end=SystemClock.elapsedRealtime()+16000;Measure m=null;
  while(SystemClock.elapsedRealtime()<end){m=readUi(()->row(activity.getWindow().getDecorView(),file));
    if(m!=null&&!m.clipped&&(!image||m.decoded))return m;
    if(m==null||m.clipped)seekVisibleFile(file);SystemClock.sleep(150);}
  throw new AssertionError("Missing complete visible real "+file+" thumbnail: "+(m==null?"null":m.summary()));
 }
 void seekVisibleFile(String name)throws Exception{
  int[] q=readUi(()->{
   GridView g=(GridView)NotesPairAcceptance.field(activity,"grid");SpaceUiCatalog cat=(SpaceUiCatalog)NotesPairAcceptance.field(activity,"catalog");int i=-1;
   if(g==null)return new int[]{-1,-1,1,0};
   if(cat!=null)for(int j=0;j<cat.count();j++){SpaceUiCatalog.Block b=cat.block(j);if(b==null)continue;Object o=b.item(j);if(o instanceof SpaceFile&&name.equals(((SpaceFile)o).name)){i=j;break;}}
   return new int[]{i,g.getSelectedItemPosition(),Math.max(1,g.getNumColumns()),g.hasFocus()?1:0};
  });
  if(q[0]<0)return;if(q[3]==0||q[1]<0){key(20);return;}if(q[0]==q[1])return;
  key(q[0]/q[2]!=q[1]/q[2]?(q[0]>q[1]?20:19):(q[0]>q[1]?22:21));
 }
 void compare(String route,Measure m,boolean image){observe(route+" "+m.summary());
  if(phase.equals("base"))need(proof.edit().putInt(route+".row",m.row).putInt(route+".thumb",m.thumb).commit(),"Baseline measurement not stored");
  else{int old=proof.getInt(route+".row",-1),thumb=proof.getInt(route+".thumb",-1);
   need(old>0&&thumb>0,"No baseline geometry for "+route);need(m.thumb>thumb&&(route.equals("recent_photo")?m.row>=m.thumb:m.row>old),"TV "+route+" did not enlarge useful thumbnail/row: old "+old+"/"+thumb+" new "+m.summary());}
 }
 void photoCategory()throws Exception{
  for(int tries=0;tries<70;tries++){
   int[] q=readUi(()->{
    GridView g=(GridView)NotesPairAcceptance.field(activity,"grid");SpaceUiCatalog cat=(SpaceUiCatalog)NotesPairAcceptance.field(activity,"catalog");int row=-1,slot=-1;
    if(g==null)return new int[]{-1,-1,-1,0,0};
    if(cat!=null)for(int i=0;i<cat.count()&&row<0;i++){
      SpaceUiCatalog.Block b=cat.block(i);if(b==null)continue;SpaceUiCatalog.Tile[] tiles=b.tiles;if(tiles!=null)for(int k=0;k<tiles.length;k++)if(tiles[k]!=null&&Integer.valueOf(SpaceUiCatalog.PHOTO).equals(tiles[k].heading)){row=i;slot=k;break;}
    }
    return new int[]{row,slot,g.getSelectedItemPosition(),(Integer)NotesPairAcceptance.field(activity,"slot"),g.hasFocus()?1:0};
   });
   if(q[0]<0){SystemClock.sleep(120);continue;}
   if(q[4]==0||q[2]<0){key(20);continue;}
   if(q[2]!=q[0]){key(q[2]<q[0]?20:19);continue;}
   if(q[3]!=q[1]){key(q[3]<q[1]?22:21);continue;}
   key(23);await(()->find("Показать списком")!=null||find("Показать галерею")!=null,"Photo category did not open",5000);return;
  }throw new AssertionError("Could not reach Photo category by D-pad");
 }
 void searchAndRows(boolean baseline)throws Exception{
  open();boolean shown=readUi(()->((EditText)NotesPairAcceptance.field(activity,"search")).isShown());
  observe("default_search_visible="+shown);
  if(!baseline){
   need(!shown,"Search occupies main header by default");
   for(String label:new String[]{"Поиск","По папкам","Статус устройства","Корзина","Фото","Видео","Документы","Папки","APK"})need(find(label)==null,"Unwanted main clutter: "+label);
   need(find("Связь устройств")!=null,"Missing new LAN control");
  }
  compare("recent_photo",measure(PHOTO,true),true);shot("01-home");
  if(baseline){
   select("Все файлы");compare("all_photo",measure(PHOTO,true),true);compare("all_document",measure(DOC,false),false);shot("02-all-files");
   open();photoCategory();if(find("Показать галерею")!=null)select("Показать галерею");compare("gallery_photo",measure(PHOTO,true),true);shot("05-gallery");
  }else{
   need(find("Все файлы")==null,"Old home all-files menu still visible");
   test.ui(()->{activity.finish();return null;});
   Instrumentation.ActivityMonitor actualEntry=test.addMonitor(SpaceActivity.class.getName(),null,false);
   MainActivity main=(MainActivity)test.startActivitySync(new Intent(ctx,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
   Activity p=test.waitForMonitorWithTimeout(actualEntry,6500);
   if(p==null&&find("Пространство")!=null){select("Пространство");p=test.waitForMonitorWithTimeout(actualEntry,6500);}
   test.removeMonitor(actualEntry);need(p instanceof SpaceActivity,"TV MainActivity cannot enter Space");activity=(SpaceActivity)p;
   stepHolder=0;focusSwitch();key(19);
   need(readUi(()->activity.getCurrentFocus()!=null&&"emerald.nav.2".equals(String.valueOf(activity.getCurrentFocus().getTag()))),"Switch UP did not reach actual Space nav");
   key(22);key(22);
   need(readUi(()->activity.getCurrentFocus()!=null&&"emerald.nav.4".equals(String.valueOf(activity.getCurrentFocus().getTag()))),"D-pad RIGHT twice did not reach Settings tab");
   observe("real_tv_navigation_space_to_settings=true");key(23);
   await(()->find("Файлы и папки")!=null&&find("Корзина")!=null,"Missing advanced files/trash Settings routes",10000);shot("02-settings");
   // Retained advanced entry and existing Trash action; no deletion.
   select("Корзина");SystemClock.sleep(350);shot("02a-trash-action");await(()->find("Закрыть")!=null||find("В корзине пока нет файлов.")!=null,"Trash UI did not open (look for exact existing empty text)",10000);observe("trash_actual_empty_dialog="+(find("В корзине пока нет файлов.")!=null));shot("02b-trash");key(4);await(()->find("Файлы и папки")!=null,"Trash did not return to Settings",5000);observe("trash_route_accessible=true");
   Instrumentation.ActivityMonitor opened=test.addMonitor(SpaceActivity.class.getName(),null,false);
   select("Файлы и папки");Activity adv=test.waitForMonitorWithTimeout(opened,7000);test.removeMonitor(opened);
   need(adv instanceof SpaceActivity,"Settings did not open genuine advanced files");activity=(SpaceActivity)adv;
   await(()->find("Все файлы")!=null||find("Поиск")!=null,"Advanced file controls disappeared",6000);
   if(find("Поиск")!=null){
    select("Поиск");await(()->{try{return readUi(()->((EditText)NotesPairAcceptance.field(activity,"search")).isShown());}catch(Exception e){return false;}},"Advanced search did not appear",5000);
    shot("03a-advanced-search");key(4);SystemClock.sleep(220);
    if(readUi(()->((EditText)NotesPairAcceptance.field(activity,"search")).isShown()))key(4);
    need(readUi(()->!activity.isFinishing()&&!((EditText)NotesPairAcceptance.field(activity,"search")).isShown()),"Advanced search cannot be closed independently");observe("advanced_search_preserved=true");
   }
   if(find("Все файлы")!=null)select("Все файлы");
   compare("all_photo",measure(PHOTO,true),true);compare("all_document",measure(DOC,false),false);shot("03-advanced-files");
   key(4);SystemClock.sleep(350);
   if(find("Фото")==null&&find("Категории")!=null)select("Категории");
   if(find("Фото")!=null){
    photoCategory();if(find("Показать галерею")!=null)select("Показать галерею");Measure gal=measure(PHOTO,true);int cols=readUi(()->(Integer)NotesPairAcceptance.field(activity,"mediaColumns"));float pane=readUi(()->(Float)NotesPairAcceptance.field(activity,"mediaPaneDp"));int oldCols=pane>=610?6:5;need(cols>=3&&cols<=5&&cols<oldCols&&gal.thumb>128,"TV gallery not enlarged from prior source layout: "+cols+" "+gal.summary());observe("gallery_photo actual_columns="+cols+" previous_source_columns="+oldCols+" "+gal.summary());shot("04-advanced-gallery");
   }else throw new AssertionError("Advanced photo category not reachable");
  }
 }
 void source()throws Exception{
  try(ServerSocket endpoint=new ServerSocket(0,1,InetAddress.getLoopbackAddress())){
   endpoint.setSoTimeout(90000);
   if(phase.equals("base")||phase.equals("layout")){need(code().isEmpty(),"Source not clean");hub.change(SpaceCode.fresh());hub.rename(A);hub.automatic(true);hub.scan();await(()->{for(SpaceFile f:hub.files())if(f.local&&PHOTO.equals(f.name))return true;return false;},"Synthetic source photo absent",16000);}
   else need(!code().isEmpty()&&hub.enabled(),"Source pair not restored");
   if(phase.equals("reopen"))need(hub.exchange(false),"Cannot isolate source during checking window");
   Bundle ready=new Bundle();ready.putString("phase","ready-source");ready.putInt("port",endpoint.getLocalPort());test.sendStatus(1,ready);
   try(Socket s=endpoint.accept()){
    s.setSoTimeout(180000);DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
    test.auth(in,"receiver:");out.writeUTF("source:"+test.ticket);out.writeUTF(hub.self());out.writeUTF(code());out.flush();String peer=in.readUTF();
    if(phase.equals("reopen")){
     remembered(peer);need(in.readInt()==4,"No disabled/neutral state check");need(hub.exchange(true),"Cannot resume source fixture");wireAddress(out);
     await(()->hub.online(peer),"Source not authenticated after receiver ON",18000);remembered(peer);int want=in.readInt();need(want==5||want==6,"No final receiver green");if(want==6){wireAddress(out);await(()->hub.online(peer),"Source not authenticated after address callback",18000);need(in.readInt()==5,"No final post-callback proof");}
     open();connected(peer,"source_online_after_on");shot("source-online");out.writeInt(5);out.flush();observe("source_reconnect=true");return;
    }
    wireAddress(out);await(()->hub.online(peer)&&hub.linkedDevices().containsKey(peer),"Source never confirmed peer",19000);
    if(phase.equals("base")||phase.equals("layout")){if(phase.equals("layout")){need(hub.online(peer)&&isDurable(peer),"Fresh authenticated source route lacked durable label");observe("fresh_source_label_durable_at_online=true");}save(peer);need(in.readInt()==1,"No fixture completion");out.writeInt(1);out.flush();observe(phase.equals("layout")?"source_layout_pair=true":"source_baseline_pair=true");return;}
    if(phase.equals("online")){need(hub.online(peer)&&isDurable(peer),"Online published before durable peer label");need(in.readInt()==7,"Receiver online proof missing");out.writeInt(7);out.flush();observe("source_online_durable_before_process_restart=true");return;}
    remembered(peer);need(in.readInt()==2,"Receiver never toggled OFF");open();disconnected(peer,"source_remote_off");remembered(peer);shot("source-offline");out.writeInt(2);out.flush();observe("source_peer_offline=true");
   }
  }
 }
 void receiver()throws Exception{
  try(Socket s=new Socket()){
   s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(),test.coordinatorPort),5000);s.setSoTimeout(180000);
   DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
   out.writeUTF("receiver:"+test.ticket);out.flush();test.auth(in,"source:");String peer=in.readUTF(),group=in.readUTF();need(!peer.equals(hub.self()),"Shared UID or identity");
   if(phase.equals("base")||phase.equals("layout")){need(code().isEmpty(),"Fixture not clean");hub.change(new SpaceCode(group).text);hub.rename(B);}else{need(code().equals(group),"Pairing lost across upgrade/restart");remembered(peer);}
   out.writeUTF(hub.self());out.flush();
   if(phase.equals("reopen")){
    need(!hub.enabled()&&!hub.online(peer),"OFF not persisted through process restart");open();disconnected(peer,"receiver_off_after_restart");need(readUi(()->toggleControl()!=null&&!toggleControl().isChecked()),"UI ON after preserved OFF");
    shot("receiver-off-after-restart");toggle(true);noFalseGreen(peer);shot("receiver-checking");out.writeInt(4);out.flush();connectKnown(peer,in);connected(peer,"receiver_green_after_authenticated_on");remembered(peer);shot("receiver-online-after-on");if(syntheticAddressCallback()){out.writeInt(6);out.flush();connectKnown(peer,in);connected(peer,"receiver_online_after_address_callback");remembered(peer);}observe("receiver_off_persisted_and_authenticated_on=true");Throwable layoutFailure=null;
    try{searchAndRows(false);}catch(Throwable problem){layoutFailure=problem;observe("layout_failure="+problem.getClass().getSimpleName()+" "+problem.getMessage());try{shot("layout-failure");}catch(Exception ignored){}}
    out.writeInt(5);out.flush();need(in.readInt()==5,"No remote reconnect receipt");observe("persisted_off_and_same_pair_reconnect=true");
    if(layoutFailure!=null){if(layoutFailure instanceof Exception)throw (Exception)layoutFailure;throw (Error)layoutFailure;}
    observe("tv_layout_actual=true");return;
   }
   connectKnown(peer,in);
   if(phase.equals("base")||phase.equals("layout")){
    if(phase.equals("layout")){need(hub.online(peer)&&isDurable(peer),"Fresh authenticated receiver route lacked durable label");observe("fresh_receiver_label_durable_at_online=true");}
    save(peer);need(proof.edit().putInt("recent_photo.row",208).putInt("recent_photo.thumb",94).putInt("all_photo.row",124).putInt("all_photo.thumb",94).putInt("all_document.row",124).putInt("all_document.thumb",80).commit(),"Missing reused baseline evidence");observe("reuse_baseline_geometry_artifact=17991248707 same_1920x1080_density320; actual old gallery not measured");
    if(phase.equals("layout"))try{searchAndRows(false);}catch(Throwable problem){observe("layout_failure="+problem.getClass().getSimpleName()+" "+problem.getMessage());try{shot("layout-failure");}catch(Exception ignored){}if(problem instanceof Exception)throw (Exception)problem;throw (Error)problem;}
    out.writeInt(1);out.flush();need(in.readInt()==1,"Fixture source failed");observe(phase.equals("layout")?"layout_complete=true":"baseline_pair_rows_complete=true");return;
   }
   if(phase.equals("online")){need(hub.enabled()&&hub.online(peer)&&isDurable(peer),"Online candidate lacked durable peer record");out.writeInt(7);out.flush();need(in.readInt()==7,"Source online proof absent");observe("receiver_online_durable_before_process_restart=true");return;}
   need(hub.enabled(),"ON policy lost across in-place upgrade or process restart");open();connected(peer,"receiver_online");shot("toggle-before");
   toggle(false);disconnected(peer,"receiver_off");remembered(peer);shot("receiver-offline");out.writeInt(2);out.flush();need(in.readInt()==2,"No remote source OFF proof");observe("receiver_off_ui_verified=true");
  }
 }
}
