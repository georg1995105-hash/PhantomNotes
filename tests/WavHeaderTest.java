package pro.veor.notes;
import java.io.*;
public class WavHeaderTest {
 public static void main(String[] args)throws Exception {
  File f=new File(args[0]);try(RandomAccessFile out=new RandomAccessFile(f,"rw")){
   VoiceCapture.writeHeader(out,32000);
   out.write(new byte[32000]);
  }
 }
}
