package pro.veor.notes;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.UiAutomation;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class SyntheticSafAcceptance extends Instrumentation {
    private static final String CLIENT="pro.veor.notes.saf.client",PROVIDER="pro.veor.notes.saf.source";
    private static final String AUTHORITY=PROVIDER+".documents";
    private Context context;
    public void onCreate(Bundle args){super.onCreate(args);start();}
    private static void needs(boolean okay,String failure){if(!okay)throw new AssertionError(failure);}
    private static final String BUTTON=PROVIDER+":id/choose_synthetic_document";
    private static boolean same(CharSequence value,String expected){return value!=null&&expected.contentEquals(value);}
    private static String earlyResult(SyntheticSaveHost.Reply reply){
        if(reply.code!=Activity.RESULT_CANCELED||reply.data==null)return "early_result_without_fixture_rejection";
        String code=reply.data.getStringExtra("pro.veor.notes.saf.fixture.reject");
        if("caller".equals(code)||"request".equals(code)||"title".equals(code))return "fixture_rejected_"+code;
        return "early_result_without_fixture_rejection";
    }
    private void clickActualChooser(SyntheticSaveHost host,String title,String label)throws Exception{
        UiAutomation ui=getUiAutomation();
        AccessibilityServiceInfo info=ui.getServiceInfo();
        needs(info!=null,"Missing synthetic picker accessibility service");
        if((info.flags&AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS)==0){
            info.flags|=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            ui.setServiceInfo(info);
        }
        String outcome="no_accessibility_root";
        int observed=0;
        long deadline=SystemClock.elapsedRealtime()+12000;
        while(SystemClock.elapsedRealtime()<deadline){
            SyntheticSaveHost.Reply early=host.earlyReply();
            if(early!=null)throw new AssertionError(title+": "+earlyResult(early));
            AccessibilityNodeInfo root=ui.getRootInActiveWindow();
            if(root!=null)try{
                if(observed==0)outcome="other_window";
                if(same(root.getPackageName(),PROVIDER)){
                    if(observed<1){observed=1;outcome="fixture_window_no_button";}
                    for(AccessibilityNodeInfo button:root.findAccessibilityNodeInfosByViewId(BUTTON))try{
                        if(!same(button.getPackageName(),PROVIDER)||!same(button.getClassName(),"android.widget.Button"))continue;
                        if(observed<2){observed=2;outcome="fixture_button_label_mismatch";}
                        if(!same(button.getText(),label)||!same(button.getContentDescription(),label))continue;
                        if(observed<3){observed=3;outcome="fixture_button_not_actionable";}
                        if(button.isVisibleToUser()&&button.isEnabled()&&button.isClickable()){
                            if(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))return;
                            observed=4;outcome="fixture_button_click_rejected";
                        }
                    }finally{button.recycle();}
                }
            }finally{root.recycle();}
            Thread.sleep(100);
        }
        throw new AssertionError(title+": "+outcome);
    }
    private static final class Selected {
        final Uri uri;
        final PeerOriginalSave.Destination destination;
        Selected(Uri uri,PeerOriginalSave.Destination destination){this.uri=uri;this.destination=destination;}
    }
    private Selected launch(SyntheticSaveHost host,String title,String expectedDocument,boolean cancel)throws Exception{
        PeerOriginalSave.Request request=PeerOriginalSave.request(title);
        Intent intent=request.intent();
        needs(Intent.ACTION_CREATE_DOCUMENT.equals(intent.getAction())&&"application/octet-stream".equals(intent.getType())
                &&intent.getData()==null&&intent.getClipData()==null,"Caller did not use the safe production save flow");
        FutureTask<Void> start=new FutureTask<>(()->{host.choose(intent);return null;});
        runOnMainSync(start);
        start.get(4000,TimeUnit.MILLISECONDS);
        clickActualChooser(host,title,cancel?"Cancel synthetic document":"Choose synthetic document");
        SyntheticSaveHost.Reply result=host.await();
        PeerOriginalSave.Destination destination=request.accept(context,result.code,result.data);
        if(cancel){
            needs(result.code==Activity.RESULT_CANCELED&&destination==null,"Cancelled picker unexpectedly granted a document");
            return null;
        }
        needs(result.code==Activity.RESULT_OK&&result.data!=null&&destination!=null,"Missing actual write grant");
        Uri returned=result.data.getData();
        needs(returned!=null&&AUTHORITY.equals(returned.getAuthority())
                &&expectedDocument.equals(DocumentsContract.getDocumentId(returned)),"Wrong fixture grant");
        boolean again=request.accept(context,result.code,result.data)!=null;
        needs(!again,"An Android result was accepted twice");
        return new Selected(returned,destination);
    }
    private byte[] read(Uri destination)throws IOException{
        needs(AUTHORITY.equals(destination.getAuthority()),"Unsafe fixture read");
        try(InputStream input=context.getContentResolver().openInputStream(destination)){
            if(input==null)throw new IOException();
            byte[] buf=new byte[16384];ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            for(int n;(n=input.read(buf))!=-1;){
                if(bytes.size()+n>PeerOriginalSave.MAX_BYTES)throw new IOException();
                bytes.write(buf,0,n);
            }
            return bytes.toByteArray();
        }
    }
    private long size(Uri destination){
        String[] want={DocumentsContract.Document.COLUMN_SIZE};
        try(Cursor row=context.getContentResolver().query(destination,want,null,null,null)){
            if(row==null||!row.moveToFirst()||row.isNull(0))return -1;
            return row.getLong(0);
        }
    }
    private void verifyActualProvider()throws Exception{
        context=getTargetContext();
        needs(CLIENT.equals(context.getPackageName()),"Not the disposable client package");
        android.content.pm.ApplicationInfo source=context.getPackageManager().getApplicationInfo(PROVIDER,0);
        needs(source.uid!=android.os.Process.myUid(),"Caller and provider must be separate Android UIDs");
        SyntheticSaveHost host=(SyntheticSaveHost)startActivitySync(new Intent(context,SyntheticSaveHost.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            byte[] original=new byte[1048576];
            for(int i=0;i<original.length;i++)original[i]=(byte)(i*19+(i>>>14)*3+137);
            AtomicBoolean allowed=new AtomicBoolean(true);
            Selected fresh=launch(host,"qa-empty.bin","empty",false);
            needs(read(fresh.uri).length==0,"New synthetic destination was not blank");
            if(android.os.Build.VERSION.SDK_INT<30){
                needs(!PeerOriginalSave.supportsExternalSave()
                        &&fresh.destination.write(original,allowed::get)==PeerOriginalSave.Result.REFUSED
                        &&read(fresh.uri).length==0,
                        "Legacy Android must refuse an external copy without crashing or altering the selected document");
                launch(host,"qa-cancel.bin","",true);
                return;
            }
            needs(PeerOriginalSave.supportsExternalSave()
                    &&fresh.destination.write(original,allowed::get)==PeerOriginalSave.Result.SAVED,"Failed writing the selected real append descriptor");
            needs(Arrays.equals(read(fresh.uri),original),"Selected destination does not match the entire 1 MiB original");
            allowed.set(false);
            needs(fresh.destination.write(original,allowed::get)==PeerOriginalSave.Result.REFUSED
                    &&Arrays.equals(read(fresh.uri),original),"Completed user export was reused or retracted");
            launch(host,"qa-cancel.bin","",true);
            Selected clash=launch(host,"qa-existing.bin","existing",false);
            byte[] sentinel="synthetic prior bytes\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            needs(Arrays.equals(read(clash.uri),sentinel),"Synthetic existing document was not seeded exactly");
            needs(clash.destination.write(original,()->true)==PeerOriginalSave.Result.REFUSED
                    &&Arrays.equals(read(clash.uri),sentinel),"Existing bytes were overwritten or erased");
            Selected revoked=launch(host,"qa-revoked.bin","revoked",false);
            needs(revoked.destination.write(original,()->false)==PeerOriginalSave.Result.CANCELLED
                    &&read(revoked.uri).length==0,"A revoked scope wrote bytes or deleted a blank document");
            Selected partial=launch(host,"qa-partial.bin","partial",false);
            AtomicBoolean withdrawn=new AtomicBoolean(false);
            AtomicBoolean observedChunk=new AtomicBoolean(false);
            PeerOriginalSave.Result aborted=partial.destination.write(original,()->{
                if(withdrawn.get())return false;
                long bytes=size(partial.uri);
                if(bytes!=0){observedChunk.set(bytes>0);withdrawn.set(true);return false;}
                return true;
            });
            needs(observedChunk.get()&&aborted==PeerOriginalSave.Result.PARTIAL
                    &&Arrays.equals(read(partial.uri),Arrays.copyOf(original,PeerOriginalSave.CHUNK)),
                    "Real in-flight withdrawal did not stop at one scoped chunk and preserve honest partial state");
        }finally{runOnMainSync(host::finish);}
    }
    @Override public void onStart(){
        super.onStart();Bundle receipt=new Bundle();
        try{
            verifyActualProvider();
            receipt.putString("result",android.os.Build.VERSION.SDK_INT<30
                    ?"PASS legacy SAF grant refused external write, blank kept and cancel"
                    :"PASS real SAF grant and append provider: 1 MiB exact, cancel, clash, revoke, partial, user copy kept");
            finish(Activity.RESULT_OK,receipt);
        }catch(Throwable failure){
            receipt.putString("result","FAIL "+failure.getClass().getSimpleName());
            if(failure instanceof AssertionError)receipt.putString("assertion",failure.getMessage());
            for(StackTraceElement where:failure.getStackTrace())if(where.getClassName().equals(getClass().getName())){
                receipt.putString("location",where.getMethodName()+":"+where.getLineNumber());break;
            }
            finish(Activity.RESULT_CANCELED,receipt);
        }
    }
}
