package pro.veor.notes;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import android.view.*;
import android.widget.ImageView;
import java.io.*;
import java.util.function.IntConsumer;

/** Decode only the current page. The Android image decoder also applies EXIF orientation. */
final class SpacePageViewer extends ImageView {
    static final class Result {
        final Bitmap image;
        final int pages;
        final String text;
        Result(Bitmap image,int pages,String text){this.image=image;this.pages=pages;this.text=text;}
    }

    private static double scale(int w,int h,int side)throws IOException{
        if(w<=0||h<=0)throw new IOException("Empty page");
        double pixels=Math.min(8_000_000,Runtime.getRuntime().maxMemory()/32.0);
        return Math.min((double)side/Math.max(w,h),Math.sqrt(pixels/((double)w*h)));
    }

    static Result read(Context c,SpaceFile file,boolean pdf,boolean text,int number)throws IOException{
        return read(c,file,pdf,text,number,false);
    }

    static Result read(Context c,SpaceFile file,boolean pdf,boolean text,int number,boolean boundedTvPhoto)throws IOException{
        if(pdf){
            try(ParcelFileDescriptor fd=SpaceExportProvider.proxy(c,file);
                PdfRenderer renderer=new PdfRenderer(fd);
                PdfRenderer.Page page=renderer.openPage(number)){
                double ratio=scale(page.getWidth(),page.getHeight(),3200);
                Bitmap bitmap=Bitmap.createBitmap(Math.max(1,(int)(ratio*page.getWidth())),
                        Math.max(1,(int)(ratio*page.getHeight())),Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(Color.WHITE);
                page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return new Result(bitmap,renderer.getPageCount(),null);
            }
        }
        if(text){
            try(InputStream in=file.stream(c)){
                String s=SpaceViewerMath.utf8(in,file.size,number);
                int pages=SpaceViewerMath.pageCount(file.size);
                return new Result(null,pages,pages==1&&s.isEmpty()?"Пустой файл":s);
            }
        }
        android.util.DisplayMetrics metrics=c.getResources().getDisplayMetrics();
        int screen=Math.min(4096,Math.max(1080,Math.max(metrics.widthPixels,metrics.heightPixels)*5/4));
        if(file.size<0||android.os.Build.VERSION.SDK_INT<29){
            // API 28 lacks a proxy ImageDecoder source. A document provider may return a stream without a size. It cannot back a seekable proxy.
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inJustDecodeBounds=true;
            try(InputStream in=file.stream(c)){BitmapFactory.decodeStream(in,null,opts);}
            double ratio=scale(opts.outWidth,opts.outHeight,boundedTvPhoto?Math.min(screen,2048):screen);
            if(boundedTvPhoto){
                // One reusable texture for older TV boxes. Account for native decoder and GPU memory too.
                double pixels=Math.min(3_200_000d,Runtime.getRuntime().maxMemory()/48d);
                ratio=Math.min(ratio,Math.sqrt(pixels/((double)opts.outWidth*opts.outHeight)));
            }
            opts.inJustDecodeBounds=false;
            opts.inSampleSize=1;
            while(opts.inSampleSize*ratio<1)opts.inSampleSize*=2;
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            try(InputStream in=file.stream(c)){
                Bitmap preview=BitmapFactory.decodeStream(in,null,opts);
                if(preview==null)throw new IOException("Image unavailable");
                return new Result(preview,0,null);
            }
        }
        ImageDecoder.Source source=ImageDecoder.createSource(
                ()->new AssetFileDescriptor(SpaceExportProvider.proxy(c,file),0,AssetFileDescriptor.UNKNOWN_LENGTH));
        Bitmap bitmap=ImageDecoder.decodeBitmap(source,(decoder,info,src)->{
            int w=info.getSize().getWidth(),h=info.getSize().getHeight();
            double ratio;
            try{ratio=scale(w,h,screen);}catch(IOException empty){throw new IllegalArgumentException(empty);}
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            if(ratio<1)decoder.setTargetSize(Math.max(1,(int)(w*ratio)),Math.max(1,(int)(h*ratio)));
        });
        return new Result(bitmap,0,null);
    }

    private final GestureDetector taps;
    private final ScaleGestureDetector pinch;
    private final Matrix transform=new Matrix();
    private float zoom=1,dx,dy,downX,downY;
    private boolean multi,doubleTap;
    private final IntConsumer turn;
    private final Runnable toggle;
    private final boolean photo;
    private final SpaceRegion region;
    private final SpaceFile file;
    private final int number;
    private final Bitmap rendered;

    SpacePageViewer(Context c,Bitmap bitmap,IntConsumer turn,Runnable toggle,SpaceFile file,boolean photo,int number){
        this(c,bitmap,turn,toggle,file,photo,number,false);
    }

    SpacePageViewer(Context c,Bitmap bitmap,IntConsumer turn,Runnable toggle,SpaceFile file,boolean photo,int number,boolean boundedTvPhoto){
        super(c);
        this.turn=turn;this.toggle=toggle;
        this.file=file;this.photo=photo;this.number=number;this.rendered=bitmap;
        // The legacy TV path still zooms/pans with the same matrix. It must not open a
        // seekable network proxy or launch uncancellable native region decodes on each pan.
        region=photo&&file.size>0&&!boundedTvPhoto?new SpaceRegion(this,file):null;
        setScaleType(ScaleType.MATRIX);
        setImageBitmap(bitmap);
        pinch=new ScaleGestureDetector(c,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector d){
                scaleAt(zoom*d.getScaleFactor(),d.getFocusX(),d.getFocusY());return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        taps=new GestureDetector(c,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){return true;}
            @Override public boolean onScroll(MotionEvent a,MotionEvent b,float x,float y){
                if(!multi&&zoomed())pan(-x,-y);
                return true;
            }
            @Override public boolean onDoubleTap(MotionEvent e){
                doubleTap=true;
                if(isAttachedToWindow())scaleAt(zoomed()?1:2.5f,e.getX(),e.getY());
                return true;
            }
            @Override public boolean onSingleTapConfirmed(MotionEvent e){
                if(!isAttachedToWindow()||multi)return true;
                Matrix inverse=new Matrix();
                if(getDrawable()==null||!transform.invert(inverse)){performClick();return true;}
                float[] position={e.getX(),e.getY()};
                inverse.mapPoints(position);
                Runnable miss=()->{if(isAttachedToWindow())performClick();};
                if(region!=null&&region.tap(position[0],position[1],miss))return true;
                float x=position[0]*rendered.getWidth()/getDrawable().getIntrinsicWidth();
                float y=position[1]*rendered.getHeight()/getDrawable().getIntrinsicHeight();
                if(x>=0&&y>=0&&x<rendered.getWidth()&&y<rendered.getHeight()){
                    SpaceText.tap(SpacePageViewer.this,file,photo,number,rendered,x,y,miss);
                }else performClick();
                return true;
            }
        });
    }
    @Override public boolean performClick(){super.performClick();toggle.run();return true;}
    @Override public boolean onTouchEvent(MotionEvent e){
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            downX=e.getX();downY=e.getY();multi=doubleTap=false;
        }
        if(e.getPointerCount()>1)multi=true;
        pinch.onTouchEvent(e);
        taps.onTouchEvent(e);
        if(!photo&&action==MotionEvent.ACTION_UP&&!manipulating()){
            float x=e.getX()-downX,y=e.getY()-downY;
            int delta=SpaceViewerMath.swipe(x,y,getWidth());
            if(delta!=0)turn.accept(delta);
        }
        return true;
    }
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
        super.onSizeChanged(w,h,oldW,oldH);
        applyTransform();
    }
    boolean zoomed(){return zoom>1.01f;}
    boolean manipulating(){return multi||doubleTap||zoomed();}
    void zoomCenter(){scaleAt(zoomed()?1:2.5f,getWidth()/2f,getHeight()/2f);}
    void pan(float x,float y){dx+=x;dy+=y;applyTransform();}
    private void scaleAt(float target,float x,float y){
        float next=Math.min(8,Math.max(1,target));
        float factor=next/zoom;
        dx=dx*factor+(x-getWidth()/2f)*(1-factor);
        dy=dy*factor+(y-getHeight()/2f)*(1-factor);
        zoom=next;
        applyTransform();
    }
    private void applyTransform(){
        if(getDrawable()==null||getWidth()==0||getHeight()==0)return;
        float w=getDrawable().getIntrinsicWidth(),h=getDrawable().getIntrinsicHeight();
        float s=Math.min(getWidth()/w,getHeight()/h)*zoom;
        float left=(getWidth()-s*w)/2,top=(getHeight()-s*h)/2;
        dx=left>=0?0:Math.max(left,Math.min(-left,dx));
        dy=top>=0?0:Math.max(top,Math.min(-top,dy));
        transform.setScale(s,s);
        transform.postTranslate(left+dx,top+dy);
        setImageMatrix(transform);
        if(region!=null)region.changed();
    }
    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);
        if(region!=null)region.draw(canvas);
    }
    @Override protected void onDetachedFromWindow(){
        if(region!=null)region.close();
        super.onDetachedFromWindow();
    }
}
