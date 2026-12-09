package pro.veor.notes;
import java.io.*;
public class VoiceAudioTest {
 static byte[] samples(int... v){byte[] b=new byte[v.length*2];for(int j=0;j<v.length;j++){b[2*j]=(byte)v[j];b[2*j+1]=(byte)(v[j]>>8);}return b;}
 static int sample(byte[] b){return (short)((b[0]&255)|(b[1]<<8));}
 public static void main(String[] args)throws Exception{PcmSpeechRate d=new PcmSpeechRate(48000);assert d.convert(samples(100,200),4).length==0;assert sample(d.convert(samples(300,-200,-300,-400),8))==200;d.reset();assert sample(d.convert(samples(-100,-200,-300),6))==-200;assert new PcmSpeechRate(16000).convert(samples(789),2).length==2;byte[] silence=new byte[96000];assert new PcmSpeechRate(48000).convert(silence,silence.length).length==32000;File high=new File(args[0]);try(RandomAccessFile f=new RandomAccessFile(high,"rw")){VoiceCapture.writeHeader(f,96000,48000);f.write(silence);}assert VoiceWav.seconds(high)==1;File old=new File(args[1]);try(RandomAccessFile f=new RandomAccessFile(old,"rw")){VoiceCapture.writeHeader(f,32000);f.write(new byte[32000]);}assert VoiceWav.seconds(old)==1;System.out.println("48 kHz WAV, 16 kHz speech stream, old WAV duration and split chunks verified");}
}
