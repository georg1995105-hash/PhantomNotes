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
  final Map<String,Boolean> photoGrant=new ConcurrentHashMap<>(),voiceGrant=new ConcurrentHashMap<>(),pdfGrant=new ConcurrentHashMap<>(),wavGrant=new ConcurrentHashMap<>(),htmlGrant=new ConcurrentHashMap<>(),extraGrant=new ConcurrentHashMap<>(),inertGrant=new ConcurrentHashMap<>();
  final Map<String,byte[]> voices=new ConcurrentHashMap<>(),pdfs=new ConcurrentHashMap<>(),wavs=new ConcurrentHashMap<>(),pages=new ConcurrentHashMap<>(),xpages=new ConcurrentHashMap<>(),webps=new ConcurrentHashMap<>(),mp3s=new ConcurrentHashMap<>(),originals=new ConcurrentHashMap<>();
  static final String PHOTO_ID="123456789012345678901234567890ab", VOICE_ID="abcdefabcdefabcdefabcdefabcdefab", PDF_ID="00112233445566778899001122334455", WAV_ID="55001122334466778899001122334455", HTML_ID="aa550011223344667788990011223344", XHTML_ID="bb550011223344667788990011223344", WEBP_ID="cc550011223344667788990011223344", MP3_ID="dd550011223344667788990011223344";
  static final String INERT_ID="ee550011223344667788990011223344", INERT_LABEL="Folder_Тест.bin";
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
  public boolean peerAllowsNoteWav(String p){return peerAllowsNoteVoice(p)&&wavGrant.getOrDefault(p,false);}
  public boolean peerAllowsNoteHtml(String p){return peerAllowsNoteVoice(p)&&htmlGrant.getOrDefault(p,false);}
  public boolean peerAllowsNoteExtras(String p){return peerAllowsNoteVoice(p)&&extraGrant.getOrDefault(p,false);}
  public boolean peerAllowsNoteInert(String p){return peerAllowsNoteVoice(p)&&inertGrant.getOrDefault(p,false);}
  private byte[] read(String p,long id,long cursor,long rev,boolean withPhotos,boolean withVoice,boolean withPdf,boolean withWav,boolean withHtml,boolean withExtras,boolean withInert)throws IOException{
    ByteArrayOutputStream buf=new ByteArrayOutputStream();
    try(DataOutputStream out=new DataOutputStream(buf)){
      String value=body.get(p);long revision=revisions.getOrDefault(p,1L);
      if(id==0){
        out.writeByte(value==null?0:1);out.writeBoolean(false);
        if(value!=null){
          out.writeLong(1);out.writeLong(revision);out.writeUTF("Synthetic test");
          if(withPhotos){
            byte[] attachment=photos.get(p),recording=withVoice?voices.get(p):null;
            byte[] pdf=withPdf?pdfs.get(p):null,oldWav=withWav?wavs.get(p):null;
            byte[] html=withHtml?pages.get(p):null,xhtml=withHtml?xpages.get(p):null;
            byte[] webp=withExtras?webps.get(p):null,mp3=withExtras?mp3s.get(p):null;
            byte[] inert=withInert?originals.get(p):null;
            out.writeByte((attachment==null?0:1)+(recording==null?0:1)+(pdf==null?0:1)+(oldWav==null?0:1)
                +(html==null?0:1)+(xhtml==null?0:1)+(webp==null?0:1)+(mp3==null?0:1)+(inert==null?0:1));
            if(attachment!=null)new SpaceNotePhoto.Ref(PHOTO_ID,SpaceNotePhoto.PNG,attachment.length).write(out);
            if(recording!=null)new SpaceNotePhoto.Ref(VOICE_ID,SpaceNotePhoto.VOICE,recording.length).write(out);
            if(pdf!=null)new SpaceNotePhoto.Ref(PDF_ID,SpaceNotePhoto.PDF,pdf.length).write(out);
            if(oldWav!=null)new SpaceNotePhoto.Ref(WAV_ID,SpaceNotePhoto.WAV,oldWav.length).write(out);
            if(html!=null)new SpaceNotePhoto.Ref(HTML_ID,SpaceNotePhoto.HTML,html.length).write(out);
            if(xhtml!=null)new SpaceNotePhoto.Ref(XHTML_ID,SpaceNotePhoto.XHTML,xhtml.length).write(out);
            if(webp!=null)new SpaceNotePhoto.Ref(WEBP_ID,SpaceNotePhoto.WEBP,webp.length).write(out);
            if(inert!=null)new SpaceNotePhoto.Ref(INERT_ID,SpaceNotePhoto.INERT,inert.length,INERT_LABEL).write(out);
            if(mp3!=null)new SpaceNotePhoto.Ref(MP3_ID,SpaceNotePhoto.MP3,mp3.length).write(out);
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
    if(!peerNotes(p))throw new IOException();return read(p,id,c,rev,false,false,false,false,false,false,false);
  }
  public byte[] readPeerNoteCopies(String p,long id,long c,long rev)throws IOException{
    if(!peerAllowsNoteCopies(p))throw new IOException();return read(p,id,c,rev,false,false,false,false,false,false,false);
  }
  public byte[] readPeerNotePhotos(String p,long id,long c,long rev,String photo,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert)throws IOException{
    if(!peerAllowsNotePhotos(p)||voice&&!peerAllowsNoteVoice(p)||pdf&&!peerAllowsNotePdf(p)||wav&&!peerAllowsNoteWav(p)
        ||html&&!peerAllowsNoteHtml(p)||extras&&!peerAllowsNoteExtras(p)||inert&&!peerAllowsNoteInert(p))throw new IOException();
    if(photo.isEmpty())return read(p,id,c,rev,true,voice,pdf,wav,html,extras,inert);
    if(inert&&(extras||html||wav||pdf)||wav&&pdf||html&&(wav||pdf)||extras&&(html||wav||pdf))throw new IOException();
    byte[] data=inert?(INERT_ID.equals(photo)?originals.get(p):null):extras?(WEBP_ID.equals(photo)?webps.get(p):MP3_ID.equals(photo)?mp3s.get(p):null):html?(HTML_ID.equals(photo)?pages.get(p):XHTML_ID.equals(photo)?xpages.get(p):null):wav?(WAV_ID.equals(photo)?wavs.get(p):null):pdf?(PDF_ID.equals(photo)?pdfs.get(p):null)
        :PHOTO_ID.equals(photo)?photos.get(p):VOICE_ID.equals(photo)&&voice?voices.get(p):null;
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
  // Locally generated, silent MPEG Layer III frames and a 3x2 synthetic WebP; no original files or metadata.
  private static final byte[] EXTRA_WEBP=Base64.getDecoder().decode(
      "UklGRjYAAABXRUJQVlA4ICoAAACwAQCdASoDAAIAAkA8JQBOgCHfwHkAAP74lAGkfcYK3mZ4sIL7JOVAAAA=");
  private static final byte[] EXTRA_MPEG=Base64.getDecoder().decode(
      "//sQxAADwAABpAAAACAAADSAAAAETEFNRTMuMTAwVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVX/+xLEKYPAAAGkAAAAIAAANIAAAARVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVX/+xDEU4PAAAGkAAAAIAAANIAAAARVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVf/7EsR9A8AAAaQAAAAgAAA0gAAABFVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVf/7EMSnA8AAAaQAAAAgAAA0gAAABFVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVV");
  private static final byte[] V2_MARKER="Synthetic ID3v2 paired audio label".getBytes(StandardCharsets.US_ASCII);
  private static final byte[] V1_MARKER="Synthetic terminal ID3v1 attachment marker".getBytes(StandardCharsets.US_ASCII);
  private static byte[] taggedMp3(){
    byte[] value=new byte[10+V2_MARKER.length+EXTRA_MPEG.length+128];
    System.arraycopy(new byte[]{'I','D','3',3,0,0,0,0,0,(byte)V2_MARKER.length},0,value,0,10);
    System.arraycopy(V2_MARKER,0,value,10,V2_MARKER.length);
    System.arraycopy(EXTRA_MPEG,0,value,10+V2_MARKER.length,EXTRA_MPEG.length);
    int end=value.length-128;value[end]='T';value[end+1]='A';value[end+2]='G';
    System.arraycopy(V1_MARKER,0,value,end+3,V1_MARKER.length);return value;
  }
  private static SpaceNotePhoto inert(SpacePeerNotes.Note n){
    if(n!=null)for(SpaceNotePhoto a:n.photos)if(a.inert())return a;
    return null;
  }
  private static List<SpaceNotePhoto> extras(SpacePeerNotes.Note n){
    List<SpaceNotePhoto> result=new ArrayList<>();
    if(n!=null)for(SpaceNotePhoto media:n.photos)if(media.extra())result.add(media);
    return result;
  }
  private static byte[] storedBytes(SpaceNotePhoto item)throws IOException{
    ByteArrayOutputStream bytes=new ByteArrayOutputStream();item.write(new DataOutputStream(bytes));return bytes.toByteArray();
  }
  private static void sameExtras(SpacePeerNotes.Note current,byte[] mp3)throws IOException{
    List<SpaceNotePhoto> media=extras(current);
    if(media.size()!=2||!media.get(0).webp()||!media.get(1).mp3()
        ||!Arrays.equals(storedBytes(media.get(0)),EXTRA_WEBP)||!Arrays.equals(storedBytes(media.get(1)),mp3))
      throw new AssertionError("Additional media byte-for-byte identity or type lost");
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
  static SpaceNotePhoto wav(SpacePeerNotes.Note n){
    if(n!=null)for(SpaceNotePhoto item:n.photos)if(item.wav())return item;
    return null;
  }
  static List<SpaceNotePhoto> html(SpacePeerNotes.Note n){
    List<SpaceNotePhoto> found=new ArrayList<>();
    if(n!=null)for(SpaceNotePhoto item:n.photos)if(item.html())found.add(item);
    return found;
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

    byte[] oldWav=voice(16000,20);Arrays.fill(oldWav,44,oldWav.length,(byte)'W');
    hub.wavs.put(id(3),oldWav);hub.body.put(id(4),"WAV exchange calibration");hub.revisions.put(id(4),41L);
    receiver.kick();
    await("v7 calibration round trip did not finish",()->receiver.get(id(4),1)!=null&&receiver.get(id(4),1).revision==41L);
    if(wav(receiver.get(id(3),1))!=null||pdf(receiver.get(id(3),1))==null)
        throw new AssertionError("Previous PDF and media consent granted WAV or caused PDF loss");
    hub.wavGrant.put(id(3),true);receiver.offered(id(3),true,true,true,true,true,true);
    await("v8 WAV fetched across three bounded parts",()->wav(receiver.get(id(3),1))!=null);
    SpaceNotePhoto retainedWav=wav(receiver.get(id(3),1));
    ByteArrayOutputStream oldAudio=new ByteArrayOutputStream();retainedWav.write(new DataOutputStream(oldAudio));
    if(!retainedWav.voice()||retainedWav.durationSeconds()!=20||!Arrays.equals(oldAudio.toByteArray(),oldWav))
        throw new AssertionError("Legacy PCM bytes or duration changed");
    try{new SpaceNotePhoto(new SpaceNotePhoto.Ref(SpaceHub.WAV_ID,SpaceNotePhoto.WAV,invalid.length),invalid);
        throw new AssertionError("Stereo PCM passed legacy gate");}catch(IOException denied){}
    ByteArrayOutputStream wavRef=new ByteArrayOutputStream();DataOutputStream marker=new DataOutputStream(wavRef);
    marker.writeByte(1);retainedWav.ref.write(marker);
    try{SpaceNotePhoto.readRefs(new DataInputStream(new ByteArrayInputStream(wavRef.toByteArray())),true);
        throw new AssertionError("v7 attachment decoder parsed a WAV");}catch(IOException denied){}
    if(SpaceNotePhoto.readRefs(new DataInputStream(new ByteArrayInputStream(wavRef.toByteArray())),true,true).size()!=1)
        throw new AssertionError("v8 attachment decoder rejected scoped WAV");

    String largeBody=new String(new char[SpaceNotePhoto.CHUNK+67]).replace('\0','H');
    byte[] markup=("<!doctype html><title>Synthetic peer HTML battery fixture</title><p>Привет</p><!--"
        +largeBody+"-->").getBytes(StandardCharsets.UTF_8);
    byte[] xmarkup="<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>QA XHTML</title></head><body><p>Два</p></body></html>"
        .getBytes(StandardCharsets.UTF_8);
    hub.pages.put(id(3),markup);hub.xpages.put(id(3),xmarkup);
    hub.body.put(id(4),"HTML exchange calibration");hub.revisions.put(id(4),42L);receiver.kick();
    await("v8 calibration round trip did not finish",()->receiver.get(id(4),1)!=null&&receiver.get(id(4),1).revision==42L);
    if(!html(receiver.get(id(3),1)).isEmpty()||wav(receiver.get(id(3),1))==null)
        throw new AssertionError("Previous WAV consent granted HTML or caused WAV loss");
    hub.htmlGrant.put(id(3),true);receiver.offered(id(3),true,true,true,true,true,true,true);
    await("v9 received HTML and XHTML on the same note",()->html(receiver.get(id(3),1)).size()==2);
    List<SpaceNotePhoto> staticFiles=html(receiver.get(id(3),1));
    if(staticFiles.get(0).xhtml()||!staticFiles.get(1).xhtml()
        ||!Arrays.equals(staticFiles.get(0).htmlBytes(),markup)||!Arrays.equals(staticFiles.get(1).htmlBytes(),xmarkup))
        throw new AssertionError("HTML type, Unicode or bounded bytes changed");
    byte[] damaged=new byte[]{(byte)0xc3,0x28};
    try{new SpaceNotePhoto(new SpaceNotePhoto.Ref(SpaceHub.HTML_ID,SpaceNotePhoto.HTML,damaged.length),damaged);
        throw new AssertionError("HTML carried invalid UTF-8");}catch(IOException denied){}
    ByteArrayOutputStream htmlRef=new ByteArrayOutputStream();DataOutputStream htmlMarker=new DataOutputStream(htmlRef);
    htmlMarker.writeByte(2);staticFiles.get(0).ref.write(htmlMarker);staticFiles.get(1).ref.write(htmlMarker);
    try{SpaceNotePhoto.readRefs(new DataInputStream(new ByteArrayInputStream(htmlRef.toByteArray())),true,true);
        throw new AssertionError("v8 decoded v9 HTML");}catch(IOException denied){}
    if(SpaceNotePhoto.readRefs(new DataInputStream(new ByteArrayInputStream(htmlRef.toByteArray())),true,true,true).size()!=2)
        throw new AssertionError("v9 rejected valid HTML and XHTML");

    byte[] originalMp3=taggedMp3();
    hub.webps.put(id(3),EXTRA_WEBP);hub.mp3s.put(id(3),originalMp3);
    hub.body.put(id(4),"Common media calibration");hub.revisions.put(id(4),43L);receiver.kick();
    await("v9 calibration round trip did not finish",()->receiver.get(id(4),1)!=null&&receiver.get(id(4),1).revision==43L);
    if(!extras(receiver.get(id(3),1)).isEmpty())throw new AssertionError("Old v9 sharing retained unapproved extra media");
    for(String rejected:new String[]{SpaceHub.WEBP_ID,SpaceHub.MP3_ID}){
      try{hub.readPeerNotePhotos(id(3),1,0,receiver.get(id(3),1).revision,rejected,true,false,false,true,false,false);
          throw new AssertionError("Previous HTML scope read a v10 asset");}catch(IOException denied){}
    }
    ByteArrayOutputStream extraWire=new ByteArrayOutputStream();DataOutputStream extraRefs=new DataOutputStream(extraWire);
    extraRefs.writeByte(2);new SpaceNotePhoto.Ref(SpaceHub.WEBP_ID,SpaceNotePhoto.WEBP,EXTRA_WEBP.length).write(extraRefs);
    new SpaceNotePhoto.Ref(SpaceHub.MP3_ID,SpaceNotePhoto.MP3,originalMp3.length).write(extraRefs);
    try{SpaceNotePhoto.readRefs(new DataInputStream(new ByteArrayInputStream(extraWire.toByteArray())),true,true,true);
        throw new AssertionError("v9 decoded v10 WebP/MP3 refs");}catch(IOException denied){}
    if(SpaceNotePhoto.readRefs(new DataInputStream(new ByteArrayInputStream(extraWire.toByteArray())),true,true,true,true).size()!=2)
      throw new AssertionError("v10 did not decode its two extra media slots");
    hub.extraGrant.put(id(3),true);receiver.offered(id(3),true,true,true,true,true,true,true,true);
    await("v10 received WebP and MP3",()->extras(receiver.get(id(3),1)).size()==2);
    sameExtras(receiver.get(id(3),1),originalMp3);

    byte[] opaqueOriginal=new byte[PeerInertFile.MAX_BYTES];
    new Random(90011).nextBytes(opaqueOriginal);
    hub.originals.put(id(3),opaqueOriginal);
    if(inert(receiver.get(id(3),1))!=null||hub.peerAllowsNoteInert(id(3)))
      throw new AssertionError("v10 implicitly allowed generic originals");
    for(String inappropriate:new String[]{"../bad.zip","good\u202e.zip"}){
      try{new SpaceNotePhoto.Ref(SpaceHub.INERT_ID,SpaceNotePhoto.INERT,1,inappropriate);
        throw new AssertionError("Unsafe original name accepted");}catch(IOException denied){}
    }
    try{new SpaceNotePhoto.Ref(SpaceHub.INERT_ID,SpaceNotePhoto.INERT,PeerInertFile.MAX_BYTES+1,SpaceHub.INERT_LABEL);
      throw new AssertionError("Oversized original accepted");}catch(IOException denied){}
    for(int count=1;count<=4;count+=3){
      ByteArrayOutputStream data=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(data);
      out.writeByte(count);
      for(int i=1;i<=count;i++)new SpaceNotePhoto.Ref(id(i),SpaceNotePhoto.INERT,16,SpaceHub.INERT_LABEL).write(out);
      try{SpaceNotePhoto.readRefs(new DataInputStream(new ByteArrayInputStream(data.toByteArray())),true,true,true,true,count==4);
        throw new AssertionError("Bad original permission/ref count accepted");}catch(IOException denied){}
    }
    hub.inertGrant.put(id(3),true);receiver.offered(id(3),true,true,true,true,true,true,true,true,true);
    await("v11 opaque file",()->inert(receiver.get(id(3),1))!=null);
    SpaceNotePhoto liveOriginal=inert(receiver.get(id(3),1));
    if(!liveOriginal.ref.name.equals(SpaceHub.INERT_LABEL)||!Arrays.equals(opaqueOriginal,liveOriginal.inertOriginal()))
      throw new AssertionError("Original label or opaque bytes changed");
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
    if(new String(photoDisk,StandardCharsets.ISO_8859_1).contains(new String(V1_MARKER,StandardCharsets.US_ASCII))
        ||new String(photoDisk,StandardCharsets.ISO_8859_1).contains(new String(V2_MARKER,StandardCharsets.US_ASCII)))
      throw new AssertionError("Raw MP3 metadata retained without encryption");
    if(new String(photoDisk,StandardCharsets.ISO_8859_1).contains("Synthetic peer HTML battery fixture"))
      throw new AssertionError("Raw HTML retained without encryption");
    if(new String(photoDisk,StandardCharsets.ISO_8859_1).contains("WWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWW"))
      throw new AssertionError("Legacy PCM retained without encryption");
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
    SpacePeerNotes.Note withInert=restarted.get(id(3),1);
    SpaceNotePhoto restoredOriginal=inert(withInert);
    if(restoredOriginal==null||!restoredOriginal.ref.name.equals(SpaceHub.INERT_LABEL)
        ||!Arrays.equals(opaqueOriginal,restoredOriginal.inertOriginal()))
      throw new AssertionError("Offline restart lost inert bytes or sanitized label");
    final java.util.concurrent.atomic.AtomicInteger stoppedOriginals=new java.util.concurrent.atomic.AtomicInteger();
    AutoCloseable inertWatch=restarted.watchInert(withInert,restoredOriginal,stoppedOriginals::incrementAndGet);
    AutoCloseable keptExtra=restarted.watchExtra(withInert,extras(withInert).get(0),()->{throw new AssertionError("Generic revoke reached extra viewer");});
    if(inertWatch==null||keptExtra==null||restarted.watchInert(withInert,pdf(withInert),()->{})!=null)
      throw new AssertionError("Inert permit did not enforce exact ref type");
    hub.live.put(id(3),true);hub.inertGrant.put(id(3),false);restarted.offered(id(3),true,true,true,true,true,true,true,true,false);
    SpacePeerNotes.Note withoutInert=restarted.get(id(3),1);
    if(stoppedOriginals.get()!=1||inert(withoutInert)!=null||
        !withoutInert.photos.equals(withInert.photos.stream().filter(a->!a.inert()).collect(java.util.stream.Collectors.toList())))
      throw new AssertionError("Original revoke did not remove only original files");
    inertWatch.close();keptExtra.close();
    hub.live.put(id(3),false);restarted.disconnected(id(3));
    SpacePeerNotes inertRevokedCold=new SpacePeerNotes(hub);inertRevokedCold.changeGroup("synthetic group",id(31));
    await("post-revoke v11 cold restore",()->inertRevokedCold.get(id(3),1)!=null);
    if(inert(inertRevokedCold.get(id(3),1))!=null)throw new AssertionError("Revoked original restored on cold load");
    sameExtras(restarted.get(id(3),1),originalMp3);
    if(restarted.get(id(3),1).photos.size()!=8||restarted.get(id(3),1).photos.stream().noneMatch(a->a.ref.voice())
        ||!Arrays.equals(originalPdf,pdf(restarted.get(id(3),1)).pdfBytes())||wav(restarted.get(id(3),1))==null
        ||!Arrays.equals(html(restarted.get(id(3),1)).get(1).htmlBytes(),xmarkup))
        throw new AssertionError("Missing photo, native voice, old WAV or exact PDF after offline restart");
    SpacePeerNotes.Note withExtras=restarted.get(id(3),1);
    List<SpaceNotePhoto> coldExtras=extras(withExtras);
    android.media.MediaDataSource decoder=coldExtras.get(1).audioSource();
    byte[] codecBytes=new byte[originalMp3.length];
    if(decoder.getSize()!=EXTRA_MPEG.length||decoder.readAt(0,codecBytes,0,codecBytes.length)!=EXTRA_MPEG.length
        ||!Arrays.equals(EXTRA_MPEG,Arrays.copyOf(codecBytes,EXTRA_MPEG.length))
        ||decoder.readAt(EXTRA_MPEG.length,codecBytes,0,1)!=-1)
      throw new AssertionError("Native MP3 input included ID3 data or lost MPEG frames");
    java.util.concurrent.atomic.AtomicInteger removedExtras=new java.util.concurrent.atomic.AtomicInteger();
    AutoCloseable picture=restarted.watchExtra(withExtras,coldExtras.get(0),removedExtras::incrementAndGet);
    AutoCloseable audio=restarted.watchExtra(withExtras,coldExtras.get(1),()->{
      removedExtras.incrementAndGet();try{decoder.close();}catch(IOException unavailable){throw new AssertionError(unavailable);}
    });
    AutoCloseable unrelated=restarted.watchHtml(withExtras,html(withExtras).get(0),()->{throw new AssertionError("Unrelated HTML watcher revoked");});
    if(picture==null||audio==null||unrelated==null||restarted.watchExtra(withExtras,pdf(withExtras),()->{})!=null)
      throw new AssertionError("Common-media watcher did not match only authorized exact assets");
    hub.live.put(id(3),true);hub.extraGrant.put(id(3),false);restarted.offered(id(3),true,true,true,true,true,true,true,false);
    SpacePeerNotes.Note narrowed=restarted.get(id(3),1);
    if(removedExtras.get()!=2||!extras(narrowed).isEmpty()||!narrowed.photos.equals(withExtras.photos.subList(0,6)))
      throw new AssertionError("Common-media revocation closed something other than its two assets or left an extra stored");
    try{decoder.readAt(0,codecBytes,0,1);throw new AssertionError("Revoked MP3 supplied readable frames");}catch(IOException denied){}
    picture.close();audio.close();unrelated.close();
    hub.live.put(id(3),false);restarted.disconnected(id(3));
    SpacePeerNotes narrowedCold=new SpacePeerNotes(hub);narrowedCold.changeGroup("synthetic group",id(31));
    await("restricted common-media snapshot restores offline",()->narrowedCold.get(id(3),1)!=null);
    if(!extras(narrowedCold.get(id(3),1)).isEmpty()
        ||!narrowedCold.get(id(3),1).photos.equals(narrowed.photos))
      throw new AssertionError("Revoked common media returned on an offline cold restore");
    java.util.concurrent.atomic.AtomicInteger stoppedWav=new java.util.concurrent.atomic.AtomicInteger();
    SpacePeerNotes.Note withLegacy=restarted.get(id(3),1);
    AutoCloseable legacyWatch=restarted.watchWav(withLegacy,wav(withLegacy),stoppedWav::incrementAndGet);
    if(legacyWatch==null||restarted.watchPdf(withLegacy,wav(withLegacy),stoppedWav::incrementAndGet)!=null)
        throw new AssertionError("Legacy player permit not scoped by exact attachment type");
    java.util.concurrent.atomic.AtomicInteger stoppedHtml=new java.util.concurrent.atomic.AtomicInteger();
    AutoCloseable htmlWatch=restarted.watchHtml(withLegacy,html(withLegacy).get(0),stoppedHtml::incrementAndGet);
    AutoCloseable xhtmlWatch=restarted.watchHtml(withLegacy,html(withLegacy).get(1),stoppedHtml::incrementAndGet);
    if(htmlWatch==null||xhtmlWatch==null||restarted.watchHtml(withLegacy,wav(withLegacy),stoppedHtml::incrementAndGet)!=null)
        throw new AssertionError("HTML permits accept both authorized kinds and reject WAV");
    hub.live.put(id(3),true);hub.wavGrant.put(id(3),false);restarted.offered(id(3),true,true,true,true,true,false,true);
    if(stoppedWav.get()!=1||stoppedHtml.get()!=0||restarted.get(id(3),1).photos.size()!=5||wav(restarted.get(id(3),1))!=null
        ||pdf(restarted.get(id(3),1))==null)
        throw new AssertionError("WAV-only revoke must stop the player and retain allowed PDF/HTML/photo/native voice");
    legacyWatch.close();
    hub.htmlGrant.put(id(3),false);restarted.offered(id(3),true,true,true,true,true,false,false);
    if(stoppedHtml.get()!=2||restarted.get(id(3),1).photos.size()!=3||!html(restarted.get(id(3),1)).isEmpty()
        ||pdf(restarted.get(id(3),1))==null)
        throw new AssertionError("HTML-only revoke must close both renderers and preserve previous grants");
    htmlWatch.close();xhtmlWatch.close();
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
    // Give the current group fresh explicit extra consent, then simulate a full unpair with an open viewer.
    hub.live.put(id(3),true);hub.photoGrant.put(id(3),true);hub.voiceGrant.put(id(3),true);hub.extraGrant.put(id(3),true);
    restarted.offered(id(3),true,true,true,true,false,false,false,true);
    await("extra restored before unpair",()->extras(restarted.get(id(3),1)).size()==2);
    SpacePeerNotes.Note beforeUnpair=restarted.get(id(3),1);
    java.util.concurrent.atomic.AtomicInteger unpairStops=new java.util.concurrent.atomic.AtomicInteger();
    AutoCloseable extraWatch=restarted.watchExtra(beforeUnpair,extras(beforeUnpair).get(0),unpairStops::incrementAndGet);
    if(extraWatch==null)throw new AssertionError("Expected group-authorized extra watcher");
    hub.live.put(id(3),false);
    restarted.changeGroup("", "");
    if(unpairStops.get()!=1||restarted.get(id(3),1)!=null)
      throw new AssertionError("Unpair left a common media watcher active");
    extraWatch.close();
    if(!restarted.list().isEmpty())throw new AssertionError("unpair guard");
    await("unpair deletes encrypted cache",()->!dir.exists());
    if(!"preserve".equals(quarantine.getString("unrelated-fixture-preference","")))throw new AssertionError("unscoped cleanup");
    for(int i=40;i<60;i++){
      hub.labels.put(id(i),"Limit fixture "+i);hub.live.put(id(i),true);hub.copies.put(id(i),i%2==0);
      hub.body.put(id(i),"Synthetic device "+i);hub.revisions.put(id(i),(long)i);
    }
    SpacePeerNotes crowded=new SpacePeerNotes(hub);
    crowded.changeGroup("synthetic bounded group",id(99));
    for(int i=40;i<60;i++)crowded.offered(id(i),true,i%2==0);
    await("live plus retained receiver device cap",()->crowded.limited()&&crowded.list().size()==SpacePeerNotes.MAX_PEERS);
    if(crowded.list().stream().map(n->n.peer).distinct().count()!=SpacePeerNotes.MAX_PEERS)
        throw new AssertionError("Live and offline note snapshots must share the same device limit");

    System.out.println("PASS: five-peer identity, long text, offline restore, no legacy files, withdrawal, revoke quarantine, group cleanup, photo consent, bounded format, chunking, revocation after restart and attachment-only revision, native+legacy WAV, scoped multi-attachment HTML/XHTML and PDF, chunking, offline restore, viewers and revocation; scoped WebP/MP3, original bytes, ID3-free decoder and revoke; independent v11 original bytes/name, caps and revoke");
    System.exit(0);
  }
}
