package android.os;
public class Environment {
 public static final String MEDIA_MOUNTED="mounted",MEDIA_MOUNTED_READ_ONLY="mounted_ro";
 public static final String DIRECTORY_DOWNLOADS="Download";
 public static java.io.File primary;
 public static boolean legacy=true;
 public static boolean isExternalStorageLegacy(){return legacy;}
 public static java.io.File getExternalStorageDirectory(){return primary;}
 public static boolean isExternalStorageManager(){if(Build.VERSION.SDK_INT<30)throw new AssertionError("API 30 called");return true;}
}
