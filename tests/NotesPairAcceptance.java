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
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** Two separate disposable Android UIDs and app stores, one emulator. No personal package.
 * The camera driver is simulated: its successful result is decoded from the real invite's pixels.
 * Neither the QR nor the group value is written to a log, screenshot, test report or file. */
public final class NotesPairAcceptance extends Instrumentation {
    static final String A="pro.veor.notes.pairqaa", B="pro.veor.notes.pairqab";
    static final String TITLE="Visible synthetic note", PRIVATE="Locked synthetic", LINK="Private link";
    static final String BODY=String.join(" ",java.util.Collections.nCopies(14,"Visible synthetic test text."))+" END OF FULL TEXT";
    static final String LOCAL="Local fixture note", LOCAL_BODY="Keep this receiver original";
    static final String BACKGROUND_TITLE="Synthetic note received in background";
    static final String BACKGROUND_BODY=String.join(" ",java.util.Collections.nCopies(14,"Ordinary synthetic background text."))+" END OF BACKGROUND COPY";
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
                if(text.contains("сохран")&&(text.contains("голосов")||text.contains("записи диктофона"))
                        &&text.contains("wav")&&text.contains("html")
                        &&text.contains("webp")&&text.contains("mp3")&&text.contains("1 мб")&&(!pdfSupported()||text.contains("pdf"))&&(text.contains("без интернета")||text.contains("без сети")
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
            need(!hub.notesInertShared(),"Original file access was granted before informed approval");
            out.writeInt(20);out.flush();
            need(in.readInt()==21,"Receiver could not see source disclosure");
            // The previous v4 grant already allows text copies. Accessibility acknowledges
            // the tap before the source Activity necessarily commits the new media consent.
            await(()->hub.notesShared()&&hub.notesCopiesShared()&&hub.notesPhotosShared()&&hub.notesVoiceShared()
                    &&hub.notesPdfShared()==pdfSupported()&&hub.notesWavShared()&&hub.notesHtmlShared()&&hub.notesExtrasShared()&&hub.notesInertShared(),
                    "The same approval must grant live sharing, retained text, photos and voice");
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
        openShared(home,title,body,()->true);
    }
    void openShared(MainActivity home,String title,String body,Callable<Boolean> readyContext)throws Exception{
        await(()->onScreen(title),"Shared card did not appear in the existing Notes tab");
        need(!onScreen(body),"Expanded text was already visible in the collapsed preview");
        AtomicReference<SpacePeerNotes.Note> opened=new AtomicReference<>();
        AtomicReference<String> readiness=new AtomicReference<>("window");
        long deadline=SystemClock.elapsedRealtime()+12000;
        while(!ui(()->{
            if(!home.hasWindowFocus()){readiness.set("Notes window not focused");return false;}
            ListView list=(ListView)field(home,"homeList");
            if(list==null||!list.isShown()||!list.isAttachedToWindow()){
                readiness.set("Notes list not visible");return false;
            }
            if(!readyContext.call()){
                readiness.set("the expected list context has not committed");return false;
            }
            readiness.set("no visible matching row");
            for(int i=0;i<list.getChildCount();i++){
                View card=list.getChildAt(i);
                TextView label=view(card,TextView.class,title);
                if(label==null||!label.isShown()||!label.getGlobalVisibleRect(new Rect()))continue;
                int position=list.getFirstVisiblePosition()+i;
                Object adapterItem=list.getItemAtPosition(position);
                Object tag=card.getTag();
                if(!(adapterItem instanceof SpacePeerNotes.Note)||tag==null||!"PeerCard".equals(tag.getClass().getSimpleName())){
                    readiness.set("matching label not backed by a peer card");continue;
                }
                SpacePeerNotes.Note note=(SpacePeerNotes.Note)adapterItem;
                // The title survives a scope update. Wait for the same immutable note in the drawn
                // child, adapter and Hub before clicking, rather than tapping the still-visible v8 row.
                if(!title.equals(note.title)||!body.equals(note.body)||!note.equals(field(tag,"bound"))
                        ||!note.equals(hub.peerNoteCopy(note.peer,note.id))){
                    readiness.set("visible snapshot not current");continue;
                }
                String key=note.peer+":"+note.id;
                need(!card.isActivated()&&!key.equals(field(home,"expandedPeerRow")),
                    "Fresh matching Notes row was already expanded");
                need(list.performItemClick(card,position,list.getItemIdAtPosition(position)),"Shared card not actionable");
                // Android dispatch success says nothing about whether the listener accepted a stale item.
                need(key.equals(field(home,"expandedPeerRow")),"Shared click dispatched without expansion; snapshot still current="
                        +note.equals(hub.peerNoteCopy(note.peer,note.id)));
                opened.set(note);
                return true; // one actionable click; a repeated click would close the card
            }
            return false;
        })){
            need(SystemClock.elapsedRealtime()<deadline,"Shared card not ready: "+readiness.get());
            Thread.sleep(100);
        }
        AtomicReference<String> rendered=new AtomicReference<>("card not laid out");
        deadline=SystemClock.elapsedRealtime()+12000;
        while(!ui(()->{
            ListView list=(ListView)field(home,"homeList");
            if(list==null||!list.isShown()){rendered.set("Notes list no longer visible");return false;}
            SpacePeerNotes.Note expected=opened.get();
            if(!(expected.peer+":"+expected.id).equals(field(home,"expandedPeerRow"))){
                rendered.set("selected row no longer expanded");return false;
            }
            SpacePeerNotes.Note current=hub.peerNoteCopy(expected.peer,expected.id);
            if(current==null||current.revision!=expected.revision||!title.equals(current.title)||!body.equals(current.body)){
                rendered.set("authorized note text or revision changed");return false;
            }
            rendered.set("expanded child not bound to current snapshot");
            for(int i=0;i<list.getChildCount();i++){
                View card=list.getChildAt(i);Object tag=card.getTag();
                if(!card.isActivated()||tag==null||!"PeerCard".equals(tag.getClass().getSimpleName())
                        ||!current.equals(field(tag,"bound")))continue;
                TextView detail=view(card,TextView.class,body);
                if(detail==null||!detail.isShown()){rendered.set("exact native full text missing");return false;}
                if(!detail.getGlobalVisibleRect(new Rect())){
                    rendered.set("full text outside the list viewport");
                    detail.requestRectangleOnScreen(new Rect(0,0,detail.getWidth(),detail.getHeight()),true);
                    return false;
                }
                return true;
            }
            return false;
        })){
            need(SystemClock.elapsedRealtime()<deadline,"Full note did not render inside Notes: "+rendered.get());
            Thread.sleep(100);
        }
        await(()->onScreen(body)&&onScreen("Заметки"),"Visible expanded note missing from the Notes accessibility window");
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
    // Freeze only this Activity's redraw observer while two real synthetic packages
    // exchange a media update. The Hub, stored copy, adapter and click listener are production.
    private interface SharedPress { void press(); }
    SharedPress collapsedPress(MainActivity home,SpacePeerNotes.Note expected)throws Exception{
        ListView list=(ListView)field(home,"homeList");
        if(list==null||!home.hasWindowFocus()||!list.isShown()||field(home,"expandedPeerRow")!=null)return null;
        for(int i=0;i<list.getChildCount();i++){
            View row=list.getChildAt(i);Object card=row.getTag();
            int position=list.getFirstVisiblePosition()+i;
            TextView label=view(row,TextView.class,TITLE);
            if(card==null||label==null||!label.getGlobalVisibleRect(new Rect())||row.isActivated()
                    ||!expected.equals(list.getItemAtPosition(position))||!expected.equals(field(card,"bound")))continue;
            return ()->need(list.performItemClick(row,position,list.getItemIdAtPosition(position)),
                    "Real Notes list did not dispatch the paired-row press");
        }
        return null;
    }
    void verifyMediaOnlyPress(MainActivity home,String owner,long row,DataInputStream in,DataOutputStream out)throws Exception{
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        Runnable redraw=(Runnable)field(home,"peerNotesChanged");
        SpacePeerNotes.Note before=hub.peerNoteCopy(owner,row);
        need(hasMedia(before,1,1,permittedPdfCount(),1,0),"Missing authorized pre-HTML snapshot");
        String key=owner+":"+row;
        awaitUi(()->{
            if(collapsedPress(home,before)==null)return false;
            hub.unlisten(redraw);return true;
        },"Pre-HTML Notes card never became a visible collapsed row");
        try{
            out.writeInt(43);out.flush();need(in.readInt()==44,"Missing synthetic restoration of prior HTML approval");
            await(()->hasMedia(hub.peerNoteCopy(owner,row),1,1,permittedPdfCount(),1,2),
                    "HTML-only update did not reach the authorized Hub",52000);
            ui(()->{
                SpacePeerNotes.Note now=hub.peerNoteCopy(owner,row);
                need(now!=null&&now.persisted&&now.peer.equals(before.peer)&&now.id==before.id
                        &&now.revision==before.revision&&now.title.equals(before.title)&&now.body.equals(before.body)
                        &&!now.photos.equals(before.photos),"The received update was not media-only");
                SharedPress stale=collapsedPress(home,before);
                need(stale!=null,"The previous visible note stopped being the adapter/listener input");
                stale.press();
                need(key.equals(field(home,"expandedPeerRow")),"A visible real row dropped its first press after only media changed");
                return null;
            });
        }finally{
            ui(()->{if(field(home,"peerHub")==hub){hub.listen(redraw);redraw.run();}return null;});
        }
        awaitUi(()->{
            ListView list=(ListView)field(home,"homeList");
            if(list==null||!key.equals(field(home,"expandedPeerRow")))return false;
            SpacePeerNotes.Note current=hub.peerNoteCopy(owner,row);
            if(!hasMedia(current,1,1,permittedPdfCount(),1,2))return false;
            for(int i=0;i<list.getChildCount();i++){
                View card=list.getChildAt(i);
                if(!card.isActivated()||card.getTag()==null||!current.equals(field(card.getTag(),"bound")))continue;
                TextView text=view(card,TextView.class,BODY);
                if(text==null||!text.isShown())return false;
                if(text.getGlobalVisibleRect(new Rect()))return true;
                text.requestRectangleOnScreen(new Rect(0,0,text.getWidth(),text.getHeight()),true);
            }
            return false;
        },"One press did not render the current full authorized text and attachment snapshot");
    }
    void verifyStalePressAfterUnpair(MainActivity home,String owner,long row)throws Exception{
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        SpacePeerNotes.Note before=hub.peerNoteCopy(owner,row);
        need(before!=null,"Missing paired row before leaving the group");
        awaitUi(()->{
            SharedPress stale=collapsedPress(home,before);
            if(stale==null)return false;
            // Group change and stale tap happen in one UI turn, before notification can redraw.
            SpacePair.disconnect(hub);
            need(hub.code().isEmpty()&&hub.peerNoteCopy(owner,row)==null,"Unpair did not synchronously withdraw authority");
            stale.press();
            need(field(home,"expandedPeerRow")==null&&view(home.getWindow().getDecorView(),TextView.class,BODY)==null,
                    "Previous-group row reopened after authority was removed");
            return true;
        },"No visible collapsed row before the group-change press");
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
        need(!hub.notesCopiesShared()&&!hub.notesPhotosShared(),"Closing the inviter's pending choice granted Notes or photos");
        resetPair();
        SpaceDevices expiredPage=devices();Activity expired=openInvite(expiredPage);String expiredQr=readInvite(expired);
        need(!pausedQr.equals(expiredQr),"Expiry test reused the cancelled group");
        invitationButton(expired,"Делиться после подключения");
        ui(()->{
            Handler timer=(Handler)field(expired,"ui");Runnable timeout=(Runnable)field(expired,"noteTimeout");
            need(field(expired,"pendingGroup")!=null&&timer.hasCallbacks(timeout),"Fresh QR choice did not arm expiration");
            // Exercise the scheduled production callback without sleeping on the emulator.
            timeout.run();
            need(field(expired,"pendingGroup")==null&&!timer.hasCallbacks(timeout),"Expiry left an authorization callback pending");
            expiredPage.finish();return null;
        });
        need(!hub.notesCopiesShared()&&!hub.notesPhotosShared(),"Expiry granted access before authentication");
        sendRoute(out,expiredQr);
        need(in.readInt()==16,"Missing fresh receiver QR approval check");
        await(()->hub.peerAllowsNotePhotos(receiver),"Fresh receiver QR option did not advertise its authorized photo copies");
        need(hub.peerAllowsNoteCopies(receiver),"Fresh receiver QR option removed authorized text copies");
        need(!hub.notesCopiesShared()&&!hub.notesPhotosShared(),"Expired inviter choice granted when a peer arrived");
        out.writeInt(17);out.flush();
        need(in.readInt()==18,"Missing reset for separate fresh inviter test");
        resetPair();
        SpaceDevices page=devices();Activity invitation=openInvite(page);String q=readInvite(invitation);
        invitationButton(invitation,"Делиться после подключения");
        need(!hub.notesCopiesShared(),"Inviter authorized before a peer authenticated");
        sendRoute(out,q);
        await(()->hub.online(receiver)&&hub.notesCopiesShared()&&hub.notesPhotosShared()&&hub.notesVoiceShared()&&hub.notesWavShared()&&hub.notesHtmlShared(),"Inviter single QR opt-in did not save media consent after peer authentication");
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
        await(()->hub.online(source)&&hub.notesCopiesShared()&&hub.notesPhotosShared()&&hub.notesVoiceShared()&&hub.notesWavShared()&&hub.notesHtmlShared(),"Receiver single QR opt-in did not save media consent after peer authentication");
        await(()->onScreen("Мои устройства"),"A fresh pairing added another approval prompt");
        need(!hub.peerAllowsNoteCopies(source)&&!hub.peerAllowsNotePhotos(source),"Expired inviter QR leaked notes or photos after new join");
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
    static final String VOICE_BUTTON="Воспроизвести голосовое · 0:05";
    static byte[] silenceWav(){
        int rate=16_000,pcm=5*rate*2;
        java.nio.ByteBuffer wav=java.nio.ByteBuffer.allocate(44+pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        wav.put(new byte[]{'R','I','F','F'}).putInt(36+pcm).put(new byte[]{'W','A','V','E','f','m','t',' '});
        wav.putInt(16).putShort((short)1).putShort((short)1).putInt(rate).putInt(rate*2)
            .putShort((short)2).putShort((short)16).put(new byte[]{'d','a','t','a'}).putInt(pcm);
        return wav.array();
    }
    static boolean pdfSupported(){return Build.VERSION.SDK_INT>=30;}
    static byte[] testPdf()throws IOException{
        android.graphics.pdf.PdfDocument doc=new android.graphics.pdf.PdfDocument();
        try(ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
            android.graphics.pdf.PdfDocument.Page page=doc.startPage(
                    new android.graphics.pdf.PdfDocument.PageInfo.Builder(210,297,1).create());
            Paint paint=new Paint();paint.setColor(Color.RED);
            page.getCanvas().drawRect(10,10,40,40,paint);doc.finishPage(page);
            doc.writeTo(bytes);return bytes.toByteArray();
        }finally{doc.close();}
    }
    static final String HTML_TITLE="Synthetic Paired HTML";
    static final String XHTML_TITLE="Synthetic Paired XHTML";
    static byte[] testHtml(boolean xhtml){
        String doc=(xhtml?"<?xml version='1.0' encoding='UTF-8'?><html xmlns='http://www.w3.org/1999/xhtml'>":"<!DOCTYPE html><html>")
            +"<head><title>"+(xhtml?XHTML_TITLE:HTML_TITLE)+"</title></head>"
            +"<body style='margin:0'><div style='width:120px;height:120px;background:#c43789'>"
            +"Synthetic static content</div></body></html>";
        return doc.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
    static boolean hasMedia(SpacePeerNotes.Note note,int photos,int voices,int pdfs,int wavs,int htmls){
        if(note==null)return false;
        int nPhotos=0,nVoices=0,nPdfs=0,nWavs=0,nHtmls=0;
        for(SpaceNotePhoto item:note.photos){
            if(item.extra()||item.inert())continue;
            if(item.html())nHtmls++;else if(item.wav())nWavs++;else if(item.voice())nVoices++;else if(item.pdf())nPdfs++;else nPhotos++;
        }
        return nPhotos==photos&&nVoices==voices&&nPdfs==pdfs&&nWavs==wavs&&nHtmls==htmls;
    }
    static int permittedPdfCount(){return pdfSupported()?1:0;}
    static byte[] testWebp(){
        // Real libwebp static 5×4 transparent picture, not a crafted header-only image.
        return java.util.Base64.getDecoder().decode("UklGRmIAAABXRUJQVlA4WAoAAAAQAAAABAAAAwAAQUxQSBUAAAAAERwnMj1IU15pdH+KlaCrtsHM1+IAVlA4ICYAAABwAQCdASoFAAQAAoBCJaACdAFAAAD+rhf1d+dv1PexSXS4tAAAAA==");
    }
    static byte[] testMp3()throws IOException{
        // Gzip of an actual local twenty-second libmp3lame clip with a simple ID3v2.3 title.
        byte[] zip=java.util.Base64.getDecoder().decode("H4sIAAAAAAACA+3YwUoCURQG4AH3PULME4g2kFuLhBRbzbhyFTGSmxHqFvU89ijzRj6AXRfqRgriUou+A5fLDBcOH/yrf3xTdLLdTKpxdRHv83jK9yY81mH5kDerUD/nYdXU+WL5Fl6e6qwqy1F8cxbP9P51cdnvDrr9XpEdZ7sZtvHq3O4+pld3oyI+6M0Oc+LXj2a7uW7n+z2nHqRbNGw/vliUErQGAgICAgICAgICAgICAgICAvpnoFR7fhEkCUBAQEBAQEBAQEBAQEBAQEBAQPo/SQACAgICAgICAgICAgICAgIC0v/p/yQBCAgICAgICAgICAgICAgICEj/p/8DAgICAgICAgICAgICAgICAgLS/+n/gICAgICAgICAgICAgICAgICA9H+SAAQEBAQEBAQEBAQEBAQEBAQEpP+TBCAgICAgICAgICAgICAgICAgIP2fJAABAQEBAQEBAQEBAQEBAQEBAen/JAEICAgICAgICAgICAgICAgISP+n/xNtICAgICAgICAgICAgICAgICD9n/4PCAgICAgICAgICAgICAgICAhI/ycJQEBAQEBAQEBAQEBAQEBAQEBA+j9JAAICAgICAgICAgICAgICAgIC0v9JAhAQEBAQEBAQEBAQEBAQEBAQkP5PEoCAgICAgICAgICA/h6Uar4DpZpP1+IZYsw5AQA=");
        try(java.util.zip.GZIPInputStream in=new java.util.zip.GZIPInputStream(new ByteArrayInputStream(zip))){
            byte[] buf=new byte[4096];ByteArrayOutputStream data=new ByteArrayOutputStream();
            for(int n;(n=in.read(buf))!=-1;){if(data.size()+n>131072)throw new IOException();data.write(buf,0,n);}
            return data.toByteArray();
        }
    }
    static boolean hasExtras(SpacePeerNotes.Note n,boolean expected){
        return n!=null&&n.photos.stream().filter(SpaceNotePhoto::webp).count()==(expected?1:0)
            &&n.photos.stream().filter(SpaceNotePhoto::mp3).count()==(expected?1:0);
    }
    static ImageView webpPreview(View v){
        if(v instanceof ImageView&&((ImageView)v).getDrawable() instanceof BitmapDrawable){
            Bitmap bitmap=((BitmapDrawable)((ImageView)v).getDrawable()).getBitmap();
            // Real synthetic ALPH uses a gradient, beginning at 17 (0x11), not zero.
            if(v.isShown()&&!bitmap.isRecycled()&&bitmap.hasAlpha()&&bitmap.getWidth()==5&&bitmap.getHeight()==4
                    &&(bitmap.getPixel(0,0)>>>24)==17&&(bitmap.getPixel(2,1)>>>24)==94
                    &&(bitmap.getPixel(4,3)>>>24)==226)return (ImageView)v;
        }
        if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){
            ImageView match=webpPreview(g.getChildAt(i));if(match!=null)return match;
        }}
        return null;
    }
    void extrasDenied(String owner,long row,long rev,String id,String message)throws Exception{
        try{hub.readPeerNotePhotos(owner,row,0,rev,id,true,false,false,false,true);throw new AssertionError(message);}
        catch(IOException expected){}
    }
    void assertExtraOriginal(String owner,long row,long rev,String id,byte[] expected)throws Exception{
        byte[] actual=hub.readPeerNotePhotos(owner,row,0,rev,id,true,false,false,false,true);
        try{need(java.util.Arrays.equals(expected,actual),"A common attachment changed in transfer");}
        finally{java.util.Arrays.fill(actual,(byte)0);}
    }
    static final String FILE_FIXTURE_NAME="Synthetic notes attachment.data",FILE_SAVE_LABEL="Сохранить копию: "+FILE_FIXTURE_NAME;
    static byte[] testOriginal(){
        byte[] bytes=new byte[SpaceNotePhoto.CHUNK+279];
        for(int i=0;i<bytes.length;i++)bytes[i]=(byte)(i*19+137);
        return bytes;
    }
    static SpaceNotePhoto findOriginal(SpacePeerNotes.Note n){
        if(n==null)return null;
        return n.photos.stream().filter(a->a.inert()&&FILE_FIXTURE_NAME.equals(a.ref.name)).findFirst().orElse(null);
    }
    void inertDenied(String owner,long row,long rev,String id,String message)throws Exception{
        try{hub.readPeerNotePhotos(owner,row,0,rev,id,true,false,false,false,false,true);throw new AssertionError(message);}
        catch(IOException expected){}
    }
    boolean inStockFilePicker(){
        AccessibilityNodeInfo surface=getUiAutomation().getRootInActiveWindow();
        if(surface==null)return false;
        try{
            CharSequence pkg=surface.getPackageName();
            return pkg!=null&&("com.android.documentsui".contentEquals(pkg)||"com.google.android.documentsui".contentEquals(pkg));
        }finally{surface.recycle();}
    }
    void verifyOriginalSaveIntent(MainActivity home,String owner,long row,File archive)throws Exception{
        SpacePeerNotes.Note expected=hub.peerNoteCopy(owner,row);
        need(expected!=null&&findOriginal(expected)!=null&&archive!=null&&!hub.online(owner),
                "Missing authoritative offline original before the picker");
        if(!PeerOriginalSave.supportsExternalSave()){
            awaitUi(()->{
                View root=home.getWindow().getDecorView();
                return view(root,TextView.class,FILE_FIXTURE_NAME)!=null
                    &&view(root,TextView.class,"Сохранение копии доступно с Android 11")!=null
                    &&view(root,View.class,FILE_SAVE_LABEL)==null;
            },"Legacy Android did not retain the opaque row safely without an external save action");
            Bundle note=new Bundle();note.putString("save_lifecycle","legacy_cache_retained_no_external_save");sendStatus(1,note);
            return;
        }
        byte[] before=java.nio.file.Files.readAllBytes(archive.toPath());
        String key=owner+":"+row;
        AtomicReference<Intent> observed=new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean paused=new java.util.concurrent.atomic.AtomicBoolean(),stopped=new java.util.concurrent.atomic.AtomicBoolean(),
            resumed=new java.util.concurrent.atomic.AtomicBoolean();
        Application.ActivityLifecycleCallbacks transitions=new Application.ActivityLifecycleCallbacks(){
            public void onActivityCreated(Activity a,Bundle state){}
            public void onActivityStarted(Activity a){}
            public void onActivityResumed(Activity a){if(a==home&&paused.get())resumed.set(true);}
            public void onActivityPaused(Activity a){if(a==home)paused.set(true);}
            public void onActivityStopped(Activity a){if(a==home)stopped.set(true);}
            public void onActivitySaveInstanceState(Activity a,Bundle state){}
            public void onActivityDestroyed(Activity a){}
        };
        ActivityMonitor monitor=new ActivityMonitor(){
            @Override public ActivityResult onStartActivity(Intent launch){
                if(Intent.ACTION_CREATE_DOCUMENT.equals(launch.getAction()))observed.set(new Intent(launch));
                return null; // Observe; let the actual stock Android picker display and return.
            }
        };
        ui(()->{home.getApplication().registerActivityLifecycleCallbacks(transitions);return null;});
        addMonitor(monitor);
        try{
            awaitUi(()->{
                need(key.equals(field(home,"expandedPeerRow")),"Unexpected note collapsed before opening the picker");
                View button=view(home.getWindow().getDecorView(),View.class,FILE_SAVE_LABEL);
                if(button==null||!button.isShown()||!button.isEnabled())return false;
                if(!button.getGlobalVisibleRect(new Rect())){
                    button.requestRectangleOnScreen(new Rect(0,0,button.getWidth(),button.getHeight()),true);
                    return false;
                }
                return button.performClick();
            },"Missing explicit save action on the existing inert file row");
            await(()->observed.get()!=null&&inStockFilePicker()&&paused.get(),
                    "Save never foregrounded the real stock Android chooser or paused Notes");
            Intent intent=observed.get();
            need(Intent.ACTION_CREATE_DOCUMENT.equals(intent.getAction())
                    &&intent.hasCategory(Intent.CATEGORY_OPENABLE)&&"application/octet-stream".equals(intent.getType())
                    &&FILE_FIXTURE_NAME.equals(intent.getStringExtra(Intent.EXTRA_TITLE))
                    &&intent.getData()==null&&intent.getClipData()==null,
                    "Saving requested a viewer, peer path, provided URI or wrong name");
            need(inStockFilePicker(),"Refused to send Back outside the stock document picker");
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); // No folder or Save action in this app fixture.
            awaitUi(()->resumed.get()&&home.hasWindowFocus()&&Boolean.TRUE.equals(field(home,"foreground"))
                    &&field(home,"peerOriginal")==null&&!home.isFinishing(),
                    "Real document cancellation did not return focus and clear pending Notes save");
            need(!hub.online(owner)&&expected.equals(hub.peerNoteCopy(owner,row))
                    &&archive.equals(savedCopy(owner))&&java.util.Arrays.equals(before,java.nio.file.Files.readAllBytes(archive.toPath())),
                    "Real picker return changed offline entitlement, exact encrypted copy, or current note");
            boolean reopen=ui(()->{
                need(Integer.valueOf(1).equals(field(home,"tab")),"Back from Android picker landed outside Notes");
                Object expanded=field(home,"expandedPeerRow");
                need(key.equals(expanded)||expanded==null&&stopped.get(),
                        "Notes changed the selected note without a real privacy stop");
                return expanded==null;
            });
            awaitUi(()->{
                ListView list=(ListView)field(home,"homeList");
                if(list==null||!list.isShown())return false;
                int index=-1;
                for(int i=0;i<list.getCount();i++)if(expected.equals(list.getItemAtPosition(i))){index=i;break;}
                if(index<0)return false; // Keep waiting for real current Note adapter publication.
                for(int i=0;i<list.getChildCount();i++){
                    View card=list.getChildAt(i);Object tag=card.getTag();
                    if(tag==null||!"PeerCard".equals(tag.getClass().getSimpleName())||!expected.equals(field(tag,"bound")))continue;
                    TextView text=view(card,TextView.class,reopen?TITLE:BODY);
                    if(text==null||!text.isShown())return false;
                    if(text.getGlobalVisibleRect(new Rect()))return true;
                    // The save action was intentionally scrolled lower than the body.
                    text.requestRectangleOnScreen(new Rect(0,0,text.getWidth(),text.getHeight()),true);
                    return false;
                }
                list.setSelection(index);
                return false;
            },"After real picker Back the same authorized visible note row could not be reached in the native Notes list");
            if(reopen)openShared(home,TITLE,BODY); // A single real tap after an observed privacy stop.
            await(()->onScreen(BODY)&&onScreen("Заметки"),"Returned Notes does not display the full current offline text");
            Bundle receipt=new Bundle();receipt.putString("save_lifecycle",reopen
                ?"real_stock_cancel_paused_stopped_resumed_same_note_reopened"
                :stopped.get()?"real_stock_cancel_paused_stopped_resumed_same_note_visible"
                :"real_stock_cancel_paused_resumed_same_note_visible");sendStatus(1,receipt);
        }finally{
            removeMonitor(monitor);
            ui(()->{home.getApplication().unregisterActivityLifecycleCallbacks(transitions);return null;});
            java.util.Arrays.fill(before,(byte)0);
        }
    }
    static final String MP3_BUTTON="Воспроизвести MP3 · 0:20",MP3_STOP="Остановить MP3";
    void pdfDenied(String owner,long row,long rev,String id,String failure)throws Exception{
        try{hub.readPeerNotePhotos(owner,row,0,rev,id,true,true);throw new AssertionError(failure);}
        catch(IOException expected){}
    }
    Bitmap openInlinePdf(MainActivity home)throws Exception{
        awaitUi(()->{
            View open=view(home.getWindow().getDecorView(),View.class,"Открыть PDF");
            if(open==null||!open.isShown()||!open.isEnabled())return false;
            Rect visible=new Rect();
            if(!open.getGlobalVisibleRect(visible)){
                open.requestRectangleOnScreen(new Rect(0,0,open.getWidth(),open.getHeight()),true);
                return false;
            }
            return open.performClick();
        },"Missing inline PDF action in the existing expanded note");
        AtomicReference<Bitmap> raster=new AtomicReference<>();
        awaitUi(()->{
            ImageView image=view(home.getWindow().getDecorView(),ImageView.class,"Страница PDF");
            if(image==null||!image.isShown()||!(image.getDrawable() instanceof android.graphics.drawable.BitmapDrawable))return false;
            Bitmap shown=((android.graphics.drawable.BitmapDrawable)image.getDrawable()).getBitmap();
            if(shown==null||shown.isRecycled()||shown.getWidth()!=210||shown.getHeight()!=297)return false;
            int pixel=shown.getPixel(20,20);
            if(Color.red(pixel)<180||Color.green(pixel)>80)return false;
            raster.set(shown);return true;
        },"The actual marked PDF did not rasterize inside Notes");
        need(onScreen("Заметки"),"Paired PDF navigated outside Notes");
        return raster.get();
    }
    void closeInlinePdf(MainActivity home,Bitmap raster)throws Exception{
        awaitUi(()->{
            View close=view(home.getWindow().getDecorView(),View.class,"Закрыть PDF");
            if(close==null||!close.isShown()||!close.isEnabled())return false;
            Rect visible=new Rect();
            if(!close.getGlobalVisibleRect(visible)){
                close.requestRectangleOnScreen(new Rect(0,0,close.getWidth(),close.getHeight()),true);
                return false;
            }
            return close.performClick();
        },"Missing inline close action for the rendered PDF");
        awaitUi(()->{
            ImageView image=view(home.getWindow().getDecorView(),ImageView.class,"Страница PDF");
            return (image==null||image.getDrawable()==null)&&raster.isRecycled();
        },"Closing the inline PDF left a drawable or undisposed raster");
    }
    void htmlDenied(String owner,long row,long rev,String id,String failure)throws Exception{
        try{hub.readPeerNotePhotos(owner,row,0,rev,id,true,false,false,true);throw new AssertionError(failure);}
        catch(IOException expected){}
    }
    void checkHtmlBytes(SpacePeerNotes.Note note,boolean xhtml){
        SpaceNotePhoto item=note.photos.stream().filter(x->x.html()&&x.xhtml()==xhtml).findFirst().orElse(null);
        need(item!=null,"Missing explicitly authorized HTML/XHTML attachment");
        byte[] bytes=item.htmlBytes();
        try{need(java.util.Arrays.equals(bytes,testHtml(xhtml)),"The cached static HTML/XHTML changed in transit");}
        finally{java.util.Arrays.fill(bytes,(byte)0);}
    }
    PeerHtmlPreview openInlineHtml(MainActivity home,boolean xhtml)throws Exception{
        String expectedLabel=xhtml?"Открыть HTML 2":"Открыть HTML";
        String expectedTitle=xhtml?XHTML_TITLE:HTML_TITLE;
        awaitUi(()->{
            View control=view(home.getWindow().getDecorView(),View.class,expectedLabel);
            if(control==null||!control.isShown()||!control.isEnabled())return false;
            Rect visible=new Rect();
            if(!control.getGlobalVisibleRect(visible)){
                control.requestRectangleOnScreen(new Rect(0,0,control.getWidth(),control.getHeight()),true);
                return false;
            }
            return control.performClick();
        },"Missing explicit HTML action inside the existing expanded note");
        AtomicReference<PeerHtmlPreview> out=new AtomicReference<>();
        awaitUi(()->{
            PeerHtmlPreview preview=view(home.getWindow().getDecorView(),PeerHtmlPreview.class,"HTML в заметке");
            if(preview==null||!preview.isShown())return false;
            SpaceHtmlViewer browser=view(preview,SpaceHtmlViewer.class,null);
            if(browser==null||!Boolean.TRUE.equals(field(browser,"presented"))
                    ||!expectedTitle.equals(browser.getTitle())||browser.getContentHeight()<100)return false;
            android.webkit.WebSettings policy=browser.getSettings();
            need(!policy.getJavaScriptEnabled()&&!policy.getDomStorageEnabled()&&policy.getBlockNetworkLoads()
                    &&policy.getBlockNetworkImage()&&!policy.getAllowFileAccess()&&!policy.getAllowContentAccess()
                    &&!policy.getJavaScriptCanOpenWindowsAutomatically()&&!policy.supportMultipleWindows(),
                    "A paired static reader relaxed an active-content protection");
            String url=browser.getUrl();
            need(url!=null&&url.startsWith("https://notes-paired-preview.invalid/")
                    &&url.endsWith(xhtml?"/index.xhtml":"/index.html"),"Wrong origin or HTML/XHTML native reader");
            out.set(preview);return true;
        },"Static HTML/XHTML did not reach its real WebView visual state");
        need(onScreen("Заметки"),"Paired HTML left the Notes activity");
        return out.get();
    }
    void closeInlineHtml(MainActivity home,PeerHtmlPreview preview)throws Exception{
        awaitUi(()->{
            View control=view(home.getWindow().getDecorView(),View.class,"Закрыть HTML");
            if(control==null||!control.isShown()||!control.isEnabled())return false;
            Rect visible=new Rect();
            if(!control.getGlobalVisibleRect(visible)){
                control.requestRectangleOnScreen(new Rect(0,0,control.getWidth(),control.getHeight()),true);
                return false;
            }
            return control.performClick();
        },"Missing inline HTML close action");
        awaitUi(()->preview.getChildCount()==0&&field(preview,"owned")==null,
                "Closing paired HTML left its WebView or private bytes alive");
    }
    void wavDenied(String owner,long row,long rev,String id,String failure)throws Exception{
        try{hub.readPeerNotePhotos(owner,row,0,rev,id,true,false,true);throw new AssertionError(failure);}
        catch(IOException expected){}
    }
    void mediaDenied(String owner,long row,long rev,String id,String failure)throws Exception{
        try{hub.readPeerNotePhotos(owner,row,0,rev,id,true);throw new AssertionError(failure);}
        catch(IOException expected){}
    }
    static final String WAV_BUTTON="Воспроизвести WAV · 0:05";
    static final String WAV_STOP="Остановить WAV";
    void startPeerVoice(MainActivity home)throws Exception{startPeerTrack(home,VOICE_BUTTON);}
    void startPeerTrack(MainActivity home,String label)throws Exception{
        awaitUi(()->{
            View button=view(home.getWindow().getDecorView(),View.class,label);
            if(button==null||!button.isShown()||!button.isEnabled())return false;
            Rect visible=new Rect();
            if(!button.getGlobalVisibleRect(visible)){
                button.requestRectangleOnScreen(new Rect(0,0,button.getWidth(),button.getHeight()),true);
                return false;
            }
            return button.performClick();
        },"Missing inline play action for paired voice");
        awaitUi(()->{
            android.media.MediaPlayer player=voicePlayer(home);
            if(player==null)return false;
            try{return player.isPlaying()&&player.getCurrentPosition()>0;}catch(IllegalStateException pending){return false;}
        },"Saved voice did not begin real Android playback");
    }
    static android.media.MediaPlayer voicePlayer(MainActivity home)throws Exception{
        return (android.media.MediaPlayer)field(home,"peerPlayer");
    }
    void stopPeerVoice(MainActivity home)throws Exception{stopPeerTrack(home,"Остановить голосовое");}
    void stopPeerTrack(MainActivity home,String label)throws Exception{
        awaitUi(()->{
            View button=view(home.getWindow().getDecorView(),View.class,label);
            return button!=null&&button.isShown()&&button.performClick();
        },"Missing inline stop action for saved voice");
        awaitUi(()->{
            android.media.MediaPlayer player=voicePlayer(home);
            return player==null||!player.isPlaying();
        },"Saved voice continued after inline stop");
    }
    void verifyLegacyVoiceStore()throws Exception{
        long id,revision;String legacyAttachment;
        try(Store seeded=new Store(ctx)){
            id=seeded.create(1,"Synthetic pre-update note","Keep note and attachment");
            revision=seeded.get(id).changed;
            legacyAttachment=seeded.copy(id,"Голосовая запись прежняя.wav","audio/wav",
                    new ByteArrayInputStream(silenceWav())).id;
            // Simulate v3 before the additive provenance table existed, in our disposable UID only.
            need(seeded.getWritableDatabase().getVersion()==3,"Unexpected fixture Notes database version");
            seeded.getWritableDatabase().execSQL("DROP TABLE recorded_voice");
        }
        try(DataInputStream page=new DataInputStream(new ByteArrayInputStream(SpaceNoteData.page(ctx,0,0,0,true,true)))){
            need(page.readUnsignedByte()==1&&!page.readBoolean()&&page.readLong()==id&&page.readLong()==revision
                &&"Synthetic pre-update note".equals(page.readUTF())&&page.readUnsignedByte()==0&&page.available()==0,
                "Pre-update DB hid ordinary text or exposed unproven voice");
        }
        try(Store reopened=new Store(ctx)){
            need(reopened.get(id)!=null&&reopened.attachment(legacyAttachment)!=null
                &&reopened.file(legacyAttachment).length()==silenceWav().length
                &&reopened.getReadableDatabase().getVersion()==3,"Additive provenance changed the user's legacy note or file");
            try(android.database.Cursor origin=reopened.getReadableDatabase().rawQuery("SELECT count(*) FROM recorded_voice",null)){
                need(origin.moveToFirst()&&origin.getInt(0)==0,"Old recordings were backfilled without proof");
            }
            reopened.delete(id);
        }
    }
    void source()throws Exception{
        separateUid(B);verifyLegacyVoiceStore();try(ServerSocket endpoint=new ServerSocket(0,1,InetAddress.getLoopbackAddress());Store db=new Store(ctx)){
            endpoint.setSoTimeout(60000);
            long row=db.create(1,TITLE,BODY),secret=db.create(1,PRIVATE,"No remote visibility");
            Bitmap pattern=Bitmap.createBitmap(64,48,Bitmap.Config.ARGB_8888);
            pattern.eraseColor(0xff9641dc);
            ByteArrayOutputStream png=new ByteArrayOutputStream();
            need(pattern.compress(Bitmap.CompressFormat.PNG,100,png),"Could not generate test photo");
            pattern.recycle();
            Store.Attachment publicPhoto=db.copy(row,"Synthetic.png","image/png",new ByteArrayInputStream(png.toByteArray()));
            Store.Attachment lockedPhoto=db.copy(secret,"Synthetic private.png","image/png",new ByteArrayInputStream(png.toByteArray()));
            Store.Attachment publicVoice=db.copyRecordedVoice(row,new ByteArrayInputStream(silenceWav()));
            Store.Attachment lockedVoice=db.copyRecordedVoice(secret,new ByteArrayInputStream(silenceWav()));
            byte[] mislabeledStereo=silenceWav();mislabeledStereo[22]=2;
            db.copy(row,"Synthetic invalid.wav","audio/wav",new ByteArrayInputStream(mislabeledStereo));
            Store.Attachment legacyWav=db.copy(row,"Synthetic legacy.wav","audio/wav",new ByteArrayInputStream(silenceWav()));
            Store.Attachment spoof=db.copy(row,publicVoice.name,"audio/wav",new ByteArrayInputStream(silenceWav()));
            Store.Attachment lockedWav=db.copy(secret,"Synthetic protected.wav","audio/wav",new ByteArrayInputStream(silenceWav()));
            long pinOnly=db.create(1,"Synthetic PIN-only fixture","PIN-protected data");
            Store.Attachment pinWav=db.copy(pinOnly,"Synthetic PIN.wav","audio/wav",new ByteArrayInputStream(silenceWav()));
            db.setPin(pinOnly,new byte[16],new byte[32]);
            // Test the independent PIN guard even when the ordinary protected flag is unset.
            db.getWritableDatabase().execSQL("UPDATE notes SET protected_note=0 WHERE id=?",new Object[]{pinOnly});
            byte[] generatedPdf=testPdf();
            Store.Attachment publicPdf=db.copy(row,"Synthetic fixture.pdf","application/pdf",new ByteArrayInputStream(generatedPdf));
            Store.Attachment lockedPdf=db.copy(secret,"Synthetic protected.pdf","application/pdf",new ByteArrayInputStream(generatedPdf));
            db.copy(row,"Synthetic malformed.html","text/html",new ByteArrayInputStream(new byte[]{(byte)0xc3,0x28}));
            db.copy(row,"Synthetic other encoding.html","text/html; charset=iso-8859-1",new ByteArrayInputStream(testHtml(false)));
            Store.Attachment html=db.copy(row,"Synthetic static.html","text/html",new ByteArrayInputStream(testHtml(false)));
            Store.Attachment xhtml=db.copy(row,"Synthetic static.xhtml","application/xhtml+xml",new ByteArrayInputStream(testHtml(true)));
            Store.Attachment lockedHtml=db.copy(secret,"Synthetic protected.html","text/html",new ByteArrayInputStream(testHtml(false)));
            Store.Attachment pinHtml=db.copy(pinOnly,"Synthetic PIN.html","text/html",new ByteArrayInputStream(testHtml(false)));
            byte[] webp=testWebp(),mp3=testMp3();
            byte[] malformedWebp=webp.clone();malformedWebp[4]^=1;
            byte[] malformedMp3=mp3.clone();malformedMp3[6]|=(byte)128;
            Store.Attachment badWebp=db.copy(row,"Synthetic invalid.webp","image/webp",new ByteArrayInputStream(malformedWebp));
            Store.Attachment badMp3=db.copy(row,"Synthetic invalid.mp3","audio/mpeg",new ByteArrayInputStream(malformedMp3));
            Store.Attachment web=db.copy(row,"Synthetic static.webp","image/webp",new ByteArrayInputStream(webp));
            Store.Attachment music=db.copy(row,"Synthetic audio.mp3","audio/mpeg",new ByteArrayInputStream(mp3));
            Store.Attachment lockedMusic=db.copy(secret,"Synthetic protected.mp3","audio/mpeg",new ByteArrayInputStream(mp3));
            Store.Attachment pinWeb=db.copy(pinOnly,"Synthetic PIN.webp","image/webp",new ByteArrayInputStream(webp));
            byte[] opaque=testOriginal();
            Store.Attachment raw=db.copy(row,FILE_FIXTURE_NAME,"application/octet-stream",new ByteArrayInputStream(opaque));
            Store.Attachment hiddenRaw=db.copy(secret,"Synthetic protected.data","application/octet-stream",new ByteArrayInputStream(opaque));
            Store.Attachment pinRaw=db.copy(pinOnly,"Synthetic PIN.data","application/octet-stream",new ByteArrayInputStream(opaque));
            Store.Attachment tooBig=db.copy(row,"Synthetic oversized.data","application/octet-stream",
                    new ByteArrayInputStream(new byte[PeerInertFile.MAX_BYTES+1]));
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
                out.writeLong(row);out.writeLong(db.get(row).changed);out.writeLong(secret);out.writeLong(db.get(secret).changed);
                out.writeUTF(publicPhoto.id);out.writeUTF(lockedPhoto.id);out.writeUTF(publicVoice.id);out.writeUTF(lockedVoice.id);out.writeUTF(spoof.id);out.writeUTF(publicPdf.id);out.writeUTF(lockedPdf.id);
                out.write(java.security.MessageDigest.getInstance("SHA-256").digest(generatedPdf));
                out.writeUTF(legacyWav.id);out.writeUTF(lockedWav.id);out.writeLong(pinOnly);
                out.writeLong(db.get(pinOnly).changed);out.writeUTF(pinWav.id);
                out.writeUTF(html.id);out.writeUTF(xhtml.id);out.writeUTF(lockedHtml.id);out.writeUTF(pinHtml.id);
                out.writeUTF(web.id);out.writeUTF(music.id);out.writeUTF(badWebp.id);out.writeUTF(badMp3.id);
                out.writeUTF(lockedMusic.id);out.writeUTF(pinWeb.id);
                out.writeUTF(raw.id);out.writeUTF(hiddenRaw.id);out.writeUTF(pinRaw.id);out.writeUTF(tooBig.id);out.flush();
                need(in.readInt()==2,"Missing authorized live-only check");
                // Emulate the exact persisted pre-v5 text-only state, before choosing anything.
                String textScope=hub.prefs.getString("shared-note-scope","");
                need(!textScope.isEmpty()&&hub.prefs.edit().putString("copy-note-scope",textScope).commit(),
                        "Could not populate the fixture's old text-only setting");
                need(hub.shareNotes(true,hub.session())&&hub.notesCopiesShared()&&!hub.notesPhotosShared(),
                        "Old persisted text decision unexpectedly enabled photos");
                out.writeInt(25);out.flush();need(in.readInt()==26,"Missing persisted old text consent check");
                if(pdfSupported()){
                    need(hub.prefs.edit().putString("copy-note-photo-scope",textScope)
                            .putString("copy-note-voice-scope",textScope).commit(),"Could not seed previous photo/voice scope");
                    need(hub.shareNotes(true,hub.session())&&hub.notesPhotosShared()&&hub.notesVoiceShared()
                            &&!hub.notesPdfShared(),"Previous media consent unexpectedly included PDFs");
                    out.writeInt(29);out.flush();need(in.readInt()==30,"Missing previous media scope check");
                    need(hub.prefs.edit().putString("copy-note-pdf-scope",textScope).commit(),"Could not seed previous PDF scope");
                    need(hub.shareNotes(true,hub.session())&&hub.notesPdfShared()&&hub.notesVoiceShared()
                            &&hub.notesPhotosShared()&&!hub.notesWavShared(),"Previous PDF/media consent enabled legacy WAV");
                    out.writeInt(31);out.flush();need(in.readInt()==32,"Missing previous PDF/voice consent check");
                }
                need(hub.prefs.edit().putString("copy-note-photo-scope",textScope)
                        .putString("copy-note-voice-scope",textScope).putString("copy-note-wav-scope",textScope).commit(),
                        "Could not seed previous WAV consent");
                need(hub.shareNotes(true,hub.session())&&hub.notesWavShared()&&!hub.notesHtmlShared(),
                        "Previous WAV consent unexpectedly included HTML");
                out.writeInt(35);out.flush();need(in.readInt()==36,"Missing previous WAV consent check");
                need(hub.prefs.edit().putString("copy-note-html-scope",textScope).commit()
                        &&hub.shareNotes(true,hub.session())&&hub.notesHtmlShared()&&!hub.notesExtrasShared(),
                        "Previous HTML approval unexpectedly allowed common media");
                out.writeInt(37);out.flush();need(in.readInt()==38,"Missing previous HTML consent check");
                need(hub.prefs.edit().putString("copy-note-common-media-scope",textScope).commit()
                        &&hub.shareNotes(true,hub.session())&&hub.notesExtrasShared()&&!hub.notesInertShared(),
                        "Previous common-media approval silently enabled original files");
                out.writeInt(47);out.flush();need(in.readInt()==48,"Missing previous common-media consent check");
                grantWithUi(in,out);
                out.writeInt(3);out.flush();
                need(in.readInt()==4,"Missing online copy check");
                hub.disconnect();
                out.writeInt(5);out.flush();
                need(in.readInt()==6,"Missing offline copy check");
                long backgroundNote=db.create(1,BACKGROUND_TITLE,BACKGROUND_BODY);
                hub.connect();Object fresh=field(hub,"wire");
                await(()->{try{return field(fresh,"listener")!=null;}catch(Exception e){throw new AssertionError(e);}},"Missing source listener after reconnect");
                out.writeInt(((ServerSocket)field(fresh,"listener")).getLocalPort());out.writeUTF((String)field(fresh,"lanId"));
                out.writeLong(backgroundNote);out.flush();
                need(in.readInt()==7,"Missing reconnect check");
                db.delete(backgroundNote); // Preserve the subsequent last-authorized-row withdrawal proof.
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
                out.writeInt(14);out.flush();
                need(in.readInt()==41,"Missing visible HTML before media-only withdrawal");
                String approvedHtml=hub.prefs.getString("copy-note-html-scope","");
                need(!approvedHtml.isEmpty(),"The synthetic HTML approval was not recorded");
                need(hub.prefs.edit().remove("copy-note-html-scope").commit()
                        &&hub.shareNotes(true,hub.session())&&!hub.notesHtmlShared()&&hub.notesWavShared(),
                        "Could not withdraw HTML alone while keeping previous attachments authorized");
                out.writeInt(42);out.flush();
                need(in.readInt()==43,"Missing receiver media-only press setup");
                // Reapply this fixture's exact earlier UI-approved scope without foregrounding
                // the source Activity; the receiver must keep its old drawn Notes card.
                need(hub.prefs.edit().putString("copy-note-html-scope",approvedHtml).commit()
                        &&hub.shareNotes(true,hub.session())&&hub.notesHtmlShared(),
                        "Could not restore the synthetic HTML-only approval");
                out.writeInt(44);out.flush();
                need(in.readInt()==45,"Missing offline playback and current common media check");
                need(hub.prefs.edit().remove("copy-note-common-media-scope").commit()
                        &&hub.shareNotes(true,hub.session())&&!hub.notesExtrasShared()&&hub.notesHtmlShared(),
                        "Could not withdraw just the common media approval");
                out.writeInt(46);out.flush();
                need(in.readInt()==49,"Missing scoped file approval before its withdrawal");
                need(hub.prefs.edit().remove("copy-note-original-file-scope").commit()
                        &&hub.shareNotes(true,hub.session())&&!hub.notesInertShared()&&hub.notesHtmlShared(),
                        "Could not withdraw just the original-file approval");
                out.writeInt(50);out.flush();need(in.readInt()==15,"Missing receiver unpair check");
                need(BODY.equals(db.get(row).body),"Published note changed");
                need(db.attachment(spoof.id)!=null&&db.file(spoof.id).length()==silenceWav().length,
                        "Rejecting imported WAV altered the local file");
                sourceQrChoices(in,out,pairedReceiver);
            }
        }
    }
    void moveNotesToBackground(MainActivity home)throws Exception{
        ui(()->{need(home.hasWindowFocus()&&home.moveTaskToBack(true),"Could not background the exact Notes task");return null;});
        awaitUi(()->!home.hasWindowFocus()&&Boolean.FALSE.equals(field(home,"foreground"))&&field(home,"peerHub")==null,
                "Notes task did not stop and detach its UI listener");
    }
    void bringNotesTaskForward(MainActivity home)throws Exception{
        ui(()->{
            android.app.ActivityManager manager=home.getSystemService(android.app.ActivityManager.class);
            android.app.ActivityManager.AppTask selected=null;
            for(android.app.ActivityManager.AppTask task:manager.getAppTasks()){
                android.app.ActivityManager.RecentTaskInfo info=task.getTaskInfo();
                if(info.id!=home.getTaskId()||info.baseIntent==null||info.baseIntent.getComponent()==null
                        ||!ctx.getPackageName().equals(info.baseIntent.getComponent().getPackageName()))continue;
                need(selected==null,"Ambiguous fixture Notes task");selected=task;
            }
            need(selected!=null&&!home.isFinishing()&&!home.isDestroyed(),"Existing fixture Notes task unavailable");
            selected.moveToFront();return null;
        });
        awaitUi(()->home.hasWindowFocus()&&Boolean.TRUE.equals(field(home,"foreground"))&&field(home,"peerHub")==hub,
                "Same Notes task did not reattach after return to the foreground");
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
            String publicPhoto=in.readUTF(),lockedPhoto=in.readUTF(),publicVoice=in.readUTF(),lockedVoice=in.readUTF(),spoofVoice=in.readUTF(),publicPdf=in.readUTF(),lockedPdf=in.readUTF();
            byte[] expectedPdfDigest=new byte[32];in.readFully(expectedPdfDigest);
            String legacyWav=in.readUTF(),lockedWav=in.readUTF();long pinOnly=in.readLong(),pinRev=in.readLong();String pinWav=in.readUTF();
            String publicHtml=in.readUTF(),publicXhtml=in.readUTF(),lockedHtml=in.readUTF(),pinHtml=in.readUTF();
            String publicWebp=in.readUTF(),publicMp3=in.readUTF(),badWebp=in.readUTF(),badMp3=in.readUTF();
            String lockedMp3=in.readUTF(),pinWebp=in.readUTF();
            String publicOriginal=in.readUTF(),lockedOriginal=in.readUTF(),pinOriginal=in.readUTF(),oversized=in.readUTF();
            await(()->hub.peerNotes(owner),"Consent was not announced");
            waitForIdleSync();noObsoleteRows(d);
            DataInputStream page=new DataInputStream(new ByteArrayInputStream(hub.readPeerNotes(owner,0,0,0)));
            need(page.readUnsignedByte()==1&&!page.readBoolean()&&page.readLong()==row&&page.readLong()==rev&&TITLE.equals(page.readUTF())&&page.available()==0,"Wrong note catalogue or private metadata exposed");
            DataInputStream body=new DataInputStream(new ByteArrayInputStream(hub.readPeerNotes(owner,row,0,rev)));
            need(!body.readBoolean()&&TITLE.equals(body.readUTF())&&BODY.equals(body.readUTF())&&body.available()==0,"Wrong remote note text");
            denied(owner,secret,secretRev);
            need(!hub.peerAllowsNoteCopies(owner)&&savedCopy(owner)==null,"Online-only consent created a persistent copy");
            need(!hub.peerAllowsNotePhotos(owner)&&!hub.peerAllowsNoteVoice(owner),"Online-only consent authorized paired media");
            mediaDenied(owner,row,rev,publicVoice,"Voice served with the previous online-only grant");
            wavDenied(owner,row,rev,legacyWav,"Legacy WAV served with the previous online-only grant");
            try{hub.readPeerNotePhotos(owner,row,0,rev,publicPhoto);throw new AssertionError("Online-only photo served");}
            catch(IOException expected){}
            long local=db.create(1,LOCAL,LOCAL_BODY);
            need(local==row,"Expected colliding source and local note IDs in independent databases");
            MainActivity home=notes();
            ui(()->{d.finish();return null;});
            await(()->onScreen("Заметки")&&onScreen(LOCAL),"Preexisting receiver Notes UI or local note missing");
            await(()->hub.peerNoteCopy(owner,row)!=null&&onScreen(TITLE),"Online-only sharing lost its existing read functionality");
            need(savedCopy(owner)==null,"Online-only viewed card persisted data");
            out.writeInt(2);out.flush();
            need(in.readInt()==25,"Missing old text-only grant");
            await(()->hub.peerAllowsNoteCopies(owner)&&savedCopy(owner)!=null,"Previous text-only grant no longer saves text");
            need(!hub.peerAllowsNotePhotos(owner)&&!hub.peerAllowsNoteVoice(owner)
                    &&hasMedia(hub.peerNoteCopy(owner,row),0,0,0,0,0),"Old text-only grant included paired media");
            mediaDenied(owner,row,rev,publicVoice,"Voice served with the previous text-only grant");
            try{hub.readPeerNotePhotos(owner,row,0,rev,publicPhoto);throw new AssertionError("Photos served with old saved approval");}
            catch(IOException expected){}
            out.writeInt(26);out.flush();
            if(pdfSupported()){
                need(in.readInt()==29,"Missing previous voice+photo grant phase");
                await(()->hub.peerAllowsNotePhotos(owner)&&hub.peerAllowsNoteVoice(owner)
                         &&hasMedia(hub.peerNoteCopy(owner,row),1,1,0,0,0),"Prior consent stopped serving previously allowed attachments",52000);
                need(!hub.peerAllowsNotePdf(owner),"Previous voice/photo consent enabled PDFs");
                pdfDenied(owner,row,rev,publicPdf,"Previous photo/voice approval served a PDF");
                out.writeInt(30);out.flush();
                need(in.readInt()==31,"Missing previous PDF/media grant");
                await(()->hub.peerAllowsNotePdf(owner)&&hub.peerAllowsNoteVoice(owner)&&hub.peerAllowsNotePhotos(owner)
                        &&hasMedia(hub.peerNoteCopy(owner,row),1,1,1,0,0),"Prior PDF/media scope no longer serves previous types",52000);
                need(!hub.peerAllowsNoteWav(owner),"Prior PDF consent permits legacy WAV");
                wavDenied(owner,row,rev,legacyWav,"Prior PDF consent served legacy WAV");
                pdfDenied(owner,row,rev,spoofVoice,"Previous opcode treated the same-name import as a native recording");
                out.writeInt(32);out.flush();
            }
            need(in.readInt()==35,"Missing previous WAV grant");
            await(()->hub.peerAllowsNoteWav(owner)
                    &&hasMedia(hub.peerNoteCopy(owner,row),1,1,permittedPdfCount(),1,0),
                    "Prior WAV scope stopped serving previous attachments",52000);
            need(!hub.peerAllowsNoteHtml(owner),"Previous WAV consent permits static HTML");
            htmlDenied(owner,row,rev,publicHtml,"Old WAV consent served HTML");
            wavDenied(owner,row,rev,publicHtml,"WAV opcode served HTML");
            out.writeInt(36);out.flush();
            need(in.readInt()==37,"Missing previous HTML approval receipt");
            await(()->hub.peerAllowsNoteHtml(owner)&&hasMedia(hub.peerNoteCopy(owner,row),1,1,permittedPdfCount(),1,2),
                    "Previous HTML scope did not still deliver existing attachments",52000);
            need(!hub.peerAllowsNoteExtras(owner)&&hasExtras(hub.peerNoteCopy(owner,row),false),
                    "Old approval silently enabled WebP/MP3");
            extrasDenied(owner,row,rev,publicMp3,"Previous HTML consent served an MP3");
            extrasDenied(owner,row,rev,publicWebp,"Previous HTML consent served WebP");
            out.writeInt(38);out.flush();
            need(in.readInt()==47,"Missing previous common-media approval receipt");
            await(()->hub.peerAllowsNoteExtras(owner)&&hasExtras(hub.peerNoteCopy(owner,row),true),
                    "Previous WebP/MP3 approval failed to preserve those attachments",52000);
            need(!hub.peerAllowsNoteInert(owner)&&findOriginal(hub.peerNoteCopy(owner,row))==null,
                    "Old approval silently enabled files");
            inertDenied(owner,row,rev,publicOriginal,"Prior WebP/MP3 approval served an original file");
            out.writeInt(48);out.flush();
            need(in.readInt()==20,"Missing source legacy-upgrade prompt");
            selectSourceAccessItem("Доступ к моим заметкам");
            confirmRetention();out.writeInt(21);out.flush();
            need(in.readInt()==3,"Missing copy consent event");
            await(()->hub.peerAllowsNoteCopies(owner)&&hub.peerNoteCopy(owner,row)!=null&&savedCopy(owner)!=null,"No automatic persisted copy",52000);
            need(hub.peerNoteCopy(owner,secret)==null,"Protected note was copied");
            await(()->hub.peerAllowsNotePhotos(owner)&&hub.peerAllowsNoteVoice(owner)
                    &&hasMedia(hub.peerNoteCopy(owner,row),1,1,permittedPdfCount(),1,2),"Authorized photo and voice were not both cached",52000);
            need(hub.peerAllowsNotePdf(owner)==pdfSupported(),"PDF consent was not capability-gated");
            pdfDenied(owner,secret,secretRev,lockedPdf,"Protected PDF served");
            mediaDenied(owner,row,rev,publicPdf,"Photo/voice-only request served PDF");
            if(pdfSupported()){
                SpaceNotePhoto pdf=hub.peerNoteCopy(owner,row).photos.stream().filter(SpaceNotePhoto::pdf).findFirst().orElse(null);
                need(pdf!=null,"Explicitly allowed PDF not present in the existing card");
                byte[] restored=pdf.pdfBytes();
                try{need(restored!=null&&java.security.MessageDigest.isEqual(expectedPdfDigest,
                            java.security.MessageDigest.getInstance("SHA-256").digest(restored)),
                        "Cached PDF no longer matches the original synthetic document");}
                finally{if(restored!=null)java.util.Arrays.fill(restored,(byte)0);}
            }
            mediaDenied(owner,secret,secretRev,lockedVoice,"Protected voice served");
            need(hub.peerAllowsNoteWav(owner)&&hub.peerAllowsNoteHtml(owner),"WAV/HTML consent was not announced after approval");
            await(()->hub.peerAllowsNoteExtras(owner)&&hasExtras(hub.peerNoteCopy(owner,row),true),
                    "Newly approved WebP and MP3 did not arrive",52000);
            await(()->hub.peerAllowsNoteInert(owner)&&findOriginal(hub.peerNoteCopy(owner,row))!=null,
                    "Newly approved inert file did not appear",52000);
            byte[] expectedOriginal=testOriginal();
            ByteArrayOutputStream kept=new ByteArrayOutputStream();
            for(int offset=0;offset<expectedOriginal.length;offset+=SpaceNotePhoto.CHUNK){
                byte[] part=hub.readPeerNotePhotos(owner,row,offset,rev,publicOriginal,true,false,false,false,false,true);
                kept.write(part);java.util.Arrays.fill(part,(byte)0);
            }
            need(java.util.Arrays.equals(expectedOriginal,kept.toByteArray()),"Inert original changed across chunk boundaries");
            inertDenied(owner,secret,secretRev,lockedOriginal,"Protected note supplied an original");
            inertDenied(owner,pinOnly,pinRev,pinOriginal,"PIN-only note exported an original");
            inertDenied(owner,row,rev,oversized,"The v11 route served an original over its 1 MiB cap");
            inertDenied(owner,row,rev,publicPdf,"Generic original route regained separate PDF trust");
            inertDenied(owner,row,rev,publicMp3,"Generic original route regained separate MP3 trust");
            extrasDenied(owner,row,rev,publicOriginal,"Prior media opcode served an inert original");
            assertExtraOriginal(owner,row,rev,publicWebp,testWebp());
            assertExtraOriginal(owner,row,rev,publicMp3,testMp3());
            extrasDenied(owner,row,rev,badWebp,"A malformed WebP was served");
            extrasDenied(owner,row,rev,badMp3,"A malformed MP3 was served");
            extrasDenied(owner,secret,secretRev,lockedMp3,"Protected note supplied MP3");
            extrasDenied(owner,pinOnly,pinRev,pinWebp,"PIN-only note supplied WebP");
            extrasDenied(owner,row,rev,publicHtml,"Common media endpoint supplied HTML");
            extrasDenied(owner,row,rev,publicPhoto,"Common media endpoint supplied original photo scope");
            htmlDenied(owner,row,rev,publicWebp,"Previous HTML opcode supplied a newly scoped WebP");
            mediaDenied(owner,row,rev,publicMp3,"Previous audio scope supplied a newly scoped MP3");
            checkHtmlBytes(hub.peerNoteCopy(owner,row),false);checkHtmlBytes(hub.peerNoteCopy(owner,row),true);
            byte[] deliveredHtml=hub.readPeerNotePhotos(owner,row,0,rev,publicHtml,true,false,false,true);
            byte[] deliveredXhtml=hub.readPeerNotePhotos(owner,row,0,rev,publicXhtml,true,false,false,true);
            try{need(java.util.Arrays.equals(deliveredHtml,testHtml(false))&&java.util.Arrays.equals(deliveredXhtml,testHtml(true)),
                    "Scoped HTML opcode changed ordinary HTML/XHTML");}
            finally{java.util.Arrays.fill(deliveredHtml,(byte)0);java.util.Arrays.fill(deliveredXhtml,(byte)0);}
            htmlDenied(owner,secret,secretRev,lockedHtml,"Protected HTML served");
            htmlDenied(owner,pinOnly,pinRev,pinHtml,"PIN-only HTML served");
            htmlDenied(owner,row,rev,publicVoice,"HTML opcode served native audio bytes");
            htmlDenied(owner,row,rev,publicPdf,"HTML opcode served PDF bytes");
            wavDenied(owner,row,rev,publicXhtml,"Old WAV opcode served XHTML after new explicit consent");
            byte[] deliveredWav=hub.readPeerNotePhotos(owner,row,0,rev,legacyWav,true,false,true);
            try {
                need(java.util.Arrays.equals(deliveredWav,silenceWav()),"Explicit WAV response did not retain the imported PCM recording");
            }finally{java.util.Arrays.fill(deliveredWav,(byte)0);}
            wavDenied(owner,row,rev,publicPdf,"WAV opcode served a PDF chunk");
            wavDenied(owner,row,rev,publicVoice,"WAV opcode treated a native recording as a legacy upload");
            need(hub.peerNoteCopy(owner,pinOnly)==null,"PIN-only note leaked to the authorized receiver");
            wavDenied(owner,secret,secretRev,lockedWav,"Protected note supplied WAV");
            wavDenied(owner,pinOnly,pinRev,pinWav,"PIN-only note supplied WAV");
            mediaDenied(owner,row,rev,legacyWav,"Old voice opcode served imported WAV");
            mediaDenied(owner,row,rev,spoofVoice,"Generic import bypassed original recording provenance");
            if(pdfSupported()){
                pdfDenied(owner,row,rev,legacyWav,"PDF/voice opcode served imported WAV");
                pdfDenied(owner,row,rev,spoofVoice,"PDF/voice opcode promoted a same-name import");
            }
            try{hub.readPeerNotePhotos(owner,row,0,rev,publicVoice);throw new AssertionError("Photos-only request served WAV");}
            catch(IOException expected){}
            try{hub.readPeerNotePhotos(owner,secret,0,secretRev,lockedPhoto);throw new AssertionError("Protected photo served");}
            catch(IOException expected){}
            openShared(home,TITLE,BODY);
            awaitUi(()->{
                ImageView image=view(home.getWindow().getDecorView(),ImageView.class,"Фото из заметки");
                return image!=null&&image.isShown()&&image.getDrawable()!=null;
            },"Paired photo did not decode inside the existing expanded card");
            awaitUi(()->webpPreview(home.getWindow().getDecorView())!=null,
                    "The native paired image preview did not decode transparent WebP");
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
            need(hasMedia(cold.get(owner,row),1,1,permittedPdfCount(),1,2),"Authorized photo/voice not restored from the private snapshot");
            need(hasExtras(cold.get(owner,row),true),"Common media did not restore from the encrypted offline snapshot");
            SpaceNotePhoto offlineOriginal=findOriginal(cold.get(owner,row));
            need(offlineOriginal!=null&&java.util.Arrays.equals(testOriginal(),offlineOriginal.inertOriginal()),
                    "Opaque original or its canonical label did not survive cold offline restore");
            verifyOriginalSaveIntent(home,owner,row,savedCopy(owner));
            need(!hub.online(owner),"Choosing a location for an offline original contacted the source");
            need(ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED,
                    "The disposable playback fixture unexpectedly holds microphone permission");
            need(onScreen(BODY)&&onScreen("Заметки"),"Offline note disappeared from the Notes tab");
            startPeerVoice(home);
            need(!hub.online(owner),"Offline playback unexpectedly brought the source online");
            stopPeerVoice(home);
            startPeerTrack(home,WAV_BUTTON);
            need(!hub.online(owner),"Offline legacy WAV playback unexpectedly brought the source online");
            stopPeerTrack(home,WAV_STOP);
            startPeerTrack(home,MP3_BUTTON);
            need(!hub.online(owner),"Offline MP3 playback unexpectedly contacted the source");
            android.media.MediaDataSource borrowedMp3=ui(()->(android.media.MediaDataSource)field(home,"peerAudioSource"));
            byte[] mp3Original=testMp3(),mpegHeader=new byte[4];
            PairedMp3.Window mpeg=PairedMp3.inspect(mp3Original);
            need(mpeg!=null&&mpeg.offset>0&&borrowedMp3!=null&&borrowedMp3.getSize()==mpeg.length
                    &&borrowedMp3.readAt(0,mpegHeader,0,4)==4
                    &&java.util.Arrays.equals(mpegHeader,java.util.Arrays.copyOfRange(mp3Original,mpeg.offset,mpeg.offset+4)),
                    "MP3 player did not receive only the validated MPEG frame window");
            stopPeerTrack(home,MP3_STOP);
            if(pdfSupported()){
                closeInlinePdf(home,openInlinePdf(home));
                need(!hub.online(owner),"Offline PDF preview unexpectedly brought the source online");
            }
            checkHtmlBytes(cold.get(owner,row),false);checkHtmlBytes(cold.get(owner,row),true);
            ui(()->{need(view(home.getWindow().getDecorView(),PeerHtmlPreview.class,"HTML в заметке")==null,
                    "Paired HTML WebView created without a deliberate open");return null;});
            closeInlineHtml(home,openInlineHtml(home,false));
            closeInlineHtml(home,openInlineHtml(home,true));
            need(!hub.online(owner),"Offline HTML renderer unexpectedly brought the source online");
            moveNotesToBackground(home);
            out.writeInt(6);out.flush();
            int reconnectPort=in.readInt();String reconnectLan=in.readUTF();long backgroundNote=in.readLong();
            need(backgroundNote!=row,"Background fixture must be a different ordinary note");
            if(!hub.online(owner))dial(reconnectLan,reconnectPort);
            await(()->{
                SpacePeerNotes.Note n=hub.peerNoteCopy(owner,backgroundNote);
                return n!=null&&n.persisted&&BACKGROUND_TITLE.equals(n.title)&&BACKGROUND_BODY.equals(n.body);
            },"The first authenticated reconnect did not save the ordinary note while Notes was stopped");
            ui(()->{need(!home.hasWindowFocus()&&Boolean.FALSE.equals(field(home,"foreground"))
                    &&field(home,"peerHub")==null,"The saved copy required the Notes Activity to be visible");return null;});
            need(hub.peerNoteCopies().stream().filter(n->owner.equals(n.peer)&&n.id==backgroundNote).count()==1,
                    "Background resync duplicated the ordinary note");
            need(hub.peerAllowsNoteCopies(owner),"Copy consent was not reannounced");
            bringNotesTaskForward(home);
            openShared(home,BACKGROUND_TITLE,BACKGROUND_BODY);
            Bundle backgroundProof=new Bundle();backgroundProof.putString("ordinary_background","android_task_stopped_cached_exactly_once_and_rendered_on_return");sendStatus(1,backgroundProof);
            out.writeInt(7);out.flush();need(in.readInt()==8,"Missing source protection event");
            denied(owner,row,rev);
            await(()->hub.peerNoteCopy(owner,row)==null&&savedCopy(owner)==null&&!onScreen(BODY),"Previously cached text remained after the source marked it protected",52000);
            out.writeInt(9);out.flush();need(in.readInt()==10,"Missing source restore event");
            await(()->hasMedia(hub.peerNoteCopy(owner,row),1,1,permittedPdfCount(),1,2)&&savedCopy(owner)!=null,"Authorized note/media did not update after being unprotected",52000);
            openShared(home,TITLE,BODY);
            Bitmap revokedRaster=pdfSupported()?openInlinePdf(home):null;
            startPeerTrack(home,WAV_BUTTON);
            android.media.MediaDataSource borrowed=ui(()->(android.media.MediaDataSource)field(home,"peerAudioSource"));
            need(borrowed!=null,"Legacy WAV playback did not use the bounded byte source");
            out.writeInt(11);out.flush();need(in.readInt()==12,"Missing revocation event");
            await(()->!hub.peerNotes(owner)&&hub.peerNoteCopy(owner,row)==null&&savedCopy(owner)==null,"Revocation did not remove the copy");
            denied(owner,row,rev);
            need(!hub.peerAllowsNotePdf(owner)&&!hub.peerAllowsNoteWav(owner)&&!hub.peerAllowsNoteHtml(owner),
                    "Revocation left PDF/WAV/HTML permission enabled");
            await(()->onScreen("Заметки")&&onScreen(LOCAL)&&!onScreen(TITLE)&&!onScreen(BODY),"Revoked content remained onscreen or local note vanished");
            ui(()->{
                need(view(home.getWindow().getDecorView(),ImageView.class,"Фото из заметки")==null,"Revoked photo remained visible");
                need(view(home.getWindow().getDecorView(),View.class,"Открыть PDF")==null
                        &&view(home.getWindow().getDecorView(),ImageView.class,"Страница PDF")==null
                        &&(revokedRaster==null||revokedRaster.isRecycled()),
                        "Revocation left a PDF control, page or raster visible");
                need(view(home.getWindow().getDecorView(),View.class,VOICE_BUTTON)==null
                        &&view(home.getWindow().getDecorView(),View.class,WAV_BUTTON)==null
                        &&view(home.getWindow().getDecorView(),View.class,WAV_STOP)==null&&voicePlayer(home)==null,
                        "Revocation left voice visible or the native player alive");
                need((home.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0,
                        "Screenshot protection cleared before withdrawn cards were retired");
                return null;
            });
            try{need(borrowed.readAt(44,new byte[8],0,8)==-1,"Revoked native audio source still reads WAV");}
            catch(IOException withdrawn){/* A closed data source may report withdrawal instead of EOF. */}
            out.writeInt(13);out.flush();
            need(in.readInt()==20,"Missing fresh source consent prompt");
            selectSourceAccessItem("Доступ к моим заметкам");
            confirmRetention();out.writeInt(21);out.flush();
            need(in.readInt()==14,"Missing regrant");
            await(()->hasMedia(hub.peerNoteCopy(owner,row),1,1,permittedPdfCount(),1,2),"Regrant did not restore static HTML",52000);
            openShared(home,TITLE,BODY);
            PeerHtmlPreview withdrawnHtml=openInlineHtml(home,false);
            out.writeInt(41);out.flush();need(in.readInt()==42,"Missing scoped HTML withdrawal");
            await(()->!hub.peerAllowsNoteHtml(owner)&&hasMedia(hub.peerNoteCopy(owner,row),1,1,permittedPdfCount(),1,0),
                    "HTML-only withdrawal erased other authorized media or kept HTML",52000);
            awaitUi(()->withdrawnHtml.getChildCount()==0&&field(withdrawnHtml,"owned")==null
                    &&view(home.getWindow().getDecorView(),PeerHtmlPreview.class,"HTML в заметке")==null,
                    "HTML withdrawal did not erase the open WebView and bytes");
            htmlDenied(owner,row,rev,publicHtml,"Revoked peer still served HTML");
            File currentFile=savedCopy(owner);
            need(currentFile!=null,"HTML-only withdrawal erased the entire authorized offline note");
            SpacePeerNotes afterHtmlWithdrawal=new SpacePeerNotes(hub);
            afterHtmlWithdrawal.changeGroup(hub.code(),currentFile.getParentFile().getName().substring("space-peer-notes-v1-".length()));
            await(()->hasMedia(afterHtmlWithdrawal.get(owner,row),1,1,permittedPdfCount(),1,0),
                    "HTML-only withdrawal left HTML on disk or removed other authorized media");
            verifyMediaOnlyPress(home,owner,row,in,out);
            awaitUi(()->webpPreview(home.getWindow().getDecorView())!=null,"Restored native WebP missing before scoped withdrawal");
            startPeerTrack(home,MP3_BUTTON);
            AtomicReference<android.media.MediaDataSource> activeMp3=new AtomicReference<>();
            long beforeNaturalEnd=ui(()->{
                android.media.MediaPlayer player=voicePlayer(home);
                android.media.MediaDataSource audio=(android.media.MediaDataSource)field(home,"peerAudioSource");
                need(player!=null&&audio!=null&&player.isPlaying(),"MP3 was not actively playing before withdrawal");
                int remaining=player.getDuration()-player.getCurrentPosition();
                need(remaining>=15000,"Not enough playback remaining to distinguish revoke from end-of-stream");
                activeMp3.set(audio);
                return SystemClock.elapsedRealtime()+remaining-2000;
            });
            android.media.MediaDataSource revokedMp3=activeMp3.get();
            out.writeInt(45);out.flush();need(in.readInt()==46,"Missing scoped common media withdrawal");
            await(()->!hub.peerAllowsNoteExtras(owner)&&hasExtras(hub.peerNoteCopy(owner,row),false)
                    &&hasMedia(hub.peerNoteCopy(owner,row),1,1,permittedPdfCount(),1,2),
                    "Common media withdrawal erased or silently kept the wrong formats",52000);
            awaitUi(()->voicePlayer(home)==null&&webpPreview(home.getWindow().getDecorView())==null,
                    "Native MP3 or WebP remained open after the common permission was revoked");
            need(SystemClock.elapsedRealtime()<beforeNaturalEnd,
                    "MP3 stopped too late to rule out natural end-of-stream");
            try{need(revokedMp3.readAt(0,new byte[4],0,4)==-1,"Revoked MP3 frame source still emits bytes");}
            catch(IOException withdrawn){/*Closed player may report unavailable instead of EOF.*/}
            SpaceNotePhoto aboutToRevoke=findOriginal(hub.peerNoteCopy(owner,row));
            need(aboutToRevoke!=null,"Independent common-media withdrawal removed the inert original");
            java.util.concurrent.atomic.AtomicBoolean fileLeaseRevoked=new java.util.concurrent.atomic.AtomicBoolean();
            try(AutoCloseable grant=hub.watchPeerInert(hub.peerNoteCopy(owner,row),aboutToRevoke,()->fileLeaseRevoked.set(true))){
                need(grant!=null,"Missing original file lease");
                out.writeInt(49);out.flush();need(in.readInt()==50,"Missing scoped original-file withdrawal");
                await(()->!hub.peerAllowsNoteInert(owner)&&fileLeaseRevoked.get()
                        &&findOriginal(hub.peerNoteCopy(owner,row))==null&&hasMedia(hub.peerNoteCopy(owner,row),1,1,permittedPdfCount(),1,2),
                        "File withdrawal failed to cancel authority or changed older typed assets");
                awaitUi(()->view(home.getWindow().getDecorView(),View.class,FILE_SAVE_LABEL)==null,
                        "Revoked file kept its save action");
                inertDenied(owner,row,rev,publicOriginal,"Revoked peer could still read original file bytes");
            }
            verifyStalePressAfterUnpair(home,owner,row);
            await(()->hub.code().isEmpty()&&hub.peerNoteCopy(owner,row)==null&&savedCopy(owner)==null
                    &&!onScreen(TITLE)&&!onScreen(BODY),"Unpair did not purge cached or displayed notes");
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
