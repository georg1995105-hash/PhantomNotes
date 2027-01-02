package pro.veor.notes;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Stages a single APK or a flat set of base + splits. Only Android can approve and install it. */
public final class SpaceSplitInstaller implements AutoCloseable {
    private static final long MAX_BYTES=2L*1024*1024*1024;
    private static final int MAX_SPLITS=128;
    private static final String ACTION="pro.veor.notes.space.SPLIT_INSTALL_STATUS";
    private final PackageInstaller installer;
    private final int id;
    private boolean committed,closed;
    private SpaceSplitInstaller(PackageInstaller i,int sessionId){installer=i;id=sessionId;}

    static final class ArchiveException extends IOException {
        ArchiveException(String message){super(message);}
    }

    /** This must run on a worker; archive has already been materialized and hash verified. */
    static SpaceSplitInstaller stage(Context context,File archive)throws IOException{
        PackageInstaller installer=context.getPackageManager().getPackageInstaller();
        try(ZipFile zip=new ZipFile(archive)){
            List<ZipEntry> entries=entries(zip);
            ZipEntry base=entries.get(0);
            String packageName=inspectBase(context,zip,base);
            long total=0;
            for(ZipEntry e:entries)total+=e.getSize();
            int id=installer.createSession(params(packageName,total));
            SpaceSplitInstaller staged=new SpaceSplitInstaller(installer,id);
            boolean ready=false;
            try(PackageInstaller.Session session=installer.openSession(id)){
                for(ZipEntry e:entries){
                    try(OutputStream out=session.openWrite(e.getName(),0,e.getSize())){
                        copy(zip,e,out);
                        session.fsync(out);
                    }
                }
                ready=true;
            }finally{
                if(!ready)staged.close();
            }
            return staged;
        }catch(java.util.zip.ZipException e){
            throw new ArchiveException("Не удалось прочитать архив APKS.");
        }
    }

    static SpaceSplitInstaller stageSingle(Context context,File apk,String packageName)throws IOException{
        long size=apk.length();
        if(size<=0||size>MAX_BYTES)throw new ArchiveException("APK пустой или слишком большой.");
        PackageInstaller installer=context.getPackageManager().getPackageInstaller();
        int id=installer.createSession(params(packageName,size));
        SpaceSplitInstaller staged=new SpaceSplitInstaller(installer,id);
        boolean ready=false;
        try(PackageInstaller.Session session=installer.openSession(id)){
            try(InputStream in=new FileInputStream(apk);OutputStream out=session.openWrite("base.apk",0,size)){
                byte[] buffer=new byte[128*1024];
                long whole=0;
                for(int n;(n=in.read(buffer))>=0;){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    if(n==0||n>size-whole)throw new IOException("APK length changed");
                    out.write(buffer,0,n);
                    whole+=n;
                }
                if(whole!=size)throw new IOException("Incomplete APK");
                session.fsync(out);
            }
            ready=true;
        }finally{
            if(!ready)staged.close();
        }
        return staged;
    }

    private static PackageInstaller.SessionParams params(String packageName,long size){
        PackageInstaller.SessionParams params=
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(packageName);
        params.setSize(size);
        if(Build.VERSION.SDK_INT>=31){
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        }
        if(Build.VERSION.SDK_INT>=33)params.setPackageSource(PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE);
        return params;
    }

    private static List<ZipEntry> entries(ZipFile zip)throws ArchiveException{
        List<ZipEntry> result=new ArrayList<>();
        Set<String> names=new HashSet<>();
        long size=0;
        int scanned=0;
        ZipEntry base=null;
        Enumeration<? extends ZipEntry> all=zip.entries();
        while(all.hasMoreElements()){
            ZipEntry e=all.nextElement();
            if(++scanned>1024)throw new ArchiveException("Слишком много файлов в архиве APKS.");
            String name=e.getName(),lower=name.toLowerCase(Locale.ROOT);
            if(lower.equals("toc.pb")||lower.endsWith("/toc.pb"))
                throw new ArchiveException("В архиве несколько вариантов для устройств. Нужен APK или APKS с одним набором.");
            if(e.isDirectory()||!lower.endsWith(".apk"))continue;
            if(!name.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,150}\\.apk")
                    ||!names.add(lower)||result.size()>=MAX_SPLITS)
                throw new ArchiveException("APKS должен содержать один набор APK без вложенных папок.");
            if(e.getSize()<=0||e.getSize()>MAX_BYTES-size||e.getCrc()<0)
                throw new ArchiveException("Неверный или слишком большой файл в APKS.");
            size+=e.getSize();
            if(name.equals("base.apk"))base=e;
            result.add(e);
        }
        if(base==null)throw new ArchiveException("В APKS нет основного файла base.apk.");
        result.remove(base);
        result.add(0,base);
        return result;
    }

    // AOSP PackageManager.getPackageArchiveInfo gates certificate collection on
    // GET_SIGNATURES in android-9.0.0_r61, android-10.0.0_r47 and android-13.0.0_r1.
    // Early and patched Android 13 share SDK 33. Require SigningInfo on all builds.
    @SuppressWarnings("deprecation")
    static int archiveFlags(int sdk){
        return PackageManager.GET_SIGNING_CERTIFICATES|
                (sdk==28||sdk==29||sdk==33?PackageManager.GET_SIGNATURES:0);
    }
    static PackageInfo signedArchiveInfo(Context c,File apk){
        return c.getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(),
                archiveFlags(Build.VERSION.SDK_INT));
    }
    static boolean hasVerifiedSigner(PackageInfo info){
        if(info==null||info.signingInfo==null)return false;
        android.content.pm.Signature[] signers=info.signingInfo.getApkContentsSigners();
        return signers!=null&&signers.length>0;
    }
    private static String inspectBase(Context c,ZipFile zip,ZipEntry base)throws IOException{
        File file=File.createTempFile("validate-base-", ".apk",c.getCacheDir());
        try{
            try(OutputStream out=new FileOutputStream(file)){copy(zip,base,out);}
            PackageInfo info=signedArchiveInfo(c,file);
            if(info==null||info.packageName==null||info.applicationInfo==null)
                throw new ArchiveException("Основной APK не читается или несовместим с этой версией Android.");
            if(info.applicationInfo.minSdkVersion>Build.VERSION.SDK_INT)
                throw new ArchiveException("Основной APK требует более новую версию Android.");
            if(!hasVerifiedSigner(info))
                throw new ArchiveException("Подпись основного APK не подтверждена.");
            return info.packageName;
        }finally{
            file.delete();
        }
    }

    private static void copy(ZipFile zip,ZipEntry entry,OutputStream out)throws IOException{
        long written=0;
        CRC32 check=new CRC32();
        byte[] buffer=new byte[128*1024];
        try(InputStream in=zip.getInputStream(entry)){
            while(true){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                int n=in.read(buffer);
                if(n<0)break;
                if(n==0||n>entry.getSize()-written)throw new IOException("Invalid APK zip entry length");
                out.write(buffer,0,n);
                check.update(buffer,0,n);
                written+=n;
            }
        }
        if(written!=entry.getSize()||check.getValue()!=entry.getCrc())
            throw new ArchiveException("Один из APK повреждён. Установка отменена.");
    }

    static boolean canInstall(Activity host){
        return host.getPackageManager().canRequestPackageInstalls();
    }

    static void requestPermission(Activity host){
        if(host.isFinishing()||host.isDestroyed())return;
        try{
            Toast.makeText(host,"Разрешите установку из «Заметок», затем нажмите файл снова.",Toast.LENGTH_LONG).show();
            host.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:"+host.getPackageName())));
        }catch(RuntimeException e){Toast.makeText(host,"Разрешите установку из «Заметок» в настройках Android.",Toast.LENGTH_LONG).show();}
    }

    int id(){return id;}

    /** Invoked on the main thread in response to an explicit install action. */
    boolean confirm(Activity host){
        if(closed||committed)return false;
        if(host.isFinishing()||host.isDestroyed()||!canInstall(host)){
            close();
            Toast.makeText(host,"Установка отменена. Проверьте разрешение Android.",Toast.LENGTH_LONG).show();
            return false;
        }
        Intent callback=new Intent(host,Result.class).setAction(ACTION)
                .setData(Uri.parse("notes-install:"+id));
        PendingIntent pending=PendingIntent.getBroadcast(host,id,callback,
                PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_MUTABLE);
        try(PackageInstaller.Session session=installer.openSession(id)){
            session.commit(pending.getIntentSender());
            committed=true;
            return true;
        }catch(IOException|RuntimeException e){
            pending.cancel();
            close();
            Toast.makeText(host,"Не удалось открыть системный установщик",Toast.LENGTH_LONG).show();
            return false;
        }
    }

    @Override public void close(){
        if(closed)return;
        closed=true;
        if(!committed)try{installer.abandonSession(id);}catch(RuntimeException ignored){}
    }

    public static final class Result extends BroadcastReceiver {
        @Override public void onReceive(Context c,Intent i){
            int id=i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID,-1);
            if(!ACTION.equals(i.getAction())||id<0||!Uri.parse("notes-install:"+id).equals(i.getData()))return;
            int status=i.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE);
            if(status!=PackageInstaller.STATUS_PENDING_USER_ACTION)SpaceInstall.installerFinished(id);
            if(status==PackageInstaller.STATUS_PENDING_USER_ACTION){
                int gate=SpaceInstall.installerPrompt(id);
                if(gate==2)return;
                if(gate==0){
                    try{c.getPackageManager().getPackageInstaller().abandonSession(id);}catch(RuntimeException ignored){}
                    SpaceInstall.installerFinished(id);
                    return;
                }
                Intent prompt=Build.VERSION.SDK_INT>=33?i.getParcelableExtra(Intent.EXTRA_INTENT,Intent.class):
                        i.getParcelableExtra(Intent.EXTRA_INTENT);
                if(prompt!=null){
                    try{c.startActivity(prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));return;}
                    catch(RuntimeException ignored){}
                }
                try{c.getPackageManager().getPackageInstaller().abandonSession(id);}catch(RuntimeException ignored){}
                SpaceInstall.installerFinished(id);
                Toast.makeText(c,"Системное подтверждение недоступно. Откройте «Заметки» и попробуйте снова.",Toast.LENGTH_LONG).show();
            }else if(status==PackageInstaller.STATUS_SUCCESS){
                Toast.makeText(c,"Приложение установлено",Toast.LENGTH_SHORT).show();
            }else if(status!=PackageInstaller.STATUS_FAILURE_ABORTED){
                String reason;
                switch(status){
                    case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:reason="APK несовместим с устройством или версией Android.";break;
                    case PackageInstaller.STATUS_FAILURE_STORAGE:reason="Недостаточно свободного места для установки.";break;
                    case PackageInstaller.STATUS_FAILURE_CONFLICT:reason="Конфликт пакета или подписи с установленным приложением.";break;
                    case PackageInstaller.STATUS_FAILURE_INVALID:reason="Android отклонил недействительный или повреждённый APK.";break;
                    case PackageInstaller.STATUS_FAILURE_BLOCKED:reason="Установка заблокирована Android.";break;
                    default:reason="Android не установил пакет.";
                }
                Toast.makeText(c,reason,Toast.LENGTH_LONG).show();
            }
        }
    }
}
