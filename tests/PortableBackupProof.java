package pro.veor.notes;
import android.app.Instrumentation;
import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import android.os.Bundle;
import java.io.*;
import java.util.*;
public final class PortableBackupProof extends Instrumentation {
    Bundle args; public void onCreate(Bundle b){super.onCreate(b);args=b;start();}
    static void yes(boolean v){if(!v)throw new AssertionError();}
    int count(SQLiteDatabase db,String sql){try(Cursor c=db.rawQuery(sql,null)){yes(c.moveToFirst());return c.getInt(0);}}
    static boolean equals(File f,byte[] val)throws IOException{try(InputStream src=new FileInputStream(f)){for(byte b:val)if(src.read()!=(b&255))return false;return src.read()==-1;}}
    public void onStart(){
        String step=args.getString("step","");Bundle out=new Bundle();try{
            Context c=getTargetContext();yes(c.getPackageName().matches("pro\\.veor\\.notes\\.backupqa[ab]"));Store store=new Store(c);SQLiteDatabase db=store.getWritableDatabase();
            char[] pass="fixture-01234-AB".toCharArray();byte[] fixture={0,7,9,10,101,-1};
            File archive=new File(c.getFilesDir(),"fixture.pnbackup");
            if(step.equals("export")){
                yes(c.getPackageName().endsWith("a"));yes(count(db,"SELECT count(*) FROM notes")==0);
                db.execSQL("INSERT INTO notes(id,kind,title,body,changed,pinned,mono_ranges) VALUES(10,1,'qa-title','plain-qa',123456,1,'fixture-style'),(11,0,'','https://qa.invalid',35,0,''),(12,1,'protected-fixture','not-exported',56,0,''),(13,1,'hidden-fixture','not-exported',56,0,'')");
                db.execSQL("UPDATE notes SET protected_note=1 WHERE id=12");db.execSQL("INSERT INTO note_local_state(note,hidden) VALUES(13,1)");db.execSQL("INSERT INTO voice_draft(note,text,caret) VALUES(10,'fixture voice',4)");
                String id="0123456789abcdef0123456789abcdef";try(FileOutputStream dst=new FileOutputStream(store.file(id))){dst.write(fixture);}
                db.execSQL("INSERT INTO attachments(id,note,name,mime,size) VALUES(?,10,'fixture.bin','application/octet-stream',6)",new Object[]{id});
                try(FileOutputStream dst=new FileOutputStream(archive)){PortableBackup.Result r=PortableBackup.write(store,pass,dst);yes(r.added==3&&r.excluded==1);}
                yes(count(db,"SELECT count(*) FROM notes")==4);
                db.execSQL("UPDATE notes SET body='newer synthetic text',changed=123457 WHERE id=10");try(FileOutputStream dst=new FileOutputStream(new File(c.getFilesDir(),"second.pnbackup"))){PortableBackup.write(store,pass,dst);}
            }else if(step.equals("import")){
                yes(c.getPackageName().endsWith("b"));yes(count(db,"SELECT count(*) FROM notes")==0);
                db.execSQL("INSERT INTO notes(id,kind,title,body,changed) VALUES (10,1,'existing','keep',896)");
                byte[] blob=new byte[(int)archive.length()];try(DataInputStream d=new DataInputStream(new FileInputStream(archive))){d.readFully(blob);}
                yes(!new String(blob,"ISO-8859-1").contains("plain-qa"));
                for(int i=0;i<3;i++){byte[] changed=blob.clone();if(i==1)changed[changed.length-3]^=13;if(i==2)changed=Arrays.copyOf(changed,changed.length-9);
                    boolean rejected=false;try{PortableBackup.restore(store,i==0?"incorrect password".toCharArray():pass,new ByteArrayInputStream(changed));}catch(Exception good){rejected=true;}yes(rejected&&count(db,"SELECT count(*) FROM notes")==1);}
                for(int k=0;k<2;k++){PortableBackup.Result r=PortableBackup.restore(store,pass,new ByteArrayInputStream(blob));yes(r.added==(k==0?3:0)&&r.skipped==(k==0?0:3));}
                yes(count(db,"SELECT count(*) FROM notes")==4);yes(count(db,"SELECT count(*) FROM notes WHERE title='existing' AND body='keep'")==1);
                yes(count(db,"SELECT count(*) FROM notes WHERE title='qa-title' AND body='plain-qa' AND changed=123456 AND mono_ranges='fixture-style' AND pinned=1")==1);
                yes(count(db,"SELECT count(*) FROM note_local_state WHERE isolated=1")==3);yes(count(db,"SELECT count(*) FROM notes n JOIN note_local_state l ON l.note=n.id WHERE n.title='hidden-fixture' AND l.hidden=1")==1);yes(count(db,"SELECT count(*) FROM notes WHERE title='protected-fixture'")==0);yes(count(db,"SELECT count(*) FROM voice_draft WHERE text='fixture voice' AND caret=4")==1);
                try(Cursor q=db.rawQuery("SELECT id,name,size FROM attachments",null)){yes(q.moveToFirst()&&q.getString(1).equals("fixture.bin")&&q.getLong(2)==6&&equals(store.file(q.getString(0)),fixture)&&!q.moveToNext());}
                try(FileInputStream src=new FileInputStream(new File(c.getFilesDir(),"second.pnbackup"))){PortableBackup.Result changed=PortableBackup.restore(store,pass,src);yes(changed.added==1&&changed.skipped==2);}
                try(FileInputStream src=new FileInputStream(new File(c.getFilesDir(),"second.pnbackup"))){PortableBackup.Result again=PortableBackup.restore(store,pass,src);yes(again.added==0&&again.skipped==3);}
                yes(count(db,"SELECT count(*) FROM notes WHERE body IN ('plain-qa','newer synthetic text')")==2);
                ByteArrayOutputStream combined=new ByteArrayOutputStream();PortableBackup.write(store,pass,combined);PortableBackup.Result checked=PortableBackup.restore(store,pass,new ByteArrayInputStream(combined.toByteArray()));yes(checked.added==0&&checked.skipped==5);
            }else throw new AssertionError();
            store.close();out.putString("assertions","PASS "+step);finish(-1,out);
        }catch(Throwable e){out.putString("proof_failure",e.getClass().getName()+":"+e.getStackTrace()[0]);finish(0,out);}
    }
}