package pro.veor.notes;

import android.app.Activity;
import android.content.*;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.XmlResourceParser;
import android.os.*;
import android.widget.Toast;
import java.io.*;
import java.security.*;
import java.util.Locale;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.xmlpull.v1.XmlPullParser;

/** A single short-lived, verified private snapshot. Never hand a changing network file to PackageInstaller. */
final class SpaceInstall {
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final Handler ui=new Handler(Looper.getMainLooper());
    private static final AtomicReference<Request> busy=new AtomicReference<>();
    private static final class Request {
        final Activity screen;
        final int group;
        final SpaceFile original;
        final Object expiryTicket=new Object();
        volatile boolean cancelled;
        volatile int installerId=-1;
        boolean handedToAndroid;
        private Thread working;
        Request(Activity screen,int group,SpaceFile original){
            this.screen=screen;this.group=group;this.original=original;
        }
        synchronized void enter(){working=Thread.currentThread();if(cancelled)working.interrupt();}
        synchronized void leave(){working=null;Thread.interrupted();}
        synchronized void cancel(){
            if(handedToAndroid)return;
            cancelled=true;
            if(working!=null)working.interrupt();
        }
    }
    static boolean single(SpaceFile f){
        return f.size>0&&f.name.toLowerCase(Locale.ROOT).endsWith(".apk");
    }

    static boolean supported(SpaceFile f){
        return single(f)||f.size>0&&f.name.toLowerCase(Locale.ROOT).endsWith(".apks");
    }
    private static String verify(Context c,File file,byte[] expected,boolean single)throws Exception{
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new DigestInputStream(new FileInputStream(file),sha)){
            byte[] buf=new byte[65536];
            while(in.read(buf)>0)SpaceLocal.checkInterrupted();
        }
        if(!MessageDigest.isEqual(expected,sha.digest()))throw new SpaceSplitInstaller.ArchiveException("Пакет изменился или повреждён. Получите файл заново.");
        if(!single)return null;
        PackageManager pm=c.getPackageManager();
        PackageInfo info=SpaceSplitInstaller.signedArchiveInfo(c,file);
        if(info==null||info.applicationInfo==null||info.packageName==null)
            throw new SpaceSplitInstaller.ArchiveException("APK не читается или несовместим с этой версией Android.");
        if(info.applicationInfo.minSdkVersion>Build.VERSION.SDK_INT)
            throw new SpaceSplitInstaller.ArchiveException("APK требует более новую версию Android.");
        if(!SpaceSplitInstaller.hasVerifiedSigner(info))
            throw new SpaceSplitInstaller.ArchiveException("Подпись APK не подтверждена.");
        if(info.splitNames!=null&&info.splitNames.length>0)
            throw new SpaceSplitInstaller.ArchiveException("Нужен полный APK или APKS, а не отдельная часть приложения.");
        info.applicationInfo.sourceDir=info.applicationInfo.publicSourceDir=file.getPath();
        try(XmlResourceParser xml=pm.getResourcesForApplication(info.applicationInfo).getAssets()
                .openXmlResourceParser("AndroidManifest.xml")){
            for(int event=xml.next();event!=XmlPullParser.END_DOCUMENT;event=xml.next()){
                if(event!=XmlPullParser.START_TAG)continue;
                if("uses-split".equals(xml.getName()))throw new SpaceSplitInstaller.ArchiveException("Нужен полный APK или APKS, а не отдельная часть приложения.");
                for(int i=0;i<xml.getAttributeCount();i++){
                    String attr=xml.getAttributeName(i);
                    if(("split".equals(attr)||"requiredSplitTypes".equals(attr))&&!xml.getAttributeValue(i).isEmpty()
                            ||"isSplitRequired".equals(attr)&&xml.getAttributeBooleanValue(i,false))throw new SpaceSplitInstaller.ArchiveException("Нужен полный APK или APKS, а не отдельная часть приложения.");
                }
            }
        }
        return info.packageName;
    }
    private static File folder(Context c){return new File(c.getCacheDir(),"space-install");}
    static void cleanup(Context c){
        Context app=c.getApplicationContext();
        worker.execute(()->{
            File[] files=folder(app).listFiles();
            if(files!=null)for(File f:files)if(f.getName().endsWith(".apk"))f.delete();
        });
    }
    static void cancel(Activity a){
        Request r=busy.get();
        if(r!=null&&r.screen==a)r.cancel();
    }
    private static void expire(Object ticket){
        Request r=busy.get();
        if(r!=null&&r.expiryTicket==ticket)busy.compareAndSet(r,null);
    }
    static void installerFinished(int id){
        Request r=busy.get();
        if(r!=null&&r.installerId==id)busy.compareAndSet(r,null);
    }
    // 0: reject a stale/no-longer-authorized action, 1: show prompt, 2: already handed to Android.
    static int installerPrompt(int id){
        Request r=busy.get();
        if(r==null||r.installerId!=id)return 0;
        if(r.handedToAndroid)return 2;
        Activity a=r.screen;
        if(a.isFinishing()||a.isDestroyed()||!a.hasWindowFocus()||!valid(r,SpaceHub.get(a),r.original))return 0;
        r.handedToAndroid=true;
        return 1;
    }
    private static boolean valid(Request r,SpaceHub hub,SpaceFile f){
        return !r.cancelled&&r.group==hub.session()&&hub.available(f);
    }
    static void start(Activity a,SpaceFile original){
        if(!supported(original)||a.isDestroyed()||a.isFinishing())return;
        if(!SpaceSplitInstaller.canInstall(a)){
            SpaceSplitInstaller.requestPermission(a);
            return;
        }
        Context c=a.getApplicationContext();
        SpaceHub hub=SpaceHub.get(c);
        Request r=new Request(a,hub.session(),original);
        if(!busy.compareAndSet(null,r)){
            Toast.makeText(a,"Пакет уже проверяется",Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(a,"Проверка APK…",Toast.LENGTH_SHORT).show();
        worker.execute(()->{
            File file=null;
            boolean posted=false;
            r.enter();
            try{
                if(!valid(r,hub,original))throw new IOException();
                SpaceFile f=hub.prepare(original);
                if(!valid(r,hub,original))throw new IOException();
                File dir=folder(c);
                if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
                if(dir.getUsableSpace()-64*1024*1024L<f.size)
                    throw new SpaceSplitInstaller.ArchiveException("Недостаточно свободного места для проверки и установки.");
                file=File.createTempFile("verified-", ".apk",dir);
                MessageDigest sha=MessageDigest.getInstance("SHA-256");
                try(InputStream in=new DigestInputStream(f.stream(c),sha);FileOutputStream out=new FileOutputStream(file)){
                    SpaceFiles.copy(in,out,f.size);out.getFD().sync();
                }
                if(!valid(r,hub,original))throw new IOException();
                if(file.length()!=f.size)throw new SpaceSplitInstaller.ArchiveException("Пакет получен не полностью. Получите файл заново.");
                if(!file.setReadOnly())throw new IOException();
                byte[] expected=hub.expectedHash(f);
                if(!MessageDigest.isEqual(expected,sha.digest()))throw new SpaceSplitInstaller.ArchiveException("Пакет изменился или повреждён. Получите файл заново.");
                String name=verify(c,file,expected,single(f));
                SpaceSplitInstaller session=single(f)?SpaceSplitInstaller.stageSingle(c,file,name):
                        SpaceSplitInstaller.stage(c,file);
                posted=ui.post(()->{
                    boolean committed=false;
                    try{
                        if(a.isFinishing()||a.isDestroyed()||!a.hasWindowFocus()||!valid(r,hub,original)){
                            worker.execute(session::close);
                            return;
                        }
                        r.installerId=session.id();
                        committed=session.confirm(a);
                        if(committed){
                            Object ticket=r.expiryTicket;
                            ui.postDelayed(()->expire(ticket),TimeUnit.MINUTES.toMillis(3));
                        }
                    }finally{if(!committed)busy.compareAndSet(r,null);}
                });
                if(!posted)session.close();
            }catch(Exception|OutOfMemoryError failure){
                String reason=failure instanceof SpaceSplitInstaller.ArchiveException?failure.getMessage():
                        "Не удалось подготовить пакет для установки. Проверьте доступ к файлу и повторите попытку.";
                ui.post(()->{
                    if(!r.cancelled&&!a.isFinishing()&&!a.isDestroyed())
                        Toast.makeText(c,reason,Toast.LENGTH_LONG).show();
                });
            }finally{
                if(file!=null)file.delete();
                r.leave();
                if(!posted)busy.compareAndSet(r,null);
            }
        });
    }
}
