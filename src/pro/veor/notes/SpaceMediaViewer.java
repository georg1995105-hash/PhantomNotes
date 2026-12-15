package pro.veor.notes;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.*;
import android.os.Handler;
import android.os.Looper;
import android.view.*;
import android.widget.FrameLayout;
import java.io.IOException;

/** All MediaPlayer calls, including release and status queries, run on the same worker looper. */
final class SpaceMediaViewer implements TextureView.SurfaceTextureListener {
    private final Context app;
    private final FrameLayout stage;
    private final SpaceViewer viewer;
    private final SpaceFile file;
    private final Handler worker;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final TextureView screen;
    private final AudioManager audio;
    private final AudioFocusRequest focus;
    private volatile boolean closed,pauseRequested;
    private MediaPlayer media;
    private volatile MediaDataSource source;
    private boolean prepared,started,fast,ended;
    private int duration,seekTarget=-1;
    // UI thread only
    boolean playing;
    private boolean held,multi,doubleTap,firstFrame;
    private int width,height;
    private float downX,downY;

    SpaceMediaViewer(Context context,FrameLayout stage,SpaceFile file,boolean video,SpaceViewer viewer,Looper playback){
        this.app=context.getApplicationContext();this.stage=stage;this.file=file;this.viewer=viewer;
        worker=new Handler(playback);
        audio=app.getSystemService(AudioManager.class);
        focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                .setOnAudioFocusChangeListener(change->{if(change<0)pause();},worker).build();
        gestures(context);
        if(video){
            screen=new TextureView(context);
            screen.setOpaque(false);
            screen.setSurfaceTextureListener(this);
            stage.addView(screen,new FrameLayout.LayoutParams(-1,-1));
        }else{
            screen=null;
            worker.post(()->prepare(null));
        }
    }

    private void prepare(Surface surface){
        if(closed){if(surface!=null)surface.release();return;}
        try{
            source=file.source(app);
            if(closed)return;
            media=new MediaPlayer();
            media.setAudioAttributes(focus.getAudioAttributes());
            media.setOnErrorListener((p,what,extra)->{fail();return true;});
            media.setOnPreparedListener(p->guard(()->{
                if(screen!=null&&p.getVideoWidth()<=0){
                    boolean found=false;
                    for(MediaPlayer.TrackInfo track:p.getTrackInfo()){
                        if(track.getTrackType()==MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO){found=true;break;}
                    }
                    if(!found){fail();return;}
                }
                duration=p.getDuration();
                prepared=true;
                if(!pauseRequested)start();
                update();
            }));
            media.setOnVideoSizeChangedListener((p,w,h)->{
                if(w>0&&h>0)ui.post(()->{if(!closed){width=w;height=h;resize();}});
            });
            media.setOnCompletionListener(p->guard(()->{
                started=false; ended=true; seekTarget=-1;
                if(fast)hint(null,false);
                audio.abandonAudioFocusRequest(focus);
                update();
            }));
            media.setOnSeekCompleteListener(p->guard(()->{seekTarget=-1;update();}));
            media.setOnInfoListener((p,what,extra)->{
                if(what==MediaPlayer.MEDIA_INFO_VIDEO_NOT_PLAYING||what==MediaPlayer.MEDIA_INFO_AUDIO_NOT_PLAYING)fail();
                else if(what==MediaPlayer.MEDIA_INFO_BUFFERING_START||what==MediaPlayer.MEDIA_INFO_BUFFERING_END)
                    ui.post(()->viewer.buffering(this,what==MediaPlayer.MEDIA_INFO_BUFFERING_START));
                return true;
            });
            if(surface!=null)media.setSurface(surface);
            media.setDataSource(source);
            if(!closed)media.prepareAsync();
        }catch(IOException|RuntimeException e){fail();}
        finally{if(surface!=null)surface.release();}
    }

    private void guard(Runnable action){
        if(closed)return;
        try{action.run();}catch(RuntimeException e){fail();}
    }
    private void fail(){
        if(!closed)ui.post(()->viewer.failed(this));
    }
    private void hint(String s,boolean hold){
        if(!closed)ui.post(()->viewer.hint(this,s,hold));
    }
    private void run(Runnable task){
        if(!closed)worker.post(()->guard(()->{if(prepared)task.run();}));
    }
    private void start(){
        if(audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED){
            hint("Звук занят другим приложением",false);return;
        }
        if(ended){media.seekTo(0);ended=false;}
        media.start();
        started=true;
        if(fast)speed(false);
    }
    private void stopPlaying(){
        if(started){
            if(fast)speed(false);
            media.pause();started=false;
        }
        audio.abandonAudioFocusRequest(focus);
        update();
    }
    void toggle(){
        pauseRequested=false;
        run(()->{if(started)stopPlaying();else{start();update();}});
    }
    void pause(){
        pauseRequested=true;
        run(this::stopPlaying);
    }
    private final Runnable tick=()->guard(this::update);
    private void update(){
        worker.removeCallbacks(tick);
        int pos=seekTarget>=0?seekTarget:ended&&duration>0?duration:media.getCurrentPosition();
        boolean running=started;
        ui.post(()->{if(!closed)viewer.progress(this,pos,duration,running);});
        if(started&&!closed)worker.postDelayed(tick,400);
    }
    void seek(int position){run(()->seekOnWorker(position));}
    void skip(int sign){
        run(()->{
            if(duration<=0)return;
            int pos=seekTarget>=0?seekTarget:media.getCurrentPosition();
            seekOnWorker((long)pos+sign*10_000L);
            hint(sign>0?"+10 с":"−10 с",false);
        });
    }
    private void seekOnWorker(long position){
        if(duration<=0)return;
        ended=false;
        seekTarget=SpaceViewerMath.seek(position,duration);
        media.seekTo(seekTarget,MediaPlayer.SEEK_CLOSEST);
        update();
    }
    private void speed(boolean enable){
        if(!started||fast==enable)return;
        try{
            media.setPlaybackParams(media.getPlaybackParams().setSpeed(enable?2f:1f));
            fast=enable;
            hint(enable?"2×":null,enable);
        }catch(RuntimeException unavailable){
            if(!enable){fail();return;}
            hint("Ускорение недоступно",false);
        }
    }
    private void gestures(Context c){
        GestureDetector detector=new GestureDetector(c,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){return true;}
            @Override public boolean onSingleTapConfirmed(MotionEvent e){
                if(!closed&&!held&&!multi)viewer.tap();
                return true;
            }
            @Override public boolean onDoubleTap(MotionEvent e){
                if(closed)return true;
                doubleTap=true;
                if(e.getX()<stage.getWidth()*.35f)skip(-1);
                else if(e.getX()>stage.getWidth()*.65f)skip(1);
                else toggle();
                return true;
            }
            @Override public void onLongPress(MotionEvent e){
                if(!closed&&playing&&!multi&&e.getX()<stage.getWidth()/2f){
                    held=true;
                    run(()->speed(true));
                }
            }
        });
        stage.setOnTouchListener((v,e)->{
            int action=e.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){
                downX=e.getX();downY=e.getY();multi=held=doubleTap=false;
            }
            if(e.getPointerCount()>1)multi=true;
            detector.onTouchEvent(e);
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL||multi){
                if(held)run(()->speed(false));
                else if(screen==null&&action==MotionEvent.ACTION_UP&&!multi&&!doubleTap){
                    float x=e.getX()-downX,y=e.getY()-downY;
                    int delta=SpaceViewerMath.swipe(x,y,v.getWidth());
                    if(delta!=0)viewer.swipe(delta);
                }
            }
            return true;
        });
    }

    boolean controllingPlayback(){return held||doubleTap||multi;}

    private void resize(){
        if(screen==null||width<=0||height<=0)return;
        int w=screen.getWidth(),h=screen.getHeight();
        if(w<=0||h<=0)return;
        float ratio=Math.min((float)w/width,(float)h/height);
        Matrix matrix=new Matrix();
        matrix.setScale(ratio*width/w,ratio*height/h,w/2f,h/2f);
        screen.setTransform(matrix);
    }
    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture,int w,int h){
        if(closed)return;
        Surface surface=new Surface(texture);
        worker.post(()->{
            if(media==null)prepare(surface);
            else try{guard(()->media.setSurface(surface));}finally{surface.release();}
        });
    }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture){
        if(!closed)worker.post(()->guard(()->{if(media!=null)media.setSurface(null);}));
        return true;
    }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s,int w,int h){resize();}
    @Override public void onSurfaceTextureUpdated(SurfaceTexture s){
        if(!closed&&!firstFrame){
            firstFrame=true;
            viewer.buffering(this,false);
        }
    }
    void close(){
        if(closed)return;
        closed=true;
        // SpaceFile.source.close() only marks the source closed. Cancel further reads
        // immediately, even while the worker is preparing or waiting for the codec.
        MediaDataSource active=source;
        if(active!=null)try{active.close();}catch(IOException|RuntimeException ignored){}
        ui.removeCallbacksAndMessages(null);
        worker.removeCallbacks(tick);
        stage.setOnTouchListener(null);
        if(screen!=null)screen.setSurfaceTextureListener(null);
        worker.post(()->{
            try{if(media!=null)media.release();}catch(RuntimeException ignored){}
            try{audio.abandonAudioFocusRequest(focus);}catch(RuntimeException ignored){}
            try{if(source!=null)source.close();}catch(IOException|RuntimeException ignored){}
            source=null;media=null;
        });
    }
}
