package pro.veor.notes;

import android.os.IBinder;

final class PdfIsolatedProtocol {
    static final int RENDER=1,CANCEL=2;
    static final int FRAME=IBinder.FIRST_CALL_TRANSACTION,UNAVAILABLE=FRAME+1;
    static final int MAX_RASTER_BYTES=PdfReadLease.MAX_PIXELS_PER_SIDE*PdfReadLease.MAX_PIXELS_PER_SIDE*4+16384;
    static final String RECEIPT="pro.veor.notes.pdf.Receipt";
    @SuppressWarnings("deprecation") // API 30–32 have only the older owner-command Parcelable overload.
    static <T extends android.os.Parcelable> T parcel(android.os.Bundle all,String key,Class<T> wanted){
        if(android.os.Build.VERSION.SDK_INT>=33)return all.getParcelable(key,wanted);
        android.os.Parcelable value=all.getParcelable(key);
        return wanted.isInstance(value)?wanted.cast(value):null;
    }
    private PdfIsolatedProtocol(){}
}
