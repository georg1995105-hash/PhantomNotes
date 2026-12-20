package android.util;
import java.io.*;
public class AtomicFile {
 private final File path;
 public AtomicFile(File path){this.path=path;}
 public File getBaseFile(){return path;}
 public FileInputStream openRead()throws IOException{return new FileInputStream(path);}
 public FileOutputStream startWrite()throws IOException{return new FileOutputStream(path);}
 public void finishWrite(FileOutputStream s)throws IOException{s.close();}
 public void failWrite(FileOutputStream s){try{s.close();}catch(IOException ignored){}}
 public void delete(){path.delete();}
}
