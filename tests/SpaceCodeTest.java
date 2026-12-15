package pro.veor.notes;

import java.util.Arrays;
import java.security.GeneralSecurityException;

public class SpaceCodeTest {
    public static void main(String[] args)throws Exception{
        String raw=SpaceCode.fresh();
        SpaceCode a=new SpaceCode(raw);
        SpaceCode b=new SpaceCode("relay.example.org/"+raw);
        assert a.room.equals(b.room)&&a.host.isEmpty();
        assert a.room.length()==64;
        String me=SpaceCode.id(),you=SpaceCode.id();
        byte[] page=SpaceCode.random(262144);
        byte[] data=a.crypt(true,me,you,0,page);
        assert Arrays.equals(page,b.crypt(false,me,you,0,data));
        assert !Arrays.equals(data,a.crypt(true,me,you,0,page));
        try{b.crypt(false,me,you,1,data);throw new AssertionError();}
        catch(GeneralSecurityException expected){}
        try{b.crypt(false,you,me,0,data);throw new AssertionError();}
        catch(GeneralSecurityException expected){}
        data[19]^=1;
        try{b.crypt(false,me,you,0,data);throw new AssertionError();}
        catch(GeneralSecurityException expected){}
        for(String invalid:new String[]{"",raw+"A","localhost/"+raw,"example.org/path/"+raw,"invalid@host.com/"+raw}){
            try{new SpaceCode(invalid);throw new AssertionError();}
            catch(IllegalArgumentException expected){}
        }
        System.out.println("Space code, directional frames, tamper and replay rejection OK");
    }
}
