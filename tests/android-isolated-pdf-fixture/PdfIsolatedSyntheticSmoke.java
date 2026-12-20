package pro.veor.notes.prototype;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.pdf.PdfDocument;
import android.os.Bundle;
import android.os.Process;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

import static pro.veor.notes.prototype.PdfIsolatedProtocol.*;

public final class PdfIsolatedSyntheticSmoke extends Instrumentation {
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}
    @Override public void onStart(){
        super.onStart();
        Bundle evidence=new Bundle();
        File canary=null;boolean createdCanary=false;
        try{
            Context c=getTargetContext();
            check(PACKAGE.equals(c.getPackageName())&&!Process.isIsolated(),"Disposable parent guard");
            canary=new File(c.getFilesDir(),SYNTHETIC_CANARY);
            createdCanary=canary.createNewFile();
            check(createdCanary,"An existing canary was not touched");
            try(FileOutputStream owned=new FileOutputStream(canary)){owned.write(0x5a);}
            byte[] generated=pdf();
            AtomicBoolean current=new AtomicBoolean(true);
            PdfReadLease.Scope currentScope=new PdfReadLease.Scope(current::get);
            verifyImage(c,generated,currentScope);
            evidence.putString("isolated_read_only_render","pass");

            PdfReadLease.Scope cancelled=new PdfReadLease.Scope(()->true);
            AtomicBoolean actualRead=new AtomicBoolean();
            try(PdfIsolatedQaClient.Visible unexpected=PdfIsolatedQaClient.renderSynthetic(c,generated,0,cancelled,false,()->{
                actualRead.set(true);cancelled.revoke();
            })){
                throw new AssertionError("In-flight revocation yielded a frame");
            }catch(IOException expected){
                check(actualRead.get()&&!cancelled.active(),"Cancellation did not exercise a live descriptor read");
            }
            try(PdfIsolatedQaClient.Visible stale=PdfIsolatedQaClient.renderSynthetic(c,generated,0,currentScope,false,null)){
                currentScope.revoke();
                check(stale.takeIfCurrent()==null,"Rendered result survived revocation before publish");
            }
            evidence.putString("revocation","pass");

            PdfReadLease.Scope crash=new PdfReadLease.Scope(()->true);
            try(PdfIsolatedQaClient.Visible unexpected=PdfIsolatedQaClient.renderSynthetic(c,generated,0,crash,true,null)){
                throw new AssertionError("Terminated renderer produced a frame");
            }catch(PdfIsolatedQaClient.VerifiedRendererDeath verified){/* Armed response and bound DeathRecipient both observed. */}
            verifyImage(c,generated,new PdfReadLease.Scope(()->true));
            evidence.putString("crash_recovery","pass");
            check(canary.delete(),"Fixture canary cleanup failed");createdCanary=false;
            evidence.putString("result","PASS isolated Android PDF render, revoke and crash recovery");
            finish(Activity.RESULT_OK,evidence);
        }catch(Exception|AssertionError failure){
            if(createdCanary&&canary!=null)canary.delete();
            evidence.putString("result","FAIL isolated Android PDF");
            evidence.putString("failure",failure.getClass().getSimpleName());
            if(failure instanceof AssertionError)evidence.putString("assertion",failure.getMessage());
            finish(Activity.RESULT_CANCELED,evidence);
        }
    }
    private static void verifyImage(Context context,byte[] generated,PdfReadLease.Scope scope)throws IOException{
        try(PdfIsolatedQaClient.Visible view=PdfIsolatedQaClient.renderSynthetic(context,generated,0,scope,false,null)){
            check(view.rendererUid!=Process.myUid()&&view.pages==1,"Renderer was not a distinct UID or returned wrong page count");
            Bitmap bmp=view.takeIfCurrent();
            check(bmp!=null,"Missing synthetic page");
            try{
                int mark=bmp.getPixel(20,20);
                check(bmp.getWidth()==210&&bmp.getHeight()==297&&Color.red(mark)>180&&Color.green(mark)<80,"Unexpected bounded raster");
            }finally{bmp.recycle();}
        }
    }
    private static byte[] pdf()throws IOException{
        PdfDocument doc=new PdfDocument();
        try(ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
            PdfDocument.Page page=doc.startPage(new PdfDocument.PageInfo.Builder(210,297,1).create());
            Paint red=new Paint();red.setColor(Color.RED);
            page.getCanvas().drawRect(10,10,40,40,red);doc.finishPage(page);
            doc.writeTo(bytes);return bytes.toByteArray();
        }finally{doc.close();}
    }
    private static void check(boolean yes,String failure){if(!yes)throw new AssertionError(failure);}
}
