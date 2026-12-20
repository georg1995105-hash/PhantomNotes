package pro.veor.notes;

import java.util.Arrays;
import java.util.Base64;

/** Small, locally generated libwebp pictures; no downloads or device data. */
public final class PairedWebpCheck {
    private static byte[] source(String data){return Base64.getDecoder().decode(data);}
    private static final byte[] LOSSY=source("UklGRjYAAABXRUJQVlA4ICoAAACwAQCdASoDAAIAAkA8JQBOgCHfwHkAAP74lAGkfcYK3mZ4sIL7JOVAAAA=");
    private static final byte[] LOSSLESS=source("UklGRiIAAABXRUJQVlA4TBUAAAAvA4AAEB8wjAM1yPdAiUNElDyi/wEA");
    private static final byte[] ALPHA_RAW=source("UklGRmIAAABXRUJQVlA4WAoAAAAQAAAABAAAAwAAQUxQSBUAAAAAERwnMj1IU15pdH+KlaCrtsHM1+IAVlA4ICYAAABwAQCdASoFAAQAAoBCJaACdAFAAAD+rhf1d+dv1PexSXS4tAAAAA==");
    private static final byte[] ALPHA_CODED=source("UklGRnAAAABXRUJQVlA4WAoAAAAQAAAAHwAAHwAAQUxQSBgAAAABH3APmYgIB2G20SQnOclDuG9E/wO0tt9WUDggMgAAANACAJ0BKiAAIAA+wVynTqelI6IoCADwGAllAAA9o6AA/qTX/rXzZ2/AfubwcheUAAAA");

    private static final byte[] ANIMATED=source("UklGRogAAABXRUJQVlA4WAoAAAASAAAAAgAAAgAAQU5JTQYAAAAAAAAAAABBTk1GKgAAAAAAAAAAAAIAAAIAAJYAAAJWUDhMEQAAAC8CgAAAB1CKKtSj/4GI6H8AAEFOTUYqAAAAAAAAAAAAAgAAAgAAlgAAAlZQOEwRAAAALwKAABAHUI9SFKV4gYjofwAA");

    private static void valid(byte[] b,int w,int h,boolean alpha){
        byte[] before=b.clone();
        PairedWebp.Size size=PairedWebp.inspect(b);
        if(size==null||size.width!=w||size.height!=h||size.alpha!=alpha||!Arrays.equals(before,b))throw new AssertionError("Wrong result");
    }
    private static void invalid(byte[] b){
        if(PairedWebp.matches(b))throw new AssertionError("Invalid subset container admitted");
    }
    private static void put32(byte[] b,int off,long v){for(int i=0;i<4;i++)b[off+i]=(byte)(v>>>(8*i));}
    private static byte[] change(byte[] b,int offset,int value){byte[] c=b.clone();c[offset]=(byte)value;return c;}
    private static byte[] chunk(String tag,byte[] content){
        byte[] b=new byte[8+content.length+(content.length&1)];
        for(int i=0;i<4;i++)b[i]=(byte)tag.charAt(i);
        put32(b,4,content.length);System.arraycopy(content,0,b,8,content.length);return b;
    }
    private static byte[] riff(byte[]...chunks){
        int n=12;for(byte[] chunk:chunks)n+=chunk.length;
        byte[] b=new byte[n];System.arraycopy(LOSSY,0,b,0,12);put32(b,4,n-8);
        int p=12;for(byte[] chunk:chunks){System.arraycopy(chunk,0,b,p,chunk.length);p+=chunk.length;}
        return b;
    }
    public static void main(String[] args){
        valid(LOSSY,3,2,false);valid(LOSSLESS,4,3,true);valid(ALPHA_RAW,5,4,true);valid(ALPHA_CODED,32,32,true);
        byte[] vp8=Arrays.copyOfRange(LOSSY,12,LOSSY.length),vp8l=Arrays.copyOfRange(LOSSLESS,12,LOSSLESS.length);
        byte[] vp8x=Arrays.copyOfRange(ALPHA_RAW,12,30),alph=Arrays.copyOfRange(ALPHA_RAW,30,60);
        byte[] opaque=chunk("VP8X",new byte[]{0,0,0,0,2,0,0,1,0,0});
        valid(riff(opaque,vp8),3,2,false);
        byte[] losslessHeader=chunk("VP8X",new byte[]{16,0,0,0,3,0,0,2,0,0});
        valid(riff(losslessHeader,vp8l),4,3,true);
        invalid(null);invalid(ANIMATED);invalid(new byte[PairedWebp.MAX_BYTES+1]);
        for(byte[] b:new byte[][]{LOSSY,LOSSLESS,ALPHA_RAW,ALPHA_CODED}){
            for(int n=0;n<b.length;n++)invalid(Arrays.copyOf(b,n));
            invalid(Arrays.copyOf(b,b.length+1));
        }
        byte[] falseRiff=LOSSY.clone();put32(falseRiff,4,0xffffffffL);invalid(falseRiff);
        byte[] falseChunk=LOSSY.clone();put32(falseChunk,16,0xffffffffL);invalid(falseChunk);
        invalid(change(LOSSLESS,LOSSLESS.length-1,1)); // RIFF odd-length padding.
        invalid(change(LOSSLESS,24,0xf0)); // Unknown VP8L bitstream version.
        invalid(change(LOSSY,20,1)); // Not a visible VP8 key frame.
        invalid(change(LOSSY,22,0xff)); // First partition beyond the containing chunk.
        invalid(change(ALPHA_RAW,20,0x12)); // Animation flag.
        invalid(change(ALPHA_RAW,20,0x14)); // Metadata flag.
        invalid(change(ALPHA_RAW,21,1)); // Reserved bits.
        invalid(change(ALPHA_RAW,24,5)); // Canvas/codec mismatch.
        invalid(change(ALPHA_RAW,38,2)); // Unknown ALPH compression.
        invalid(change(ALPHA_RAW,38,0x20)); // Unknown preprocessing.
        invalid(riff(vp8x,chunk("ALPH",new byte[20]),Arrays.copyOfRange(ALPHA_RAW,60,ALPHA_RAW.length)));
        invalid(riff(vp8x,vp8x,alph,vp8));invalid(riff(vp8x,alph,alph,vp8));
        invalid(riff(vp8,vp8));invalid(riff(vp8,vp8l));invalid(riff(vp8,opaque));
        invalid(riff(vp8x,vp8));invalid(riff(alph,vp8));invalid(riff(losslessHeader,alph,vp8l));
        invalid(riff(opaque,chunk("ANIM",new byte[6]),vp8));
        invalid(riff(opaque,chunk("ANMF",new byte[16]),vp8));
        invalid(riff(vp8,chunk("EXIF",new byte[2])));invalid(riff(opaque,chunk("zzzz",new byte[2]),vp8));
        byte[] tall=vp8.clone();tall[16]=0;tall[17]=32;tall[14]=0;tall[15]=32;
        invalid(riff(tall)); // Each 8192px side fits; the total pixel limit does not.
        System.out.println("PASS: real static WebP samples, bounded RIFF chunks and geometry, alpha and duplicate/type rejection");
    }
}
