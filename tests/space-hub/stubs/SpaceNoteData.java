package pro.veor.notes;
import java.io.IOException;
import android.content.Context;
// Storage is Android SQLite; the host transport tests have no personal DB.
final class SpaceNoteData {static final int ROWS=24,CHARS=4096; static byte[] page(Context c,long note,long cursor,long revision)throws IOException{throw new IOException("No Android database");}
    static byte[] page(Context c,long note,long cursor,long revision,boolean photos)throws IOException{return page(c,note,cursor,revision);}
    static byte[] page(Context c,long note,long cursor,long revision,boolean photos,boolean voice)throws IOException{return page(c,note,cursor,revision);}
    static byte[] page(Context c,long note,long cursor,long revision,boolean photos,boolean voice,boolean pdf)throws IOException{return page(c,note,cursor,revision);}
    static byte[] photo(Context c,long note,long revision,String id,int cursor)throws IOException{throw new IOException("No Android database");}
    static byte[] photo(Context c,long note,long revision,String id,int cursor,boolean voice)throws IOException{return photo(c,note,revision,id,cursor);}
    static byte[] photo(Context c,long note,long revision,String id,int cursor,boolean voice,boolean pdf)throws IOException{return photo(c,note,revision,id,cursor);}
    static byte[] page(Context c,long note,long cursor,long revision,boolean photos,boolean voice,boolean pdf,boolean wav)throws IOException{return page(c,note,cursor,revision);}
    static byte[] photo(Context c,long note,long revision,String id,int cursor,boolean voice,boolean pdf,boolean wav)throws IOException{return photo(c,note,revision,id,cursor);}
    static byte[] page(Context c,long note,long cursor,long revision,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html)throws IOException{return page(c,note,cursor,revision);}
    static byte[] photo(Context c,long note,long revision,String id,int cursor,boolean voice,boolean pdf,boolean wav,boolean html)throws IOException{return photo(c,note,revision,id,cursor);}
    static byte[] page(Context c,long note,long cursor,long revision,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras)throws IOException{return page(c,note,cursor,revision);}
    static byte[] photo(Context c,long note,long revision,String id,int cursor,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras)throws IOException{return photo(c,note,revision,id,cursor);}
    static byte[] page(Context c,long note,long cursor,long revision,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert)throws IOException{return page(c,note,cursor,revision);}
    static byte[] photo(Context c,long note,long revision,String id,int cursor,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert)throws IOException{return photo(c,note,revision,id,cursor);}
}
