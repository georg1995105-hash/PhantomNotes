package pro.veor.notes;

import android.content.Context;
import android.net.Uri;
import java.io.IOException;

/** Stand-ins linked only to the fixture APK. Exact production SpaceFile and
 * SpaceCloudCatalog run against this catalog but never touch an installed app. */
final class SpaceHub {
    private static final SpaceHub FIXTURE=new SpaceHub();
    final SpaceCloudCatalog cloud=new SpaceCloudCatalog();
    static SpaceHub get(Context ignored){return FIXTURE;}
    int session(){return 1;}
    boolean current(SpaceFile file){return cloud.current(file);}
    byte[] read(SpaceFile file,long start,int length)throws IOException{
        throw new IOException("Synthetic cloud fixture forbids local/LAN fallback");
    }
}
final class SpaceAuto {
    static boolean isFile(Uri ignored){throw new AssertionError("Fixture has no local URI");}
    static boolean accessible(SpaceHub hub,SpaceFile file){throw new AssertionError("Fixture has no local originals");}
}
