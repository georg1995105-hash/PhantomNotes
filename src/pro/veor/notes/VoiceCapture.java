package pro.veor.notes;

import android.media.*;
import android.os.ParcelFileDescriptor;
import android.system.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One microphone, durable WAV and an optional bounded nonblocking speech pipe. */
final class VoiceCapture {
 static final int RATE=16000, CHUNK=3200, MAX_QUEUE=40;
 interface Callbacks {void speechUnavailable(); void level(float level); void finished(File file, boolean ok);}
 final File file; final Callbacks callbacks; final AudioRecord audio;
 final AtomicBoolean running=new AtomicBoolean(false), sendSpeech=new AtomicBoolean(true), paused=new AtomicBoolean(false);
 private ParcelFileDescriptor read, write;
 private final ArrayDeque<byte[]> queue=new ArrayDeque<>();
 private long bytes;
 VoiceCapture(File f,Callbacks c)throws IOException {
  file=f;callbacks=c;
  int min=AudioRecord.getMinBufferSize(RATE,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
  if(min<=0)throw new IOException("PCM unavailable");
  AudioRecord a=new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,RATE,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,Math.max(min,CHUNK*4));
  if(a.getState()!=AudioRecord.STATE_INITIALIZED){a.release();throw new IOException("Mic unavailable");}
  ParcelFileDescriptor[] p=null;
  try{p=ParcelFileDescriptor.createPipe();Os.fcntlInt(p[1].getFileDescriptor(),OsConstants.F_SETFL,OsConstants.O_NONBLOCK);}
  catch(Exception e){a.release();if(p!=null){close(p[0]);close(p[1]);}throw new IOException("Speech pipe unavailable",e);}
  audio=a;read=p[0];write=p[1];
 }
 synchronized ParcelFileDescriptor speechInput(){return read;}
 synchronized ParcelFileDescriptor renewSpeech() throws IOException {close(read);close(write);queue.clear();ParcelFileDescriptor[] p=ParcelFileDescriptor.createPipe();try{Os.fcntlInt(p[1].getFileDescriptor(),OsConstants.F_SETFL,OsConstants.O_NONBLOCK);}catch(Exception e){close(p[0]);close(p[1]);throw new IOException(e);}read=p[0];write=p[1];sendSpeech.set(true);return read;}
 void start(){if(!running.compareAndSet(false,true))return;new Thread(this::capture,"Notes-VoiceCapture").start();}
 void stop(){running.set(false);try{if(audio.getRecordingState()==AudioRecord.RECORDSTATE_RECORDING)audio.stop();}catch(Exception ignored){}}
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
  out.setLength(0);writeHeader(out,0);if(running.get())audio.startRecording();
  byte[] buf=new byte[CHUNK];
  while(running.get()&&bytes<512L*1024*1024){
   if(paused.get()){Thread.sleep(30);continue;}
   if(audio.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING){if(!running.get()||paused.get())continue;audio.startRecording();}
   int n=audio.read(buf,0,buf.length);
   if(paused.get())continue;
   if(n<=0){if(running.get()&&n!=0&&audio.getRecordingState()==AudioRecord.RECORDSTATE_RECORDING)break;continue;}
   n-=n%2;if(n==0)continue;
   AudioRecordingConfiguration conf=audio.getActiveRecordingConfiguration();
   if(conf!=null&&conf.isClientSilenced()){unsupported();continue;}
   out.write(buf,0,n);bytes+=n;
   long sum=0;for(int i=0;i<n;i+=2){int v=(short)((buf[i]&255)|(buf[i+1]<<8));sum+=(long)v*v;}callbacks.level((float)Math.min(1,Math.sqrt(sum/(double)(n/2))/6000.0));
   synchronized(this){if(sendSpeech.get()){queue.add(Arrays.copyOf(buf,n));flushPipe();if(queue.size()>MAX_QUEUE)unsupported();}}
  }
  // Close the PCM stream to signal the end of segmented recognition.
  long end=System.nanoTime()+750_000_000L;
  while(sendSpeech.get()&&System.nanoTime()<end){synchronized(this){if(queue.isEmpty())break;flushPipe();}Thread.sleep(10);}
  synchronized(this){if(!queue.isEmpty())unsupported();}
  out.seek(0);writeHeader(out,bytes);out.getFD().sync();ok=bytes>=RATE*2/4;
 }catch(Exception ignored){}finally{running.set(false);try{audio.stop();}catch(Exception ignored){}audio.release();synchronized(this){close(write);close(read);}callbacks.finished(file,ok);}
 }
 static void writeHeader(RandomAccessFile f,long count)throws IOException{
  f.writeBytes("RIFF");little(f,36+count,4);f.writeBytes("WAVEfmt ");little(f,16,4);little(f,1,2);little(f,1,2);little(f,RATE,4);little(f,RATE*2,4);little(f,2,2);little(f,16,2);f.writeBytes("data");little(f,count,4);
 }
 static void little(RandomAccessFile out,long n,int len)throws IOException{for(int i=0;i<len;i++)out.write((int)(n>>(8*i))&255);}
}
