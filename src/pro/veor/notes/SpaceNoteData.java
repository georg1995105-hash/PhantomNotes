package pro.veor.notes;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;

/** A scoped projection. Never read or transmit protected notes, PIN rows, drafts or links. */
final class SpaceNoteData {
    static final int ROWS=24,CHARS=4096;
    private static final int WAV_CANDIDATES=4,HTML_CANDIDATES=4,EXTRA_CANDIDATES_PER_TYPE=4,INERT_CANDIDATES=12;
    private static final String PUBLIC_NOTE="n.kind=1 AND n.protected_note=0"
        +" AND NOT EXISTS (SELECT 1 FROM note_pin p WHERE p.note=n.id)";
    private static final String PHOTO="(lower(a.mime) IN ('image/jpeg','image/png') AND a.size>8 AND a.size<="+SpaceNotePhoto.MAX_BYTES+")";
    private static final String VOICE="(lower(a.mime)='audio/wav'"
        +" AND EXISTS (SELECT 1 FROM recorded_voice v WHERE v.attachment=a.id)"
        +" AND a.size>44 AND a.size<="+SpaceNotePhoto.MAX_VOICE+" AND (a.size % 2)=0)";
    private static final String PDF="(lower(a.mime)='application/pdf' AND a.size>=15 AND a.size<="+SpaceNotePhoto.MAX_PDF+")";
    private static final String WAV="(lower(a.mime) IN ('audio/wav','audio/x-wav','audio/wave','audio/vnd.wave')"
        +" AND a.size>44 AND a.size<="+SpaceNotePhoto.MAX_WAV+" AND (a.size % 2)=0)";
    private static final String HTML="(lower(trim(substr(a.mime,1,instr(a.mime||';',';')-1)))"
        +" IN ('text/html','application/xhtml+xml') AND a.size>=1 AND a.size<="+SpaceNotePhoto.MAX_HTML+")";
    private static final String WEBP="(lower(a.mime)='image/webp' AND a.size>=20 AND a.size<="+SpaceNotePhoto.MAX_BYTES+")";
    private static final String MP3="(lower(a.mime) IN ('audio/mpeg','audio/mp3','audio/x-mp3')"
        +" AND a.size>0 AND a.size<="+SpaceNotePhoto.MAX_MP3+")";
    private static final String INERT="(typeof(a.size)='integer' AND a.size>=1 AND a.size<="+PeerInertFile.MAX_BYTES
        +" AND length(a.id)=32 AND a.id NOT GLOB '*[^0-9a-f]*' AND "+PeerInertFile.inertMimeSql()+")";
    private static final String NON_NATIVE=" AND NOT EXISTS (SELECT 1 FROM recorded_voice v WHERE v.attachment=a.id)";
    private static boolean voiceProvenanceAvailable(SQLiteDatabase db){
        // A v3 database not yet opened by a writable Store contains no eligible recordings.
        // Leave it unchanged and still serve ordinary text and photos.
        try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='recorded_voice'",null)){
            return c.moveToFirst();
        }
    }
    private static String media(boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean provenance){
        return media(photos,voice,pdf,wav,html,false,provenance);
    }
    private static String media(boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean provenance){
        return "("+ (photos?PHOTO:"0")+(voice?" OR "+VOICE:"")+(pdf?" OR "+PDF:"")
            +(wav?" OR ("+WAV+(provenance?NON_NATIVE:"")+")":"")+(html?" OR "+HTML:"")+(extras?" OR "+WEBP+" OR "+MP3:"")+")"
            +" AND length(a.id)=32 AND a.id NOT GLOB '*[^0-9a-f]*'";
    }
    private static String visible(boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert,boolean provenance){
        return PUBLIC_NOTE+" AND (length(trim(n.title))>0 OR length(trim(n.body))>0"
            +(photos||voice||pdf||wav||html||extras?" OR EXISTS (SELECT 1 FROM attachments a WHERE a.note=n.id AND "+media(photos,voice,pdf,wav,html,extras,provenance)+")":"")
            +(inert?" OR EXISTS (SELECT 1 FROM attachments a WHERE a.note=n.id AND "+INERT+(provenance?NON_NATIVE:"")+")":"")+")";
    }
    static byte[] page(Context app,long note,long cursor,long revision)throws IOException{
        return page(app,note,cursor,revision,false);
    }
    static byte[] page(Context app,long note,long cursor,long revision,boolean photos)throws IOException{
        return page(app,note,cursor,revision,photos,false);
    }
    static byte[] page(Context app,long note,long cursor,long revision,boolean photos,boolean voice)throws IOException{
        return page(app,note,cursor,revision,photos,voice,false);
    }
    static byte[] page(Context app,long note,long cursor,long revision,boolean photos,boolean voice,boolean pdf)throws IOException{
        return page(app,note,cursor,revision,photos,voice,pdf,false);
    }
    static byte[] page(Context app,long note,long cursor,long revision,boolean photos,boolean voice,boolean pdf,boolean wav)throws IOException{
        return page(app,note,cursor,revision,photos,voice,pdf,wav,false);
    }
    static byte[] page(Context app,long note,long cursor,long revision,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html)throws IOException{
        return page(app,note,cursor,revision,photos,voice,pdf,wav,html,false);
    }
    static byte[] page(Context app,long note,long cursor,long revision,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras)throws IOException{
        return page(app,note,cursor,revision,photos,voice,pdf,wav,html,extras,false);
    }
    static byte[] page(Context app,long note,long cursor,long revision,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert)throws IOException{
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
            boolean provenance=(voice||wav||inert)&&voiceProvenanceAvailable(db);
            voice=voice&&provenance;
            if(note==0){
                // Modified UTF can expand supplementary characters in attachment labels.
                int pageRows=inert?12:ROWS;
                String sql="SELECT n.id,n.changed,substr(CASE WHEN length(trim(n.title))>0 THEN n.title ELSE n.body END,1,128)"
                    +" FROM notes n WHERE "+visible(photos,voice,pdf,wav,html,extras,inert,provenance)+(cursor==0?"":" AND n.id<?")+" ORDER BY n.id DESC LIMIT "+(pageRows+1);
                try(Cursor c=db.rawQuery(sql,cursor==0?null:new String[]{Long.toString(cursor)})){
                    int count=Math.min(pageRows,c.getCount());out.writeByte(count);out.writeBoolean(c.getCount()>count);
                    for(int i=0;i<count&&c.moveToNext();i++){
                        long id=c.getLong(0),rev=c.getLong(1);out.writeLong(id);out.writeLong(rev);out.writeUTF(c.getString(2));
                        if(photos||pdf||wav||html||extras||inert){
                            java.util.List<SpaceNotePhoto.Ref> refs=attachments(db,id,rev,photos,voice,false,false,false,provenance);
                            // The PDF slot cannot displace existing photo/voice slots.
                            if(pdf)for(SpaceNotePhoto.Ref ref:attachments(db,id,rev,false,false,true,false,false,provenance)){
                                if(validPdf(app,ref))refs.add(ref);
                            }
                            if(wav)refs.addAll(legacyWav(db,app,id,rev,provenance));
                            if(html)refs.addAll(sharedHtml(db,app,id,rev));
                            if(extras){
                                extraCandidate(db,app,id,rev,SpaceNotePhoto.WEBP,refs);
                                extraCandidate(db,app,id,rev,SpaceNotePhoto.MP3,refs);
                            }
                            if(inert)refs.addAll(inertRefs(db,app,id,rev,provenance));
                            out.writeByte(refs.size());for(SpaceNotePhoto.Ref ref:refs)ref.write(out);
                        }
                    }
                }
            }else{
                String sql="SELECT n.changed,substr(n.title,1,256),substr(n.body,?,?) FROM notes n WHERE n.id=? AND "+visible(photos,voice,pdf,wav,html,extras,inert,provenance);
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
    private static java.util.List<SpaceNotePhoto.Ref> attachments(SQLiteDatabase db,long note,long revision,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean provenance)throws IOException{
        String sql="SELECT a.id,lower(a.mime),a.size FROM attachments a JOIN notes n ON n.id=a.note"
            +" WHERE n.id=? AND n.changed=? AND "+PUBLIC_NOTE+" AND "+media(photos,voice,pdf,wav,html,provenance)
            +" ORDER BY a.rowid LIMIT "+(html?HTML_CANDIDATES:wav?WAV_CANDIDATES:pdf?1:SpaceNotePhoto.LIMIT);
        java.util.List<SpaceNotePhoto.Ref> refs=new java.util.ArrayList<>();
        try(Cursor c=db.rawQuery(sql,new String[]{Long.toString(note),Long.toString(revision)})){
            while(c.moveToNext()){
                String mime=c.getString(1);
                byte type=html?htmlMime(mime):wav?SpaceNotePhoto.WAV:"audio/wav".equals(mime)?SpaceNotePhoto.VOICE:
                    "application/pdf".equals(mime)?SpaceNotePhoto.PDF:"image/jpeg".equals(mime)?SpaceNotePhoto.JPEG:SpaceNotePhoto.PNG;
                if(type!=0)refs.add(new SpaceNotePhoto.Ref(c.getString(0),type,c.getInt(2)));
            }
        }
        return refs;
    }
    static byte[] photo(Context app,long note,long revision,String id,int start)throws IOException{
        return photo(app,note,revision,id,start,false);
    }
    static byte[] photo(Context app,long note,long revision,String id,int start,boolean voice)throws IOException{
        return photo(app,note,revision,id,start,voice,false);
    }
    static byte[] photo(Context app,long note,long revision,String id,int start,boolean voice,boolean pdf)throws IOException{
        return photo(app,note,revision,id,start,voice,pdf,false);
    }
    static byte[] photo(Context app,long note,long revision,String id,int start,boolean voice,boolean pdf,boolean wav)throws IOException{
        return photo(app,note,revision,id,start,voice,pdf,wav,false);
    }
    static byte[] photo(Context app,long note,long revision,String id,int start,boolean voice,boolean pdf,boolean wav,boolean html)throws IOException{
        return photo(app,note,revision,id,start,voice,pdf,wav,html,false);
    }
    static byte[] photo(Context app,long note,long revision,String id,int start,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras)throws IOException{
        return photo(app,note,revision,id,start,voice,pdf,wav,html,extras,false);
    }
    static byte[] photo(Context app,long note,long revision,String id,int start,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert)throws IOException{
        if(inert&&(pdf||wav||html||extras)||pdf&&wav||html&&(pdf||wav)||extras&&(pdf||wav||html)||note<=0||revision<0||id==null||!id.matches("[a-f0-9]{32}")||start<0
                ||start>=(inert?PeerInertFile.MAX_BYTES:extras?SpaceNotePhoto.MAX_MP3:html?SpaceNotePhoto.MAX_HTML:pdf?SpaceNotePhoto.MAX_PDF:SpaceNotePhoto.MAX_VOICE)||start%SpaceNotePhoto.CHUNK!=0)throw new IOException();
        File dbFile=app.getDatabasePath("notes.db");
        if(!dbFile.isFile())throw new IOException();
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(),null,
                SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS)){
            boolean provenance=(voice||wav||inert)&&voiceProvenanceAvailable(db);
            voice=voice&&provenance;
            if(inert)return inertChunk(db,app,note,revision,id,start,provenance);
            if(extras)return extraChunk(db,app,note,revision,id,start);
            if(html)return htmlChunk(db,app,note,revision,id,start);
            java.util.List<SpaceNotePhoto.Ref> allowed=wav?legacyWav(db,app,note,revision,provenance)
                :attachments(db,note,revision,!pdf,!pdf&&voice,pdf,false,false,provenance);
            SpaceNotePhoto.Ref ref=null;
            for(SpaceNotePhoto.Ref item:allowed)if(item.id.equals(id)){ref=item;break;}
            if(ref==null||start>=ref.length)throw new IOException();
            File path=attachmentFile(app,ref);
            byte[] part=new byte[Math.min(SpaceNotePhoto.CHUNK,ref.length-start)];
            try(RandomAccessFile file=new RandomAccessFile(path,"r")){
                if(file.length()!=ref.length)throw new IOException();
                if(ref.pdf()){
                    if(!PdfReadLease.headerAndTrailer(file,ref.length))throw new IOException();
                }else{
                    byte[] header=new byte[ref.voice()||ref.wav()?44:8];file.readFully(header);
                    if(!SpaceNotePhoto.matches(ref.type,header,ref.length))throw new IOException();
                }
                file.seek(start);file.readFully(part);
            }
            // Attachment removal and note protection do not bump the note's text revision.
            if(!(wav?legacyWav(db,app,note,revision,provenance)
                :attachments(db,note,revision,!pdf,!pdf&&voice,pdf,false,false,provenance)).contains(ref))throw new IOException();
            return part;
        }
    }
    private static File attachmentFile(Context app,SpaceNotePhoto.Ref ref)throws IOException{
        // The UUID came from a validated metadata row, not a path supplied by a peer.
        File dir=new File(app.getFilesDir().getCanonicalFile(),"attachments"),path=new File(dir,ref.id);
        if(!dir.getAbsoluteFile().equals(dir.getCanonicalFile())
                ||!path.getAbsoluteFile().equals(path.getCanonicalFile())||!path.isFile())throw new IOException();
        return path;
    }
    private static boolean validPdf(Context app,SpaceNotePhoto.Ref ref){
        try(RandomAccessFile file=new RandomAccessFile(attachmentFile(app,ref),"r")){
            return PdfReadLease.headerAndTrailer(file,ref.length);
        }catch(IOException|RuntimeException unavailable){return false;}
    }
    private static java.util.List<SpaceNotePhoto.Ref> legacyWav(SQLiteDatabase db,Context app,long note,long revision,boolean provenance)throws IOException{
        for(SpaceNotePhoto.Ref ref:attachments(db,note,revision,false,false,false,true,false,provenance))
            if(validWav(app,ref))return java.util.Collections.singletonList(ref);
        return java.util.Collections.emptyList();
    }
    private static boolean validWav(Context app,SpaceNotePhoto.Ref ref){
        try(RandomAccessFile file=new RandomAccessFile(attachmentFile(app,ref),"r")){
            if(file.length()!=ref.length)return false;
            byte[] header=new byte[44];file.readFully(header);
            return SpaceNotePhoto.matches(ref.type,header,ref.length);
        }catch(IOException|RuntimeException unavailable){return false;}
    }
    /** An allowlisted MIME; no original filename, MIME parameter or external path is sent. */
    static byte htmlMime(String declared){
        if(declared==null||declared.length()>128)return 0;
        for(int i=0;i<declared.length();i++){
            char ch=declared.charAt(i);
            if(ch<32&&ch!='\t'||ch>126)return 0;
        }
        String[] parts=declared.toLowerCase(java.util.Locale.ROOT).split(";",-1);
        if(parts.length>2||parts.length==2&&!parts[1].trim().matches("charset[ \t]*=[ \t]*(utf-8|\"utf-8\")"))return 0;
        String mime=parts[0].trim();
        return "text/html".equals(mime)?SpaceNotePhoto.HTML:"application/xhtml+xml".equals(mime)?SpaceNotePhoto.XHTML:(byte)0;
    }
    private static java.util.List<SpaceNotePhoto.Ref> htmlCandidates(SQLiteDatabase db,long note,long revision)throws IOException{
        return attachments(db,note,revision,false,false,false,false,true,false);
    }
    private static java.util.List<SpaceNotePhoto.Ref> sharedHtml(SQLiteDatabase db,Context app,long note,long revision)throws IOException{
        java.util.List<SpaceNotePhoto.Ref> valid=new java.util.ArrayList<>();
        for(SpaceNotePhoto.Ref ref:htmlCandidates(db,note,revision)){
            byte[] data=checkedOriginal(app,ref);
            if(data==null)continue;
            java.util.Arrays.fill(data,(byte)0);
            valid.add(ref);
            if(valid.size()==SpaceNotePhoto.HTML_LIMIT)break;
        }
        return valid;
    }
    private static byte[] htmlChunk(SQLiteDatabase db,Context app,long note,long revision,String id,int start)throws IOException{
        java.util.List<SpaceNotePhoto.Ref> candidates=htmlCandidates(db,note,revision);
        int accepted=0;
        for(SpaceNotePhoto.Ref ref:candidates){
            byte[] data=checkedOriginal(app,ref);
            if(data==null)continue;
            try{
                if(ref.id.equals(id)){
                    if(start>=data.length||!candidates.equals(htmlCandidates(db,note,revision)))throw new IOException();
                    return java.util.Arrays.copyOfRange(data,start,Math.min(data.length,start+SpaceNotePhoto.CHUNK));
                }
                if(++accepted==SpaceNotePhoto.HTML_LIMIT)break;
            }finally{java.util.Arrays.fill(data,(byte)0);}
        }
        throw new IOException("HTML attachment unavailable");
    }
    private static byte[] checkedOriginal(Context app,SpaceNotePhoto.Ref ref){
        byte[] source=null;boolean valid=false;
        try(RandomAccessFile file=new RandomAccessFile(attachmentFile(app,ref),"r")){
            if(file.length()!=ref.length)return null;
            source=new byte[ref.length];file.readFully(source);
            valid=file.length()==ref.length&&SpaceNotePhoto.matches(ref.type,source,ref.length);
            return valid?source:null;
        }catch(IOException|RuntimeException unavailable){
            valid=false;return null;
        }finally{if(!valid&&source!=null)java.util.Arrays.fill(source,(byte)0);}
    }
    private static java.util.List<SpaceNotePhoto.Ref> extraCandidates(SQLiteDatabase db,long note,long revision,byte type)throws IOException{
        String sql="SELECT a.id,a.size FROM attachments a JOIN notes n ON n.id=a.note"
            +" WHERE n.id=? AND n.changed=? AND "+PUBLIC_NOTE+" AND "+(type==SpaceNotePhoto.WEBP?WEBP:MP3)
            +" AND length(a.id)=32 AND a.id NOT GLOB '*[^0-9a-f]*' ORDER BY a.rowid LIMIT "+EXTRA_CANDIDATES_PER_TYPE;
        java.util.List<SpaceNotePhoto.Ref> refs=new java.util.ArrayList<>();
        try(Cursor c=db.rawQuery(sql,new String[]{Long.toString(note),Long.toString(revision)})){
            while(c.moveToNext())refs.add(new SpaceNotePhoto.Ref(c.getString(0),type,c.getInt(1)));
        }
        return refs;
    }
    private static void extraCandidate(SQLiteDatabase db,Context app,long note,long revision,byte type,
            java.util.List<SpaceNotePhoto.Ref> accepted)throws IOException{
        for(SpaceNotePhoto.Ref ref:extraCandidates(db,note,revision,type)){
            byte[] data=checkedOriginal(app,ref);
            if(data==null)continue;
            java.util.Arrays.fill(data,(byte)0);
            accepted.add(ref);return;
        }
    }
    private static byte[] extraChunk(SQLiteDatabase db,Context app,long note,long revision,String id,int start)throws IOException{
        for(byte type:new byte[]{SpaceNotePhoto.WEBP,SpaceNotePhoto.MP3}){
            java.util.List<SpaceNotePhoto.Ref> candidates=extraCandidates(db,note,revision,type);
            if(candidates.stream().noneMatch(ref->ref.id.equals(id)))continue;
            for(SpaceNotePhoto.Ref ref:candidates){
                byte[] original=checkedOriginal(app,ref);
                if(original==null)continue;
                try{
                    // Match the exact single validated original per type listed in the catalogue.
                    if(!ref.id.equals(id))break;
                    if(start>=original.length||!candidates.equals(extraCandidates(db,note,revision,type)))throw new IOException();
                    return java.util.Arrays.copyOfRange(original,start,Math.min(original.length,start+SpaceNotePhoto.CHUNK));
                }finally{java.util.Arrays.fill(original,(byte)0);}
            }
        }
        throw new IOException("Additional note attachment unavailable");
    }
    private static java.util.List<SpaceNotePhoto.Ref> inertRefs(SQLiteDatabase db,Context app,long note,long revision,
            boolean provenance)throws IOException{
        String sql="SELECT a.id,a.size,substr(a.name,1,1024),a.mime FROM attachments a JOIN notes n ON n.id=a.note"
            +" WHERE n.id=? AND n.changed=? AND "+PUBLIC_NOTE+" AND "+INERT+(provenance?NON_NATIVE:"")
            +" ORDER BY a.rowid LIMIT "+INERT_CANDIDATES;
        java.util.List<SpaceNotePhoto.Ref> refs=new java.util.ArrayList<>();
        try(Cursor c=db.rawQuery(sql,new String[]{Long.toString(note),Long.toString(revision)})){
            while(refs.size()<PeerInertFile.LIMIT&&c.moveToNext()){
                if(!PeerInertFile.isInertMime(c.getString(3)))continue;
                SpaceNotePhoto.Ref ref=new SpaceNotePhoto.Ref(c.getString(0),SpaceNotePhoto.INERT,c.getInt(1),
                        PeerInertFile.displayName(c.getString(2)));
                try{
                    if(attachmentFile(app,ref).length()==ref.length)refs.add(ref);
                }catch(IOException unavailable){
                    // Local original disappeared or cannot be resolved to a private regular file.
                }
            }
        }
        return refs;
    }
    private static byte[] inertChunk(SQLiteDatabase db,Context app,long note,long revision,String id,int start,
            boolean provenance)throws IOException{
        for(SpaceNotePhoto.Ref ref:inertRefs(db,app,note,revision,provenance)){
            if(!ref.id.equals(id))continue;
            if(start>=ref.length)break;
            File path=attachmentFile(app,ref);
            long changed=path.lastModified();
            byte[] part=new byte[Math.min(SpaceNotePhoto.CHUNK,ref.length-start)];
            boolean returned=false;
            try(RandomAccessFile file=new RandomAccessFile(path,"r")){
                if(file.length()!=ref.length)throw new IOException();
                file.seek(start);file.readFully(part);
                if(file.length()!=ref.length)throw new IOException();
                for(SpaceNotePhoto.Ref current:inertRefs(db,app,note,revision,provenance)){
                    if(current.id.equals(ref.id)&&current.length==ref.length&&current.name.equals(ref.name)
                            &&attachmentFile(app,current).lastModified()==changed){
                        returned=true;
                        return part;
                    }
                }
                throw new IOException("Original attachment changed");
            }finally{if(!returned)java.util.Arrays.fill(part,(byte)0);}
        }
        throw new IOException("Original attachment unavailable");
    }
    private SpaceNoteData(){}
}
