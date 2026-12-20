package pro.veor.notes;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.FileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** One deliberate app-to-SAF export. No viewer, URI persistence or background ownership. */
final class PeerOriginalSave {
    static final int MAX_BYTES=1024*1024, CHUNK=16*1024;
    private static final String OCTETS="application/octet-stream";
    private static final int WRITE=Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    enum Result {
        SAVED, CANCELLED, REFUSED, FAILED,
        /** Bytes may remain in the user-selected document; it must not be reported as saved or erased. */
        PARTIAL
    }
    private PeerOriginalSave(){}

    static boolean supportsExternalSave(){return supportsExternalSave(Build.VERSION.SDK_INT);}
    static boolean supportsExternalSave(int sdk){return sdk>=30;}

    static Request request(String sanitizedName){
        if(!safeName(sanitizedName))throw new IllegalArgumentException("Invalid document display name");
        return new Request(sanitizedName);
    }
    static boolean safeName(String name){return PeerInertFile.canonicalName(name);}
    /** Caller must bind this object to the real result of its matching ACTION_CREATE_DOCUMENT launch. */
    static final class Request {
        private final String name;
        private final AtomicBoolean armed=new AtomicBoolean(),consumed=new AtomicBoolean();
        private Request(String name){this.name=name;}
        Intent intent(){
            if(!armed.compareAndSet(false,true))throw new IllegalStateException("Document picker already requested");
            return new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(OCTETS).putExtra(Intent.EXTRA_TITLE,name);
        }
        Destination accept(Context context,int resultCode,Intent data){
            if(!armed.get()||!consumed.compareAndSet(false,true)||context==null||resultCode!=Activity.RESULT_OK
                    ||data==null||(data.getFlags()&WRITE)==0)return null;
            // Do not fetch a URI from extras, ClipData, paths, or any peer-controlled string.
            Uri uri=data.getData();
            try{
                if(!document(context,uri)||!granted(context,uri))return null;
                return new Destination(context.getApplicationContext(),uri);
            }catch(RuntimeException invalid){return null;}
        }
    }

    private static boolean document(Context ctx,Uri uri){
        return uri!=null&&"content".equals(uri.getScheme())&&uri.getAuthority()!=null
                &&uri.getUserInfo()==null&&uri.getQuery()==null&&uri.getFragment()==null
                &&!DocumentsContract.isTreeUri(uri)&&DocumentsContract.isDocumentUri(ctx,uri);
    }
    private static boolean granted(Context ctx,Uri uri){
        return ctx.checkUriPermission(uri,Process.myPid(),Process.myUid(),WRITE)==PackageManager.PERMISSION_GRANTED;
    }

    static final class Destination {
        private final Context app;
        private final Uri uri;
        private final AtomicBoolean used=new AtomicBoolean();
        private Destination(Context app,Uri uri){this.app=app;this.uri=uri;}
        /** Consume this result without touching the document provider or requiring source bytes. */
        Result cancel(){return used.compareAndSet(false,true)?Result.CANCELLED:Result.REFUSED;}

        /** Call on the short-lived worker of the initiating UI. No task owns this grant after return. */
        Result write(byte[] original,BooleanSupplier stillCurrent){
            return write(original,stillCurrent,new CancellationSignal());
        }
        /** Caller can also cancel the SAF provider's in-flight open through its scoped signal. */
        Result write(byte[] original,BooleanSupplier stillCurrent,CancellationSignal cancel){
            if(!used.compareAndSet(false,true)||!supportsExternalSave()
                    ||app==null||!validBytes(original)||stillCurrent==null||cancel==null)
                return Result.REFUSED;
            final ContentResolver resolver=app.getContentResolver();
            final BooleanSupplier authorized=()->!cancel.isCanceled()&&current(stillCurrent)&&granted(app,uri);
            if(!current(authorized))return Result.CANCELLED;
            final Metadata initial;
            try{
                if(!document(app,uri))return Result.REFUSED;
                initial=metadata(resolver,uri);
                if(initial.size!=0||!initial.writable())return Result.REFUSED;
            }catch(IOException|RuntimeException invalid){return current(authorized)?Result.REFUSED:Result.CANCELLED;}
            return copy(original,authorized,()->{
                Metadata now=metadata(resolver,uri);
                if(!initial.id.equals(now.id)||now.size!=0||!now.writable())throw new UnsupportedDestination();
                if(!current(authorized))throw new IOException();
                // SAF "wa" requests append, never write/truncate. Refuse pipes and providers
                // unable to prove the descriptor's effective kernel behavior.
                ParcelFileDescriptor pfd=resolver.openFileDescriptor(uri,"wa",cancel);
                if(pfd==null)throw new UnsupportedDestination();
                try{
                    FileDescriptor fd=pfd.getFileDescriptor();
                    Api30.verify(fd,0);
                    if(!current(authorized))throw new IOException();
                    OutputStream raw=new ParcelFileDescriptor.AutoCloseOutputStream(pfd);
                    return new OutputStream(){
                        private long delivered;
                        public void write(int value)throws IOException{throw new IOException("Bounded chunks required");}
                        public void write(byte[] bytes,int offset,int length)throws IOException{
                            Api30.verify(fd,delivered);
                            if(!current(authorized))throw new IOException();
                            raw.write(bytes,offset,length); delivered+=length;
                        }
                        public void flush()throws IOException{raw.flush();Api30.verify(fd,delivered);}
                        public void close()throws IOException{raw.close();}
                    };
                }catch(IOException|RuntimeException unavailable){
                    try{pfd.close();}catch(IOException ignored){}
                    throw unavailable;
                }
            });
        }
    }

    private static final class UnsupportedDestination extends IOException {
        UnsupportedDestination(){super("Document is not an empty regular append-only file");}
    }
    // Keep the API 30-only public method out of classes loaded for a denied API 28/29 save.
    private static final class Api30 {
        private static void verify(FileDescriptor fd,long expected)throws IOException{
            try{
                StructStat info=Os.fstat(fd);
                int flags=Os.fcntlInt(fd,OsConstants.F_GETFL,0), access=flags&OsConstants.O_ACCMODE;
                if(!safeDescriptor(OsConstants.S_ISREG(info.st_mode),info.st_size,expected,
                        (flags&OsConstants.O_APPEND)!=0,access==OsConstants.O_WRONLY||access==OsConstants.O_RDWR))
                    throw new UnsupportedDestination();
            }catch(ErrnoException denied){throw new UnsupportedDestination();}
        }
    }
    static boolean safeDescriptor(boolean regular,long size,long expected,boolean append,boolean writable){
        return regular&&expected>=0&&size==expected&&append&&writable;
    }

    private static final class Metadata {
        final String id,mime;final long size;final int flags;
        Metadata(String id,String mime,long size,int flags){this.id=id;this.mime=mime;this.size=size;this.flags=flags;}
        boolean writable(){
            return !Document.MIME_TYPE_DIR.equals(mime)&&(flags&Document.FLAG_VIRTUAL_DOCUMENT)==0
                    &&(flags&Document.FLAG_SUPPORTS_WRITE)!=0;
        }
    }
    private static Metadata metadata(ContentResolver resolver,Uri uri)throws IOException{
        String[] columns={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE,Document.COLUMN_FLAGS};
        try(Cursor row=resolver.query(uri,columns,null,null,null)){
            if(row==null||!row.moveToFirst())throw new IOException();
            int id=row.getColumnIndexOrThrow(columns[0]),mime=row.getColumnIndexOrThrow(columns[1]);
            int size=row.getColumnIndexOrThrow(columns[2]),flags=row.getColumnIndexOrThrow(columns[3]);
            String documentId=row.getString(id),type=row.getString(mime);
            if(documentId==null||type==null||!documentId.equals(DocumentsContract.getDocumentId(uri))
                    ||row.isNull(size)||row.isNull(flags))throw new IOException();
            Metadata result=new Metadata(documentId,type,row.getLong(size),row.getInt(flags));
            if(row.moveToNext())throw new IOException();
            return result;
        }
    }

    interface Output {OutputStream open()throws IOException;}
    private static boolean validBytes(byte[] value){return value!=null&&value.length>0&&value.length<=MAX_BYTES;}
    private static boolean current(BooleanSupplier guard){
        try{return !Thread.currentThread().isInterrupted()&&guard.getAsBoolean();}
        catch(RuntimeException denied){return false;}
    }
    static Result copy(byte[] original,BooleanSupplier guard,Output dest){
        if(!validBytes(original)||guard==null||dest==null)return Result.REFUSED;
        if(!current(guard))return Result.CANCELLED;
        long possible=0;
        boolean revoked=false;
        try(OutputStream output=dest.open()){
            if(output==null)throw new IOException();
            for(int offset=0;offset<original.length;offset+=CHUNK){
                if(!current(guard)){revoked=true;throw new IOException();}
                int next=Math.min(CHUNK,original.length-offset);
                // A throwing provider may already have written part of this buffer.
                possible=(long)offset+next;
                output.write(original,offset,next);
            }
            if(!current(guard)){revoked=true;throw new IOException();}
            output.flush();
        }catch(IOException|RuntimeException failed){
            revoked|=!current(guard);
            if(possible>0)return Result.PARTIAL;
            if(revoked)return Result.CANCELLED;
            return failed instanceof UnsupportedDestination?Result.REFUSED:Result.FAILED;
        }
        if(!current(guard))return possible==0?Result.CANCELLED:Result.PARTIAL;
        return Result.SAVED;
    }
}
