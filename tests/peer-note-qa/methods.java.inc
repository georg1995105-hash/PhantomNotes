 // Joined to DiscoveryQA only in a GitHub-hosted disposable workspace.
 static final String NT="Owner public synthetic note", NBODY="two-uid synthetic body",NP="Fixture PIN only",NH="Fixture in trash";
 SpaceDevices devices;
 void openDevices() throws Exception {
   devices=(SpaceDevices)startActivitySync(new Intent(ctx,SpaceDevices.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP));
   waitForIdleSync(); await(()->ui(()->devices.hasWindowFocus()),"Devices window not focused",10000);
 }
 static void mark(DataOutputStream out,int n)throws IOException{out.writeInt(n);out.flush();}
 static void expect(DataInputStream in,int n)throws IOException{if(in.readInt()!=n)throw new IOException("fixture phase mismatch "+n);}
 static View named(View v,String name){
   if(v instanceof TextView && name.contentEquals(((TextView)v).getText()))return v;
   if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){View out=named(g.getChildAt(i),name);if(out!=null)return out;}}
   return null;
 }
 boolean dialogAction(String label){
   AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();if(root==null)return false;
   try{List<AccessibilityNodeInfo> nodes=root.findAccessibilityNodeInfosByText(label);boolean ok=false;
       for(AccessibilityNodeInfo node:nodes){try{if(!ok&&label.contentEquals(node.getText())&&"android.widget.Button".contentEquals(node.getClassName()))ok=node.performAction(AccessibilityNodeInfo.ACTION_CLICK);}finally{node.recycle();}}return ok;
   }finally{root.recycle();}
 }
 void grantThroughApp()throws Exception{
   openDevices();
   need(ui(()->{View v=devices.findViewById(android.R.id.content).findViewWithTag("Показывать мои заметки");return v instanceof Switch&&!((Switch)v).isChecked()&&v.performClick();}),"Real source share switch missing");
   need(!hub.notesShared(),"Switch granted without source confirmation");
   await(()->dialogAction("Разрешить"),"Source permission action absent",7000);await(()->hub.notesShared(),"Source consent not saved",7000);
 }
 boolean card(String other)throws Exception{return ui(()->devices.getWindow().getDecorView().findViewWithTag("peer-notes:"+other)!=null);}
 void walk(Callable<Boolean> focus,String what)throws Exception{
   if(focus.call())return;
   for(int dir:new int[]{20,19,20}){for(int j=0;j<20;j++){genuineTap(dir);SystemClock.sleep(115);if(focus.call())return;}}
   throw new AssertionError("D-pad cannot focus "+what);
 }
 Object book()throws Exception{return field(devices,"notebook");}
 boolean noteOpen()throws Exception{return ui(()->{Object b=book();if(b==null)return false;AlertDialog d=(AlertDialog)field(b,"dialog");return d!=null&&d.isShowing();});}
 View noteRoot()throws Exception{return (View)field(book(),"items");}
 void readWithRemote(String other)throws Exception{
   openDevices();await(()->card(other),"Granted peer not reachable in Devices",12000);
   walk(()->ui(()->{View f=devices.getCurrentFocus();return f!=null&&("peer-notes:"+other).equals(f.getTag());}),"real device row");
   genuineTap(23);await(()->noteOpen()&&ui(()->named(noteRoot(),NT)!=null),"TV did not render source list",12000);
   need(ui(()->named(noteRoot(),NP)==null&&named(noteRoot(),NH)==null),"A protected or locally hidden item entered remote list");
   walk(()->ui(()->named(noteRoot(),NT).isFocused()),"ordinary note");genuineTap(23);
   await(()->noteOpen()&&ui(()->named(noteRoot(),NBODY)!=null),"Actual D-pad cannot read visible remote body",10000);
 }
 void noPersistentCopy(){
   File path=ctx.getDatabasePath("notes.db");if(!path.exists())return;
   try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(path.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
       android.database.Cursor q=db.rawQuery("SELECT count(*) FROM notes WHERE title IN (?,?,?) OR body=?",new String[]{NT,NP,NH,NBODY})){
       need(q.moveToFirst()&&q.getInt(0)==0,"Receiver stored fixture note as local data");
   }
 }
 void sourceNotes(DataInputStream in,DataOutputStream out,String other)throws Exception{
   boolean old=phase.equals("fresh"); if(old){try(Store s=new Store(ctx)){
       long a=s.create(1,NT,NBODY),p=s.create(1,NP,"protected synthetic body"),h=s.create(1,NH,"hidden synthetic body");
       s.setPin(p,new byte[16],new byte[32]);s.delete(h);
       need(a>0&&s.hasPin(p)&&s.hidden(h),"Fixture ordinary/PIN/trash state absent");}}
   need(!hub.notesShared(),"Consent was implicitly enabled");expect(in,1);grantThroughApp();mark(out,2);expect(in,3);
   need(hub.shareNotes(false,hub.session()),"Could not revoke");mark(out,4);expect(in,5);
   if(old){log("baseline_source_granted_then_revoked=true");return;}
   need(hub.shareNotes(true,hub.session()),"Could not re-allow prior test peer");mark(out,6);expect(in,7);
   // No foreground switch: receiver remains on its real open note as source disconnects.
   hub.disconnect();mark(out,8);expect(in,9);hub.connect();online(other,"source_rejoined",30000);mark(out,10);expect(in,11);
   need(hub.shareNotes(false,hub.session()),"Cleanup revoked test consent failed");log("source_consent_revoke_disconnect_reconnect=true");
 }
 void receiverNotes(DataInputStream in,DataOutputStream out,String other)throws Exception{
   boolean old=phase.equals("fresh");openDevices();
   need(hub.online(other)&&!hub.peerNotes(other)&&!card(other),"Ungrant must have no note entry");noPersistentCopy();mark(out,1);
   expect(in,2);await(()->hub.peerNotes(other),"Grant did not propagate",17000);
   if(old){openDevices();need(!card(other)&&ui(()->named(devices.getWindow().getDecorView(),"Открыть заметки")==null),"Baseline unexpectedly has working entry");}
   else readWithRemote(other);
   mark(out,3);expect(in,4);await(()->!hub.peerNotes(other)&&!noteOpen()&&!card(other),"Revoke did not dismiss viewer and remove access",18000);noPersistentCopy();mark(out,5);
   if(old){log("baseline_real_grant_missing_peer_entry=true");return;}
   expect(in,6);await(()->hub.peerNotes(other),"Regrant not visible",18000);readWithRemote(other);mark(out,7);
   expect(in,8);await(()->!hub.online(other)&&!noteOpen()&&!card(other),"Offline left source content visible",18000);noPersistentCopy();mark(out,9);
   expect(in,10);online(other,"reader_rejoined",30000);await(()->hub.peerNotes(other),"Remembered consent after reconnect absent",17000);
   readWithRemote(other);noPersistentCopy();mark(out,11);log("actual_dpad_read_no_private_or_trash_no_copy_denial_revoke_offline_reconnect=true");
 }
