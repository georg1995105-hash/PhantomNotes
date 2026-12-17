package android.content;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.util.Size;
import java.io.*;
import java.util.*;
public class ContentResolver {
 public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
 public int update(Uri uri,ContentValues values,String selection,String[] args){throw new UnsupportedOperationException();}
 public int delete(Uri uri,String selection,String[] args){throw new UnsupportedOperationException();}
 public List<UriPermission> getPersistedUriPermissions(){return Collections.emptyList();}
 public void releasePersistableUriPermission(Uri uri,int flags){}
 public Cursor query(Uri uri,String[] fields,String selection,String[] args,String sort,CancellationSignal cancel){return null;}
 public Bitmap loadThumbnail(Uri uri,Size size,CancellationSignal cancel)throws IOException{throw new FileNotFoundException();}
 public OutputStream openOutputStream(Uri uri,String mode)throws FileNotFoundException{throw new FileNotFoundException();}
 public ParcelFileDescriptor openFileDescriptor(Uri uri,String mode,CancellationSignal cancel)throws FileNotFoundException{throw new FileNotFoundException();}
}
