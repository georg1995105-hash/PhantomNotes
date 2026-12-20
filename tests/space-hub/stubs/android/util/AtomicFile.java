package android.util;
import java.io.*;
public class AtomicFile {
 public static volatile File interruptBeforeWrite;
 public static volatile boolean interruptedWrite;
 private final File path;
 public AtomicFile(File path){this.path=path;}
 public File getBaseFile(){return path;}
 public FileInputStream openRead()throws IOException{return new FileInputStream(path);}
 public FileOutputStream startWrite()throws IOException{
  if(path.equals(interruptBeforeWrite)){
   interruptBeforeWrite=null;interruptedWrite=true;
   // This synthetic stop must not execute ordinary IOException recovery in the receiver.
   throw new AssertionError("Synthetic process termination before first replacement byte");
  }
  return new FileOutputStream(path);
 }
 public void finishWrite(FileOutputStream s)throws IOException{s.close();}
 public void failWrite(FileOutputStream s){try{s.close();}catch(IOException ignored){}}
 public void delete(){path.delete();}
}
