package pro.veor.notes;
import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;
/** Only the verified update file is made available to the system installer. */
public final class UpdateProvider extends ContentProvider {
 public boolean onCreate(){return true;}
 private File resolve(Uri u){
  String path=u.getPath();
  if(!"content".equals(u.getScheme())||!"pro.veor.notes.update".equals(u.getAuthority())
     ||path==null||!path.matches("/Notes(?:-[a-f0-9]{64})?\\.apk")
     ||u.getEncodedQuery()!=null||u.getFragment()!=null)throw new IllegalArgumentException("Invalid update URI");
  return new File(getContext().getCacheDir(),"notes-update"+path);
 }
 public String getType(Uri u){resolve(u);return "application/vnd.android.package-archive";}
 public Cursor query(Uri u,String[] p,String s,String[] args,String sort){File f=resolve(u);String[] cols=p==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:p;MatrixCursor c=new MatrixCursor(cols);if(!f.isFile())return c;Object[] row=new Object[cols.length];for(int i=0;i<cols.length;i++){if(OpenableColumns.DISPLAY_NAME.equals(cols[i]))row[i]="Notes.apk";else if(OpenableColumns.SIZE.equals(cols[i]))row[i]=f.length();}c.addRow(row);return c;}
 public ParcelFileDescriptor openFile(Uri u,String mode)throws FileNotFoundException{if(!"r".equals(mode))throw new FileNotFoundException("Read only");return ParcelFileDescriptor.open(resolve(u),ParcelFileDescriptor.MODE_READ_ONLY);}
 public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
 public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
 public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
}
