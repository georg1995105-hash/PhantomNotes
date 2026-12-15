package pro.veor.notes;

import android.media.*;
import android.os.ParcelFileDescriptor;
import android.system.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One microphone, durable WAV and an optional bounded nonblocking speech pipe. */
final class VoiceCapture {
 static final int RATE=16000, CHUNK=1280, MAX_QUEUE=100;
 interface Callbacks {void speechUnavailable(); void inputChanged(InputState state); void level(float level); void finished(File file, boolean ok);}
 // A recognizer failure and Android muting the recorder are different events.
 // Ignore blocked PCM but keep the valid audio on both sides of the gap.
 enum InputState {
  CLEAN, SILENCED, RESUMED, INTERRUPTED;
  InputState next(boolean blocked){
   if(this==INTERRUPTED)return this;
   if(blocked)return SILENCED;
   return this==SILENCED?RESUMED:this;
  }
  String message(boolean done,boolean ok){
   if(this==SILENCED&&!done)return "Микрофон недоступен. Звук не записывается.";
   if(this==RESUMED&&!done)return "Запись звука возобновлена с пропуском. Распознавание остановлено.";
   if(!ok)return this==SILENCED?"Микрофон недоступен. Звук не записан.":"Не удалось записать звук";
   if(this==INTERRUPTED||this==SILENCED)return "Запись прервана. Можно сохранить записанную часть.";
   return this==RESUMED?"В записи есть пропуск звука.":"Запись завершена";
  }
 }
 volatile InputState inputState=InputState.CLEAN;
 static boolean keepAudio(long size,int rate,InputState state){
  return size>0&&(state!=InputState.CLEAN||size>=rate*2/4);
 }
 final File file; final Callbacks callbacks; final AudioRecord audio; final int captureRate; private final PcmSpeechRate speechRate;
 final AtomicBoolean running=new AtomicBoolean(false), sendSpeech=new AtomicBoolean(true), paused=new AtomicBoolean(false);
 private ParcelFileDescriptor read, write;
 private final ArrayDeque<byte[]> queue=new ArrayDeque<>();
 private volatile long bytes;
 long recordedMillis(){return bytes*1000/(captureRate*2L);}
 VoiceCapture(File f,Callbacks c)throws IOException {
  file=f;callbacks=c;
  AudioRecord a=null;int rate=0;
  for(int candidate:new int[]{48000,16000}){for(int source:new int[]{MediaRecorder.AudioSource.MIC,MediaRecorder.AudioSource.VOICE_RECOGNITION}){try{int min=AudioRecord.getMinBufferSize(candidate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);if(min<=0)continue;AudioRecord trial=new AudioRecord(source,candidate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,Math.max(min,CHUNK*4*candidate/RATE));if(trial.getState()==AudioRecord.STATE_INITIALIZED){a=trial;rate=candidate;break;}trial.release();}catch(RuntimeException ignored){}}if(a!=null)break;}
  if(a==null)throw new IOException("Mic unavailable");captureRate=rate;speechRate=new PcmSpeechRate(rate);
  ParcelFileDescriptor[] p=null;
  try{p=ParcelFileDescriptor.createPipe();Os.fcntlInt(p[1].getFileDescriptor(),OsConstants.F_SETFL,OsConstants.O_NONBLOCK);}
  catch(Exception e){a.release();if(p!=null){close(p[0]);close(p[1]);}throw new IOException("Speech pipe unavailable",e);}
  audio=a;read=p[0];write=p[1];
 }
 synchronized ParcelFileDescriptor speechInput(){return read;}
 synchronized ParcelFileDescriptor renewSpeech() throws IOException {close(read);close(write);queue.clear();speechRate.reset();ParcelFileDescriptor[] p=ParcelFileDescriptor.createPipe();try{Os.fcntlInt(p[1].getFileDescriptor(),OsConstants.F_SETFL,OsConstants.O_NONBLOCK);}catch(Exception e){close(p[0]);close(p[1]);throw new IOException(e);}read=p[0];write=p[1];sendSpeech.set(true);return read;}
 void start(){if(!running.compareAndSet(false,true))return;new Thread(this::capture,"Notes-VoiceCapture").start();}
 void stop(){if(!running.getAndSet(false))return;new Thread(()->{try{if(audio.getRecordingState()==AudioRecord.RECORDSTATE_RECORDING)audio.stop();}catch(Exception ignored){}},"Notes-VoiceStop").start();}
 void pause(){paused.set(true);try{if(audio.getRecordingState()==AudioRecord.RECORDSTATE_RECORDING)audio.stop();}catch(RuntimeException ignored){}}
 void resume(){paused.set(false);}
 synchronized void disableSpeech(){sendSpeech.set(false);queue.clear();close(write);close(read);}
 void disposeBeforeStart(){running.set(false);sendSpeech.set(false);audio.release();close(read);close(write);file.delete();}
 private static void close(ParcelFileDescriptor p){try{if(p!=null)p.close();}catch(IOException ignored){}}
 private synchronized void unsupported(){if(sendSpeech.getAndSet(false)){queue.clear();callbacks.speechUnavailable();}}
 private synchronized void flushPipe(){
  if(!sendSpeech.get()){queue.clear();return;}
  while(!queue.isEmpty()){
   byte[] b=queue.peek();
   try{int n=Os.write(write.getFileDescriptor(),b,0,b.length);if(n==b.length)queue.remove();else if(n>0){queue.remove();queue.addFirst(Arrays.copyOfRange(b,n,b.length));}else return;}
   catch(ErrnoException e){if(e.errno==OsConstants.EAGAIN||e.errno==OsConstants.EINTR)return;unsupported();return;}
   catch(Exception e){unsupported();return;}
  }
 }
 private void capture(){boolean ok=false;try(RandomAccessFile out=new RandomAccessFile(file,"rw")){
  out.setLength(0);writeHeader(out,0,captureRate);
  byte[] buf=new byte[CHUNK*captureRate/RATE];long lastLevel=0,lastConfig=0;boolean clientSilenced=false;
  while(running.get()&&bytes<512L*1024*1024){
   if(paused.get()){Thread.sleep(30);continue;}
   int n;long now;
   try{
    if(audio.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING){
     if(!running.get()||paused.get())continue;
     audio.startRecording();
    }
    n=audio.read(buf,0,buf.length);
    if(paused.get())continue;
    if(n<0){if(running.get())inputState=InputState.INTERRUPTED;break;}
    n-=n%2;if(n==0)continue;
    now=System.nanoTime();
    if(lastConfig==0||now-lastConfig>=250_000_000L){
     lastConfig=now;
     AudioRecordingConfiguration conf=audio.getActiveRecordingConfiguration();
     clientSilenced=conf!=null&&conf.isClientSilenced();
    }
   }catch(IllegalStateException|SecurityException ex){
    if(running.get())inputState=InputState.INTERRUPTED;
    break; // Finalize the WAV already recorded, even if the mic was revoked.
   }
   if(!clientSilenced){out.write(buf,0,n);bytes+=n;}
   InputState next=inputState.next(clientSilenced);
   if(next!=inputState){
    inputState=next;
    if(clientSilenced)unsupported();
    callbacks.inputChanged(next);
   }
   if(clientSilenced)continue;
   if(now-lastLevel>=100_000_000L){lastLevel=now;long sum=0;for(int i=0;i<n;i+=2){int v=(short)((buf[i]&255)|(buf[i+1]<<8));sum+=(long)v*v;}callbacks.level((float)Math.min(1,Math.sqrt(sum/(double)(n/2))/6000.0));}
   synchronized(this){if(sendSpeech.get()){byte[] speech=speechRate.convert(buf,n);if(speech.length>0)queue.add(speech);flushPipe();if(queue.size()>MAX_QUEUE)unsupported();}}
  }
  // Close the PCM stream to signal the end of segmented recognition.
  long end=System.nanoTime()+750_000_000L;
  while(sendSpeech.get()&&System.nanoTime()<end){synchronized(this){if(queue.isEmpty())break;flushPipe();}Thread.sleep(10);}
  synchronized(this){if(!queue.isEmpty())unsupported();}
  out.seek(0);writeHeader(out,bytes,captureRate);out.getFD().sync();ok=keepAudio(bytes,captureRate,inputState);
 }catch(Exception ignored){}finally{running.set(false);try{audio.stop();}catch(Exception ignored){}audio.release();synchronized(this){close(write);close(read);}callbacks.finished(file,ok);}
 }
 static void writeHeader(RandomAccessFile f,long count)throws IOException{writeHeader(f,count,RATE);}
 static void writeHeader(RandomAccessFile f,long count,int rate)throws IOException{
  f.writeBytes("RIFF");little(f,36+count,4);f.writeBytes("WAVEfmt ");little(f,16,4);little(f,1,2);little(f,1,2);little(f,rate,4);little(f,rate*2,4);little(f,2,2);little(f,16,2);f.writeBytes("data");little(f,count,4);
 }
 static void little(RandomAccessFile out,long n,int len)throws IOException{for(int i=0;i<len;i++)out.write((int)(n>>(8*i))&255);}
}
