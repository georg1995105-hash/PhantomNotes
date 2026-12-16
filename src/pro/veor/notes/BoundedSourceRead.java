package pro.veor.notes;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** Assembles a cloud-sized local block through existing protected storage reads.
 * No cloud protocol, credentials, Android APIs or alternative storage route. */
public final class BoundedSourceRead {
    private static final int MAX_BLOCK=1024*1024;
    private BoundedSourceRead(){}
    @FunctionalInterface public interface Slice {
        /** Return an exclusively owned buffer; caller clears it. */
        byte[] read(long offset,int length)throws IOException;
    }
    private static void guard(BooleanSupplier live)throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted()||!live.getAsBoolean())
            throw new InterruptedIOException("Cloud source unavailable");
    }
    public static byte[] readSliced(long offset,int length,int maxSlice,Slice reader,BooleanSupplier live)throws IOException{
        if(offset<0||length<0||length>MAX_BLOCK||offset>Long.MAX_VALUE-length||maxSlice<=0||maxSlice>MAX_BLOCK)
            throw new IOException("Invalid cloud source range");
        guard(live);
        byte[] whole=new byte[length];boolean exact=false;
        try{
            for(int position=0;position<length;){
                guard(live);
                int count=Math.min(maxSlice,length-position);
                byte[] part=reader.read(offset+position,count);
                try{
                    if(part==null||part.length!=count)throw new IOException("Cloud source ended or changed");
                    guard(live);
                    System.arraycopy(part,0,whole,position,count);
                }finally{if(part!=null)Arrays.fill(part,(byte)0);}
                position+=count;
            }
            guard(live);exact=true;
            return whole;
        }finally{if(!exact)Arrays.fill(whole,(byte)0);}
    }
}
