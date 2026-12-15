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
import org.xmlpull.v1.XmlPullParser;

/** A single short-lived, verified private snapshot. Never hand a changing network file to PackageInstaller. */
final class SpaceInstall {
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final Handler ui=new Handler(Looper.getMainLooper());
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
        if(!MessageDigest.isEqual(expected,sha.digest()))throw new IOException();
        if(!single)return null;
        PackageManager pm=c.getPackageManager();
        PackageInfo info=pm.getPackageArchiveInfo(file.getPath(),PackageManager.GET_SIGNING_CERTIFICATES);
        if(info==null||info.applicationInfo==null||info.signingInfo==null||
                info.signingInfo.getApkContentsSigners().length==0||
                info.splitNames!=null&&info.splitNames.length>0)throw new IOException();
        info.applicationInfo.sourceDir=info.applicationInfo.publicSourceDir=file.getPath();
        try(XmlResourceParser xml=pm.getResourcesForApplication(info.applicationInfo).getAssets()
                .openXmlResourceParser("AndroidManifest.xml")){
            for(int event=xml.next();event!=XmlPullParser.END_DOCUMENT;event=xml.next()){
                if(event!=XmlPullParser.START_TAG)continue;
                if("uses-split".equals(xml.getName()))throw new IOException();
                for(int i=0;i<xml.getAttributeCount();i++){
                    String attr=xml.getAttributeName(i);
                    if(("split".equals(attr)||"requiredSplitTypes".equals(attr))&&!xml.getAttributeValue(i).isEmpty()
                            ||"isSplitRequired".equals(attr)&&xml.getAttributeBooleanValue(i,false))throw new IOException();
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
    static void start(Activity a,SpaceFile original){
        if(!supported(original)||!SpaceSplitInstaller.ensurePermission(a))return;
        Context c=a.getApplicationContext();
        SpaceHub hub=SpaceHub.get(c);
        String group=hub.code();
        Toast.makeText(a,"Проверка APK…",Toast.LENGTH_SHORT).show();
        worker.execute(()->{
            File file=null;
            try{
                if(!group.equals(hub.code())||!hub.available(original))throw new IOException();
                SpaceFile f=hub.prepare(original);
                File dir=folder(c);
                if(!dir.isDirectory()&&!dir.mkdirs()||dir.getUsableSpace()-64*1024*1024L<f.size)throw new IOException();
                file=File.createTempFile("verified-", ".apk",dir);
                MessageDigest sha=MessageDigest.getInstance("SHA-256");
                try(InputStream in=new DigestInputStream(f.stream(c),sha);FileOutputStream out=new FileOutputStream(file)){
                    SpaceFiles.copy(in,out,f.size);out.getFD().sync();
                }
                if(!file.setReadOnly()||file.length()!=f.size)throw new IOException();
                byte[] expected=hub.expectedHash(f);
                if(!MessageDigest.isEqual(expected,sha.digest()))throw new IOException();
                String name=verify(c,file,expected,single(f));
                SpaceSplitInstaller session=single(f)?SpaceSplitInstaller.stageSingle(c,file,name):
                        SpaceSplitInstaller.stage(c,file);
                ui.post(()->{
                    if(a.isFinishing()||a.isDestroyed()||!a.hasWindowFocus()||
                            !group.equals(hub.code())||!hub.available(original)){
                        worker.execute(session::close);
                        Toast.makeText(c,"Установка отменена. Снова откройте файл.",Toast.LENGTH_SHORT).show();
                        return;
                    }
                    session.confirm(a);
                });
            }catch(Exception|OutOfMemoryError failure){
                String reason=failure instanceof SpaceSplitInstaller.ArchiveException?failure.getMessage():
                        "Не удалось проверить пакет. Проверьте источник, формат и свободное место.";
                ui.post(()->Toast.makeText(c,reason,Toast.LENGTH_LONG).show());
            }finally{
                if(file!=null)file.delete();
            }
        });
    }
}
