package pro.veor.notes;
import java.io.*;
final class VoiceWav {
 static long seconds(File f){try(RandomAccessFile in=new RandomAccessFile(f,"r")){if(in.length()<44)return 0;in.seek(24);long rate=little(in,4);in.seek(40);long count=little(in,4);return rate>0?Math.min(count,in.length()-44)/(rate*2):0;}catch(IOException|RuntimeException e){return 0;}}
 static long little(RandomAccessFile in,int n)throws IOException{long v=0;for(int j=0;j<n;j++)v|=(long)in.readUnsignedByte()<<(8*j);return v;}
}
