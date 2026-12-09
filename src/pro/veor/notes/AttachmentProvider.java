package pro.veor.notes;
import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.FileNotFoundException;
public final class AttachmentProvider extends ContentProvider {
 Store store;
 public boolean onCreate(){store=new Store(getContext());return true;}
 private Store.Attachment resolve(Uri u){if(!"pro.veor.notes.attachments".equals(u.getAuthority())||u.getPathSegments().size()!=1)throw new IllegalArgumentException("Invalid URI");String id=u.getLastPathSegment();if(id==null||!id.matches("[a-f0-9]{32}"))throw new IllegalArgumentException("Invalid ID");Store.Attachment a=store.attachment(id);if(a==null)throw new IllegalArgumentException("Not found");return a;}
 public String getType(Uri u){return resolve(u).mime;}
 public Cursor query(Uri u,String[] p,String s,String[] a,String sort){Store.Attachment f=resolve(u);String[] cols=p==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:p;MatrixCursor c=new MatrixCursor(cols);Object[] row=new Object[cols.length];for(int i=0;i<cols.length;i++){if(OpenableColumns.DISPLAY_NAME.equals(cols[i]))row[i]=f.name;else if(OpenableColumns.SIZE.equals(cols[i]))row[i]=f.size;}c.addRow(row);return c;}
 public ParcelFileDescriptor openFile(Uri u,String mode)throws FileNotFoundException{if(!"r".equals(mode))throw new FileNotFoundException("Read only");return ParcelFileDescriptor.open(store.file(resolve(u).id),ParcelFileDescriptor.MODE_READ_ONLY);}
 public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
 public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
 public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
}
