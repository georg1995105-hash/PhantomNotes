package pro.veor.notes;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;

/** A live text projection. Never read or transmit attachments, PIN rows, drafts or links. */
final class SpaceNoteData {
    static final int ROWS=24,CHARS=4096;
    private static final String VISIBLE="n.kind=1 AND n.protected_note=0"
        +" AND NOT EXISTS (SELECT 1 FROM note_pin p WHERE p.note=n.id)"
        // A recovery grant applies only to its sync room, never to the group's live reader.
        +" AND NOT EXISTS (SELECT 1 FROM note_local_state s WHERE s.note=n.id AND (s.hidden=1 OR s.isolated=1))"
        +" AND (length(trim(n.title))>0 OR length(trim(n.body))>0)";
    static byte[] page(Context app,long note,long cursor,long revision)throws IOException{
        if(note<0||cursor<0||revision<0||note>0&&cursor>Integer.MAX_VALUE-CHARS-1)throw new IOException();
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(bytes);
        // A remote read must never initialize, migrate or create the owner's database.
        File path=app.getDatabasePath("notes.db");
        if(!path.isFile()){
            if(note!=0)throw new IOException("Note unavailable");
            return new byte[]{0,0};
        }
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(path.getAbsolutePath(),null,
                SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS)){
            if(note==0){
                String sql="SELECT n.id,n.changed,substr(CASE WHEN length(trim(n.title))>0 THEN n.title ELSE n.body END,1,128)"
                    +" FROM notes n WHERE "+VISIBLE+(cursor==0?"":" AND n.id<?")+" ORDER BY n.id DESC LIMIT "+(ROWS+1);
                try(Cursor c=db.rawQuery(sql,cursor==0?null:new String[]{Long.toString(cursor)})){
                    int count=Math.min(ROWS,c.getCount());out.writeByte(count);out.writeBoolean(c.getCount()>count);
                    for(int i=0;i<count&&c.moveToNext();i++){out.writeLong(c.getLong(0));out.writeLong(c.getLong(1));out.writeUTF(c.getString(2));}
                }
            }else{
                String sql="SELECT n.changed,substr(n.title,1,256),substr(n.body,?,?) FROM notes n WHERE n.id=? AND "+VISIBLE;
                try(Cursor c=db.rawQuery(sql,new String[]{Long.toString(cursor+1),Integer.toString(CHARS+1),Long.toString(note)})){
                    if(!c.moveToFirst()||c.getLong(0)!=revision)throw new IOException("Note changed or hidden");
                    String body=c.getString(2);int length=body.codePointCount(0,body.length());
                    out.writeBoolean(length>CHARS);out.writeUTF(c.getString(1));
                    out.writeUTF(length<=CHARS?body:body.substring(0,body.offsetByCodePoints(0,CHARS)));
                }
            }
        }
        out.flush();return bytes.toByteArray();
    }
    private SpaceNoteData(){}
}
