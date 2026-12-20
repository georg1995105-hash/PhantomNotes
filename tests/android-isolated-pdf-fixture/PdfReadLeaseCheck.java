package pro.veor.notes.prototype;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class PdfReadLeaseCheck {
    interface Operation {void run()throws Exception;}
    static void check(boolean result,String reason){if(!result)throw new AssertionError(reason);}
    static void denied(Operation operation,String reason)throws Exception{
        try{operation.run();throw new AssertionError(reason);}catch(IOException expected){}
    }
    static byte[] doc(String inner){return ("%PDF-1.4\n"+inner+"\n%%EOF\n").getBytes(StandardCharsets.US_ASCII);}
    public static void main(String[] args)throws Exception{
        byte[] synthetic=doc("1 0 obj << /Type /Catalog >> endobj");
        AtomicBoolean current=new AtomicBoolean(true);
        PdfReadLease.Scope existing=new PdfReadLease.Scope(current::get);
        try(PdfReadLease lease=PdfReadLease.open(synthetic,existing)){
            byte[] buffer=new byte[12];
            check(lease.size()==synthetic.length,"wrong size");
            check(lease.read(0,5,buffer)==5&&new String(buffer,0,5,StandardCharsets.US_ASCII).equals("%PDF-"),"header read");
            check(lease.read(synthetic.length-6,10,buffer)==6&&new String(buffer,0,6,StandardCharsets.US_ASCII).equals("%%EOF\n"),"bounded read across EOF");
            check(lease.read(Long.MAX_VALUE,5,buffer)==0,"huge seek did not stop at EOF");
            denied(()->lease.read(-1,5,buffer),"negative seek accepted");
            denied(()->lease.read(0,13,buffer),"oversized destination accepted");
            synthetic[0]='X';
            check(lease.read(0,1,buffer)==1&&buffer[0]=='%',"original caller mutated private snapshot");
            current.set(false);
            denied(()->lease.read(0,1,buffer),"withdrawn authorization did not block reads");
            existing.revoke();
            current.set(true);
            denied(()->lease.size(),"revoked token resurrected with a new permission");
        }
        PdfReadLease.Scope active=new PdfReadLease.Scope(()->true);
        denied(()->PdfReadLease.open(null,active),"null PDF accepted");
        denied(()->PdfReadLease.open(new byte[PdfReadLease.MAX_BYTES+1],active),"oversized PDF accepted");
        denied(()->PdfReadLease.open("not PDF payload %%EOF".getBytes(StandardCharsets.US_ASCII),active),"non-PDF accepted");
        denied(()->PdfReadLease.open("%PDF-1.4\nunfinished".getBytes(StandardCharsets.US_ASCII),active),"missing EOF accepted");
        denied(()->PdfReadLease.open("%PDF-1.4\n%%EOF<script>".getBytes(StandardCharsets.US_ASCII),active),"arbitrary bytes after EOF accepted");
        PdfReadLease.Scope broken=new PdfReadLease.Scope(()->{throw new IllegalStateException();});
        denied(()->PdfReadLease.open(doc("synthetic"),broken),"stale/missing provider treated as authorized");
        AtomicInteger checks=new AtomicInteger();
        PdfReadLease.Scope midRead=new PdfReadLease.Scope(()->checks.incrementAndGet()<4);
        try(PdfReadLease lease=PdfReadLease.open(doc("synthetic"),midRead)){
            byte[] buffer=new byte[5];Arrays.fill(buffer,(byte)7);
            denied(()->lease.read(0,5,buffer),"revoke during copy did not fail");
            check(Arrays.equals(buffer,new byte[5]),"bytes leaked into the revoked callback buffer");
            denied(()->lease.size(),"copy after revocation kept the descriptor readable");
        }
        PdfReadLease closed=PdfReadLease.open(doc("synthetic"),active);closed.close();
        denied(()->closed.size(),"closed descriptor remained readable");
        PdfReadLease valid=PdfReadLease.open(doc("synthetic"),active);valid.invalidate();
        denied(()->valid.size(),"explicit invalidation did not close the descriptor");
        PdfReadLease.validatePageIndex(0,1);PdfReadLease.validatePageIndex(63,64);
        denied(()->PdfReadLease.validatePageIndex(0,65),"excessive page count accepted");
        denied(()->PdfReadLease.validatePageIndex(64,64),"out-of-range page accepted");
        denied(()->PdfReadLease.rasterSize(0,100),"empty page accepted");
        denied(()->PdfReadLease.rasterSize(12001,100),"excessive page dimension accepted");
        int[] dimensions=PdfReadLease.rasterSize(10000,6000);
        check(dimensions[0]==1440&&dimensions[1]==864,"raster cap or proportions changed");
        System.out.println("PASS: header/EOF and byte/page/bitmap limits, owned random access, revoked read scrub, close and no token reuse");
    }
}
