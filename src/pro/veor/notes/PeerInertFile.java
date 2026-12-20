package pro.veor.notes;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Metadata policy only. The receiver must not inspect or dispatch the payload using this name. */
final class PeerInertFile {
    static final int MAX_BYTES=1<<20, LIMIT=3, MAX_NAME_BYTES=240, MAX_NAME_POINTS=80;
    private static final String FALLBACK="Вложение";
    private static final String BAD_ASCII="/\\<>:\"|?*";
    private static final Pattern MIME=Pattern.compile("[a-z0-9][a-z0-9!#$&^_.+\\-]*/[a-z0-9][a-z0-9!#$&^_.+\\-]*");
    private static final Pattern RESERVED=Pattern.compile("(?i)CON|PRN|AUX|NUL|CONIN\\$|CONOUT\\$|COM[0-9]|LPT[0-9]");

    private static final String[] TYPED_MIME={
        "image/jpeg","image/pjpeg","image/jpg","image/jpe",
        "image/png","image/x-png","image/apng","image/webp",
        "image/x-webp","application/pdf","application/x-pdf","application/acrobat",
        "text/pdf","audio/mpeg","audio/x-mpeg","audio/mp3",
        "audio/x-mp3","audio/mpeg3","audio/x-mpeg-3","audio/mpg",
        "audio/x-mpg","audio/mpeg-3","audio/mp2","audio/mpa",
        "audio/wav","audio/x-wav","audio/wave","audio/vnd.wave",
        "audio/x-wave","text/html","application/html","application/x-html",
        "application/xhtml+xml","application/xhtml"
    };

    static String displayName(String raw) {
        if(raw==null||raw.isEmpty())return FALLBACK;
        StringBuilder safe=new StringBuilder();
        for(int i=0;i<raw.length();){
            int cp=raw.codePointAt(i); i+=Character.charCount(cp);
            int kind=Character.getType(cp);
            if(kind==Character.CONTROL||kind==Character.FORMAT||kind==Character.SURROGATE
                ||kind==Character.PRIVATE_USE||kind==Character.UNASSIGNED||kind==Character.LINE_SEPARATOR
                ||kind==Character.PARAGRAPH_SEPARATOR||cp==0x034f)continue;
            if(Character.isWhitespace(cp)||Character.isSpaceChar(cp)){
                if(safe.length()>0&&safe.charAt(safe.length()-1)!=' ')safe.append(' ');
                continue;
            }
            if(BAD_ASCII.indexOf(cp)>=0||cp==0x2044||cp==0x2215||cp==0x29f8||cp==0x29f9
                ||cp==0xff0f||cp==0xff3c||cp==0xfe68||cp==0xfe55||cp==0xff1a
                ||cp==0xff1c||cp==0xff1e||cp==0xff02||cp==0xff5c||cp==0xff1f||cp==0xff0a
                ||cp==0xfe64||cp==0xfe65||cp==0xfe56||cp==0xfe61)cp='_';
            if(cp==0xff0e||cp==0xfe52||cp==0x2024||cp==0x3002)cp='.';
            safe.appendCodePoint(cp);
        }
        String nfc=Normalizer.normalize(safe,Normalizer.Form.NFC);
        int start=0;
        while(start<nfc.length()&&(nfc.charAt(start)=='.'||nfc.charAt(start)==' '))start++;
        int end=start,bytes=0,points=0;
        for(;end<nfc.length()&&points<MAX_NAME_POINTS;points++){
            int cp=nfc.codePointAt(end), size=cp<0x80?1:cp<0x800?2:cp<0x10000?3:4;
            if(bytes+size>MAX_NAME_BYTES)break;
            bytes+=size; end+=Character.charCount(cp);
        }
        while(end>start&&(nfc.charAt(end-1)==' '||nfc.charAt(end-1)=='.'))end--;
        if(end<=start)return FALLBACK;
        String result=nfc.substring(start,end);
        if(result.charAt(0)=='-')result="_"+result.substring(1);
        int dot=result.indexOf('.');
        String stem=(dot<0?result:result.substring(0,dot)).trim();
        if(RESERVED.matcher(Normalizer.normalize(stem,Normalizer.Form.NFKC)).matches())return FALLBACK;
        return result;
    }

    static boolean canonicalName(String name) {return name!=null&&name.equals(displayName(name));}

    /** Exclude established typed families based on the declaration, regardless of type validation. */
    static boolean isInertMime(String raw) {
        if(raw==null||raw.length()>1024||raw.indexOf(0)>=0)return false;
        int semicolon=raw.indexOf(';');
        String type=(semicolon<0?raw:raw.substring(0,semicolon)).trim();
        for(int i=0;i<type.length();i++)if(type.charAt(i)>127)return false;
        type=type.toLowerCase(Locale.ROOT);
        if(!MIME.matcher(type).matches())return false;
        for(String typed:TYPED_MIME)if(typed.equals(type))return false;
        return true;
    }

    /** SQLite prefilter uses the very same declaration family table; Java rechecks selected rows. */
    static String inertMimeSql() {
        String base="lower(trim(substr(a.mime,1,instr(a.mime||';',';')-1),char("
            +"1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31,32)))";
        return "instr(a.mime,char(0))=0 AND length(a.mime)<=1024"
            +" AND "+base+" GLOB '[a-z0-9]*/[a-z0-9]*'"
            +" AND "+base+" NOT GLOB '*/*/*'"
            +" AND "+base+" NOT GLOB '*[^a-z0-9!#$&^_.+/-]*'"
            +" AND "+base+" NOT IN ('"+String.join("','",TYPED_MIME)+"')";
    }

    private PeerInertFile() {}
}
