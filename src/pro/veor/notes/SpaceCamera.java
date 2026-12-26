package pro.veor.notes;

import android.app.*;
import android.content.Intent;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@SuppressWarnings("deprecation")
public final class SpaceCamera extends EmeraldActivity implements SurfaceHolder.Callback {
    private final ExecutorService decode=Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy=new AtomicBoolean();
    private Camera camera;
    private SurfaceView surface;
    public void onCreate(Bundle b){
        MainActivity.spaceTheme(this);super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        FrameLayout root=new FrameLayout(this);
        surface=new SurfaceView(this);
        root.addView(surface);
        surface.getHolder().addCallback(this);
        TextView hint=new TextView(this);hint.setText("Наведите камеру на QR-код Пространства");hint.setGravity(Gravity.CENTER);
        hint.setTextSize(17);hint.setTextColor(0xffffffff);hint.setBackgroundColor(0xaa000000);hint.setPadding(20,36,20,36);
        root.addView(hint,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));setContentView(root);
    }
    public void surfaceCreated(SurfaceHolder holder){open();}
    public void surfaceDestroyed(SurfaceHolder holder){release();}
    public void surfaceChanged(SurfaceHolder holder,int f,int w,int h){}
    public void onResume(){super.onResume();if(surface.getHolder().getSurface().isValid())open();}
    private void open(){
        if(camera!=null||isFinishing())return;
        try{
            Camera.CameraInfo info=new Camera.CameraInfo();
            int id=0;
            for(int i=0;i<Camera.getNumberOfCameras();i++){
                Camera.getCameraInfo(i,info);
                if(info.facing==Camera.CameraInfo.CAMERA_FACING_BACK){id=i;break;}
            }
            Camera.getCameraInfo(id,info);
            camera=Camera.open(id);
            Camera.Parameters params=camera.getParameters();
            Camera.Size best=params.getPreviewSize();
            for(Camera.Size s:params.getSupportedPreviewSizes())if(Math.abs(s.width-1280)<Math.abs(best.width-1280))best=s;
            params.setPreviewSize(best.width,best.height);
            if(params.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            camera.setParameters(params);
            int w=best.width,h=best.height;
            int angle=getWindowManager().getDefaultDisplay().getRotation()*90;
            int degrees=info.facing==Camera.CameraInfo.CAMERA_FACING_FRONT?
                (720-info.orientation-angle)%360:(info.orientation+360-angle)%360;
            camera.setDisplayOrientation(degrees);
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER);
            int sw=getResources().getDisplayMetrics().widthPixels,sh=getResources().getDisplayMetrics().heightPixels;
            float ratio=degrees%180==0?(float)w/h:(float)h/w;
            lp.width=Math.min(sw,Math.round(sh*ratio));lp.height=Math.round(lp.width/ratio);
            surface.setLayoutParams(lp);
            camera.setPreviewDisplay(surface.getHolder());
            camera.setPreviewCallback((data,c)->{
                if(data==null||decode.isShutdown()||!busy.compareAndSet(false,true))return;
                decode.execute(()->{
                    try{
                        int side=Math.min(w,h);
                        LuminanceSource luma=new PlanarYUVLuminanceSource(data,w,h,(w-side)/2,(h-side)/2,side,side,false);
                        String text=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(luma))).getText();
                        final String result;
                        if(getIntent().getBooleanExtra("cloud-card",false)){
                            if(!text.startsWith(pro.veor.notes.cloudlab.CloudEnrollment.CARD))return;
                            result=text;
                        }else if(SpacePairChannel.isPair(text))result=text;
 else if(text.startsWith(NotesLanInvite.PREFIX))result=NotesLanInvite.parse(text).text();
                        else if(text.startsWith("NOTES1:"))result=new SpaceCode(text.substring(7)).text;
                        else return;
                        runOnUiThread(()->{
                            if(camera!=c||isFinishing())return;
                            setResult(RESULT_OK,new Intent().putExtra("code",result));finish();
                        });
                    }catch(Exception ignored){}finally{busy.set(false);}
                });
            });
            camera.startPreview();
        }catch(Exception e){release();Toast.makeText(this,"Камера недоступна. Откройте QR на этом устройстве.",Toast.LENGTH_LONG).show();finish();}
    }
    private void release(){if(camera!=null){camera.setPreviewCallback(null);camera.release();camera=null;}}
    public void onPause(){release();super.onPause();}
    public void onDestroy(){decode.shutdownNow();super.onDestroy();}
}
