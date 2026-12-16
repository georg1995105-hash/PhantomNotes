package pro.veor.notes;

import android.app.*;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.TextView;
import java.io.*;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import static pro.veor.notes.MainActivity.*;

/** Checks the real updater dialog and only ever CANCELS the system prompt. */
public final class AndroidOtaTest extends Instrumentation {
    private MainActivity app;
    private AlertDialog panel;
    private Field dialog,quantity,message;
    private final StringBuilder trace=new StringBuilder();
    private String seen="not started";
    private static void must(boolean yes,String why){if(!yes)throw new AssertionError(why);}
    private static Field field(String name)throws Exception{
        Field f=NotesUpdate.class.getDeclaredField(name);f.setAccessible(true);return f;
    }
    private <T> T ui(Callable<T> read)throws Exception{
        FutureTask<T> call=new FutureTask<>(read);
        runOnMainSync(call);return call.get();
    }
    private void waitUI(String phase,Callable<Boolean> action)throws Exception{
        long until=SystemClock.elapsedRealtime()+15000;
        do {
            if(ui(action))return;
            SystemClock.sleep(60);
        }while(SystemClock.elapsedRealtime()<until);
        throw new AssertionError("Timeout "+phase+"; "+seen);
    }
    private boolean visible()throws Exception{
        AlertDialog current=(AlertDialog)dialog.get(app.ota);
        if(current==null||!current.isShowing())return false;
        if(panel==null)panel=current;
        must(current==panel,"Updater replaced its panel");
        return panel.getWindow().getDecorView().isShown()&&panel.getWindow().getDecorView().hasWindowFocus();
    }
    private String detail()throws Exception{
        return ((TextView)message.get(app.ota)).getText().toString();
    }
    private static boolean ready(Button button,String label){
        return button!=null&&button.isShown()&&button.isEnabled()&&button.getText().toString().equalsIgnoreCase(label);
    }
    private void progress(int expected)throws Exception{
        String expectedLabel=String.format(Locale.getDefault(),"%d%%  ·  %.1f МБ / %.1f МБ",
                expected*100/total,expected/1_000_000.0,total/1_000_000.0);
        Pattern speed=Pattern.compile("[1-9][0-9]* КБ/с");
        waitUI("visible rate for "+expected,()->{
            if(!visible())return false;
            TextView counter=(TextView)quantity.get(app.ota);
            String text=counter.getText().toString();
            seen=detail()+" / "+text;
            return counter.isShown()&&text.startsWith(expectedLabel)&&speed.matcher(text).find()&&
                    ready(panel.getButton(AlertDialog.BUTTON_NEGATIVE),"Остановить");
        });
        trace.append("PASS visible progress at ").append(expected).append(" bytes: ").append(seen).append('\n');
    }
    private void button(int id,String label,String required)throws Exception{
        waitUI(label,()->{
            if(!visible())return false;
            seen=detail();
            Button target=panel.getButton(id);
            if(!ready(target,label)||!seen.contains(required))return false;
            must(target.performClick(),"Action did not fire: "+label);
            return true;
        });
    }
    private File file(boolean partial){return new File(app.getCacheDir(),
            "notes-update/Notes-"+digest+(partial?".part":"")+".apk");}
    private void verifyReady()throws Exception{
        must(!file(true).exists()&&file(false).length()==total,"Expected only verified APK");
        try(InputStream in=new FileInputStream(file(false))){
            UpdatePolicy.copyVerified(in,new ByteArrayOutputStream(),total,digest);
        }
    }
    private void original()throws Exception{
        PackageInfo info=app.getPackageManager().getPackageInfo(PKG,0);
        must(info.getLongVersionCode()==49&&"1.5.5".equals(info.versionName),"Original fixture missing");
    }
    private static final Set<String> INSTALLERS=new HashSet<>(Arrays.asList(
            "com.android.packageinstaller","com.google.android.packageinstaller",
            "com.android.permissioncontroller","com.google.android.permissioncontroller"));
    private void cancelNative(UiAutomation auto,int iteration)throws Exception{
        long until=SystemClock.elapsedRealtime()+40000;
        do{
            must(app.handoffFailure==null,app.handoffFailure);
            AccessibilityNodeInfo root=auto.getRootInActiveWindow();
            if(root!=null){
                String owner=String.valueOf(root.getPackageName());
                seen="active: "+owner;
                if(INSTALLERS.contains(owner)){
                    List<String> labels=new ArrayList<>();
                    List<AccessibilityNodeInfo> cancel=new ArrayList<>();
                    boolean fixture=false,offer=false;
                    Deque<AccessibilityNodeInfo> queue=new ArrayDeque<>();queue.add(root);
                    while(!queue.isEmpty()){
                        AccessibilityNodeInfo node=queue.remove();
                        for(int i=0;i<node.getChildCount();i++){
                            AccessibilityNodeInfo child=node.getChild(i);if(child!=null)queue.add(child);
                        }
                        if(!node.isVisibleToUser()||!owner.contentEquals(String.valueOf(node.getPackageName())))continue;
                        String value=node.getText()==null?"":node.getText().toString().trim();
                        if(!value.isEmpty())labels.add(value);
                        if(value.contains(NAME))fixture=true;
                        if(!node.isClickable()||!node.isEnabled())continue;
                        if("Update".equalsIgnoreCase(value)||"Обновить".equalsIgnoreCase(value))offer=true;
                        if("Cancel".equalsIgnoreCase(value)||"Отмена".equalsIgnoreCase(value))cancel.add(node);
                    }
                    seen=owner+": "+labels;
                    if(fixture&&offer&&cancel.size()==1){
                        must(app.installs==iteration&&app.returns==iteration-1,"Unexpected number of installer launches");
                        must(ASSETS.get()==3&&LOOKUPS.get()==1,"Re-fetched while asking to install");
                        verifyReady();original();
                        // Never tap by coordinates or issue an installer acceptance.
                        must(cancel.get(0).performAction(AccessibilityNodeInfo.ACTION_CLICK),"System Cancel rejected");
                        trace.append("PASS actual Android update prompt, Cancel #").append(iteration)
                                .append(" in ").append(owner).append('\n');
                        return;
                    }
                }else if(PKG.equals(owner)){
                    ui(()->{if(visible())seen+="; updater: "+detail();return true;});
                }
            }
            SystemClock.sleep(140);
        }while(SystemClock.elapsedRealtime()<until);
        throw new AssertionError("System update prompt not verified; "+seen);
    }
    private void afterCancel(int iteration)throws Exception{
        waitUI("return from cancellation "+iteration,()->{
            if(!visible()||app.returns!=iteration)return false;
            seen=detail();
            return app.lastResult!=Activity.RESULT_OK&&
                    (seen.startsWith("Установка не завершена.")||seen.startsWith("Android не установил обновление."))&&
                    ready(panel.getButton(AlertDialog.BUTTON_POSITIVE),"Установить");
        });
        must(app.installs==iteration&&LOOKUPS.get()==1&&ASSETS.get()==3,"Unexpected retry request");
        original();verifyReady();
        trace.append("PASS cancellation #").append(iteration).append(": result=").append(app.lastResult)
                .append(", 3 asset requests, 1 metadata lookup, same verified APK, v49 remains\n");
    }
    private void exercise()throws Exception{
        dialog=field("dialog");quantity=field("quantity");message=field("message");
        UiAutomation auto=getUiAutomation();
        Intent launch=new Intent(getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        app=(MainActivity)startActivitySync(launch);
        original();
        must(PKG.equals(app.getPackageName())&&app.getPackageManager().canRequestPackageInstalls(),
                "Fixture cannot request installation");
        waitUI("start",()->app.manual.isShown()&&app.manual.hasWindowFocus()&&app.manual.performClick());
        progress(CHUNK);SAMPLE.countDown();
        progress(PREFIX);TIMEOUT.countDown();
        waitUI("timeout, not a verification error",()->{
            if(!visible())return false;seen=detail();
            return seen.startsWith("Сервер не ответил вовремя.")&&
                    ready(panel.getButton(AlertDialog.BUTTON_POSITIVE),"Повторить");
        });
        must(file(true).length()==PREFIX&&!file(false).exists()&&app.installs==0&&ASSETS.get()==1,"Timeout not resumable");
        button(AlertDialog.BUTTON_POSITIVE,"Повторить","Сервер не ответил вовремя.");
        must(BLOCKED.await(14,TimeUnit.SECONDS),"No pending read on second GET");
        progress(PREFIX+CHUNK);
        must(DISCONNECTED.getCount()==1,"Read not pending before Stop");
        button(AlertDialog.BUTTON_NEGATIVE,"Остановить","Скачиваем");
        must(DISCONNECTED.await(10,TimeUnit.SECONDS),"Stop did not disconnect the active read");
        waitUI("stopped",()->{
            if(!visible())return false;seen=detail();
            return seen.startsWith("Загрузка остановлена.")&&ready(panel.getButton(AlertDialog.BUTTON_POSITIVE),"Повторить");
        });
        must(file(true).length()==PREFIX+CHUNK&&!file(false).exists()&&app.installs==0&&ASSETS.get()==2,"Stop not resumable");
        trace.append("PASS explicit network timeout and Stop during pending read retained distinct prefixes\n");
        button(AlertDialog.BUTTON_POSITIVE,"Повторить","Загрузка остановлена.");
        cancelNative(auto,1);
        must(Arrays.equals(statuses,new int[]{200,206,206})&&Arrays.equals(offsets,new int[]{0,PREFIX,PREFIX+CHUNK}),
                "Wrong asset response or Range offset");
        trace.append("PASS 200,206,206, exact resume offsets ").append(Arrays.toString(offsets)).append('\n');
        afterCancel(1);
        button(AlertDialog.BUTTON_POSITIVE,"Установить","");
        cancelNative(auto,2);afterCancel(2);
        button(AlertDialog.BUTTON_NEGATIVE,"Позже","");
        waitUI("close without installer or re-fetch",()->app.manual.isShown()&&app.manual.hasWindowFocus());
        must(app.installs==2&&app.returns==2&&ASSETS.get()==3&&LOOKUPS.get()==1,"One action opened twice");
        original();
    }
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}
    @Override public void onStart(){
        Bundle out=new Bundle(); int status=Activity.RESULT_CANCELED;
        try{
            exercise();
            trace.append("PASS OTA 1.5.5: native cancel twice, verified retry without another GET, original installed\n");
            status=Activity.RESULT_OK;
        }catch(Throwable failure){
            StringWriter message=new StringWriter();failure.printStackTrace(new PrintWriter(message));
            trace.append("FAIL OTA ").append(message).append("last observation: ").append(seen).append('\n');
        }
        out.putString("stream","\n"+trace);
        finish(status,out);
    }
}
