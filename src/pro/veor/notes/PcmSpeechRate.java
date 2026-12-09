package pro.veor.notes;
import java.util.Arrays;
/** Keep full-rate PCM in the WAV; convert a separate copy for the 16 kHz recognizer. */
final class PcmSpeechRate {
 private final int ratio;private int sum,count;
 PcmSpeechRate(int captureRate){if(captureRate!=16000&&captureRate!=48000)throw new IllegalArgumentException("capture rate");ratio=captureRate/16000;}
 void reset(){sum=0;count=0;}
 byte[] convert(byte[] in,int length){if(length<0||length>in.length||(length&1)!=0)throw new IllegalArgumentException("PCM length");if(ratio==1)return Arrays.copyOf(in,length);byte[] out=new byte[((length/2+count)/ratio)*2];int at=0;for(int j=0;j<length;j+=2){sum+=(short)((in[j]&255)|(in[j+1]<<8));if(++count==ratio){int v=sum/ratio;out[at++]=(byte)v;out[at++]=(byte)(v>>8);sum=0;count=0;}}return out;}
}
