package pro.veor.notes;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;

final class SpaceViewerMath {
    static final int PAGE=32*1024;
    private SpaceViewerMath(){}

    static int seek(long target,int duration){
        return (int)Math.max(0,Math.min(target,duration));
    }

    static int swipe(float x,float y,int width){
        if(width<=0||Math.abs(x)<=Math.max(width*.15f,Math.abs(y)*1.5f))return 0;
        return x<0?1:-1;
    }

    static boolean swipeDown(float x,float y,int height,float density){
        if(height<=0||density<=0)return false;
        float distance=Math.min(112*density,Math.max(56*density,height*.12f));
        return y>=distance&&y>Math.abs(x)*1.5f;
    }

    static int videoSwipe(float x,float y,int width,float density){
        if(width<=0||density<=0)return 0;
        // A landscape screen should not require a stroke across the entire video.
        float distance=Math.min(88*density,Math.max(48*density,width*.15f));
        if(Math.abs(x)<distance||Math.abs(x)<=Math.abs(y)*1.5f)return 0;
        return x<0?1:-1;
    }

    static int pageCount(long size){
        if(size<=0)return 1;
        return (int)Math.min(Integer.MAX_VALUE,(size-1)/PAGE+1);
    }

    // A code point belongs to the page containing its first UTF-8 byte.
    static String utf8(InputStream in,long size,int page)throws IOException{
        long offset=(long)page*PAGE;
        if(page<0||page>=pageCount(size)||(offset!=0&&in.skip(offset)!=offset))throw new EOFException();
        byte[] buf=new byte[PAGE+3];
        int n=0;
        while(n<buf.length){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            int r=in.read(buf,n,buf.length-n);
            if(r<=0)break;
            n+=r;
        }
        if(size>=0&&n<Math.min(buf.length,size-offset))throw new EOFException();
        int start=0,limit=Math.min(n,PAGE);
        if(page!=0)while(start<n&&(buf[start]&0xc0)==0x80)start++;
        while(limit<n&&(buf[limit]&0xc0)==0x80)limit++;
        String text=new String(buf,start,Math.max(0,limit-start),StandardCharsets.UTF_8);
        if(page==0&&text.startsWith("\ufeff"))text=text.substring(1);
        if(size<0&&limit<n)text+="\n\nПоказано начало файла. Полный текст можно открыть в другом приложении.";
        return text;
    }
}
