package android.content;
public class Context {
 public String getPackageName(){return "pro.veor.notes";}
 public java.io.File[] getExternalFilesDirs(String type){return new java.io.File[0];}
 public int checkSelfPermission(String s){return -1;}
 public static final int MODE_PRIVATE=0;
 public <T> T getSystemService(Class<T> c){return null;}
 public Context getApplicationContext(){return this;}
 public SharedPreferences getSharedPreferences(String name,int flags){return new SharedPreferences();}
 public ContentResolver getContentResolver(){return null;}
 public boolean stopService(Intent i){return false;}
 public java.io.File getNoBackupFilesDir(){return null;}
 public java.io.File getCacheDir(){return null;}
}
