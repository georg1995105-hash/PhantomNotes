package pro.veor.notes;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.net.nsd.NsdManager;
import android.os.*;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
/** Two disposable app UIDs, production SpaceHub, SpaceWire and cryptographic handshake. */
public final class DiscoveryQA extends Instrumentation {
 static final String A="pro.veor.notes.discoveryqaa",B="pro.veor.notes.discoveryqab",NA="Discovery QA Alpha",NB="Discovery QA Beta";
 static final String LINK="space.local.link";
 Context ctx;SpaceHub hub;String phase,ticket;int coordinatorPort;long authenticatedAt;boolean source;SharedPreferences proof;SpaceActivity activity;File dir;ServerSocket occupied;
 static void need(boolean yes,String message){if(!yes)throw new AssertionError(message);}
 static Object field(Object o,String n)throws Exception{Field f=o.getClass().getDeclaredField(n);f.setAccessible(true);return f.get(o);}
 static void setField(Object o,String n,Object value)throws Exception{Field f=o.getClass().getDeclaredField(n);f.setAccessible(true);f.set(o,value);}
 <T>T ui(Callable<T> action)throws Exception{FutureTask<T> t=new FutureTask<>(action);runOnMainSync(t);try{return t.get(4,TimeUnit.SECONDS);}catch(ExecutionException e){Throwable c=e.getCause();throw new AssertionError("UI callback: "+c.getClass().getSimpleName()+" "+c.getMessage()+" @ "+c.getStackTrace()[0]);}}
 void log(String s){android.util.Log.i("DiscoveryQA",s);try(FileWriter w=new FileWriter(new File(dir,"result.txt"),true)){w.write(s+"\n");}catch(IOException e){throw new AssertionError(e);}}
 void shot(String n)throws Exception{if(source)return;Bitmap b=getUiAutomation().takeScreenshot();need(b!=null,"No screenshot");try(OutputStream out=new FileOutputStream(new File(dir,n+".png"))){need(b.compress(Bitmap.CompressFormat.PNG,95,out),"screenshot write");}finally{b.recycle();}}
 void dumpWindow()throws Exception{
  AccessibilityNodeInfo r=getUiAutomation().getRootInActiveWindow();if(r==null)return;
  try(PrintWriter out=new PrintWriter(new File(dir,"failure-window.txt"))){dumpNode(r,out,0);}
 }
 void dumpNode(AccessibilityNodeInfo n,PrintWriter out,int depth){try{
  if(depth>30)return;Rect b=new Rect();n.getBoundsInScreen(b);out.println(depth+" "+n.getClassName()+" focus="+n.isFocused()+" shown="+n.isVisibleToUser()+" "+b+" text="+n.getText()+" desc="+n.getContentDescription());
  for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo c=n.getChild(i);if(c!=null)dumpNode(c,out,depth+1);}
 }finally{n.recycle();}}
 void await(Callable<Boolean> done,String message,int ms)throws Exception{long end=SystemClock.elapsedRealtime()+ms;while(!done.call()){need(SystemClock.elapsedRealtime()<end,message);SystemClock.sleep(90);}}
 void key(int k){sendKeyDownUpSync(k);SystemClock.sleep(120);}
 void auth(DataInputStream in,String side)throws IOException{if(!java.security.MessageDigest.isEqual((side+":"+ticket).getBytes(java.nio.charset.StandardCharsets.US_ASCII),in.readUTF().getBytes(java.nio.charset.StandardCharsets.US_ASCII)))throw new IOException("Wrong disposable coordinator");}
 Object wire()throws Exception{return field(hub,"wire");}
 ServerSocket listener()throws Exception{Object w=wire();return w==null?null:(ServerSocket)field(w,"listener");}
 void noNsd()throws Exception{
  need(ctx.getApplicationContext().getSystemService(Context.NSD_SERVICE)==null&&ctx.getApplicationContext().getSystemService(NsdManager.class)==null,"Native NSD suppression not active");
  Object w=wire();if(w!=null)try{need(field(w,"nsd")==null,"Production wire still has native NSD manager");}catch(NoSuchFieldException ignored){}
  log("native_nsd_unavailable=true");
 }
 void startWire()throws Exception{
  hub.connect();await(()->listener()!=null,"Production TCP listener not started",10000);noNsd();
 }
 String expectedName(){return source?NB:NA;}
 boolean durable(String other)throws Exception{
  SpacePeerNames names=(SpacePeerNames)field(hub,"peerNames");if(!expectedName().equals(names.known(hub.code()).get(other)))return false;
  File ledger=new File(new File(ctx.getApplicationInfo().dataDir,"shared_prefs"),"space-peer-names-v1.xml");
  if(!ledger.isFile()||ledger.length()>65536)return false;
  try{return new String(java.nio.file.Files.readAllBytes(ledger.toPath()),java.nio.charset.StandardCharsets.UTF_8).contains(other+":"+expectedName());}catch(IOException changing){return false;}
 }
 void savePair(String other)throws Exception{await(()->durable(other),"Original authenticated peer name not durable",14000);need(proof.edit().putString("group",hub.code()).putString("self",hub.self()).putString("peer",other).commit(),"Missing retained group evidence");log("original_distinct_authenticated_peer_durable=true");}
 void samePair(String other)throws Exception{need(proof.getString("group","").equals(hub.code())&&proof.getString("self","").equals(hub.self())&&proof.getString("peer","").equals(other),"Group or authenticated peer identity changed");need(durable(other),"Remembered original peer disappeared");log("same_group_and_peer_without_reapproval=true");}
 void startFromActualOldPair(String other,DataInputStream in)throws Exception{
  // Exactly one old-version setup dial only, using the existing authenticated
  // SpaceWire HELLO, to establish a previously known peer. No such input is
  // transmitted or called in old-offline or ANY candidate phase.
  int port=in.readInt();String lan=in.readUTF();Object w=wire();Method dial=SpaceWire.class.getDeclaredMethod("direct",Socket.class,String.class,InetSocketAddress.class);dial.setAccessible(true);
  Thread link=new Thread(()->{try{dial.invoke(w,new Socket(),lan,new InetSocketAddress(InetAddress.getLoopbackAddress(),port));}catch(Exception ignored){}});link.setDaemon(true);link.start();
  log("old_seed_only_explicit_transport_dial=true");
  await(()->hub.online(other),"Old authenticated seed pair failed",16000);
 }
 void online(String other,String stage,int limit)throws Exception{
  long start=SystemClock.elapsedRealtime();await(()->hub.online(other),stage+" not actually authenticated within bound",limit);
  need("Напрямую".equals(hub.connection(other)),stage+" not direct authenticated transport");if(authenticatedAt==0)authenticatedAt=SystemClock.elapsedRealtime();
  samePair(other);log(stage+" actual_authenticated_direct_ms="+(SystemClock.elapsedRealtime()-start));
 }
 void offlineBounded(String other)throws Exception{
  long start=SystemClock.elapsedRealtime(),end=start+14000;
  while(SystemClock.elapsedRealtime()<end){need(hub.enabled()&&!hub.online(other),"Old unexpectedly discovered without native NSD");SystemClock.sleep(80);}
  need(listener()!=null&&!listener().isClosed(),"Old unavailable case was not listening");
  log("old_both_on_no_nsd_no_endpoint_online=false observed_ms="+(SystemClock.elapsedRealtime()-start));
 }
 void openSpace()throws Exception{
  if(activity!=null)ui(()->{activity.finish();return null;});
  activity=(SpaceActivity)startActivitySync(new Intent(ctx,SpaceActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));waitForIdleSync();
 }
 TextView chip(String peer)throws Exception{LinearLayout chips=(LinearLayout)field(activity,"chips");View v=chips.findViewWithTag(peer);return v instanceof TextView?(TextView)v:null;}
 int hue(String peer)throws Exception{return ui(()->{TextView t=chip(peer);if(t==null)return 0;Drawable d=t.getCompoundDrawables()[0];if(d==null)d=t.getCompoundDrawablesRelative()[0];if(d==null)return 0;Rect old=new Rect(d.getBounds());Bitmap b=Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888);d.setBounds(0,0,32,32);d.draw(new Canvas(b));d.setBounds(old);int c=b.getPixel(16,16);b.recycle();return c;});}
 static boolean green(int c){return Color.alpha(c)>200&&Color.green(c)>Color.red(c)+16&&Color.green(c)>Color.blue(c)+8;}
 static boolean red(int c){return Color.alpha(c)>200&&Color.red(c)>Color.green(c)+22&&Color.red(c)>Color.blue(c)+10;}
 void uiPeer(String peer,boolean on,String stage)throws Exception{
  String expected=on?"В сети":"Не в сети";
  await(()->{TextView t=ui(()->chip(peer));if(t==null)return false;String d=ui(()->String.valueOf(t.getContentDescription()));return d.endsWith(", "+expected)&&(on?green(hue(peer)):red(hue(peer)));},stage+" actual peer chip color/state incorrect",14000);
  need(hub.online(peer)==on,stage+" UI does not match authenticated route");log(stage+" actual_peer_"+(on?"green":"red")+" rgb=#"+Integer.toHexString(hue(peer)));
 }
 Switch button(){return (Switch)activity.getWindow().getDecorView().findViewWithTag(LINK);}
 void toggle(boolean on)throws Exception{
  Switch b=ui(()->button());need(b!=null&&b.isShown(),"Missing actual LAN control");
  // On TV user presses Down from the selected Space tab. If initial grid
  // focus, Up goes to the same switch; never requestFocus/test-click.
  int steps=0;while(!ui(()->button().isFocused())&&steps++<20){
   int k=ui(()->{View f=activity.getCurrentFocus();if(f==null)return 20;if(f.focusSearch(View.FOCUS_DOWN)==button())return 20;if(f.focusSearch(View.FOCUS_UP)==button())return 19;return f.getTag()!=null&&String.valueOf(f.getTag()).startsWith("emerald.nav.")?20:19;});key(k);
  }
  need(ui(()->button().isFocused()&&button().isChecked()!=on),"Actual D-pad cannot reach LAN switch");
  key(23);await(()->hub.enabled()==on&&ui(()->button().isChecked()==on),"Switch failed actual persisted ON state",5000);log("actual_dpad_switch="+on);
 }
 void persistPort()throws Exception{ServerSocket l=listener();need(l!=null&&!l.isClosed()&&proof.edit().putInt("port",l.getLocalPort()).commit(),"Cannot record synthetic production listener port");}

 File hintLedger(){return new File(new File(ctx.getApplicationInfo().dataDir,"shared_prefs"),"space-lan-endpoints-v1.xml");}
 Map<?,?> knownHints()throws Exception{
  Object h=field(wire(),"hints");Method m=h.getClass().getDeclaredMethod("known");m.setAccessible(true);return (Map<?,?>)m.invoke(h);
 }
 void durableHint(String peer,String stage)throws Exception{
  await(()->{
   File f=hintLedger();if(!f.isFile()||f.length()>65536||!knownHints().containsKey(peer))return false;
   try{InetSocketAddress e=(InetSocketAddress)knownHints().get(peer);String xml=new String(java.nio.file.Files.readAllBytes(f.toPath()),java.nio.charset.StandardCharsets.UTF_8);return e!=null&&xml.contains(peer+":"+e.getAddress().getHostAddress()+":"+e.getPort());}catch(IOException changing){return false;}
  },stage+" authenticated local endpoint hint not in durable ledger",8000);
  log(stage+" authenticated_group_bound_endpoint_hint_persisted=true");
 }
 static boolean enabledFlag(Object w,String name)throws Exception{return (Boolean)field(w,name);}
 boolean actualCachedOutbound(String peer,InetSocketAddress expected)throws Exception{for(Object link:(Collection<?>)field(wire(),"links")){Socket sock=(Socket)field(link,"socket");if(peer.equals(field(link,"peer"))&&sock!=null&&sock.isConnected()&&!sock.isClosed()&&expected.equals(sock.getRemoteSocketAddress()))return true;}return false;}
 List<DatagramSocket> udpSockets(Object w)throws Exception{Object lan=field(w,"lan");List<DatagramSocket> result=new ArrayList<>();synchronized(lan){for(Object ch:(Collection<?>)field(lan,"channels"))result.add((DatagramSocket)field(ch,"socket"));}return result;}
 boolean liveUdp()throws Exception{return udpSockets(wire()).stream().anyMatch(udp->!udp.isClosed()&&udp.getLocalPort()==48271);}
 void wrongProofCheck()throws Exception{
  // Exercise actual production codec with synthetic identities, current group
  // (never log the group, packet, endpoint, MAC, or peer identifier).
  Class<?> c=Class.forName("pro.veor.notes.SpaceLanBeacon");
  Method encode=c.getDeclaredMethod("encode",SpaceCode.class,boolean.class,String.class,int.class,String.class,InetAddress.class);
  Method decode=c.getDeclaredMethod("decode",SpaceCode.class,byte[].class,int.class,InetAddress.class);
  encode.setAccessible(true);decode.setAccessible(true);
  InetAddress local=((InetSocketAddress)knownHints().values().iterator().next()).getAddress();
  String fake="0123456789abcdef0123456789abcdef",nonce="abcdef0123456789abcdef0123456789";SpaceCode current=new SpaceCode(hub.code());
  byte[] valid=(byte[])encode.invoke(null,current,true,fake,listener().getLocalPort(),nonce,local);
  need(decode.invoke(null,current,valid,valid.length,local)!=null,"Valid current-group beacon did not decode");
  byte[] corrupt=valid.clone();corrupt[corrupt.length-1]=(byte)(corrupt[corrupt.length-1]=='0'?'1':'0');
  need(decode.invoke(null,current,corrupt,corrupt.length,local)==null,"Modified HMAC accepted by production beacon");
  need(decode.invoke(null,new SpaceCode(SpaceCode.fresh()),valid,valid.length,local)==null,"Wrong-group beacon accepted");
  need(decode.invoke(null,current,valid,valid.length,InetAddress.getByName("192.168.254.254"))==null,"Wrong actual source IPv4 accepted");
  need(!hub.online(fake),"Pure validation accidentally created an authorized peer");
  log("production_beacon_integrity_wrong_mac_group_source_rejected=true");
 }
 boolean inactiveNativeAndSamePort()throws Exception{return listener()!=null&&listener().getLocalPort()==proof.getInt("port",-1)&&ctx.getApplicationContext().getSystemService(Context.NSD_SERVICE)==null;}
 void replaceWithCacheOnly()throws Exception{
  // Explicit test-only transport feature flags; real production Wire/Hubs,
  // authenticated HELLO/session and persisted hints remain untouched.
  synchronized(hub){
   need(hub.enabled(),"Cache-only test requires existing authorized ON group");
   hub.disconnect();need(!hub.online(proof.getString("peer","")),"Cache-only start retained an old route");
   Constructor<SpaceWire> c=SpaceWire.class.getDeclaredConstructor(Context.class,SpaceHub.class,SpaceCode.class,boolean.class,boolean.class);c.setAccessible(true);
   SpaceWire w=c.newInstance(ctx.getApplicationContext(),hub,new SpaceCode(hub.code()),false,false);
   setField(hub,"wire",w);w.start();
  }
  await(()->listener()!=null,"Cache-only transport did not listen",10000);noNsd();need(!enabledFlag(wire(),"useNsd")&&!enabledFlag(wire(),"useUdp"),"Cache-only feature flags not false");need(udpSockets(wire()).stream().allMatch(DatagramSocket::isClosed),"Cache-only production UDP socket still open");need(knownHints().containsKey(proof.getString("peer","")),"Existing production cache missing remembered peer");log("cache_only_production_wire_nsd_false_udp_false=true");
 }
 static final String PHOTO_A="DiscoveryPhotoA.jpg",PHOTO_B="DiscoveryPhotoB.jpg";
 boolean viewerNode(String wanted){AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();return root!=null&&walk(root,wanted);}
 boolean walk(AccessibilityNodeInfo n,String wanted){try{for(CharSequence a:new CharSequence[]{n.getText(),n.getContentDescription()})if(a!=null&&(wanted.contentEquals(a)||a.toString().startsWith(wanted+", ")))return true;for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo c=n.getChild(i);if(c!=null&&walk(c,wanted))return true;}return false;}finally{n.recycle();}}
 GridView currentGrid()throws Exception{return (GridView)field(activity,"grid");}
 String focusedFile()throws Exception{return ui(()->{GridView g=currentGrid();int i=g.getSelectedItemPosition();Object o=i>=0?g.getItemAtPosition(i):null;return o instanceof SpaceFile?((SpaceFile)o).name:"";});}
 void focusRemotePhoto(String peer,String name)throws Exception{
  await(()->{boolean found=false;for(SpaceFile f:hub.files()){if(f.local&&name.equals(f.name))throw new AssertionError("Local duplicate violates paired-photo test");if(!f.local&&peer.equals(f.device)&&name.equals(f.name)&&hub.available(f))found=true;}return found;},"Actual paired photo file never became available in authenticated current catalog",30000);
  Object cat=((Map<?,?>)field(hub,"peers")).get(peer);Method best=SpaceHub.class.getDeclaredMethod("best",String.class);best.setAccessible(true);Object link=best.invoke(hub,peer);need(cat!=null&&link!=null&&Objects.equals(field(cat,"version"),field(link,"version")),"Remote live catalog version differs from authenticated preferred link");
  log("actual_remote_photo_catalog_available=true version_matches_authenticated_link=true route_to_live_observed_ms="+(SystemClock.elapsedRealtime()-authenticatedAt)+" file="+name);
  long end=SystemClock.elapsedRealtime()+13000;
  while(SystemClock.elapsedRealtime()<end){
   int[] q=ui(()->{GridView g=currentGrid();int dest=-1;for(int i=0;i<g.getCount();i++){Object o=g.getItemAtPosition(i);if(o instanceof SpaceFile&&name.equals(((SpaceFile)o).name)&&peer.equals(((SpaceFile)o).device)&&!((SpaceFile)o).local){dest=i;break;}}return new int[]{dest,g.getSelectedItemPosition(),g.hasFocus()?1:0,Math.max(1,g.getNumColumns())};});
   if(q[0]<0){SystemClock.sleep(120);continue;}if(q[2]==0||q[1]<0){key(20);continue;}if(q[0]==q[1]){boolean valid=ui(()->{Object f=currentGrid().getItemAtPosition(currentGrid().getSelectedItemPosition());return f instanceof SpaceFile&&hub.available((SpaceFile)f);});if(valid){log("actual_paired_photo_row_focused_available="+name);return;}SystemClock.sleep(150);continue;}
   key(q[0]/q[3]!=q[1]/q[3]?(q[0]>q[1]?20:19):(q[0]>q[1]?22:21));
  }throw new AssertionError("Actual paired photo unreachable by D-pad "+name);
 }
 void genuineTap(int code)throws Exception{UiAutomation input=getUiAutomation();long t=SystemClock.uptimeMillis();int dev=KeyCharacterMap.VIRTUAL_KEYBOARD,flags=KeyEvent.FLAG_FROM_SYSTEM,src=InputDevice.SOURCE_DPAD;
  need(input.injectInputEvent(new KeyEvent(t,t,KeyEvent.ACTION_DOWN,code,0,0,dev,0,flags,src),true),"D-pad DOWN not injected");
  need(input.injectInputEvent(new KeyEvent(t,SystemClock.uptimeMillis(),KeyEvent.ACTION_UP,code,0,0,dev,0,flags,src),true),"D-pad UP not injected");
 }
 void doubleOk()throws Exception{genuineTap(KeyEvent.KEYCODE_DPAD_CENTER);SystemClock.sleep(80);genuineTap(KeyEvent.KEYCODE_DPAD_CENTER);}
 static int[] samples(Bitmap b){int[] a=new int[32*20];int w=b.getWidth(),h=b.getHeight();for(int y=0;y<20;y++)for(int x=0;x<32;x++)a[y*32+x]=b.getPixel(w/4+x*w/64,h/4+y*h/40);b.recycle();return a;}
 int[] frame(String n)throws Exception{Bitmap b=getUiAutomation().takeScreenshot();need(b!=null,"No actual remote photo frame");if(n!=null)try(OutputStream out=new FileOutputStream(new File(dir,n+".png"))){need(b.compress(Bitmap.CompressFormat.PNG,95,out),"remote photo capture");}return samples(b);}
 static int changed(int[] a,int[] b){int count=0;for(int i=0;i<a.length;i++){int x=a[i],y=b[i];if(Math.abs(Color.red(x)-Color.red(y))+Math.abs(Color.green(x)-Color.green(y))+Math.abs(Color.blue(x)-Color.blue(y))>55)count++;}return count;}
 static boolean rendered(int[] a){Set<Integer> colors=new HashSet<>();for(int c:a)if(Math.max(Color.red(c),Math.max(Color.green(c),Color.blue(c)))>90)colors.add(c);return colors.size()>15;}
 void expectViewerTitle(String photo)throws Exception{
  String title=SpaceFiles.displayName(photo);
  if(!viewerNode(title)){genuineTap(KeyEvent.KEYCODE_MENU);SystemClock.sleep(130);}
  await(()->viewerNode(title),"Actual photo viewer identity unavailable: "+title,3000);
 }
 int[] renderedFrame(String label)throws Exception{
  long end=SystemClock.elapsedRealtime()+10000;
  while(true){int[] pixels=frame(null);Set<Integer> visibleColors=new HashSet<>();for(int c:pixels)if(Math.max(Color.red(c),Math.max(Color.green(c),Color.blue(c)))>90)visibleColors.add(c);if(visibleColors.size()>5)break;need(SystemClock.elapsedRealtime()<end,"Actual photo did not finish rendering");SystemClock.sleep(100);}
  return frame(label);
 }
 void pairedDoubleOkViewer(String peer)throws Exception{
  // REAL remotely advertised source image(s), not the external-storage replica
  // on the receiver (receiver intentionally has no local read grant).
  focusRemotePhoto(peer,PHOTO_A);genuineTap(23);await(()->ui(()->!activity.hasWindowFocus()&&!activity.isFinishing())&&viewerNode("Закрыть просмотр"),"Actual paired photo viewer did not open",5000);
  long ready=SystemClock.elapsedRealtime()+10000;while(!rendered(frame(null))){need(SystemClock.elapsedRealtime()<ready,"Paired large image never rendered");SystemClock.sleep(130);}
  int timeout=ViewConfiguration.getDoubleTapTimeout();
  int[] base=frame("paired-photo-fit");
  genuineTap(23);SystemClock.sleep(timeout+350);int[] single=frame("paired-photo-single-ok");
  int delta=changed(base,single);need(delta<=25,"Single TV OK unexpectedly zoomed photo: "+delta+"/640");log("paired_single_OK_zoom_changes="+delta+"/640");
  doubleOk();SystemClock.sleep(timeout+400);int[] zoom=frame("paired-photo-double-ok");
  int zd=changed(base,zoom);need(zd>35,"Double OK did not enlarge actual paired 4096x3072 photo");log("paired_double_OK_zoom_changes="+zd+"/640");
  genuineTap(22);SystemClock.sleep(260);int[] pan=frame("paired-photo-pan");
  int pd=changed(zoom,pan);need(pd>12,"Arrow did not pan actual zoomed photo");expectViewerTitle(PHOTO_A);log("paired_zoomed_right_pan_changes="+pd+"/640 same_photo=true");
  doubleOk();SystemClock.sleep(timeout+400);int[] fit=frame("paired-photo-double-fit");
  int fd=changed(base,fit);need(fd<=35,"Second double OK did not restore fit: "+fd+"/640");log("paired_double_OK_return_fit_changes="+fd+"/640");
  genuineTap(22);expectViewerTitle(PHOTO_B);
  int[] second=renderedFrame("paired-photo-next");need(changed(base,second)>50,"Second actual photo has no visible distinct frame");
  genuineTap(21);expectViewerTitle(PHOTO_A);renderedFrame("paired-photo-previous");log("paired_fit_left_right_exact_other_photo=true");
  genuineTap(4);await(()->ui(()->activity.hasWindowFocus()&&!activity.isFinishing())&&PHOTO_A.equals(focusedFile()),"Viewer Back did not restore same paired photo row",6500);
  shot("paired-photo-back");log("paired_double_ok_zoom_pan_fit_neighbor_back=true");
 }
 void sourceFlow()throws Exception{
  try(ServerSocket endpoint=new ServerSocket(0,1,InetAddress.getLoopbackAddress())){
   endpoint.setSoTimeout(90000);
   if(phase.equals("seed")||phase.equals("fresh")){
    need(hub.code().isEmpty(),"Enrollment fixture already paired");hub.change(SpaceCode.fresh());need(new SpaceCode(hub.code()).host.isEmpty(),"Synthetic group must not use relay");hub.rename(NA);hub.automatic(true);hub.scan();
    if(phase.equals("fresh"))openSpace();
    await(()->Boolean.TRUE.equals(field(hub,"ready"))&&hub.files().stream().filter(f->f.local&&f.name.startsWith("DiscoveryPhoto")&&hub.available(f)).count()>=2,"Synthetic source catalog never genuinely became ready with available originals",22000);
    log("source_actual_local_photo_catalog_ready=true originals_available=true");
   }
   else need(!hub.code().isEmpty()&&hub.enabled(),"Previously paired ON source missing");
   startWire();
   if(phase.equals("stale")){need(listener().getLocalPort()!=proof.getInt("port",-1),"Source stale TCP port did not change");log("old_remembered_tcp_port_occupied_new_listener_port=true");}
   Bundle ready=new Bundle();ready.putString("phase","ready-source");ready.putInt("port",endpoint.getLocalPort());sendStatus(1,ready);
   try(Socket s=endpoint.accept()){
    s.setSoTimeout(150000);DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
    auth(in,"receiver");out.writeUTF("source:"+ticket);out.writeUTF(hub.self());
    if(phase.equals("seed")){out.writeUTF(hub.code());out.writeInt(listener().getLocalPort());out.writeUTF((String)field(wire(),"lanId"));}
    else if(phase.equals("fresh"))out.writeUTF(hub.code()); // enrollment only: NO endpoint transmitted
    out.flush();String peer=in.readUTF();
    if(phase.equals("seed")){await(()->hub.online(peer),"Old seed source did not authenticate",16000);need("Напрямую".equals(hub.connection(peer)),"Old seed wasn't actual direct");savePair(peer);need(in.readInt()==1,"Receiver seed not complete");out.writeInt(1);out.flush();return;}
    if(phase.equals("fresh")){await(()->hub.online(peer),"Fresh UDP source not actually authenticated",30000);savePair(peer);}
    samePair(peer);
    if(phase.equals("old-offline")){need(!new File(new File(ctx.getApplicationInfo().dataDir,"shared_prefs"),"space-lan-endpoints-v1.xml").isFile(),"Old fixture unexpectedly has endpoint hint store");}
    if(phase.equals("old-offline")){offlineBounded(peer);need(in.readInt()==2,"Receiver old offline proof absent");out.writeInt(2);out.flush();return;}
    online(peer,phase+"-source",30000);durableHint(peer,phase+"-source");
    if(phase.equals("discover")||phase.equals("fresh")){
      need(in.readInt()==3,"Receiver new UDP proof absent");persistPort();openSpace();uiPeer(peer,true,"new_source");out.writeInt(3);out.flush();s.close();
      // Keep exactly this actual production TCP listener live while the other
      // process exits and starts again with only its persisted endpoint hint.
      try(Socket cache=endpoint.accept()){
       cache.setSoTimeout(90000);DataInputStream cin=new DataInputStream(cache.getInputStream());DataOutputStream cout=new DataOutputStream(cache.getOutputStream());
       auth(cin,"receiver");cout.writeUTF("source:"+ticket);cout.writeUTF(hub.self());cout.flush();String cachedPeer=cin.readUTF();
       need(peer.equals(cachedPeer),"Cached reconnect changed peer identity");samePair(peer);need(inactiveNativeAndSamePort(),"Source listener changed before cache-only reconnect");
       need(cin.readInt()==6,"Receiver cache-only proof absent");online(peer,"cache_source",30000);openSpace();uiPeer(peer,true,"cache_source");cout.writeInt(6);cout.flush();log("cache_source_same_listener_port=true");
      }return;
    }
    if(phase.equals("cache")){
      need(in.readInt()==6,"Receiver cache-only proof absent");openSpace();uiPeer(peer,true,"cache_source");out.writeInt(6);out.flush();return;
    }
    need(phase.equals("stale"),"Unknown phase");
    need(in.readInt()==4,"Receiver OFF proof absent");await(()->!hub.online(peer),"Peer still authenticated after OFF",14000);openSpace();uiPeer(peer,false,"source_remote_off");out.writeInt(4);out.flush();
    need(in.readInt()==5,"Receiver ON proof absent");online(peer,"source_after_on",30000);openSpace();uiPeer(peer,true,"source_after_on");out.writeInt(5);out.flush();
   }
  }
 }
 void receiverFlow()throws Exception{
  try(Socket s=new Socket()){
   s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(),coordinatorPort),5000);s.setSoTimeout(150000);
   DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());out.writeUTF("receiver:"+ticket);out.flush();auth(in,"source");String peer=in.readUTF();
   if(phase.equals("seed")||phase.equals("fresh")){need(hub.code().isEmpty(),"Receiver already paired");hub.change(new SpaceCode(in.readUTF()).text);hub.rename(NB);}
   else samePair(peer);
   out.writeUTF(hub.self());out.flush();if(!phase.equals("cache"))startWire();
   if(phase.equals("seed")){startFromActualOldPair(peer,in);savePair(peer);out.writeInt(1);out.flush();need(in.readInt()==1,"Old source seed missing");return;}
   if(phase.equals("fresh")){await(()->hub.online(peer),"Fresh UDP receiver not actually authenticated",30000);authenticatedAt=SystemClock.elapsedRealtime();savePair(peer);}
   if(phase.equals("old-offline")){need(!new File(new File(ctx.getApplicationInfo().dataDir,"shared_prefs"),"space-lan-endpoints-v1.xml").isFile(),"Old receiver already has endpoint hints");offlineBounded(peer);out.writeInt(2);out.flush();need(in.readInt()==2,"Old source offline receipt absent");return;}
   if(phase.equals("cache")){replaceWithCacheOnly();need(listener().getLocalPort()!=proof.getInt("port",-1),"Cache fixture did not prevent source old-port reverse hint");InetSocketAddress expected=(InetSocketAddress)knownHints().get(peer);online(peer,"cache_only_receiver",30000);await(()->actualCachedOutbound(peer,expected),"Receiver did not authenticate over own persisted outbound endpoint",12000);log("cache_only_receiver_actual_outbound_to_retained_hint=true");durableHint(peer,"cache-only-receiver");openSpace();uiPeer(peer,true,"cache_only_receiver");shot("cache-only-green");out.writeInt(6);out.flush();need(in.readInt()==6,"Cache source proof absent");return;}
   online(peer,phase+"-receiver",30000);durableHint(peer,phase+"-receiver");openSpace();uiPeer(peer,true,phase+"-receiver");shot(phase+"-green");
   if(phase.equals("discover")||phase.equals("fresh")){need(liveUdp(),"Production authenticated UDP socket not live on expected port");wrongProofCheck();pairedDoubleOkViewer(peer);persistPort();out.writeInt(3);out.flush();need(in.readInt()==3,"Source new discovery proof absent");return;}
   need(phase.equals("stale"),"Unknown phase");
   Object before=wire();ServerSocket tcp=listener();List<DatagramSocket> udp=udpSockets(before);need(!udp.isEmpty()&&udp.stream().anyMatch(sock->!sock.isClosed()&&sock.getLocalPort()==48271),"Expected actual UDP listener before OFF");toggle(false);await(()->wire()==null&&!hub.online(peer)&&tcp.isClosed()&&udp.stream().allMatch(DatagramSocket::isClosed),"OFF did not close TCP, UDP listeners and routes",6000);uiPeer(peer,false,"receiver_off");shot("receiver-off-red");log("off_tcp_udp_closed=true");
   out.writeInt(4);out.flush();need(in.readInt()==4,"Source OFF proof missing");
   openSpace();toggle(true);online(peer,"receiver_rediscovered_after_on",30000);need(liveUdp(),"Actual UDP not restored on ON");uiPeer(peer,true,"receiver_after_on");shot("receiver-after-on");out.writeInt(5);out.flush();need(in.readInt()==5,"Source ON proof missing");samePair(peer);log("stale_restart_off_on_complete=true");
  }
 }
 @Override public void onCreate(Bundle args){super.onCreate(args);phase=args.getString("phase","");ticket=args.getString("fixture_ticket","");coordinatorPort=Integer.parseInt(args.getString("fixture_port","0"));start();}
 @Override public void onStart(){Bundle b=new Bundle();try{
  ctx=getTargetContext();source=A.equals(ctx.getPackageName());need(source||B.equals(ctx.getPackageName()),"Disposable package required");need(ctx.getPackageManager().getApplicationInfo(source?B:A,0).uid!=android.os.Process.myUid(),"Fixture UID collision");
  need(Build.VERSION.SDK_INT==28&&(ctx.getResources().getConfiguration().uiMode&15)==4&&ticket.matches("[0-9a-f]{64}"),"Disposable Android TV fixture only");
  proof=ctx.getSharedPreferences("discovery-fixture-state",0);dir=new File(ctx.getExternalFilesDir(null),"discovery-proof-"+phase+"-"+(source?"a":"b"));dir.mkdirs();
  noNativeWithoutHub();
  if((source&&phase.equals("stale"))||(!source&&phase.equals("cache"))){int old=proof.getInt("port",-1);need(old>0,"Previous actual port absent");occupied=new ServerSocket();occupied.setReuseAddress(true);occupied.bind(new InetSocketAddress(old));log("old_production_port_reserved_by_disposable_fixture=true");}
  hub=SpaceHub.get(ctx);if(source)sourceFlow();else receiverFlow();
  log("phase_complete="+phase);b.putString("result","PASS discovery "+phase);finish(Activity.RESULT_OK,b);
 }catch(Throwable e){try{log("failure="+e.getClass().getSimpleName()+" "+e.getMessage());shot("failure");if(!source)dumpWindow();}catch(Exception ignored){}b.putString("result","FAIL "+e.getClass().getSimpleName());b.putString("assertion",String.valueOf(e.getMessage()));if(e.getStackTrace().length>0)b.putString("where",e.getStackTrace()[0].toString());finish(Activity.RESULT_CANCELED,b);}
 finally{if(occupied!=null)try{occupied.close();}catch(IOException ignored){}}}
 void noNativeWithoutHub(){need(ctx.getApplicationContext().getSystemService(Context.NSD_SERVICE)==null&&ctx.getApplicationContext().getSystemService(NsdManager.class)==null,"NSD not deliberately suppressed before Hub construction");}
}
