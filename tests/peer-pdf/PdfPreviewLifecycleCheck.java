package pro.veor.notes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;

public final class PdfPreviewLifecycleCheck {
    private static final class Frame {int disposals;}
    private static void require(boolean value,String what){if(!value)throw new AssertionError(what);}
    private static byte[] sample(){return "%PDF-1.6\nsynthetic lease bytes\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);}

    public static void main(String[] args)throws Exception{
        PdfReadLease.Scope revoked=new PdfReadLease.Scope();
        byte[] source=sample();
        try(PdfReadLease pdf=PdfReadLease.take(source,revoked)){
            byte[] out=new byte[5];
            require(pdf.read(0,5,out)==5&&new String(out,StandardCharsets.US_ASCII).equals("%PDF-"),"valid lease");
            revoked.revoke();
            try{pdf.read(0,5,out);throw new AssertionError("read after revoke");}catch(IOException expected){}
        }
        require(Arrays.equals(source,new byte[source.length]),"lease must zero handed-over bytes");
        byte[] invalid="invalid content to clear".getBytes(StandardCharsets.US_ASCII);
        try{PdfReadLease.take(invalid,new PdfReadLease.Scope());throw new AssertionError("accepted invalid PDF");}
        catch(IOException expected){require(Arrays.equals(invalid,new byte[invalid.length]),"rejected bytes not erased");}

        PdfFrameSlot<Frame> slot=new PdfFrameSlot<>(f->f.disposals++);
        PdfReadLease.Scope a=new PdfReadLease.Scope(),b=new PdfReadLease.Scope();
        Frame stale=new Frame(),live=new Frame(),pending=new Frame();
        CountDownLatch cancelled=new CountDownLatch(1);
        slot.begin(a);
        boolean[] lateAccepted={true};
        Thread late=new Thread(()->{
            try{cancelled.await();lateAccepted[0]=slot.offer(a,stale);}
            catch(InterruptedException stopped){Thread.currentThread().interrupt();}
        });
        late.start();
        slot.clear();
        slot.begin(b);
        cancelled.countDown();late.join(2000);
        require(!late.isAlive()&&!lateAccepted[0]&&stale.disposals==1,"old request published after swap");
        require(slot.offer(b,live)&&slot.show(b)==live&&live.disposals==0,"current result is displayed");
        slot.clear();slot.clear();
        require(!b.active()&&live.disposals==1&&slot.show(b)==null,"visible frame must disappear exactly once on revoke");

        PdfReadLease.Scope c=new PdfReadLease.Scope();
        slot.begin(c);require(slot.offer(c,pending),"queued frame");
        c.revoke();
        require(slot.show(c)==null,"queued result after background revocation");
        slot.clear();
        require(pending.disposals==1,"queued result must be erased");
        System.out.println("PASS PDF lease ownership, stale/queued raster rejection and shown raster clear");
    }
}
