package android.os.storage;
import java.util.*;
public class StorageManager {
 private final StorageVolume v;
 public StorageManager(StorageVolume v){this.v=v;}
 public android.os.ParcelFileDescriptor openProxyFileDescriptor(int mode,android.os.ProxyFileDescriptorCallback callback,android.os.Handler handler){throw new UnsupportedOperationException();}
 public StorageVolume getStorageVolume(java.io.File f){return v;}
 public List<StorageVolume> getStorageVolumes(){return Collections.singletonList(v);}
}
