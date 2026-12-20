package pro.veor.notes;

import java.util.function.Consumer;

/** One raster per request; position reuse is never permission to publish a stale frame. */
final class PdfFrameSlot<T> {
    private final Consumer<T> dispose;
    private PdfReadLease.Scope current;
    private T pending,shown;
    PdfFrameSlot(Consumer<T> dispose){this.dispose=dispose;}

    // begin, show and clear belong to the owning UI thread; offer is called by the worker.
    synchronized void begin(PdfReadLease.Scope scope){
        if(current!=null)throw new IllegalStateException("Previous PDF frame has not been cleared");
        current=scope;
    }
    synchronized boolean offer(PdfReadLease.Scope scope,T frame){
        if(frame==null)return false;
        if(scope==null||scope!=current||!scope.active()||pending!=null||shown!=null){
            dispose.accept(frame);return false;
        }
        pending=frame;return true;
    }
    synchronized T show(PdfReadLease.Scope scope){
        if(scope==null||scope!=current||!scope.active()||pending==null||shown!=null)return null;
        shown=pending;pending=null;return shown;
    }
    synchronized void clear(){
        if(current!=null)current.revoke();
        T a=pending,b=shown;
        current=null;pending=null;shown=null;
        try{if(a!=null)dispose.accept(a);}finally{if(b!=null)dispose.accept(b);}
    }
}
