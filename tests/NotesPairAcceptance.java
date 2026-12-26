package pro.veor.notes;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.net.*;
import android.os.*;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Two separate disposable Android UIDs and app stores, one emulator. No personal package.
 * The camera driver is simulated: its successful result is decoded from the real invite's pixels.
 * Neither the QR nor the group value is written to a log, screenshot, test report or file. */
public final class NotesPairAcceptance extends Instrumentation {
    static final String A="pro.veor.notes.pairqaa", B="pro.veor.notes.pairqab";
    static final String TITLE="Visible synthetic note", BODY="Visible test text 42", PRIVATE="Locked synthetic", LINK="Private link";
    Context ctx; SpaceHub hub;String ticket;int coordinatorPort;
    public void onCreate(Bundle args){super.onCreate(args);ticket=args.getString("fixture_ticket","");coordinatorPort=Integer.parseInt(args.getString("fixture_port","0"));start();}
    static void need(boolean yes,String what){if(!yes)throw new AssertionError(what);}
    static void await(BooleanSupplier done,String what)throws Exception{
        long end=SystemClock.elapsedRealtime()+12000;
        while(!done.getAsBoolean()){need(SystemClock.elapsedRealtime()<end,what);Thread.sleep(100);}
    }
    static Object field(Object o,String name)throws Exception{
        Field f=o.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(o);
    }
    static <T> T view(View v,Class<T> cls,String text){
        if(cls.isInstance(v)&&(text==null||v instanceof TextView&&text.contentEquals(((TextView)v).getText())||text.contentEquals(v.getContentDescription()==null?"":v.getContentDescription())))return cls.cast(v);
        if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){T r=view(g.getChildAt(i),cls,text);if(r!=null)return r;}}
        return null;
    }
    <T>T ui(Callable<T> fn)throws Exception{FutureTask<T> t=new FutureTask<>(fn);runOnMainSync(t);return t.get(4,TimeUnit.SECONDS);}
    SpaceDevices devices(){return (SpaceDevices)startActivitySync(new Intent(ctx,SpaceDevices.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));}
    void cta(SpaceDevices d,String label)throws Exception{
        ui(()->{TextView b=view(d.getWindow().getDecorView(),TextView.class,label);
            Rect r=new Rect();int min=Math.round(48*d.getResources().getDisplayMetrics().density);
            need(b!=null&&b.isEnabled()&&b.isClickable()&&b.getGlobalVisibleRect(r)&&r.height()>=min&&r.width()>=min,"Visible touch target: "+label);
            need(b.performClick(),"Click "+label);return null;});
    }
    void denied(String id,long item,long revision)throws Exception{
        try{hub.readPeerNotes(id,item,0,revision);throw new AssertionError("Unexpected read access");}
        catch(IOException expected){}
    }
    String invite(SpaceDevices d)throws Exception{
        ActivityMonitor opening=addMonitor(SpacePair.class.getName(),null,false);
        cta(d,"Добавить устройство");Activity p=waitForMonitorWithTimeout(opening,7000);removeMonitor(opening);
        need(p!=null,"Invite UI did not open");waitForIdleSync();
        String modern=decodeInvitation(p);
        // Current local invitations carry a separately authorized notes scope.
        // Confirm the actual modern QR, then exercise the explicit legacy
        // compatibility action to retain the original independent read-only
        // privacy/consent/revocation scenario below. Never print either QR.
        NotesLanInvite value=NotesLanInvite.parse(modern);
        need(value.group.text.equals(hub.code())&&value.owner.equals(hub.self())
                &&!value.notes.text.equals(value.group.text),"Incorrect displayed notes invitation");
        ui(()->{Button old=view(p.getWindow().getDecorView(),Button.class,"QR для старой версии");
            need(old!=null&&old.isShown()&&old.isEnabled()&&old.performClick(),"Missing legacy compatibility QR");
            return null;});
        waitForIdleSync();
        String q=decodeInvitation(p);
        need(q.startsWith("NOTES1:")&&q.substring(7).equals(hub.code()),"Incorrect displayed legacy invitation");
        ui(()->{p.finish();return null;});waitForIdleSync();return q;
    }
    String decodeInvitation(Activity p)throws Exception{
        Bitmap bitmap=ui(()->{ImageView iv=view(p.getWindow().getDecorView(),ImageView.class,null);
            need(iv!=null&&iv.getDrawable() instanceof BitmapDrawable,"No invitation pixels");return ((BitmapDrawable)iv.getDrawable()).getBitmap();});
        int w=bitmap.getWidth(),h=bitmap.getHeight();int[] rgb=new int[w*h];
        bitmap.getPixels(rgb,0,w,0,0,w,h);
        return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(w,h,rgb)))).getText();
    }
    void confirm(String caption)throws Exception{
        await(()->{AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();if(root==null)return false;
            for(AccessibilityNodeInfo n:root.findAccessibilityNodeInfosByText(caption))
                if(caption.equalsIgnoreCase(n.getText()==null?"":n.getText().toString())&&n.isEnabled()&&n.isClickable()&&n.performAction(AccessibilityNodeInfo.ACTION_CLICK))return true;
            return false;},"Missing pairing confirmation");
    }
    boolean onScreen(String text){
        AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();if(root==null||!ctx.getPackageName().contentEquals(root.getPackageName()==null?"":root.getPackageName()))return false;
        for(AccessibilityNodeInfo n:root.findAccessibilityNodeInfosByText(text))if(text.contentEquals(n.getText()==null?"":n.getText())&&n.isVisibleToUser())return true;return false;
    }
    void openRemote(SpaceDevices d,String owner)throws Exception{
        // adf454fe deliberately retired the legacy peer-card shortcut when
        // replicated notes became the primary experience. Its transient
        // component still handles authorized reads, so exercise that *same
        // real Dialog* as an isolated fixture rather than restoring the
        // removed button or dropping the render/revocation assertions.
        await(()->onScreen("Мои устройства"),"Current paired device UI missing");
        need(!onScreen("Открыть заметки"),"Retired read-only shortcut unexpectedly returned");
        ui(()->{SpaceNoteBrowser browser=new SpaceNoteBrowser(d,hub,owner);
            Field f=SpaceDevices.class.getDeclaredField("notebook");f.setAccessible(true);f.set(d,browser);
            browser.show();return null;});
        confirm(TITLE);
        await(()->onScreen(BODY),"Read-only note text did not render");
    }
    void scan(SpaceDevices d,String encoded)throws Exception{
        String actual=encoded.startsWith(NotesLanInvite.PREFIX)?encoded:new SpaceCode(encoded.substring(7)).text;
        Intent scanResult=new Intent().putExtra("code",actual);
        ActivityMonitor camera=addMonitor(SpaceCamera.class.getName(),new ActivityResult(Activity.RESULT_OK,scanResult),true);
        cta(d,"Сканировать QR");
        confirm("Подключить");await(()->!hub.code().isEmpty(),"Group was not accepted");
        need(camera.getHits()==1,"Camera result not consumed by pairing UI");removeMonitor(camera);
    }
    void separateUid(String other)throws Exception{
        need(ctx.getPackageManager().getApplicationInfo(other,0).uid!=android.os.Process.myUid(),"Fixture UID mismatch");
    }
    void auth(DataInputStream in,String side)throws IOException{
        if(!java.security.MessageDigest.isEqual((side+ticket).getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                    in.readUTF().getBytes(java.nio.charset.StandardCharsets.US_ASCII)))throw new IOException("Wrong disposable peer");
    }
    void source()throws Exception{
        separateUid(B);try(ServerSocket endpoint=new ServerSocket(0,1,InetAddress.getLoopbackAddress());Store db=new Store(ctx)){
            endpoint.setSoTimeout(45000);
            long row=db.create(1,TITLE,BODY),secret=db.create(1,PRIVATE,"No remote visibility");
            db.getWritableDatabase().execSQL("UPDATE notes SET protected_note=1 WHERE id=?",new Object[]{secret});
            db.create(0,LINK,"https://invalid.example/qa");
            SpaceDevices d=devices();String qr=invite(d);need(!hub.notesShared(),"Default is not private");
            hub.connect();Object wire=field(hub,"wire");await(()->{try{return field(wire,"listener")!=null;}catch(Exception e){throw new AssertionError(e);}},"Missing LAN listener");
            Bundle ready=new Bundle();ready.putString("phase","ready-source");ready.putInt("port",endpoint.getLocalPort());sendStatus(1,ready);
            try(Socket s=endpoint.accept()){
                s.setSoTimeout(35000);DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
                auth(in,"receiver:");out.writeUTF("source:"+ticket);
                out.writeUTF(hub.self());out.writeUTF(qr);out.writeInt(((ServerSocket)field(wire,"listener")).getLocalPort());out.writeUTF((String)field(wire,"lanId"));out.flush();
                need(in.readInt()==1,"Missing paired/pre-consent check");
                need(hub.shareNotes(true,hub.session()),"Consent failed");
                out.writeLong(row);out.writeLong(db.get(row).changed);out.writeLong(secret);out.writeLong(db.get(secret).changed);out.flush();
                need(in.readInt()==2,"Missing authorized view check");
                need(hub.shareNotes(false,hub.session()),"Revocation failed");out.writeInt(3);out.flush();
                need(in.readInt()==4,"Missing revocation check");
                need(BODY.equals(db.get(row).body),"Published note changed");
                NotesLanInvite modern=NotesLanInvite.current(ctx);
                need(modern!=null&&modern.group.text.equals(hub.code()),"Current invitation binding lost");
                out.writeUTF(modern.text());out.flush();
                need(in.readInt()==5,"Modern pairing confirmation did not complete");
            }
        }
    }
    void receiver()throws Exception{
        separateUid(A);try(Socket s=new Socket();Store db=new Store(ctx)){
            s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(),coordinatorPort),5000);s.setSoTimeout(35000);
            DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
            out.writeUTF("receiver:"+ticket);out.flush();auth(in,"source:");
            String owner=in.readUTF(),qr=in.readUTF();int port=in.readInt();String lan=in.readUTF();
            need(!hub.self().equals(owner)&&hub.code().isEmpty()&&!hub.peerNotes(owner),"Unpaired receiver unexpectedly linked");
            denied(owner,0,0);SpaceDevices d=devices();scan(d,qr);need(hub.code().equals(qr.substring(7)),"Pairing mismatch");
            // If DNS-SD doesn't loop back across apps on an AVD, give the regular direct-I/O
            // handler the already-discovered fixture address. Actual group authentication,
            // frames, routes, sharing permissions and SQLite reads are NOT stubbed.
            hub.connect();Object w=field(hub,"wire");if(!hub.online(owner)){Method dial=SpaceWire.class.getDeclaredMethod("direct",Socket.class,String.class,InetSocketAddress.class);dial.setAccessible(true);
                Thread link=new Thread(()->{try{dial.invoke(w,new Socket(),lan,new InetSocketAddress(InetAddress.getLoopbackAddress(),port));}catch(Exception ignored){}});link.setDaemon(true);link.start();}
            await(()->hub.online(owner),"Separate authenticated identities never connected");
            need(!hub.peerNotes(owner),"Notes already shared after pairing");denied(owner,0,0);out.writeInt(1);out.flush();
            long row=in.readLong(),rev=in.readLong(),secret=in.readLong(),secretRev=in.readLong();
            await(()->hub.peerNotes(owner),"Consent was not announced");
            DataInputStream page=new DataInputStream(new ByteArrayInputStream(hub.readPeerNotes(owner,0,0,0)));
            need(page.readUnsignedByte()==1&&!page.readBoolean()&&page.readLong()==row&&page.readLong()==rev&&TITLE.equals(page.readUTF())&&page.available()==0,"Wrong note catalogue or private metadata exposed");
            DataInputStream body=new DataInputStream(new ByteArrayInputStream(hub.readPeerNotes(owner,row,0,rev)));
            need(!body.readBoolean()&&TITLE.equals(body.readUTF())&&BODY.equals(body.readUTF())&&body.available()==0,"Wrong remote note text");
            denied(owner,secret,secretRev);openRemote(d,owner);need(db.get(row)==null,"Remote note persisted locally");
            out.writeInt(2);out.flush();need(in.readInt()==3,"Missing revocation event");
            await(()->!hub.peerNotes(owner),"Consent revocation did not propagate");denied(owner,row,rev);
            await(()->onScreen("Мои устройства")&&!onScreen(BODY),"Revoked content remained onscreen");
            out.writeInt(4);out.flush();
            // Enroll through the current primary QR, not the retired shortcut.
            // A legacy pairing grants no notes journal capability until this consent.
            need(NotesLanInvite.current(ctx)==null,"Legacy pairing silently enrolled notes replication");
            String modern=in.readUTF();NotesLanInvite expected=NotesLanInvite.parse(modern);
            need(expected.owner.equals(owner)&&expected.group.text.equals(hub.code()),"Modern invitation has wrong owner/group");
            scan(d,modern);
            await(()->{NotesLanInvite persisted=NotesLanInvite.current(ctx);return persisted!=null&&persisted.text().equals(expected.text());},"Modern QR consent/binding not saved");
            out.writeInt(5);out.flush();
        }
    }
    public void onStart(){
        super.onStart();Bundle result=new Bundle();
        try{need(ticket.matches("[0-9a-f]{64}"),"Missing one-off fixture authorization");ctx=getTargetContext();need(A.equals(ctx.getPackageName())||B.equals(ctx.getPackageName()),"Unexpected test package");hub=SpaceHub.get(ctx);
            if(A.equals(ctx.getPackageName()))source();else receiver();
            result.putString("result","PASS Notes pairing fixture");finish(Activity.RESULT_OK,result);
        }catch(Throwable failure){result.putString("result","FAIL "+failure.getClass().getSimpleName());
            if(failure instanceof AssertionError)result.putString("assertion",failure.getMessage());
            StringBuilder where=new StringBuilder();for(StackTraceElement line:failure.getStackTrace())if(line.getClassName().equals(getClass().getName()))where.append(line.getMethodName()).append(":").append(line.getLineNumber()).append(" ");result.putString("where",where.toString());
            finish(Activity.RESULT_CANCELED,result);}
    }
}
