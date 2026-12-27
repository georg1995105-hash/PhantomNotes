package pro.veor.notes;
import android.app.Application;
import android.content.Context;
/** Test APK only. Production source never changed; native DNS-SD manager deliberately unavailable. */
public final class NoNsdQAApplication extends Application {
 @Override public Object getSystemService(String name){return Context.NSD_SERVICE.equals(name)?null:super.getSystemService(name);}
}
