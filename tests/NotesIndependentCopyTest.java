package pro.veor.notes;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.util.function.BooleanSupplier;

public final class NotesIndependentCopyTest extends Instrumentation {
    private Bundle args;
    private Context app;
    private Store store;
    private SpaceHub hub;
    private NotesLanInvite invite;
    @Override public void onCreate(Bundle b){super.onCreate(b);args=b;start();}
    private void check(boolean value,String label){if(!value)throw new AssertionError(label);}
    private void phase(String value){Bundle b=new Bundle();b.putString("phase",value);sendStatus(1,b);}
    private void await(BooleanSupplier done,String label,long ms){
        long end=SystemClock.elapsedRealtime()+ms;
        while(SystemClock.elapsedRealtime()<end){if(done.getAsBoolean())return;SystemClock.sleep(160);}
        check(false,label);
    }
    private Store.Note note(String title){
        for(Store.Note n:store.list(1)){
            Store.Note exact=store.get(n.id);
            if(exact!=null&&title.equals(exact.title))return exact;
        }
        return null;
    }
    private void syncContinueInFixture()throws Exception{
        Class<?> guard=Class.forName("pro.veor.notes.NotesRecoveryGuard");
        java.lang.reflect.Method call=guard.getDeclaredMethod("continueExchange",Context.class);
        call.setAccessible(true);
        check((Boolean)call.invoke(null,app),"could not resume the synthetic offline fixture");
    }
    private Object field(Object o,String n){
        try{java.lang.reflect.Field f=o.getClass().getDeclaredField(n);f.setAccessible(true);return f.get(o);}
        catch(Exception e){throw new AssertionError("fixture cannot inspect listener",e);}
    }
    private void connectFixture(boolean author,DataInputStream from,DataOutputStream to)throws Exception{
        String ticket=args.getString("fixture_ticket");check(ticket!=null&&ticket.matches("[0-9a-f]{64}"),"invalid synthetic session");
        to.writeUTF(ticket);to.flush();check(ticket.equals(from.readUTF()),"wrong synthetic session");
        boolean again="restart".equals(args.getString("mode"));
        if(author){
            if(!again){String room=SpaceCode.fresh();runOnMainSync(()->hub.change(room));
                NotesLanInvite v=NotesLanInvite.prepare(app,hub.code(),hub.self());check(NotesLanInvite.accept(app,v),"owner consent");}
            invite=NotesLanInvite.current(app);check(invite!=null&&invite.owner.equals(hub.self()),"owner pairing");
            to.writeUTF(invite.text());to.flush();hub.connect();
            Object wire=field(hub,"wire");await(()->field(wire,"listener")!=null,"missing LAN listener",25000);
            to.writeInt(((ServerSocket)field(wire,"listener")).getLocalPort());to.writeUTF((String)field(wire,"lanId"));to.flush();
        }else{
            NotesLanInvite received=NotesLanInvite.parse(from.readUTF());
            if(!again){runOnMainSync(()->hub.change(received.group.text));check(NotesLanInvite.accept(app,received),"peer consent");}
            invite=NotesLanInvite.current(app);check(invite!=null&&received.text().equals(invite.text()),"paired scope");
            int port=from.readInt();String lan=from.readUTF();hub.connect();
            if(!hub.online(received.owner)){Object wire=field(hub,"wire");
                java.lang.reflect.Method dial=SpaceWire.class.getDeclaredMethod("direct",Socket.class,String.class,InetSocketAddress.class);dial.setAccessible(true);
                Thread link=new Thread(()->{try{dial.invoke(wire,new Socket(),lan,new InetSocketAddress(InetAddress.getLoopbackAddress(),port));}catch(Exception ignored){}});link.setDaemon(true);link.start();}
        }
        SpaceService.ensure(app);NoteSync.resume(app);
    }
    private void acceptResumeScreen()throws Exception{
        MainActivity activity=(MainActivity)startActivitySync(new android.content.Intent(app,MainActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        java.lang.reflect.Method dialog=MainActivity.class.getDeclaredMethod("confirmResumeAfterRecovery");dialog.setAccessible(true);
        runOnMainSync(()->{try{dialog.invoke(activity);}catch(Exception e){throw new AssertionError(e);}});
        await(()->{
            android.view.accessibility.AccessibilityNodeInfo node=getUiAutomation().getRootInActiveWindow();if(node==null)return false;
            java.util.List<android.view.accessibility.AccessibilityNodeInfo> copy=node.findAccessibilityNodeInfosByText("Восстановленные обычные заметки");
            if(copy==null||copy.isEmpty())return false;
            for(android.view.accessibility.AccessibilityNodeInfo it:node.findAccessibilityNodeInfosByText("Возобновить"))
                if("Возобновить".equalsIgnoreCase(String.valueOf(it.getText()))&&it.isClickable())return it.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
            return false;
        },"resume consent button not available",15000);
        runOnMainSync(activity::finish);
    }
    private void seedRecovered(String title,String scope) throws Exception {
        NoteSyncDb.Snapshot snap=new NoteSyncDb.Snapshot(title,"durable synthetic text","0:3",1,false,false,java.util.Collections.emptyList());
        java.lang.reflect.Method save=NotesRecoveryEngine.class.getDeclaredMethod("saveLocal",Store.class,String.class,String.class,NoteSyncDb.Snapshot.class);
        save.setAccessible(true);check((Boolean)save.invoke(null,store,scope,SpaceCode.id(),snap),"fixture seed");
    }
    private int count(String title){int n=0;for(Store.Note item:store.list(1))if(title.equals(store.get(item.id).title))n++;return n;}
    private void walk(Socket socket,boolean author,boolean mixed)throws Exception{
        socket.setSoTimeout(150000);
        DataInputStream from=new DataInputStream(socket.getInputStream());DataOutputStream to=new DataOutputStream(socket.getOutputStream());
        connectFixture(author,from,to);to.writeUTF(hub.self());to.flush();String peer=from.readUTF();await(()->hub.online(peer),"no authenticated link",50000);
        String tag=args.getString("tag"),one="136 donor "+tag,two="136 receiver "+tag,foreign="136 foreign "+tag,hidden="136 hidden "+tag,marker="136 normal "+tag;
        boolean repeat="restart".equals(args.getString("mode"));
        if(repeat){check(author?count(one)==0&&count(two)==1:count(one)==1&&count(two)==0,"restarted visibility");check(count(marker)==1,"duplicate after restart");phase("independent copies persisted after application restart");return;}
        if(author){
          seedRecovered(one,invite.scope());seedRecovered(two,invite.scope());seedRecovered(foreign,SpaceCode.id());seedRecovered(hidden,invite.scope());
          store.delete(note(hidden).id);
          store.create(1,marker,"signal");
          check(from.readUTF().equals("normal only"),"unauthorized early copy");
          acceptResumeScreen();
          NoteSync.changed(app);
          check(from.readUTF().equals("fresh pair seen"),"peer missing");
          long donorId=note(one).id,keepId=note(two).id;
          store.delete(donorId);
          to.writeUTF("donor hid one");to.flush();
          check(from.readUTF().equals("recipient hid two"),"second delete not confirmed");
          check(count(one)==0&&count(two)==1&&store.hidden(donorId),"donor state incorrect");
          to.writeUTF("done");to.flush();
        }else{
          await(()->note(marker)!=null,"normal fixture not received",55000);check(count(one)==0&&count(two)==0,"upgrade/reconnect exposed restored note");
          to.writeUTF("normal only");to.flush();
          await(()->note(one)!=null&&note(two)!=null,"restored copies not received",65000);
          check(count(one)==1&&count(two)==1&&"durable synthetic text".equals(note(one).body)&&"0:3".equals(note(one).mono),"received duplicate or corrupt");
          check(note(foreign)==null&&note(hidden)==null,"foreign or hidden transferred");
          to.writeUTF("fresh pair seen");to.flush();
          check(from.readUTF().equals("donor hid one"),"source missing");store.delete(note(two).id);
          to.writeUTF("recipient hid two");to.flush();
          check(from.readUTF().equals("done"),"peer did not complete");
          check(count(one)==1&&count(two)==0,"remote deletion affected independent copy");
        }
        phase("automatic ordinary recovered copies delivered once; offline/native deletes independent");
    }
    private void seenClick(String button){
        await(()->{
            android.view.accessibility.AccessibilityNodeInfo top=getUiAutomation().getRootInActiveWindow();
            if(top==null)return false;
            for(android.view.accessibility.AccessibilityNodeInfo v:top.findAccessibilityNodeInfosByText(button)){
                if(button.equalsIgnoreCase(String.valueOf(v.getText()))&&v.isClickable())
                    return v.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
            }
            return false;
        },"missing dialog button: "+button,9000);waitForIdleSync();
    }
    private SpaceDevices devices(){
        return (SpaceDevices)startActivitySync(new android.content.Intent(app,SpaceDevices.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
    }
    private void flip(SpaceDevices devices){
        await(()->{
            final boolean[] found={false};
            runOnMainSync(()->{
                android.view.View v=devices.getWindow().getDecorView().findViewWithTag("Обмен в фоне");
                if(v instanceof android.widget.Switch && v.isEnabled() && v.isShown()){
                    v.performClick(); // CompoundButton changes its checked state even if it has no OnClickListener.
                    found[0]=true;
                }
            });
            return found[0];
        },"no visible background switch",9000);waitForIdleSync();
    }
    private void regression(String mode)throws Exception{
        hub=SpaceHub.get(app);android.content.SharedPreferences prefs=NotesRecoveryGuard.prefs(app);
        android.content.SharedPreferences fixture=app.getSharedPreferences("qa-only",0);
        if("before".equals(mode)){
            syncContinueInFixture();
            String room=SpaceCode.fresh();runOnMainSync(()->hub.change(room));
            NotesLanInvite v=NotesLanInvite.prepare(app,hub.code(),hub.self());
            check(NotesLanInvite.accept(app,v),"synthetic owner admission failed");
            check(fixture.edit().putString("expected",v.text()).commit(),"fixture missing");
            store.create(1,"synthetic notebook","preserve sample");
            check(NotesRecoveryGuard.keepOffline(app),"set recovery pause");
            SpaceDevices activity=devices();flip(activity);
            check(!hub.enabled()&&NotesRecoveryGuard.blocksNetwork(app),"expected .36 regression not reproduced");
            runOnMainSync(activity::finish);
        }else if("restart".equals(mode)){
            check(hub.enabled()&&!NotesRecoveryGuard.blocksNetwork(app),"resume not persisted");
            check(NotesLanInvite.current(app).text().equals(fixture.getString("expected","")),"pair changed");check(count("synthetic notebook")==1,"note lost");
        }else{
            final String expected=fixture.getString("expected","");
            check(!expected.isEmpty()&&count("synthetic notebook")==1,"previous install lost");
            check(!hub.enabled()&&NotesRecoveryGuard.blocksNetwork(app),"update started exchange without consent");
            check(NotesLanInvite.savedForRecovery(app).text().equals(expected),"previous pair lost");
            SpaceDevices activity=devices();flip(activity);seenClick("Остаться без обмена");
            check(!hub.enabled()&&NotesRecoveryGuard.blocksNetwork(app),"cancel ignored");
            flip(activity);seenClick("Возобновить");
            check(hub.enabled()&&!NotesRecoveryGuard.blocksNetwork(app),"resume from real switch failed");
            check(NotesLanInvite.current(app).text().equals(expected),"pair replaced");
            // Legacy initial state: invitation present, never chose. No silent resume.
            check(prefs.edit().remove(NotesRecoveryGuard.CHOICE).commit(),"fixture legacy");
            runOnMainSync(activity::finish);activity=devices();
            check(!hub.enabled(),"legacy initial auto-enabled");flip(activity);seenClick("Возобновить");
            check(hub.enabled(),"legacy resume failed");
            check(NotesRecoveryGuard.keepOffline(app),"pause fixture again");runOnMainSync(activity::finish);activity=devices();
            // Partial damaged test record must not be erased, replaced, or accepted.
            check(prefs.edit().putString("notes-local-invitation-v1","invalid synthetic binding").commit(),"partial setup");
            flip(activity);check(!hub.enabled()&&NotesRecoveryGuard.blocksNetwork(app),"partial binding enabled");
            check("invalid synthetic binding".equals(prefs.getString("notes-local-invitation-v1","")),"partial binding modified");
            check(prefs.edit().putString("notes-local-invitation-v1",expected).commit(),"restore fixture");
            flip(activity);seenClick("Возобновить");check(hub.enabled(),"last resume failed");
            runOnMainSync(activity::finish);
        }
    }
    @Override public void onStart(){
        super.onStart();Bundle out=new Bundle();
        try{
            app=getTargetContext();check(app.getPackageName().matches("pro\\.veor\\.notes\\.independentqa[ab]"),"non-fixture target");
            boolean author="a".equals(args.getString("role")), mixed="previous".equals(args.getString("variant"));
            store=new Store(app);
            String regression=args.getString("regression");
            if(regression!=null){regression(regression);out.putString("result","PASS foreground consent "+regression);finish(Activity.RESULT_OK,out);return;}

            if("restart".equals(args.getString("mode"))){
                check(NotesRecoveryGuard.keepOffline(app)&&!NoteSync.enabled(app),"network guard failed");
                String tag=args.getString("tag");
                check(count("136 donor "+tag)==(author?0:1)&&count("136 receiver "+tag)==(author?1:0),"offline post-restart local records");
                phase("copy visible in main store offline, no network/QR after process restart");
            }
            syncContinueInFixture();hub=SpaceHub.get(app);


            if(author){
                try(ServerSocket s=new ServerSocket(0,1,InetAddress.getLoopbackAddress())){
                    s.setSoTimeout(30000);Bundle b=new Bundle();b.putInt("port",s.getLocalPort());sendStatus(1,b);
                    try(Socket socket=s.accept()){walk(socket,true,mixed);}
                }
            }else try(Socket socket=new Socket(InetAddress.getLoopbackAddress(),Integer.parseInt(args.getString("port")))){walk(socket,false,mixed);}
            out.putString("result","PASS signed independent copy fixture "+(mixed?"mixed old/new":"both new after trusted reconnect"));
            finish(Activity.RESULT_OK,out);
        }catch(Throwable failure){
            out.putString("result","FAIL "+(failure instanceof AssertionError?failure.getMessage():failure.getClass().getSimpleName()));
            finish(Activity.RESULT_CANCELED,out);
        }finally{if(store!=null)store.close();}
    }
}
