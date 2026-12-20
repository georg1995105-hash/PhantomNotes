package pro.veor.notes;

import android.app.Activity;
import android.content.Intent;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Only inside the disposable client fixture package. */
public final class SyntheticSaveHost extends Activity {
    private static final int REQUEST=1;
    private static final String PROVIDER="pro.veor.notes.saf.source";
    static final class Reply {
        final int code;
        final Intent data;
        Reply(int code,Intent data){this.code=code;this.data=data;}
    }
    private volatile CountDownLatch listener;
    private volatile Reply reply;
    void choose(Intent productionRequest){
        if(listener!=null)throw new AssertionError("Previous chooser did not finish");
        listener=new CountDownLatch(1);
        // Same CREATE_DOCUMENT Intent and real Android result/grants; the test alone
        // selects exactly the separately installed fixture provider's picker.
        productionRequest.setClassName(PROVIDER,PROVIDER+".SyntheticDocumentPicker");
        startActivityForResult(productionRequest,REQUEST);
    }
    Reply earlyReply(){return reply;}
    Reply await()throws InterruptedException{
        CountDownLatch open=listener;
        if(open==null||!open.await(12000,TimeUnit.MILLISECONDS)||reply==null)
            throw new AssertionError("Synthetic picker did not return");
        Reply complete=reply;reply=null;listener=null;return complete;
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        CountDownLatch open=listener;
        if(requestCode==REQUEST&&open!=null){reply=new Reply(resultCode,data);open.countDown();}
    }
}
