package pro.veor.notes;

import java.nio.file.*;
import java.util.*;

final class PairedMp3TagsTest {
    private static void must(boolean condition,String name){if(!condition)throw new AssertionError(name);}
    private static void refuse(byte[] value,String name){must(PairedMp3.inspect(value)==null,name);}
    private static byte[] prefix(byte[] body,int version,int flags,int payload){
        byte[] all=new byte[10+payload+body.length];
        all[0]='I';all[1]='D';all[2]='3';all[3]=(byte)version;all[5]=(byte)flags;
        all[6]=(byte)(payload>>>21&127);all[7]=(byte)(payload>>>14&127);
        all[8]=(byte)(payload>>>7&127);all[9]=(byte)(payload&127);
        System.arraycopy(body,0,all,10+payload,body.length);
        return all;
    }
    private static byte[] withV1(byte[] audio){
        byte[] all=Arrays.copyOf(audio,audio.length+128);
        int end=audio.length;all[end]='T';all[end+1]='A';all[end+2]='G';
        all[end+4]='Q';return all;
    }
    public static void main(String[] args)throws Exception{
        must(args.length==3,"tag-free audio, FFmpeg ID3v2.3 + ID3v1, FFmpeg ID3v2.4 fixtures required");
        byte[] plain=Files.readAllBytes(Paths.get(args[0]));
        for(int i=1;i<args.length;i++){
            byte[] generated=Files.readAllBytes(Paths.get(args[i]));
            byte[] original=generated.clone();
            PairedMp3.Window window=PairedMp3.inspect(generated);
            must(window!=null&&window.offset>10&&window.seconds==2,"FFmpeg tagged audio");
            must((generated[window.offset]&255)==255,"window begins at MPEG data");
            int tail=generated.length-window.offset-window.length;
            must(tail==(i==1?128:0),"window excludes trailing ID3v1 exactly");
            must(Arrays.equals(original,generated),"metadata or audio changed");
            must(PairedMp3.inspect(Arrays.copyOfRange(generated,window.offset,window.offset+window.length)).offset==0,
                "extracted decoder window needs neither leading nor trailing metadata");
            byte[] bad=generated.clone();bad[6]|=(byte)128;refuse(bad,"noncanonical synchsafe size");
            bad=generated.clone();bad[4]=1;refuse(bad,"unsupported ID3 revision");
            bad=generated.clone();bad[5]=0x10;refuse(bad,"footer");
            bad=generated.clone();bad[5]=0x20;refuse(bad,"experimental");
            bad=generated.clone();bad[5]=0x40;refuse(bad,"extended");
            bad=generated.clone();bad[5]=(byte)0x80;refuse(bad,"unsynchronized");
            refuse(Arrays.copyOf(generated,window.offset-1),"truncated leading tag");
            refuse(Arrays.copyOf(generated,generated.length-1),"truncated final frame or tag");
            bad=generated.clone();bad[6]=0x7f;refuse(bad,"declared metadata span outside source");
        }
        byte[] max=prefix(withV1(plain),4,0,PairedMp3.MAX_ID3V2_PAYLOAD);
        PairedMp3.Window exact=PairedMp3.inspect(max);
        must(exact!=null&&exact.offset==10+PairedMp3.MAX_ID3V2_PAYLOAD&&exact.length==plain.length,"bounded arbitrary payload ignored");
        max[exact.offset-1]=13;max[exact.offset+exact.length+127]=25;
        PairedMp3.Window same=PairedMp3.inspect(max);
        must(same!=null&&same.offset==exact.offset&&same.length==exact.length&&same.seconds==exact.seconds,
            "changed bytes outside audio window are not decoder data");
        refuse(prefix(plain,4,0,PairedMp3.MAX_ID3V2_PAYLOAD+1),"tag cap");
        refuse(prefix(plain,2,0,8),"ID3v2.2 unsupported");
        refuse(prefix(prefix(plain,4,0,12),3,0,9),"nested leading tags unsupported");
        byte[] audio=plain.clone();
        int at=audio.length-128;
        audio[at]='T';audio[at+1]='A';audio[at+2]='G';
        PairedMp3.Window probable=PairedMp3.inspect(audio);
        must(probable!=null&&probable.length==audio.length,"do not truncate incidental TAG in a valid MPEG frame");
        System.out.println("PASS: actual ID3v2.3/2.4 audio, valid ID3v1, strict caps and options, unchanged source, frame-only decode window");
    }
}
