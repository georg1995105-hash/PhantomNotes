package pro.veor.notes;
import java.nio.file.*;
import java.util.*;

final class PairedMp3Test {
    private static void must(boolean condition,String name){
        if(!condition)throw new AssertionError(name);
    }
    private static void reject(byte[] bytes,String name){
        must(PairedMp3.durationSeconds(bytes)==-1,name);
    }
    public static void main(String[] args)throws Exception{
        must(args.length==3,"MPEG1 CBR, MPEG1 VBR, MPEG2 CBR fixtures needed");
        reject(null,"null");reject(new byte[4],"short input");reject(new byte[PairedMp3.MAX_BYTES+1],"byte cap");
        for(String file:args){
            byte[] generated=Files.readAllBytes(Paths.get(file));
            byte[] original=generated.clone();
            must(PairedMp3.durationSeconds(generated)==2,"2s generated audio: "+file);
            must(Arrays.equals(original,generated),"validator changed source");
            reject(Arrays.copyOf(generated,generated.length-1),"trailing truncated frame");
            reject(Arrays.copyOf(generated,4),"header alone");
            byte[] concat=new byte[12];
            for(int i=0;i<3;i++)System.arraycopy(original,0,concat,i*4,4);
            reject(concat,"header bytes with no frame bodies");
            byte[] bad=original.clone();bad[2]|=12;reject(bad,"reserved sample rate");
            bad=original.clone();bad[2]&=15;reject(bad,"unbounded free bitrate");
            bad=original.clone();bad[2]|=(byte)240;reject(bad,"invalid bitrate");
            bad=original.clone();bad[1]&=(byte)0xfd;reject(bad,"wrong MPEG layer");
            bad=original.clone();bad[3]=(byte)((bad[3]&252)|2);reject(bad,"reserved emphasis");
            bad=Arrays.copyOf(original,original.length+1);reject(bad,"unframed trailing byte");
            // Out-of-sequence reservoir reference on first frame.
            bad=original.clone();bad[(bad[1]&1)!=0?4:6]=(byte)255;reject(bad,"no preceding bit reservoir");
            bad=new byte[original.length+10];System.arraycopy(original,0,bad,10,original.length);
            bad[0]='I';bad[1]='D';bad[2]='3';bad[3]=2;reject(bad,"unsupported ID3 version");
        }
        System.out.println("PASS: generated tag-free MPEG1 CBR/VBR and MPEG2 CBR; valid duration, unchanged bytes; malformed, truncated and unsupported refused");
    }
}
