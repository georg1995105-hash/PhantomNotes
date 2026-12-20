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
    static final String TITLE="Visible synthetic note", PRIVATE="Locked synthetic", LINK="Private link";
    static final String BODY=String.join(" ",java.util.Collections.nCopies(14,"Visible synthetic test text."))+" END OF FULL TEXT";
    static final String LOCAL="Local fixture note", LOCAL_BODY="Keep this receiver original";
    Context ctx; SpaceHub hub;String ticket;int coordinatorPort;
    public void onCreate(Bundle args){super.onCreate(args);ticket=args.getString("fixture_ticket","");coordinatorPort=Integer.parseInt(args.getString("fixture_port","0"));start();}
    static void need(boolean yes,String what){if(!yes)throw new AssertionError(what);}
    static void await(BooleanSupplier done,String what)throws Exception{
        await(done,what,12000);
    }
    static void await(BooleanSupplier done,String what,long millis)throws Exception{
        long end=SystemClock.elapsedRealtime()+millis;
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
    <T>T ui(Callable<T> fn)throws Exception{
        FutureTask<T> task=new FutureTask<>(fn);runOnMainSync(task);
        try{return task.get(4,TimeUnit.SECONDS);}
        catch(ExecutionException wrapped){
            Throwable cause=wrapped.getCause();
            if(cause instanceof Error)throw (Error)cause;
            if(cause instanceof Exception)throw (Exception)cause;
            throw wrapped;
        }
    }
    void awaitUi(Callable<Boolean> done,String failure)throws Exception{
        long deadline=SystemClock.elapsedRealtime()+12000;
        while(!ui(done)){need(SystemClock.elapsedRealtime()<deadline,failure);Thread.sleep(100);}
    }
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
    Activity openInvite(SpaceDevices d)throws Exception{
        ActivityMonitor opening=addMonitor(SpacePair.class.getName(),null,false);
        cta(d,"Добавить устройство");Activity p=waitForMonitorWithTimeout(opening,7000);removeMonitor(opening);
        need(p!=null,"Invite UI did not open");waitForIdleSync();
        return p;
    }
    String readInvite(Activity p)throws Exception{
        Bitmap bitmap=ui(()->{ImageView iv=view(p.getWindow().getDecorView(),ImageView.class,null);
            need(iv!=null&&iv.getDrawable() instanceof BitmapDrawable,"No invitation pixels");return ((BitmapDrawable)iv.getDrawable()).getBitmap();});
        int w=bitmap.getWidth(),h=bitmap.getHeight();int[] rgb=new int[w*h];
        bitmap.getPixels(rgb,0,w,0,0,w,h);
        String q=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(w,h,rgb)))).getText();
        need(q.startsWith("NOTES1:")&&q.substring(7).equals(hub.code()),"Incorrect displayed invitation");
        return q;
    }
    String invite(SpaceDevices d)throws Exception{
        Activity p=openInvite(d);String q=readInvite(p);
        ui(()->{p.finish();return null;});waitForIdleSync();return q;
    }
    void confirm(String caption)throws Exception{
        await(()->{AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();if(root==null)return false;
            for(AccessibilityNodeInfo n:root.findAccessibilityNodeInfosByText(caption))
                if(caption.equalsIgnoreCase(n.getText()==null?"":n.getText().toString())&&n.isEnabled()&&n.isClickable()&&n.performAction(AccessibilityNodeInfo.ACTION_CLICK))return true;
            return false;},"Missing pairing confirmation");
    }
    void confirmRetention()throws Exception{
        await(()->{
            AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();
            if(root==null||!A.contentEquals(root.getPackageName()==null?"":root.getPackageName()))return false;
            boolean disclosed=false;
            for(AccessibilityNodeInfo n:root.findAccessibilityNodeInfosByText("без")){
                CharSequence raw=n.getText();
                if(!n.isVisibleToUser()||raw==null)continue;
                String text=raw.toString().toLowerCase(java.util.Locale.ROOT);
                if(text.contains("сохран")&&(text.contains("без интернета")||text.contains("без сети")
                        ||text.contains("без подключения")||text.contains("без связи")))disclosed=true;
            }
            if(!disclosed)return false;
            for(AccessibilityNodeInfo n:root.findAccessibilityNodeInfosByText("Разрешить"))
                if("Разрешить".equalsIgnoreCase(n.getText()==null?"":n.getText().toString())
                        &&n.isEnabled()&&n.isClickable()&&n.performAction(AccessibilityNodeInfo.ACTION_CLICK))return true;
            return false;
        },"Missing informed source-side save/offline confirmation on the original switch");
    }
    void noObsoleteRows(SpaceDevices devices)throws Exception{
        ui(()->{
            View decor=devices.getWindow().getDecorView();
            need(view(decor,TextView.class,"Мои устройства")!=null,"Missing existing device screen");
            for(String removed:new String[]{"Открыть заметки","Показывать мои заметки",
                    "Показывать мои заметки · только онлайн","Сохранять мои заметки на других устройствах"})
                need(view(decor,TextView.class,removed)==null,"Obsolete standalone notes row is still shown: "+removed);
            return null;
        });
    }
    void selectSourceAccessItem(String label)throws Exception{
        await(()->{
            AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();
            if(root==null||!A.contentEquals(root.getPackageName()==null?"":root.getPackageName()))return false;
            for(AccessibilityNodeInfo row:root.findAccessibilityNodeInfosByText(label)){
                if(row.getText()==null||!label.contentEquals(row.getText())||!row.isVisibleToUser())continue;
                AccessibilityNodeInfo node=row;
                for(int depth=0;depth<4&&node!=null;depth++,node=node.getParent())
                    if(node.isClickable()&&node.isEnabled()&&node.performAction(AccessibilityNodeInfo.ACTION_CLICK))return true;
            }
            return false;
        },"Could not choose the note-sharing permission from access settings");
    }
    void grantWithUi(DataInputStream in,DataOutputStream out)throws Exception{
        SpaceDevices page=devices();
        try{
            noObsoleteRows(page);
            ui(()->{
                ImageButton access=view(page.getWindow().getDecorView(),ImageButton.class,"Настройки доступа");
                need(access!=null&&access.isShown()&&access.performClick(),"Could not open existing access settings");
                return null;
            });
            need(!hub.notesCopiesShared(),"Copy access was granted before informed approval");
            out.writeInt(20);out.flush();
            need(in.readInt()==21,"Receiver could not see source disclosure");
            await(hub::notesCopiesShared,"Approved access option did not allow retained copies");
            need(hub.notesShared(),"The same approval must also grant live sharing");
        }finally{
            ui(()->{page.finish();return null;});
        }
    }
    boolean onScreen(String text){
        AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();if(root==null||!ctx.getPackageName().contentEquals(root.getPackageName()==null?"":root.getPackageName()))return false;
        for(AccessibilityNodeInfo n:root.findAccessibilityNodeInfosByText(text))if(text.contentEquals(n.getText()==null?"":n.getText())&&n.isVisibleToUser())return true;return false;
    }
    MainActivity notes(){
        return (MainActivity)startActivitySync(new Intent(ctx,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
    void openShared(MainActivity home,String title,String body)throws Exception{
        await(()->onScreen(title),"Shared card did not appear in the existing Notes tab");
        need(!onScreen(body),"Expanded text was already visible in the collapsed preview");
        ui(()->{
            ListView list=view(home.getWindow().getDecorView(),ListView.class,null);
            need(list!=null,"Missing existing notes list");
            for(int i=0;i<list.getChildCount();i++){
                View card=list.getChildAt(i);
                if(view(card,TextView.class,title)==null)continue;
                int position=list.getFirstVisiblePosition()+i;
                need(list.performItemClick(card,position,list.getItemIdAtPosition(position)),"Shared card not actionable");
                return null;
            }
            throw new AssertionError("Shared card was not visible in list");
        });
        await(()->onScreen(body)&&onScreen("Заметки"),"Full note did not render inside Notes");
        need(!onScreen("Заметки устройства")&&!onScreen(PRIVATE)&&!onScreen(LINK),"An obsolete modal or a private row is visible");
        ui(()->{
            TextView detail=view(home.getWindow().getDecorView(),TextView.class,body);
            need(detail!=null&&detail.isTextSelectable(),"Expanded read-only note does not allow text selection");
            need((home.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0,
                    "Peer note lost screenshot protection in the existing tab");
            need(detail.getText() instanceof android.text.Spannable,"No selection buffer for peer note");
            android.text.Selection.setSelection((android.text.Spannable)detail.getText(),0,17);
            need(detail.onTextContextMenuItem(android.R.id.copy),"Copy action failed for selected text");
            android.content.ClipboardManager clipboard=ctx.getSystemService(android.content.ClipboardManager.class);
            ClipData value=clipboard==null?null:clipboard.getPrimaryClip();
            need(value!=null&&body.substring(0,17).contentEquals(value.getItemAt(0).getText()),"Wrong selected text in clipboard");
            need(value.getDescription().getExtras()!=null
                    &&value.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"),
                    "Copied note text did not receive sensitive clipboard flag");
            clipboard.clearPrimaryClip();
            return null;
        });
    }
    File savedCopy(String peer){
        File[] groups=ctx.getNoBackupFilesDir().listFiles((root,name)->name.startsWith("space-peer-notes-v1-"));
        if(groups!=null)for(File group:groups){
            File file=new File(group,peer+".notes");
            if(file.isFile())return file;
        }
        return null;
    }
    void dial(String lan,int port)throws Exception{
        Object wire=field(hub,"wire");
        Method direct=SpaceWire.class.getDeclaredMethod("direct",Socket.class,String.class,InetSocketAddress.class);
        direct.setAccessible(true);
        Thread link=new Thread(()->{try{direct.invoke(wire,new Socket(),lan,new InetSocketAddress(InetAddress.getLoopbackAddress(),port));}catch(Exception ignored){}});
        link.setDaemon(true);link.start();
    }
    void scan(SpaceDevices d,String encoded)throws Exception{scan(d,encoded,"Подключить");}
    void scan(SpaceDevices d,String encoded,String decision)throws Exception{
        Intent scanResult=new Intent().putExtra("code",new SpaceCode(encoded.substring(7)).text);
        ActivityMonitor camera=addMonitor(SpaceCamera.class.getName(),new ActivityResult(Activity.RESULT_OK,scanResult),true);
        try{
            cta(d,"Сканировать QR");confirm(decision);
            if("Отмена".equals(decision)){
                await(()->onScreen("Мои устройства"),"Cancelled pairing did not close");
                need(hub.code().isEmpty()&&!hub.notesCopiesShared(),"Cancelled QR decision created a grant or a pairing");
            }else await(()->!hub.code().isEmpty(),"Group was not accepted");
            need(camera.getHits()==1,"Camera result not consumed by pairing UI");
        }finally{removeMonitor(camera);}
    }
    void resetPair()throws Exception{
        ui(()->{SpacePair.disconnect(hub);return null;});waitForIdleSync();
        need(hub.code().isEmpty()&&!hub.notesCopiesShared(),"Fresh pairing fixture was not reset");
    }
    void sendRoute(DataOutputStream out,String q)throws Exception{
        hub.connect();Object wire=field(hub,"wire");
        await(()->{try{return field(wire,"listener")!=null;}catch(Exception e){throw new AssertionError(e);}},"Missing fresh QR listener");
        out.writeUTF(q);out.writeInt(((ServerSocket)field(wire,"listener")).getLocalPort());out.writeUTF((String)field(wire,"lanId"));out.flush();
    }
    void invitationButton(Activity p,String label)throws Exception{
        ui(()->{
            Button action=view(p.getWindow().getDecorView(),Button.class,label);
            need(action!=null&&action.isShown()&&action.isEnabled()&&action.performClick(),"Missing invitation action: "+label);
            return null;
        });
    }
    void sourceQrChoices(DataInputStream in,DataOutputStream out,String receiver)throws Exception{
        resetPair();
        SpaceDevices pausedPage=devices();Activity paused=openInvite(pausedPage);String pausedQr=readInvite(paused);
        invitationButton(paused,"Делиться после подключения");
        need(!hub.notesCopiesShared(),"Inviter authorized before a peer authenticated");
        invitationButton(paused,"Закрыть");
        ui(()->{pausedPage.finish();return null;});waitForIdleSync();
        need(!hub.notesCopiesShared(),"Closing the inviter's pending choice granted notes");
        sendRoute(out,pausedQr);
        need(in.readInt()==16,"Missing fresh receiver QR approval check");
        await(()->hub.peerAllowsNoteCopies(receiver),"Fresh receiver QR option did not advertise its authorized copies");
        need(!hub.notesCopiesShared(),"Previously closed inviter choice granted when a peer arrived");
        out.writeInt(17);out.flush();
        need(in.readInt()==18,"Missing reset for separate fresh inviter test");
        resetPair();
        SpaceDevices page=devices();Activity invitation=openInvite(page);String q=readInvite(invitation);
        invitationButton(invitation,"Делиться после подключения");
        need(!hub.notesCopiesShared(),"Inviter authorized before a peer authenticated");
        sendRoute(out,q);
        await(()->hub.online(receiver)&&hub.notesCopiesShared(),"Inviter QR opt-in did not save after peer authentication");
        need(!hub.peerAllowsNoteCopies(receiver),"Inviter grant silently granted access in the opposite direction");
        ui(()->{page.finish();return null;});
        out.writeInt(19);out.flush();
        need(in.readInt()==22,"Missing receiver confirmation of inviter grant");
    }
    void receiverQrChoices(DataInputStream in,DataOutputStream out,String source,MainActivity home)throws Exception{
        ui(()->{home.finish();return null;});
        String q=in.readUTF();int port=in.readInt();String lan=in.readUTF();
        SpaceDevices d=devices();
        scan(d,q,"Отмена");
        scan(d,q,"Подключить и делиться");
        need(hub.code().equals(q.substring(7)),"Fresh share choice did not join the right group");
        if(!hub.online(source))dial(lan,port);
        await(()->hub.online(source)&&hub.notesCopiesShared(),"Receiver QR opt-in did not save after peer authentication");
        need(!hub.peerAllowsNoteCopies(source),"Closing pending inviter QR leaked notes after new join");
        out.writeInt(16);out.flush();
        need(in.readInt()==17,"Missing source confirmation of receiver grant");
        ui(()->{d.finish();return null;});resetPair();
        out.writeInt(18);out.flush();
        String invite=in.readUTF();int sourcePort=in.readInt();String sourceLan=in.readUTF();
        // Keep the consent screen in the other UID foreground. This fixture-side
        // peer enrolment has no note consent; its real wire authenticates normally.
        need(hub.code().isEmpty(),"Inviter test reused an active group");
        hub.change(new SpaceCode(invite.substring(7)).text);hub.connect();
        if(!hub.online(source))dial(sourceLan,sourcePort);
        need(in.readInt()==19,"Missing source check after inviter selected sharing");
        await(()->hub.peerAllowsNoteCopies(source),"Authorized inviter grant did not reach its peer");
        need(!hub.notesCopiesShared(),"Joining for the inviter test enabled reciprocal sharing");
        out.writeInt(22);out.flush();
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
            endpoint.setSoTimeout(60000);
            long row=db.create(1,TITLE,BODY),secret=db.create(1,PRIVATE,"No remote visibility");
            db.getWritableDatabase().execSQL("UPDATE notes SET protected_note=1 WHERE id=?",new Object[]{secret});
            db.create(0,LINK,"https://invalid.example/qa");
            SpaceDevices d=devices();String qr=invite(d);noObsoleteRows(d);
            need(!hub.notesShared()&&!hub.notesCopiesShared(),"Default is not private");
            ui(()->{d.finish();return null;});
            hub.connect();Object wire=field(hub,"wire");await(()->{try{return field(wire,"listener")!=null;}catch(Exception e){throw new AssertionError(e);}},"Missing LAN listener");
            Bundle ready=new Bundle();ready.putString("phase","ready-source");ready.putInt("port",endpoint.getLocalPort());sendStatus(1,ready);
            try(Socket s=endpoint.accept()){
                s.setSoTimeout(66000);DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
                auth(in,"receiver:");out.writeUTF("source:"+ticket);
                out.writeUTF(hub.self());out.writeUTF(qr);out.writeInt(((ServerSocket)field(wire,"listener")).getLocalPort());out.writeUTF((String)field(wire,"lanId"));out.flush();
                String pairedReceiver=in.readUTF();
                need(pairedReceiver.matches("[a-f0-9]{32}")&&in.readInt()==1,"Missing paired/pre-consent check");
                await(()->hub.online(pairedReceiver),"Receiver was not authenticated at the source");
                // Recreate the old persisted online-only preference; the new UI never writes this state for new grants.
                need(hub.shareNotes(true,hub.session())&&!hub.notesCopiesShared(),"Could not seed legacy online-only grant");
                out.writeLong(row);out.writeLong(db.get(row).changed);out.writeLong(secret);out.writeLong(db.get(secret).changed);out.flush();
                need(in.readInt()==2,"Missing authorized live-only check");
                grantWithUi(in,out);
                out.writeInt(3);out.flush();
                need(in.readInt()==4,"Missing online copy check");
                hub.disconnect();
                out.writeInt(5);out.flush();
                need(in.readInt()==6,"Missing offline copy check");
                hub.connect();Object fresh=field(hub,"wire");
                await(()->{try{return field(fresh,"listener")!=null;}catch(Exception e){throw new AssertionError(e);}},"Missing source listener after reconnect");
                out.writeInt(((ServerSocket)field(fresh,"listener")).getLocalPort());out.writeUTF((String)field(fresh,"lanId"));out.flush();
                need(in.readInt()==7,"Missing reconnect check");
                db.getWritableDatabase().execSQL("UPDATE notes SET protected_note=1 WHERE id=?",new Object[]{row});
                need(db.get(row).secure,"Fixture failed to protect a published row");
                out.writeInt(8);out.flush();
                need(in.readInt()==9,"Missing protected-copy removal check");
                db.getWritableDatabase().execSQL("UPDATE notes SET protected_note=0 WHERE id=?",new Object[]{row});
                out.writeInt(10);out.flush();
                need(in.readInt()==11,"Missing restored copy check");
                need(hub.shareNotes(false,hub.session()),"Revocation failed");out.writeInt(12);out.flush();
                need(in.readInt()==13,"Missing revocation check");
                grantWithUi(in,out);
                out.writeInt(14);out.flush();need(in.readInt()==15,"Missing receiver unpair check");
                need(BODY.equals(db.get(row).body),"Published note changed");
                sourceQrChoices(in,out,pairedReceiver);
            }
        }
    }
    void receiver()throws Exception{
        separateUid(A);try(Socket s=new Socket();Store db=new Store(ctx)){
            s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(),coordinatorPort),5000);s.setSoTimeout(66000);
            DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
            out.writeUTF("receiver:"+ticket);out.flush();auth(in,"source:");
            String owner=in.readUTF(),qr=in.readUTF();int port=in.readInt();String lan=in.readUTF();
            need(!hub.self().equals(owner)&&hub.code().isEmpty()&&!hub.peerNotes(owner),"Unpaired receiver unexpectedly linked");
            denied(owner,0,0);SpaceDevices d=devices();scan(d,qr);need(hub.code().equals(qr.substring(7)),"Pairing mismatch");
            // If DNS-SD doesn't loop back across apps on an AVD, give the regular direct-I/O
            // handler the already-discovered fixture address. Actual group authentication,
            // frames, routes, sharing permissions and SQLite reads are NOT stubbed.
            hub.connect();if(!hub.online(owner))dial(lan,port);
            await(()->hub.online(owner),"Separate authenticated identities never connected");noObsoleteRows(d);
            need(!hub.peerNotes(owner),"Notes already shared after pairing");denied(owner,0,0);out.writeUTF(hub.self());out.writeInt(1);out.flush();
            long row=in.readLong(),rev=in.readLong(),secret=in.readLong(),secretRev=in.readLong();
            await(()->hub.peerNotes(owner),"Consent was not announced");
            waitForIdleSync();noObsoleteRows(d);
            DataInputStream page=new DataInputStream(new ByteArrayInputStream(hub.readPeerNotes(owner,0,0,0)));
            need(page.readUnsignedByte()==1&&!page.readBoolean()&&page.readLong()==row&&page.readLong()==rev&&TITLE.equals(page.readUTF())&&page.available()==0,"Wrong note catalogue or private metadata exposed");
            DataInputStream body=new DataInputStream(new ByteArrayInputStream(hub.readPeerNotes(owner,row,0,rev)));
            need(!body.readBoolean()&&TITLE.equals(body.readUTF())&&BODY.equals(body.readUTF())&&body.available()==0,"Wrong remote note text");
            denied(owner,secret,secretRev);
            need(!hub.peerAllowsNoteCopies(owner)&&savedCopy(owner)==null,"Online-only consent created a persistent copy");
            long local=db.create(1,LOCAL,LOCAL_BODY);
            need(local==row,"Expected colliding source and local note IDs in independent databases");
            MainActivity home=notes();
            ui(()->{d.finish();return null;});
            await(()->onScreen("Заметки")&&onScreen(LOCAL),"Preexisting receiver Notes UI or local note missing");
            await(()->hub.peerNoteCopy(owner,row)!=null&&onScreen(TITLE),"Online-only sharing lost its existing read functionality");
            need(savedCopy(owner)==null,"Online-only viewed card persisted data");
            out.writeInt(2);out.flush();
            need(in.readInt()==20,"Missing source legacy-upgrade prompt");
            selectSourceAccessItem("Доступ к моим заметкам");
            confirmRetention();out.writeInt(21);out.flush();
            need(in.readInt()==3,"Missing copy consent event");
            await(()->hub.peerAllowsNoteCopies(owner)&&hub.peerNoteCopy(owner,row)!=null&&savedCopy(owner)!=null,"No automatic persisted copy",52000);
            need(hub.peerNoteCopy(owner,secret)==null,"Protected note was copied");
            openShared(home,TITLE,BODY);
            NotesPairLayoutChecks.run(this,home);
            need(LOCAL_BODY.equals(db.get(local).body),"Remote note overwrote the local original sharing its ID");
            need(!new String(java.nio.file.Files.readAllBytes(savedCopy(owner).toPath()),java.nio.charset.StandardCharsets.ISO_8859_1).contains(BODY),"Private snapshot was written as plaintext");
            out.writeInt(4);out.flush();need(in.readInt()==5,"Missing offline event");
            await(()->!hub.online(owner),"Source did not go offline");
            need(hub.peerNoteCopy(owner,row)!=null&&savedCopy(owner)!=null,"Offline copy was lost on transport disconnect");
            String folder=savedCopy(owner).getParentFile().getName();
            SpacePeerNotes cold=new SpacePeerNotes(hub);
            cold.changeGroup(hub.code(),folder.substring("space-peer-notes-v1-".length()));
            await(()->cold.get(owner,row)!=null,"Cold offline store could not restore the encrypted copy");
            need(BODY.equals(cold.get(owner,row).body),"Wrong text in restored copy");
            need(onScreen(BODY)&&onScreen("Заметки"),"Offline note disappeared from the Notes tab");
            out.writeInt(6);out.flush();
            int reconnectPort=in.readInt();String reconnectLan=in.readUTF();if(!hub.online(owner))dial(reconnectLan,reconnectPort);
            await(()->hub.peerAllowsNoteCopies(owner),"Copy consent was not reannounced");
            out.writeInt(7);out.flush();need(in.readInt()==8,"Missing source protection event");
            denied(owner,row,rev);
            await(()->hub.peerNoteCopy(owner,row)==null&&savedCopy(owner)==null&&!onScreen(BODY),"Previously cached text remained after the source marked it protected",52000);
            out.writeInt(9);out.flush();need(in.readInt()==10,"Missing source restore event");
            await(()->hub.peerNoteCopy(owner,row)!=null&&savedCopy(owner)!=null,"Authorized note did not update after being unprotected",52000);
            out.writeInt(11);out.flush();need(in.readInt()==12,"Missing revocation event");
            await(()->!hub.peerNotes(owner)&&hub.peerNoteCopy(owner,row)==null&&savedCopy(owner)==null,"Revocation did not remove the copy");
            denied(owner,row,rev);
            await(()->onScreen("Заметки")&&onScreen(LOCAL)&&!onScreen(TITLE)&&!onScreen(BODY),"Revoked content remained onscreen or local note vanished");
            out.writeInt(13);out.flush();
            need(in.readInt()==20,"Missing fresh source consent prompt");
            selectSourceAccessItem("Доступ к моим заметкам");
            confirmRetention();out.writeInt(21);out.flush();
            need(in.readInt()==14,"Missing regrant");
            await(()->hub.peerNoteCopy(owner,row)!=null&&savedCopy(owner)!=null,"Regrant did not restore saved copy",52000);
            ui(()->{SpacePair.disconnect(hub);return null;});
            await(()->hub.code().isEmpty()&&hub.peerNoteCopy(owner,row)==null&&savedCopy(owner)==null,"Unpair did not purge cached note");
            need(LOCAL_BODY.equals(db.get(local).body),"Unpair altered local original");
            out.writeInt(15);out.flush();
            receiverQrChoices(in,out,owner,home);
        }
    }
    public void onStart(){
        super.onStart();Bundle result=new Bundle();
        try{need(ticket.matches("[0-9a-f]{64}"),"Missing one-off fixture authorization");ctx=getTargetContext();need(A.equals(ctx.getPackageName())||B.equals(ctx.getPackageName()),"Unexpected test package");hub=SpaceHub.get(ctx);
            if(A.equals(ctx.getPackageName()))source();else receiver();
            result.putString("result","PASS Notes pairing fixture");finish(Activity.RESULT_OK,result);
        }catch(Throwable failure){result.putString("result","FAIL "+failure.getClass().getSimpleName());
            if(failure instanceof AssertionError)result.putString("assertion",failure.getMessage());
            StringBuilder where=new StringBuilder();
            for(StackTraceElement line:failure.getStackTrace()){
                if(line.getClassName().equals(getClass().getName())||line.getClassName().equals(NotesPairLayoutChecks.class.getName()))
                    where.append(line.getClassName().substring(line.getClassName().lastIndexOf('.')+1))
                         .append('.').append(line.getMethodName()).append(':').append(line.getLineNumber()).append(' ');
            }
            result.putString("where",where.toString());
            finish(Activity.RESULT_CANCELED,result);}
    }
}
