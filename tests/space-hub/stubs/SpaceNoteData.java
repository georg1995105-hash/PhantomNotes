package pro.veor.notes;
import java.io.IOException;
import android.content.Context;
// Storage is Android SQLite; the host transport tests have no personal DB.
final class SpaceNoteData {static final int ROWS=24,CHARS=4096; static byte[] page(Context c,long note,long cursor,long revision)throws IOException{throw new IOException("No Android database");}}
