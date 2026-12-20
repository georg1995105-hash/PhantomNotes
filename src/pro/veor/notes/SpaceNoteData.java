package pro.veor.notes;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;

/** A scoped projection. Never read or transmit protected notes, PIN rows, drafts or links. */
final class SpaceNoteData {
    static final int ROWS=24,CHARS=4096;
    private static final String PUBLIC_NOTE="n.kind=1 AND n.protected_note=0"
        +" AND NOT EXISTS (SELECT 1 FROM note_pin p WHERE p.note=n.id)";
    private static final String PHOTO="(lower(a.mime) IN ('image/jpeg','image/png') AND a.size>8 AND a.size<="+SpaceNotePhoto.MAX_BYTES+")";
    private static final String VOICE="(lower(a.mime)='audio/wav'"
        +" AND EXISTS (SELECT 1 FROM recorded_voice v WHERE v.attachment=a.id)"
        +" AND a.size>44 AND a.size<="+SpaceNotePhoto.MAX_VOICE+" AND (a.size % 2)=0)";
    private static boolean voiceProvenanceAvailable(SQLiteDatabase db){
        // A v3 database not yet opened by a writable Store contains no eligible recordings.
        // Leave it unchanged and still serve ordinary text and photos.
        try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='recorded_voice'",null)){
            return c.moveToFirst();
        }
    }
    private static String media(boolean voice){
        return "("+PHOTO+(voice?" OR "+VOICE:"")+") AND length(a.id)=32 AND a.id NOT GLOB '*[^0-9a-f]*'";
    }
    private static String visible(boolean photos,boolean voice){
        return PUBLIC_NOTE+" AND (length(trim(n.title))>0 OR length(trim(n.body))>0"
            +(photos?" OR EXISTS (SELECT 1 FROM attachments a WHERE a.note=n.id AND "+media(voice)+")":"")+")";
    }
    static byte[] page(Context app,long note,long cursor,long revision)throws IOException{
        return page(app,note,cursor,revision,false);
    }
    static byte[] page(Context app,long note,long cursor,long revision,boolean photos)throws IOException{
        return page(app,note,cursor,revision,photos,false);
    }
    static byte[] page(Context app,long note,long cursor,long revision,boolean photos,boolean voice)throws IOException{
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
            voice=voice&&voiceProvenanceAvailable(db);
            if(note==0){
                String sql="SELECT n.id,n.changed,substr(CASE WHEN length(trim(n.title))>0 THEN n.title ELSE n.body END,1,128)"
                    +" FROM notes n WHERE "+visible(photos,voice)+(cursor==0?"":" AND n.id<?")+" ORDER BY n.id DESC LIMIT "+(ROWS+1);
                try(Cursor c=db.rawQuery(sql,cursor==0?null:new String[]{Long.toString(cursor)})){
                    int count=Math.min(ROWS,c.getCount());out.writeByte(count);out.writeBoolean(c.getCount()>count);
                    for(int i=0;i<count&&c.moveToNext();i++){
                        long id=c.getLong(0),rev=c.getLong(1);out.writeLong(id);out.writeLong(rev);out.writeUTF(c.getString(2));
                        if(photos){
                            java.util.List<SpaceNotePhoto.Ref> refs=photos(db,id,rev,voice);
                            out.writeByte(refs.size());for(SpaceNotePhoto.Ref ref:refs)ref.write(out);
                        }
                    }
                }
            }else{
                String sql="SELECT n.changed,substr(n.title,1,256),substr(n.body,?,?) FROM notes n WHERE n.id=? AND "+visible(photos,voice);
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
    private static java.util.List<SpaceNotePhoto.Ref> photos(SQLiteDatabase db,long note,long revision,boolean voice)throws IOException{
        String sql="SELECT a.id,lower(a.mime),a.size FROM attachments a JOIN notes n ON n.id=a.note"
            +" WHERE n.id=? AND n.changed=? AND "+PUBLIC_NOTE+" AND "+media(voice)
            +" ORDER BY a.rowid LIMIT "+SpaceNotePhoto.LIMIT;
        java.util.List<SpaceNotePhoto.Ref> refs=new java.util.ArrayList<>();
        try(Cursor c=db.rawQuery(sql,new String[]{Long.toString(note),Long.toString(revision)})){
            while(c.moveToNext()){
                String mime=c.getString(1);
                refs.add(new SpaceNotePhoto.Ref(c.getString(0),"audio/wav".equals(mime)?SpaceNotePhoto.VOICE:
                    "image/jpeg".equals(mime)?SpaceNotePhoto.JPEG:SpaceNotePhoto.PNG,c.getInt(2)));
            }
        }
        return refs;
    }
    static byte[] photo(Context app,long note,long revision,String id,int start)throws IOException{
        return photo(app,note,revision,id,start,false);
    }
    static byte[] photo(Context app,long note,long revision,String id,int start,boolean voice)throws IOException{
        if(note<=0||revision<0||id==null||!id.matches("[a-f0-9]{32}")||start<0
                ||start>=SpaceNotePhoto.MAX_VOICE||start%SpaceNotePhoto.CHUNK!=0)throw new IOException();
        File dbFile=app.getDatabasePath("notes.db");
        if(!dbFile.isFile())throw new IOException();
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(),null,
                SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS)){
            voice=voice&&voiceProvenanceAvailable(db);
            java.util.List<SpaceNotePhoto.Ref> allowed=photos(db,note,revision,voice);
            SpaceNotePhoto.Ref ref=null;
            for(SpaceNotePhoto.Ref item:allowed)if(item.id.equals(id)){ref=item;break;}
            if(ref==null||start>=ref.length)throw new IOException();
            // The UUID is a DB-owned opaque identifier, never a request-supplied path.
            File dir=new File(app.getFilesDir().getCanonicalFile(),"attachments"),path=new File(dir,ref.id);
            if(!dir.getAbsoluteFile().equals(dir.getCanonicalFile())
                    ||!path.getAbsoluteFile().equals(path.getCanonicalFile())||!path.isFile())throw new IOException();
            byte[] part=new byte[Math.min(SpaceNotePhoto.CHUNK,ref.length-start)];
            try(RandomAccessFile file=new RandomAccessFile(path,"r")){
                if(file.length()!=ref.length)throw new IOException();
                byte[] header=new byte[ref.voice()?44:8];file.readFully(header);
                if(!SpaceNotePhoto.matches(ref.type,header,ref.length))throw new IOException();
                file.seek(start);file.readFully(part);
            }
            // Attachment removal and note protection do not bump the note's text revision.
            if(!photos(db,note,revision,voice).contains(ref))throw new IOException();
            return part;
        }
    }
    private SpaceNoteData(){}
}
