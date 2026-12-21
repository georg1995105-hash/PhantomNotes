package pro.veor.notes;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import javax.crypto.*;
import javax.crypto.spec.*;
import java.security.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Version 1 offline archive. No pairing state, note PINs or application secrets are serialized. */
final class PortableBackup {
    static final AtomicBoolean BUSY=new AtomicBoolean();
    private static final byte[] MAGIC="PNBACK01".getBytes(StandardCharsets.US_ASCII);
    private static final int HEADER=8+16+12;
    static final int LIMIT=(int)Math.min(64L<<20,Runtime.getRuntime().maxMemory()/12);
    private static final int MAX_ROWS=100000;
    private static final String VISIBLE="n.protected_note=0 AND NOT EXISTS(SELECT 1 FROM note_pin p WHERE p.note=n.id)";
    static final class Result {int added,skipped,excluded;}
    static class Limit extends IOException {private static final long serialVersionUID=1;}
    private static void require(boolean ok)throws IOException{if(!ok)throw new IOException("invalid archive");}
    private static void identityTable(SQLiteDatabase db){db.execSQL("CREATE TABLE IF NOT EXISTS notes_backup_identity(note INTEGER PRIMARY KEY REFERENCES notes(id) ON DELETE CASCADE, uuid TEXT NOT NULL UNIQUE)");db.execSQL("CREATE TABLE IF NOT EXISTS notes_backup_seen(uuid TEXT NOT NULL, rev TEXT NOT NULL, note INTEGER NOT NULL REFERENCES notes(id) ON DELETE CASCADE, PRIMARY KEY(uuid,rev))");}
    private static String hex(byte[] hash){char[] out=new char[hash.length*2];String digits="0123456789abcdef";for(int i=0;i<hash.length;i++){out[2*i]=digits.charAt((hash[i]&255)>>>4);out[2*i+1]=digits.charAt(hash[i]&15);}return new String(out);}
    private static void seen(SQLiteDatabase db,String uuid,String rev,long id){db.execSQL("INSERT OR IGNORE INTO notes_backup_seen(uuid,rev,note) VALUES(?,?,?)",new Object[]{uuid,rev,id});}
    private static String uuid(){return UUID.randomUUID().toString();}
    private static String identity(SQLiteDatabase db,long id){
        try(Cursor c=db.rawQuery("SELECT uuid FROM notes_backup_identity WHERE note=?",new String[]{Long.toString(id)})){if(c.moveToFirst())return c.getString(0);}
        String u=uuid();db.execSQL("INSERT INTO notes_backup_identity(note,uuid) VALUES(?,?)",new Object[]{id,u});return u;
    }
    private static Cipher cipher(int mode,char[] password,byte[] header)throws GeneralSecurityException{
        PBEKeySpec spec=new PBEKeySpec(password,Arrays.copyOfRange(header,8,24),600000,256);
        byte[] key=null;
        try{
            key=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,header,24,12));c.updateAAD(header);return c;
        }finally{spec.clearPassword();if(key!=null)Arrays.fill(key,(byte)0);}
    }
    private static void str(DataOutputStream out,String s)throws IOException{byte[] b=s.getBytes(StandardCharsets.UTF_8);try{if(b.length>LIMIT)throw new Limit();out.writeInt(b.length);out.write(b);}finally{Arrays.fill(b,(byte)0);}}
    private static String str(DataInputStream in,int max)throws IOException{int len=in.readInt();require(len>=0&&len<=max&&len<=in.available());byte[] b=new byte[len];in.readFully(b);try{return new String(b,StandardCharsets.UTF_8);}finally{Arrays.fill(b,(byte)0);}}
    private static final class Bounded extends FilterOutputStream{
        int left=LIMIT-HEADER-16;Bounded(OutputStream out){super(out);}
        public void write(int v)throws IOException{if(left<1)throw new Limit();left--;out.write(v);}
        public void write(byte[] b,int off,int len)throws IOException{if(len>left)throw new Limit();left-=len;out.write(b,off,len);}
    }
    private static void transfer(InputStream in,OutputStream out,long size,byte[] buf)throws IOException{
        while(size>0){int k=in.read(buf,0,(int)Math.min(buf.length,size));if(k<=0)throw new EOFException();if(out!=null)out.write(buf,0,k);size-=k;}
    }
    static Result write(Store store,char[] password,OutputStream dest)throws Exception{
        byte[] header=new byte[HEADER],buf=new byte[32768];new SecureRandom().nextBytes(header);System.arraycopy(MAGIC,0,header,0,8);
        Cipher enc=cipher(Cipher.ENCRYPT_MODE,password,header);dest.write(header);Result r=new Result();
        SQLiteDatabase db=store.getWritableDatabase();db.beginTransaction();
        MessageDigest digest=MessageDigest.getInstance("SHA-256");try(DataOutputStream o=new DataOutputStream(new DigestOutputStream(new Bounded(new CipherOutputStream(dest,enc)),digest))){
            identityTable(db);
            try(Cursor c=db.rawQuery("SELECT count(*) FROM notes n WHERE NOT ("+VISIBLE+")",null)){c.moveToFirst();r.excluded=c.getInt(0);}
            try(Cursor c=db.rawQuery("SELECT n.id,n.kind,n.title,n.body,n.changed,n.pinned,n.mono_ranges,v.text,v.caret,EXISTS(SELECT 1 FROM note_local_state l WHERE l.note=n.id AND l.hidden=1) FROM notes n LEFT JOIN voice_draft v ON v.note=n.id WHERE "+VISIBLE+" ORDER BY n.id",null)){
                int rows=c.getCount();require(rows<=MAX_ROWS);o.writeInt(rows);
                while(c.moveToNext()){
                    digest.reset();long id=c.getLong(0);String key=identity(db,id);str(o,key);o.writeInt(c.getInt(1));o.writeBoolean(c.getInt(9)!=0);str(o,c.getString(2));str(o,c.getString(3));o.writeLong(c.getLong(4));o.writeBoolean(c.getInt(5)!=0);str(o,c.getString(6));o.writeBoolean(!c.isNull(7));if(!c.isNull(7)){str(o,c.getString(7));o.writeInt(c.getInt(8));}
                    List<Store.Attachment> files=store.files(id);require(files.size()<=MAX_ROWS);o.writeInt(files.size());
                    for(Store.Attachment a:files){
                        str(o,a.name);str(o,a.mime);File f=store.file(a.id);require(f.isFile()&&a.size==f.length());if(a.size>LIMIT)throw new Limit();
                        o.writeLong(a.size);try(InputStream src=new FileInputStream(f)){transfer(src,o,a.size,buf);require(src.read()==-1);}
                    }seen(db,key,hex(digest.digest()),id);r.added++;
                }
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();Arrays.fill(buf,(byte)0);}
        return r;
    }
    static byte[] decrypt(InputStream src,char[] password)throws Exception{
        DataInputStream d=new DataInputStream(src);byte[] header=new byte[HEADER];d.readFully(header);require(Arrays.equals(MAGIC,Arrays.copyOf(header,8)));
        Cipher c=cipher(Cipher.DECRYPT_MODE,password,header);ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] buf=new byte[32768];
        for(int n;(n=d.read(buf))!=-1;){if(n==0||bytes.size()+n>LIMIT-HEADER)throw new Limit();bytes.write(buf,0,n);}return c.doFinal(bytes.toByteArray());
    }
    static Result restore(Store store,char[] password,InputStream input)throws Exception{
        byte[] content=decrypt(input,password);List<File> created=new ArrayList<>();boolean committed=false;try{
            Map<String,String> revisions=new HashMap<>();parse(content,null,null,null,revisions);
            SQLiteDatabase db=store.getWritableDatabase();db.beginTransaction();Result result;
            try{identityTable(db);result=parse(content,store,db,created,revisions);db.setTransactionSuccessful();}finally{db.endTransaction();}
            committed=true;return result;
        }finally{if(!committed)for(File f:created)f.delete();Arrays.fill(content,(byte)0);}
    }
    private static Result parse(byte[] plain,Store store,SQLiteDatabase db,List<File> created,Map<String,String> revisions)throws Exception{
        Result r=new Result();DataInputStream in=new DataInputStream(new ByteArrayInputStream(plain));HashSet<UUID> seen=new HashSet<>();byte[] buf=new byte[32768];
        try{
            int rows=in.readInt();require(rows>=0&&rows<=MAX_ROWS);
            for(int i=0;i<rows;i++){
                int start=plain.length-in.available();String key=str(in,36);UUID u=UUID.fromString(key);require(key.equals(u.toString())&&seen.add(u));
                int kind=in.readInt();require(kind==0||kind==1);boolean hidden=in.readBoolean();String title=str(in,LIMIT),body=str(in,LIMIT);long changed=in.readLong();boolean pinned=in.readBoolean();String mono=str(in,LIMIT);
                String draft=null;int caret=0;if(in.readBoolean()){draft=str(in,LIMIT);caret=in.readInt();}
                int files=in.readInt();require(files>=0&&files<=MAX_ROWS);long local=-1;
                if(db!=null){
                    boolean exists;try(Cursor c=db.rawQuery("SELECT 1 FROM notes_backup_seen WHERE uuid=? AND rev=?",new String[]{key,revisions.get(key)})){exists=c.moveToFirst();}
                    if(exists)r.skipped++;else{
                        ContentValues v=new ContentValues();v.put("kind",kind);v.put("title",title);v.put("body",body);v.put("changed",changed);v.put("pinned",pinned?1:0);v.put("mono_ranges",mono);
                        String localKey=key;
                        try(Cursor c=db.rawQuery("SELECT 1 FROM notes_backup_identity WHERE uuid=?",new String[]{key})){if(c.moveToFirst())localKey=uuid();}
                        local=db.insertOrThrow("notes",null,v);db.execSQL("INSERT INTO notes_backup_identity(note,uuid) VALUES(?,?)",new Object[]{local,localKey});seen(db,key,revisions.get(key),local);Store.isolate(db,local);if(hidden)db.execSQL("UPDATE note_local_state SET hidden=1 WHERE note=?",new Object[]{local});
                        if(draft!=null)db.execSQL("INSERT INTO voice_draft(note,text,caret) VALUES(?,?,?)",new Object[]{local,draft,caret});r.added++;
                    }
                }
                for(int j=0;j<files;j++){
                    String name=str(in,4096),mime=str(in,4096);long size=in.readLong();require(size>=0&&size<=in.available());
                    if(local<0){transfer(in,null,size,buf);continue;}
                    String id=uuid().replace("-","");File file=store.file(id);require(file.createNewFile());created.add(file);
                    try(FileOutputStream dst=new FileOutputStream(file)){transfer(in,dst,size,buf);dst.getFD().sync();}
                    db.execSQL("INSERT INTO attachments(id,note,name,mime,size) VALUES(?,?,?,?,?)",new Object[]{id,local,name,mime,size});
                }
                if(db==null){MessageDigest md=MessageDigest.getInstance("SHA-256");md.update(plain,start,plain.length-in.available()-start);revisions.put(key,hex(md.digest()));}
            }require(in.read()==-1);return r;
        }finally{Arrays.fill(buf,(byte)0);}
    }
}
