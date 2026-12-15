package android.os.storage;
import java.io.File;
public class StorageVolume {
 private final File path;
 public StorageVolume(File path){this.path=path;}
 public boolean isPrimary(){return true;}
 public String getMediaStoreVolumeName(){return "primary";}
 public String getUuid(){return null;}
 public String getState(){return "mounted";}
 public File getDirectory(){return path;}
}
