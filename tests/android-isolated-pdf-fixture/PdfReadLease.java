package pro.veor.notes.prototype;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Local buffer and admission gate; a PDF parser is deliberately not implemented here. */
final class PdfReadLease implements AutoCloseable {
    static final int MAX_BYTES=4*1024*1024,MAX_PAGES=64,MAX_PAGE_POINTS=12000,MAX_PIXELS_PER_SIDE=1440;

    static final class Scope {
        private final AtomicBoolean revoked=new AtomicBoolean();
        private final BooleanSupplier attachmentStillCurrent;
        Scope(BooleanSupplier attachmentStillCurrent){this.attachmentStillCurrent=attachmentStillCurrent;}
        boolean active(){
            if(revoked.get()||attachmentStillCurrent==null)return false;
            try{return attachmentStillCurrent.getAsBoolean()&&!revoked.get();}
            catch(RuntimeException denied){return false;}
        }
        void require()throws IOException{if(!active())throw new IOException("PDF access unavailable");}
        void revoke(){revoked.set(true);}
    }

    private final Scope scope;
    private byte[] bytes;
    private PdfReadLease(byte[] bytes,Scope scope){this.bytes=bytes;this.scope=scope;}

    static PdfReadLease open(byte[] supplied,Scope scope)throws IOException{
        if(scope==null||supplied==null||supplied.length<15||supplied.length>MAX_BYTES)
            throw new IOException("PDF size unavailable");
        scope.require();
        byte[] copy=supplied.clone();
        if(!headerAndTrailer(copy)||!scope.active()){
            Arrays.fill(copy,(byte)0);
            throw new IOException("PDF format or access unavailable");
        }
        return new PdfReadLease(copy,scope);
    }
    private static boolean headerAndTrailer(byte[] bytes){
        if(!equalsAt(bytes,0,"%PDF-")||bytes[6]!='.'||
                !(bytes[5]=='1'&&bytes[7]>='0'&&bytes[7]<='7'||bytes[5]=='2'&&bytes[7]=='0')||
                bytes[8]!='\r'&&bytes[8]!='\n')return false;
        int end=bytes.length,limit=Math.max(9,end-4096);
        while(end>limit&&isSpace(bytes[end-1]))end--;
        return end-5>=limit&&equalsAt(bytes,end-5,"%%EOF");
    }
    private static boolean isSpace(byte b){return b==0||b==9||b==10||b==12||b==13||b==32;}
    private static boolean equalsAt(byte[] bytes,int start,String value){
        for(int i=0;i<value.length();i++)if(bytes[start+i]!=(byte)value.charAt(i))return false;
        return true;
    }
    private void requireOpen()throws IOException{
        if(bytes==null)throw new IOException("PDF access unavailable");
        scope.require();
    }
    synchronized long size()throws IOException{requireOpen();return bytes.length;}
    synchronized int read(long position,int requested,byte[] buffer)throws IOException{
        if(position<0||requested<0||buffer==null||requested>buffer.length)throw new IOException("Invalid PDF range");
        requireOpen();
        if(position>=bytes.length||requested==0)return 0;
        int read=(int)Math.min(requested,bytes.length-position);
        System.arraycopy(bytes,(int)position,buffer,0,read);
        if(!scope.active()){
            Arrays.fill(buffer,0,read,(byte)0);
            close();
            throw new IOException("PDF access unavailable");
        }
        return read;
    }
    synchronized void invalidate(){scope.revoke();close();}
    @Override public synchronized void close(){
        if(bytes!=null){Arrays.fill(bytes,(byte)0);bytes=null;}
    }
    static void validatePageIndex(int index,int total)throws IOException{
        if(total<1||total>MAX_PAGES||index<0||index>=total)throw new IOException("PDF page outside limits");
    }
    static int[] rasterSize(int width,int height)throws IOException{
        if(width<1||height<1||width>MAX_PAGE_POINTS||height>MAX_PAGE_POINTS)
            throw new IOException("PDF page dimensions outside limits");
        int side=Math.max(width,height);
        if(side<=MAX_PIXELS_PER_SIDE)return new int[]{width,height};
        return new int[]{Math.max(1,width*MAX_PIXELS_PER_SIDE/side),Math.max(1,height*MAX_PIXELS_PER_SIDE/side)};
    }
}
