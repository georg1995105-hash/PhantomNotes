package pro.veor.notes;
import android.content.Context;
import android.media.*;
import com.k2fsa.sherpa.onnx.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Russian streaming CTC ASR. No audio file and no network transport. */
final class LocalSpeech {
 interface Listener { void ready();void partial(String text);void sentence(String text);void finished(String text);void failure(String message); }
 private final Context context;private final Listener listener;
 private final AtomicBoolean canceled=new AtomicBoolean(false),stop=new AtomicBoolean(false);
 private volatile AudioRecord audio;
 LocalSpeech(Context c,Listener l){context=c.getApplicationContext();listener=l;}
 void start(){new Thread(this::run,"Notes-local-asr").start();}
 void stop(boolean discard){if(discard)canceled.set(true);stop.set(true);AudioRecord a=audio;if(a!=null)try{a.stop();}catch(RuntimeException ignored){}}
 private void run(){OnlineRecognizer r=null;OnlineStream stream=null;String last="";
  try{
   OnlineRecognizerConfig config=new OnlineRecognizerConfig();
   OnlineModelConfig model=config.getModelConfig();model.getToneCtc().setModel("asr/model.onnx");model.setTokens("asr/tokens.txt");model.setNumThreads(2);model.setProvider("cpu");
   config.getFeatConfig().setSampleRate(8000);config.setEnableEndpoint(true);
   r=new OnlineRecognizer(context.getAssets(),config);stream=r.createStream("");
   if(stop.get()){if(!canceled.get())listener.finished("");return;}
   int rate=16000;int min=AudioRecord.getMinBufferSize(rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
   if(min<=0)throw new IllegalStateException("Микрофон недоступен");
   audio=new AudioRecord(MediaRecorder.AudioSource.MIC,rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,Math.max(min,6400));
   if(audio.getState()!=AudioRecord.STATE_INITIALIZED)throw new IllegalStateException("Микрофон недоступен");
   if(stop.get()){if(!canceled.get())listener.finished("");return;}
   audio.startRecording();listener.ready();short[] pcm=new short[1600];
   while(!stop.get()){
    int n=audio.read(pcm,0,pcm.length);if(n<=0){if(stop.get())break;throw new IllegalStateException("Микрофон перестал отвечать");}
    float[] samples=new float[n];for(int i=0;i<n;i++)samples[i]=pcm[i]/32768f;
    stream.acceptWaveform(samples,rate);while(r.isReady(stream))r.decode(stream);
    String text=r.getResult(stream).getText().trim();
    if(!text.equals(last)){last=text;listener.partial(text);}
    if(r.isEndpoint(stream)){if(!text.isEmpty())listener.sentence(text);r.reset(stream);last="";}
   }
   if(!canceled.get()){
    stream.acceptWaveform(new float[4800],rate);stream.inputFinished();while(r.isReady(stream))r.decode(stream);
    listener.finished(r.getResult(stream).getText().trim());
   }
  }catch(Throwable ex){if(!canceled.get())listener.failure("Локальное распознавание недоступно");}
  finally{AudioRecord a=audio;audio=null;if(a!=null){try{a.stop();}catch(RuntimeException ignored){}a.release();}if(stream!=null)stream.release();if(r!=null)r.release();}
 }
}
