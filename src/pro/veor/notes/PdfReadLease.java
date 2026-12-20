package pro.veor.notes;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local buffer and admission gate; a PDF parser is deliberately not implemented here. */
final class PdfReadLease implements AutoCloseable {
    static final int MAX_BYTES=4*1024*1024,MAX_PAGES=64,MAX_PAGE_POINTS=12000,MAX_PIXELS_PER_SIDE=1440;

    static final class Scope {
        private final AtomicBoolean revoked=new AtomicBoolean();
        boolean active(){return !revoked.get();}
        void require()throws IOException{if(!active())throw new IOException("PDF access unavailable");}
        void revoke(){revoked.set(true);}
    }

    private final Scope scope;
    private byte[] bytes;
    private PdfReadLease(byte[] bytes,Scope scope){this.bytes=bytes;this.scope=scope;}

    /** Takes exclusive ownership, including on failure. No file or provider path leaves the app. */
    static PdfReadLease take(byte[] supplied,Scope scope)throws IOException{
        if(scope==null||supplied==null||supplied.length<15||supplied.length>MAX_BYTES
                ||!scope.active()||!headerAndTrailer(supplied)){
            if(supplied!=null)Arrays.fill(supplied,(byte)0);
            throw new IOException("PDF format or access unavailable");
        }
        return new PdfReadLease(supplied,scope);
    }
    Scope scope(){return scope;}
    static boolean headerAndTrailer(byte[] bytes){
        return bytes!=null&&bytes.length>=15&&bytes.length<=MAX_BYTES&&validHeader(bytes)&&validTrailer(bytes);
    }
    /** Source admission only: read a bounded header and tail without invoking a PDF parser. */
    static boolean headerAndTrailer(RandomAccessFile file,int length)throws IOException{
        if(length<15||length>MAX_BYTES||file.length()!=length)return false;
        byte[] head=new byte[9],tail=new byte[Math.min(length,4096)];
        file.seek(0);file.readFully(head);
        if(!validHeader(head))return false;
        file.seek(length-tail.length);file.readFully(tail);
        return file.length()==length&&validTrailer(tail);
    }
    private static boolean validHeader(byte[] bytes){
        return equalsAt(bytes,0,"%PDF-")&&bytes[6]=='.'
            &&(bytes[5]=='1'&&bytes[7]>='0'&&bytes[7]<='7'||bytes[5]=='2'&&bytes[7]=='0')
            &&(bytes[8]=='\r'||bytes[8]=='\n');
    }
    private static boolean validTrailer(byte[] bytes){
        int end=bytes.length,limit=Math.max(0,end-4096);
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
    void invalidate(){scope.revoke();close();}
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
