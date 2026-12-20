package pro.veor.notes;

import java.nio.charset.StandardCharsets;
import java.util.Random;

final class PeerInertFileCheck {
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static void name(String raw,String want){
        String got=PeerInertFile.displayName(raw);
        check(want.equals(got),"unexpected name "+got);
        check(PeerInertFile.canonicalName(got),"not canonical");
    }
    public static void main(String[] args){
        name("Акт сверки.xlsx","Акт сверки.xlsx");
        name("cafe\u0301.pdf","café.pdf");
        name(" ../Q1\\test\u202edocx.txt ","_Q1_testdocx.txt");
        name("．\u200b.hidden\uFF0F..","hidden_");
        name("one\u00a0   two\n","one two");
        name("..","Вложение"); name(null,"Вложение"); name("CON .csv","Вложение");
        name("LPT¹","Вложение"); name("-name","_name"); name("a\uD800b","ab");
        check(!PeerInertFile.canonicalName("../file")&&!PeerInertFile.canonicalName("cafe\u0301"),"wire noncanonical name");
        String cyr="Ж".repeat(90), emoji="😀".repeat(90);
        name(cyr,"Ж".repeat(80)); name(emoji,"😀".repeat(60));
        for(String mime:new String[]{"application/Kml","IMAGE/JPEG"," image/png ","image/webp","application/pdf; parameter=test",
            "audio/wav","audio/x-wav","audio/wave","audio/vnd.wave","audio/mpeg","audio/mp3","audio/x-mp3",
            "text/HTML ; charset=bogus","application/xhtml+xml","audio/*","text / html","",null}){
            check(!PeerInertFile.isInertMime(mime),"incorrect fallback for "+mime);
        }
        for(String mime:new String[]{"application/zip","application/octet-stream","text/plain; charset=UTF-8",
            "application/vnd.android.package-archive","video/mp4","text/csv"}){
            check(PeerInertFile.isInertMime(mime),"omitted inert type "+mime);
        }
        Random random=new Random(4711);
        for(int i=0;i<1000;i++){
            StringBuilder in=new StringBuilder();
            for(int j=0;j<130;j++)in.appendCodePoint(random.nextInt(0x110000));
            String out=PeerInertFile.displayName(in.toString());
            check(PeerInertFile.canonicalName(out),"canonical normalization changed with repeated input");
            check(out.codePointCount(0,out.length())<=80&&out.getBytes(StandardCharsets.UTF_8).length<=240,"name cap");
        }
        if(args.length!=0)System.out.println(PeerInertFile.inertMimeSql());
        else System.out.println("PeerInertFileCheck PASS");
    }
}
