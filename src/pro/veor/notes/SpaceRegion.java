package pro.veor.notes;

import android.content.Context;
import android.graphics.*;
import android.media.ExifInterface;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.util.concurrent.*;

/** Only the visible part of a large original is decoded for zoom. Source coordinates
 * are mapped through EXIF before the same display matrix as the base bitmap. */
final class SpaceRegion {
    // Region decoders keep a compressed source, not a decoded full frame.
    // Serial access lets us reuse a single decoder while panning instead of refetching a remote image.
    private static final ExecutorService readers=Executors.newSingleThreadExecutor();
    private BitmapRegionDecoder decoder;
    private ParcelFileDescriptor fd;
    private int orientation;
    private boolean unsupported;
    private final SpacePageViewer view;
    private final SpaceFile file;
    private Future<?> task;
    private volatile int generation;
    private Bitmap detail;
    private Matrix tileToBase;
    private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Runnable load=this::request;

    SpaceRegion(SpacePageViewer view,SpaceFile file){
        this.view=view;this.file=file;
    }
    void changed(){
        generation++;
        view.removeCallbacks(load);
        if(task!=null){task.cancel(true);task=null;}
        if(!view.zoomed()){
            detail=null;tileToBase=null;
            readers.execute(this::releaseSource);
            return;
        }
        view.postDelayed(load,75);
    }
    void close(){
        generation++;
        view.removeCallbacks(load);
        if(task!=null)task.cancel(true);
        detail=null;tileToBase=null;
        readers.execute(this::releaseSource);
    }
    private void releaseSource(){
        if(decoder!=null){decoder.recycle();decoder=null;}
        if(fd!=null)try{fd.close();}catch(IOException ignored){}
        fd=null;
    }
    boolean tap(float x,float y,Runnable miss){
        return view.zoomed()&&SpaceText.detail(view,file,detail,tileToBase,x,y,miss);
    }
    void draw(Canvas canvas){
        if(detail==null||tileToBase==null||!view.zoomed())return;
        int saved=canvas.save();
        canvas.concat(view.getImageMatrix());
        canvas.drawBitmap(detail,tileToBase,paint);
        canvas.restoreToCount(saved);
    }
    private void request(){
        if(view.getDrawable()==null||!view.isAttachedToWindow()||!view.zoomed())return;
        int token=generation;
        int dw=view.getDrawable().getIntrinsicWidth(),dh=view.getDrawable().getIntrinsicHeight();
        Matrix display=new Matrix(view.getImageMatrix());
        RectF frame=new RectF(0,0,view.getWidth(),view.getHeight());
        Context app=view.getContext().getApplicationContext();
        task=readers.submit(()->{
            try{
                if(token!=generation||!SpaceHub.get(app).available(file))return;
                if(unsupported)return;
                if(decoder==null){
                    try(InputStream stream=file.stream(app)){
                        orientation=new ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION,1);
                    }
                    if(token!=generation)return;
                    fd=SpaceExportProvider.proxy(app,file);
                    decoder=BitmapRegionDecoder.newInstance(fd.getFileDescriptor(),false);
                    if(decoder==null){unsupported=true;releaseSource();return;}
                }
                if(token!=generation)return;
                final int exif=orientation;
                int w=decoder.getWidth(),h=decoder.getHeight();
                boolean rotated=exif>=5&&exif<=8;
                int ow=rotated?h:w,oh=rotated?w:h;
                if(ow<=dw&&oh<=dh||Math.abs((double)ow*dh/(oh*(double)dw)-1)>.02){
                    unsupported=true;releaseSource();return;
                }
                Matrix sourceToBase=orientation(w,h,exif);
                sourceToBase.postScale((float)dw/ow,(float)dh/oh);
                Matrix projection=new Matrix(sourceToBase),inverse=new Matrix();
                projection.postConcat(display);
                if(!projection.invert(inverse))return;
                inverse.mapRect(frame);
                Rect region=new Rect();
                frame.roundOut(region);
                if(!region.intersect(0,0,w,h)||region.isEmpty()||token!=generation)return;
                BitmapFactory.Options opts=new BitmapFactory.Options();
                opts.inSampleSize=1;
                long budget=Math.min(3_200_000L,Runtime.getRuntime().maxMemory()/48);
                while((long)Math.ceil((double)region.width()/opts.inSampleSize)*
                       (long)Math.ceil((double)region.height()/opts.inSampleSize)>budget)opts.inSampleSize*=2;
                Bitmap tile=decoder.decodeRegion(region,opts);
                if(tile==null||token!=generation||!SpaceHub.get(app).available(file))return;
                Matrix map=new Matrix();
                map.setRectToRect(new RectF(0,0,tile.getWidth(),tile.getHeight()),new RectF(region),Matrix.ScaleToFit.FILL);
                map.postConcat(sourceToBase);
                view.post(()->{
                    if(token==generation&&view.isAttachedToWindow()&&SpaceHub.get(app).available(file)){
                        detail=tile;tileToBase=map;view.invalidate();
                    }
                });
            }catch(IOException|RuntimeException|OutOfMemoryError failure){
                releaseSource();
                if(token==generation)unsupported=true;
                // Unsupported regional codecs keep the sampled, correctly oriented base.
            }
        });
    }
    static Matrix orientation(int w,int h,int code){
        Matrix m=new Matrix();
        switch(code){
            case 2:m.setValues(new float[]{-1,0,w,0,1,0,0,0,1});break;
            case 3:m.setValues(new float[]{-1,0,w,0,-1,h,0,0,1});break;
            case 4:m.setValues(new float[]{1,0,0,0,-1,h,0,0,1});break;
            case 5:m.setValues(new float[]{0,1,0,1,0,0,0,0,1});break;
            case 6:m.setValues(new float[]{0,-1,h,1,0,0,0,0,1});break;
            case 7:m.setValues(new float[]{0,-1,h,-1,0,w,0,0,1});break;
            case 8:m.setValues(new float[]{0,1,0,-1,0,w,0,0,1});break;
        }
        return m;
    }
}
