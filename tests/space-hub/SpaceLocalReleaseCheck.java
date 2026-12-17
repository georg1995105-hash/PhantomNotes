package pro.veor.notes;

import android.app.job.JobScheduler;
import android.content.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.File;
import java.util.*;
import java.nio.file.*;

/** Exact folder persistence/rollback plus retired job identities, no provider writes. */
final class SpaceLocalReleaseCheck {
    private static final String PROVIDER="com.android.externalstorage.documents";
    static final class Resolver extends ContentResolver {
        final Set<Uri> grants=new HashSet<>();
        final List<Uri> released=new ArrayList<>();
        @Override public List<UriPermission> getPersistedUriPermissions(){
            List<UriPermission> result=new ArrayList<>();for(Uri uri:grants)result.add(new UriPermission(uri,true));return result;
        }
        @Override public void releasePersistableUriPermission(Uri root,int flags){
            assert (flags&Intent.FLAG_GRANT_READ_URI_PERMISSION)!=0;
            released.add(root);grants.remove(root);
        }
    }
    private static final class App extends Context {
        final SharedPreferences local=new SharedPreferences(), cloud=new SharedPreferences();
        final Resolver resolver=new Resolver();
        final List<Integer> cancelled=new ArrayList<>();
        final JobScheduler jobs=new JobScheduler(){@Override public void cancel(int id){cancelled.add(id);}};
        final File dir;
        App(File dir){this.dir=dir;}
        @Override public SharedPreferences getSharedPreferences(String name,int mode){
            return name.equals("space-v1")?local:cloud;
        }
        @Override public ContentResolver getContentResolver(){return resolver;}
        @Override public File getCacheDir(){return dir;}
        @Override public File getNoBackupFilesDir(){return dir;}
        @Override public <T>T getSystemService(Class<T> type){return type==JobScheduler.class?type.cast(jobs):null;}
    }
    private static Uri root(String key){return DocumentsContract.buildTreeDocumentUri(PROVIDER,"primary:"+key);}
    private static void test(Path dir)throws Exception{
        App legacy=new App(dir.toFile());
        legacy.cloud.edit().putString("profile","synthetic-sealed-profile").putInt("writes",10).commit();
        legacy.local.edit().putString("code",SpaceCode.fresh()).putBoolean("cloud-only",true)
            .putBoolean("on",true).putBoolean("auto",true).putBoolean("auto-write",true)
            .putString("copy-generation","synthetic-copies-scope").putString("auto-request","stale").apply();
        assert !SpaceLocalRelease.lanAllowed(legacy.local);
        SpaceLocalRelease.prepare(legacy.local);
        assert !SpaceLocalRelease.lanAllowed(legacy.local)&&!legacy.local.getBoolean("auto",true);
        assert legacy.local.getBoolean("cloud-only",false)&&!legacy.local.getString("code","").isEmpty();
        assert legacy.local.getString("copy-generation","").equals("synthetic-copies-scope");
        assert legacy.cloud.getString("profile","").equals("synthetic-sealed-profile")&&legacy.cloud.getInt("writes",0)==10;
        legacy.local.edit().putBoolean("on",true).apply(); // explicit LAN switch only
        SpaceLocalRelease.prepare(legacy.local);
        assert SpaceLocalRelease.lanAllowed(legacy.local) : "relaunch paused an explicitly restored LAN";
        SpaceLocalRelease.stopRetiredCloudJobs(legacy);
        assert legacy.cancelled.equals(Arrays.asList(0x4e434c31,0x4e434c32,0x4e434c33));

        App app=new App(dir.toFile());
        SpaceHub hub=SpaceHub.get(app);
        Uri first=root("Documents"),second=root("Music");
        assert !hub.addManual(first); // no Android grant; do not persist untrusted root
        app.resolver.grants.add(first);
        assert !hub.addManual(DocumentsContract.buildDocumentUriUsingTree(first,"child")); // not the authorized tree root
        assert hub.addManual(first)&&hub.addManual(first)&&hub.manualTrees().equals(Collections.singletonList(first));
        assert hub.trees().equals(Collections.singletonList(first));
        app.resolver.grants.add(second);
        app.local.edit().putBoolean("auto",true).putBoolean("auto-write",true).putString("auto-request","prior").apply();
        app.local.failNextCommit=true;
        assert !hub.addManual(second)&&hub.manualTrees().equals(Collections.singletonList(first));
        assert app.local.getBoolean("auto",false)&&app.local.getBoolean("auto-write",false)&&app.local.getString("auto-request","").equals("prior");
        assert hub.addManual(second)&&hub.trees().size()==2&&!hub.automatic();
        app.local.edit().putStringSet("write",Collections.singleton(first.toString())).apply();
        app.local.failNextCommit=true;
        assert !hub.removeManual(first)&&hub.trees().size()==2&&app.resolver.released.isEmpty();
        assert app.local.getStringSet("write",Collections.emptySet()).contains(first.toString());
        assert hub.removeManual(first)&&hub.trees().equals(Collections.singletonList(second));
        assert app.resolver.released.equals(Collections.singletonList(first))&&app.resolver.grants.contains(second);
        app.resolver.grants.remove(second); // independently revoked root is not a source
        assert hub.trees().isEmpty()&&hub.manualTrees().equals(Collections.singletonList(second));
        System.out.println("PASS local migration, exactly 3 retired cloud jobs, saved profile/copies untouched, READ-only selection, duplicate rejection, transactional rollback and targeted access removal.");
    }
    public static void main(String[] args){try{test(Paths.get(args[0]));System.exit(0);}catch(Throwable e){e.printStackTrace();System.exit(1);}}
}
