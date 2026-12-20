package pro.veor.notes;

import android.app.Activity;
import android.app.Instrumentation;
import android.graphics.Color;
import android.os.SystemClock;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.os.Bundle;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Disposable instrumentation: compiles real preview components but carries no Notes content, keys or permissions. */
public final class PdfPreviewAndroidCheck extends Instrumentation {
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}

    @Override public void onStart(){
        PdfPreviewFixture activity=null;
        Bundle receipt=new Bundle();
        int result=Activity.RESULT_CANCELED;
        try{
            activity=(PdfPreviewFixture)startActivitySync(new Intent(getTargetContext(),PdfPreviewFixture.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            PdfPreviewFixture host=activity;
            PeerPdfPreview[] preview=new PeerPdfPreview[1];
            runOnMainSync(()->{preview[0]=new PeerPdfPreview(host);host.setContentView(preview[0]);});
            ready(preview[0]);
            AtomicReference<Bitmap> shown=new AtomicReference<>();
            CountDownLatch displayed=new CountDownLatch(1);
            runOnMainSync(()->preview[0].renderPage(syntheticPdf(),0,count->{
                if(count==1&&preview[0].getDrawable() instanceof BitmapDrawable){
                    Bitmap bitmap=((BitmapDrawable)preview[0].getDrawable()).getBitmap();
                    if(bitmap.getWidth()==120&&bitmap.getHeight()==90&&bitmap.getPixel(20,50)==Color.BLACK
                            &&bitmap.getPixel(2,2)==Color.WHITE)shown.set(bitmap);
                }
                displayed.countDown();
            }));
            require(displayed.await(12,TimeUnit.SECONDS)&&shown.get()!=null,"actual one-page PDF must show");
            boolean[] cleared={false};
            runOnMainSync(()->{
                preview[0].close();
                cleared[0]=preview[0].getDrawable()==null&&shown.get().isRecycled();
            });
            require(cleared[0],"shown bitmap must immediately clear and dispose");

            AtomicInteger staleCallbacks=new AtomicInteger();
            runOnMainSync(()->{preview[0]=new PeerPdfPreview(host);host.setContentView(preview[0]);});
            ready(preview[0]);
            runOnMainSync(()->{
                preview[0].renderPage(syntheticPdf(),0,n->staleCallbacks.incrementAndGet());
                // Scheduled cancellation; late-worker results are tested separately by the host fixture.
                preview[0].close();
            });
            waitForIdleSync();
            CountDownLatch recovered=new CountDownLatch(1);
            AtomicInteger pages=new AtomicInteger();
            runOnMainSync(()->{preview[0]=new PeerPdfPreview(host);host.setContentView(preview[0]);});
            ready(preview[0]);
            runOnMainSync(()->preview[0].renderPage(syntheticPdf(),0,n->{pages.set(n);recovered.countDown();}));
            require(recovered.await(12,TimeUnit.SECONDS)&&pages.get()==1,"preview must recover after cancellation");
            require(staleCallbacks.get()==0,"closed request must not publish");
            runOnMainSync(()->preview[0].setVisibility(android.view.View.GONE));
            waitForIdleSync();
            runOnMainSync(()->cleared[0]=preview[0].getDrawable()==null);
            require(cleared[0],"hidden preview must clear pixels");
            receipt.putString("result","PASS application PDF preview displayed/cleared, stale request suppressed, recovered");
            result=Activity.RESULT_OK;
        }catch(Exception|AssertionError failed){
            receipt.putString("result","FAIL "+failed.getClass().getSimpleName()+": "+failed.getMessage());
        }finally{
            try{if(activity!=null){PdfPreviewFixture host=activity;runOnMainSync(host::finish);}}
            finally{finish(result,receipt);}
        }
    }

    private void ready(PeerPdfPreview view){
        long timeout=SystemClock.uptimeMillis()+3000;
        boolean[] ready={false};
        do{
            runOnMainSync(()->ready[0]=view.isAttachedToWindow()&&view.isShown()&&view.getWidth()>0&&view.getHeight()>0);
            if(ready[0])return;
            SystemClock.sleep(25);
        }while(SystemClock.uptimeMillis()<timeout);
        throw new AssertionError("PDF preview did not attach and lay out");
    }

    private static void require(boolean good,String reason){if(!good)throw new AssertionError(reason);}
    private static byte[] syntheticPdf(){
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        put(out,"%PDF-1.4\n");
        String body="0 0 0 rg 10 10 100 50 re f\n";
        String[] parts={"<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Count 1 /Kids [3 0 R] >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 120 90] /Resources << >> /Contents 4 0 R >>",
            "<< /Length "+body.length()+" >>\nstream\n"+body+"endstream"};
        int[] offsets=new int[parts.length];
        for(int i=0;i<parts.length;i++){
            offsets[i]=out.size();put(out,(i+1)+" 0 obj\n"+parts[i]+"\nendobj\n");
        }
        int xref=out.size();
        put(out,"xref\n0 5\n0000000000 65535 f \n");
        for(int offset:offsets)put(out,String.format(java.util.Locale.ROOT,"%010d 00000 n \n",offset));
        put(out,"trailer\n<< /Size 5 /Root 1 0 R >>\nstartxref\n"+xref+"\n%%EOF\n");
        return out.toByteArray();
    }
    private static void put(ByteArrayOutputStream out,String s){
        byte[] bytes=s.getBytes(StandardCharsets.US_ASCII);out.write(bytes,0,bytes.length);
    }
}
