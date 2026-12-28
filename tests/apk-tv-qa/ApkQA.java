package pro.veor.notes;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.os.*;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.*;
import java.util.*;
import java.net.*;
import java.lang.reflect.*;
import java.security.*;
import java.util.function.BooleanSupplier;
final class ApkQA {
 final NotesPairAcceptance t; final SpaceHub h; final Context c; final String phase;final boolean base;
 SpaceActivity a;
 ApkQA(NotesPairAcceptance t){this.t=t;h=t.hub;c=t.ctx;phase=t.phase;base="base".equals(phase);require(Build.VERSION.SDK_INT==28&&(c.getResources().getConfiguration().uiMode&15)==4,"actual TV9 required");}
 static void require(boolean v,String m){if(!v)throw new AssertionError(m);}
 static void await(BooleanSupplier p,String m,int ms){long end=SystemClock.elapsedRealtime()+ms;while(!p.getAsBoolean()){require(SystemClock.elapsedRealtime()<end,m);SystemClock.sleep(80);}}
 void log(String s){android.util.Log.i("APKTV28",phase+" "+s);Bundle b=new Bundle();b.putString("observation",s);t.sendStatus(2,b);}
 void setup(String g){if(base)h.change(g);else require(h.code().equals(g),"pair changed/lost on in-place update");h.automatic(true);h.scan();}
 SpaceFile pick(String name,String dev){for(SpaceFile f:h.files())if(f.device.equals(dev)&&name.equals(f.name))return f;return null;}
 void source()throws Exception{
  setup(base?SpaceCode.fresh():h.code());await(()->pick("RemoteProbe.apk",h.self())!=null,"synthetic APK absent in source catalog",30000);
  try(ServerSocket server=new ServerSocket(0,1,InetAddress.getLoopbackAddress())){
    server.setSoTimeout(90000);Bundle b=new Bundle();b.putString("phase","ready-source");b.putInt("port",server.getLocalPort());t.sendStatus(1,b);
    try(Socket s=server.accept()){s.setSoTimeout(250000);DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());t.auth(in,"R:");
     out.writeUTF("S:"+t.ticket);out.writeUTF(h.self());out.writeUTF(h.code());h.connect();
     await(()->{try{return NotesPairAcceptance.field(NotesPairAcceptance.field(h,"wire"),"listener")!=null;}catch(Exception e){return false;}},"source socket absent",15000);
     Object w=NotesPairAcceptance.field(h,"wire");out.writeInt(((ServerSocket)NotesPairAcceptance.field(w,"listener")).getLocalPort());out.writeUTF((String)NotesPairAcceptance.field(w,"lanId"));out.flush();
     require(in.readInt()==101,"receiver did not complete");out.writeInt(101);out.flush();
    }
  }
 }
 void open()throws Exception{if(a!=null&&!a.hasWindowFocus()&&!a.isFinishing())t.ui(()->{a.finish();return null;});if(a==null||a.isFinishing())a=(SpaceActivity)t.startActivitySync(new Intent(c,SpaceActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));else if(!a.hasWindowFocus())t.startActivitySync(new Intent(c,SpaceActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
  await(()->a.hasWindowFocus(),"SpaceActivity has no focus",9000);}
 boolean installed(String pkg){try{c.getPackageManager().getPackageInfo(pkg,0);return true;}catch(Exception e){return false;}}
 static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte x:b)s.append(String.format(Locale.ROOT,"%02x",x&255));return s.toString();}
 byte[] digest(InputStream s)throws Exception{MessageDigest d=MessageDigest.getInstance("SHA-256");try(InputStream in=s){byte[] b=new byte[32768];for(int n;(n=in.read(b))!=-1;)d.update(b,0,n);}return d.digest();}
 String window(){AccessibilityNodeInfo root=t.getUiAutomation().getRootInActiveWindow();if(root==null)return "";try{return String.valueOf(root.getPackageName());}finally{root.recycle();}}
 boolean clickInstall(AccessibilityNodeInfo n){if(n==null)return false;try{String id=n.getViewIdResourceName(),v=String.valueOf(n.getText());boolean label=v.equalsIgnoreCase("Install")||v.equalsIgnoreCase("Установить")||v.equalsIgnoreCase("Update");if(label&&n.isEnabled()&&n.isVisibleToUser()){AccessibilityNodeInfo cur=AccessibilityNodeInfo.obtain(n);try{while(cur!=null){if(cur.isClickable()&&cur.performAction(AccessibilityNodeInfo.ACTION_CLICK))return true;AccessibilityNodeInfo p=cur.getParent();cur.recycle();cur=p;}}finally{if(cur!=null)cur.recycle();}}
 for(int i=0;i<n.getChildCount();i++)if(clickInstall(n.getChild(i)))return true;return false;}finally{n.recycle();}}
 void testInstall(String route,String name,String dev,String packageName)throws Exception{
    open();await(()->pick(name,dev)!=null&&h.available(pick(name,dev)),route+" not available via Space catalogue",20000);
    SpaceFile f=pick(name,dev);require(f.local==route.equals("local"),"wrong catalog file route");require(SpaceSplitInstaller.canInstall(a)&&!installed(packageName),"invalid initial install state "+route);
    if(!f.local&&base)require(!h.cached(f),"remote baseline already cached");
    String hExpected=hex(digest(new FileInputStream("/sdcard/Download/NotesInstallQA/"+name)));
    if(base){File src=new File("/sdcard/Download/NotesInstallQA/"+name);PackageInfo old=c.getPackageManager().getPackageArchiveInfo(src.getPath(),PackageManager.GET_SIGNING_CERTIFICATES);
     PackageInfo ok=c.getPackageManager().getPackageArchiveInfo(src.getPath(),PackageManager.GET_SIGNATURES|PackageManager.GET_SIGNING_CERTIFICATES);
     require(ok!=null&&ok.signingInfo!=null&&ok.signingInfo.getApkContentsSigners().length>0,"invalid disposable fixture signer");require(old==null||old.signingInfo==null||old.signingInfo.getApkContentsSigners().length==0,"baseline signer issue did not reproduce");}
    Field ref=SpaceInstall.class.getDeclaredField("busy");ref.setAccessible(true);java.util.concurrent.atomic.AtomicReference<?> busy=(java.util.concurrent.atomic.AtomicReference<?>)ref.get(null);
    t.ui(()->{SpaceInstall.start(a,f);return null;});
    if(base){await(()->busy.get()==null,route+" baseline remained busy or reached installer",35000);require(!installed(packageName)&&!window().toLowerCase(Locale.ROOT).contains("packageinstaller"),"old unexpectedly installed");log(route+" baseline rejected valid signed fixture, modern-only certificate absent, SHA256="+hExpected);return;}
    await(()->window().toLowerCase(Locale.ROOT).contains("packageinstaller"),route+" system package installer prompt missing; window="+window(),40000);
    require(!installed(packageName),"installed without consent");log(route+" confirmation visible before install, source="+(f.local?"local":"authenticated peer")+", no URI grants needed: private PackageInstaller session");
    await(()->clickInstall(t.getUiAutomation().getRootInActiveWindow()),route+" system Install/Update button not clickable",18000);
    await(()->installed(packageName),route+" not installed after confirmation",30000);
    PackageInfo pi=c.getPackageManager().getPackageInfo(packageName,PackageManager.GET_SIGNING_CERTIFICATES);require(pi.signingInfo!=null&&pi.signingInfo.getApkContentsSigners().length==1,"installed signer missing");
    String got=hex(digest(new FileInputStream(pi.applicationInfo.sourceDir)));require(got.equals(hExpected)&&got.equals(hex(h.expectedHash(f))),route+" installed payload hash mismatch");
    log(route+" actual installed package="+packageName+" bytes="+f.size+" verified_sha256="+got);
 }
 void bad(String filename,String term)throws Exception{
   File f=new File("/sdcard/Download/NotesInstallQA/"+filename);byte[] sha=digest(new FileInputStream(f));Method verify=SpaceInstall.class.getDeclaredMethod("verify",Context.class,File.class,byte[].class,boolean.class);verify.setAccessible(true);
   try{verify.invoke(null,c,f,sha,true);throw new AssertionError(filename+" unexpectedly verified");}catch(InvocationTargetException e){Throwable why=e.getCause();require(why instanceof SpaceSplitInstaller.ArchiveException,"unexpected rejection type "+why);String m=String.valueOf(why.getMessage());require(Arrays.stream(term.split("\\|")).anyMatch(m::contains),"unexpected message "+m);log(filename+" rejected before installer: "+m);}
 }
 void receiver()throws Exception{
  try(Socket s=new Socket()){s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(),t.coordinatorPort),5000);s.setSoTimeout(250000);DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
   out.writeUTF("R:"+t.ticket);out.flush();t.auth(in,"S:");String peer=in.readUTF(),group=in.readUTF();require(!peer.equals(h.self()),"same UID identity");t.separateUid(NotesPairAcceptance.A);setup(group);int port=in.readInt();String lan=in.readUTF();h.connect();
   long natural=SystemClock.elapsedRealtime()+2500;while(!h.online(peer)&&SystemClock.elapsedRealtime()<natural)SystemClock.sleep(80);
   if(!h.online(peer)){log("Synthetic AVD loopback endpoint supplied; real session ID and authenticated peer are checked");Object w=NotesPairAcceptance.field(h,"wire");Method dial=SpaceWire.class.getDeclaredMethod("direct",Socket.class,String.class,String.class,String.class,InetSocketAddress.class,boolean.class);dial.setAccessible(true);
    Thread th=new Thread(()->{try{dial.invoke(w,new Socket(),null,lan,peer,new InetSocketAddress(InetAddress.getLoopbackAddress(),port),false);}catch(Exception ignored){}});th.setDaemon(true);th.start();}
   await(()->h.online(peer)&&h.linkedDevices().containsKey(peer),"no authenticated real peer",25000);
   testInstall("local","LocalProbe.apk",h.self(),"pro.veor.fixture.localprobe");
   // The old baseline may have cached the failed remote APK. Re-fetch it under
   // the candidate so success cannot be attributed to an earlier local cache.
   if(!base){await(()->pick("RemoteProbe.apk",peer)!=null,"remote absent",20000);SpaceFile prior=pick("RemoteProbe.apk",peer);if(h.cached(prior))h.discard(prior);require(!h.cached(prior),"remote cache not empty at start");}
   testInstall("remote","RemoteProbe.apk",peer,"pro.veor.fixture.remoteprobe");
   if(!base){bad("Corrupt.apk","читается");bad("Unsigned.apk","читается|Подпись");bad("TooNew.apk","читается|новую");}
   out.writeInt(101);out.flush();require(in.readInt()==101,"source did not confirm");
  }
 }
}