package pro.veor.notes;

import java.io.*;
import java.util.*;

/** Ordinary paired media: image, PCM voice/WAV, MP3, PDF or static HTML/XHTML. The wire exposes no strings from the original filename. */
final class SpaceNotePhoto {
    static final int LIMIT=4, MAX_BYTES=512*1024, MAX_VOICE=2*1024*1024, MAX_WAV=MAX_VOICE, MAX_PDF=PdfReadLease.MAX_BYTES, MAX_HTML=512*1024, HTML_LIMIT=2, MAX_MP3=PairedMp3.MAX_BYTES, CHUNK=256*1024;
    static final byte JPEG=1, PNG=2, VOICE=3, PDF=4, WAV=5, HTML=6, XHTML=7, WEBP=8, MP3=9, COMMON_MEDIA=10, INERT=11;
    static final class Ref {
        final String id,name;
        final byte type;
        final int length;
        Ref(String id,byte type,int length)throws IOException{
            this(id,type,length,null);
        }
        Ref(String id,byte type,int length,String name)throws IOException{
            if(id==null||!id.matches("[a-f0-9]{32}")||(type==INERT?!PeerInertFile.canonicalName(name):name!=null)||
                    (type==VOICE||type==WAV?length<=44||length>MAX_VOICE||length%2!=0
                    :type==PDF?length<15||length>MAX_PDF
                    :type==HTML||type==XHTML?length<1||length>MAX_HTML
                    :type==MP3?length<1||length>MAX_MP3
                    :type==WEBP?length<20||length>MAX_BYTES
                    :type==INERT?length<1||length>PeerInertFile.MAX_BYTES
                    :type!=JPEG&&type!=PNG||length<=8||length>MAX_BYTES))
                throw new IOException("Invalid note photo metadata");
            this.id=id;this.type=type;this.length=length;this.name=name;
        }
        static Ref read(DataInputStream in)throws IOException{
            String id=in.readUTF();byte type=in.readByte();int length=in.readInt();
            return new Ref(id,type,length,type==INERT?in.readUTF():null);
        }
        void write(DataOutputStream out)throws IOException{out.writeUTF(id);out.writeByte(type);out.writeInt(length);if(inert())out.writeUTF(name);}
        String mime(){return inert()?"application/octet-stream":type==HTML?"text/html":type==XHTML?"application/xhtml+xml":type==PDF?"application/pdf":type==MP3?"audio/mpeg":type==WEBP?"image/webp":(type==VOICE||type==WAV)?"audio/wav":type==JPEG?"image/jpeg":"image/png";}
        boolean voice(){return type==VOICE;}
        boolean pdf(){return type==PDF;}
        boolean wav(){return type==WAV;}
        boolean html(){return type==HTML||type==XHTML;}
        boolean xhtml(){return type==XHTML;}
        boolean extra(){return type==WEBP||type==MP3;}
        boolean inert(){return type==INERT;}
        @Override public boolean equals(Object other){
            if(!(other instanceof Ref))return false;
            Ref r=(Ref)other;return id.equals(r.id)&&type==r.type&&length==r.length&&Objects.equals(name,r.name);
        }
        @Override public int hashCode(){return Objects.hash(id,type,length,name);}
    }
    final Ref ref;
    private final byte[] bytes;
    private final PairedMp3.Window mpeg;
    SpaceNotePhoto(Ref ref,byte[] bytes)throws IOException{
        if(bytes.length!=ref.length)throw new IOException("Invalid note attachment length");
        mpeg=ref.type==MP3?PairedMp3.inspect(bytes):null;
        if((ref.type==MP3?mpeg==null:!matches(ref.type,bytes,bytes.length))
                ||!ref.voice()&&!ref.wav()&&!ref.pdf()&&!ref.html()&&!ref.extra()&&!ref.inert()&&!safePictureDimensions(ref.type,bytes))
            throw new IOException("Invalid note attachment");
        this.ref=ref;this.bytes=bytes;
    }
    static List<Ref> readRefs(DataInputStream in)throws IOException{return readRefs(in,false);}
    static List<Ref> readRefs(DataInputStream in,boolean allowPdf)throws IOException{return readRefs(in,allowPdf,false);}
    static List<Ref> readRefs(DataInputStream in,boolean allowPdf,boolean allowWav)throws IOException{
        return readRefs(in,allowPdf,allowWav,false);
    }
    static List<Ref> readRefs(DataInputStream in,boolean allowPdf,boolean allowWav,boolean allowHtml)throws IOException{
        return readRefs(in,allowPdf,allowWav,allowHtml,false);
    }
    static List<Ref> readRefs(DataInputStream in,boolean allowPdf,boolean allowWav,boolean allowHtml,boolean allowExtras)throws IOException{
        return readRefs(in,allowPdf,allowWav,allowHtml,allowExtras,false);
    }
    static List<Ref> readRefs(DataInputStream in,boolean allowPdf,boolean allowWav,boolean allowHtml,boolean allowExtras,boolean allowInert)throws IOException{
        int size=in.readUnsignedByte();
        if(size>LIMIT+(allowPdf?1:0)+(allowWav?1:0)+(allowHtml?HTML_LIMIT:0)+(allowExtras?2:0)+(allowInert?PeerInertFile.LIMIT:0))throw new IOException("Too many note attachments");
        List<Ref> refs=new ArrayList<>(size);
        Set<String> ids=new HashSet<>();
        int ordinary=0,pdfs=0,wavs=0,htmls=0,webps=0,mp3s=0,inert=0;
        for(int i=0;i<size;i++){
            Ref ref=Ref.read(in);
            if(!ids.add(ref.id)|| (ref.pdf()?(!allowPdf||++pdfs>1):ref.wav()?(!allowWav||++wavs>1):ref.html()?(!allowHtml||++htmls>HTML_LIMIT)
                    :ref.type==WEBP?(!allowExtras||++webps>1):ref.type==MP3?(!allowExtras||++mp3s>1)
                    :ref.inert()?(!allowInert||++inert>PeerInertFile.LIMIT):++ordinary>LIMIT))
                throw new IOException("Invalid note attachment list");
            refs.add(ref);
        }
        return refs;
    }
    static SpaceNotePhoto read(DataInputStream in,Ref ref)throws IOException{
        byte[] bytes=new byte[ref.length];in.readFully(bytes);return new SpaceNotePhoto(ref,bytes);
    }
    void write(DataOutputStream out)throws IOException{out.write(bytes);}
    static boolean matches(byte type,byte[] bytes,int fullLength){
        if(type==VOICE||type==WAV)return validVoice(bytes,fullLength);
        if(type==PDF)return bytes.length==fullLength&&PdfReadLease.headerAndTrailer(bytes);
        if(type==HTML||type==XHTML)return bytes.length==fullLength&&validHtml(bytes);
        if(type==WEBP)return bytes.length==fullLength&&PairedWebp.matches(bytes);
        if(type==MP3)return bytes.length==fullLength&&PairedMp3.inspect(bytes)!=null;
        if(type==INERT)return bytes.length==fullLength&&fullLength>0&&fullLength<=PeerInertFile.MAX_BYTES;

        if(type==JPEG)return bytes.length>=3&&bytes[0]==(byte)0xff&&bytes[1]==(byte)0xd8&&bytes[2]==(byte)0xff;
        byte[] signature={(byte)0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a};
        if(type!=PNG||bytes.length<signature.length)return false;
        for(int i=0;i<signature.length;i++)if(bytes[i]!=signature[i])return false;
        return true;
    }
    /** Validate bytes as canonical UTF-8 only; this deliberately does not render or execute them. */
    private static boolean validHtml(byte[] bytes){
        if(bytes.length==0||bytes.length>MAX_HTML)return false;
        for(byte b:bytes)if(b==0)return false;
        java.nio.charset.CharsetDecoder decoder=java.nio.charset.StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
        java.nio.ByteBuffer input=java.nio.ByteBuffer.wrap(bytes);
        java.nio.CharBuffer scratch=java.nio.CharBuffer.allocate(1024);
        for(;;){
            java.nio.charset.CoderResult state=decoder.decode(input,scratch,true);
            if(state.isUnderflow())return !input.hasRemaining();
            if(!state.isOverflow())return false;
            scratch.clear();
        }
    }
    // Validate bounded geometry before persisting originals. Never decompress any image here.
    private static boolean safePictureDimensions(byte type,byte[] b){
        if(type==PNG){
            if(b.length<33||big32(b,8)!=13||!tag(b,12,"IHDR"))return false;
            int depth=b[24]&255,model=b[25]&255;
            boolean encoding=model==0&&(depth==1||depth==2||depth==4||depth==8||depth==16)
                ||model==3&&(depth==1||depth==2||depth==4||depth==8)
                ||(model==2||model==4||model==6)&&(depth==8||depth==16);
            return encoding&&b[26]==0&&b[27]==0&&(b[28]==0||b[28]==1)
                &&safeGeometry(big32(b,16),big32(b,20));
        }
        if(type!=JPEG)return false;
        int at=2;
        while(at<b.length){
            if((b[at++]&255)!=255)return false;
            while(at<b.length&&(b[at]&255)==255)at++;
            if(at==b.length)return false;
            int marker=b[at++]&255;
            if(marker==1)continue; // TEM has no segment body.
            if(marker==0||marker==0xd8||marker==0xd9||marker==0xda||(marker>=0xd0&&marker<=0xd7)
                    ||at>b.length-2)return false;
            int size=big16(b,at);
            if(size<2||size>b.length-at)return false;
            if(marker>=0xc0&&marker<=0xcf&&marker!=0xc4&&marker!=0xc8&&marker!=0xcc){
                if((marker!=0xc0&&marker!=0xc1&&marker!=0xc2)||size<11||(b[at+2]&255)!=8)return false;
                int components=b[at+7]&255;
                return (components==1||components==3||components==4)&&size==8+3*components
                    &&safeGeometry(big16(b,at+5),big16(b,at+3));
            }
            at+=size;
        }
        return false;
    }
    private static int big16(byte[] b,int at){return ((b[at]&255)<<8)|(b[at+1]&255);}
    private static int big32(byte[] b,int at){return big16(b,at)<<16|big16(b,at+2);}
    private static boolean safeGeometry(int w,int h){
        return w>0&&h>0&&w<=8192&&h<=8192&&(long)w*h<=24000000;
    }
    private static boolean validVoice(byte[] header,int length){
        if(header.length<44||length<=44||length>MAX_VOICE||length%2!=0)return false;
        int rate=little(header,24,4);
        return (rate==16000||rate==48000)&&tag(header,0,"RIFF")&&little(header,4,4)==length-8
            &&tag(header,8,"WAVE")&&tag(header,12,"fmt ")&&little(header,16,4)==16
            &&little(header,20,2)==1&&little(header,22,2)==1&&little(header,28,4)==rate*2
            &&little(header,32,2)==2&&little(header,34,2)==16
            &&tag(header,36,"data")&&little(header,40,4)==length-44;
    }
    private static boolean tag(byte[] b,int at,String value){
        for(int i=0;i<value.length();i++)if(b[at+i]!=(byte)value.charAt(i))return false;
        return true;
    }
    private static int little(byte[] b,int at,int count){
        int value=0;for(int i=0;i<count;i++)value|=(b[at+i]&255)<<(8*i);return value;
    }
    boolean voice(){return ref.voice()||ref.wav()||mp3();}
    boolean webp(){return ref.type==WEBP;}
    boolean mp3(){return ref.type==MP3;}
    boolean extra(){return ref.extra();}
    boolean inert(){return ref.inert();}
    byte[] inertOriginal(){
        if(!inert())throw new IllegalStateException("Not a saved original");
        return bytes.clone();
    }
    boolean wav(){return ref.wav();}
    boolean pdf(){return ref.pdf();}
    boolean html(){return ref.html();}
    boolean xhtml(){return ref.xhtml();}
    byte[] htmlBytes(){
        if(!html())throw new IllegalStateException("Not an HTML attachment");
        return bytes.clone();
    }
    /** Copies for exclusive ownership by the short-lived read lease. */
    byte[] pdfBytes(){
        if(!pdf())throw new IllegalStateException("Not a PDF attachment");
        return bytes.clone();
    }
    int durationSeconds(){return mpeg!=null?mpeg.seconds:voice()?(bytes.length-44)/(2*little(bytes,24,4)):0;}
    android.media.MediaDataSource audioSource(){
        if(!voice())throw new IllegalStateException("Not a voice attachment");
        // The encrypted snapshot preserves the original, but codec input excludes all
        // MP3 tags/cover art; the decoder can read only the validated MPEG frame window.
        final int from=mpeg==null?0:mpeg.offset,limit=mpeg==null?bytes.length:mpeg.length;
        return new android.media.MediaDataSource(){
            private volatile boolean closed;
            @Override public int readAt(long position,byte[] out,int offset,int size)throws IOException{
                if(closed||position<0||out==null||offset<0||size<0||size>out.length-offset)
                    throw new IOException("Voice attachment unavailable");
                if(size==0)return 0;
                if(position>=limit)return -1;
                int count=(int)Math.min(size,limit-position);
                System.arraycopy(bytes,from+(int)position,out,offset,count);
                if(closed){Arrays.fill(out,offset,offset+count,(byte)0);throw new IOException("Voice attachment unavailable");}
                return count;
            }
            @Override public long getSize()throws IOException{
                if(closed)throw new IOException("Voice attachment unavailable");
                return limit;
            }
            @Override public void close(){closed=true;}
        };
    }
    android.graphics.Bitmap thumbnail(){
        if(voice()||pdf()||html()||inert())return null;
        PairedWebp.Size web=webp()?PairedWebp.inspect(bytes):null;
        if(webp()&&web==null)return null;
        try{
            return android.graphics.ImageDecoder.decodeBitmap(
                android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)),(decoder,info,source)->{
                    int w=info.getSize().getWidth(),h=info.getSize().getHeight();
                    if(!safeGeometry(w,h)||!ref.mime().equals(info.getMimeType())||web!=null&&(w!=web.width||h!=web.height))
                        throw new IllegalArgumentException("Invalid note photo dimensions or type");
                    float scale=Math.min(1f,720f/Math.max(w,h));
                    decoder.setTargetSize(Math.max(1,Math.round(w*scale)),Math.max(1,Math.round(h*scale)));
                    decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                });
        }catch(IOException|RuntimeException|OutOfMemoryError unavailable){return null;}
    }
    @Override public boolean equals(Object other){
        if(!(other instanceof SpaceNotePhoto))return false;
        SpaceNotePhoto p=(SpaceNotePhoto)other;return ref.equals(p.ref)&&Arrays.equals(bytes,p.bytes);
    }
    @Override public int hashCode(){return 31*ref.hashCode()+Arrays.hashCode(bytes);}
}
