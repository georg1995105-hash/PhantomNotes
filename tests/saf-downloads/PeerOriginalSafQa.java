package pro.veor.notes;

import android.app.*;
import android.content.*;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

public final class PeerOriginalSafQa extends Instrumentation {
    private static final String PACKAGE="pro.veor.notes.safdownloadsqa";
    private static final int REQUEST=9160, WAIT=12_000;
    private static final byte[] PAYLOAD=new byte[PeerOriginalSave.MAX_BYTES], SEED={8,6,7,5};
    static {new Random(128).nextBytes(PAYLOAD);}

    // Registered only in the separately disposable harness APK, never in the app.
    public static final class Host extends Activity {
        final CountDownLatch returned=new CountDownLatch(1);
        PeerOriginalSave.Request save;
        volatile PeerOriginalSave.Destination destination;
        volatile Uri chosen;
        @Override public void onCreate(Bundle b){
            super.onCreate(b);TextView marker=new TextView(this);marker.setText("SAF QA");setContentView(marker);
        }
        void launch(String name){
            save=PeerOriginalSave.request(name);
            startActivityForResult(save.intent(),REQUEST);
        }
        @Override protected void onActivityResult(int request,int result,Intent data){
            super.onActivityResult(request,result,data);
            if(request!=REQUEST)return;
            chosen=data==null?null:data.getData();
            destination=save==null?null:save.accept(this,result,data);
            returned.countDown();
        }
    }

    private static void need(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    private static String value(CharSequence s){return s==null?"":s.toString();}
    private static boolean same(String s,CharSequence value){return s.equalsIgnoreCase(value(value));}
    private static boolean suffix(AccessibilityNodeInfo node,String... ids){
        String value=value(node.getViewIdResourceName());
        for(String id:ids)if(value.endsWith(":id/"+id))return true;
        return false;
    }
    private static boolean picker(AccessibilityNodeInfo root){
        if(root==null)return false;
        String pack=value(root.getPackageName());
        return pack.equals("com.android.documentsui")||pack.equals("com.google.android.documentsui");
    }
    private static AccessibilityNodeInfo find(AccessibilityNodeInfo current,Predicate<AccessibilityNodeInfo> wanted){
        if(current==null)return null;
        if(current.isVisibleToUser()&&wanted.test(current))return current;
        for(int i=0;i<current.getChildCount();i++){
            AccessibilityNodeInfo found=find(current.getChild(i),wanted);
            if(found!=null)return found;
        }
        return null;
    }
    private static boolean click(AccessibilityNodeInfo current){
        for(int i=0;i<3&&current!=null;i++,current=current.getParent()){
            if(current.isVisibleToUser()&&current.isEnabled()&&current.isClickable()
                    &&current.performAction(AccessibilityNodeInfo.ACTION_CLICK))return true;
        }
        return false;
    }
    private void waitFor(BooleanSupplier satisfied,String stage)throws InterruptedException{
        long end=SystemClock.elapsedRealtime()+WAIT;
        for(;;){
            if(satisfied.getAsBoolean())return;
            if(SystemClock.elapsedRealtime()>=end)throw new AssertionError(stage+"; "+pickerFacts(active()));
            Thread.sleep(100);
        }
    }
    private AccessibilityNodeInfo active(){return getUiAutomation().getRootInActiveWindow();}
    // This is a disposable AVD, but even failure receipts never include raw screen text,
    // paths, names from the picker or other apps. They report only selector presence.
    private static String pickerFacts(AccessibilityNodeInfo root){
        if(root==null)return "no_accessibility_root";
        if(!picker(root))return "other_window";
        boolean nav=find(root,node->same("Show roots",node.getContentDescription())
                ||same("Open navigation drawer",node.getContentDescription())||suffix(node,"toolbar_nav_button"))!=null;
        boolean drawer=find(root,node->same("Downloads",node.getText())
                &&within(node,"roots_list","roots","list_roots","drawer_menu","nav_view"))!=null;
        boolean breadcrumbs=find(root,node->same("Downloads",node.getText())&&within(node,"toolbar","directory_header","breadcrumb","action_bar"))!=null;
        boolean save=find(root,node->same("Save",node.getText())&&(suffix(node,"button1","save_button","action_save","button_save")
                ||value(node.getClassName()).endsWith("Button")))!=null;
        return "stock_nav="+nav+" stock_downloads_root="+drawer+" stock_downloads_title="+breadcrumbs+" stock_save="+save;
    }
    private void selectDownloads()throws Exception{
        waitFor(()->picker(active()),"Stock DocumentsUI did not open");
        Predicate<AccessibilityNodeInfo> title=node->same("Downloads",node.getText())
                &&(suffix(node,"toolbar_title","action_bar_title")||within(node,"toolbar","directory_header","breadcrumb","action_bar"));
        if(find(active(),title)!=null)return;
        waitFor(()->{
            AccessibilityNodeInfo surface=active();if(!picker(surface))return false;
            return click(find(surface,node->same("Show roots",node.getContentDescription())
                    ||same("Open navigation drawer",node.getContentDescription())||suffix(node,"toolbar_nav_button")));
        },"Could not open stock DocumentsUI roots");
        waitFor(()->{
            AccessibilityNodeInfo surface=active();if(!picker(surface))return false;
            return click(find(surface,node->same("Downloads",node.getText())
                    &&within(node,"roots_list","roots","list_roots","drawer_menu","nav_view")));
        },"No visible Downloads item in stock drawer");
        waitFor(()->picker(active())&&find(active(),title)!=null,"Downloads not visible as current picker destination");
    }
    private static boolean within(AccessibilityNodeInfo node,String... ids){
        for(int depth=0;depth<6&&node!=null;depth++,node=node.getParent())if(suffix(node,ids))return true;
        return false;
    }
    private Host choose(String name)throws Exception{
        String path=exactPath(name);
        need((mode(shellText("stat -c %f /sdcard/Download",32))&0170000)==0040000,
                "Local Downloads directory is not observable");
        // Collision hint: absence of stdout is not proof of ENOENT on this API.
        // Never select replacements; require exact zero metadata and regular file below.
        need(shell("stat -c %s "+path,32).length==0,"Synthetic target already exists or could not be identified");
        Context ctx=getTargetContext();
        Host host=(Host)startActivitySync(new Intent(ctx,Host.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        runOnMainSync(()->host.launch(name));
        selectDownloads();
        waitFor(()->{
            AccessibilityNodeInfo root=active();
            if(!picker(root)||find(root,n->name.equals(value(n.getText()))&&value(n.getClassName()).endsWith("EditText"))==null)
                return false;
            return click(find(root,n->same("Save",n.getText())&&(suffix(n,"button1","save_button","action_save","button_save")
                    ||value(n.getClassName()).endsWith("Button"))));
        },"Exact synthetic filename and stock Save button not visible");
        need(host.returned.await(WAIT,TimeUnit.MILLISECONDS),"Stock picker did not return");
        need(host.destination!=null&&host.chosen!=null,"Production refused the stock Downloads result");
        Uri chosen=host.chosen;
        boolean downloads="com.android.providers.downloads.documents".equals(chosen.getAuthority());
        boolean primary="com.android.externalstorage.documents".equals(chosen.getAuthority())
                &&("primary:Download/"+name).equals(DocumentsContract.getDocumentId(chosen));
        need(downloads||primary,"Result did not belong to local Downloads");
        String returnedId=DocumentsContract.getDocumentId(chosen);
        if(downloads&&returnedId.startsWith("raw:"))
            need(("raw:/sdcard/Download/"+name).equals(returnedId)
                  ||("raw:/storage/emulated/0/Download/"+name).equals(returnedId),
                    "Raw Downloads URI did not match the exact synthetic file");
        String[] want={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE};
        try(Cursor row=ctx.getContentResolver().query(chosen,want,null,null,null)){
            need(row!=null&&row.moveToFirst()&&returnedId.equals(row.getString(0))
                    &&name.equals(row.getString(1))&&!row.isNull(2)&&row.getLong(2)==0&&!row.moveToNext(),
                    "Stock URI did not match the exact newly created empty synthetic document");
        }
        need(file(name).length==0,"Exact local Downloads file was not initially empty");
        return host;
    }
    private byte[] shell(String command,int cap)throws IOException{
        ParcelFileDescriptor fd=getUiAutomation().executeShellCommand(command);
        try(InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(fd)){
            ByteArrayOutputStream data=new ByteArrayOutputStream();byte[] part=new byte[4096];
            for(int n;(n=in.read(part))!=-1;){
                if(n==0||data.size()+n>cap)throw new IOException("Unexpected emulator shell output");
                data.write(part,0,n);
            }
            return data.toByteArray();
        }
    }
    private static String exactPath(String name){
        need(name.matches("NotesSafQa-[0-9a-f]{24}-[abc]\\.bin"),"Non-fixture filename");
        return "/sdcard/Download/"+name;
    }
    private String shellText(String command,int cap)throws IOException{
        return new String(shell(command,cap),java.nio.charset.StandardCharsets.US_ASCII).trim();
    }
    static boolean qemuValue(String value){return "1".equals(value);}
    static int mode(String value){
        return value.matches("[0-9a-fA-F]{1,6}")?Integer.parseInt(value,16):-1;
    }
    static int size(String value){
        if(!value.matches("0|[1-9][0-9]{0,6}"))return -1;
        int n=Integer.parseInt(value);
        return n<=PAYLOAD.length?n:-1;
    }
    private int knownRegularSize(String path)throws IOException{
        int flags=mode(shellText("stat -c %f "+path,32));
        need(flags>=0&&(flags&0170000)==0100000,"Exact Downloads fixture is not a regular file");
        int length=size(shellText("stat -c %s "+path,32));
        need(length>=0,"Exact Downloads fixture has unknown or unexpected size");
        return length;
    }
    private byte[] file(String name)throws IOException{
        String path=exactPath(name);
        int expected=knownRegularSize(path);
        byte[] response=shell("cat "+path,PAYLOAD.length+1);
        need(response.length==expected&&knownRegularSize(path)==expected,"Exact Downloads file changed while reading");
        return response;
    }
    private static void parserChecks(){
        need(qemuValue("1")&&!qemuValue("")&&!qemuValue("0")&&!qemuValue("01")&&!qemuValue("0\\n1"),
                "QEMU proof was not strictly parsed");
        need((mode("81b6")&0170000)==0100000&&(mode("41ed")&0170000)!=0100000&&mode("")==-1
                &&size("0")==0&&size("4")==4&&size("")==-1&&size("MISSING")==-1&&size("10000000")==-1,
                "Direct stat metadata was not strictly parsed");
    }
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}
    @Override public void onStart(){
        super.onStart();Bundle result=new Bundle();
        try{
            need(PACKAGE.equals(getTargetContext().getPackageName()),"Will not exercise the installed user app");
            // UiAutomationConnection runs each command through Runtime.exec, not a shell parser.
            String kernel=shellText("getprop ro.kernel.qemu",32);
            String boot=shellText("getprop ro.boot.qemu",32);
            need(qemuValue(kernel)||qemuValue(boot),"Will not exercise a physical device");
            parserChecks();
            need("en".equals(Locale.getDefault().getLanguage()),"Fixture requires stock English DocumentsUI");
            AccessibilityServiceInfo info=getUiAutomation().getServiceInfo();
            need(info!=null,"Missing stock accessibility fixture service");
            info.flags|=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            getUiAutomation().setServiceInfo(info);
            int sdk=android.os.Build.VERSION.SDK_INT;need(sdk==28||sdk==36,"Run on exact API 28/36 disposable devices");
            String nonce=UUID.randomUUID().toString().replace("-","").substring(0,24);
            String base="NotesSafQa-"+nonce+"-";
            Host success=choose(base+"a.bin");
            if(sdk<30){
                need(!PeerOriginalSave.supportsExternalSave()
                        &&success.destination.write(PAYLOAD,()->true)==PeerOriginalSave.Result.REFUSED
                        &&file(base+"a.bin").length==0,
                        "Legacy stock provider was modified or crashed instead of refusing external save");
                runOnMainSync(success::finish);
                result.putString("result","PASS legacy stock DocumentsUI selected blank unchanged, external save refused");
                result.putInt("api",sdk);finish(Activity.RESULT_OK,result);return;
            }
            need(PeerOriginalSave.supportsExternalSave()
                    &&success.destination.write(PAYLOAD,()->true)==PeerOriginalSave.Result.SAVED,"Stock Downloads was not accepted as regular append-only");
            need(Arrays.equals(file(base+"a.bin"),PAYLOAD),"Saved bytes differ in Downloads");
            runOnMainSync(success::finish);
            Host revoked=choose(base+"b.bin");
            need(revoked.destination.cancel()==PeerOriginalSave.Result.CANCELLED&&file(base+"b.bin").length==0,
                "Revoked request touched or deleted a newly created blank file");
            runOnMainSync(revoked::finish);
            Host occupied=choose(base+"c.bin");
            // Emulate another writer visiting only the exact empty file that this test just created.
            try(OutputStream out=occupied.getContentResolver().openOutputStream(occupied.chosen,"wa")){
                need(out!=null,"Could not seed only the newly created test file");
                out.write(SEED);
            }
            need(Arrays.equals(file(base+"c.bin"),SEED),"Initial seed bytes differ");
            need(occupied.destination.write(PAYLOAD,()->true)==PeerOriginalSave.Result.REFUSED
                &&Arrays.equals(file(base+"c.bin"),SEED),"Nonempty target was written, truncated or deleted");
            runOnMainSync(occupied::finish);
            result.putString("result","PASS stock DocumentsUI Downloads: 1 MiB exact, revoked blank retained, nonempty target untouched");
            result.putInt("api",sdk);finish(Activity.RESULT_OK,result);
        }catch(Throwable failure){
            result.putString("result","FAIL "+failure.getClass().getSimpleName());
            if(failure instanceof AssertionError)result.putString("assertion",failure.getMessage());
            finish(Activity.RESULT_CANCELED,result);
        }
    }
}
