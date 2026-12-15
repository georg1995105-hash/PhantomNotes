package pro.veor.notes;
import java.io.*;
public class VoiceAudioTest {
 static byte[] samples(int... v){byte[] b=new byte[v.length*2];for(int j=0;j<v.length;j++){b[2*j]=(byte)v[j];b[2*j+1]=(byte)(v[j]>>8);}return b;}
 static int sample(byte[] b){return (short)((b[0]&255)|(b[1]<<8));}
 static void tabletAttachment(){
  java.util.List<Store.Note> rows=new java.util.ArrayList<>();
  Store.Note pin=new Store.Note(),other=new Store.Note(),photo=new Store.Note();
  pin.id=1;pin.pinned=true;other.id=2;photo.id=3;rows.add(pin);rows.add(other);
  assert !MainActivity.updateTabletRow(rows,photo,""," ");
  photo.attachmentCount=1;photo.secure=true;
  assert !MainActivity.updateTabletRow(rows,photo,"hidden","hidden")&&rows.size()==2;
  photo.secure=false;
  assert MainActivity.updateTabletRow(rows,photo,"","");
  assert !MainActivity.updateTabletRow(rows,photo,"","");
  assert rows.size()==3&&rows.get(0)==pin&&rows.get(1)==photo&&rows.get(2)==other;
  assert MainActivity.updateTabletRow(rows,photo,"","caption")&&rows.get(1).body.equals("caption");
 }
 static void protectPendingWrites(){
  Store.Note picked=new Store.Note();picked.id=7;picked.changed=102;
  assert picked.matchesRevision(7,102);
  assert !picked.matchesRevision(8,102);
  picked.changed=103; // A newer row can have the same SQLite primary key.
  assert !picked.matchesRevision(7,102);
  MainActivity.AttachmentWrites writes=new MainActivity.AttachmentWrites();
  long voice=16,photo=17,idle=18;
  writes.beginAudio(voice);writes.beginImport(photo);
  assert !writes.canDelete(voice)&&!writes.canDelete(photo)&&writes.canDelete(idle);
  assert writes.audioPending(voice)&&!writes.audioPending(photo);
  writes.beginImport(voice);writes.beginImport(photo);
  writes.endAudio(voice);writes.endImport(photo);
  assert !writes.audioPending(voice)&&!writes.canDelete(voice)&&!writes.canDelete(photo);
  writes.endImport(voice);writes.endImport(photo);
  assert writes.canDelete(voice)&&writes.canDelete(photo);
  writes.beginAudio(voice);writes.beginAudio(voice);writes.endAudio(voice);
  assert !writes.canDelete(voice)&&writes.canDelete(idle);
  writes.endAudio(voice);
  assert writes.canDelete(voice);
 }
 static void interruptedAudio(){
  VoiceCapture.InputState clean=VoiceCapture.InputState.CLEAN;
  assert clean.next(false)==clean;
  VoiceCapture.InputState muted=clean.next(true);
  assert muted==VoiceCapture.InputState.SILENCED&&muted.next(true)==muted;
  assert muted.message(false,false).contains("не записывается");
  assert !VoiceCapture.keepAudio(0,48000,muted);
  assert !VoiceCapture.keepAudio(3840,48000,clean);
  assert VoiceCapture.keepAudio(3840,48000,muted);
  VoiceCapture.InputState resumed=muted.next(false);
  assert resumed==VoiceCapture.InputState.RESUMED&&resumed.next(false)==resumed;
  assert resumed.next(true)==muted&&resumed.message(true,true).contains("пропуск");
  assert muted.message(true,true).contains("сохранить");
  VoiceCapture.InputState lost=VoiceCapture.InputState.INTERRUPTED;
  assert lost.next(false)==lost&&VoiceCapture.keepAudio(1280,16000,lost);
  assert !VoiceCapture.keepAudio(0,16000,lost)&&lost.message(true,true).contains("прервана");
 }
 public static void main(String[] args)throws Exception{tabletAttachment();protectPendingWrites();interruptedAudio();PcmSpeechRate d=new PcmSpeechRate(48000);assert d.convert(samples(100,200),4).length==0;assert sample(d.convert(samples(300,-200,-300,-400),8))==200;d.reset();assert sample(d.convert(samples(-100,-200,-300),6))==-200;assert new PcmSpeechRate(16000).convert(samples(789),2).length==2;byte[] silence=new byte[96000];assert new PcmSpeechRate(48000).convert(silence,silence.length).length==32000;File high=new File(args[0]);try(RandomAccessFile f=new RandomAccessFile(high,"rw")){VoiceCapture.writeHeader(f,96000,48000);f.write(silence);}assert VoiceWav.seconds(high)==1;File old=new File(args[1]);try(RandomAccessFile f=new RandomAccessFile(old,"rw")){VoiceCapture.writeHeader(f,32000);f.write(new byte[32000]);}assert VoiceWav.seconds(old)==1;System.out.println("48 kHz WAV, 16 kHz speech stream, old WAV duration and split chunks verified");}
}
