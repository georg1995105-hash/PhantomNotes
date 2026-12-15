package pro.veor.notes;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.graphics.pdf.content.PdfPageTextContent;
import android.graphics.pdf.models.selection.PageSelection;
import android.graphics.pdf.models.selection.SelectionBoundary;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PersistableBundle;
import android.widget.ImageView;
import android.widget.Toast;

import com.googlecode.tesseract.android.ResultIterator;
import com.googlecode.tesseract.android.TessBaseAPI;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Recognise only the tapped word. Never index the user's library or upload a page. */
final class SpaceText {
    private static final ScheduledThreadPoolExecutor WORK=new ScheduledThreadPoolExecutor(1,r->{
        Thread t=new Thread(r,"Space word");
        t.setPriority(Thread.NORM_PRIORITY-1);
        return t;
    });
    static { WORK.setRemoveOnCancelPolicy(true); }
    private static int generation;
    private static Future<?> pending;
    // Access only on WORK: Tesseract and its iterator must never run concurrently.
    private static TessBaseAPI engine;
    private static Future<?> release;

    /** Map the tap back onto the exact visible source tile, including mirrored EXIF. */
    static boolean detail(ImageView view,SpaceFile file,Bitmap tile,Matrix tileToBase,
                          float drawableX,float drawableY,Runnable noText){
        if(tile==null||tile.isRecycled()||tileToBase==null)return false;
        Matrix inverse=new Matrix();
        if(!tileToBase.invert(inverse))return false;
        float[] p={drawableX,drawableY};
        inverse.mapPoints(p);
        if(!(p[0]>=0&&p[0]<tile.getWidth()&&p[1]>=0&&p[1]<tile.getHeight()))return false;
        float[] transform=new float[9];
        tileToBase.getValues(transform);
        float[] upright=orientation(transform,tile.getWidth(),tile.getHeight());
        if(upright==null)return false;
        tap(view,file,true,0,tile,p[0],p[1],noText,upright);
        return true;
    }

    /** Normalise just orientation; remove downsampling, translation and on-screen scaling. */
    static float[] orientation(float[] m,int w,int h){
        float a=Math.signum(m[0]),b=Math.signum(m[1]),d=Math.signum(m[3]),e=Math.signum(m[4]);
        if(Math.abs(a)+Math.abs(b)!=1||Math.abs(d)+Math.abs(e)!=1||Math.abs(a*e-b*d)!=1)return null;
        return new float[]{a,b,a<0?w:b<0?h:0,d,e,d<0?w:e<0?h:0,0,0,1};
    }

    static void tap(ImageView view,SpaceFile file,boolean photo,int pageIndex,
                    Bitmap page,float x,float y,Runnable noText){
        tap(view,file,photo,pageIndex,page,x,y,noText,null);
    }

    private static void tap(ImageView view,SpaceFile file,boolean photo,int pageIndex,
                            Bitmap page,float x,float y,Runnable noText,float[] upright){
        final int request=++generation;
        if(pending!=null)pending.cancel(true);
        if(page==null||page.isRecycled()||!(x>=0&&y>=0&&x<page.getWidth()&&y<page.getHeight())){
            noText.run();return;
        }
        Context app=view.getContext().getApplicationContext();
        Handler main=new Handler(Looper.getMainLooper());
        pending=WORK.submit(()->{
            String word=null;
            try{
                if(!photo&&Build.VERSION.SDK_INT>=35){
                    try{ word=NativePdf.word(app,file,pageIndex,x/page.getWidth(),y/page.getHeight()); }
                    catch(IOException|RuntimeException noLayer){ /* image fallback */ }
                }
                if(word==null&&!Thread.currentThread().isInterrupted())word=recognise(app,page,x,y,upright);
            }catch(IOException|RuntimeException|LinkageError|OutOfMemoryError unavailable){
                // If OCR isn't available the original viewer still handles a normal tap.
            }
            if(Thread.currentThread().isInterrupted())return;
            final String result=word;
            main.post(()->{
                if(generation!=request||!view.isAttachedToWindow()||!view.isShown()||!view.hasWindowFocus())return;
                if(result==null||result.isEmpty()){noText.run();return;}
                try{
                    ClipboardManager clipboard=app.getSystemService(ClipboardManager.class);
                    ClipData data=ClipData.newPlainText("Текст",result);
                    PersistableBundle extras=new PersistableBundle();
                    extras.putBoolean("android.content.extra.IS_SENSITIVE",true);
                    data.getDescription().setExtras(extras);
                    clipboard.setPrimaryClip(data);
                    if(Build.VERSION.SDK_INT<33)Toast.makeText(app,"Скопировано",Toast.LENGTH_SHORT).show();
                }catch(RuntimeException denied){
                    Toast.makeText(app,"Не удалось скопировать текст",Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    /** Keep API 35 PDF symbols outside the classes loaded by older Android versions. */
    private static final class NativePdf {
        static String word(Context c,SpaceFile file,int at,float u,float v)throws IOException{
            try(ParcelFileDescriptor fd=SpaceExportProvider.proxy(c,file);
                PdfRenderer renderer=new PdfRenderer(fd);
                PdfRenderer.Page page=renderer.openPage(at)){
                Point p=new Point(Math.min(page.getWidth()-1,Math.round(u*page.getWidth())),
                                  Math.min(page.getHeight()-1,Math.round(v*page.getHeight())));
                SelectionBoundary hit=new SelectionBoundary(p);
                PageSelection selection=page.selectContent(hit,hit);
                if(selection==null)return null;
                for(PdfPageTextContent part:selection.getSelectedTextContents()){
                    boolean inside=false;
                    for(RectF box:part.getBounds())if(box.contains(p.x,p.y))inside=true;
                    String s=part.getText().trim();
                    if(inside&&!s.isEmpty()&&s.length()<=2048)return s;
                }
                return null;
            }
        }
    }

    private static String recognise(Context c,Bitmap page,float x,float y,float[] upright)throws IOException{
        int width=page.getWidth(),height=page.getHeight();
        // Empty margins never need native models. Read only a small patch around the tap.
        int radius=Math.max(24,Math.min(96,Math.max(width,height)/20));
        int left=Math.max(0,(int)x-radius),top=Math.max(0,(int)y-radius);
        int w=Math.min(width,(int)x+radius)-left,h=Math.min(height,(int)y+radius)-top;
        int[] pixels=new int[w*h];
        page.getPixels(pixels,0,w,left,top,w,h);
        if(!contrast(pixels))return null;
        Matrix toCrop=new Matrix();
        if(upright!=null){
            toCrop.setValues(upright);
            float[] point={x,y};
            toCrop.mapPoints(point);
            x=point[0];y=point[1];
            if(upright[0]==0){int swap=width;width=height;height=swap;}
        }
        // Bound the recognition region independently of the size of the original photo.
        float scale=Math.min(2f,Math.min(1_920f/width,Math.max(1f,1_100f/width)));
        int band=Math.min(height,Math.max(1,Math.round(520/scale)));
        int start=Math.max(0,Math.min(height-band,Math.round(y)-band/2));
        int bw=Math.max(1,Math.round(width*scale)),bh=Math.max(1,Math.round(band*scale));
        Bitmap crop=Bitmap.createBitmap(bw,bh,Bitmap.Config.ARGB_8888);
        try{
            Canvas canvas=new Canvas(crop);
            canvas.drawColor(Color.WHITE);
            // Rotate and sample directly into the small band, never a second full frame.
            toCrop.postTranslate(0,-start);
            toCrop.postScale((float)bw/width,(float)bh/band);
            canvas.drawBitmap(page,toCrop,new Paint(Paint.FILTER_BITMAP_FLAG));
            if(Thread.currentThread().isInterrupted())return null;
            TessBaseAPI api=prepare(c);
            if(Thread.currentThread().isInterrupted())return null;
            try{
                api.setImage(crop);
                api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT);
                String all=api.getUTF8Text();
                if(all==null||all.trim().isEmpty()||Thread.currentThread().isInterrupted())return null;
                ResultIterator it=api.getResultIterator();
                if(it==null)return null;
                int level=TessBaseAPI.PageIteratorLevel.RIL_WORD;
                try{
                    it.begin();
                    do{
                        int[] box=it.getBoundingBox(level);
                        if(hit(box,x*bw/width,(y-start)*bh/band,it.confidence(level))){
                            String word=it.getUTF8Text(level);
                            if(word!=null&&!word.trim().isEmpty()&&word.length()<=2048)return word.trim();
                        }
                    }while(it.next(level));
                }finally{it.delete();}
                return null;
            }finally{api.clear();}
        }finally{crop.recycle();}
    }

    static boolean hit(int[] box,float x,float y,float confidence){
        return box!=null&&box.length==4&&confidence>=65f&&x>=box[0]&&x<box[2]&&y>=box[1]&&y<box[3];
    }
    static boolean contrast(int[] pixels){
        int low=255,high=0;
        for(int p:pixels){
            int l=((p>>16&255)*77+(p>>8&255)*150+(p&255)*29)>>8;
            low=Math.min(low,l);high=Math.max(high,l);
            if(high-low>=28)return true;
        }
        return false;
    }

    private static TessBaseAPI prepare(Context c)throws IOException{
        if(release!=null)release.cancel(false);
        if(engine==null){
            File root=new File(c.getNoBackupFilesDir(),"space-ocr-fast-410");
            File dir=new File(root,"tessdata");
            if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
            install(c,dir,"rus.traineddata","e16e5e036cce1d9ec2b00063cf8b54472625b9e14d893a169e2b0dedeb4df225");
            install(c,dir,"eng.traineddata","7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2");
            TessBaseAPI api=new TessBaseAPI();
            boolean ok=false;
            try{
                ok=api.init(root.getAbsolutePath(),"rus+eng",TessBaseAPI.OEM_LSTM_ONLY);
                if(!ok)throw new IOException();
                engine=api;
            }finally{if(!ok)api.recycle();}
        }
        release=WORK.schedule(()->{engine.recycle();engine=null;},30,TimeUnit.SECONDS);
        return engine;
    }

    private static void install(Context c,File dir,String name,String expected)throws IOException{
        File dest=new File(dir,name),tmp=new File(dir,name+".part");
        if(dest.isFile()&&verified(dest,expected))return;
        try{
            try(InputStream in=c.getAssets().open("tessdata/"+name);
                FileOutputStream out=new FileOutputStream(tmp)){
                byte[] buf=new byte[64*1024];
                int n;
                while((n=in.read(buf))!=-1)out.write(buf,0,n);
                out.getFD().sync();
            }
            if(!verified(tmp,expected)||!tmp.renameTo(dest))throw new IOException();
        }finally{tmp.delete();}
    }

    private static boolean verified(File file,String expected)throws IOException{
        try(InputStream in=new java.io.FileInputStream(file)){
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            byte[] buf=new byte[64*1024];
            int n;
            while((n=in.read(buf))!=-1)digest.update(buf,0,n);
            return expected.equals(UpdatePolicy.hex(digest.digest()));
        }catch(java.security.NoSuchAlgorithmException e){throw new IOException(e);}
    }
}
