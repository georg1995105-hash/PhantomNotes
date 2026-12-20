package pro.veor.notes;

import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

final class PeerOriginalSaveTest {
    private static void must(boolean condition,String name){if(!condition)throw new AssertionError(name);}
    static final class Sink implements PeerOriginalSave.Output {
        final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        final AtomicBoolean active=new AtomicBoolean(true);
        boolean failFirst,denyAfterFirst,denyOnClose,failOpen,failClose;
        int opened,writes;
        public OutputStream open()throws IOException{
            opened++;if(failOpen)throw new IOException("provider refused");
            return new OutputStream(){
                public void write(int content){throw new AssertionError("bounded batched writes required");}
                public void write(byte[] source,int offset,int size)throws IOException{
                    must(size<=PeerOriginalSave.CHUNK,"write cap lost");
                    writes++;
                    if(failFirst){bytes.write(source,offset,8);throw new IOException("partial provider error");}
                    bytes.write(source,offset,size);
                    if(denyAfterFirst)active.set(false);
                }
                public void close()throws IOException{
                    if(denyOnClose)active.set(false);
                    if(failClose)throw new IOException("provider did not commit");
                }
            };
        }
        PeerOriginalSave.Result copy(byte[] source){return PeerOriginalSave.copy(source,active::get,this);}
    }
    public static void main(String[] args){
        must(!PeerOriginalSave.supportsExternalSave(28)&&!PeerOriginalSave.supportsExternalSave(29)
                &&PeerOriginalSave.supportsExternalSave(30)&&PeerOriginalSave.supportsExternalSave(36),
                "verify append flags only where Android exposes the public API");
        byte[] source=new byte[PeerOriginalSave.CHUNK+5];new Random(5).nextBytes(source);
        byte[] original=source.clone();
        Sink ok=new Sink();must(ok.copy(source)==PeerOriginalSave.Result.SAVED&&Arrays.equals(ok.bytes.toByteArray(),source)
                &&Arrays.equals(original,source)&&ok.writes==2,"successful exact writer");
        Sink cancelled=new Sink();cancelled.active.set(false);
        must(cancelled.copy(source)==PeerOriginalSave.Result.CANCELLED&&cancelled.opened==0&&cancelled.bytes.size()==0,
                "do not open before authorization");
        Sink denied=new Sink();denied.denyAfterFirst=true;
        must(denied.copy(source)==PeerOriginalSave.Result.PARTIAL&&denied.writes==1
                &&denied.bytes.size()==PeerOriginalSave.CHUNK,"revoke stops chunks but cannot erase output");
        Sink partial=new Sink();partial.failFirst=true;
        must(partial.copy(source)==PeerOriginalSave.Result.PARTIAL&&partial.bytes.size()==8,
                "visible incomplete error, including first partial write");
        Sink close=new Sink();close.denyOnClose=true;
        must(close.copy(source)==PeerOriginalSave.Result.PARTIAL&&close.bytes.size()==source.length,"revoke during completion");
        Sink failClose=new Sink();failClose.failClose=true;
        must(failClose.copy(source)==PeerOriginalSave.Result.PARTIAL&&failClose.bytes.size()==source.length,"provider close failure is not saved");
        Sink failOpen=new Sink();failOpen.failOpen=true;
        must(failOpen.copy(source)==PeerOriginalSave.Result.FAILED&&failOpen.writes==0,"open failure no partial bytes");
        Sink refusal=new Sink();
        must(refusal.copy(new byte[PeerOriginalSave.MAX_BYTES+1])==PeerOriginalSave.Result.REFUSED&&refusal.opened==0,"size gate");
        must(PeerOriginalSave.safeName("Документ.txt")&&!PeerOriginalSave.safeName("../route")
                &&!PeerOriginalSave.safeName("a\u202eb.txt"),"display-name restrictions");
        must(PeerOriginalSave.safeName(String.join("",Collections.nCopies(60,"\uD83C\uDF1F"))),
                "canonical supplementary name must not be constrained by UTF16 length");
        must(PeerOriginalSave.safeDescriptor(true,0,0,true,true)
                &&!PeerOriginalSave.safeDescriptor(true,3,0,true,true)
                &&!PeerOriginalSave.safeDescriptor(false,0,0,true,true)
                &&!PeerOriginalSave.safeDescriptor(true,0,0,false,true)
                &&!PeerOriginalSave.safeDescriptor(true,0,0,true,false)
                &&!PeerOriginalSave.safeDescriptor(true,10,8,true,true),"require regular, same size, writable append descriptor");
        System.out.println("PASS: SAF writer core, exact bytes, scope and size gates, bounded chunks, partial-provider receipt without deletion or truncation");
    }
}
