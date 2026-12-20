package pro.veor.notes;
import android.content.Context;
import android.content.SharedPreferences;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
final class SpaceNoteData{static final int ROWS=24,CHARS=4096;}
final class SpaceHub{
  final Context app;SpaceHub(Context a){app=a;}
  final Map<String,String> labels=new ConcurrentHashMap<>();
  final Map<String,Boolean> live=new ConcurrentHashMap<>(),copies=new ConcurrentHashMap<>();
  final Map<String,String> body=new ConcurrentHashMap<>();
  final Map<String,Long> revisions=new ConcurrentHashMap<>();
  final Map<String,byte[]> photos=new ConcurrentHashMap<>();
  final Map<String,Boolean> photoGrant=new ConcurrentHashMap<>(),voiceGrant=new ConcurrentHashMap<>(),pdfGrant=new ConcurrentHashMap<>();
  final Map<String,byte[]> voices=new ConcurrentHashMap<>(),pdfs=new ConcurrentHashMap<>();
  static final String PHOTO_ID="123456789012345678901234567890ab", VOICE_ID="abcdefabcdefabcdefabcdefabcdefab", PDF_ID="00112233445566778899001122334455";
  volatile String fail="";
  public void signal(){}
  public String self(){return "r";}
  public String exchangeTicket(){return "active";}
  public boolean noteExchangeAllowed(){return true;}
  public Map<String,String> linkedDevices(){return new HashMap<>(labels);}
  public boolean peerNotes(String p){return live.getOrDefault(p,false);}
  public boolean peerAllowsNoteCopies(String p){return peerNotes(p)&&copies.getOrDefault(p,false);}
  public boolean peerAllowsNotePhotos(String p){return peerAllowsNoteCopies(p)&&photoGrant.getOrDefault(p,false);}
  public boolean peerAllowsNoteVoice(String p){return peerAllowsNotePhotos(p)&&voiceGrant.getOrDefault(p,false);}
  public boolean peerAllowsNotePdf(String p){return peerAllowsNoteVoice(p)&&pdfGrant.getOrDefault(p,false);}
  private byte[] read(String p,long id,long cursor,long rev,boolean withPhotos,boolean withVoice,boolean withPdf)throws IOException{
    ByteArrayOutputStream buf=new ByteArrayOutputStream();
    try(DataOutputStream out=new DataOutputStream(buf)){
      String value=body.get(p);long revision=revisions.getOrDefault(p,1L);
      if(id==0){
        out.writeByte(value==null?0:1);out.writeBoolean(false);
        if(value!=null){
          out.writeLong(1);out.writeLong(revision);out.writeUTF("Synthetic test");
          if(withPhotos){
            byte[] attachment=photos.get(p),recording=withVoice?voices.get(p):null;
            byte[] pdf=withPdf?pdfs.get(p):null;
            out.writeByte((attachment==null?0:1)+(recording==null?0:1)+(pdf==null?0:1));
            if(attachment!=null)new SpaceNotePhoto.Ref(PHOTO_ID,SpaceNotePhoto.PNG,attachment.length).write(out);
            if(recording!=null)new SpaceNotePhoto.Ref(VOICE_ID,SpaceNotePhoto.VOICE,recording.length).write(out);
            if(pdf!=null)new SpaceNotePhoto.Ref(PDF_ID,SpaceNotePhoto.PDF,pdf.length).write(out);
          }
        }
      } else {
        if(p.equals(fail)||value==null||rev!=revision)throw new IOException();
        int at=(int)cursor,to=Math.min(value.length(),at+4096);
        out.writeBoolean(to<value.length());out.writeUTF("Synthetic test");out.writeUTF(value.substring(at,to));
      }
    }
    return buf.toByteArray();
  }
  public byte[] readPeerNotes(String p,long id,long c,long rev)throws IOException{
    if(!peerNotes(p))throw new IOException();return read(p,id,c,rev,false,false,false);
  }
  public byte[] readPeerNoteCopies(String p,long id,long c,long rev)throws IOException{
    if(!peerAllowsNoteCopies(p))throw new IOException();return read(p,id,c,rev,false,false,false);
  }
  public byte[] readPeerNotePhotos(String p,long id,long c,long rev,String photo,boolean voice,boolean pdf)throws IOException{
    if(!peerAllowsNotePhotos(p)||voice&&!peerAllowsNoteVoice(p)||pdf&&!peerAllowsNotePdf(p))throw new IOException();
    if(photo.isEmpty())return read(p,id,c,rev,true,voice,pdf);
    byte[] data=pdf?(PDF_ID.equals(photo)?pdfs.get(p):null):PHOTO_ID.equals(photo)?photos.get(p):VOICE_ID.equals(photo)&&voice?voices.get(p):null;
    if(data==null||id!=1||rev!=revisions.getOrDefault(p,1L))throw new IOException();
    return Arrays.copyOfRange(data,(int)c,Math.min(data.length,(int)c+SpaceNotePhoto.CHUNK));
  }
}
/** Exercises the real receiver using a synthetic five-device catalog and in-process Android API stand-ins. */
public class ReceiverFixture {
  private static final class TestContext extends Context {
    final File root;
    final Map<String,SharedPreferences> namespaces=new ConcurrentHashMap<>();
    TestContext(File root){this.root=root;}
    @Override public File getNoBackupFilesDir(){return root;}
    @Override public SharedPreferences getSharedPreferences(String name,int flags){
      return namespaces.computeIfAbsent(name,x->new SharedPreferences());
    }
  }
  static void await(String name,java.util.function.BooleanSupplier check)throws Exception{
    long stop=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
    while(System.nanoTime()<stop){if(check.getAsBoolean())return;Thread.sleep(25);}
    throw new AssertionError(name);
  }
  static String id(int n){return String.format("%032x",n);}
  static byte[] png(int width,int height,int length){
    byte[] data=new byte[length];
    Arrays.fill(data,(byte)'S');
    java.nio.ByteBuffer header=java.nio.ByteBuffer.wrap(data);
    header.put(new byte[]{(byte)0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a});
    header.putInt(13).putInt(0x49484452).putInt(width).putInt(height);
    header.put((byte)8).put((byte)2).put((byte)0).put((byte)0).put((byte)0);
    return data;
  }
  static byte[] jpeg(int width,int height,int marker){
    return new byte[]{(byte)255,(byte)216,(byte)255,(byte)marker,0,11,8,(byte)(height>>8),(byte)height,
      (byte)(width>>8),(byte)width,1,1,0x11,0,(byte)255,(byte)217};
  }
  static void rejectedPhoto(byte[] data,byte type)throws Exception{
    try{new SpaceNotePhoto(new SpaceNotePhoto.Ref(SpaceHub.PHOTO_ID,type,data.length),data);
      throw new AssertionError("Invalid photo acceptance");}catch(IOException valid){}
  }
  static byte[] voice(int rate,int seconds){
    int payload=rate*2*seconds;
    java.nio.ByteBuffer wav=java.nio.ByteBuffer.allocate(44+payload).order(java.nio.ByteOrder.LITTLE_ENDIAN);
    wav.putInt(0x46464952).putInt(36+payload).putInt(0x45564157).putInt(0x20746d66);
    wav.putInt(16).putShort((short)1).putShort((short)1).putInt(rate).putInt(rate*2)
        .putShort((short)2).putShort((short)16).putInt(0x61746164).putInt(payload);
    return wav.array();
  }
  static SpaceNotePhoto pdf(SpacePeerNotes.Note n){
    if(n!=null)for(SpaceNotePhoto item:n.photos)if(item.pdf())return item;
    return null;
  }
  static byte[] pdfFixture(int length){
    byte[] bytes=new byte[length];Arrays.fill(bytes,(byte)'P');
    byte[] head="%PDF-1.6\nsynthetic peer PDF receipt\n".getBytes(StandardCharsets.US_ASCII),
        tail="\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
    System.arraycopy(head,0,bytes,0,head.length);
    System.arraycopy(tail,0,bytes,bytes.length-tail.length,tail.length);
    return bytes;
  }
  public static void main(String[] args)throws Exception{
    File root=new File(args[0]);
    SpaceHub hub=new SpaceHub(new TestContext(root));
    SharedPreferences quarantine=hub.app.getSharedPreferences("space-peer-note-quarantine",Context.MODE_PRIVATE);
    quarantine.edit().putString("unrelated-fixture-preference","preserve").commit();
    for(int i=1;i<=5;i++){
      hub.labels.put(id(i),"Fixture "+i);hub.live.put(id(i),true);hub.copies.put(id(i),i!=5);
      char[] text=new char[9000];Arrays.fill(text,'я');
      hub.body.put(id(i),"synthetic-content-"+i+" "+new String(text));hub.revisions.put(id(i),(long)i);
    }
    SpacePeerNotes receiver=new SpacePeerNotes(hub);
    receiver.changeGroup("synthetic group",id(31));
    for(int i=1;i<=5;i++)receiver.offered(id(i),true,i!=5);
    await("five peers, same local IDs remain separate",()->receiver.list().size()==5);
    byte[] syntheticPhoto=png(120,80,SpaceNotePhoto.CHUNK+67);
    rejectedPhoto(png(0,200,40),SpaceNotePhoto.PNG);
    rejectedPhoto(png(7000,4000,40),SpaceNotePhoto.PNG);
    rejectedPhoto(png(20000,100,40),SpaceNotePhoto.PNG);
    byte[] validJpeg=jpeg(640,480,0xc2);
    new SpaceNotePhoto(new SpaceNotePhoto.Ref(SpaceHub.PHOTO_ID,SpaceNotePhoto.JPEG,validJpeg.length),validJpeg);
    rejectedPhoto(jpeg(8192,8192,0xc0),SpaceNotePhoto.JPEG);
    rejectedPhoto(jpeg(64,48,0xc3),SpaceNotePhoto.JPEG);
    rejectedPhoto(Arrays.copyOf(validJpeg,10),SpaceNotePhoto.JPEG);
    hub.photos.put(id(3),syntheticPhoto);
    if(!receiver.get(id(3),1).photos.isEmpty())throw new AssertionError("Photos from original text consent");
    hub.photoGrant.put(id(3),true);receiver.offered(id(3),true,true,true);
    await("photo granted and fetched across multiple chunks",()->receiver.get(id(3),1)!=null&&receiver.get(id(3),1).photos.size()==1);
    ByteArrayOutputStream bytes=new ByteArrayOutputStream();receiver.get(id(3),1).photos.get(0).write(new DataOutputStream(bytes));
    if(!Arrays.equals(syntheticPhoto,bytes.toByteArray()))throw new AssertionError("Photo bytes changed");
    byte[] recording=voice(48000,5);hub.voices.put(id(3),recording);receiver.kick();
    if(receiver.get(id(3),1).photos.stream().anyMatch(SpaceNotePhoto::voice))throw new AssertionError("Old photo grant included voice");
    hub.voiceGrant.put(id(3),true);receiver.offered(id(3),true,true,true,true);
    await("voice explicitly granted and fetched across multiple chunks",()->receiver.get(id(3),1)!=null
        &&receiver.get(id(3),1).photos.stream().anyMatch(SpaceNotePhoto::voice));
    SpaceNotePhoto voice=receiver.get(id(3),1).photos.stream().filter(SpaceNotePhoto::voice).findFirst().get();
    ByteArrayOutputStream sound=new ByteArrayOutputStream();voice.write(new DataOutputStream(sound));
    if(voice.durationSeconds()!=5||!Arrays.equals(recording,sound.toByteArray()))
        throw new AssertionError("Voice payload or recording duration changed");
    byte[] invalid=recording.clone();invalid[22]=2;
    try{new SpaceNotePhoto(new SpaceNotePhoto.Ref(SpaceHub.VOICE_ID,SpaceNotePhoto.VOICE,invalid.length),invalid);
      throw new AssertionError("Non-native WAV accepted");}catch(IOException valid){}

    byte[] originalPdf=pdfFixture(2*SpaceNotePhoto.CHUNK+67);
    hub.pdfs.put(id(3),originalPdf);
    hub.body.put(id(4),"PDF catalogue retry observer");
    hub.revisions.put(id(4),40L);receiver.kick();
    await("v6 calibration round trip did not finish",()->receiver.get(id(4),1)!=null&&receiver.get(id(4),1).revision==40L);
    if(pdf(receiver.get(id(3),1))!=null)throw new AssertionError("Previous voice consent exposed PDF");
    hub.pdfGrant.put(id(3),true);receiver.offered(id(3),true,true,true,true,true);
    await("PDF authorized and fetched across multiple blocks",()->pdf(receiver.get(id(3),1))!=null);
    SpacePeerNotes.Note withPdf=receiver.get(id(3),1);
    SpaceNotePhoto firstPdf=pdf(withPdf);
    if(withPdf.photos.size()!=3||!Arrays.equals(originalPdf,firstPdf.pdfBytes()))
        throw new AssertionError("PDF displaced existing photo/voice or changed bytes");
    byte[] owned=firstPdf.pdfBytes();owned[0]='?';
    if(firstPdf.pdfBytes()[0]!='%')throw new AssertionError("Reader mutable copy aliases snapshot");
    java.util.concurrent.atomic.AtomicInteger erased=new java.util.concurrent.atomic.AtomicInteger();
    AutoCloseable watch=receiver.watchPdf(withPdf,firstPdf,erased::incrementAndGet);
    if(watch==null)throw new AssertionError("Current authorized PDF no viewer permit");
    if(receiver.watchPdf(receiver.get(id(1),1),firstPdf,erased::incrementAndGet)!=null)
        throw new AssertionError("Other peer accepted the PDF handle");
    hub.live.put(id(3),false);receiver.disconnected(id(3));
    if(erased.get()!=0||pdf(receiver.get(id(3),1))==null)throw new AssertionError("An outage withdrew retained PDF");
    hub.live.put(id(3),true);receiver.offered(id(3),true,true,true,true,true);

    hub.photos.put(id(4),syntheticPhoto);hub.photoGrant.put(id(4),true);receiver.offered(id(4),true,true,true);
    await("separate peer keeps its photo",()->receiver.get(id(4),1)!=null&&receiver.get(id(4),1).photos.size()==1);
    hub.photos.remove(id(4));receiver.kick();
    await("removed attachment disappears without text revision",()->receiver.get(id(4),1)!=null&&receiver.get(id(4),1).photos.isEmpty());
    hub.voiceGrant.put(id(4),true);hub.pdfGrant.put(id(4),true);hub.pdfs.put(id(4),originalPdf);
    receiver.offered(id(4),true,true,true,true,true);
    await("second PDF peer copied",()->pdf(receiver.get(id(4),1))!=null);
    SpacePeerNotes.Note secondPdf=receiver.get(id(4),1);
    AutoCloseable secondWatch=receiver.watchPdf(secondPdf,pdf(secondPdf),erased::incrementAndGet);
    if(secondWatch==null)throw new AssertionError("Second PDF viewer not authorized");
    File interrupted=new File(new File(root,"space-peer-notes-v1-"+id(31)),id(4)+".notes");
    android.util.AtomicFile.interruptBeforeWrite=interrupted;
    hub.pdfs.remove(id(4));receiver.kick();
    await("source removal interrupted the encrypted replacement",()->android.util.AtomicFile.interruptedWrite);
    if(!interrupted.isFile()||erased.get()!=1
        ||!quarantine.getStringSet("blocked-"+id(31),Collections.emptySet()).contains(id(4)))
        throw new AssertionError("Authoritative removal must revoke the reader and quarantine the still-stale file");
    hub.live.put(id(4),false);
    SpacePeerNotes interruptedRestart=new SpacePeerNotes(hub);interruptedRestart.changeGroup("synthetic group",id(31));
    await("plausible offline resume",()->interruptedRestart.get(id(3),1)!=null);
    if(interruptedRestart.get(id(4),1)!=null)throw new AssertionError("Restart recovered a PDF after an observed removal");
    secondWatch.close();
    hub.live.put(id(4),true);hub.pdfGrant.put(id(4),false);
    receiver.offered(id(4),true,true,true,true,false);
    await("ordinary text safely restored at reconnect",()->receiver.get(id(4),1)!=null&&pdf(receiver.get(id(4),1))==null);
    if(receiver.get(id(1),1).body.length()!=hub.body.get(id(1)).length())throw new AssertionError("all note pages");
    File dir=new File(root,"space-peer-notes-v1-"+id(31));
    byte[] disk=Files.readAllBytes(new File(dir,id(1)+".notes").toPath());
    byte[] photoDisk=Files.readAllBytes(new File(dir,id(3)+".notes").toPath());
    if(new String(photoDisk,StandardCharsets.ISO_8859_1).contains("synthetic peer PDF receipt"))
      throw new AssertionError("Raw PDF retained without encryption");
    if(new String(photoDisk,StandardCharsets.ISO_8859_1).contains("SSSSSSSSSSSSSSSSSSSSSSSSSSSSSSSS"))
      throw new AssertionError("Raw fixture picture was retained without encryption");
    if(new String(disk,StandardCharsets.UTF_8).contains("synthetic-content")||new File(dir,id(5)+".notes").exists())
      throw new AssertionError("plaintext or legacy copy on disk");
    hub.live.replaceAll((p,v)->false);
    for(int i=1;i<=5;i++)receiver.disconnected(id(i));
    if(receiver.get(id(1),1)==null||receiver.get(id(5),1)!=null)throw new AssertionError("offline gate");
    SpacePeerNotes restarted=new SpacePeerNotes(hub);restarted.changeGroup("synthetic group",id(31));
    await("restore encrypted copies but not legacy",()->restarted.list().size()==4);
    if(restarted.get(id(3),1).photos.size()!=3||restarted.get(id(3),1).photos.stream().noneMatch(SpaceNotePhoto::voice)
        ||!Arrays.equals(originalPdf,pdf(restarted.get(id(3),1)).pdfBytes()))
        throw new AssertionError("Missing photo, voice or exact PDF after offline restart");
    java.util.concurrent.atomic.AtomicInteger destroyed=new java.util.concurrent.atomic.AtomicInteger();
    SpacePeerNotes.Note restoredPdf=restarted.get(id(3),1);
    AutoCloseable reopened=restarted.watchPdf(restoredPdf,pdf(restoredPdf),destroyed::incrementAndGet);
    if(reopened==null)throw new AssertionError("No offline viewer permission for current PDF");
    hub.live.put(id(3),true);hub.pdfGrant.put(id(3),false);
    restarted.offered(id(3),true,true,true,true,false);
    if(destroyed.get()!=1||restarted.get(id(3),1).photos.size()!=2||pdf(restarted.get(id(3),1))!=null)
        throw new AssertionError("PDF revoke must close visible reader while retaining photo/voice");
    reopened.close();watch.close();
    hub.voiceGrant.put(id(3),false);restarted.offered(id(3),true,true,true,false);
    if(restarted.get(id(3),1).photos.size()!=1||restarted.get(id(3),1).photos.get(0).voice())
        throw new AssertionError("Revoked voice showed or authorized JPEG/PNG vanished");
    hub.photoGrant.put(id(3),false);restarted.offered(id(3),true,true,false);
    if(!restarted.get(id(3),1).photos.isEmpty())throw new AssertionError("revoked photo showed or authorized text vanished");
    hub.live.put(id(3),false);restarted.disconnected(id(3));
    hub.live.put(id(1),true);hub.revisions.put(id(1),9L);hub.fail=id(1);
    restarted.offered(id(1),true,true);restarted.kick();
    await("old revision hidden even if fresh detail fails",()->restarted.get(id(1),1)==null);
    File revoked=new File(dir,id(2)+".notes");
    byte[] revokedSnapshot=Files.readAllBytes(revoked.toPath());
    hub.copies.put(id(2),false);hub.live.put(id(2),true);restarted.offered(id(2),true,false);
    if(revoked.exists()||restarted.get(id(2),1)!=null)throw new AssertionError("revocation");
    // Simulate an interrupted deletion leaving the old encrypted file on disk.
    Files.write(revoked.toPath(),revokedSnapshot);hub.live.replaceAll((p,v)->false);
    SpacePeerNotes afterRevoke=new SpacePeerNotes(hub);afterRevoke.changeGroup("synthetic group",id(31));
    await("other copies restored, revoked file stays quarantined",()->afterRevoke.get(id(3),1)!=null);
    if(afterRevoke.get(id(2),1)!=null)throw new AssertionError("revoked file restored");
    if(!afterRevoke.get(id(3),1).photos.isEmpty())throw new AssertionError("revoked photo returned on restart");
    try{new SpaceNotePhoto.Ref("../bad",SpaceNotePhoto.PNG,20);throw new AssertionError("path accepted");}catch(IOException valid){}
    try{new SpaceNotePhoto.Ref(SpaceHub.PHOTO_ID,SpaceNotePhoto.PNG,SpaceNotePhoto.MAX_BYTES+1);
      throw new AssertionError("oversize photo accepted");}catch(IOException valid){}
    try{new SpaceNotePhoto(new SpaceNotePhoto.Ref(SpaceHub.PHOTO_ID,SpaceNotePhoto.JPEG,20),new byte[20]);
      throw new AssertionError("invalid signature accepted");}catch(IOException valid){}
    restarted.changeGroup("", "");
    if(!restarted.list().isEmpty())throw new AssertionError("unpair guard");
    await("unpair deletes encrypted cache",()->!dir.exists());
    if(!"preserve".equals(quarantine.getString("unrelated-fixture-preference","")))throw new AssertionError("unscoped cleanup");
    System.out.println("PASS: five-peer identity, long text, offline restore, no legacy files, withdrawal, revoke quarantine, group cleanup, photo consent, bounded format, chunking, revocation after restart and attachment-only revision, separate WAV and PDF consent, chunking, offline restore, viewer permit and revocation");
    System.exit(0);
  }
}
