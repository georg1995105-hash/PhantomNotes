package pro.veor.notes.saf.source;

import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Separate-UID provider for fixed app-private, disposable test files. */
public final class SyntheticDocuments extends DocumentsProvider {
    static final String AUTHORITY="pro.veor.notes.saf.source.documents";
    static final String TYPE="application/octet-stream";
    private static final String[] COLUMNS={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,Document.COLUMN_FLAGS,Document.COLUMN_SIZE};

    private static File file(Context context,String id)throws FileNotFoundException {
        if(!"empty".equals(id)&&!"existing".equals(id)&&!"revoked".equals(id)&&!"partial".equals(id))throw new FileNotFoundException("Unknown fixture document");
        return new File(context.getNoBackupFilesDir(),"fixture-"+id);
    }

    static void initialize(Context context,String id)throws IOException {
        File target=file(context,id);
        if(!target.createNewFile())throw new IOException("Synthetic destination was already used");
        if("existing".equals(id))try(FileOutputStream output=new FileOutputStream(target,true)){
            output.write("synthetic prior bytes\n".getBytes(StandardCharsets.UTF_8));
        }
    }

    @Override public boolean onCreate(){return true;}
    @Override public Cursor queryRoots(String[] projection){
        return new MatrixCursor(projection==null?new String[]{ android.provider.DocumentsContract.Root.COLUMN_ROOT_ID }:projection);
    }
    @Override public Cursor queryChildDocuments(String id,String[] projection,String sortOrder)throws FileNotFoundException {
        throw new FileNotFoundException("No fixture directories");
    }
    @Override public Cursor queryDocument(String id,String[] projection)throws FileNotFoundException {
        File fixture=file(getContext(),id);
        if(!fixture.isFile())throw new FileNotFoundException("Synthetic selection required");
        String[] columns=projection==null?COLUMNS:projection;
        MatrixCursor out=new MatrixCursor(columns,1);
        Object[] values=new Object[columns.length];
        for(int i=0;i<columns.length;i++){
            switch(columns[i]){
                case Document.COLUMN_DOCUMENT_ID:values[i]=id;break;
                case Document.COLUMN_DISPLAY_NAME:values[i]="qa-"+id+".bin";break;
                case Document.COLUMN_MIME_TYPE:values[i]=TYPE;break;
                case Document.COLUMN_FLAGS:values[i]=Document.FLAG_SUPPORTS_WRITE;break;
                case Document.COLUMN_SIZE:values[i]=fixture.length();break;
                default:break;
            }
        }
        out.addRow(values);
        return out;
    }
    @Override public ParcelFileDescriptor openDocument(String id,String mode,CancellationSignal signal)throws FileNotFoundException {
        if(signal!=null)signal.throwIfCanceled();
        File fixture=file(getContext(),id);
        if(!fixture.isFile())throw new FileNotFoundException("Synthetic selection required");
        if("r".equals(mode))return ParcelFileDescriptor.open(fixture,ParcelFileDescriptor.MODE_READ_ONLY);
        if("wa".equals(mode))return ParcelFileDescriptor.open(fixture,ParcelFileDescriptor.MODE_WRITE_ONLY|ParcelFileDescriptor.MODE_APPEND);
        throw new FileNotFoundException("Only non-truncating synthetic descriptors are supported");
    }
}
