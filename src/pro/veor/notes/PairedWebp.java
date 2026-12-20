package pro.veor.notes;

/**
 * Bounded, metadata-free subset of the static WebP RIFF container.
 * Checks framing and image geometry only; never decodes compressed pixels.
 * Format: https://developers.google.com/speed/webp/docs/riff_container
 */
final class PairedWebp {
    static final int MAX_BYTES=512*1024;
    private static final int MAX_SIDE=8192,MAX_PIXELS=24_000_000;
    private static final int CHUNK_START=12, EXTENDED_ALPHA=0x10;

    static final class Size {
        final int width,height;
        final boolean alpha;
        private Size(int width,int height,boolean alpha){this.width=width;this.height=height;this.alpha=alpha;}
    }

    static boolean matches(byte[] bytes){return inspect(bytes)!=null;}

    static Size inspect(byte[] bytes){
        if(bytes==null||bytes.length<26||bytes.length>MAX_BYTES
                ||!tag(bytes,0,"RIFF")||unsigned32(bytes,4)!=bytes.length-8L||!tag(bytes,8,"WEBP"))return null;
        Size canvas=null, image=null;
        boolean alphaChunk=false;
        for(int at=CHUNK_START;at<bytes.length;){
            if(image!=null||bytes.length-at<8)return null; // Image must be the final and only frame.
            long declared=unsigned32(bytes,at+4);
            int payload=at+8;
            if(declared>bytes.length-payload)return null;
            int n=(int)declared,end=payload+n;
            int pad=n&1;
            if(pad!=0&&(end==bytes.length||bytes[end]!=0))return null;
            if(tag(bytes,at,"VP8X")){
                if(at!=CHUNK_START||n!=10)return null;
                int flags=u8(bytes,payload);
                // No reserved flags, animation, color profiles or metadata channels in this subset.
                if((flags&~EXTENDED_ALPHA)!=0||little24(bytes,payload+1)!=0)return null;
                canvas=size(1+little24(bytes,payload+4),1+little24(bytes,payload+7),(flags&EXTENDED_ALPHA)!=0);
                if(canvas==null)return null;
            }else if(tag(bytes,at,"ALPH")){
                if(canvas==null||!canvas.alpha||alphaChunk||n<2)return null;
                int flags=u8(bytes,payload),compression=flags&3;
                if((flags&0xc0)!=0||(flags>>>4&3)>1||compression>1)return null;
                if(compression==0&&n-1L!=(long)canvas.width*canvas.height)return null;
                // Compressed alpha has implicit dimensions; its internal bitstream is for the platform decoder.
                alphaChunk=true;
            }else if(tag(bytes,at,"VP8 ")){
                if(canvas!=null&&canvas.alpha!=alphaChunk)return null;
                image=lossy(bytes,payload,n,alphaChunk);
                if(image==null)return null;
            }else if(tag(bytes,at,"VP8L")){
                if(alphaChunk)return null;
                image=lossless(bytes,payload,n);
                if(image==null)return null;
            }else return null; // Also ANIM/ANMF, ICCP, EXIF, XMP and unknown chunk types.
            at=end+pad;
        }
        if(image==null||canvas!=null&&(canvas.width!=image.width||canvas.height!=image.height))return null;
        // VP8L's alpha bit is informative; it doesn't control decoding.
        return canvas!=null&&canvas.alpha&&!image.alpha?new Size(image.width,image.height,true):image;
    }
    private static Size lossy(byte[] bytes,int start,int length,boolean alpha){
        if(length<=10)return null;
        int frame=little24(bytes,start),firstPartition=frame>>>5;
        if((frame&1)!=0||(frame>>>1&7)>3||(frame&0x10)==0||firstPartition==0||firstPartition>length-10
                ||little24(bytes,start+3)!=0x2a019d)return null;
        int width=little16(bytes,start+6),height=little16(bytes,start+8);
        // Use the ordinary unscaled image dimensions, not VP8 video scale hints.
        if(((width|height)&0xc000)!=0)return null;
        return size(width,height,alpha);
    }
    private static Size lossless(byte[] bytes,int start,int length){
        if(length<=5||u8(bytes,start)!=0x2f)return null;
        long bits=unsigned32(bytes,start+1);
        if((bits>>>29)!=0)return null;
        return size(1+(int)(bits&0x3fff),1+(int)(bits>>>14&0x3fff),(bits&(1L<<28))!=0);
    }
    private static Size size(int width,int height,boolean alpha){
        return width<1||height<1||width>MAX_SIDE||height>MAX_SIDE||(long)width*height>MAX_PIXELS
            ?null:new Size(width,height,alpha);
    }
    private static boolean tag(byte[] b,int at,String four){
        for(int i=0;i<4;i++)if(u8(b,at+i)!=four.charAt(i))return false;
        return true;
    }
    private static int u8(byte[] b,int at){return b[at]&255;}
    private static int little16(byte[] b,int at){return u8(b,at)|(u8(b,at+1)<<8);}
    private static int little24(byte[] b,int at){return little16(b,at)|(u8(b,at+2)<<16);}
    private static long unsigned32(byte[] b,int at){return little24(b,at)|((long)u8(b,at+3)<<24);}
    private PairedWebp(){}
}
