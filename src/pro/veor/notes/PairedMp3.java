package pro.veor.notes;

/**
 * Bounded MPEG-1/2 Layer III framing check for paired audio.
 * ID3 payloads are never parsed and must not be handed to the native audio decoder.
 * This validates structural framing, not audio content.
 */
final class PairedMp3 {
    static final int MAX_BYTES=2*1024*1024, MAX_SECONDS=120, MAX_ID3V2_PAYLOAD=256*1024;
    private static final int ID3V1_BYTES=128, ID3V2_HEADER=10;
    private static final int MAX_FRAMES=12000, MIN_FRAMES=3;
    private static final int[] MPEG1_RATES={44100,48000,32000};
    private static final int[] MPEG1_BITRATES={0,32,40,48,56,64,80,96,112,128,160,192,224,256,320};
    private static final int[] MPEG2_BITRATES={0,8,16,24,32,40,48,56,64,80,96,112,128,144,160};

    static final class Window {
        final int offset,length,seconds;
        Window(int offset,int length,int seconds){this.offset=offset;this.length=length;this.seconds=seconds;}
    }

    /** The only region safe to delegate to the audio player, or null for unsupported input. */
    static Window inspect(byte[] original){
        if(original==null||original.length<12||original.length>MAX_BYTES)return null;
        int offset=0;
        if(tag(original,0,'I','D','3')){
            if(original.length<ID3V2_HEADER||(original[3]!=3&&original[3]!=4)||original[4]!=0||original[5]!=0)
                return null; // no unsynchronization, extended header, experimental flag or footer
            int payload=0;
            for(int i=6;i<ID3V2_HEADER;i++){
                int part=original[i]&255;
                if((part&128)!=0)return null;
                payload=(payload<<7)|part;
            }
            if(payload>MAX_ID3V2_PAYLOAD||payload>original.length-ID3V2_HEADER-12)return null;
            offset=ID3V2_HEADER+payload;
        }
        int end=original.length;
        int duration=audioDuration(original,offset,end);
        if(duration<0&&end-offset>=ID3V1_BYTES+12&&tag(original,end-ID3V1_BYTES,'T','A','G')){
            // Give complete MPEG frames precedence over an incidental TAG inside a valid last frame.
            end-=ID3V1_BYTES;
            duration=audioDuration(original,offset,end);
        }
        return duration<0?null:new Window(offset,end-offset,duration);
    }
    /** Duration rounded down, or -1 for any unsupported/malformed stream. */
    static int durationSeconds(byte[] original){
        Window window=inspect(original);
        return window==null?-1:window.seconds;
    }
    private static boolean tag(byte[] b,int at,int a,int c,int d){return b[at]==a&&b[at+1]==c&&b[at+2]==d;}
    private static int audioDuration(byte[] original,int start,int end){
        int offset=start,frames=0,version=-1,rate=0,channels=0,reservoir=0;
        long samples=0;
        while(offset<end){
            if(++frames>MAX_FRAMES||end-offset<4)return -1;
            int word=(original[offset]&255)<<24|(original[offset+1]&255)<<16|
                     (original[offset+2]&255)<<8|(original[offset+3]&255);
            int nextVersion=(word>>>19)&3,layer=(word>>>17)&3;
            int bitrate=(word>>>12)&15,index=(word>>>10)&3,nextChannels=((word>>>6)&3)==3?1:2;
            if((word&0xffe00000)!=0xffe00000||(nextVersion!=2&&nextVersion!=3)
                    ||layer!=1||bitrate==0||bitrate==15||index==3||(word&3)==2)return -1;
            boolean mpeg1=nextVersion==3;
            int nextRate=MPEG1_RATES[index]/(mpeg1?1:2);
            if(frames==1){version=nextVersion;rate=nextRate;channels=nextChannels;}
            else if(nextVersion!=version||nextRate!=rate||nextChannels!=channels)return -1;
            int header=((word>>>16)&1)==0?6:4, side=mpeg1?(channels==1?17:32):(channels==1?9:17);
            int frameSize=((mpeg1?144000:72000)*(mpeg1?MPEG1_BITRATES:MPEG2_BITRATES)[bitrate])/rate+((word>>>9)&1);
            if(frameSize<=header+side||frameSize>end-offset)return -1;
            int mainBytes=frameSize-header-side;
            Side parsed=sideInfo(original,offset+header,mpeg1,channels);
            if(parsed==null||parsed.back>reservoir||parsed.partBits>8*(parsed.back+mainBytes))return -1;
            reservoir=Math.min(mpeg1?511:255,reservoir+mainBytes);
            samples+=mpeg1?1152:576;
            if(samples>(long)rate*MAX_SECONDS)return -1;
            offset+=frameSize;
        }
        return frames>=MIN_FRAMES?(int)(samples/rate):-1;
    }

    private static final class Side {
        final int back,partBits;
        Side(int back,int partBits){this.back=back;this.partBits=partBits;}
    }
    private static Side sideInfo(byte[] bytes,int offset,boolean mpeg1,int channels){
        Bits bits=new Bits(bytes,offset);
        int back=bits.take(mpeg1?9:8), parts=0;
        bits.skip(mpeg1?(channels==1?5:3)+4*channels:channels==1?1:2);
        for(int gr=0;gr<(mpeg1?2:1);gr++)for(int ch=0;ch<channels;ch++){
            parts+=bits.take(12);
            if(bits.take(9)>288)return null;
            bits.skip(8+(mpeg1?4:9));
            if(bits.take(1)==1){
                int type=bits.take(2),mixed=bits.take(1);
                if(type==0||mixed!=0&&type!=2||!tables(bits,2))return null;
                bits.skip(9);
            }else{
                if(!tables(bits,3))return null;
                int first=bits.take(4),second=bits.take(3);
                if(first+second>20)return null;
            }
            bits.skip(mpeg1?3:2);
        }
        return new Side(back,parts);
    }
    private static boolean tables(Bits bits,int count){
        for(int n=0;n<count;n++){
            int table=bits.take(5);
            if(table==4||table==14)return false;
        }
        return true;
    }
    private static final class Bits {
        final byte[] bytes;
        int pos;
        Bits(byte[] bytes,int offset){this.bytes=bytes;pos=offset*8;}
        void skip(int n){pos+=n;}
        int take(int n){
            int result=0;
            while(n-->0){result=(result<<1)|((bytes[pos>>>3]>>>(7-(pos&7)))&1);pos++;}
            return result;
        }
    }
    private PairedMp3(){}
}
