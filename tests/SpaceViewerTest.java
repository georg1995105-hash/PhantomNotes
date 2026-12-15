package pro.veor.notes;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class SpaceViewerTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        int page=SpaceViewerMath.PAGE;
        check(SpaceViewerMath.pageCount(0)==1&&SpaceViewerMath.pageCount(page)==1);
        check(SpaceViewerMath.pageCount(page+1)==2);
        check(SpaceViewerMath.pageCount(Long.MAX_VALUE)==Integer.MAX_VALUE);
        check(SpaceViewerMath.seek(-10000,5000)==0);
        check(SpaceViewerMath.seek(10000,5000)==5000);
        check(SpaceViewerMath.seek(Integer.MAX_VALUE+10000L,Integer.MAX_VALUE)==Integer.MAX_VALUE);
        check(SpaceViewerMath.seek(12000,27000)==12000);
        check(SpaceViewerMath.swipe(80,0,500)==-1&&SpaceViewerMath.swipe(-80,0,500)==1);
        check(SpaceViewerMath.swipe(80,100,500)==0&&SpaceViewerMath.swipe(55,0,500)==0);
        for(int shift=0;shift<=4;shift++){
            char[] chars=new char[page-shift];
            Arrays.fill(chars,'x');
            String sample=new String(chars)+"🌲Файл";
            byte[] data=sample.getBytes(StandardCharsets.UTF_8);
            String first=SpaceViewerMath.utf8(new ByteArrayInputStream(data),data.length,0);
            String next=SpaceViewerMath.utf8(new ByteArrayInputStream(data),data.length,1);
            check((first+next).equals(sample));
        }
        byte[] bom="\ufeffтекст".getBytes(StandardCharsets.UTF_8);
        check("текст".equals(SpaceViewerMath.utf8(new ByteArrayInputStream(bom),bom.length,0)));
        try{
            SpaceViewerMath.utf8(new ByteArrayInputStream(bom),bom.length+1,0);
            throw new AssertionError("Truncated input accepted");
        }catch(EOFException expected){}
        System.out.println("SpaceViewerTest OK");
    }
}
