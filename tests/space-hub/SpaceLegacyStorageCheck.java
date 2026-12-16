package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.List;

/** No MANAGE_EXTERNAL_STORAGE before Android 11. Never request or infer write access. */
final class SpaceLegacyStorageCheck {
    static final class App extends Context {
        boolean granted;
        final SharedPreferences prefs=new SharedPreferences();
        final File internal;
        App(File dir){internal=dir;}
        public int checkSelfPermission(String permission){
            return granted&&android.Manifest.permission.READ_EXTERNAL_STORAGE.equals(permission)?0:-1;
        }
        public File getCacheDir(){return internal;}
        public File getNoBackupFilesDir(){return internal;}
        public SharedPreferences getSharedPreferences(String name,int flags){return prefs;}
        public <T> T getSystemService(Class<T> type){
            return type.cast(new StorageManager(new StorageVolume(Environment.primary){
                @Override public File getDirectory(){throw new AssertionError("API 30 volume getter");}
            }));
        }
    }
    static void denied(App app,SpaceHub hub,MessageDigest sha)throws Exception{
        assert !SpaceAuto.allowed(app);
        try{SpaceAuto.scan(app,hub.self(),sha);throw new AssertionError("read without legacy permission");}
        catch(IOException expected){assert !SpaceAuto.cloudCensusComplete();}
    }
    static void run(Path base)throws Exception{
        Build.VERSION.SDK_INT=28;
        Path root=Files.createDirectory(base.resolve("public28"));
        Environment.primary=root.toFile();
        App app=new App(Files.createDirectory(base.resolve("private28")).toFile());
        Files.write(root.resolve("sample.pdf"),new byte[]{1,2});
        Files.write(Files.createDirectory(root.resolve("Android")).resolve("secret.pdf"),new byte[]{3});
        Files.write(root.resolve(".hidden"),new byte[]{4});
        Files.write(app.internal.toPath().resolve("private.txt"),new byte[]{5});
        app.prefs.edit().putString("code",SpaceCode.fresh()).putBoolean("auto",true).putBoolean("auto-write",true).apply();
        SpaceHub hub=SpaceHub.get(app);
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        denied(app,hub,sha);
        app.granted=true;
        for(int sdk:new int[]{28,29}){
            Build.VERSION.SDK_INT=sdk;
            assert SpaceAuto.allowed(app)&&!hub.autoWritable();
            List<SpaceFile> files=SpaceAuto.scan(app,hub.self(),sha);
            assert files.size()==1&&files.get(0).name.equals("sample.pdf");
            assert SpaceAuto.manage(app,files.get(0),true,()->true)==1&&Files.exists(root.resolve("sample.pdf"));
        }
        Environment.legacy=false;
        denied(app,hub,sha);
        Build.VERSION.SDK_INT=28;app.granted=false;
        denied(app,hub,sha);
        System.out.println("PASS API 28/29 storage: deny before grant, no private paths, no writes, scoped and revoked grants denied");
    }
    public static void main(String[] args){
        try{run(Paths.get(args[0]));System.exit(0);}
        catch(Throwable failure){failure.printStackTrace();System.exit(1);}
    }
}
